"""Compare repeated physical Macrobenchmark reports without accepting mismatched workloads."""
import argparse
import json
import math
from pathlib import Path

REGRESSION_PERCENT = 5.0
TIMINGS = {"timeToInitialDisplayMs", "timeToFullDisplayMs", "frameDurationCpuMs", "frameOverrunMs"}
SETTINGS = ("deviceId", "osBuild", "refreshHz", "fontScale", "powerSave", "compilationMode", "ramGb", "appState")


def load(path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def validate_devices(baseline, candidate):
    for record in (baseline, candidate):
        if not isinstance(record, dict):
            raise ValueError("Device metadata must be a JSON object")
        if record.get("isPhysical") is not True:
            raise ValueError("Acceptance requires a physical device")
        rev = record.get("sourceRevision")
        if not isinstance(rev, str) or not rev.strip():
            raise ValueError("Source revision is required")
        for key in SETTINGS:
            if key not in record:
                raise ValueError(f"Missing device setting: {key}")
            val = record[key]
            if val is None:
                raise ValueError(f"Device setting must not be null: {key}")
            if key in ("deviceId", "osBuild", "compilationMode", "appState"):
                if not isinstance(val, str) or not val.strip():
                    raise ValueError(f"Device setting must be a non-empty string: {key}")
            elif key == "fontScale":
                if isinstance(val, bool) or not isinstance(val, (float, int)) or not math.isfinite(val) or val <= 0:
                    raise ValueError("Device fontScale must be a positive finite number")
            elif key == "powerSave":
                if not isinstance(val, bool):
                    raise ValueError("Device powerSave must be a boolean")
        if isinstance(record["refreshHz"], bool) or record["refreshHz"] not in (60, 120):
            raise ValueError("Measure at fixed 60 or 120 Hz")
        if isinstance(record["ramGb"], bool) or not isinstance(record["ramGb"], (float, int)) or not math.isfinite(record["ramGb"]) or record["ramGb"] < 8:
            raise ValueError("Reference device requires at least 8 GB RAM")
    if any(baseline[key] != candidate[key] for key in SETTINGS):
        raise ValueError("Device, OS, compilation mode and display/power settings must match")


def metrics(report):
    if not isinstance(report, dict):
        raise ValueError("Benchmark report must be a JSON object")
    result = {}
    cases = report.get("benchmarks")
    if not isinstance(cases, list) or not cases:
        raise ValueError("Empty benchmark report")
    for case in cases:
        if not isinstance(case, dict):
            raise ValueError("Benchmark case must be a JSON object")
        name = case.get("name")
        if not isinstance(name, str) or not name.strip():
            raise ValueError("Benchmark case must have a non-empty name")
        class_name = case.get("className", "")
        if not isinstance(class_name, str):
            raise ValueError(f"Invalid className for benchmark case: {name}")
        raw_params = case.get("params", {})
        if not isinstance(raw_params, dict):
            raise ValueError(f"Invalid params for benchmark case: {name}")
        params = json.dumps(raw_params, sort_keys=True)
        qualified_name = f"{class_name}#{name}" if class_name else name
        start = len(result)
        for group, statistic in (("metrics", "median"), ("sampledMetrics", "P95")):
            if group not in case:
                continue
            group_map = case[group]
            if not isinstance(group_map, dict):
                raise ValueError(f"Invalid {group} object in case: {qualified_name}")
            for key, value in group_map.items():
                if key == "frameCount":
                    continue  # Counts are diagnostic; fewer rendered frames do not mean faster rendering.
                if key not in TIMINGS:
                    raise ValueError(f"Unclassified metric: {key}")
                if not isinstance(value, dict) or statistic not in value:
                    raise ValueError(f"Missing {statistic} for {qualified_name}/{key}")
                number = value[statistic]
                if isinstance(number, bool) or not isinstance(number, (float, int)) or not math.isfinite(number):
                    raise ValueError(f"Invalid value for {qualified_name}/{key}")
                identity = f"{qualified_name}/{params}/{key}/{statistic}"
                if identity in result:
                    raise ValueError(f"Duplicate benchmark: {identity}")
                result[identity] = number
        if len(result) == start:
            raise ValueError(f"No timing measurements in case: {qualified_name}")
    if not result:
        raise ValueError("No comparable metrics")
    return result


def compare(baseline, candidates):
    if len(candidates) < 3:
        raise ValueError("At least three independent candidate reports are required")
    reference = metrics(baseline)
    measured = [metrics(report) for report in candidates]
    if any(set(values) != set(reference) for values in measured):
        raise ValueError("Benchmark cases and metrics must match exactly")
    context = baseline.get("context")
    if not isinstance(context, dict):
        raise ValueError("Benchmark report context must be a JSON object")
    build = context.get("build")
    if not build or any(
        not isinstance(report.get("context"), dict) or report["context"].get("build") != build
        for report in candidates
    ):
        raise ValueError("Benchmark-reported device/OS identity must match")
    rows = []
    for key, before in reference.items():
        values = [report[key] for report in measured]
        # Frame overruns may be negative: increasing them still means slower frames.
        limit = before + abs(before) * REGRESSION_PERCENT / 100
        rows.append({"metric": key, "baseline": before, "candidates": values,
                     "limit": limit, "repeatedRegression": all(value > limit for value in values)})
    return {"thresholdPercent": REGRESSION_PERCENT, "accepted": not any(row["repeatedRegression"] for row in rows),
            "metrics": rows, "scope": "relative performance only; not functional or N19 acceptance"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", required=True)
    parser.add_argument("--candidate", nargs="+", required=True)
    parser.add_argument("--baseline-device", required=True)
    parser.add_argument("--candidate-device", required=True)
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    output_path = Path(args.output)
    try:
        baseline_resolved = Path(args.baseline).resolve()
        candidate_resolved = [Path(path).resolve() for path in args.candidate]
        if len(set(candidate_resolved)) != len(candidate_resolved):
            raise ValueError("Independent reports must have distinct paths")
        if baseline_resolved in candidate_resolved:
            raise ValueError("Baseline report cannot be reused as a candidate report")
        baseline_device, candidate_device = load(args.baseline_device), load(args.candidate_device)
        validate_devices(baseline_device, candidate_device)
        report = compare(load(args.baseline), [load(path) for path in args.candidate])
        report["baselineDevice"] = baseline_device
        report["candidateDevice"] = candidate_device
    except (ValueError, KeyError, TypeError, AttributeError, OSError) as error:
        output_path.unlink(missing_ok=True)
        parser.exit(2, f"Invalid performance evidence: {error}\n")
    output_path.write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    return 0 if report["accepted"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
