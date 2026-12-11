"""Check completed SDK evidence from the real expiry integration fixture."""

from pathlib import Path
import sys
from xml.etree import ElementTree
from deployment_smoke import operational_records
from deployment_tracing import completed, expiry_root_matches

CASE = "expiredUndispatchedHoldIsReleasedOnceEvenWhileFrozenAndCannotSettle"


def verify(text):
    rows = list(operational_records(text, "finwallet-backend", "trace_completed"))
    roots = [row for row in rows if row.get("operation") == "withdrawal_sweep"]
    jobs = list(operational_records(text, "finwallet-backend", "scheduled_job",
                                   operation="withdrawal_sweep", outcome="completed"))
    return (expiry_root_matches(roots, jobs)
            and any(completed(row) and row["kind"] == "SERVER" and "requestId" not in row
                    and row["traceId"] != roots[0]["traceId"] and row["spanId"] != roots[0]["spanId"]
                    for row in rows))


if __name__ == "__main__":
    suite = ElementTree.parse(Path(sys.argv[1])).getroot()
    cases = [case for case in suite.findall("testcase") if case.get("name") == CASE]
    if (len(cases) != 1 or any(cases[0].find(tag) is not None for tag in ("failure", "error", "skipped"))
            or not verify(cases[0].findtext("system-out", ""))):
        raise SystemExit("Missing valid completed expiry evidence.")
