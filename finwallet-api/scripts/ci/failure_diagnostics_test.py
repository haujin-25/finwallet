from pathlib import Path
from tempfile import TemporaryDirectory
import subprocess
from unittest import TestCase
from unittest.mock import Mock, patch

from deployment_smoke import prepare_application_images, report_monitoring_failure
from failure_diagnostics import classify, container_fields, maven_details, sample_file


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

    def test_unfamiliar_maven_error_preserves_structured_cause_and_sqlstate(self):
        with TemporaryDirectory() as directory:
            xml = Path(directory) / "report.xml"
            xml.write_text(
                '<testsuite name="finwallet_api.FinwalletApiApplicationTests">'
                '<testcase name="contextLoads"><error type="java.lang.IllegalStateException">'
                'Caused by: org.example.UnfamiliarStartupException: credential-canary\n'
                'SQL State : 42P07\n'
                '</error></testcase></testsuite>')
            output = maven_details(
                b"[ERROR] Failed to execute goal org.apache.maven.plugins:maven-surefire-plugin:3.5.5:test "
                b"credential-canary", xml)
        self.assertIn("org.example.UnfamiliarStartupException", output)
        self.assertIn("java.lang.IllegalStateException", output)
        self.assertIn("SQLSTATE=42P07", output)
        self.assertIn("#contextLoads", output)
        self.assertIn("maven-surefire-plugin:3.5.5:test", output)
        self.assertNotIn("credential-canary", output)

    def test_maven_inputs_are_bounded_and_oversized_xml_is_omitted(self):
        with TemporaryDirectory() as directory:
            log = Path(directory) / "maven.log"
            xml = Path(directory) / "report.xml"
            log.write_bytes(b"x" * 100_000 + b"\nCaused by: org.example.FinalFailureException: credential-canary")
            xml.write_bytes(b"x" * 300_000)
            sampled = sample_file(log)
            self.assertLess(len(sampled), 66_000)
            output = maven_details(sampled, xml)
        self.assertIn("surefire=omitted", output)
        self.assertIn("org.example.FinalFailureException", output)
        self.assertNotIn("credential-canary", output)

    def test_compose_failure_identifies_substage_and_rethrows_original_error(self):
        for succeeded, category in ((False, "Compose configuration validation"),
                                    (True, "Compose application image build")):
            with self.subTest(category=category):
                stack = Mock()
                error = subprocess.CalledProcessError(37, ["docker", "credential-canary"],
                    b"#1 [gateway 1/3] FROM image\ntarget gateway: failed to solve: credential-canary")
                stack.call.side_effect = (["", error] if succeeded else [error])
                lines = []
                with self.assertRaises(subprocess.CalledProcessError) as caught:
                    prepare_application_images(stack, "linux/amd64", lines.append)
                self.assertIs(caught.exception, error)
                output = "\n".join(lines)
                self.assertIn("command=" + category, output)
                self.assertIn("exit=37, deadline=not indicated", output)
                self.assertNotIn("credential-canary", output)
                if succeeded:
                    self.assertIn("last success=Compose configuration validation", output)
                    self.assertIn("gateway=failed", output)

    def test_compose_deadline_keeps_original_error_if_evidence_write_fails(self):
        stack = Mock()
        error = subprocess.TimeoutExpired(["docker"], 1200)
        stack.call.side_effect = error
        lines = []
        with self.assertRaises(subprocess.TimeoutExpired):
            prepare_application_images(stack, "linux/amd64", lines.append)
        self.assertIn("exit=unavailable, deadline=expired", lines[0])
        stack.call.side_effect = error
        with self.assertRaises(subprocess.TimeoutExpired) as caught:
            prepare_application_images(stack, "linux/amd64", Mock(side_effect=OSError))
        self.assertIs(caught.exception, error)
