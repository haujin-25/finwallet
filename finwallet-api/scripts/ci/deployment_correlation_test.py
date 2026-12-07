"""Deterministic fixtures for the deployed correlation evidence gate."""

import json
from pathlib import Path
import tempfile
import unittest
from uuid import UUID

from deployment_smoke import verify_bff_correlation, verify_gateway_correlation

ROOT = str(UUID(int=1))
WORKER = str(UUID(int=2))
CALLBACK = str(UUID(int=3))
OTHER = str(UUID(int=4))
SINCE = "2026-12-07T00:00:00+00:00"


def event(service, name, **fields):
    return json.dumps({"service": "finwallet-" + service, "event": name, **fields})


class Stack:
    def __init__(self):
        self.calls = []
        self.backend = [
            event("backend", "gateway_request", operation="retrieve", status=200, correlationId=ROOT),
            event("backend", "http_completed", operation="http", status=204,
                  requestId=CALLBACK, correlationId=CALLBACK),
        ]
        self.gateway = [
            event("gateway", "http_completed", operation="http", status=200, correlationId=ROOT),
            event("gateway", "gateway_callback", operation="callback", status=204,
                  correlationId=WORKER, downstreamRequestId=CALLBACK),
        ]

    def call(self, *args):
        self.calls.append(args)
        lines = getattr(self, args[-1])
        if "--tail" in args:
            lines = lines[-int(args[args.index("--tail") + 1]):]
        return "\n".join(lines)


class DeploymentCorrelationTest(unittest.TestCase):
    def test_operation_window_retains_early_events_and_reports_only_counts(self):
        stack = Stack()
        stack.backend.extend(["Hibernate: unrelated SQL", "{ malformed JSON"] * 300)
        stack.gateway[0] = "gateway | " + stack.gateway[0]
        summaries = []
        verify_gateway_correlation(stack, SINCE, ROOT, summaries.append)
        self.assertTrue(all("--since" in call and SINCE in call and "--tail" not in call
                            for call in stack.calls))
        evidence = "\n".join(summaries)
        self.assertIn("matched anchor=1", evidence)
        self.assertIn("callback matches=1", evidence)
        for value in (ROOT, WORKER, CALLBACK, "Hibernate", "malformed JSON"):
            self.assertNotIn(value, evidence)

    def test_another_request_or_unauthenticated_event_cannot_satisfy_anchor(self):
        stack = Stack()
        stack.backend.append(event("backend", "gateway_request", operation="retrieve",
                                   status=200, correlationId=OTHER))
        stack.gateway[0] = event("gateway", "http_completed", operation="http",
                                 status=401, correlationId=ROOT)
        stack.gateway.append(event("gateway", "http_completed", operation="http",
                                   status=200, correlationId=OTHER))
        summaries = []
        with self.assertRaisesRegex(AssertionError, "deposit evidence lookup"):
            verify_gateway_correlation(stack, SINCE, ROOT, summaries.append)
        self.assertIn("matched anchor=0", summaries[0])
        self.assertIn("callback matches=1", summaries[0])

    def test_dispatch_event_cannot_stand_in_for_evidence_lookup(self):
        stack = Stack()
        stack.backend[0] = event("backend", "gateway_request", operation="dispatch",
                                 status=202, correlationId=ROOT)
        with self.assertRaisesRegex(AssertionError, "deposit evidence lookup"):
            verify_gateway_correlation(stack, SINCE, ROOT, lambda _: None)

    def test_missing_or_invalid_anchor_fails_with_counts(self):
        for root in (None, "malformed\nsynthetic-data"):
            with self.subTest(root=root):
                summaries = []
                with self.assertRaisesRegex(AssertionError, "deposit evidence lookup"):
                    verify_gateway_correlation(Stack(), SINCE, root, summaries.append)
                self.assertIn("valid response anchor=0", summaries[0])
                self.assertNotIn("synthetic-data", summaries[0])

    def test_callback_requires_its_own_response_link_and_backend_root(self):
        for downstream, worker_root, backend_root in (
            (OTHER, WORKER, CALLBACK), (ROOT, WORKER, ROOT), (CALLBACK, CALLBACK, CALLBACK),
            (CALLBACK, WORKER, ROOT), (CALLBACK, ROOT, CALLBACK), (None, WORKER, CALLBACK),
        ):
            with self.subTest(downstream=downstream, worker_root=worker_root, backend_root=backend_root):
                stack = Stack()
                stack.gateway[1] = event("gateway", "gateway_callback", operation="callback", status=204,
                                         correlationId=worker_root, downstreamRequestId=downstream)
                stack.backend[1] = event("backend", "http_completed", operation="http", status=204,
                                         requestId=downstream, correlationId=backend_root)
                with self.assertRaisesRegex(AssertionError, "signed callback response link"):
                    verify_gateway_correlation(stack, SINCE, ROOT, lambda _: None)

    def test_bff_requires_a_valid_response_id_join(self):
        stack = Stack()
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "bff.log"
            log.write_text(event("bff", "upstream_completed", downstreamRequestId=CALLBACK,
                                 note="JSON with | separator"))
            verify_bff_correlation(stack, SINCE, log, lambda _: None)
            for value in (OTHER, None, "invalid\nsynthetic-data"):
                with self.subTest(value=value):
                    log.write_text(event("bff", "upstream_completed", downstreamRequestId=value))
                    with self.assertRaisesRegex(AssertionError, "BFF-to-backend"):
                        verify_bff_correlation(stack, SINCE, log, lambda _: None)
