#!/usr/bin/env python3
"""Deterministic cold-animation performance scorer for Android V4 vs V5 candidates.

Standard library only (Python 3.10+). Evaluates paired cold-start animation
benchmark trials collected from real Android FrameMetrics, Perfetto, or
controlled Android emulator sources.
"""

from __future__ import annotations

import argparse
import json
import math
import statistics
import sys
from pathlib import Path
from typing import Any

SCORER_VERSION = "1.1.0"
FORMULA_ID = "v5-cold-anim-frozen-v1"
SUPPORTED_SCHEMA_VERSION = "1.1"
SUPPORTED_SCHEMA_VERSIONS: frozenset[str] = frozenset({"1.0", "1.1"})

REQUIRED_SCENARIOS: tuple[str, ...] = (
    "book_detail",
    "read_3d",
    "listen_swipe",
    "search_back",
    "player_expand",
)

REAL_MEASUREMENT_SOURCES: frozenset[str] = frozenset(
    {
        "android_framemetrics",
        "android_perfetto",
        "android_emulator_framemetrics",
        "android_emulator_perfetto",
    }
)
PRODUCTION_MEASUREMENT_SOURCES: frozenset[str] = frozenset(
    {
        "android_framemetrics",
        "android_perfetto",
    }
)
PRODUCTION_BUILD_PROFILES: frozenset[str] = frozenset(
    {
        "release",
        "release-benchmark",
        "benchmark-release",
    }
)
NON_PRODUCTION_FINGERPRINT_MARKERS: tuple[str, ...] = (
    ":userdebug/",
    ":eng/",
    ":dev/",
    ":test/",
    "test-keys",
    "dev-keys",
    "debug-keys",
)
NON_PRODUCTION_FINGERPRINT_SUFFIXES: tuple[str, ...] = (
    ":userdebug",
    ":eng",
    ":dev",
    ":test",
)
FIXTURE_MEASUREMENT_SOURCE = "synthetic_fixture"
ALLOWED_ENVIRONMENT_TIERS: frozenset[str] = frozenset({"production", "proxy"})
ALLOWED_LAUNCH_MODES: frozenset[str] = frozenset({"cold", "warm"})

MIN_TRIALS_PER_SCENARIO = 10
MAX_TRIALS_PER_SCENARIO = 10000
MIN_FRAMES_PER_TRIAL = 5
MAX_FRAMES_PER_TRIAL = 10000
MIN_REFRESH_RATE_HZ = 30.0
MAX_REFRESH_RATE_HZ = 240.0
MAX_FRAME_DURATION_MS = 10000.0
MIN_EXPECTED_ANIMATION_DURATION_MS = 50.0
MAX_EXPECTED_ANIMATION_DURATION_MS = 10000.0
MIN_ACTUAL_DURATION_RATIO = 0.65
MAX_ACTUAL_DURATION_RATIO = 4.0
MIN_PAIRED_ACTUAL_DURATION_RATIO = 0.85
MAX_LATENCY_MS = 60000.0
MAX_CPU_MS = 600000.0
MAX_PSS_MB = 65536.0
MIN_UNIT_TESTS_PASSED = 257

# Frozen score weights (sum = 1.0)
WEIGHT_SMOOTHNESS = 0.50
WEIGHT_LATENCY = 0.25
WEIGHT_CPU = 0.15
WEIGHT_MEMORY = 0.10

# Smoothness internal weights (sum = 1.0)
SMOOTHNESS_W_MISS = 0.40
SMOOTHNESS_W_P95 = 0.25
SMOOTHNESS_W_P99 = 0.20
SMOOTHNESS_W_WORST = 0.15

# Latency internal weights (sum = 1.0)
LATENCY_W_RESPONSE = 0.55
LATENCY_W_LAUNCH = 0.45

# Conservative improvement/regression and jank guardrail thresholds
MIN_IMPROVEMENT_DELTA = 1.5
MIN_REGRESSION_DELTA = 1.0
MIN_NOISE_FLOOR = 0.5
MAX_SCENARIO_REGRESSION_FOR_IMPROVED = -1.0

MAX_SMOOTHNESS_DROP_PTS = 2.0
MAX_MISS_RATE_INCREASE = 0.015
MAX_P99_RATIO_INCREASE = 0.15
MAX_WORST_RATIO_INCREASE = 0.30
DURATION_MATCH_TOLERANCE_MS = 1e-6

# Two-sided 95% Student-t critical values by degrees of freedom (df = n - 1)
_T_CRIT_95: dict[int, float] = {
    9: 2.262,
    10: 2.228,
    11: 2.201,
    12: 2.179,
    13: 2.160,
    14: 2.145,
    15: 2.131,
    16: 2.120,
    17: 2.110,
    18: 2.101,
    19: 2.093,
    20: 2.086,
    21: 2.080,
    22: 2.074,
    23: 2.069,
    24: 2.064,
    25: 2.060,
    26: 2.056,
    27: 2.052,
    28: 2.048,
    29: 2.045,
    30: 2.042,
}


class ValidationError(ValueError):
    """Raised when benchmark input fails schema, integrity, or gate checks."""

    def __init__(self, errors: list[str]) -> None:
        self.errors = errors
        super().__init__("; ".join(errors))


def _is_number(value: Any) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool)


def _is_int(value: Any) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_number(value: Any) -> bool:
    return _is_number(value) and math.isfinite(float(value))


def _reject_json_constant(constant: str) -> Any:
    raise ValueError(f"Invalid JSON constant not allowed: {constant}")


def load_json_file(path: str | Path) -> dict[str, Any]:
    """Load a JSON object strictly rejecting NaN/Infinity constants."""
    raw_text = Path(path).read_text(encoding="utf-8")
    return parse_json_text(raw_text)


def parse_json_text(raw_text: str) -> dict[str, Any]:
    """Parse JSON text strictly rejecting NaN/Infinity constants."""
    data = json.loads(raw_text, parse_constant=_reject_json_constant)
    if not isinstance(data, dict):
        raise ValueError("Top-level JSON document must be an object")
    return data


def _percentile(values: list[float], pct: float) -> float:
    """Linear-interpolated percentile for a non-empty list of finite floats."""
    ordered = sorted(values)
    n = len(ordered)
    if n == 1:
        return ordered[0]
    rank = (pct / 100.0) * (n - 1)
    low = int(math.floor(rank))
    high = int(math.ceil(rank))
    if low == high:
        return ordered[low]
    frac = rank - low
    return ordered[low] + frac * (ordered[high] - ordered[low])


def _t_critical_95(df: int) -> float:
    if df <= 9:
        return _T_CRIT_95[9]
    if df <= 30:
        return _T_CRIT_95[df]
    return 1.960


def _clamp_score(value: float) -> float:
    return max(0.0, min(100.0, value))


def _smoothness_subscore(
    miss_rate: float,
    p95_ratio: float,
    p99_ratio: float,
    worst_ratio: float,
) -> float:
    miss_score = 100.0 * math.exp(-4.0 * max(0.0, miss_rate))
    p95_score = 100.0 * math.exp(-(1.5 * max(0.0, p95_ratio - 1.0) + 0.10 * max(0.0, p95_ratio)))
    p99_score = 100.0 * math.exp(-(1.0 * max(0.0, p99_ratio - 1.0) + 0.08 * max(0.0, p99_ratio)))
    worst_score = 100.0 * math.exp(-(0.6 * max(0.0, worst_ratio - 1.0) + 0.05 * max(0.0, worst_ratio)))
    total = (
        SMOOTHNESS_W_MISS * miss_score
        + SMOOTHNESS_W_P95 * p95_score
        + SMOOTHNESS_W_P99 * p99_score
        + SMOOTHNESS_W_WORST * worst_score
    )
    return _clamp_score(total)


def _latency_subscore(first_response_ms: float, launch_readiness_ms: float) -> float:
    response_score = 100.0 * math.exp(-max(0.0, first_response_ms) / 300.0)
    launch_score = 100.0 * math.exp(-max(0.0, launch_readiness_ms) / 800.0)
    return _clamp_score(LATENCY_W_RESPONSE * response_score + LATENCY_W_LAUNCH * launch_score)


def _relative_resource_subscore(candidate_val: float, baseline_val: float) -> float:
    if baseline_val <= 0.0:
        if candidate_val <= 0.0:
            return 75.0
        return 0.0
    ratio = max(0.0, candidate_val) / baseline_val
    return _clamp_score(100.0 / (1.0 + (1.0 / 3.0) * (ratio * ratio)))


def _validate_non_empty_str(obj: dict[str, Any], key: str, prefix: str, errors: list[str]) -> str:
    val = obj.get(key)
    if not isinstance(val, str) or not val.strip():
        errors.append(f"{prefix}.{key} must be a non-empty string")
        return ""
    return val.strip()


def _is_production_eligible_fingerprint(fingerprint: str) -> bool:
    fp = fingerprint.strip().lower()
    if not fp:
        return False
    if any(marker in fp for marker in NON_PRODUCTION_FINGERPRINT_MARKERS):
        return False
    if fp.endswith(NON_PRODUCTION_FINGERPRINT_SUFFIXES):
        return False
    return True


def _validate_quality_gates(
    gates: Any,
    prefix: str,
    errors: list[str],
) -> None:
    if not isinstance(gates, dict):
        errors.append(f"{prefix}.quality_gates must be an object")
        return

    scale = gates.get("animation_duration_scale")
    if not _is_finite_number(scale) or abs(float(scale) - 1.0) > 1e-6:
        errors.append(f"{prefix}.quality_gates.animation_duration_scale must be 1.0")

    for bool_key in (
        "motion_enabled",
        "transitions_intact",
        "visual_semantic_gates_passed",
        "quality_gates_verified",
    ):
        val = gates.get(bool_key)
        if val is not True:
            errors.append(f"{prefix}.quality_gates.{bool_key} must be true")

    passed = gates.get("unit_tests_passed")
    if not _is_int(passed) or passed < MIN_UNIT_TESTS_PASSED:
        errors.append(
            f"{prefix}.quality_gates.unit_tests_passed must be an integer >= {MIN_UNIT_TESTS_PASSED}"
        )

    failed = gates.get("unit_tests_failed")
    if not _is_int(failed) or failed != 0:
        errors.append(f"{prefix}.quality_gates.unit_tests_failed must be 0")


def _validate_run(
    run: Any,
    role: str,
    allow_fixture: bool,
    errors: list[str],
) -> None:
    if not isinstance(run, dict):
        errors.append(f"{role} must be a JSON object")
        return

    schema_ver = run.get("schema_version")
    if schema_ver not in SUPPORTED_SCHEMA_VERSIONS:
        errors.append(
            f"{role}.schema_version must be one of {sorted(SUPPORTED_SCHEMA_VERSIONS)}"
        )

    _validate_non_empty_str(run, "run_id", role, errors)
    _validate_non_empty_str(run, "build_profile", role, errors)
    _validate_non_empty_str(run, "device_fingerprint", role, errors)
    _validate_non_empty_str(run, "fixture_id", role, errors)

    env_tier = run.get("environment_tier")
    if env_tier not in ALLOWED_ENVIRONMENT_TIERS:
        errors.append(
            f"{role}.environment_tier must be one of {sorted(ALLOWED_ENVIRONMENT_TIERS)}"
        )

    launch_mode = run.get("launch_mode")
    if launch_mode not in ALLOWED_LAUNCH_MODES:
        errors.append(f"{role}.launch_mode must be one of {sorted(ALLOWED_LAUNCH_MODES)}")
    elif launch_mode != "cold":
        errors.append(f"{role}.launch_mode must be 'cold' for cold-animation scoring")

    refresh_rate = run.get("refresh_rate_hz")
    if (
        not _is_finite_number(refresh_rate)
        or float(refresh_rate) < MIN_REFRESH_RATE_HZ
        or float(refresh_rate) > MAX_REFRESH_RATE_HZ
    ):
        errors.append(
            f"{role}.refresh_rate_hz must be a finite number in "
            f"[{MIN_REFRESH_RATE_HZ}, {MAX_REFRESH_RATE_HZ}]"
        )

    source = run.get("measurement_source")
    is_synthetic = run.get("is_synthetic")
    if not isinstance(is_synthetic, bool):
        errors.append(f"{role}.is_synthetic must be a boolean")

    if source in REAL_MEASUREMENT_SOURCES:
        if is_synthetic is True:
            errors.append(f"{role} claims real measurement_source '{source}' with is_synthetic=true")
    elif source == FIXTURE_MEASUREMENT_SOURCE:
        if not allow_fixture:
            errors.append(
                f"{role}.measurement_source '{FIXTURE_MEASUREMENT_SOURCE}' is forbidden outside --fixture mode"
            )
    else:
        errors.append(
            f"{role}.measurement_source '{source}' is unknown; allowed real sources: "
            f"{sorted(REAL_MEASUREMENT_SOURCES)}"
        )

    if is_synthetic is True and not allow_fixture:
        errors.append(f"{role}.is_synthetic=true is forbidden outside --fixture mode")

    _validate_quality_gates(run.get("quality_gates"), role, errors)

    scenarios = run.get("scenarios")
    if not isinstance(scenarios, dict):
        errors.append(f"{role}.scenarios must be an object")
        return

    for scenario_name in REQUIRED_SCENARIOS:
        if scenario_name not in scenarios:
            errors.append(f"{role}.scenarios missing required scenario '{scenario_name}'")
            continue
        sc_obj = scenarios[scenario_name]
        sc_prefix = f"{role}.scenarios.{scenario_name}"
        if not isinstance(sc_obj, dict):
            errors.append(f"{sc_prefix} must be an object")
            continue

        exp_dur = sc_obj.get("expected_animation_duration_ms")
        exp_dur_valid = (
            _is_finite_number(exp_dur)
            and MIN_EXPECTED_ANIMATION_DURATION_MS <= float(exp_dur) <= MAX_EXPECTED_ANIMATION_DURATION_MS
        )
        if not exp_dur_valid:
            errors.append(
                f"{sc_prefix}.expected_animation_duration_ms must be a finite number in "
                f"[{MIN_EXPECTED_ANIMATION_DURATION_MS}, {MAX_EXPECTED_ANIMATION_DURATION_MS}]"
            )

        trials = sc_obj.get("trials")
        if not isinstance(trials, list):
            errors.append(f"{sc_prefix}.trials must be a list")
            continue

        if len(trials) < MIN_TRIALS_PER_SCENARIO or len(trials) > MAX_TRIALS_PER_SCENARIO:
            errors.append(
                f"{sc_prefix}.trials count {len(trials)} outside plausible range "
                f"[{MIN_TRIALS_PER_SCENARIO}, {MAX_TRIALS_PER_SCENARIO}]"
            )

        seen_ids: set[str] = set()
        for idx, trial in enumerate(trials):
            t_prefix = f"{sc_prefix}.trials[{idx}]"
            if not isinstance(trial, dict):
                errors.append(f"{t_prefix} must be an object")
                continue

            tid = _validate_non_empty_str(trial, "trial_id", t_prefix, errors)
            if tid:
                if tid in seen_ids:
                    errors.append(f"{t_prefix}.trial_id '{tid}' is duplicated in scenario '{scenario_name}'")
                seen_ids.add(tid)

            if trial.get("force_stopped") is not True:
                errors.append(f"{t_prefix}.force_stopped must be true for cold-animation measurement")
            if trial.get("measured_launch_through_gesture") is not True:
                errors.append(
                    f"{t_prefix}.measured_launch_through_gesture must be true"
                )

            frames = trial.get("frame_durations_ms")
            if not isinstance(frames, list):
                errors.append(f"{t_prefix}.frame_durations_ms must be a list")
            else:
                if len(frames) < MIN_FRAMES_PER_TRIAL or len(frames) > MAX_FRAMES_PER_TRIAL:
                    errors.append(
                        f"{t_prefix}.frame_durations_ms length {len(frames)} outside plausible range "
                        f"[{MIN_FRAMES_PER_TRIAL}, {MAX_FRAMES_PER_TRIAL}]"
                    )
                for f_idx, f_val in enumerate(frames):
                    if (
                        not _is_finite_number(f_val)
                        or float(f_val) <= 0.0
                        or float(f_val) > MAX_FRAME_DURATION_MS
                    ):
                        errors.append(
                            f"{t_prefix}.frame_durations_ms[{f_idx}] must be a finite number in "
                            f"(0, {MAX_FRAME_DURATION_MS}]"
                        )
                        break

                # Optional platform deadline evidence validation
                has_total = "total_frames_displayed" in trial and trial["total_frames_displayed"] is not None
                has_dropped = "dropped_deadline_frames" in trial and trial["dropped_deadline_frames"] is not None
                if has_total != has_dropped:
                    errors.append(
                        f"{t_prefix} must provide both total_frames_displayed and dropped_deadline_frames together"
                    )
                elif has_total and has_dropped:
                    total_f = trial["total_frames_displayed"]
                    dropped_f = trial["dropped_deadline_frames"]
                    if not _is_int(total_f) or total_f < len(frames) or total_f > MAX_FRAMES_PER_TRIAL:
                        errors.append(
                            f"{t_prefix}.total_frames_displayed must be an int in [{len(frames)}, {MAX_FRAMES_PER_TRIAL}]"
                        )
                    if not _is_int(dropped_f) or dropped_f < 0 or (_is_int(total_f) and dropped_f > total_f):
                        errors.append(
                            f"{t_prefix}.dropped_deadline_frames must be an int in [0, total_frames_displayed]"
                        )

            if schema_ver == SUPPORTED_SCHEMA_VERSION:
                if trial.get("transition_completed") is not True:
                    errors.append(
                        f"{t_prefix}.transition_completed must be true for schema_version '{SUPPORTED_SCHEMA_VERSION}'"
                    )
                actual_dur = trial.get("actual_animation_duration_ms")
                if actual_dur is None or not _is_finite_number(actual_dur) or float(actual_dur) <= 0.0:
                    errors.append(
                        f"{t_prefix}.actual_animation_duration_ms must be a finite positive number "
                        f"for schema_version '{SUPPORTED_SCHEMA_VERSION}'"
                    )
                elif exp_dur_valid:
                    min_plausible = MIN_ACTUAL_DURATION_RATIO * float(exp_dur)
                    max_plausible = MAX_ACTUAL_DURATION_RATIO * float(exp_dur)
                    if float(actual_dur) < min_plausible or float(actual_dur) > max_plausible:
                        errors.append(
                            f"{t_prefix}.actual_animation_duration_ms ({actual_dur}) outside plausible range "
                            f"[{min_plausible:.2f}, {max_plausible:.2f}] for expected {exp_dur}ms"
                        )
            else:
                if "transition_completed" in trial and trial["transition_completed"] is not True:
                    errors.append(f"{t_prefix}.transition_completed must be true when provided")

                if "actual_animation_duration_ms" in trial and trial["actual_animation_duration_ms"] is not None:
                    actual_dur = trial["actual_animation_duration_ms"]
                    if not _is_finite_number(actual_dur) or float(actual_dur) <= 0.0:
                        errors.append(f"{t_prefix}.actual_animation_duration_ms must be a finite positive number")
                    elif exp_dur_valid:
                        min_plausible = MIN_ACTUAL_DURATION_RATIO * float(exp_dur)
                        max_plausible = MAX_ACTUAL_DURATION_RATIO * float(exp_dur)
                        if float(actual_dur) < min_plausible or float(actual_dur) > max_plausible:
                            errors.append(
                                f"{t_prefix}.actual_animation_duration_ms ({actual_dur}) outside plausible range "
                                f"[{min_plausible:.2f}, {max_plausible:.2f}] for expected {exp_dur}ms"
                            )

            for key, min_exclusive, max_val in (
                ("first_presented_response_ms", True, MAX_LATENCY_MS),
                ("launch_readiness_ms", True, MAX_LATENCY_MS),
                ("process_cpu_ms", True, MAX_CPU_MS),
                ("peak_pss_mb", True, MAX_PSS_MB),
            ):
                val = trial.get(key)
                if not _is_finite_number(val):
                    errors.append(f"{t_prefix}.{key} must be a finite number")
                    continue
                fval = float(val)
                if (min_exclusive and fval <= 0.0) or (not min_exclusive and fval < 0.0) or fval > max_val:
                    bound = "(0" if min_exclusive else "[0"
                    errors.append(f"{t_prefix}.{key} must be in {bound}, {max_val}]")


def _validate_pair_compatibility(
    baseline: dict[str, Any],
    candidate: dict[str, Any],
    errors: list[str],
) -> None:
    for field in (
        "schema_version",
        "build_profile",
        "environment_tier",
        "device_fingerprint",
        "fixture_id",
        "launch_mode",
        "measurement_source",
    ):
        if baseline.get(field) != candidate.get(field):
            errors.append(
                f"Metadata mismatch on '{field}': baseline={baseline.get(field)!r}, "
                f"candidate={candidate.get(field)!r}"
            )

    b_hz = baseline.get("refresh_rate_hz")
    c_hz = candidate.get("refresh_rate_hz")
    if _is_finite_number(b_hz) and _is_finite_number(c_hz):
        if abs(float(b_hz) - float(c_hz)) > 1e-6:
            errors.append(
                f"Metadata mismatch on 'refresh_rate_hz': baseline={b_hz!r}, candidate={c_hz!r}"
            )

    b_scenarios = baseline.get("scenarios")
    c_scenarios = candidate.get("scenarios")
    if not isinstance(b_scenarios, dict) or not isinstance(c_scenarios, dict):
        return

    for sc in REQUIRED_SCENARIOS:
        b_sc = b_scenarios.get(sc)
        c_sc = c_scenarios.get(sc)
        if not isinstance(b_sc, dict) or not isinstance(c_sc, dict):
            continue
        b_dur = b_sc.get("expected_animation_duration_ms")
        c_dur = c_sc.get("expected_animation_duration_ms")
        if _is_finite_number(b_dur) and _is_finite_number(c_dur):
            if abs(float(b_dur) - float(c_dur)) > DURATION_MATCH_TOLERANCE_MS:
                errors.append(
                    f"Animation duration changed in scenario '{sc}': "
                    f"baseline={b_dur}ms, candidate={c_dur}ms"
                )

        b_trials = b_sc.get("trials")
        c_trials = c_sc.get("trials")
        if isinstance(b_trials, list) and isinstance(c_trials, list):
            b_ids = [t.get("trial_id") for t in b_trials if isinstance(t, dict)]
            c_ids = [t.get("trial_id") for t in c_trials if isinstance(t, dict)]
            if set(b_ids) != set(c_ids):
                errors.append(
                    f"Paired trial_id set mismatch in scenario '{sc}': "
                    f"baseline_count={len(b_ids)}, candidate_count={len(c_ids)}"
                )
            elif len(b_ids) == len(set(b_ids)) and len(c_ids) == len(set(c_ids)) and len(b_ids) > 0:
                b_map = {
                    t["trial_id"]: t
                    for t in b_trials
                    if isinstance(t, dict) and isinstance(t.get("trial_id"), str)
                }
                c_map = {
                    t["trial_id"]: t
                    for t in c_trials
                    if isinstance(t, dict) and isinstance(t.get("trial_id"), str)
                }
                b_actual_durs: list[float] = []
                c_actual_durs: list[float] = []
                for tid in sorted(b_map.keys()):
                    if tid not in c_map:
                        continue
                    bt = b_map[tid]
                    ct = c_map[tid]
                    b_has_deadline = (
                        bt.get("total_frames_displayed") is not None
                        or bt.get("dropped_deadline_frames") is not None
                    )
                    c_has_deadline = (
                        ct.get("total_frames_displayed") is not None
                        or ct.get("dropped_deadline_frames") is not None
                    )
                    if b_has_deadline != c_has_deadline:
                        errors.append(
                            f"Asymmetric platform deadline fields in scenario '{sc}' trial '{tid}': "
                            f"baseline_present={b_has_deadline}, candidate_present={c_has_deadline}"
                        )

                    b_act = bt.get("actual_animation_duration_ms")
                    c_act = ct.get("actual_animation_duration_ms")
                    if (
                        _is_finite_number(b_act)
                        and float(b_act) > 0.0
                        and _is_finite_number(c_act)
                        and float(c_act) > 0.0
                    ):
                        b_actual_durs.append(float(b_act))
                        c_actual_durs.append(float(c_act))

                if b_actual_durs and len(b_actual_durs) == len(b_map):
                    b_mean_dur = statistics.fmean(b_actual_durs)
                    c_mean_dur = statistics.fmean(c_actual_durs)
                    min_allowed = MIN_PAIRED_ACTUAL_DURATION_RATIO * b_mean_dur
                    if c_mean_dur < min_allowed:
                        errors.append(
                            f"Candidate shortened actual animation duration in scenario '{sc}': "
                            f"candidate_mean={c_mean_dur:.2f}ms < {MIN_PAIRED_ACTUAL_DURATION_RATIO:.2f}x "
                            f"baseline_mean={b_mean_dur:.2f}ms (min_allowed={min_allowed:.2f}ms)"
                        )


def _extract_trial_metrics(trial: dict[str, Any], period_ms: float) -> dict[str, float]:
    frames = [float(x) for x in trial["frame_durations_ms"]]
    computed_missed = sum(1 for d in frames if d > period_ms)
    computed_miss_rate = computed_missed / len(frames)

    total_disp = trial.get("total_frames_displayed")
    dropped_disp = trial.get("dropped_deadline_frames")
    if total_disp is not None and dropped_disp is not None:
        reported_miss_rate = float(dropped_disp) / float(total_disp)
        miss_rate = max(computed_miss_rate, reported_miss_rate)
    else:
        miss_rate = computed_miss_rate

    p95_ms = _percentile(frames, 95.0)
    p99_ms = _percentile(frames, 99.0)
    worst_ms = max(frames)
    return {
        "miss_rate": miss_rate,
        "p95_ms": p95_ms,
        "p99_ms": p99_ms,
        "worst_ms": worst_ms,
        "p95_ratio": p95_ms / period_ms,
        "p99_ratio": p99_ms / period_ms,
        "worst_ratio": worst_ms / period_ms,
        "first_presented_response_ms": float(trial["first_presented_response_ms"]),
        "launch_readiness_ms": float(trial["launch_readiness_ms"]),
        "process_cpu_ms": float(trial["process_cpu_ms"]),
        "peak_pss_mb": float(trial["peak_pss_mb"]),
    }


def _summarize_series(values: list[float]) -> dict[str, float]:
    return {
        "mean": round(statistics.fmean(values), 4),
        "median": round(statistics.median(values), 4),
        "stdev": round(statistics.stdev(values) if len(values) > 1 else 0.0, 4),
        "min": round(min(values), 4),
        "max": round(max(values), 4),
    }


def _aggregate_raw_stats(trial_metrics: list[dict[str, float]]) -> dict[str, Any]:
    keys = (
        "miss_rate",
        "p95_ms",
        "p99_ms",
        "worst_ms",
        "p95_ratio",
        "p99_ratio",
        "worst_ratio",
        "first_presented_response_ms",
        "launch_readiness_ms",
        "process_cpu_ms",
        "peak_pss_mb",
    )
    return {
        "trial_count": len(trial_metrics),
        "metrics": {k: _summarize_series([m[k] for m in trial_metrics]) for k in keys},
    }


def score_runs(
    baseline: dict[str, Any],
    candidate: dict[str, Any],
    *,  
    allow_fixture: bool = False,
) -> dict[str, Any]:
    """Validate and deterministically score a candidate run against a baseline run."""
    errors: list[str] = []
    _validate_run(baseline, "baseline", allow_fixture, errors)
    _validate_run(candidate, "candidate", allow_fixture, errors)
    _validate_pair_compatibility(baseline, candidate, errors)
    if errors:
        raise ValidationError(errors)

    refresh_rate_hz = float(baseline["refresh_rate_hz"])
    period_ms = 1000.0 / refresh_rate_hz

    scenario_results: dict[str, Any] = {}
    jank_guardrail_reasons: list[str] = []

    base_scenario_scores: list[float] = []
    cand_scenario_scores: list[float] = []
    base_smoothness_list: list[float] = []
    cand_smoothness_list: list[float] = []
    scenario_ci95_sq_sum = 0.0

    for sc in REQUIRED_SCENARIOS:
        b_trials_map = {t["trial_id"]: t for t in baseline["scenarios"][sc]["trials"]}
        c_trials_map = {t["trial_id"]: t for t in candidate["scenarios"][sc]["trials"]}
        ordered_ids = sorted(b_trials_map.keys())

        b_metrics_list = [_extract_trial_metrics(b_trials_map[tid], period_ms) for tid in ordered_ids]
        c_metrics_list = [_extract_trial_metrics(c_trials_map[tid], period_ms) for tid in ordered_ids]

        b_miss = statistics.fmean(m["miss_rate"] for m in b_metrics_list)
        b_p95_r = statistics.fmean(m["p95_ratio"] for m in b_metrics_list)
        b_p99_r = statistics.fmean(m["p99_ratio"] for m in b_metrics_list)
        b_worst_r = statistics.fmean(m["worst_ratio"] for m in b_metrics_list)
        b_resp = statistics.fmean(m["first_presented_response_ms"] for m in b_metrics_list)
        b_launch = statistics.fmean(m["launch_readiness_ms"] for m in b_metrics_list)
        b_cpu = statistics.fmean(m["process_cpu_ms"] for m in b_metrics_list)
        b_pss = statistics.fmean(m["peak_pss_mb"] for m in b_metrics_list)

        c_miss = statistics.fmean(m["miss_rate"] for m in c_metrics_list)
        c_p95_r = statistics.fmean(m["p95_ratio"] for m in c_metrics_list)
        c_p99_r = statistics.fmean(m["p99_ratio"] for m in c_metrics_list)
        c_worst_r = statistics.fmean(m["worst_ratio"] for m in c_metrics_list)
        c_resp = statistics.fmean(m["first_presented_response_ms"] for m in c_metrics_list)
        c_launch = statistics.fmean(m["launch_readiness_ms"] for m in c_metrics_list)
        c_cpu = statistics.fmean(m["process_cpu_ms"] for m in c_metrics_list)
        c_pss = statistics.fmean(m["peak_pss_mb"] for m in c_metrics_list)

        b_smooth = _smoothness_subscore(b_miss, b_p95_r, b_p99_r, b_worst_r)
        b_lat = _latency_subscore(b_resp, b_launch)
        b_cpu_score = _relative_resource_subscore(b_cpu, b_cpu)
        b_mem_score = _relative_resource_subscore(b_pss, b_pss)

        c_smooth = _smoothness_subscore(c_miss, c_p95_r, c_p99_r, c_worst_r)
        c_lat = _latency_subscore(c_resp, c_launch)
        c_cpu_raw = _relative_resource_subscore(c_cpu, b_cpu)
        c_mem_raw = _relative_resource_subscore(c_pss, b_pss)

        # Anti-gaming rule: resource cuts cannot offset smoothness regression.
        resource_bonus_blocked = c_smooth < b_smooth
        c_cpu_score = min(c_cpu_raw, b_cpu_score) if resource_bonus_blocked else c_cpu_raw
        c_mem_score = min(c_mem_raw, b_mem_score) if resource_bonus_blocked else c_mem_raw

        b_total = _clamp_score(
            WEIGHT_SMOOTHNESS * b_smooth
            + WEIGHT_LATENCY * b_lat
            + WEIGHT_CPU * b_cpu_score
            + WEIGHT_MEMORY * b_mem_score
        )
        c_total = _clamp_score(
            WEIGHT_SMOOTHNESS * c_smooth
            + WEIGHT_LATENCY * c_lat
            + WEIGHT_CPU * c_cpu_score
            + WEIGHT_MEMORY * c_mem_score
        )

        # Paired per-trial deltas for uncertainty / noise estimation
        paired_deltas: list[float] = []
        for bm, cm in zip(b_metrics_list, c_metrics_list):
            bt_s = _smoothness_subscore(bm["miss_rate"], bm["p95_ratio"], bm["p99_ratio"], bm["worst_ratio"])
            bt_l = _latency_subscore(bm["first_presented_response_ms"], bm["launch_readiness_ms"])
            bt_c = 75.0
            bt_m = 75.0
            bt_total = (
                WEIGHT_SMOOTHNESS * bt_s
                + WEIGHT_LATENCY * bt_l
                + WEIGHT_CPU * bt_c
                + WEIGHT_MEMORY * bt_m
            )

            ct_s = _smoothness_subscore(cm["miss_rate"], cm["p95_ratio"], cm["p99_ratio"], cm["worst_ratio"])
            ct_l = _latency_subscore(cm["first_presented_response_ms"], cm["launch_readiness_ms"])
            ct_c_raw = _relative_resource_subscore(cm["process_cpu_ms"], bm["process_cpu_ms"])
            ct_m_raw = _relative_resource_subscore(cm["peak_pss_mb"], bm["peak_pss_mb"])
            ct_c = min(ct_c_raw, bt_c) if ct_s < bt_s else ct_c_raw
            ct_m = min(ct_m_raw, bt_m) if ct_s < bt_s else ct_m_raw
            ct_total = (
                WEIGHT_SMOOTHNESS * ct_s
                + WEIGHT_LATENCY * ct_l
                + WEIGHT_CPU * ct_c
                + WEIGHT_MEMORY * ct_m
            )
            paired_deltas.append(ct_total - bt_total)

        n_trials = len(paired_deltas)
        delta_stdev = statistics.stdev(paired_deltas) if n_trials > 1 else 0.0
        sem = delta_stdev / math.sqrt(n_trials)
        ci95_half = _t_critical_95(n_trials - 1) * sem
        scenario_ci95_sq_sum += ci95_half * ci95_half

        # Check jank regression guardrails
        if (b_smooth - c_smooth) > MAX_SMOOTHNESS_DROP_PTS:
            jank_guardrail_reasons.append(
                f"{sc}: smoothness dropped by {b_smooth - c_smooth:.2f} pts (> {MAX_SMOOTHNESS_DROP_PTS})"
            )
        if (c_miss - b_miss) > MAX_MISS_RATE_INCREASE:
            jank_guardrail_reasons.append(
                f"{sc}: deadline miss rate increased by {(c_miss - b_miss) * 100:.2f}% "
                f"(> {MAX_MISS_RATE_INCREASE * 100:.2f}%)"
            )
        if (c_p99_r - b_p99_r) > MAX_P99_RATIO_INCREASE:
            jank_guardrail_reasons.append(
                f"{sc}: p99 frame ratio increased by {c_p99_r - b_p99_r:.3f}x (> {MAX_P99_RATIO_INCREASE}x)"
            )
        if (c_worst_r - b_worst_r) > MAX_WORST_RATIO_INCREASE:
            jank_guardrail_reasons.append(
                f"{sc}: worst frame ratio increased by {c_worst_r - b_worst_r:.3f}x (> {MAX_WORST_RATIO_INCREASE}x)"
            )

        base_scenario_scores.append(b_total)
        cand_scenario_scores.append(c_total)
        base_smoothness_list.append(b_smooth)
        cand_smoothness_list.append(c_smooth)

        scenario_results[sc] = {
            "baseline_score": round(b_total, 4),
            "candidate_score": round(c_total, 4),
            "delta": round(c_total - b_total, 4),
            "ci95_half_width": round(ci95_half, 4),
            "resource_bonus_blocked": resource_bonus_blocked,
            "subscores": {
                "baseline": {
                    "smoothness": round(b_smooth, 4),
                    "latency": round(b_lat, 4),
                    "cpu": round(b_cpu_score, 4),
                    "memory": round(b_mem_score, 4),
                },
                "candidate": {
                    "smoothness": round(c_smooth, 4),
                    "latency": round(c_lat, 4),
                    "cpu": round(c_cpu_score, 4),
                    "memory": round(c_mem_score, 4),
                },
            },
            "raw_stats": {
                "baseline": _aggregate_raw_stats(b_metrics_list),
                "candidate": _aggregate_raw_stats(c_metrics_list),
            },
        }

    overall_base = _clamp_score(statistics.fmean(base_scenario_scores))
    overall_cand = _clamp_score(statistics.fmean(cand_scenario_scores))
    overall_delta = overall_cand - overall_base
    overall_b_smooth = statistics.fmean(base_smoothness_list)
    overall_c_smooth = statistics.fmean(cand_smoothness_list)

    if (overall_b_smooth - overall_c_smooth) > MAX_SMOOTHNESS_DROP_PTS:
        jank_guardrail_reasons.append(
            f"overall: smoothness dropped by {overall_b_smooth - overall_c_smooth:.2f} pts "
            f"(> {MAX_SMOOTHNESS_DROP_PTS})"
        )

    num_scenarios = len(REQUIRED_SCENARIOS)
    overall_ci95_half = math.sqrt(scenario_ci95_sq_sum) / num_scenarios
    noise_floor = max(MIN_NOISE_FLOOR, overall_ci95_half)
    effective_improve_threshold = max(MIN_IMPROVEMENT_DELTA, overall_ci95_half)
    effective_regress_threshold = max(MIN_REGRESSION_DELTA, overall_ci95_half)

    min_scenario_delta = min(r["delta"] for r in scenario_results.values())
    jank_triggered = len(jank_guardrail_reasons) > 0

    if jank_triggered:
        verdict = "rejected_jank_regression"
    elif (
        overall_delta >= effective_improve_threshold
        and min_scenario_delta >= MAX_SCENARIO_REGRESSION_FOR_IMPROVED
    ):
        verdict = "improved"
    elif overall_delta <= -effective_regress_threshold:
        verdict = "regressed"
    else:
        verdict = "neutral_within_noise"

    is_fixture_mode = bool(
        allow_fixture
        and (
            baseline.get("is_synthetic")
            or candidate.get("is_synthetic")
            or baseline.get("measurement_source") == FIXTURE_MEASUREMENT_SOURCE
            or candidate.get("measurement_source") == FIXTURE_MEASUREMENT_SOURCE
        )
    )

    build_profile_lower = str(baseline["build_profile"]).strip().lower()
    is_production_eligible_profile = build_profile_lower in PRODUCTION_BUILD_PROFILES
    is_production_eligible_source = (
        baseline["measurement_source"] in PRODUCTION_MEASUREMENT_SOURCES
    )
    is_production_eligible_fp = _is_production_eligible_fingerprint(
        str(baseline["device_fingerprint"])
    )
    valid_for_production_decision = (
        not is_fixture_mode
        and baseline["schema_version"] == SUPPORTED_SCHEMA_VERSION
        and baseline["environment_tier"] == "production"
        and is_production_eligible_source
        and is_production_eligible_profile
        and is_production_eligible_fp
    )

    return {
        "ok": True,
        "scorer_version": SCORER_VERSION,
        "formula_id": FORMULA_ID,
        "fixture_mode": is_fixture_mode,
        "valid_for_production_decision": valid_for_production_decision,
        "baseline_id": baseline["run_id"],
        "candidate_id": candidate["run_id"],
        "metadata": {
            "schema_version": baseline["schema_version"],
            "build_profile": baseline["build_profile"],
            "environment_tier": baseline["environment_tier"],
            "device_fingerprint": baseline["device_fingerprint"],
            "refresh_rate_hz": refresh_rate_hz,
            "refresh_period_ms": round(period_ms, 4),
            "fixture_id": baseline["fixture_id"],
            "launch_mode": baseline["launch_mode"],
            "baseline_source": baseline["measurement_source"],
            "candidate_source": candidate["measurement_source"],
        },
        "weights": {
            "smoothness": WEIGHT_SMOOTHNESS,
            "latency": WEIGHT_LATENCY,
            "cpu": WEIGHT_CPU,
            "memory": WEIGHT_MEMORY,
            "scenario_weight": round(1.0 / num_scenarios, 4),
        },
        "overall": {
            "baseline_score": round(overall_base, 4),
            "candidate_score": round(overall_cand, 4),
            "delta": round(overall_delta, 4),
            "ci95_half_width": round(overall_ci95_half, 4),
            "noise_floor": round(noise_floor, 4),
            "improvement_threshold": round(effective_improve_threshold, 4),
            "regression_threshold": round(effective_regress_threshold, 4),
            "jank_regression_guardrail_triggered": jank_triggered,
            "jank_guardrail_reasons": jank_guardrail_reasons,
            "verdict": verdict,
        },
        "scenarios": scenario_results,
    }


def _build_arg_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="scorer",
        description="Deterministic cold-animation scorer comparing Android baseline vs candidate JSON.",
    )
    parser.add_argument("baseline", help="Path to baseline JSON file")
    parser.add_argument("candidate", help="Path to candidate JSON file")
    parser.add_argument(
        "--fixture",
        action="store_true",
        help="Unit-test fixture mode ONLY: permits synthetic_fixture datasets.",
    )
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = _build_arg_parser()
    try:
        args = parser.parse_args(argv)
    except SystemExit as exc:
        return int(exc.code) if isinstance(exc.code, int) else 1

    try:
        baseline = load_json_file(args.baseline)
        candidate = load_json_file(args.candidate)
    except (OSError, ValueError) as exc:
        payload = {
            "ok": False,
            "scorer_version": SCORER_VERSION,
            "formula_id": FORMULA_ID,
            "error_type": "input_error",
            "errors": [str(exc)],
        }
        print(json.dumps(payload, indent=2, allow_nan=False))
        return 1

    try:
        result = score_runs(baseline, candidate, allow_fixture=args.fixture)
    except ValidationError as exc:
        payload = {
            "ok": False,
            "scorer_version": SCORER_VERSION,
            "formula_id": FORMULA_ID,
            "error_type": "validation_error",
            "errors": exc.errors,
        }
        print(json.dumps(payload, indent=2, allow_nan=False))
        return 2

    print(json.dumps(result, indent=2, allow_nan=False))
    return 0


if __name__ == "__main__":
    sys.exit(main())
