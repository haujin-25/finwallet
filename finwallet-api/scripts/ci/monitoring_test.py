import copy
import unittest
from unittest.mock import Mock

from deployment_tracing import expiry_root_matches
from monitoring_config import dashboard_queries, validate_query
from monitoring_smoke import Monitoring, validate_targets, vector_has


class MonitoringEvidenceTest(unittest.TestCase):
    def test_dashboards_validate_without_fabricated_series(self):
        self.assertGreater(len(dashboard_queries()), 30)
        for expression in (
            "up + unsupported_financial_metric",
            "histogram_quantile(0.95, finwallet_funding_settlement_age_seconds_count)",
            "sum(finwallet_withdrawals_pending)",
            "rate(finwallet_withdrawals_unknown[5m])",
            "finwallet_withdrawals_pending or on() vector(0)",
            'finwallet_financial_transitions_total{wallet_id="synthetic"}',
        ):
            with self.subTest(expression=expression), self.assertRaises(ValueError):
                validate_query(expression)

    def test_targets_are_exact_and_fresh_result_must_exist(self):
        rows = [{"labels": {"job": f"finwallet-{job}"}, "scrapeUrl": url, "health": "up", "lastError": ""}
                for job, url in (("backend", "https://172.30.196.2:9091/actuator/prometheus"),
                                 ("gateway", "https://172.30.196.3:9092/metrics"))]
        body = {"status": "success", "data": {"activeTargets": rows}}
        self.assertTrue(validate_targets(body))
        for incorrect in ([rows[0]], [rows[0], rows[0]], [rows[0], {**rows[1], "health": "down"}],
                          [rows[0], {**rows[1], "scrapeUrl": "http://gateway:9092/metrics"}]):
            updated = copy.deepcopy(body)
            updated["data"]["activeTargets"] = incorrect
            self.assertFalse(validate_targets(updated))
        vector = {"status": "success", "data": {"resultType": "vector", "result": [
            {"metric": {"job": "finwallet-backend"}, "value": [100, "0"]}]}}
        self.assertTrue(vector_has(vector, 0, job="finwallet-backend"))
        self.assertFalse(vector_has(vector, 0, job="finwallet-gateway"))
        for token in ("NaN", "+Inf", "not-a-number"):
            vector["data"]["result"][0]["value"][1] = token
            self.assertFalse(vector_has(vector, 0))
        vector["data"]["result"].clear()
        self.assertFalse(vector_has(vector, 0))

    def test_expiry_requires_completed_independent_root_and_matching_worker_event(self):
        root = dict(service="finwallet-backend", event="trace_completed", operation="withdrawal_sweep",
                    kind="INTERNAL", traceId="a" * 32, spanId="b" * 16, durationMs=1, outcome="UNSET")
        job = dict(traceId=root["traceId"], spanId=root["spanId"])
        self.assertTrue(expiry_root_matches([root], [job]))
        for candidate in ([], [root, root], [{**root, "parentSpanId": "c" * 16}],
                          [{**root, "durationMs": None}], [{**root, "private": "synthetic"}]):
            self.assertFalse(expiry_root_matches(candidate, [job]))
        self.assertFalse(expiry_root_matches([root], [{**job, "spanId": "c" * 16}]))

    def test_restart_requires_persisted_preference_and_historical_sample(self):
        def require(condition, message):
            if not condition:
                raise AssertionError(message)

        vector = {"status": "success", "data": {"resultType": "vector", "result": [
            {"metric": {}, "value": [100, "1"]}]}}
        for after, saved, rejected in (
            (vector, "utc", None), ({}, "utc", "pre-restart sample"),
            (vector, "", "user preference"),
        ):
            with self.subTest(after=bool(after), saved=saved):
                stack = Mock()
                check_application = Mock()
                monitor = Monitoring(stack, None, require, None, Mock())
                monitor.grafana = Mock(side_effect=[{}, {"timezone": "utc"}, {"timezone": saved}])
                monitor.query = Mock(side_effect=[vector, after])
                monitor.ready = Mock()
                if rejected:
                    with self.assertRaisesRegex(AssertionError, rejected):
                        monitor.restart(check_application)
                else:
                    monitor.restart(check_application)
                    self.assertEqual(monitor.query.call_args_list[0], monitor.query.call_args_list[1])
                check_application.assert_called_once()
