"""Fail-closed Docker evidence fixtures without touching a real Docker instance."""

import contextlib
import io
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import container_images


class BuildDiagnosticsTest(unittest.TestCase):
    def test_failed_build_keeps_bounded_classifications_without_raw_bytes(self):
        program = (
            "import sys; print('could not transfer artifact user:synthetic-secret', flush=True);"
            "print('x'*1000000); print('Dockerfile parse error synthetic-secret');"
            "[print('compilation error synthetic-secret') for _ in range(100)];"
            "print('failed to solve synthetic-secret'); sys.exit(17)"
        )

        popen = subprocess.Popen
        with patch.object(container_images.subprocess, "Popen",
                          side_effect=lambda _command, **opts: popen([sys.executable, "-c", program], **opts)):
            with self.assertRaises(subprocess.CalledProcessError) as failure:
                container_images.build_docker(".", timeout=10)
        self.assertEqual(failure.exception.returncode, 17)
        evidence = "\n".join(failure.exception.build_diagnostics)
        self.assertIn("Maven compilation failed", evidence)
        self.assertIn("BuildKit solver failed", evidence)
        self.assertIn("truncated", evidence)
        self.assertNotIn("synthetic-secret", evidence)
        self.assertLess(len(evidence), 4096)

    def test_failed_build_classifies_eof_without_leaking_or_repeating_output(self):
        canary = "synthetic-eof-credential"
        for ending in ("", "\n"):
            with self.subTest(ending=ending):
                output = f"could not resolve dependencies {canary}{ending}"
                program = f"import sys; sys.stdout.write({output!r}); sys.exit(17)"
                popen = subprocess.Popen
                with patch.object(container_images.subprocess, "Popen",
                                  side_effect=lambda _cmd, **opts: popen([sys.executable, "-c", program], **opts)):
                    with self.assertRaises(subprocess.CalledProcessError) as failure:
                        container_images.build_docker(".", timeout=10)
                self.assertEqual(failure.exception.returncode, 17)
                self.assertEqual(failure.exception.build_diagnostics, [
                    "Maven dependency resolution failed",
                    "Unclassified build output omitted.",
                ])

    def test_failed_build_prevents_scanning_and_retains_stage_diagnostics(self):
        failure = subprocess.CalledProcessError(17, "docker")
        failure.build_diagnostics = ["Maven artifact transfer failed"]
        with tempfile.TemporaryDirectory() as directory, (
            patch.dict(os.environ, {"CI_DIAGNOSTICS_DIR": directory})
        ), patch.object(sys, "argv", ["verify", "--security"]), (
            patch.object(container_images, "validate_compose", return_value={})
        ), patch.object(container_images, "stage_context", return_value=Path(directory)), (
            patch.object(container_images, "build_docker", side_effect=failure)
        ), patch.object(container_images.subprocess, "run"), contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(container_images.main(), 1)
            summary = (Path(directory) / "summary.txt").read_text()
            self.assertIn("backend image build (exit 17)", summary)
            self.assertIn("Maven artifact transfer failed", summary)
            self.assertFalse((Path(directory) / "security-report.json").exists())

    def test_incomplete_scan_evidence_fails_even_if_every_image_builds(self):
        with tempfile.TemporaryDirectory() as directory, (
            patch.dict(os.environ, {"CI_DIAGNOSTICS_DIR": directory})
        ), patch.object(sys, "argv", ["verify", "--security"]), (
            patch.object(container_images, "validate_compose", return_value={})
        ), patch.object(container_images, "stage_context", return_value=Path(directory)), (
            patch.object(container_images, "build_docker")
        ), patch.object(container_images, "verify_image", return_value=("21", 1)), (
            patch.object(container_images.subprocess, "run")
        ), patch("security_scan.assess_images", return_value=False), contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(container_images.main(), 1)
            self.assertIn("Image security evidence is incomplete", (Path(directory) / "summary.txt").read_text())
