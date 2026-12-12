import copy
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from performance_compare import compare, validate_devices


def fixture(value=100, p95=8):
    return {"context": {"build": {"model": "fixture", "sdk": 35}}, "benchmarks": [
        {"name": "startup", "metrics": {"timeToInitialDisplayMs": {"median": value}}},
        {"name": "scroll", "sampledMetrics": {"frameDurationCpuMs": {"P95": p95}}}]}


class PerformanceCompareTest(unittest.TestCase):
    def test_only_repeated_regressions_fail(self):
        self.assertFalse(compare(fixture(), [fixture(106)] * 3)["accepted"])
        self.assertTrue(compare(fixture(), [fixture(106), fixture(99), fixture(104)])["accepted"])
        self.assertTrue(compare(fixture(), [fixture(105)] * 3)["accepted"])

    def test_frame_percentiles_are_compared(self):
        self.assertFalse(compare(fixture(), [fixture(p95=10)] * 3)["accepted"])

    def test_negative_overrun_increase_is_a_regression(self):
        self.assertFalse(compare(fixture(p95=-2), [fixture(p95=-1)] * 3)["accepted"])
        self.assertTrue(compare(fixture(p95=-2), [fixture(p95=-3)] * 3)["accepted"])

    def test_empty_missing_and_nonfinite_results_fail(self):
        for broken in ({}, fixture(float("nan")), fixture(float("inf"))):
            with self.assertRaises(ValueError): compare(fixture(), [broken] * 3)
        with self.assertRaises(ValueError): compare(fixture(), [fixture()] * 2)
        bad = fixture()
        del bad["benchmarks"][1]
        with self.assertRaises(ValueError): compare(fixture(), [bad] * 3)

    def test_frame_count_is_not_treated_as_a_speed_measurement(self):
        report = fixture()
        report["benchmarks"][0]["metrics"]["frameCount"] = {"median": 100}
        self.assertTrue(compare(report, [fixture()] * 3)["accepted"])

    def test_every_workload_requires_a_timing_measurement(self):
        report = fixture()
        report["benchmarks"].append({"name": "empty rendering", "metrics": {"frameCount": {"median": 100}}})
        with self.assertRaises(ValueError): compare(report, [report] * 3)

    def test_unknown_metric_requires_classification(self):
        report = fixture()
        report["benchmarks"][0]["metrics"]["throughput"] = {"median": 500}
        with self.assertRaises(ValueError): compare(report, [report] * 3)

    def test_device_identity_must_match_the_benchmark_context(self):
        bad = fixture()
        bad["context"]["build"]["sdk"] = 34
        with self.assertRaises(ValueError): compare(fixture(), [bad] * 3)

    def test_cli_writes_report_and_distinguishes_regression_from_invalid_evidence(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            device = {
                "deviceId": "fixture", "osBuild": "test", "refreshHz": 120, "fontScale": 1,
                "powerSave": False, "compilationMode": "None", "appState": "fresh-onboarding",
                "ramGb": 8, "isPhysical": True, "sourceRevision": "test",
            }
            baseline, info = root / "baseline.json", root / "device.json"
            baseline.write_text(json.dumps(fixture()))
            info.write_text(json.dumps(device))
            candidates = [root / f"candidate-{i}.json" for i in range(3)]
            for i, path in enumerate(candidates): path.write_text(json.dumps(fixture(106 + i)))
            output = root / "comparison.json"
            command = [sys.executable, str(Path(__file__).with_name("performance_compare.py")),
                       "--baseline", str(baseline), "--candidate", *map(str, candidates),
                       "--baseline-device", str(info), "--candidate-device", str(info), "--output", str(output)]
            completed = subprocess.run(command, check=False, capture_output=True, text=True)
            self.assertEqual(1, completed.returncode, completed.stderr)
            self.assertFalse(json.loads(output.read_text())["accepted"])
            candidates[0].write_text(json.dumps(fixture(100)))
            self.assertEqual(0, subprocess.run(command, check=False, capture_output=True).returncode)
            info.write_text(json.dumps(dict(device, isPhysical=False)))
            self.assertEqual(2, subprocess.run(command, check=False, capture_output=True).returncode)

    def test_physical_display_and_compilation_settings_are_required(self):
        device = {
            "deviceId": "fixture", "osBuild": "test", "refreshHz": 120, "fontScale": 1,
            "powerSave": False, "compilationMode": "None", "appState": "fresh-onboarding",
            "ramGb": 8, "isPhysical": True, "sourceRevision": "abc",
        }
        validate_devices(device, device)
        for key, value in (("isPhysical", False), ("refreshHz", 60), ("fontScale", 1.3), ("compilationMode", "Full"), ("appState", "provisioned")):
            bad = copy.deepcopy(device)
            bad[key] = value
            with self.assertRaises(ValueError): validate_devices(device, bad)
        with self.assertRaises(ValueError): validate_devices({}, device)

    def test_baseline_cannot_be_reused_as_candidate_and_malformed_metrics_exits_2_and_clears_output(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            device = {
                "deviceId": "fixture", "osBuild": "test", "refreshHz": 120, "fontScale": 1.0,
                "powerSave": False, "compilationMode": "None", "appState": "fresh-onboarding",
                "ramGb": 8, "isPhysical": True, "sourceRevision": "abc",
            }
            baseline, info = root / "baseline.json", root / "device.json"
            baseline.write_text(json.dumps(fixture()))
            info.write_text(json.dumps(device))
            c1, c2, c3 = (root / f"c-{i}.json" for i in range(3))
            for p in (c1, c2, c3): p.write_text(json.dumps(fixture(120)))
            output = root / "comparison.json"
            output.write_text('{"stale": true}\n')
            # DSH-211: baseline path inside --candidate must exit 2 and clear stale output.
            cmd_dup = [sys.executable, str(Path(__file__).with_name("performance_compare.py")),
                       "--baseline", str(baseline), "--candidate", str(baseline), str(c1), str(c2),
                       "--baseline-device", str(info), "--candidate-device", str(info), "--output", str(output)]
            res_dup = subprocess.run(cmd_dup, check=False, capture_output=True, text=True)
            self.assertEqual(2, res_dup.returncode, res_dup.stderr)
            self.assertFalse(output.exists())

            # DSH-214: metrics: null must exit 2 (not 1) and remove stale output.
            output.write_text('{"stale": true}\n')
            broken = fixture()
            broken["benchmarks"][0]["metrics"] = None
            c1.write_text(json.dumps(broken))
            cmd_bad = [sys.executable, str(Path(__file__).with_name("performance_compare.py")),
                       "--baseline", str(baseline), "--candidate", str(c1), str(c2), str(c3),
                       "--baseline-device", str(info), "--candidate-device", str(info), "--output", str(output)]
            res_bad = subprocess.run(cmd_bad, check=False, capture_output=True, text=True)
            self.assertEqual(2, res_bad.returncode, res_bad.stderr)
            self.assertFalse(output.exists())

    def test_classname_disambiguates_same_method_names_and_empty_settings_rejected(self):
        # DSH-212: same method name in two classes is distinct.
        rep = {"context": {"build": {"model": "fixture", "sdk": 35}}, "benchmarks": [
            {"className": "com.dsh.ClassA", "name": "run", "metrics": {"timeToInitialDisplayMs": {"median": 100}}},
            {"className": "com.dsh.ClassB", "name": "run", "metrics": {"timeToInitialDisplayMs": {"median": 200}}},
        ]}
        self.assertTrue(compare(rep, [copy.deepcopy(rep) for _ in range(3)])["accepted"])
        other_class = copy.deepcopy(rep)
        other_class["benchmarks"][1]["className"] = "com.dsh.ClassC"
        with self.assertRaises(ValueError):
            compare(rep, [other_class] * 3)

        # DSH-213: empty or null SETTINGS fields are rejected.
        device = {
            "deviceId": "fixture", "osBuild": "test", "refreshHz": 120, "fontScale": 1.0,
            "powerSave": False, "compilationMode": "None", "appState": "fresh-onboarding",
            "ramGb": 8, "isPhysical": True, "sourceRevision": "abc",
        }
        for key, bad_val in (("deviceId", ""), ("osBuild", "   "), ("compilationMode", None),
                             ("appState", ""), ("fontScale", None), ("powerSave", None)):
            bad = dict(device, **{key: bad_val})
            with self.assertRaises(ValueError, msg=f"expected rejection for {key}={bad_val!r}"):
                validate_devices(bad, bad)


if __name__ == "__main__": unittest.main()
