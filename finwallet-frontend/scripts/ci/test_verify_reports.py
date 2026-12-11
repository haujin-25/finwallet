"""Fixtures for the Vitest evidence gate."""

from pathlib import Path
import json
import tempfile
import unittest

from verify_reports import verify


class ReportTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.report = self.root / "report.json"
        self.policy = {"src/auth.test.ts": ["rotation"], "src/money.test.ts": ["exact sen"]}
        self.cases = {file: [(name, "passed") for name in names] for file, names in self.policy.items()}

    def write_report(self, **overrides):
        results = []
        statuses = []
        for file, cases in self.cases.items():
            statuses.extend(status for _, status in cases)
            results.append({
                "name": str(self.root / file),
                "status": "failed" if any(status == "failed" for _, status in cases) else "passed",
                "assertionResults": [
                    {"fullName": name, "status": status, "failureMessages": ["SYNTHETIC_SECRET"]}
                    for name, status in cases
                ],
            })
        report = {
            "startTime": 10,
            "success": "failed" not in statuses,
            "numTotalTests": len(statuses),
            "numPassedTests": statuses.count("passed"),
            "numFailedTests": statuses.count("failed"),
            "numPendingTests": statuses.count("pending") + statuses.count("skipped"),
            "numTodoTests": statuses.count("todo"),
            "testResults": results,
        } | overrides
        self.report.write_text(json.dumps(report), encoding="utf-8")

    def decision(self):
        return verify(self.report, self.root, self.policy, earliest=10)

    def rejects(self, expected):
        _, problems = self.decision()
        output = "\n".join(problems)
        self.assertIn(expected, output)
        self.assertNotIn("SYNTHETIC_SECRET", output)

    def test_complete_and_increased_counts(self):
        self.write_report()
        self.assertEqual(self.decision()[0]["passed"], 2)
        self.assertFalse(self.decision()[1])
        self.cases["src/new.test.ts"] = [("new case", "passed")]
        self.write_report()
        self.assertEqual(self.decision()[0]["passed"], 3)
        self.assertFalse(self.decision()[1])

    def test_missing_report(self):
        self.rejects("Missing Vitest JSON report")

    def test_malformed(self):
        self.report.write_text("{", encoding="utf-8")
        self.rejects("Malformed")

    def test_zero_executed(self):
        self.cases.clear()
        self.write_report()
        self.rejects("Require passing tests")

    def test_failure_skip_or_todo(self):
        for status in ("failed", "pending", "skipped", "todo"):
            with self.subTest(status=status):
                self.cases["src/auth.test.ts"] = [("rotation", status)]
                self.write_report()
                self.rejects("Require passing tests")
                self.rejects("Missing passing mandatory case")

    def test_missing_mandatory_file(self):
        del self.cases["src/auth.test.ts"]
        self.write_report()
        self.rejects("Missing mandatory test file")

    def test_partial_mandatory_file(self):
        self.cases["src/auth.test.ts"] = [("login", "passed")]
        self.write_report()
        self.rejects("Missing passing mandatory case")

    def test_stale(self):
        self.write_report(startTime=9)
        self.rejects("predates this run")

    def test_duplicate(self):
        self.cases["src/auth.test.ts"].append(("rotation", "passed"))
        self.write_report()
        self.rejects("duplicate")

    def test_duplicate_test_file(self):
        self.write_report()
        data = json.loads(self.report.read_text(encoding="utf-8"))
        data["testResults"].append(data["testResults"][0])
        self.report.write_text(json.dumps(data), encoding="utf-8")
        self.rejects("duplicate")

    def test_inconsistent_counts(self):
        self.write_report(numPassedTests=3)
        self.rejects("inconsistent")
