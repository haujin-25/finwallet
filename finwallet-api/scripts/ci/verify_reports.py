"""Verify fresh single-module Maven Surefire XML without emitting raw report content."""

import argparse
from collections import Counter
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET

POLICY = Path(__file__).with_name("required-tests.json")


def verify(directory, policy):
    problems = []
    totals = Counter(tests=0, failures=0, errors=0, skipped=0)
    suites = {}
    reports = sorted(directory.glob("TEST-*.xml"))
    if not reports:
        problems.append("Surefire report directory is missing or empty.")
    for report in reports:
        try:
            suite = ET.parse(report).getroot()
            name = suite.attrib["name"]
            if suite.tag != "testsuite" or report.name != f"TEST-{name}.xml" or name in suites:
                raise ValueError
            cases = suite.findall("testcase")
            counts = Counter(tests=len(cases), failures=0, errors=0, skipped=0)
            identities = set()
            methods = Counter()
            for case in cases:
                identity = case.attrib["name"]
                if not identity or identity in identities or case.get("classname") != name:
                    raise ValueError
                identities.add(identity)
                outcomes = [child.tag for child in case
                            if child.tag not in {"system-out", "system-err"}]
                if not outcomes:
                    methods[re.split(r"[\[(]", identity, maxsplit=1)[0]] += 1
                elif outcomes in (["failure"], ["error"], ["skipped"]):
                    counts[{"failure": "failures", "error": "errors", "skipped": "skipped"}[outcomes[0]]] += 1
                else:
                    raise ValueError
            if any(int(suite.attrib[key]) != count for key, count in counts.items()):
                raise ValueError
        except (ET.ParseError, OSError, KeyError, ValueError):
            problems.append("Malformed, duplicate, or inconsistent Surefire report.")
            continue
        suites[name] = methods
        totals.update(counts)
        if not cases or any(counts[k] for k in ("failures", "errors", "skipped")):
            label = name if name in policy else "Non-mandatory suite"
            problems.append(f"{label}: tests={counts['tests']}, failures={counts['failures']}, "
                            f"errors={counts['errors']}, skipped={counts['skipped']}.")
    if not totals["tests"]:
        problems.append("Zero tests reported.")
    for name, minimums in policy.items():
        if name not in suites:
            problems.append(f"Missing mandatory suite: {name}.")
            continue
        for method, minimum in minimums.items():
            if suites[name][method] < minimum:
                problems.append(f"Missing passing mandatory cases: {name}#{method} "
                                f"({suites[name][method]}/{minimum}).")
    return totals, problems


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report_directory", type=Path)
    args = parser.parse_args()
    policy = json.loads(POLICY.read_text(encoding="utf-8"))
    if not policy or any(not methods or any(type(n) is not int or n < 1 for n in methods.values())
                         for methods in policy.values()):
        raise SystemExit("Invalid mandatory test policy.")
    totals, problems = verify(args.report_directory, policy)
    print("Surefire evidence — " + ", ".join(f"{k}={v}" for k, v in totals.items()))
    for problem in problems:
        print(problem)
    if not problems:
        print(f"Mandatory cases verified across {len(policy)} suites.")
    return 1 if problems else 0


if __name__ == "__main__":
    raise SystemExit(main())
