"""Validate the optional monitoring configuration and its PromQL contract."""

import json
from pathlib import Path
import re
import subprocess
import tempfile

from monitoring_smoke import DASHBOARDS, SOURCE

ROOT = Path(__file__).resolve().parents[2]
MONITORING = ROOT / "monitoring"
FAMILIES = frozenset("""
up http_server_requests_seconds_count http_server_requests_seconds_bucket
finwallet_gateway_request_seconds_count finwallet_gateway_request_seconds_bucket
tasks_scheduled_execution_seconds_count tasks_scheduled_execution_seconds_sum
finwallet_gateway_scheduled_seconds_count finwallet_gateway_scheduled_seconds_sum
finwallet_transfer_attempts_total finwallet_financial_transitions_total finwallet_transfer_request_seconds_count
finwallet_withdrawals_pending finwallet_withdrawals_unknown finwallet_withdrawals_oldest_unknown_age_seconds
finwallet_withdrawals_snapshot_timestamp_seconds finwallet_withdrawals_snapshot_truncated
finwallet_provider_verification_total finwallet_provider_receipts_total
finwallet_funding_settlement_age_seconds_count finwallet_funding_settlement_age_seconds_sum
finwallet_reconciliation_execution_seconds_count finwallet_reconciliation_last_success_timestamp_seconds
finwallet_reconciliation_discrepancies jvm_memory_used_bytes jvm_gc_pause_seconds_sum
jvm_threads_live_threads process_cpu_usage process_uptime_seconds hikaricp_connections_active
hikaricp_connections_idle hikaricp_connections_pending hikaricp_connections_max
hikaricp_connections_acquire_seconds_sum hikaricp_connections_acquire_seconds_count lettuce_seconds_count
lettuce_seconds_sum application_started_time_seconds application_ready_time_seconds scrape_duration_seconds
""".split())
GAUGES = {name for name in FAMILIES if name.startswith(("finwallet_withdrawals_", "finwallet_reconciliation_last_"))
          or name == "finwallet_reconciliation_discrepancies"}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def validate_topology(overlay, base):
    services = overlay["services"]
    require(not {"prometheus", "grafana"} & set(base), "Monitoring must be absent from ordinary Compose.")
    for name, address, port in (("backend", "172.30.196.2", "9091"), ("gateway", "172.30.196.3", "9092")):
        service = services[name]
        require(str(base[name]["environment"]["FINWALLET_MANAGEMENT_PORT"]) == "-1"
                and set(service["networks"]) == set(base[name]["networks"]) | {"metrics-scrape"}
                and service["environment"]["FINWALLET_MANAGEMENT_BIND_ADDRESS"] == address
                and str(service["environment"]["FINWALLET_MANAGEMENT_PORT"]) == port
                and not service["environment"].get("FINWALLET_MANAGEMENT_TOKEN")
                and service["environment"]["FINWALLET_MANAGEMENT_TOKEN_FILE"] == f"/run/secrets/{name}_scrape"
                and service["networks"]["metrics-scrape"]["ipv4_address"] == address
                and set(service.get("depends_on", {})) == set(base[name].get("depends_on", {}))
                and service.get("ports", []) == base[name].get("ports", []),
                "Application monitoring listener or isolation differs from the contract.")
    require(set(services["prometheus"]["networks"]) == {"metrics-scrape", "metrics-ui"}
            and set(services["grafana"]["networks"]) == {"metrics-ui"}
            and services["prometheus"]["networks"]["metrics-scrape"]["ipv4_address"] == "172.30.196.4"
            and {s["source"] for s in services["prometheus"]["secrets"]}
            == {"backend_scrape", "gateway_scrape"}
            and all(services[monitor].get("profiles") == ["monitoring"] for monitor in ("prometheus", "grafana"))
            and {s["source"] for s in services["grafana"]["secrets"]} == {"grafana_admin"}
            and not services["prometheus"].get("ports")
            and len(services["grafana"]["ports"]) == 1
            and services["grafana"]["ports"][0]["host_ip"] == "127.0.0.1"
            and services["grafana"]["environment"]["GF_AUTH_ANONYMOUS_ENABLED"] == "false"
            and all(overlay["networks"][n]["internal"] for n in ("metrics-scrape", "metrics-ui")),
            "Monitoring network, credentials or publication differ from the private contract.")
    images = {name: services[name]["image"] for name in ("prometheus", "grafana")}
    require(all(re.fullmatch(r"[^\s@]+:[^\s@]+@sha256:[0-9a-f]{64}", val) and ":latest@" not in val
                for val in images.values()), "Monitoring images require immutable versioned references.")
    return images


def validate_query(expression):
    tokens = set(re.findall(r"\b[a-z][a-z0-9_]+\b", re.sub(r'"[^"]*"', "", expression)))
    candidates = {name for name in tokens if "_" in name}
    qualifiers = {"histogram_quantile"}
    require(candidates - qualifiers <= FAMILIES and bool(candidates & FAMILIES or "up" in tokens),
            "Dashboard references an unapproved metric or label.")
    require(not re.search(r"\b(user_id|wallet_id|request_id|trace_id|recipient|email|amount)\b", expression),
            "Dashboard attempts to query a sensitive dimension.")
    for name in tokens & GAUGES:
        require(not re.search(rf"\b(?:rate|increase|sum|irate)\s*(?:by\s*\([^)]*\)\s*)?\([^)]*\b{name}\b", expression)
                and not re.search(r"\bor\s+(?:on\s*\(\s*\)\s*)?vector\(0\)", expression),
                "Financial gauges cannot be aggregated, differentiated or filled with zero.")
    if "histogram_quantile" in tokens:
        require(any(name.endswith("_bucket") for name in candidates), "Percentiles require cumulative histogram buckets.")


def validate_provisioning():
    scrape = (MONITORING / "prometheus.yml").read_text()
    require(not re.search(r"(?m)^\s*(insecure_skip_verify|remote_write|rule_files|alerting):", scrape)
            and all(f"ca_file: /trust/{name}.pem" in scrape and f"server_name: {name}" in scrape
                    and f"credentials_file: /run/secrets/{name}_scrape" in scrape
                    for name in ("backend", "gateway")), "Scrape configuration lacks trusted TLS or local isolation.")
    datasource = (MONITORING / "provisioning/datasources/prometheus.yml").read_text()
    provider = (MONITORING / "provisioning/dashboards/finwallet.yml").read_text()
    require(f"uid: {SOURCE}" in datasource and "url: http://prometheus:9090" in datasource
            and "editable: false" in datasource and "path: /etc/grafana/finwallet-dashboards" in provider
            and "allowUiUpdates: false" in provider, "Grafana provisioning contract has changed.")


def dashboard_queries():
    validate_provisioning()
    files = sorted((MONITORING / "dashboards").glob("*.json"))
    observed = set()
    expressions = []
    financial = set()
    for file in files:
        document = json.loads(file.read_text())
        uid = document["uid"]
        require(uid == file.stem and uid not in observed and bool(document["panels"]),
                "Dashboard UID or panel provisioning is invalid.")
        observed.add(uid)
        for panel in document["panels"]:
            require(panel.get("description") and panel.get("targets"), "Dashboard panel lacks intended semantics.")
            for target in panel["targets"]:
                require(target["datasource"]["uid"] == SOURCE, "Unexpected Grafana data source.")
                expression = target["expr"]
                validate_query(expression)
                expressions.append(expression)
                if uid == "finwallet-financial":
                    current = GAUGES - {"finwallet_withdrawals_snapshot_timestamp_seconds",
                        "finwallet_reconciliation_discrepancies", "finwallet_reconciliation_last_success_timestamp_seconds"}
                    if any(re.search(rf"\b{name}\b", expression) for name in current):
                        require("finwallet_withdrawals_snapshot_timestamp_seconds" in expression
                                and "< 120" in expression and "up{" in expression,
                                "Current withdrawal dashboards require freshness and scrape health.")
                    financial.update(name for name in FAMILIES if re.search(rf"\b{name}\b", expression))
    require(observed == set(DASHBOARDS), "Required dashboard is missing.")
    require(GAUGES <= financial and {"finwallet_financial_transitions_total", "finwallet_provider_verification_total",
                                 "finwallet_funding_settlement_age_seconds_count"} <= financial,
            "Required financial freshness or outcome panels are missing.")
    return expressions


def promtool(image, expressions):
    with tempfile.TemporaryDirectory() as tmp:
        # Recording-rule syntax is used only to parse dashboard expressions.
        rules = Path(tmp) / "queries.yml"
        rules.write_text(json.dumps({"groups": [{"name": "dashboard-parse",
            "rules": [{"record": f"finwallet_config_check_{i}", "expr": expr} for i, expr in enumerate(expressions)]}]}))
        rules.chmod(0o444)
        args = ["docker", "run", "--rm", "--network", "none", "--entrypoint", "/bin/promtool"]
        subprocess.run([*args, "-v", f"{MONITORING / 'prometheus.yml'}:/check.yml:ro", image,
                        "check", "config", "--syntax-only", "/check.yml"], check=True)
        subprocess.run([*args, "-v", f"{rules}:/queries.yml:ro", image, "check", "rules", "/queries.yml"], check=True)


if __name__ == "__main__":
    from container_images import validate_compose
    with tempfile.TemporaryDirectory() as tmp:
        selected = validate_compose(Path(tmp))
    queries = dashboard_queries()
    promtool(selected["prometheus"], queries)
    print(f"Validated three dashboards and {len(queries)} PromQL expressions.")
