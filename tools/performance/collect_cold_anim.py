#!/usr/bin/env python3
"""Real Android ADB cold-start animation benchmark collector.

Drives a connected real Android device (`--environment-tier production`) or
controlled Android emulator (`--environment-tier proxy`) using real `adb`:
- Designed for the non-debuggable R8 `<profileable android:shell="true">`
  `benchmark` buildType (`--build-profile benchmark-release`).
- Executes `adb shell am force-stop <pkg>` before every cold trial (NEVER `pm clear`).
- Cleans ONLY `<external_files>/perf_trials` before collection (preserves user/fixture data).
- Verifies screen awake/unlocked, all 3 system animation scales == 1.0, active display
  refresh rate (strict `mActiveModeId` parsing with zero silent 60Hz fallback, checked
  before and after run), APK versionName/versionCode, commit SHA, and battery temperature.
- Fails immediately on `PERF_TRIAL_FAILED` logcat markers or timeout.
- Uses `-f 0x20000000` (FLAG_ACTIVITY_SINGLE_TOP) for warm trials so `onNewIntent` delivers
  without stacking duplicate Activity instances.
- Outputs JSON consumable by `tools/performance/scorer.py`, keeping `cold` and `warm`
  outputs strictly separate.

Standard library only (Python 3.10+).
"""

from __future__ import annotations

import argparse
import glob
import json
import math
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any

REQUIRED_SCENARIOS: tuple[str, ...] = (
    "book_detail",
    "read_3d",
    "listen_swipe",
    "search_back",
    "player_expand",
)

EXPECTED_ANIMATION_DURATION_MS: dict[str, float] = {
    "book_detail": 280.0,
    "read_3d": 640.0,
    "listen_swipe": 280.0,
    "search_back": 180.0,
    "player_expand": 280.0,
}

DEFAULT_PACKAGE = "com.aistudio.aifreeaudio.cvlaaw"
DEFAULT_ACTIVITY = "com.example.MainActivity"
DEFAULT_FIXTURE_ID = "v5-cold-anim-fixture-v1"
DEFAULT_SCHEMA_VERSION = "1.1"
DEFAULT_MAX_TEST_XML_AGE_MIN = 60.0
MIN_POST_GESTURE_FRAMES = 5
ANIMATION_SCALE_KEYS: tuple[str, ...] = (
    "window_animation_scale",
    "transition_animation_scale",
    "animator_duration_scale",
)
EMULATOR_FINGERPRINT_TOKENS: tuple[str, ...] = (
    "generic",
    "emulator",
    "sdk_gphone",
    "ranchu",
    "goldfish",
    "vbox86",
    "aosp_x86",
)


def parse_gradle_unit_test_results(
    results_dir: str | Path,
    *,
    max_age_minutes: float | None = DEFAULT_MAX_TEST_XML_AGE_MIN,
    now_epoch: float | None = None,
) -> tuple[int, int]:
    """Count passed and failed unit tests from JUnit XML reports.

    Requires non-empty XML reports with positive executed test count, and enforces
    freshness by default (`DEFAULT_MAX_TEST_XML_AGE_MIN`).
    """
    xml_files = sorted(glob.glob(str(Path(results_dir) / "TEST-*.xml")))
    if not xml_files:
        raise ValueError(f"No JUnit XML files found in {results_dir}")
    if max_age_minutes is not None:
        if max_age_minutes <= 0:
            raise ValueError(f"max_age_minutes must be > 0, got {max_age_minutes}")
        ref_now = time.time() if now_epoch is None else now_epoch
        newest_mtime = max(Path(p).stat().st_mtime for p in xml_files)
        age_min = (ref_now - newest_mtime) / 60.0
        if age_min > max_age_minutes:
            raise ValueError(
                f"JUnit XML reports in {results_dir} are stale ({age_min:.1f} min > {max_age_minutes} min); "
                "re-run `./gradlew :app:testDebugUnitTest` first."
            )

    passed = 0
    failed = 0
    for xml_path in xml_files:
        root = ET.parse(xml_path).getroot()
        total = int(root.attrib.get("tests", "0"))
        failures = int(root.attrib.get("failures", "0"))
        errors = int(root.attrib.get("errors", "0"))
        skipped = int(root.attrib.get("skipped", "0"))
        passed += max(0, total - failures - errors - skipped)
        failed += failures + errors
    if passed + failed <= 0:
        raise ValueError(f"JUnit XML reports in {results_dir} contain zero executed tests")
    return passed, failed


def parse_refresh_rate_from_dumpsys(text: str) -> float:
    """Strictly extract active display refresh rate (Hz) from `dumpsys display`.

    Resolution order:
    1. Android 13/14/15 `mActiveModeId=<id>` matched against `DisplayModeRecord{id=<id>, ... fps=<v>}`.
    2. Legacy `mActiveMode=DisplayModeRecord{... fps=<v>}`.
    3. `renderFrameRate=<v>` or `mDisplayInfo=DisplayInfo{... fps=<v>}`.
    Raises ValueError if no authoritative active refresh rate can be parsed (no silent 60Hz fallback).
    """
    active_id_match = re.search(r"mActiveModeId\s*=\s*(\d+)", text)
    if active_id_match:
        mode_id = active_id_match.group(1)
        rec_match = re.search(
            rf"DisplayModeRecord\{{[^}}]*\bid={re.escape(mode_id)}\b[^}}]*\bfps=([0-9]+(?:\.[0-9]+)?)",
            text,
        )
        if rec_match:
            val = float(rec_match.group(1))
            if 30.0 <= val <= 240.0:
                return round(val, 4)

    patterns = (
        r"mActiveMode=DisplayModeRecord\{[^}]*\bfps=([0-9]+(?:\.[0-9]+)?)",
        r"\brenderFrameRate\s*=\s*([0-9]+(?:\.[0-9]+)?)",
        r"mDisplayInfo=DisplayInfo\{[^}]*\bfps=([0-9]+(?:\.[0-9]+)?)",
    )
    for pat in patterns:
        m = re.search(pat, text)
        if m:
            val = float(m.group(1))
            if 30.0 <= val <= 240.0:
                return round(val, 4)

    raise ValueError("Unable to parse active display refresh rate from dumpsys display output")


def parse_total_pss_mb_from_dumpsys(text: str) -> float | None:
    """Extract TOTAL PSS in MB from `dumpsys meminfo <pkg>` output."""
    m = re.search(r"TOTAL\s+PSS:\s+(\d+)", text)
    if not m:
        m = re.search(r"(?m)^\s*TOTAL\s+(\d+)\b", text)
    if not m:
        return None
    kb = int(m.group(1))
    if kb <= 0:
        return None
    return round(kb / 1024.0, 4)


def parse_battery_temp_c_from_dumpsys(text: str) -> float | None:
    """Extract battery temperature in Celsius from `dumpsys battery` (tenths of degree C)."""
    m = re.search(r"(?m)^\s*temperature:\s*(\d+)\b", text)
    if not m:
        return None
    return round(int(m.group(1)) / 10.0, 2)


def parse_apk_version_from_dumpsys(text: str) -> tuple[str, int]:
    """Extract versionName and versionCode from `dumpsys package <pkg>`."""
    vn_match = re.search(r"\bversionName=([^\s]+)", text)
    vc_match = re.search(r"\bversionCode=(\d+)", text)
    version_name = vn_match.group(1) if vn_match else "unknown"
    version_code = int(vc_match.group(1)) if vc_match else 0
    return version_name, version_code


def check_screen_awake_and_unlocked(power_dump: str, window_dump: str) -> None:
    """Verify device display is awake and keyguard is unlocked before benchmarking."""
    if re.search(r"mWakefulness=(Asleep|Dozing|Dreaming)", power_dump):
        raise RuntimeError("Device screen is not awake; wake and unlock screen before benchmarking.")
    if re.search(r"Display Power:\s*state=OFF", power_dump):
        raise RuntimeError("Device display is OFF; turn screen ON before benchmarking.")
    if re.search(r"\b(isStatusBarKeyguard|mShowingLockscreen|mDreamingLockscreen)=true\b", window_dump):
        raise RuntimeError("Device keyguard/lockscreen is active; unlock device before benchmarking.")


def parse_apk_debuggable_from_dumpsys(text: str) -> bool | None:
    """Return True if APK has DEBUGGABLE flag, False if parsed without it, None if unparseable."""
    blocks = re.findall(r"\b(?:pkgFlags|flags)=\[([^\]]*)\]", text)
    if not blocks:
        return None
    return any(re.search(r"\bDEBUGGABLE\b", b) is not None for b in blocks)


def check_apk_build_eligibility(is_debuggable: bool | None, environment_tier: str, build_profile: str) -> None:
    """Fail closed if APK debuggable flag conflicts with environment tier or build profile."""
    if is_debuggable is None:
        raise RuntimeError("Unable to verify APK DEBUGGABLE flag from dumpsys package.")
    profile = build_profile.strip().lower()
    if environment_tier == "production":
        if is_debuggable:
            raise RuntimeError("APK is DEBUGGABLE; production requires non-debuggable benchmark-release APK.")
        if profile != "benchmark-release":
            raise RuntimeError(f"Production tier requires build_profile='benchmark-release', got {build_profile!r}.")
    elif profile == "benchmark-release" and is_debuggable:
        raise RuntimeError("Selected build_profile='benchmark-release' but installed APK is DEBUGGABLE.")
    elif "debug" in profile and not is_debuggable:
        raise RuntimeError(f"Selected build_profile={build_profile!r} but installed APK is non-debuggable.")


def detect_emulator_reason(
    fingerprint: str,
    device_props: dict[str, str] | None = None,
    serial: str | None = None,
) -> str | None:
    """Return reason string if device metadata indicates an emulator/virtual device."""
    if serial and serial.strip().lower().startswith("emulator-"):
        return f"emulator serial {serial!r}"
    fp_l = fingerprint.strip().lower()
    for tok in EMULATOR_FINGERPRINT_TOKENS:
        if tok in fp_l:
            return f"emulator fingerprint token {tok!r}"
    props = {k: (v or "").strip().lower() for k, v in (device_props or {}).items()}
    if props.get("ro.kernel.qemu") == "1" or props.get("ro.boot.qemu") == "1":
        return "qemu property set"
    if any(t in props.get("ro.hardware", "") for t in ("ranchu", "goldfish")):
        return f"emulator hardware {props.get('ro.hardware')!r}"
    if "emulator" in props.get("ro.build.characteristics", ""):
        return "emulator build characteristics"
    for key in ("ro.product.model", "ro.product.device", "ro.product.brand"):
        val = props.get(key, "")
        if any(t in val for t in ("emulator", "sdk_gphone", "android sdk built for", "ranchu", "goldfish", "generic")):
            return f"emulator {key}={val!r}"
    return None


def check_device_tier_compatibility(
    environment_tier: str,
    fingerprint: str,
    device_props: dict[str, str] | None = None,
    serial: str | None = None,
) -> None:
    """Reject emulator or malformed fingerprints when claiming production tier."""
    fp = fingerprint.strip()
    if not fp or "/" not in fp or ":" not in fp:
        raise RuntimeError(f"Malformed or empty ro.build.fingerprint: {fingerprint!r}")
    if environment_tier == "production":
        reason = detect_emulator_reason(fp, device_props=device_props, serial=serial)
        if reason:
            raise RuntimeError(f"Refusing production tier on emulator ({reason}); use --environment-tier proxy.")


def check_animation_scales(scales: dict[str, float]) -> None:
    """Verify all three Android system animation scales equal 1.0."""
    for key in ANIMATION_SCALE_KEYS:
        if key not in scales:
            raise RuntimeError(f"Missing animation scale setting: {key}")
        val = float(scales[key])
        if not math.isfinite(val) or abs(val - 1.0) > 1e-3:
            raise RuntimeError(f"Fixed protocol requires {key}==1.0, got {val}")


def validate_fixture_id(fixture_id: str) -> str:
    cleaned = (fixture_id or "").strip()
    if not cleaned or any(ch.isspace() for ch in cleaned):
        raise ValueError(f"Invalid fixture_id: {fixture_id!r}")
    return cleaned


def validate_fixture_book_id(fixture_book_id: str | None, *, required: bool = False) -> str | None:
    """Require deterministic builtin_ book ID; forbid arbitrary user books."""
    cleaned = fixture_book_id.strip() if isinstance(fixture_book_id, str) else ""
    if not cleaned:
        if required:
            raise ValueError("Missing required builtin_ fixture_book_id.")
        return None
    if not re.fullmatch(r"builtin_[A-Za-z0-9._-]+", cleaned):
        raise ValueError(f"Invalid fixture_book_id {fixture_book_id!r}: must start with 'builtin_'.")
    return cleaned


def _positive_finite(val: Any) -> float | None:
    if isinstance(val, bool) or not isinstance(val, (int, float)):
        return None
    f = float(val)
    return f if math.isfinite(f) and f > 0.0 else None


def resolve_peak_pss_mb(device_peak_pss_mb: Any, dumpsys_pss_mb: float | None) -> float:
    """Fail-closed peak PSS resolution without fabricated fallback."""
    dev = _positive_finite(device_peak_pss_mb)
    if dev is None:
        raise ValueError(f"Missing or non-positive device peak_pss_mb ({device_peak_pss_mb!r}); failing closed.")
    if dumpsys_pss_mb is None:
        return round(dev, 4)
    dmp = _positive_finite(dumpsys_pss_mb)
    if dmp is None:
        raise ValueError(f"Invalid dumpsys PSS value ({dumpsys_pss_mb!r}); failing closed.")
    return round(max(dev, dmp), 4)


def validate_recorded_trial(
    trial: dict[str, Any],
    *,
    scenario: str,
    launch_mode: str,
    expected_build_profile: str,
    expected_fixture_id: str,
    expected_app_version_name: str = "",
    expected_app_version_code: int = 0,
    expected_fixture_book_id: str | None = None,
    expected_trial_id: str | None = None,
    require_transition_completed: bool = True,
) -> None:
    """Assert device-recorded trial evidence matches selected config (fail closed)."""
    if not isinstance(trial, dict):
        raise ValueError("Trial payload must be a JSON object.")
    if expected_trial_id is not None and trial.get("trial_id") != expected_trial_id:
        raise ValueError(f"Trial ID mismatch: expected {expected_trial_id!r}, got {trial.get('trial_id')!r}")
    if launch_mode == "cold" and trial.get("force_stopped") is not True:
        raise ValueError(f"Cold trial {trial.get('trial_id')!r} must report force_stopped=True.")
    if launch_mode == "warm" and trial.get("force_stopped") is not False:
        raise ValueError(f"Warm trial {trial.get('trial_id')!r} must report force_stopped=False.")
    if trial.get("all_animation_scales_nominal") is not True:
        raise ValueError(f"Trial {trial.get('trial_id')!r} requires all_animation_scales_nominal=True.")
    if trial.get("build_profile") != expected_build_profile:
        raise ValueError(f"Trial build_profile mismatch: expected {expected_build_profile!r}, got {trial.get('build_profile')!r}")
    if trial.get("fixture_id") != expected_fixture_id:
        raise ValueError(f"Trial fixture_id mismatch: expected {expected_fixture_id!r}, got {trial.get('fixture_id')!r}")
    rec_vn, rec_vc = trial.get("app_version_name"), trial.get("app_version_code")
    if not isinstance(rec_vn, str) or not rec_vn.strip():
        raise ValueError(f"Trial {trial.get('trial_id')!r} missing non-empty app_version_name.")
    if isinstance(rec_vc, bool) or not isinstance(rec_vc, int) or rec_vc <= 0:
        raise ValueError(f"Trial {trial.get('trial_id')!r} missing positive integer app_version_code.")
    if expected_app_version_name and rec_vn != expected_app_version_name:
        raise ValueError(f"Trial app_version_name mismatch: expected {expected_app_version_name!r}, got {rec_vn!r}")
    if expected_app_version_code and rec_vc != expected_app_version_code:
        raise ValueError(f"Trial app_version_code mismatch: expected {expected_app_version_code}, got {rec_vc}")
    rec_book = validate_fixture_book_id(trial.get("fixture_book_id"), required=(scenario != "search_back"))
    if expected_fixture_book_id and rec_book is not None and rec_book != expected_fixture_book_id:
        raise ValueError(f"Trial fixture_book_id mismatch: expected {expected_fixture_book_id!r}, got {rec_book!r}")
    if trial.get("completion_verification") != "observed_state":
        raise ValueError(f"Invalid completion_verification={trial.get('completion_verification')!r}")
    if require_transition_completed and trial.get("transition_completed") is not True:
        raise ValueError(f"Trial {trial.get('trial_id')!r} did not complete transition.")
    if _positive_finite(trial.get("peak_pss_mb")) is None:
        raise ValueError(f"Trial {trial.get('trial_id')!r} has missing or non-positive peak_pss_mb.")
    frames = trial.get("frame_durations_ms")
    if not isinstance(frames, list) or len(frames) < MIN_POST_GESTURE_FRAMES or any(_positive_finite(x) is None for x in frames):
        raise ValueError(f"Trial {trial.get('trial_id')!r} has invalid/insufficient frame_durations_ms.")


def assemble_run_payload(
    *,
    run_id: str,
    build_profile: str,
    environment_tier: str,
    device_fingerprint: str,
    refresh_rate_hz: float,
    fixture_id: str,
    launch_mode: str,
    measurement_source: str,
    trials_by_scenario: dict[str, list[dict[str, Any]]],
    unit_tests_passed: int,
    unit_tests_failed: int,
    visual_semantic_gates_passed: bool,
    quality_gates_verified: bool,
    animation_duration_scale: float = 1.0,
    schema_version: str = DEFAULT_SCHEMA_VERSION,
    commit_sha: str = "",
    app_version_name: str = "",
    app_version_code: int = 0,
    fixture_book_id: str | None = None,
    battery_temp_start_c: float | None = None,
    battery_temp_end_c: float | None = None,
) -> dict[str, Any]:
    """Assemble payload compatible with `tools/performance/scorer.py`."""
    check_device_tier_compatibility(environment_tier, device_fingerprint)
    if environment_tier == "production" and build_profile.strip().lower() != "benchmark-release":
        raise RuntimeError(f"Production tier requires build_profile='benchmark-release', got {build_profile!r}.")
    if environment_tier == "production" and measurement_source != "android_framemetrics":
        raise RuntimeError(f"Production tier requires measurement_source='android_framemetrics', got {measurement_source!r}.")
    clean_fixture_id = validate_fixture_id(fixture_id)
    expected_book_id = validate_fixture_book_id(fixture_book_id, required=False)

    scenarios: dict[str, Any] = {}
    all_trials: list[dict[str, Any]] = []
    observed_books: set[str] = set()
    observed_versions: set[tuple[str, int]] = set()
    for sc in REQUIRED_SCENARIOS:
        sc_trials = list(trials_by_scenario.get(sc, []))
        for t in sc_trials:
            validate_recorded_trial(
                t,
                scenario=sc,
                launch_mode=launch_mode,
                expected_build_profile=build_profile,
                expected_fixture_id=clean_fixture_id,
                expected_app_version_name=app_version_name,
                expected_app_version_code=app_version_code,
                expected_fixture_book_id=expected_book_id,
                require_transition_completed=False,
            )
            if t.get("fixture_book_id"):
                observed_books.add(str(t["fixture_book_id"]))
            observed_versions.add((str(t["app_version_name"]), int(t["app_version_code"])))
        all_trials.extend(sc_trials)
        scenarios[sc] = {
            "expected_animation_duration_ms": EXPECTED_ANIMATION_DURATION_MS[sc],
            "trials": sc_trials,
        }

    if len(observed_books) > 1:
        raise ValueError(f"Non-deterministic fixture_book_id across trials: {sorted(observed_books)}")
    if len(observed_versions) > 1:
        raise ValueError(f"Inconsistent app version across trials: {sorted(observed_versions)}")
    resolved_book_id = expected_book_id or (next(iter(observed_books)) if observed_books else None)

    transitions_intact = bool(all_trials) and all(t.get("transition_completed") is True for t in all_trials)
    all_scales_nominal = bool(all_trials) and all(t.get("all_animation_scales_nominal") is True for t in all_trials)

    payload: dict[str, Any] = {
        "schema_version": schema_version,
        "run_id": run_id,
        "build_profile": build_profile,
        "environment_tier": environment_tier,
        "device_fingerprint": device_fingerprint,
        "refresh_rate_hz": round(float(refresh_rate_hz), 4),
        "fixture_id": clean_fixture_id,
        "launch_mode": launch_mode,
        "measurement_source": measurement_source,
        "is_synthetic": False,
        "quality_gates": {
            "animation_duration_scale": round(float(animation_duration_scale), 4),
            "motion_enabled": animation_duration_scale > 0.0,
            "transitions_intact": transitions_intact,
            "unit_tests_passed": int(unit_tests_passed),
            "unit_tests_failed": int(unit_tests_failed),
            "visual_semantic_gates_passed": bool(visual_semantic_gates_passed),
            "quality_gates_verified": bool(quality_gates_verified) and transitions_intact and all_scales_nominal,
        },
        "scenarios": scenarios,
    }
    if resolved_book_id:
        payload["fixture_book_id"] = resolved_book_id
    if commit_sha:
        payload["commit_sha"] = commit_sha
    if app_version_name:
        payload["app_version_name"] = app_version_name
    if app_version_code:
        payload["app_version_code"] = int(app_version_code)
    if battery_temp_start_c is not None:
        payload["battery_temp_start_c"] = battery_temp_start_c
    if battery_temp_end_c is not None:
        payload["battery_temp_end_c"] = battery_temp_end_c
    return payload


def _adb_cmd(serial: str | None, *args: str) -> list[str]:
    cmd = ["adb"]
    if serial:
        cmd.extend(["-s", serial])
    cmd.extend(args)
    return cmd


def _run_adb(serial: str | None, *args: str, timeout: float = 30.0) -> str:
    proc = subprocess.run(
        _adb_cmd(serial, *args),
        capture_output=True,
        text=True,
        timeout=timeout,
        check=True,
    )
    return proc.stdout.strip()


def _detect_git_commit() -> str:
    try:
        proc = subprocess.run(
            ["git", "rev-parse", "HEAD"],
            capture_output=True,
            text=True,
            timeout=5.0,
            check=True,
        )
        return proc.stdout.strip()
    except Exception:
        return ""


def _read_animation_scales(serial: str | None) -> dict[str, float]:
    return {
        key: (1.0 if (raw := _run_adb(serial, "shell", "settings", "get", "global", key)) in ("", "null") else float(raw))
        for key in ANIMATION_SCALE_KEYS
    }


def _get_process_pid(serial: str | None, package: str) -> int | None:
    proc = subprocess.run(_adb_cmd(serial, "shell", "pidof", package), capture_output=True, text=True, timeout=10.0, check=False)
    if proc.returncode != 0:
        return None
    tokens = proc.stdout.strip().split()
    return int(tokens[0]) if tokens and tokens[0].isdigit() else None


def _verify_device_environment(
    serial: str | None,
    package: str,
    *,
    environment_tier: str,
    build_profile: str,
) -> dict[str, Any]:
    state = _run_adb(serial, "get-state")
    if state != "device":
        raise RuntimeError(f"ADB device not ready (state={state!r})")
    fingerprint = _run_adb(serial, "shell", "getprop", "ro.build.fingerprint")
    device_props = {
        p: _run_adb(serial, "shell", "getprop", p)
        for p in ("ro.kernel.qemu", "ro.boot.qemu", "ro.hardware", "ro.build.characteristics", "ro.product.model", "ro.product.device", "ro.product.brand")
    }
    check_device_tier_compatibility(environment_tier, fingerprint, device_props=device_props, serial=serial)
    check_screen_awake_and_unlocked(_run_adb(serial, "shell", "dumpsys", "power"), _run_adb(serial, "shell", "dumpsys", "window"))
    check_animation_scales(_read_animation_scales(serial))
    refresh_hz = parse_refresh_rate_from_dumpsys(_run_adb(serial, "shell", "dumpsys", "display"))
    pkg_dump = _run_adb(serial, "shell", "dumpsys", "package", package)
    version_name, version_code = parse_apk_version_from_dumpsys(pkg_dump)
    if version_name == "unknown" or version_code <= 0:
        raise RuntimeError(f"Unable to read installed APK version for {package!r}")
    is_debuggable = parse_apk_debuggable_from_dumpsys(pkg_dump)
    check_apk_build_eligibility(is_debuggable, environment_tier, build_profile)
    battery_temp_c = parse_battery_temp_c_from_dumpsys(_run_adb(serial, "shell", "dumpsys", "battery"))
    return {
        "fingerprint": fingerprint,
        "refresh_hz": refresh_hz,
        "anim_scale": 1.0,
        "version_name": version_name,
        "version_code": version_code,
        "is_debuggable": is_debuggable,
        "battery_temp_c": battery_temp_c,
    }


def _verify_post_run_environment(serial: str | None, *, expected_fingerprint: str, expected_refresh_hz: float) -> dict[str, Any]:
    state = _run_adb(serial, "get-state")
    if state != "device":
        raise RuntimeError(f"ADB device not ready after trials (state={state!r})")
    post_fp = _run_adb(serial, "shell", "getprop", "ro.build.fingerprint")
    if post_fp != expected_fingerprint:
        raise RuntimeError(f"Device fingerprint changed during run ({expected_fingerprint!r} -> {post_fp!r})")
    check_screen_awake_and_unlocked(_run_adb(serial, "shell", "dumpsys", "power"), _run_adb(serial, "shell", "dumpsys", "window"))
    check_animation_scales(_read_animation_scales(serial))
    post_refresh_hz = parse_refresh_rate_from_dumpsys(_run_adb(serial, "shell", "dumpsys", "display"))
    if abs(post_refresh_hz - expected_refresh_hz) > 0.5:
        raise RuntimeError(f"Display refresh rate drifted ({expected_refresh_hz}Hz -> {post_refresh_hz}Hz).")
    return {"refresh_hz": post_refresh_hz, "battery_temp_c": parse_battery_temp_c_from_dumpsys(_run_adb(serial, "shell", "dumpsys", "battery"))}


def _clean_perf_trials_dir(serial: str | None, package: str) -> None:
    """Clean ONLY perf_trials under external app files dir (NEVER `pm clear`)."""
    remote_dir = f"/sdcard/Android/data/{package}/files/perf_trials"
    _run_adb(serial, "shell", "rm", "-rf", remote_dir)


def _collect_single_trial(
    *,
    serial: str | None,
    package: str,
    activity: str,
    scenario: str,
    trial_id: str,
    launch_mode: str,
    run_id: str,
    environment_tier: str,
    build_profile: str,
    fixture_id: str,
    fixture_book_id: str | None,
    expected_app_version_name: str,
    expected_app_version_code: int,
    trial_timeout_sec: float,
    cooldown_sec: float,
) -> dict[str, Any]:
    pid_before: int | None = None
    if launch_mode == "cold":
        _run_adb(serial, "shell", "am", "force-stop", package)
        time.sleep(max(0.8, cooldown_sec))
    elif launch_mode == "warm":
        if cooldown_sec > 0:
            time.sleep(cooldown_sec)
        pid_before = _get_process_pid(serial, package)
        if pid_before is None:
            raise RuntimeError(f"Warm trial {trial_id} requires an already-running process for {package!r}; refusing cold fallback.")
    else:
        raise ValueError(f"Unsupported launch_mode: {launch_mode!r}")

    _run_adb(serial, "logcat", "-c")
    am_args = ["shell", "am", "start", "-W"]
    if launch_mode == "warm":
        am_args.extend(["-f", "0x20000000"])
    am_args.extend(
        [
            "-n", f"{package}/{activity}",
            "--es", "perf_scenario", scenario,
            "--es", "perf_trial_id", trial_id,
            "--es", "perf_launch_mode", launch_mode,
            "--es", "perf_run_id", run_id,
            "--es", "perf_environment_tier", environment_tier,
            "--es", "perf_fixture_id", fixture_id,
            "--ez", "perf_auto_trigger", "true",
            "--ez", "perf_external_adb", "true",
        ]
    )
    if fixture_book_id:
        am_args.extend(["--es", "perf_fixture_book_id", fixture_book_id])
    start_out = _run_adb(serial, *am_args)
    if re.search(r"(?m)^Error:", start_out):
        raise RuntimeError(f"am start failed for {trial_id}: {start_out}")

    deadline = time.monotonic() + trial_timeout_sec
    done_marker = f"PERF_TRIAL_DONE mode={launch_mode} scenario={scenario} trial_id={trial_id}"
    remote_path: str | None = None
    while time.monotonic() < deadline:
        logs = _run_adb(serial, "logcat", "-d", "-s", "ColdAnimPerf:I", "ColdAnimPerf:E")
        for line in logs.splitlines():
            if "PERF_TRIAL_FAILED" in line and (f"trial_id={trial_id}" in line or f"scenario={scenario}" in line):
                raise RuntimeError(f"Device reported trial failure: {line.strip()}")
            if done_marker in line:
                m = re.search(r"file=(\S+)", line)
                if m:
                    remote_path = m.group(1)
                    break
        if remote_path:
            break
        time.sleep(0.35)

    if not remote_path:
        raise TimeoutError(f"Timed out waiting for {done_marker}")

    if launch_mode == "warm":
        pid_after = _get_process_pid(serial, package)
        if pid_after is None or pid_after != pid_before:
            raise RuntimeError(f"Warm trial {trial_id} process restarted/exited (pid {pid_before} -> {pid_after}).")

    dumpsys_pss = parse_total_pss_mb_from_dumpsys(_run_adb(serial, "shell", "dumpsys", "meminfo", package))
    trial = json.loads(_run_adb(serial, "shell", "cat", remote_path))
    trial["peak_pss_mb"] = resolve_peak_pss_mb(trial.get("peak_pss_mb"), dumpsys_pss)
    validate_recorded_trial(
        trial,
        scenario=scenario,
        launch_mode=launch_mode,
        expected_build_profile=build_profile,
        expected_fixture_id=fixture_id,
        expected_app_version_name=expected_app_version_name,
        expected_app_version_code=expected_app_version_code,
        expected_fixture_book_id=fixture_book_id,
        expected_trial_id=trial_id,
        require_transition_completed=True,
    )
    return trial


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Collect real Android cold-start animation benchmark trials over ADB."
    )
    parser.add_argument("--run-id", required=True, help="Run identifier (e.g. v4-22e3b3a or v5-reviewed)")
    parser.add_argument("--output", required=True, help="Output JSON path for cold trials")
    parser.add_argument("--warm-output", default="", help="Optional separate JSON path for warm trials")
    parser.add_argument("--package", default=DEFAULT_PACKAGE, help="Android applicationId")
    parser.add_argument("--activity", default=DEFAULT_ACTIVITY, help="Launchable Activity class")
    parser.add_argument("--serial", default=None, help="Optional ADB device serial")
    parser.add_argument(
        "--environment-tier",
        choices=("production", "proxy"),
        default="production",
        help="production for real Android phone, proxy for controlled Android emulator",
    )
    parser.add_argument(
        "--build-profile",
        default="benchmark-release",
        help="Fixed build profile tag (use benchmark-release for non-debuggable R8 benchmark APK)",
    )
    parser.add_argument("--fixture-id", default=DEFAULT_FIXTURE_ID, help="Fixed book/fixture identifier")
    parser.add_argument("--fixture-book-id", default="", help="Optional deterministic builtin_ book ID override")
    parser.add_argument("--trials", type=int, default=10, help="Cold trials per scenario (>= 10)")
    parser.add_argument("--warm-trials", type=int, default=0, help="Optional warm trials per scenario")
    parser.add_argument("--trial-timeout", type=float, default=20.0, help="Per-trial timeout seconds")
    parser.add_argument("--cooldown-sec", type=float, default=1.0, help="Thermal/GC cooldown seconds between trials")
    parser.add_argument("--commit-sha", default="", help="Optional git commit SHA override")
    parser.add_argument(
        "--unit-test-xml-dir",
        default="app/build/test-results/testDebugUnitTest",
        help="Directory containing Gradle JUnit XML reports",
    )
    parser.add_argument(
        "--max-test-xml-age-min",
        type=float,
        default=DEFAULT_MAX_TEST_XML_AGE_MIN,
        help=f"Max age in minutes for JUnit XML freshness check (default: {DEFAULT_MAX_TEST_XML_AGE_MIN})",
    )
    parser.add_argument("--visual-gates-passed", action="store_true", help="Mark visual/semantic gates verified")
    args = parser.parse_args(argv)

    if args.trials < 10:
        print("Error: --trials must be >= 10 per frozen scoring protocol.", file=sys.stderr)
        return 2
    if args.warm_trials < 0:
        print("Error: --warm-trials must be >= 0.", file=sys.stderr)
        return 2
    if args.warm_trials > 0 and not args.warm_output:
        print("Error: --warm-output is required when --warm-trials > 0.", file=sys.stderr)
        return 2
    if args.environment_tier == "production" and args.build_profile.strip().lower() != "benchmark-release":
        print("Error: --environment-tier production requires --build-profile benchmark-release.", file=sys.stderr)
        return 2
    fixture_id = validate_fixture_id(args.fixture_id)
    fixture_book_id = validate_fixture_book_id(args.fixture_book_id, required=False)

    env_pre = _verify_device_environment(
        args.serial,
        args.package,
        environment_tier=args.environment_tier,
        build_profile=args.build_profile,
    )
    fingerprint = env_pre["fingerprint"]
    refresh_hz = env_pre["refresh_hz"]
    anim_scale = env_pre["anim_scale"]
    passed, failed = parse_gradle_unit_test_results(
        args.unit_test_xml_dir,
        max_age_minutes=args.max_test_xml_age_min,
    )
    commit_sha = args.commit_sha or _detect_git_commit()
    source = "android_emulator_framemetrics" if args.environment_tier == "proxy" else "android_framemetrics"

    # Clean ONLY perf_trials directory (NEVER pm clear)
    _clean_perf_trials_dir(args.serial, args.package)

    cold_by_sc: dict[str, list[dict[str, Any]]] = {sc: [] for sc in REQUIRED_SCENARIOS}
    for idx in range(args.trials):
        for sc in REQUIRED_SCENARIOS:
            tid = f"{sc}_t{idx:02d}"
            trial = _collect_single_trial(
                serial=args.serial,
                package=args.package,
                activity=args.activity,
                scenario=sc,
                trial_id=tid,
                launch_mode="cold",
                run_id=args.run_id,
                environment_tier=args.environment_tier,
                build_profile=args.build_profile,
                fixture_id=fixture_id,
                fixture_book_id=fixture_book_id,
                expected_app_version_name=env_pre["version_name"],
                expected_app_version_code=env_pre["version_code"],
                trial_timeout_sec=args.trial_timeout,
                cooldown_sec=args.cooldown_sec,
            )
            cold_by_sc[sc].append(trial)
            print(
                f"[cold] {tid}: frames={len(trial['frame_durations_ms'])} "
                f"dropped={trial.get('dropped_deadline_frames', 0)} "
                f"resp={trial['first_presented_response_ms']}ms launch={trial['launch_readiness_ms']}ms "
                f"dur={trial.get('actual_animation_duration_ms', 0)}ms"
            )

    env_post_cold = _verify_post_run_environment(
        args.serial,
        expected_fingerprint=fingerprint,
        expected_refresh_hz=refresh_hz,
    )
    battery_temp_end_c = env_post_cold["battery_temp_c"]

    cold_payload = assemble_run_payload(
        run_id=args.run_id,
        build_profile=args.build_profile,
        environment_tier=args.environment_tier,
        device_fingerprint=fingerprint,
        refresh_rate_hz=refresh_hz,
        fixture_id=fixture_id,
        fixture_book_id=fixture_book_id,
        launch_mode="cold",
        measurement_source=source,
        trials_by_scenario=cold_by_sc,
        unit_tests_passed=passed,
        unit_tests_failed=failed,
        visual_semantic_gates_passed=args.visual_gates_passed,
        quality_gates_verified=args.visual_gates_passed and failed == 0 and passed >= 257,
        animation_duration_scale=anim_scale,
        commit_sha=commit_sha,
        app_version_name=env_pre["version_name"],
        app_version_code=env_pre["version_code"],
        battery_temp_start_c=env_pre["battery_temp_c"],
        battery_temp_end_c=battery_temp_end_c,
    )
    out_path = Path(args.output)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps(cold_payload, indent=2), encoding="utf-8")
    print(f"Wrote cold benchmark JSON: {out_path}")

    if args.warm_trials > 0 and args.warm_output:
        warm_book_id = fixture_book_id or cold_payload.get("fixture_book_id")
        warm_by_sc: dict[str, list[dict[str, Any]]] = {sc: [] for sc in REQUIRED_SCENARIOS}
        for idx in range(args.warm_trials):
            for sc in REQUIRED_SCENARIOS:
                tid = f"{sc}_w{idx:02d}"
                trial = _collect_single_trial(
                    serial=args.serial,
                    package=args.package,
                    activity=args.activity,
                    scenario=sc,
                    trial_id=tid,
                    launch_mode="warm",
                    run_id=f"{args.run_id}-warm",
                    environment_tier=args.environment_tier,
                    build_profile=args.build_profile,
                    fixture_id=fixture_id,
                    fixture_book_id=warm_book_id,
                    expected_app_version_name=env_pre["version_name"],
                    expected_app_version_code=env_pre["version_code"],
                    trial_timeout_sec=args.trial_timeout,
                    cooldown_sec=args.cooldown_sec,
                )
                warm_by_sc[sc].append(trial)
        env_post_warm = _verify_post_run_environment(
            args.serial,
            expected_fingerprint=fingerprint,
            expected_refresh_hz=refresh_hz,
        )
        battery_temp_end_c = env_post_warm["battery_temp_c"]
        warm_payload = assemble_run_payload(
            run_id=f"{args.run_id}-warm",
            build_profile=args.build_profile,
            environment_tier=args.environment_tier,
            device_fingerprint=fingerprint,
            refresh_rate_hz=refresh_hz,
            fixture_id=fixture_id,
            fixture_book_id=warm_book_id,
            launch_mode="warm",
            measurement_source=source,
            trials_by_scenario=warm_by_sc,
            unit_tests_passed=passed,
            unit_tests_failed=failed,
            visual_semantic_gates_passed=args.visual_gates_passed,
            quality_gates_verified=args.visual_gates_passed and failed == 0 and passed >= 257,
            animation_duration_scale=anim_scale,
            commit_sha=commit_sha,
            app_version_name=env_pre["version_name"],
            app_version_code=env_pre["version_code"],
            battery_temp_start_c=env_pre["battery_temp_c"],
            battery_temp_end_c=battery_temp_end_c,
        )
        warm_path = Path(args.warm_output)
        warm_path.parent.mkdir(parents=True, exist_ok=True)
        warm_path.write_text(json.dumps(warm_payload, indent=2), encoding="utf-8")
        print(f"Wrote separate warm benchmark JSON: {warm_path}")

    return 0


if __name__ == "__main__":
    sys.exit(main())
