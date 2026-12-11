"""Collect bounded observations from the optional monitoring deployment."""

import base64
import json
import math
import secrets
from subprocess import SubprocessError
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener


DASHBOARDS = ("finwallet-application", "finwallet-financial", "finwallet-runtime")
SOURCE = "finwallet-prometheus"
JOBS = {"finwallet-backend", "finwallet-gateway"}


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def prepare_monitoring(work):
    paths = {}
    for kind in ("backend_scrape", "gateway_scrape", "grafana_admin"):
        path = work / kind
        path.write_text(secrets.token_hex(32))
        # The worker identities differ. The disposable parent directory remains private.
        path.chmod(0o444)
        paths[kind] = path
    with (work / "compose.env").open("a") as config:
        for kind, path in paths.items():
            config.write(f"FINWALLET_{kind.upper()}_FILE={path}\n")
        config.write("FINWALLET_GRAFANA_PORT=0\n")
    return paths["grafana_admin"]


def validate_targets(body):
    rows = body.get("data", {}).get("activeTargets", [])
    expected = {
        ("finwallet-backend", "https://172.30.196.2:9091/actuator/prometheus"),
        ("finwallet-gateway", "https://172.30.196.3:9092/metrics"),
    }
    observed = {(row.get("labels", {}).get("job"), row.get("scrapeUrl")) for row in rows}
    return (body.get("status") == "success" and len(rows) == 2 and observed == expected
            and all(row.get("health") == "up" and row.get("lastError") == "" for row in rows))


def vector_has(body, expected, **labels):
    data = body.get("data", {})
    if body.get("status") != "success" or data.get("resultType") != "vector":
        return False
    for sample in data.get("result", []):
        if all(sample.get("metric", {}).get(k) == v for k, v in labels.items()):
            try:
                value = float(sample["value"][1])
            except (KeyError, ValueError, TypeError, IndexError):
                continue
            if math.isfinite(value) and (expected(value) if callable(expected) else value == expected):
                return True
    return False


class Monitoring:
    def __init__(self, stack, password, require, wait_for, report):
        self.stack = stack
        self.password = password
        self.require = require
        self.wait_for = wait_for
        self.report = report

    def prom(self, path):
        return json.loads(self.stack.call("exec", "-T", "prometheus", "wget", "-qO-",
                                          "http://172.30.196.18:9090" + path, timeout=8))

    def grafana(self, path, auth=True, update=None):
        headers = {}
        if auth:
            secret = self.password.read_bytes()
            headers["Authorization"] = "Basic " + base64.b64encode(b"admin:" + secret).decode("ascii")
        endpoint = self.stack.call("port", "grafana", "3000").strip()
        self.require(endpoint.startswith("127.0.0.1:"), "Grafana is not published exclusively to host loopback.")
        data = None
        if update is not None:
            headers["Content-Type"] = "application/json"
            data = json.dumps(update).encode("ascii")
        request = Request("http://" + endpoint + path, data=data, headers=headers,
                          method="PUT" if update is not None else "GET")
        with build_opener(ProxyHandler({}), NoRedirect()).open(request, timeout=5) as response:
            return json.loads(response.read(256_000))

    def ready(self, seconds=45):
        def available():
            try:
                return (validate_targets(self.prom("/api/v1/targets"))
                        and self.grafana("/api/health", auth=False).get("database") == "ok")
            except (SubprocessError, URLError, ValueError):
                return False
        self.wait_for(available, seconds, "Monitoring readiness or trusted scrape health evidence missing.")
        for job in JOBS:
            self.require(vector_has(self.query('up{job="' + job + '"}'), 1, job=job),
                         "Missing successful Prometheus query for management target.")
        try:
            self.grafana(f"/api/datasources/uid/{SOURCE}", auth=False)
        except HTTPError as failure:
            self.require(failure.code == 401, "Unexpected Grafana unauthenticated response.")
        else:
            raise AssertionError("Grafana accepted unauthenticated data source access.")
        source = self.grafana(f"/api/datasources/uid/{SOURCE}")
        self.require(source.get("url") == "http://prometheus:9090", "Provisioned Grafana data source missing.")
        for uid in DASHBOARDS:
            dashboard = self.grafana("/api/dashboards/uid/" + uid)["dashboard"]
            self.require(dashboard["uid"] == uid and dashboard.get("panels"), "Provisioned Grafana dashboard missing.")
        self.report("Monitoring ready: both exact HTTPS targets healthy, Grafana authentication and three dashboards verified.")

    def query(self, expression, at=None):
        params = {"query": expression}
        if at is not None:
            params["time"] = at
        return self.prom("/api/v1/query?" + urlencode(params))

    def panel(self, uid, expression, expected, **labels):
        dashboard = self.grafana("/api/dashboards/uid/" + uid)["dashboard"]
        self.require(any(t.get("expr") == expression for p in dashboard["panels"] for t in p.get("targets", [])),
                     "Representative expression is absent from provisioned dashboard.")
        result = self.grafana(f"/api/datasources/proxy/uid/{SOURCE}/api/v1/query?" + urlencode({"query": expression}))
        self.require(vector_has(result, expected, **labels), "Provisioned dashboard query produced no expected sample.")

    def observe(self, checks, description, seconds=30):
        self.wait_for(lambda: all(vector_has(self.query(expr), expected, **labels)
                                  for expr, expected, labels in checks), seconds,
                      f"Missing Prometheus observation: {description}.")
        self.report(f"Prometheus query verified: {description}.")

    def restart(self, check_application):
        preferences = "/api/user/preferences"
        self.grafana(preferences, update={"timezone": "utc"})
        self.require(self.grafana(preferences).get("timezone") == "utc",
                     "Grafana did not save the disposable user preference.")
        observed_at = time.time()
        self.require(vector_has(self.query('up{job="finwallet-backend"}', observed_at), 1),
                     "No pre-restart Prometheus sample to verify persistence.")
        self.stack.call("stop", "prometheus", "grafana", timeout=60)
        check_application()
        self.stack.call("start", "prometheus", "grafana", timeout=60)
        self.ready()
        self.require(vector_has(self.query('up{job="finwallet-backend"}', observed_at), 1),
                     "Prometheus failed to return its pre-restart sample.")
        self.require(self.grafana(preferences).get("timezone") == "utc",
                     "Grafana did not preserve the disposable user preference.")
        self.report("Monitoring restart preserved historical scrape data, provisioning and a user preference.")
