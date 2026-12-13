"""Check allowlisted, completed span evidence from the disposable deployment."""

import re


def hex_id(value, width):
    return isinstance(value, str) and re.fullmatch(f"[0-9a-f]{{{width}}}", value) and int(value, 16) != 0


def request_id(value):
    return isinstance(value, str) and re.fullmatch(
        r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", value
    ) is not None


def completed(span):
    return (hex_id(span.get("traceId"), 32) and hex_id(span.get("spanId"), 16)
            and type(span.get("durationMs")) is int and span["durationMs"] >= 0
            and span.get("outcome") == "UNSET"
            and ("parentSpanId" not in span or hex_id(span["parentSpanId"], 16))
            and all(request_id(span[key]) for key in ("requestId", "downstreamRequestId") if key in span))


def child(parent, candidate):
    return (completed(parent) and completed(candidate) and parent["traceId"] == candidate["traceId"]
            and parent["spanId"] != candidate["spanId"] and parent["spanId"] == candidate.get("parentSpanId"))


def independent(first, other):
    return (completed(first) and completed(other) and "parentSpanId" not in other
            and first["traceId"] != other["traceId"] and first["spanId"] != other["spanId"])


def gateway_chain(server, outgoing, incoming, callbacks, received):
    return ("parentSpanId" not in server and request_id(server.get("requestId")) and
            any(child(server, call) and child(call, peer) for call in outgoing for peer in incoming) and
            any(independent(server, delivery) and independent(delivery, receipt)
                and independent(server, receipt) and delivery.get("downstreamRequestId")
                and delivery["downstreamRequestId"] == receipt.get("requestId")
                and receipt["requestId"] != server["requestId"]
                for delivery in callbacks for receipt in received))


def bff_chain(servers, outgoing, backend):
    return any("parentSpanId" not in server and child(server, call) and independent(call, spring)
               and call.get("downstreamRequestId") and call["downstreamRequestId"] == spring.get("requestId")
               and request_id(server.get("requestId")) and server["requestId"] == call.get("requestId")
               for server in servers for call in outgoing for spring in backend)


def log_associates(span, logs):
    return completed(span) and any(span.get("traceId") == item.get("traceId") and span.get("spanId") == item.get("spanId")
               and span.get("requestId") == item.get("requestId") for item in logs)


def expiry_root_matches(roots, jobs):
    """Require exactly one completed independent root for the isolated expiry operation."""
    if len(roots) != 1 or len(jobs) != 1:
        return False
    root, = roots
    fields = {"service", "event", "operation", "kind", "traceId", "spanId", "durationMs", "outcome"}
    return set(root) == fields and root["kind"] == "INTERNAL" and log_associates(root, jobs)
