"""Exercise the actual deployment verifier with synthetic Prometheus snapshots."""

import unittest
from deployment_smoke import (
    verify_completed_funding, verify_reconciliation_metrics, verify_reconstructed_withdrawal,
    verify_reservation, verify_transfer_metrics,
)

PROCESS = "process_start_time_seconds 10\n"
FUNDING = {"createdAt": "2026-12-07T00:00:00Z", "resolvedAt": "2026-12-07T00:00:02Z"}


def record(name, value, **labels):
    tags = ",".join(f'{key}="{tag}"' for key, tag in labels.items())
    return name + ("{" + tags + "}" if tags else "") + f" {value}\n"


def transition(kind, outcome, value):
    return record("finwallet_financial_transitions_total", value, kind=kind, outcome=outcome)


def funding_scrape(kind, n, age=None, provider=True):
    text = PROCESS + transition(kind, "settled", n)
    if provider:
        for outcome in ("attempt", "verified"):
            text += record("finwallet_provider_verification_total", n, outcome=outcome)
    if age is not None:
        text += record("finwallet_funding_settlement_age_seconds_count", n, kind=kind, outcome="settled")
        text += record("finwallet_funding_settlement_age_seconds_sum", age, kind=kind, outcome="settled")
    return text


def transfer_scrape(posted, replayed, attempts):
    return (PROCESS + transition("transfer", "posted", posted) + transition("transfer", "replayed", replayed)
            + record("finwallet_transfer_attempts_total", attempts))


def snapshot(pending, timestamp, process=100, reserved=None):
    text = (record("process_start_time_seconds", process)
            + record("finwallet_withdrawals_snapshot_timestamp_seconds", timestamp)
            + record("finwallet_withdrawals_pending", pending)
            + record("finwallet_withdrawals_unknown", 0)
            + record("finwallet_withdrawals_oldest_unknown_age_seconds", 0)
            + record("finwallet_withdrawals_snapshot_truncated", 0))
    return text if reserved is None else text + transition("withdrawal", "reserved", reserved)


def ignore(_):
    pass


class FinancialDeploymentEvidenceTest(unittest.TestCase):
    def test_complete_operation_sequence_passes(self):
        verify_transfer_metrics(PROCESS, transfer_scrape(1, 0, 1), transfer_scrape(1, 1, 2), ignore)
        for kind in ("deposit", "refund", "withdrawal"):
            verify_completed_funding(funding_scrape(kind, 4, 8), funding_scrape(kind, 5, 10),
                                     kind, FUNDING, ignore)
        verify_reservation(PROCESS, PROCESS + transition("withdrawal", "reserved", 1), ignore)
        verify_reconstructed_withdrawal(snapshot(1, 110), 10, 100, 120)
        verify_reconciliation_metrics(
            PROCESS + record("finwallet_reconciliation_discrepancies", "NaN"),
            PROCESS + record("finwallet_reconciliation_execution_seconds_count", 1, outcome="clean")
            + record("finwallet_reconciliation_discrepancies", 0)
            + record("finwallet_reconciliation_last_success_timestamp_seconds", 110)
            + record("finwallet_reconciliation_last_clean_timestamp_seconds", 110),
            100, ignore,
        )

    def test_old_aggregate_false_positive_and_incomplete_transfer_evidence_fail(self):
        posted, replayed = transfer_scrape(1, 0, 1), transfer_scrape(1, 1, 2)
        old = (transfer_scrape(1, 1, 4) + transition("deposit", "settled", 1)
               + transition("refund", "settled", 1) + snapshot(0, 1, process=10).removeprefix(PROCESS))
        for before, after_post, after_replay in (
            (old, old, old), ("", posted, replayed), (PROCESS, None, replayed),
            (PROCESS, posted, ""), (PROCESS, posted, transfer_scrape(2, 1, 2)),
            (PROCESS, posted, transfer_scrape(1, 2, 2)),
            (PROCESS, posted, replayed.replace(transition("transfer", "posted", 1), "")),
            (PROCESS, posted, transfer_scrape("NaN", 1, 2)),
            (PROCESS, posted, transfer_scrape(1, 1, 2).replace(PROCESS, "process_start_time_seconds 12\n")),
        ):
            with self.subTest(before=bool(before), post=bool(after_post), replay=bool(after_replay)):
                with self.assertRaises(AssertionError):
                    verify_transfer_metrics(before, after_post, after_replay, ignore)

    def test_unchanged_settlement_and_missing_age_or_provider_evidence_fail(self):
        for kind in ("deposit", "refund", "withdrawal"):
            full = funding_scrape(kind, 4, 8)
            for after in (full, funding_scrape(kind, 5), funding_scrape(kind, 5, 8),
                          funding_scrape(kind, 5, 10).replace("_seconds_count{kind=", "_other_count{kind="),
                          funding_scrape(kind, 5, "Inf"), funding_scrape(kind, 5, 10, provider=False)):
                with self.subTest(kind=kind, after=after):
                    with self.assertRaises(AssertionError):
                        verify_completed_funding(full, after, kind, FUNDING, ignore)
        with self.assertRaises(AssertionError):
            verify_completed_funding(PROCESS, funding_scrape("refund", 1, 2), "refund", FUNDING, ignore)
        with self.assertRaises(AssertionError):
            verify_reservation(PROCESS, PROCESS + transition("withdrawal", "settled", 1), ignore)

    def test_restart_denies_reset_mismatch_absence_staleness_and_uninitialized_gauges(self):
        for text, now in (("", 120), (snapshot(0, 110), 120), (snapshot(1, 90), 120),
                          (snapshot(1, 110), 240), (snapshot("NaN", 110), 120),
                          (snapshot(1, 110, process=10), 120), (snapshot(1, 110, reserved=1), 120)):
            with self.subTest(text=text, now=now):
                with self.assertRaises(AssertionError):
                    verify_reconstructed_withdrawal(text, 10, 100, now)
