"""Fixtures for the backend report gate."""

from collections import Counter
from pathlib import Path
import tempfile
import unittest
import xml.etree.ElementTree as ET

from verify_reports import verify


class VerifyReportsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.directory = Path(temp.name)
        self.policy = {"TransferTest": {"atomic": 1, "concurrent": 2}, "RedisTest": {"usesRedis": 1}}

    def report(self, name, cases):
        counts = Counter(outcome for _, outcome in cases)
        suite = ET.Element("testsuite", name=name, tests=str(len(cases)),
                           failures=str(counts["failure"]), errors=str(counts["error"]),
                           skipped=str(counts["skipped"]))
        for case, outcome in cases:
            entry = ET.SubElement(suite, "testcase", name=case, classname=name)
            if outcome:
                ET.SubElement(entry, outcome).text = "SYNTHETIC_SECRET"
        path = self.directory / f"TEST-{name}.xml"
        ET.ElementTree(suite).write(path)
        return path

    def complete(self):
        self.report("TransferTest", [("atomic", ""), ("concurrent()[1]", ""), ("concurrent()[2]", "")])
        self.report("RedisTest", [("usesRedis", "")])

    def decision(self):
        return verify(self.directory, self.policy)

    def check_rejection(self, message):
        _, problems = self.decision()
        self.assertIn(message, "\n".join(problems))
        self.assertNotIn("SYNTHETIC_SECRET", "\n".join(problems))

    def test_accepts_passing_suites(self):
        self.complete()
        totals, problems = self.decision()
        self.assertEqual(totals["tests"], 4)
        self.assertFalse(problems)

    def test_missing_suite(self):
        self.complete()
        (self.directory / "TEST-RedisTest.xml").unlink()
        self.check_rejection("Missing mandatory suite: RedisTest")

    def test_skipped_mandatory_case(self):
        self.complete()
        self.report("RedisTest", [("usesRedis", "skipped")])
        self.check_rejection("skipped=1")
        self.check_rejection("RedisTest#usesRedis")

    def test_empty_or_missing_report_directory(self):
        self.check_rejection("Zero tests")
        self.directory /= "missing"
        self.check_rejection("missing or empty")

    def test_malformed_report(self):
        self.complete()
        (self.directory / "TEST-RedisTest.xml").write_text("<testsuite")
        self.check_rejection("Malformed")

    def test_failure_or_error_in_any_suite_is_rejected(self):
        self.complete()
        for outcome, label in (("error", "errors"), ("failure", "failures")):
            with self.subTest(outcome=outcome):
                self.report("OtherTest", [("case", outcome)])
                self.check_rejection(f"{label}=1")

    def test_zero_case_suite(self):
        self.complete()
        self.report("RedisTest", [])
        self.check_rejection("RedisTest: tests=0")

    def test_increased_total(self):
        self.complete()
        self.report("NewTest", [("newCase", "")])
        totals, problems = self.decision()
        self.assertEqual(totals["tests"], 5)
        self.assertFalse(problems)

    def test_partial_parameterized_suite(self):
        self.complete()
        self.report("TransferTest", [("atomic", ""), ("concurrent()[1]", "")])
        self.check_rejection("TransferTest#concurrent (1/2)")

    def test_duplicate_test_identity(self):
        self.complete()
        self.report("TransferTest", [("atomic", ""), ("concurrent()[1]", ""), ("concurrent()[1]", "")])
        self.check_rejection("Malformed")

    def test_copy_of_report_cannot_satisfy_another_suite(self):
        self.complete()
        (self.directory / "TEST-Duplicate.xml").write_bytes(
            (self.directory / "TEST-RedisTest.xml").read_bytes())
        self.check_rejection("Malformed")

    def test_declared_test_count_must_match_testcases(self):
        self.complete()
        path = self.directory / "TEST-RedisTest.xml"
        path.write_text(path.read_text().replace('tests="1"', 'tests="2"'))
        self.check_rejection("inconsistent")

    def test_skip_in_additional_suite_is_rejected(self):
        self.complete()
        self.report("NewTest", [("skippedCase", "skipped")])
        self.check_rejection("skipped=1")
