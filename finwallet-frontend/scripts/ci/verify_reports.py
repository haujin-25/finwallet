"""Check fresh Vitest JSON evidence without publishing raw report content."""

import argparse
from collections import Counter
import json
from pathlib import Path

STATUSES = {
    "passed": "numPassedTests",
    "failed": "numFailedTests",
    "pending": "numPendingTests",
    "skipped": "numPendingTests",
    "todo": "numTodoTests",
}


def verify(report, root, policy, earliest):
    counts = Counter(files=0, passed=0, failed=0, skipped=0, todo=0)
    problems = []
    suites = {}
    try:
        data = json.loads(report.read_text(encoding="utf-8"))
        if type(data["startTime"]) is not int or data["startTime"] < earliest:
            return counts, ["Vitest evidence predates this run."]
        if not isinstance(data["testResults"], list):
            raise ValueError
        for suite in data["testResults"]:
            path = Path(suite["name"]).resolve().relative_to(root).as_posix()
            if path in suites or not isinstance(suite["assertionResults"], list):
                raise ValueError
            cases = {}
            for case in suite["assertionResults"]:
                name, status = case["fullName"], case["status"]
                if not isinstance(name, str) or not name or name in cases or status not in STATUSES:
                    raise ValueError
                cases[name] = status
                counts["skipped" if status == "pending" else status] += 1
            if not cases or suite["status"] != "passed":
                problems.append(f"Incomplete or unsuccessful test file: {path if path in policy else '(additional file)'}")
            counts["files"] += 1
            suites[path] = cases
        tests = sum(counts[k] for k in ("passed", "failed", "skipped", "todo"))
        expected = {"numTotalTests": tests, **{
            key: counts["skipped" if status == "pending" else status]
            for status, key in STATUSES.items()
        }}
        if any(type(data[key]) is not int or data[key] != value for key, value in expected.items()):
            raise ValueError
        if data["success"] is not True or not counts["passed"] or counts["failed"] or counts["skipped"] or counts["todo"]:
            problems.append("Require passing tests with zero failures, skips or todos.")
    except FileNotFoundError:
        return counts, ["Missing Vitest JSON report."]
    except (OSError, UnicodeError, ValueError, KeyError, TypeError):
        return counts, ["Malformed, duplicate or inconsistent Vitest JSON evidence."]
    for file, required in policy.items():
        if file not in suites:
            problems.append(f"Missing mandatory test file: {file}")
        else:
            for name in required:
                if suites[file].get(name) != "passed":
                    problems.append(f"Missing passing mandatory case: {file} — {name}")
    return counts, problems


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", type=Path)
    parser.add_argument("earliest", type=int, help="UTC epoch milliseconds captured before Vitest")
    args = parser.parse_args()
    policy = json.loads(Path(__file__).with_name("required-tests.json").read_text(encoding="utf-8"))
    if not policy or any(not cases or len(set(cases)) != len(cases) for cases in policy.values()):
        raise SystemExit("Invalid mandatory test policy.")
    counts, problems = verify(args.report, Path.cwd().resolve(), policy, args.earliest)
    print("Vitest evidence — " + ", ".join(f"{k}={v}" for k, v in counts.items()))
    for problem in problems:
        print(problem)
    if not problems:
        print(f"Verified {sum(map(len, policy.values()))} mandatory cases across {len(policy)} files.")
    return 1 if problems else 0


if __name__ == "__main__":
    raise SystemExit(main())
