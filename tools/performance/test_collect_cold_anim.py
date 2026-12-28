#!/usr/bin/env python3
"""Unit tests for collect_cold_anim.py parser and frozen-scorer schema compatibility."""

from __future__ import annotations

import copy
import os
import tempfile
import time
import unittest
from pathlib import Path

import collect_cold_anim as collector
import scorer


class TestCollectColdAnim(unittest.TestCase):
    def test_parse_refresh_rate_prefers_active_mode_id_over_first_mode(self) -> None:
        # Android 14 dumpsys display lists mode 1 (60Hz) before active mode 2 (120Hz)
        sample = """
        mActiveModeId=2
        mSupportedModes=[
          DisplayModeRecord{id=1, width=1080, height=2400, fps=60.000004}
          DisplayModeRecord{id=2, width=1080, height=2400, fps=120.00001}
        ]
        """
        self.assertAlmostEqual(collector.parse_refresh_rate_from_dumpsys(sample), 120.0, places=3)

    def test_parse_refresh_rate_legacy_and_error_on_unparseable(self) -> None:
        legacy = "mActiveMode=DisplayModeRecord{id=1, width=1080, height=2400, fps=90.0}"
        self.assertAlmostEqual(collector.parse_refresh_rate_from_dumpsys(legacy), 90.0, places=3)
        self.assertEqual(collector.parse_refresh_rate_from_dumpsys("renderFrameRate=120.0"), 120.0)
        with self.assertRaises(ValueError):
            collector.parse_refresh_rate_from_dumpsys("no match at all")

    def test_parse_total_pss_mb_from_dumpsys_anchored(self) -> None:
        sample = (
            "  App Summary\n"
            "  SOME_OTHER_TOTAL 999999\n"
            "  TOTAL PSS:   184320            TOTAL RSS:   245000\n"
        )
        self.assertAlmostEqual(collector.parse_total_pss_mb_from_dumpsys(sample) or 0.0, 180.0, places=3)
        fallback = "  TOTAL    102400    50000\n"
        self.assertAlmostEqual(collector.parse_total_pss_mb_from_dumpsys(fallback) or 0.0, 100.0, places=3)
        self.assertIsNone(collector.parse_total_pss_mb_from_dumpsys("empty"))

    def test_screen_awake_and_unlocked_guard(self) -> None:
        collector.check_screen_awake_and_unlocked("mWakefulness=Awake", "mShowingLockscreen=false")
        with self.assertRaises(RuntimeError):
            collector.check_screen_awake_and_unlocked("mWakefulness=Asleep", "mShowingLockscreen=false")
        with self.assertRaises(RuntimeError):
            collector.check_screen_awake_and_unlocked("mWakefulness=Awake", "isStatusBarKeyguard=true")

    def test_parse_battery_and_apk_version(self) -> None:
        self.assertEqual(collector.parse_battery_temp_c_from_dumpsys("  temperature: 345\n"), 34.5)
        vn, vc = collector.parse_apk_version_from_dumpsys("versionCode=20125 minSdk=24\nversionName=20125.0")
        self.assertEqual(vn, "20125.0")
        self.assertEqual(vc, 20125)

    def test_parse_gradle_unit_test_results_and_freshness(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            p = Path(td)
            a = p / "TEST-a.xml"
            b = p / "TEST-b.xml"
            a.write_text('<testsuite tests="10" failures="0" errors="0" skipped="0"/>', encoding="utf-8")
            b.write_text('<testsuite tests="5" failures="1" errors="0" skipped="1"/>', encoding="utf-8")
            passed, failed = collector.parse_gradle_unit_test_results(p, max_age_minutes=10.0)
            self.assertEqual(passed, 13)
            self.assertEqual(failed, 1)

            old_ts = time.time() - 3600.0
            os.utime(a, (old_ts, old_ts))
            os.utime(b, (old_ts, old_ts))
            with self.assertRaises(ValueError):
                collector.parse_gradle_unit_test_results(p, max_age_minutes=5.0)

    def test_assembled_payload_computes_transitions_intact_and_scores(self) -> None:
        # Test-only synthetic fixture using non-synthetic source label solely to verify
        # schema 1.1 assembly, scorer flag logic, and gate rejection (not production evidence).
        trials = {
            sc: [
                {
                    "trial_id": f"{sc}_t{i:02d}",
                    "force_stopped": True,
                    "all_animation_scales_nominal": True,
                    "build_profile": "benchmark-release",
                    "fixture_id": collector.DEFAULT_FIXTURE_ID,
                    "app_version_name": "20125.0",
                    "app_version_code": 20125,
                    "fixture_book_id": None if sc == "search_back" else "builtin_fixture_book",
                    "completion_verification": "observed_state",
                    "measured_launch_through_gesture": True,
                    "transition_completed": True,
                    "actual_animation_duration_ms": collector.EXPECTED_ANIMATION_DURATION_MS[sc],
                    "frame_durations_ms": [5.5, 6.0, 6.8, 6.2, 5.8, 6.5],
                    "total_frames_displayed": 6,
                    "dropped_deadline_frames": 0,
                    "first_presented_response_ms": 95.0,
                    "launch_readiness_ms": 380.0,
                    "process_cpu_ms": 140.0,
                    "peak_pss_mb": 155.0,
                }
                for i in range(10)
            ]
            for sc in collector.REQUIRED_SCENARIOS
        }
        base = collector.assemble_run_payload(
            run_id="v4-22e3b3a",
            build_profile="benchmark-release",
            environment_tier="production",
            device_fingerprint="google/husky/husky:14/AP2A/1:user/release-keys",
            refresh_rate_hz=120.0,
            fixture_id=collector.DEFAULT_FIXTURE_ID,
            launch_mode="cold",
            measurement_source="android_framemetrics",
            trials_by_scenario=trials,
            unit_tests_passed=260,
            unit_tests_failed=0,
            visual_semantic_gates_passed=True,
            quality_gates_verified=True,
            app_version_name="20125.0",
            app_version_code=20125,
        )
        self.assertEqual(base["schema_version"], scorer.SUPPORTED_SCHEMA_VERSION)
        self.assertEqual(base["fixture_book_id"], "builtin_fixture_book")
        self.assertTrue(base["quality_gates"]["transitions_intact"])
        res = scorer.score_runs(base, base)
        self.assertTrue(res["ok"])
        self.assertTrue(res["valid_for_production_decision"])
        self.assertEqual(res["overall"]["delta"], 0.0)
        self.assertEqual(res["overall"]["verdict"], "neutral_within_noise")

        # Incomplete transition trial must flip transitions_intact to False and fail scoring
        broken_trials = copy.deepcopy(trials)
        broken_trials["read_3d"][0]["transition_completed"] = False
        broken = collector.assemble_run_payload(
            run_id="v4-broken",
            build_profile="benchmark-release",
            environment_tier="production",
            device_fingerprint="google/husky/husky:14/AP2A/1:user/release-keys",
            refresh_rate_hz=120.0,
            fixture_id=collector.DEFAULT_FIXTURE_ID,
            launch_mode="cold",
            measurement_source="android_framemetrics",
            trials_by_scenario=broken_trials,
            unit_tests_passed=260,
            unit_tests_failed=0,
            visual_semantic_gates_passed=True,
            quality_gates_verified=True,
        )
        self.assertFalse(broken["quality_gates"]["transitions_intact"])
        self.assertFalse(broken["quality_gates"]["quality_gates_verified"])
        with self.assertRaises(scorer.ValidationError):
            scorer.score_runs(base, broken)

    def test_device_tier_and_apk_eligibility_guards(self) -> None:
        real_fp = "google/husky/husky:14/AP2A/1:user/release-keys"
        emu_fp = "google/sdk_gphone64_x86_64/emu64x:14/UE1A/1:userdebug/dev-keys"
        collector.check_device_tier_compatibility("production", real_fp)
        collector.check_device_tier_compatibility("proxy", emu_fp, device_props={"ro.kernel.qemu": "1"}, serial="emulator-5554")
        with self.assertRaises(RuntimeError):
            collector.check_device_tier_compatibility("production", emu_fp, device_props={"ro.kernel.qemu": "1"}, serial="emulator-5554")
        with self.assertRaises(RuntimeError):
            collector.check_device_tier_compatibility("proxy", "malformed-fp")

        dbg_dump = "  flags=[ HAS_CODE DEBUGGABLE ]\n  pkgFlags=[ HAS_CODE DEBUGGABLE ]\n"
        rel_dump = "  flags=[ HAS_CODE ALLOW_CLEAR_USER_DATA ]\n  pkgFlags=[ HAS_CODE ALLOW_CLEAR_USER_DATA ]\n"
        self.assertTrue(collector.parse_apk_debuggable_from_dumpsys(dbg_dump))
        self.assertFalse(collector.parse_apk_debuggable_from_dumpsys(rel_dump))
        collector.check_apk_build_eligibility(False, "production", "benchmark-release")
        with self.assertRaises((RuntimeError, ValueError)):
            collector.check_apk_build_eligibility(True, "production", "benchmark-release")

    def test_animation_scales_fixture_and_pss_validators(self) -> None:
        nominal = {k: 1.0 for k in collector.ANIMATION_SCALE_KEYS}
        collector.check_animation_scales(nominal)
        bad = dict(nominal)
        bad[collector.ANIMATION_SCALE_KEYS[0]] = 0.5
        with self.assertRaises(RuntimeError):
            collector.check_animation_scales(bad)

        self.assertEqual(collector.validate_fixture_id(" v5-fix "), "v5-fix")
        with self.assertRaises(ValueError):
            collector.validate_fixture_id("has space")
        self.assertEqual(collector.validate_fixture_book_id("builtin_demo-1", required=True), "builtin_demo-1")
        self.assertIsNone(collector.validate_fixture_book_id("", required=False))
        with self.assertRaises(ValueError):
            collector.validate_fixture_book_id("user_book_1", required=True)

        self.assertEqual(collector.resolve_peak_pss_mb(120.5, 140.25), 140.25)
        self.assertEqual(collector.resolve_peak_pss_mb(120.5, None), 120.5)
        with self.assertRaises(ValueError):
            collector.resolve_peak_pss_mb(None, 140.0)
        with self.assertRaises(ValueError):
            collector.resolve_peak_pss_mb(0.0, 140.0)

    def test_validate_recorded_trial_and_main_cli_guards(self) -> None:
        valid_trial = {
            "trial_id": "read_3d_t00",
            "force_stopped": True,
            "all_animation_scales_nominal": True,
            "build_profile": "benchmark-release",
            "fixture_id": collector.DEFAULT_FIXTURE_ID,
            "app_version_name": "20125.0",
            "app_version_code": 20125,
            "fixture_book_id": "builtin_demo",
            "completion_verification": "observed_state",
            "transition_completed": True,
            "peak_pss_mb": 150.0,
            "frame_durations_ms": [6.0] * collector.MIN_POST_GESTURE_FRAMES,
        }
        collector.validate_recorded_trial(
            valid_trial,
            scenario="read_3d",
            launch_mode="cold",
            expected_build_profile="benchmark-release",
            expected_fixture_id=collector.DEFAULT_FIXTURE_ID,
            expected_app_version_name="20125.0",
            expected_app_version_code=20125,
            expected_fixture_book_id="builtin_demo",
            expected_trial_id="read_3d_t00",
        )
        for field, bad_val in (
            ("all_animation_scales_nominal", False),
            ("force_stopped", False),
            ("build_profile", "debug"),
            ("completion_verification", "sleep"),
            ("fixture_book_id", "user_private_book"),
        ):
            mutated = dict(valid_trial, **{field: bad_val})
            with self.assertRaises(ValueError):
                collector.validate_recorded_trial(
                    mutated,
                    scenario="read_3d",
                    launch_mode="cold",
                    expected_build_profile="benchmark-release",
                    expected_fixture_id=collector.DEFAULT_FIXTURE_ID,
                )

        self.assertEqual(collector.main(["--run-id", "r1", "--output", "out.json", "--trials", "5"]), 2)
        self.assertEqual(collector.main(["--run-id", "r1", "--output", "out.json", "--warm-trials", "5"]), 2)
        self.assertEqual(
            collector.main(["--run-id", "r1", "--output", "out.json", "--environment-tier", "production", "--build-profile", "debug"]),
            2,
        )


if __name__ == "__main__":
    unittest.main()
