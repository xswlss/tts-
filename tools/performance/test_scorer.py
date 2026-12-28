#!/usr/bin/env python3
"""Unit tests for the Android cold-animation deterministic scorer."""

from __future__ import annotations

import contextlib
import copy
import io
import json
import math
import tempfile
import unittest
from pathlib import Path
from typing import Any

import scorer


def make_trial(
    scenario: str,
    idx: int,
    *,
    frames: list[float] | None = None,
    response_ms: float = 120.0,
    launch_ms: float = 420.0,
    cpu_ms: float = 180.0,
    pss_mb: float = 160.0,
    total_frames_displayed: int | None = None,
    dropped_deadline_frames: int | None = None,
    transition_completed: bool | None = True,
    actual_animation_duration_ms: float | None = 350.0,
) -> dict[str, Any]:
    frame_list = list(frames) if frames is not None else [
        11.0, 12.0, 13.0, 12.5, 14.0, 15.0, 13.5, 12.0, 14.5, 15.5, 13.0, 12.0
    ]
    trial: dict[str, Any] = {
        "trial_id": f"{scenario}_t{idx:02d}",
        "force_stopped": True,
        "measured_launch_through_gesture": True,
        "frame_durations_ms": frame_list,
        "first_presented_response_ms": response_ms + (idx % 3) * 1.0,
        "launch_readiness_ms": launch_ms + (idx % 3) * 2.0,
        "process_cpu_ms": cpu_ms + (idx % 3) * 1.5,
        "peak_pss_mb": pss_mb + (idx % 3) * 0.5,
    }
    if transition_completed is not None:
        trial["transition_completed"] = transition_completed
    if actual_animation_duration_ms is not None:
        trial["actual_animation_duration_ms"] = actual_animation_duration_ms
    if total_frames_displayed is not None or dropped_deadline_frames is not None:
        trial["total_frames_displayed"] = total_frames_displayed
        trial["dropped_deadline_frames"] = dropped_deadline_frames
    return trial


# Test-only in-memory fixture builder (never production evidence; non-synthetic
# source labels are constructed solely to verify validation and flag logic).
def make_run(
    run_id: str = "v4-baseline",
    *,
    schema_version: str = scorer.SUPPORTED_SCHEMA_VERSION,
    num_trials: int = 10,
    frames: list[float] | None = None,
    response_ms: float = 120.0,
    launch_ms: float = 420.0,
    cpu_ms: float = 180.0,
    pss_mb: float = 160.0,
    expected_animation_duration_ms: float = 350.0,
    actual_animation_duration_ms: float | None = None,
    include_v1_1_fields: bool | None = None,
    refresh_rate_hz: float = 60.0,
    measurement_source: str = "android_framemetrics",
    is_synthetic: bool = False,
    launch_mode: str = "cold",
    environment_tier: str = "production",
    device_fingerprint: str = "google/husky/husky:14/AP2A.240805.005/12025142:user/release-keys",
    build_profile: str = "release-benchmark",
    fixture_id: str = "v5-cold-anim-fixture-v1",
) -> dict[str, Any]:
    emit_v1_1 = (
        schema_version == scorer.SUPPORTED_SCHEMA_VERSION
        if include_v1_1_fields is None
        else include_v1_1_fields
    )
    trial_transition: bool | None = True if emit_v1_1 else None
    trial_actual_dur: float | None = (
        expected_animation_duration_ms
        if actual_animation_duration_ms is None
        else actual_animation_duration_ms
    ) if emit_v1_1 else None
    scenarios: dict[str, Any] = {}
    for sc in scorer.REQUIRED_SCENARIOS:
        scenarios[sc] = {
            "expected_animation_duration_ms": expected_animation_duration_ms,
            "trials": [
                make_trial(
                    sc,
                    i,
                    frames=frames,
                    response_ms=response_ms,
                    launch_ms=launch_ms,
                    cpu_ms=cpu_ms,
                    pss_mb=pss_mb,
                    transition_completed=trial_transition,
                    actual_animation_duration_ms=trial_actual_dur,
                )
                for i in range(num_trials)
            ],
        }
    return {
        "schema_version": schema_version,
        "run_id": run_id,
        "build_profile": build_profile,
        "environment_tier": environment_tier,
        "device_fingerprint": device_fingerprint,
        "refresh_rate_hz": refresh_rate_hz,
        "fixture_id": fixture_id,
        "launch_mode": launch_mode,
        "measurement_source": measurement_source,
        "is_synthetic": is_synthetic,
        "quality_gates": {
            "animation_duration_scale": 1.0,
            "motion_enabled": True,
            "transitions_intact": True,
            "unit_tests_passed": 260,
            "unit_tests_failed": 0,
            "visual_semantic_gates_passed": True,
            "quality_gates_verified": True,
        },
        "scenarios": scenarios,
    }


class TestColdAnimationScorer(unittest.TestCase):
    def test_identical_baseline_and_candidate(self) -> None:
        base = make_run("v4-base")
        cand = make_run("v4-same")
        res = scorer.score_runs(base, cand)
        self.assertTrue(res["ok"])
        self.assertEqual(res["baseline_id"], "v4-base")
        self.assertEqual(res["candidate_id"], "v4-same")
        self.assertEqual(res["scorer_version"], scorer.SCORER_VERSION)
        self.assertEqual(res["overall"]["baseline_score"], res["overall"]["candidate_score"])
        self.assertEqual(res["overall"]["delta"], 0.0)
        self.assertEqual(res["overall"]["verdict"], "neutral_within_noise")
        self.assertFalse(res["overall"]["jank_regression_guardrail_triggered"])
        self.assertTrue(res["valid_for_production_decision"])

    def test_faster_and_smoother_candidate_improves(self) -> None:
        base = make_run(
            "v4-base",
            frames=[14.0, 15.0, 18.0, 19.5, 16.0, 15.5, 21.0, 14.5, 15.0, 16.0, 15.0, 14.0],
            response_ms=160.0,
            launch_ms=520.0,
            cpu_ms=200.0,
            pss_mb=170.0,
        )
        cand = make_run(
            "v5-fast",
            frames=[8.0, 9.0, 10.0, 9.5, 10.5, 11.0, 9.0, 8.5, 10.0, 11.5, 9.5, 9.0],
            response_ms=95.0,
            launch_ms=340.0,
            cpu_ms=165.0,
            pss_mb=155.0,
        )
        res = scorer.score_runs(base, cand)
        self.assertGreater(res["overall"]["candidate_score"], res["overall"]["baseline_score"])
        self.assertGreater(res["overall"]["delta"], scorer.MIN_IMPROVEMENT_DELTA)
        self.assertEqual(res["overall"]["verdict"], "improved")
        self.assertFalse(res["overall"]["jank_regression_guardrail_triggered"])

    def test_worse_frames_despite_cheaper_cpu_and_memory_is_penalized(self) -> None:
        base = make_run(
            "v4-base",
            frames=[11.0, 12.0, 12.5, 13.0, 12.0, 11.5, 13.5, 12.0, 12.5, 13.0, 12.0, 11.5],
            cpu_ms=220.0,
            pss_mb=180.0,
        )
        cand = make_run(
            "v5-janky-cheap",
            frames=[11.0, 12.0, 26.0, 29.0, 12.0, 34.0, 13.5, 12.0, 12.5, 13.0, 12.0, 11.5],
            cpu_ms=90.0,
            pss_mb=110.0,
        )
        res = scorer.score_runs(base, cand)
        self.assertLess(res["overall"]["candidate_score"], res["overall"]["baseline_score"])
        self.assertTrue(res["overall"]["jank_regression_guardrail_triggered"])
        self.assertEqual(res["overall"]["verdict"], "rejected_jank_regression")
        for sc in scorer.REQUIRED_SCENARIOS:
            self.assertTrue(res["scenarios"][sc]["resource_bonus_blocked"])

    def test_invalid_inputs_rejected(self) -> None:
        base = make_run("v4-base")

        # Missing required scenario
        missing_sc = copy.deepcopy(base)
        del missing_sc["scenarios"]["read_3d"]
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, missing_sc)

        # Too few trials (< 10)
        few_trials = make_run("v5-few", num_trials=9)
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, few_trials)

        # Negative CPU
        neg_cpu = copy.deepcopy(base)
        neg_cpu["scenarios"]["book_detail"]["trials"][0]["process_cpu_ms"] = -5.0
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, neg_cpu)

        # Implausible frame count (< 5)
        short_frames = copy.deepcopy(base)
        short_frames["scenarios"]["book_detail"]["trials"][0]["frame_durations_ms"] = [10.0, 11.0]
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, short_frames)

        # Unknown measurement source
        unknown_src = make_run("v5-unknown", measurement_source="custom_scraper")
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, unknown_src)

    def test_nan_inf_and_missing_values_rejected(self) -> None:
        base = make_run("v4-base")

        nan_cand = copy.deepcopy(base)
        nan_cand["scenarios"]["listen_swipe"]["trials"][2]["peak_pss_mb"] = math.nan
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, nan_cand)

        inf_cand = copy.deepcopy(base)
        inf_cand["scenarios"]["search_back"]["trials"][0]["frame_durations_ms"][0] = math.inf
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, inf_cand)

        missing_field = copy.deepcopy(base)
        del missing_field["scenarios"]["player_expand"]["trials"][0]["launch_readiness_ms"]
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, missing_field)

        # Raw JSON NaN constant rejected at parse time
        with self.assertRaises(ValueError):
            scorer.parse_json_text('{"a": NaN}')

    def test_mismatched_device_profile_refresh_fixture_and_tier_rejected(self) -> None:
        base = make_run("v4-base")

        for kwargs in (
            {"device_fingerprint": "samsung/dm1q/dm1q:14/UP1A:user/release-keys"},
            {"build_profile": "debug"},
            {"refresh_rate_hz": 120.0},
            {"fixture_id": "other-fixture"},
            {"environment_tier": "proxy"},
        ):
            cand = make_run("v5-mismatch", **kwargs)
            with self.assertRaises(scorer.ValidationError):
                scorer.score_runs(base, cand)

    def test_warm_launch_or_missing_force_stop_rejected(self) -> None:
        base = make_run("v4-base")

        warm_cand = make_run("v5-warm", launch_mode="warm")
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, warm_cand)

        warm_base = make_run("v4-warm", launch_mode="warm")
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(warm_base, warm_cand)

        no_force_stop = copy.deepcopy(base)
        no_force_stop["scenarios"]["book_detail"]["trials"][0]["force_stopped"] = False
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, no_force_stop)

        no_gesture_span = copy.deepcopy(base)
        no_gesture_span["scenarios"]["book_detail"]["trials"][0]["measured_launch_through_gesture"] = False
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, no_gesture_span)

    def test_synthetic_label_rejected_normally_and_allowed_only_in_fixture_mode(self) -> None:
        base_syn = make_run(
            "syn-base",
            measurement_source=scorer.FIXTURE_MEASUREMENT_SOURCE,
            is_synthetic=True,
        )
        cand_syn = make_run(
            "syn-cand",
            measurement_source=scorer.FIXTURE_MEASUREMENT_SOURCE,
            is_synthetic=True,
        )
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base_syn, cand_syn, allow_fixture=False)

        res = scorer.score_runs(base_syn, cand_syn, allow_fixture=True)
        self.assertTrue(res["ok"])
        self.assertTrue(res["fixture_mode"])
        self.assertFalse(res["valid_for_production_decision"])

    def test_duplicate_and_unpaired_trial_ids_rejected(self) -> None:
        base = make_run("v4-base")
        dup_cand = copy.deepcopy(base)
        dup_cand["scenarios"]["book_detail"]["trials"][1]["trial_id"] = "book_detail_t00"
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, dup_cand)

        unpaired_cand = copy.deepcopy(base)
        unpaired_cand["scenarios"]["book_detail"]["trials"][0]["trial_id"] = "book_detail_other"
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, unpaired_cand)

    def test_score_monotonicity_and_bounds(self) -> None:
        base = make_run("v4-base")

        # Monotonic in frame durations
        frame_scores = []
        for f_ms in (6.0, 12.0, 16.0, 22.0, 35.0):
            cand = make_run("cand", frames=[f_ms] * 12)
            s = scorer.score_runs(base, cand)["overall"]["candidate_score"]
            self.assertGreaterEqual(s, 0.0)
            self.assertLessEqual(s, 100.0)
            frame_scores.append(s)
        self.assertEqual(frame_scores, sorted(frame_scores, reverse=True))
        self.assertEqual(len(set(frame_scores)), len(frame_scores))

        # Monotonic in latency
        lat_scores = []
        for resp, launch in ((60.0, 200.0), (120.0, 400.0), (240.0, 800.0), (500.0, 1500.0)):
            cand = make_run("cand", response_ms=resp, launch_ms=launch)
            lat_scores.append(scorer.score_runs(base, cand)["overall"]["candidate_score"])
        self.assertEqual(lat_scores, sorted(lat_scores, reverse=True))
        self.assertEqual(len(set(lat_scores)), len(lat_scores))

    def test_resource_changes_affect_score_monotonically(self) -> None:
        base = make_run("v4-base", cpu_ms=200.0, pss_mb=160.0)

        cpu_low = scorer.score_runs(base, make_run("c-cpu-low", cpu_ms=140.0, pss_mb=160.0))["overall"]["candidate_score"]
        cpu_same = scorer.score_runs(base, make_run("c-cpu-same", cpu_ms=200.0, pss_mb=160.0))["overall"]["candidate_score"]
        cpu_high = scorer.score_runs(base, make_run("c-cpu-high", cpu_ms=280.0, pss_mb=160.0))["overall"]["candidate_score"]
        self.assertGreater(cpu_low, cpu_same)
        self.assertGreater(cpu_same, cpu_high)

        mem_low = scorer.score_runs(base, make_run("c-mem-low", cpu_ms=200.0, pss_mb=110.0))["overall"]["candidate_score"]
        mem_same = scorer.score_runs(base, make_run("c-mem-same", cpu_ms=200.0, pss_mb=160.0))["overall"]["candidate_score"]
        mem_high = scorer.score_runs(base, make_run("c-mem-high", cpu_ms=200.0, pss_mb=240.0))["overall"]["candidate_score"]
        self.assertGreater(mem_low, mem_same)
        self.assertGreater(mem_same, mem_high)

    def test_quality_gate_and_animation_integrity_rejections(self) -> None:
        base = make_run("v4-base")

        # Changed animation duration
        dur_changed = copy.deepcopy(base)
        dur_changed["scenarios"]["book_detail"]["expected_animation_duration_ms"] = 200.0
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, dur_changed)

        # Disabled motion / scale != 1.0 / lost transitions / <257 tests / visual gate failed
        gate_mutations = (
            {"animation_duration_scale": 0.5},
            {"motion_enabled": False},
            {"transitions_intact": False},
            {"unit_tests_passed": 256},
            {"unit_tests_failed": 1},
            {"visual_semantic_gates_passed": False},
            {"quality_gates_verified": False},
        )
        for patch in gate_mutations:
            bad = copy.deepcopy(base)
            bad["quality_gates"].update(patch)
            with self.assertRaises(scorer.ValidationError):
                scorer.score_runs(base, bad)

    def test_platform_dropped_deadline_evidence_applied(self) -> None:
        base = make_run("v4-base")
        cand = copy.deepcopy(base)
        for sc in scorer.REQUIRED_SCENARIOS:
            for t in base["scenarios"][sc]["trials"]:
                t["total_frames_displayed"] = 20
                t["dropped_deadline_frames"] = 0
            for t in cand["scenarios"][sc]["trials"]:
                t["total_frames_displayed"] = 20
                t["dropped_deadline_frames"] = 4
        res = scorer.score_runs(base, cand)
        self.assertLess(res["overall"]["candidate_score"], res["overall"]["baseline_score"])
        self.assertTrue(res["overall"]["jank_regression_guardrail_triggered"])

    def test_asymmetric_deadline_fields_rejected(self) -> None:
        base = make_run("v4-base")
        cand = copy.deepcopy(base)
        for sc in scorer.REQUIRED_SCENARIOS:
            for t in base["scenarios"][sc]["trials"]:
                t["total_frames_displayed"] = 20
                t["dropped_deadline_frames"] = 2
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, cand)

    def test_cli_end_to_end_and_fixture_flag(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            tmp = Path(tmpdir)
            b_path = tmp / "baseline.json"
            c_path = tmp / "candidate.json"
            s_path = tmp / "synthetic.json"

            b_path.write_text(json.dumps(make_run("v4-cli")), encoding="utf-8")
            c_path.write_text(json.dumps(make_run("v5-cli", response_ms=90.0, launch_ms=320.0)), encoding="utf-8")
            s_path.write_text(
                json.dumps(
                    make_run(
                        "syn-cli",
                        measurement_source=scorer.FIXTURE_MEASUREMENT_SOURCE,
                        is_synthetic=True,
                    )
                ),
                encoding="utf-8",
            )

            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                rc = scorer.main([str(b_path), str(c_path)])
            self.assertEqual(rc, 0)
            out = json.loads(buf.getvalue())
            self.assertTrue(out["ok"])
            self.assertFalse(out["fixture_mode"])

            # Synthetic rejected without --fixture
            buf_rej = io.StringIO()
            with contextlib.redirect_stdout(buf_rej):
                rc_rej = scorer.main([str(s_path), str(s_path)])
            self.assertEqual(rc_rej, 2)
            out_rej = json.loads(buf_rej.getvalue())
            self.assertFalse(out_rej["ok"])
            self.assertEqual(out_rej["error_type"], "validation_error")

            # Synthetic accepted with --fixture
            buf_fix = io.StringIO()
            with contextlib.redirect_stdout(buf_fix):
                rc_fix = scorer.main([str(s_path), str(s_path), "--fixture"])
            self.assertEqual(rc_fix, 0)
            out_fix = json.loads(buf_fix.getvalue())
            self.assertTrue(out_fix["ok"])
            self.assertTrue(out_fix["fixture_mode"])
            self.assertFalse(out_fix["valid_for_production_decision"])

    def test_production_decision_flag_requires_production_tier_and_non_debug_profile(self) -> None:
        # Test-only flag verification (synthetic fixtures are never production evidence).
        # Proxy tier must NOT be valid for production decision
        proxy_run = make_run("proxy-run", environment_tier="proxy", build_profile="benchmark-release")
        res_proxy = scorer.score_runs(proxy_run, proxy_run)
        self.assertTrue(res_proxy["ok"])
        self.assertFalse(res_proxy["valid_for_production_decision"])

        # Non-release build profiles must NOT be valid for production decision
        for non_prod_profile in (
            "debug-benchmark",
            "debug-preview-only",
            "preview",
            "dev",
            "eng",
            "test",
            "staging",
            "unminified",
            "Debug",
        ):
            dbg_run = make_run("dbg-run", environment_tier="production", build_profile=non_prod_profile)
            res_dbg = scorer.score_runs(dbg_run, dbg_run)
            self.assertTrue(res_dbg["ok"])
            self.assertFalse(
                res_dbg["valid_for_production_decision"],
                f"build_profile={non_prod_profile!r} must not be valid_for_production_decision",
            )

        # Emulator sources must NOT be valid for production decision even on production tier
        for emu_source in ("android_emulator_framemetrics", "android_emulator_perfetto"):
            emu_run = make_run(
                "emu-run",
                environment_tier="production",
                build_profile="benchmark-release",
                measurement_source=emu_source,
            )
            res_emu = scorer.score_runs(emu_run, emu_run)
            self.assertTrue(res_emu["ok"])
            self.assertFalse(
                res_emu["valid_for_production_decision"],
                f"measurement_source={emu_source!r} must not be valid_for_production_decision",
            )

        # Legacy schema 1.0 must NOT be valid for production decision
        legacy_run = make_run(
            "legacy-10",
            schema_version="1.0",
            environment_tier="production",
            build_profile="benchmark-release",
        )
        res_legacy = scorer.score_runs(legacy_run, legacy_run)
        self.assertTrue(res_legacy["ok"])
        self.assertFalse(res_legacy["valid_for_production_decision"])

        # Clearly tagged non-production device fingerprints must NOT be valid
        for non_prod_fp in (
            "google/husky/husky:14/AP2A/1:userdebug/release-keys",
            "aosp/generic/generic:14/AP2A/1:eng/test-keys",
            "oem/model/model:14/UP1A/1:user/test-keys",
            "oem/model/model:14/UP1A/1:user/dev-keys",
        ):
            fp_run = make_run(
                "non-prod-fp",
                environment_tier="production",
                build_profile="benchmark-release",
                device_fingerprint=non_prod_fp,
            )
            res_fp = scorer.score_runs(fp_run, fp_run)
            self.assertTrue(res_fp["ok"])
            self.assertFalse(
                res_fp["valid_for_production_decision"],
                f"device_fingerprint={non_prod_fp!r} must not be valid_for_production_decision",
            )

        # Legitimate OEM fingerprint without literal 'release-keys' remains eligible
        oem_run = make_run(
            "oem-run",
            environment_tier="production",
            build_profile="benchmark-release",
            device_fingerprint="oem/model/device:14/BUILD/123:user/oem-signed",
        )
        res_oem = scorer.score_runs(oem_run, oem_run)
        self.assertTrue(res_oem["ok"])
        self.assertTrue(res_oem["valid_for_production_decision"])

        # Documented release profiles on physical production sources ARE valid (test-only flag check)
        for prod_profile in ("release", "release-benchmark", "benchmark-release"):
            for prod_source in ("android_framemetrics", "android_perfetto"):
                prod_run = make_run(
                    "prod-run",
                    environment_tier="production",
                    build_profile=prod_profile,
                    measurement_source=prod_source,
                )
                res_prod = scorer.score_runs(prod_run, prod_run)
                self.assertTrue(res_prod["ok"])
                self.assertTrue(res_prod["valid_for_production_decision"])

    def test_mismatched_measurement_source_rejected(self) -> None:
        base = make_run("v4-fm", measurement_source="android_framemetrics")
        cand = make_run("v5-perfetto", measurement_source="android_perfetto")
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, cand)

    def test_mismatched_schema_version_rejected(self) -> None:
        base = make_run("v4-10", schema_version="1.0")
        cand = make_run("v5-11", schema_version="1.1")
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, cand)

    def test_zero_process_cpu_rejected(self) -> None:
        base = make_run("v4-base")
        zero_cpu = copy.deepcopy(base)
        zero_cpu["scenarios"]["book_detail"]["trials"][0]["process_cpu_ms"] = 0.0
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, zero_cpu)

    def test_schema_v1_1_mandatory_transition_and_duration_guards(self) -> None:
        base = make_run("v4-11", build_profile="benchmark-release", actual_animation_duration_ms=360.0)
        res_ok = scorer.score_runs(base, base)
        self.assertTrue(res_ok["ok"])
        self.assertTrue(res_ok["valid_for_production_decision"])

        # Missing transition_completed rejected in schema 1.1
        missing_transition = copy.deepcopy(base)
        del missing_transition["scenarios"]["read_3d"]["trials"][0]["transition_completed"]
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, missing_transition)

        # Incomplete transition rejected
        incomplete = copy.deepcopy(base)
        incomplete["scenarios"]["read_3d"]["trials"][0]["transition_completed"] = False
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, incomplete)

        # Missing actual_animation_duration_ms rejected in schema 1.1
        missing_dur = copy.deepcopy(base)
        del missing_dur["scenarios"]["read_3d"]["trials"][0]["actual_animation_duration_ms"]
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, missing_dur)

        # Null actual_animation_duration_ms rejected in schema 1.1
        null_dur = copy.deepcopy(base)
        null_dur["scenarios"]["read_3d"]["trials"][0]["actual_animation_duration_ms"] = None
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, null_dur)

        # Implausibly short actual duration (< 0.65 * expected 350 = 227.5ms) rejected
        too_short = copy.deepcopy(base)
        too_short["scenarios"]["read_3d"]["trials"][0]["actual_animation_duration_ms"] = 80.0
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, too_short)

        # Implausibly long actual duration (> 4.0 * expected 350 = 1400ms) rejected
        too_long = copy.deepcopy(base)
        too_long["scenarios"]["read_3d"]["trials"][0]["actual_animation_duration_ms"] = 1800.0
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, too_long)

        # Implausibly small or large expected_animation_duration_ms rejected
        tiny_expected = make_run(
            "v4-tiny-exp",
            expected_animation_duration_ms=0.001,
            actual_animation_duration_ms=0.001,
        )
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(tiny_expected, tiny_expected)

        huge_expected = make_run(
            "v4-huge-exp",
            expected_animation_duration_ms=15000.0,
            actual_animation_duration_ms=15000.0,
        )
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(huge_expected, huge_expected)

    def test_paired_actual_animation_duration_shortening_rejected(self) -> None:
        # Individually plausible for expected=350ms, but candidate mean (300ms) < 0.85x baseline mean (400ms)
        base = make_run("v4-dur", expected_animation_duration_ms=350.0, actual_animation_duration_ms=400.0)
        shortened = make_run("v5-dur-short", expected_animation_duration_ms=350.0, actual_animation_duration_ms=300.0)
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, shortened)

        # Within paired tolerance (>= 0.85x baseline mean) accepted
        within_tol = make_run("v5-dur-ok", expected_animation_duration_ms=350.0, actual_animation_duration_ms=350.0)
        res_ok = scorer.score_runs(base, within_tol)
        self.assertTrue(res_ok["ok"])


if __name__ == "__main__":
    unittest.main()
