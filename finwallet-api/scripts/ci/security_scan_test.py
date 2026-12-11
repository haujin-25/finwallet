"""Exercise the security gate with reports that contain no real credentials."""

from datetime import UTC, date, datetime, timedelta
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import security_scan as gate


def report(**result):
    return {"SchemaVersion": 2, "ArtifactName": "fixture", "Results": [{"Type": "bun", **result}]}


class SecurityGateTest(unittest.TestCase):
    def test_complete_evidence_passes_with_no_blockers(self):
        with TemporaryDirectory() as directory:
            scan = object.__new__(gate.Scan)
            scan.output = Path(directory) / "report.json"
            scan.report = dict(scans=[{"target": "fixture"}], findings=[], secrets=[])
            self.assertTrue(scan.finish(["fixture"]))
            self.assertTrue(gate.load(scan.output)["complete"])

    def test_missing_coverage_and_blocking_findings_fail(self):
        with TemporaryDirectory() as directory:
            scan = object.__new__(gate.Scan)
            scan.output = Path(directory) / "report.json"
            scan.report = dict(scans=[], findings=[{"disposition": "blocked"}], secrets=[])
            with self.assertRaisesRegex(ValueError, "Missing mandatory"):
                scan.finish(["fixture"])
            scan.report["scans"] = [{"target": "fixture"}]
            self.assertFalse(scan.finish(["fixture"]))
            scan.report.update(findings=[], secrets=[{"rule": "fixture"}])
            self.assertFalse(scan.finish(["fixture"]))

    def test_missing_and_malformed_reports_fail(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "required.json"
            with self.assertRaisesRegex(ValueError, "Missing or malformed"):
                gate.load(path)
            path.write_text("{")
            with self.assertRaisesRegex(ValueError, "Missing or malformed"):
                gate.load(path)
        for payload in ({"SchemaVersion": 2, "ArtifactName": "fixture"}, report(Packages={})):
            with self.assertRaises(ValueError):
                gate.parse_report(payload, "frontend", ("bun",))

    def test_stale_or_duplicate_evidence_fails(self):
        now = datetime.now(UTC)
        with TemporaryDirectory() as directory:
            path = Path(directory) / "report.json"
            raw = dict(report(), Trivy={"Version": gate.TRIVY_VERSION}, ArtifactType="filesystem",
                       CreatedAt=(now - timedelta(minutes=2)).isoformat())
            path.write_text(json.dumps(raw))
            with self.assertRaisesRegex(ValueError, "timestamp"):
                gate.Scan.evidence(path, now, "fixture", "filesystem")
            raw["CreatedAt"] = now.isoformat()
            path.write_text(json.dumps(raw))
            self.assertEqual(raw, gate.Scan.evidence(path, now, "fixture", "filesystem"))
            scan = object.__new__(gate.Scan)
            scan.report = {"scans": [{"target": "fixture"}, {"target": "fixture"}]}
            with self.assertRaisesRegex(ValueError, "Missing mandatory"):
                scan.finish(["fixture"])

    def test_empty_analyzer_fails(self):
        with self.assertRaisesRegex(ValueError, "inventory is empty"):
            gate.parse_report(report(), "frontend", ("bun",))

    def test_severity_and_scope_preserved(self):
        inventory, findings = gate.parse_report(report(
            Packages=[{"ID": "a", "Dev": True}, {"ID": "b"}],
            Vulnerabilities=[{"PkgID": "a", "Severity": "CRITICAL", "PkgName": "a",
                              "InstalledVersion": "1.0", "VulnerabilityID": "FIXTURE-1",
                              "FixedVersion": "2.0"}]), "frontend", ("bun",), "bun")
        self.assertEqual(2, inventory["bun"])
        self.assertEqual("development", findings[0]["scope"])
        self.assertIn(findings[0]["severity"], gate.BLOCK)

    def test_exception_expiry_and_identity(self):
        today = date(2030, 1, 1)
        record = dict(target="frontend", scope="runtime", id="FIXTURE-1", package="fixture", installed="1.0",
                      owner="Security", reason="Reviewed fixture", approval="Review 42", expires="2029-12-31")
        with self.assertRaisesRegex(ValueError, "Expired"):
            gate.exceptions([record], today)
        record["expires"] = "2030-01-10"
        self.assertEqual({("frontend", "runtime", "FIXTURE-1", "fixture", "1.0"): "2030-01-10"},
                         gate.exceptions([record], today))

    def test_database_freshness(self):
        now = datetime(2030, 1, 1, tzinfo=UTC)
        meta = {"UpdatedAt": (now - timedelta(hours=2)).isoformat(),
                "NextUpdate": (now + timedelta(hours=2)).isoformat()}
        self.assertTrue(gate.validate_database(meta, now, timedelta(hours=36)))
        with self.assertRaisesRegex(ValueError, "stale"):
            gate.validate_database(meta, now + timedelta(hours=3), timedelta(hours=36))

    def test_secret_evidence_omits_match_and_source(self):
        token = "synthetic diagnostic canary"
        data = report(Target="source.txt", Secrets=[{"RuleID": "fixture", "StartLine": 3,
                                                    "Match": token, "Code": {"Lines": [token]}}])
        result = gate.secret_evidence(data, {"source.txt"})
        self.assertEqual([{"path": "source.txt", "line": 3, "rule": "fixture"}], result)
        self.assertNotIn(token, json.dumps(result))
        with self.assertRaisesRegex(ValueError, "unexpected path"):
            gate.secret_evidence(data, set())

    def test_scanner_failure_is_fatal(self):
        with patch.object(gate.subprocess, "run", return_value=gate.subprocess.CompletedProcess(
            ["trivy"], 1, "", "synthetic diagnostic canary"
        )):
            with self.assertRaisesRegex(ValueError, "^Mandatory command trivy exit 1"):
                gate.execute(["trivy"])


if __name__ == "__main__":
    unittest.main()
