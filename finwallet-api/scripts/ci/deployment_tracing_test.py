"""Exercise the same parent and completion assertions used in the live smoke."""

import unittest
from deployment_tracing import bff_chain, gateway_chain


LOCAL = "12345678-1234-4321-9876-123456789abc"
REMOTE = "12345678-1234-4321-9876-123456789def"


def span(trace, sid, **details):
    return dict(traceId=trace * 32, spanId=sid * 16, durationMs=1, outcome="UNSET", **details)


class TraceEvidenceTest(unittest.TestCase):
    def test_accepts_operation_parent_chain_and_independent_callback(self):
        root = span("a", "1", requestId=LOCAL)
        client = span("a", "2", parentSpanId="1" * 16)
        peer = span("a", "3", parentSpanId="2" * 16)
        delivery = span("b", "4", downstreamRequestId=REMOTE)
        callback = span("c", "5", requestId=REMOTE)
        self.assertTrue(gateway_chain(root, [client], [peer], [delivery], [callback]))

    def test_rejects_missing_invalid_incomplete_and_unrelated_spans(self):
        root = span("a", "1", requestId=LOCAL)
        client = span("a", "2", parentSpanId="1" * 16)
        peer = span("a", "3", parentSpanId="2" * 16)
        delivery = span("b", "4", downstreamRequestId=REMOTE)
        callback = span("c", "5", requestId=REMOTE)
        for peers, callbacks in (
            ([], [callback]), ([{**peer, "traceId": "0" * 32}], [callback]),
            ([{**peer, "parentSpanId": "4" * 16}], [callback]),
            ([{**peer, "durationMs": None}], [callback]),
            ([{**peer, "traceId": "b" * 32}], [callback]),
            ([peer], [{**callback, "traceId": "b" * 32, "parentSpanId": "4" * 16}]),
            ([peer], [{**callback, "requestId": "other"}]),
            ([peer], [{**callback, "spanId": delivery["spanId"]}]),
        ):
            self.assertFalse(gateway_chain(root, [client], peers, [delivery], callbacks))

    def test_bff_needs_a_child_client_and_an_independent_response_anchor(self):
        server = span("a", "1", requestId=LOCAL)
        outgoing = span("a", "2", parentSpanId="1" * 16, requestId=LOCAL, downstreamRequestId=REMOTE)
        spring = span("b", "3", requestId=REMOTE)
        self.assertTrue(bff_chain([server], [outgoing], [spring]))
        self.assertFalse(bff_chain([server], [outgoing], [{**spring, "traceId": "a" * 32}]))
        self.assertFalse(bff_chain([server], [outgoing], [{**spring, "requestId": "other"}]))

        invalid_server = {**server, "requestId": "synthetic-canary"}
        invalid_call = {**outgoing, "requestId": "synthetic-canary"}
        self.assertFalse(bff_chain([invalid_server], [invalid_call], [spring]))
        self.assertFalse(bff_chain([{k: v for k, v in server.items() if k != "requestId"}],
                                   [{k: v for k, v in outgoing.items() if k != "requestId"}], [spring]))
