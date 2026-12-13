import subprocess
from unittest import TestCase
from unittest.mock import Mock, patch

from deployment_smoke import report_monitoring_failure
from failure_diagnostics import classify, container_fields


class FailureDiagnosticsTest(TestCase):
    def test_classifies_maven_output_without_reproducing_private_text(self):
        raw = b"FlywayMigrateException: migration failed\nERROR: 42501 credential-canary"
        self.assertEqual(classify(raw), "database authorization, Flyway migration")
        self.assertEqual(classify("credential-canary"), "unclassified")

    def test_reports_compose_exit_and_classifies_runtime_error(self):
        stack = Mock()
        stack.call.return_value = "a" * 64
        lines = []
        error = subprocess.CalledProcessError(17, ["docker"], "error mounting credential-canary")
        with patch("deployment_smoke.command", return_value=(
                '{"Status":"created","ExitCode":125,"OOMKilled":false,'
                '"Error":"failed to create task credential-canary","Health":null}')):
            report_monitoring_failure(stack, "optional monitoring container startup", error, lines.append)
        output = "\n".join(lines)
        self.assertIn("exit=17", output)
        self.assertIn("mount configuration", output)
        self.assertIn("state=created, health=unavailable, exit=125, oom=no, runtime category=OCI runtime start", output)
        self.assertNotIn("credential-canary", output)

    def test_timeout_and_missing_inspection_keep_original_diagnostic(self):
        stack = Mock()
        stack.call.side_effect = OSError("credential-canary")
        lines = []
        report_monitoring_failure(stack, "pinned monitoring image acquisition",
                                  subprocess.TimeoutExpired(["private-command"], 30), lines.append)
        self.assertIn("deadline=expired", lines[0])
        self.assertEqual(len(lines), 3)
        self.assertTrue(all("credential-canary" not in line and "private-command" not in line for line in lines))

    def test_unknown_runtime_fields_do_not_republish_values(self):
        self.assertEqual(container_fields({"Status": "credential-canary", "ExitCode": "credential-canary",
                                           "Health": {"Status": "credential-canary"}}),
                         "state=unknown, health=unavailable, exit=unavailable, oom=unavailable, runtime category=none reported")
