"""Run mandatory API and browser smoke scenarios on one owned Compose project."""

import argparse
from contextlib import contextmanager
from datetime import UTC, datetime
import json
import math
import os
import re
from pathlib import Path
import secrets
import shutil
import signal
import socket
import ssl
import subprocess
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.request import HTTPRedirectHandler, HTTPSHandler, ProxyHandler, Request, build_opener

ROOT = Path(__file__).resolve().parents[2]
SECRETS = ("JWT_SECRET", "GATEWAY_API_SECRET", "GATEWAY_WEBHOOK_SECRET",
           "FINWALLET_BACKEND_MANAGEMENT_TOKEN", "FINWALLET_GATEWAY_MANAGEMENT_TOKEN",
    *(f"{name}_{role}_PASSWORD" for name in ("BACKEND", "GATEWAY")
             for role in ("POSTGRES", "MIGRATION", "RUNTIME", "TLS")))
BROWSER = {"BROWSER protected-session", "BROWSER transfer-history", "BROWSER logout-isolation"}


def command(args, **options):
    return subprocess.run(args, check=True, timeout=options.pop("timeout", 30),
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, **options).stdout.strip()


from deployment_tracing import bff_chain, child, expiry_root_matches, gateway_chain, log_associates
from monitoring_smoke import Monitoring, prepare_monitoring
from failure_diagnostics import classify, compose_build_details, container_fields, subprocess_fields


def require(condition, reason):
    if not condition:
        raise AssertionError(reason)


def wait_for(check, seconds, reason):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if check():
            return
        time.sleep(0.5)
    raise AssertionError(reason)


class Stack:
    def __init__(self, work, platform, monitoring=False):
        self.work = work
        self.project = "finwallet-smoke-" + secrets.token_hex(8)
        env_file = work / "compose.env"
        env_file.write_text("".join(f"{name}={secrets.token_hex(32)}\n" for name in SECRETS)
                            + "FINWALLET_TRACE_SAMPLE_RATE=1\nFINWALLET_TRACE_EVIDENCE=true\n"
                            + "FINWALLET_HOST_PORT=0\nFINWALLET_BACKEND_MANAGEMENT_PORT=9091\n"
                            + "FINWALLET_GATEWAY_MANAGEMENT_PORT=9092\n")
        override = work / "platform.json"
        override.write_text(json.dumps({"services": {
            service: {"platform": platform} for service in ("backend", "gateway", "backend-migrate", "gateway-migrate")
        }}))
        self.args = ["docker", "compose", "--project-name", self.project, "--env-file", str(env_file),
                     "--project-directory", str(ROOT), "-f", str(ROOT / "compose.yml"), "-f", str(override)]
        self.monitor = None
        if monitoring:
            password = prepare_monitoring(work)
            self.args.extend(["-f", str(ROOT / "compose.monitoring.yml"), "--profile", "monitoring"])
            self.monitor = Monitoring(self, password, require, wait_for, lambda _: None)
        self.env = {key: os.environ[key] for key in ("PATH", "HOME", "DOCKER_CONTEXT", "DOCKER_HOST", "DOCKER_CONFIG")
                    if key in os.environ}

    def call(self, *args, **options):
        return command(self.args + list(args), env=self.env, **options)

    def sql(self, database, role, query, expected_state=None):
        selector = {"runtime": "RUNTIME", "migration": "MIGRATION", "bootstrap": "POSTGRES"}[role]
        script = (
            'set -eu; export PGCONNECT_TIMEOUT=3 PGOPTIONS="-c statement_timeout=5000"; '
            'case "$1" in POSTGRES) user=postgres; password=$POSTGRES_PASSWORD;; '
            'MIGRATION) user=$MIGRATION_USER; password=$MIGRATION_PASSWORD;; '
            'RUNTIME) user=$RUNTIME_USER; password=$RUNTIME_PASSWORD;; esac; '
            'PGPASSWORD="$password" psql -X -At -h 127.0.0.1 -U "$user" -d "$APP_DATABASE" '
            '-v ON_ERROR_STOP=1 -v VERBOSITY=verbose -c "$2"'
        )
        try:
            output = self.call("exec", "-T", database, "sh", "-c", script, "sh", selector, query)
        except subprocess.CalledProcessError as error:
            if expected_state and f"ERROR:  {expected_state}:" in error.output:
                return
            raise AssertionError(f"{database} {role} SQL failed for an unexpected reason.") from None
        require(expected_state is None, f"{database} {role} unexpectedly had a prohibited grant.")
        return output

    def backend_endpoint(self):
        endpoint = self.call("port", "backend", "8080")
        require(endpoint.startswith("127.0.0.1:") and endpoint.count(":") == 1, "Backend must publish only loopback.")
        return endpoint

    def statuses(self):
        text = self.call("ps", "-a", "--format", "json")
        rows = json.loads(text) if text.startswith("[") else [json.loads(line) for line in text.splitlines()]
        return {row["Service"]: (row["State"], row["Health"], row["ExitCode"]) for row in rows}


def prepare_application_images(stack, platform, report):
    last = "artifact prerequisites"
    for category, args, options in (
        ("Compose configuration validation", ("config", "--quiet"), {}),
        ("Compose application image build", ("--progress", "plain", "build", "backend", "gateway",
                                                "backend-migrate", "gateway-migrate"), {"timeout": 1200}),
    ):
        try:
            output = stack.call(*args, **options)
        except (OSError, subprocess.SubprocessError) as error:
            try:
                report(f"Application image diagnostic: command={category}, last success={last}, "
                       f"{subprocess_fields(error)}.")
                if category == "Compose application image build":
                    report(f"Compose target evidence: {compose_build_details(getattr(error, 'output', None))}.")
            except OSError:
                # Preserve the failing subprocess even when evidence storage is unavailable.
                pass
            raise
        report(f"{category} passed.")
        if category == "Compose application image build":
            report(f"Compose target evidence: {compose_build_details(output)}.")
        last = category
    report(f"Compose configuration and image rebuild passed ({platform}).")


def report_monitoring_failure(stack, stage, error, report):
    category = {
        "pinned monitoring image acquisition": "Compose pull",
        "optional monitoring container startup": "Compose up",
        "optional monitoring readiness and privacy": "monitoring readiness probe",
    }[stage]
    status = error.returncode if isinstance(error, subprocess.CalledProcessError) else "unavailable"
    deadline = "expired" if isinstance(error, subprocess.TimeoutExpired) else "not indicated"
    report(f"Monitoring diagnostic: command={category}, exit={status}, deadline={deadline}, "
           f"output category={classify(getattr(error, 'output', None))}.")
    projection = ('{"Status":{{json .State.Status}},"ExitCode":{{json .State.ExitCode}},'
                  '"OOMKilled":{{json .State.OOMKilled}},"Error":{{json .State.Error}},'
                  '"Health":{{if .State.Health}}{"Status":{{json .State.Health.Status}}}{{else}}null{{end}}}')
    for service in ("prometheus", "grafana"):
        try:
            identifier = stack.call("ps", "-a", "-q", service, timeout=5)
            if not re.fullmatch(r"[0-9a-f]{12,64}", identifier):
                report(f"Monitoring runtime {service}: container absent or identity unavailable.")
                continue
            evidence = command(["docker", "inspect", "--type", "container", "--format", projection,
                                identifier], env=stack.env, timeout=5)
            report(f"Monitoring runtime {service}: {container_fields(json.loads(evidence))}.")
        except (OSError, subprocess.SubprocessError, ValueError, TypeError, AttributeError):
            report(f"Monitoring runtime {service}: diagnostics unavailable.")


class UnexpectedStatus(AssertionError):
    def __init__(self, expected, actual):
        super().__init__(f"Expected HTTP {expected}, received {actual}.")
        self.actual = actual


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class Api:
    def __init__(self, url, ca):
        self.url = url
        tls = ssl.create_default_context(cafile=str(ca))
        self.client = build_opener(ProxyHandler({}), HTTPSHandler(context=tls), NoRedirect())

    def request(self, path, status=200, body=None, token=None, decode=True, request_id=False, traceparent=None):
        headers = {"Accept": "application/json" if decode else "text/html"}
        if traceparent:
            headers["traceparent"] = traceparent
        if token:
            headers["Authorization"] = "Bearer " + token
        if body is not None:
            headers["Content-Type"] = "application/json"
        request = Request(self.url + path, None if body is None else json.dumps(body).encode(), headers)
        started = time.monotonic()
        try:
            try:
                response = self.client.open(request, timeout=8)
            except HTTPError as failure:
                response = failure
            with response:
                if response.status != status:
                    raise UnexpectedStatus(status, response.status)
                data = response.read()
                payload = json.loads(data) if decode and data and status < 400 else None
                if request_id:
                    values = response.headers.get_all("X-Request-ID", [])
                    return values[0] if len(values) == 1 else None
                return payload
        except TimeoutError:
            # Group paths by their static operation prefix. Do not expose references or URL data.
            parts = path.split("/")
            category = "/".join(parts[:4] if path.startswith("/api/auth/") else parts[:3])
            raise AssertionError(f"{request.get_method()} {category} exceeded the 8-second read deadline "
                                 f"(elapsed {time.monotonic() - started:.1f}s).") from None

    def login(self, user):
        return self.request("/api/auth/login", body=user)["accessToken"]

    def balance(self, token, expected):
        wallet = self.request("/api/wallets/me", token=token)
        require((wallet["currency"], wallet["balance"], wallet["availableBalance"], wallet["reservedBalance"])
                == ("MYR", expected, expected, 0), "Unexpected exact wallet balances.")


def certificates(work):
    root, root_key = work / "bff-ca.pem", work / "bff-ca.key"
    leaf, leaf_key, csr = work / "bff.pem", work / "bff.key", work / "bff.csr"
    ext = work / "leaf.ext"
    ext.write_text(
        "subjectAltName=IP:127.0.0.1\nextendedKeyUsage=serverAuth\n"
        "basicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature,keyEncipherment\n"
        "subjectKeyIdentifier=hash\nauthorityKeyIdentifier=keyid,issuer\n"
    )
    config = work / "ca.cnf"
    config.write_text(
        "[req]\ndistinguished_name=dn\nx509_extensions=ca\n[dn]\n[ca]\n"
        "basicConstraints=critical,CA:TRUE\nkeyUsage=critical,keyCertSign,cRLSign\n"
        "subjectKeyIdentifier=hash\n"
    )
    command(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes",
             "-keyout", str(root_key), "-out", str(root), "-days", "1", "-subj", "/CN=FinWallet smoke CA",
             "-config", str(config)])
    command(["openssl", "req", "-new", "-newkey", "rsa:2048", "-nodes",
             "-keyout", str(leaf_key), "-out", str(csr), "-subj", "/CN=127.0.0.1"])
    command(["openssl", "x509", "-req", "-in", str(csr), "-CA", str(root), "-CAkey", str(root_key),
             "-CAcreateserial", "-out", str(leaf), "-days", "1", "-extfile", str(ext)])
    command(["openssl", "verify", "-CAfile", str(root), str(leaf)])
    return root, leaf, leaf_key


@contextmanager
def bff(artifact, upstream, upstream_ca, cert, key, log, mock="false"):
    with socket.socket() as reservation:
        reservation.bind(("127.0.0.1", 0))
        port = reservation.getsockname()[1]
    env = dict(PATH=os.environ["PATH"], HOST="127.0.0.1", PORT=str(port), NODE_ENV="production",
               FINWALLET_TRACE_SAMPLE_RATE="1", FINWALLET_TRACE_EVIDENCE="true",
               NODE_EXTRA_CA_CERTS=str(upstream_ca), NITRO_SSL_CERT=str(cert),
               NITRO_SSL_KEY=str(key), FINWALLET_API_BASE_URL=upstream, VITE_USE_MOCK_API=mock)
    with log.open("wb") as output:
        process = subprocess.Popen(["node", str(artifact)], env=env, stdout=output, stderr=output)
        try:
            yield f"https://127.0.0.1:{port}"
        finally:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()


def await_http(api, path, status):
    def ready():
        try:
            api.request(path, status, decode=False)
            return True
        except URLError as error:
            if isinstance(error.reason, ssl.SSLCertVerificationError):
                raise AssertionError("HTTPS certificate verification failed.") from None
            return False
        except ConnectionError:
            return False
        except UnexpectedStatus as error:
            if status == 200 and error.actual == 503:
                return False
            raise
    wait_for(ready, 45, "HTTPS application was not ready.")


def history(api, token, reference, direction, amount):
    items = api.request("/api/wallets/me/activity", token=token)["items"]
    return any((row["reference"], row["direction"], row["amount"], row["status"])
               == (reference, direction, amount, "COMPLETED") for row in items)


def financial_api(stack, api, report, ledger_counts):
    sender, recipient, admin = ({"email": f"{name}@example.test", "password": secrets.token_urlsafe(24)}
                                for name in ("smoke-sender", "smoke-recipient", "smoke-admin"))
    for user in (sender, recipient, admin):
        api.request("/api/auth/register", 201, {**user, "fullName": "Synthetic Smoke Wallet"})
    stack.sql("backend-db", "migration", "UPDATE users SET role='ROLE_ADMIN' WHERE email='smoke-admin@example.test'")
    api.request("/api/wallets/me", 401)
    api.request("/api/auth/login", 401, {**sender, "password": "incorrect-synthetic-password"})
    sender_token, recipient_token, admin_token = map(api.login, (sender, recipient, admin))
    api.balance(sender_token, 0)
    api.balance(recipient_token, 0)
    report("API authentication, wallet creation and unauthorized rejection passed.")

    deposit_before = backend_scrape(stack)
    correlation_since = datetime.now(UTC).isoformat()
    deposit = api.request("/api/deposits", 201, {"amount": 1000, "idempotencyKey": "smoke-deposit"}, sender_token)
    path = "/api/funding/" + deposit["reference"]
    wait_for(lambda: api.request(path, token=sender_token)["status"] == "COMPLETED", 45,
             "Simulator deposit did not settle by its deadline.")
    api.request(path, 404, token=recipient_token)
    api.balance(sender_token, 1000)
    settled = api.request(path, token=sender_token)
    deposit_after = backend_scrape(stack)
    verify_completed_funding(deposit_before, deposit_after, "deposit", settled, report)
    retrieve_root = api.request("/api/admin/funding/" + deposit["reference"] + "/gateway-reconcile",
                                body={}, token=admin_token, request_id=True,
                                traceparent="00-" + FORGED_TRACE + "-" + "f" * 16 + "-01")
    api.balance(sender_token, 1000)
    require(stack.sql("backend-db", "runtime", ledger_counts["deposit"]) == "1|2|2000|0",
            "Duplicate signed evidence altered the one receipt or balanced funding legs.")
    report("API verified gateway evidence and duplicate replay: 1 receipt, 2 balanced legs, 1000 sen.")
    backend_logs, gateway_logs, callback_ids, calls, peers = verify_gateway_correlation(
        stack, correlation_since, retrieve_root, report)
    verify_gateway_traces(backend_logs, gateway_logs, retrieve_root, callback_ids, calls, peers, report)
    duplicate = backend_scrape(stack)
    assert_delta(deposit_after, duplicate, TRANSITIONS, 0, report, known_baseline=True, kind="deposit", outcome="settled")
    assert_delta(deposit_after, duplicate, RECEIPTS, 1, report, outcome="duplicate")
    assert_delta(deposit_after, duplicate, PROVIDER, 1, report, known_baseline=True, outcome="verified")

    payload = {"recipientEmail": recipient["email"], "amount": 200, "idempotencyKey": "smoke-transfer"}
    transfer_before = backend_scrape(stack)
    transfer = api.request("/api/transfers", 201, payload, sender_token)
    require((transfer["status"], transfer["amount"]) == ("COMPLETED", 200), "Unexpected transfer result.")
    api.balance(sender_token, 800)
    api.balance(recipient_token, 200)
    require(stack.sql("backend-db", "runtime", ledger_counts["transfer"]) == "1|2|400|0",
            "New transfer did not create exactly one balanced posting.")
    posted = backend_scrape(stack)
    require(api.request("/api/transfers", 201, payload, sender_token)["transferReference"] == transfer["transferReference"],
            "Idempotent transfer replay changed the reference.")
    require(stack.sql("backend-db", "runtime", ledger_counts["transfer"]) == "1|2|400|0",
            "Idempotent replay changed the ledger.")
    verify_transfer_metrics(transfer_before, posted, backend_scrape(stack), report)
    api.request("/api/transfers", 409, {**payload, "amount": 201}, sender_token)
    api.request("/api/transfers", 422, {**payload, "amount": 5000, "idempotencyKey": "smoke-insufficient"}, sender_token)
    api.balance(sender_token, 800)
    api.balance(recipient_token, 200)
    require(stack.sql("backend-db", "runtime", ledger_counts["transfer"]) == "1|2|400|0",
            "Replay or rejection changed transfer ledger postings.")
    require(history(api, sender_token, transfer["transferReference"], "OUTGOING", 200)
            and history(api, recipient_token, transfer["transferReference"], "INCOMING", 200)
            and not any(row["reference"] == deposit["reference"] for row in
                        api.request("/api/wallets/me/activity", token=recipient_token)["items"]),
            "Wallet activity ownership, amount or direction mismatch.")
    report("API transfer, replay, conflicts, insufficient funds and isolated activity passed: 800/200 sen.")
    return sender, recipient, sender_token, recipient_token, admin_token


def withdrawal_wallet(api, token, balance, reserved):
    wallet = api.request("/api/wallets/me", token=token)
    require((wallet["balance"], wallet["reservedBalance"], wallet["availableBalance"])
            == (balance, reserved, balance - reserved), "Controlled funding wallet does not match persisted state.")


def funding_ledger(stack, key, expected):
    keys = {"smoke-metrics-deposit", "smoke-metrics-refund", "smoke-metrics-withdrawal", "smoke-monitoring-expiry"}
    require(key in keys, "Unexpected funding verifier fixture key.")
    result = stack.sql("backend-db", "runtime", f"""
        SELECT count(l.id), coalesce(sum(CASE l.entry_type WHEN 'DEBIT' THEN -l.amount ELSE l.amount END),0)
        FROM funding_operations f LEFT JOIN funding_ledger_entries l ON l.operation_id=f.id
        WHERE f.idempotency_key='{key}'
    """)
    require(result == expected, "Controlled funding operation has unexpected ledger postings.")


def prepare_withdrawal_wallet(stack, api, report):
    user = {"email": "smoke-metrics@example.test", "password": secrets.token_urlsafe(24)}
    api.request("/api/auth/register", 201, {**user, "fullName": "Synthetic Metrics Wallet"})
    token = api.login(user)
    before = backend_scrape(stack)
    deposit = api.request("/api/deposits", 201, {"amount": 1000,
                          "idempotencyKey": "smoke-metrics-deposit"}, token)
    path = "/api/funding/" + deposit["reference"]
    wait_for(lambda: api.request(path, token=token)["status"] == "COMPLETED", 45,
             "Controlled metrics deposit did not settle.")
    funding_ledger(stack, "smoke-metrics-deposit", "2|0")
    withdrawal_wallet(api, token, 1000, 0)
    after = backend_scrape(stack)
    verify_completed_funding(before, after, "deposit", api.request(path, token=token), report)
    refund = api.request(path + "/refunds", 201, {"amount": 250,
                         "idempotencyKey": "smoke-metrics-refund"}, token)
    refund_path = "/api/refunds/" + refund["reference"]
    wait_for(lambda: api.request(refund_path, token=token)["status"] == "COMPLETED", 45,
             "Controlled metrics refund did not settle.")
    withdrawal_wallet(api, token, 750, 0)
    funding_ledger(stack, "smoke-metrics-refund", "2|0")
    # The funding owner view includes the authoritative creation/resolution timestamps.
    completed = api.request("/api/funding/" + refund["reference"], token=token)
    verify_completed_funding(after, backend_scrape(stack), "refund", completed, report)
    return token


def remaining(deadline):
    return max(0, deadline - time.monotonic())


def wait_withdrawal_snapshot(stack, not_before, pending, deadline, report):
    def observed():
        text = backend_scrape(stack)
        try:
            verify_withdrawal_snapshot(text, now=time.time(), not_before=not_before, pending=pending)
            return True
        except AssertionError:
            return False
    wait_for(observed, remaining(deadline),
             f"No current withdrawal snapshot for expected pending count {pending}.")
    report(f"Fresh database withdrawal snapshot: pending={pending}, unknown=0, oldest_unknown_age=0.")


def create_restart_withdrawal(stack, api, token, report):
    # Only the disposable provider's supported fixture outcome is delayed.
    # Recovery workers, expiry rules and request deadlines stay active.
    with (stack.work / "compose.env").open("a") as env_file:
        env_file.write("GATEWAY_SCENARIO=DELAYED\nGATEWAY_DELAY=PT120S\n")
    stack.call("up", "-d", "--no-deps", "--no-build", "--wait", "--wait-timeout", "180", "gateway", timeout=210)
    before = backend_scrape(stack)
    started = int(time.time())
    deadline = time.monotonic() + 180
    operation = api.request("/api/withdrawals", 201, {"amount": 200,
                            "idempotencyKey": "smoke-metrics-withdrawal"}, token)
    require(operation["status"] == "PENDING" and operation["withdrawalState"] == "AWAITING_DISPATCH",
            "Withdrawal request did not return its committed reservation.")
    path = "/api/funding/" + operation["reference"]
    withdrawal_wallet(api, token, 750, 200)
    funding_ledger(stack, "smoke-metrics-withdrawal", "0|0")
    verify_reservation(before, backend_scrape(stack), report)
    wait_for(lambda: api.request(path, token=token).get("withdrawalState") == "PROCESSING",
             min(45, remaining(deadline)), "Controlled withdrawal did not reach PROCESSING.")
    assert_delta(before, backend_scrape(stack), TRANSITIONS, 1, report,
                 kind="withdrawal", outcome="dispatched")
    wait_withdrawal_snapshot(stack, started, 1, deadline, report)
    require(api.request(path, token=token).get("withdrawalState") == "PROCESSING",
            "Withdrawal was not nonterminal at the restart boundary.")
    return path, deadline, process_start(before)


def verify_reconstructed_withdrawal(text, previous_process, restarted, now):
    require(process_start(text) > previous_process, "Expected a new backend process after restart.")
    require(scrape_sample(text, TRANSITIONS, optional=True, kind="withdrawal", outcome="reserved") is None,
            "The process-local reservation counter did not reset after restart.")
    verify_withdrawal_snapshot(text, now=now, not_before=restarted, pending=1)


def verify_withdrawal_restart(stack, api, token, path, restarted, deadline, previous_process, report):
    state = api.request(path, token=token)
    require(state.get("withdrawalState") == "PROCESSING" and state["status"] == "PENDING",
            "Controlled withdrawal did not survive restart as a nonterminal row.")
    withdrawal_wallet(api, token, 750, 200)
    funding_ledger(stack, "smoke-metrics-withdrawal", "0|0")
    wait_withdrawal_snapshot(stack, restarted, 1, deadline, report)
    before = backend_scrape(stack)
    verify_reconstructed_withdrawal(before, previous_process, restarted, time.time())
    if stack.monitor:
        stack.monitor.observe([
            ("finwallet_withdrawals_pending and on (job, instance) "
             f"(({SNAPSHOT} >= {restarted}) and ({SNAPSHOT} <= time()) and "
             f"((time() - {SNAPSHOT}) < 120)) and on (job, instance) (up == 1)", 1, {}),
            (SNAPSHOT, lambda n: restarted <= n <= time.time() and time.time() - n < 120, {}),
        ], "fresh post-restart withdrawal reconstruction", seconds=min(30, remaining(deadline)))
    wait_for(lambda: api.request(path, token=token)["status"] == "COMPLETED",
             remaining(deadline), "Delayed withdrawal did not settle within the verification budget.")
    completed = api.request(path, token=token)
    withdrawal_wallet(api, token, 550, 0)
    funding_ledger(stack, "smoke-metrics-withdrawal", "2|0")
    verify_completed_funding(before, backend_scrape(stack), "withdrawal", completed, report)
    report("Restart reconstructed one persisted pending withdrawal; its subsequent settlement posted once.")


def verify_live_expiry(stack, api, token, report):
    deadline = time.monotonic() + 180
    operation = api.request("/api/withdrawals", 201, {"amount": 50,
                            "idempotencyKey": "smoke-monitoring-expiry"}, token)
    path = "/api/funding/" + operation["reference"]
    wait_for(lambda: api.request(path, token=token).get("withdrawalState") == "PROCESSING",
             min(45, remaining(deadline)), "Expiry fixture did not reach PROCESSING.")
    withdrawal_wallet(api, token, 550, 50)
    before = backend_scrape(stack)
    since = datetime.now(UTC).isoformat()
    # Reuse the integration fixture's eligibility seed only on the isolated synthetic row.
    # The actual worker and provider still own all financial state changes.
    require(stack.sql("backend-db", "runtime", """
        WITH eligible AS (
            UPDATE funding_operations SET next_action_at=statement_timestamp()
            WHERE idempotency_key='smoke-monitoring-expiry'
              AND operation_type='WITHDRAWAL' AND status='PENDING' AND withdrawal_state='PROCESSING'
            RETURNING id
        ) SELECT count(*) FROM eligible
    """) == "1", "Could not make exactly one synthetic withdrawal eligible for the real expiry sweep.")
    wait_for(lambda: api.request(path, token=token).get("withdrawalState") == "UNKNOWN",
             min(45, remaining(deadline)), "The expiry worker did not preserve an unresolved reservation.")
    withdrawal_wallet(api, token, 550, 50)
    funding_ledger(stack, "smoke-monitoring-expiry", "0|0")

    def captured():
        backend = correlation_logs(stack, "backend", since)
        roots = list(operational_records(backend, "finwallet-backend", "trace_completed",
                                         operation="withdrawal_sweep"))
        jobs = list(operational_records(backend, "finwallet-backend", "scheduled_job",
                                        operation="withdrawal_sweep", outcome="completed"))
        return expiry_root_matches(roots, jobs)

    wait_for(captured, min(15, remaining(deadline)), "No completed independent expiry-worker trace.")
    assert_delta(before, backend_scrape(stack), TRANSITIONS, 1, report,
                 kind="withdrawal", outcome="review_required")
    report("Expiry worker completed an independent root and preserved the unresolved reservation.")
    settlement_before = backend_scrape(stack)
    wait_for(lambda: api.request(path, token=token)["status"] == "COMPLETED",
             remaining(deadline), "Late signed evidence did not settle the expiry fixture.")
    withdrawal_wallet(api, token, 500, 0)
    funding_ledger(stack, "smoke-monitoring-expiry", "2|0")
    verify_completed_funding(settlement_before, backend_scrape(stack), "withdrawal",
                             api.request(path, token=token), report)


def run_browser(browser, fixture):
    args = ["node", str(browser), str(fixture)]
    with subprocess.Popen(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True) as process:
        try:
            output, _ = process.communicate(timeout=120)
        except (subprocess.TimeoutExpired, KeyboardInterrupt):
            process.terminate()
            try:
                process.communicate(timeout=8)
            except subprocess.TimeoutExpired:
                process.kill()
                process.communicate()
            raise
    if process.returncode:
        raise subprocess.CalledProcessError(process.returncode, args, output)
    return output


def verify_browser_evidence(output):
    lines = output.splitlines()
    require(len(lines) == len(BROWSER) and set(lines) == BROWSER, "Incomplete or duplicate browser smoke evidence.")
    return lines

LEDGER = {
    "deposit": """
        SELECT (SELECT count(*) FROM funding_provider_events e WHERE e.operation_reference=f.reference),
               count(l.id), coalesce(sum(l.amount),0),
               coalesce(sum(CASE l.entry_type WHEN 'DEBIT' THEN -l.amount ELSE l.amount END),0)
        FROM funding_operations f JOIN funding_ledger_entries l ON l.operation_id=f.id
        WHERE f.idempotency_key='smoke-deposit' GROUP BY f.reference
    """,
    "transfer": """
        SELECT count(DISTINCT t.id), count(l.id), coalesce(sum(l.amount),0),
               coalesce(sum(CASE l.entry_type WHEN 'DEBIT' THEN -l.amount ELSE l.amount END),0)
        FROM transfers t LEFT JOIN ledger_entries l ON l.transfer_id=t.id
        WHERE t.idempotency_key IN ('smoke-transfer','smoke-insufficient')
    """,
}


def private_management_get(stack, service, pem, url):
    if stack.monitor:
        address, port = management_address(service)
        url = url.replace("localhost", service)
        return stack.call("exec", "-T", service, "sh", "-c",
                          'exec curl -fsS --max-time 5 --cacert "$1" --resolve "$2" '
                          '-H "Authorization: Bearer $(cat "/run/secrets/$3")" "$4"',
                          "sh", pem, f"{service}:{port}:{address}", service + "_scrape", url)
    return stack.call("exec", "-T", service, "sh", "-c",
                      'exec curl -fsS --max-time 5 --cacert "$1" '
                      '-H "Authorization: Bearer $FINWALLET_MANAGEMENT_TOKEN" "$2"',
                      "sh", pem, url)


def management_address(service):
    return ("172.30.196.2", 9091) if service == "backend" else ("172.30.196.3", 9092)


def scrape_sample(exposition, name, *, optional=False, **labels):
    require(isinstance(exposition, str) and exposition.strip(), f"Missing scrape for {name}.")
    expected = dict(labels)
    values = []
    for line in exposition.splitlines():
        match = re.fullmatch(re.escape(name) + r'(?:\{(.*?)\})? ([^ ]+)(?: [^ ]+)?', line)
        if not match:
            continue
        tags = dict(re.findall(r'(\w+)="([^"]*)"', match[1] or ""))
        if tags == expected:
            values.append(float(match[2]))
    if not values and optional:
        return None
    require(len(values) == 1, f"Expected one financial sample for {name}.")
    return values[0]


def backend_scrape(stack):
    text = private_management_get(stack, "backend", "/trust/backend.pem",
                                  "https://localhost:9091/actuator/prometheus")
    require("example.test" not in text and "smoke-deposit" not in text,
            "A deployment canary appeared in financial metrics.")
    return text


TRANSITIONS = "finwallet_financial_transitions_total"
ATTEMPTS = "finwallet_transfer_attempts_total"
PROVIDER = "finwallet_provider_verification_total"
RECEIPTS = "finwallet_provider_receipts_total"
AGE = "finwallet_funding_settlement_age_seconds"
SNAPSHOT = "finwallet_withdrawals_snapshot_timestamp_seconds"


def finite_sample(text, name, *, lazy=False, **labels):
    value = scrape_sample(text, name, optional=lazy, **labels)
    # Only explicitly lazy counter/timer series may be absent at baseline.
    if value is None:
        return 0
    require(math.isfinite(value) and value >= 0, f"Invalid nonnegative sample for {name}.")
    return value


def process_start(text):
    started = finite_sample(text, "process_start_time_seconds")
    require(started > 0, "Missing process start evidence.")
    return started


def assert_delta(before, after, name, expected, report, *, known_baseline=False, **labels):
    require(process_start(before) == process_start(after), "Process restarted during a financial comparison.")
    initial = finite_sample(before, name, lazy=not known_baseline, **labels)
    final = finite_sample(after, name, **labels)
    delta = final - initial
    report(f"Financial metric {name} {labels}: baseline={initial:g} post={final:g} "
           f"expected_delta={expected:g} actual_delta={delta:g}.")
    require(delta == expected, f"Unexpected financial metric delta for {name} {labels}.")


def verify_transfer_metrics(before, posted, replayed, report):
    assert_delta(before, posted, TRANSITIONS, 1, report, kind="transfer", outcome="posted")
    assert_delta(posted, replayed, TRANSITIONS, 0, report, known_baseline=True, kind="transfer", outcome="posted")
    assert_delta(posted, replayed, TRANSITIONS, 1, report, kind="transfer", outcome="replayed")
    assert_delta(before, posted, ATTEMPTS, 1, report)
    assert_delta(posted, replayed, ATTEMPTS, 1, report, known_baseline=True)


def verify_completed_funding(before, after, kind, operation, report):
    established = kind != "withdrawal"
    assert_delta(before, after, TRANSITIONS, 1, report, known_baseline=established,
                 kind=kind, outcome="settled")
    for outcome in ("attempt", "verified"):
        assert_delta(before, after, PROVIDER, 1, report, known_baseline=established, outcome=outcome)
    labels = {"kind": kind, "outcome": "settled"}
    assert_delta(before, after, AGE + "_count", 1, report, known_baseline=established, **labels)
    initial = finite_sample(before, AGE + "_sum", lazy=not established, **labels)
    final = finite_sample(after, AGE + "_sum", **labels)
    age = final - initial
    duration = (datetime.fromisoformat(operation["resolvedAt"])
                - datetime.fromisoformat(operation["createdAt"])).total_seconds()
    report(f"Financial settlement age {kind}: new_sample_seconds={age:g} persisted_seconds={duration:g}.")
    require(age >= 0 and duration >= 0 and math.isclose(age, duration, abs_tol=0.001),
            f"Settlement age does not match the persisted lifecycle for {kind}.")


def verify_reservation(before, after, report):
    assert_delta(before, after, TRANSITIONS, 1, report, kind="withdrawal", outcome="reserved")
    # An unobserved terminal counter stays absent until its first committed event.
    prior = finite_sample(before, TRANSITIONS, lazy=True, kind="withdrawal", outcome="settled")
    current = finite_sample(after, TRANSITIONS, lazy=True, kind="withdrawal", outcome="settled")
    require(current == prior, "A reservation changed the withdrawal settlement counter.")


def verify_withdrawal_snapshot(text, *, now, not_before, pending):
    timestamp = finite_sample(text, SNAPSHOT)
    require(not_before <= timestamp <= now and now - timestamp < 120, "Withdrawal snapshot is stale.")
    require(finite_sample(text, "finwallet_withdrawals_pending") == pending
            and finite_sample(text, "finwallet_withdrawals_unknown") == 0
            and finite_sample(text, "finwallet_withdrawals_oldest_unknown_age_seconds") == 0
            and finite_sample(text, "finwallet_withdrawals_snapshot_truncated") == 0,
            "Withdrawal snapshot differs from the controlled database state.")
    return timestamp


def verify_reconciliation_metrics(before, after, not_before, report):
    require(math.isnan(scrape_sample(before, "finwallet_reconciliation_discrepancies")),
            "Reconciliation gauge was already initialized in the new process.")
    assert_delta(before, after, "finwallet_reconciliation_execution_seconds_count", 1, report, outcome="clean")
    require(finite_sample(after, "finwallet_reconciliation_discrepancies") == 0
            and finite_sample(after, "finwallet_reconciliation_last_success_timestamp_seconds") >= not_before
            and finite_sample(after, "finwallet_reconciliation_last_clean_timestamp_seconds") >= not_before,
            "The completed reconciliation did not publish fresh zero-discrepancy evidence.")
    report("Private financial metrics: fresh zero-discrepancy report and execution delta verified.")


def verify_private_management(stack, api, report):
    api.request("/actuator/prometheus", 403, decode=False)
    for name, port, pem, health, metrics in (
        ("backend", 9091, "/trust/backend.pem",
         ("/actuator/health/liveness", "/actuator/health/readiness"), "/actuator/prometheus"),
        ("gateway", 9092, "/trust/gateway.pem", ("/health/live", "/health/ready"), "/metrics"),
    ):
        base = f"https://localhost:{port}"
        curl = ["curl", "-sS", "--max-time", "5", "--cacert", pem]
        target = base
        local_curl = curl
        if stack.monitor:
            address, _ = management_address(name)
            target = f"https://{name}:{port}"
            local_curl = [*curl, "--resolve", f"{name}:{port}:{address}"]
        require(stack.call("exec", "-T", name, *local_curl, "-o", "/dev/null", "-w", "%{http_code}",
                           target + metrics) == "403", f"{name} accepted an unauthenticated scrape.")
        for path in (*health, metrics):
            text = private_management_get(stack, name, pem, base + path)
            if path == metrics:
                required = (("http_server_requests_seconds_bucket", "jvm_memory_used_bytes",
                             "hikaricp_connections_active", "finwallet_gateway_request_seconds_count",
                             "lettuce_seconds_count", "process_uptime_seconds", "tasks_scheduled_execution_seconds_count")
                            if name == "backend" else
                            ("finwallet_gateway_http_server_seconds_count", "finwallet_gateway_scheduled_seconds_count",
                             "finwallet_gateway_request_seconds_count", "jvm_memory_used_bytes"))
                require(all(marker in text for marker in required), f"{name} scrape lacked required technical meters.")
                require("example.test" not in text and "smoke-deposit" not in text,
                        f"{name} exposed a deployment canary in the scrape.")
            else:
                require(text in ("", '{"status":"UP"}'), f"{name} health response disclosed details.")
        peer = "gateway" if name == "backend" else "backend"
        try:
            if stack.monitor:
                address, _ = management_address(name)
                credential = (stack.work / (name + "_scrape")).read_text().strip()
                code = stack.call("exec", "-T", peer, *curl, "--resolve", f"{name}:{port}:{address}",
                                  "-H", "@-", "-o", "/dev/null", "-w", "%{http_code}", target + metrics,
                                  input="Authorization: Bearer " + credential + "\n")
                require(code == "403", "Unintended peer scrape was not denied.")
                continue
            stack.call("exec", "-T", peer, *curl, f"https://{name}:{port}" + metrics)
        except subprocess.CalledProcessError as error:
            require(error.returncode == 7, f"{name} management isolation probe failed unexpectedly.")
        else:
            raise AssertionError(f"{name} management is reachable from the other service.")
    report("Private management: both authenticated HTTPS scrapes and liveness/readiness passed; "
           "unauthenticated, application listener and peer-network access denied.")


def verify_topology(stack, report):
    status = stack.statuses()
    for name in ("backend-db", "gateway-db", "redis", "backend", "gateway"):
        require(status[name][:2] == ("running", "healthy"), f"{name} was not healthy.")
    for name in ("tls", "backend-migrate", "gateway-migrate"):
        require(status[name][0] == "exited" and status[name][2] == 0, f"{name} failed initialization.")
    report("Topology: both PostgreSQL instances, Redis, backend and gateway healthy; TLS and migrators exited 0.")

    schema_query = "SELECT string_agg(version || ':' || checksum, ',' ORDER BY installed_rank) FROM flyway_schema_history WHERE success"
    history_before = {}
    for db, runtime, migration, table in (
        ("backend-db", "finwallet_runtime", "finwallet_migrator", "ledger_entries"),
        ("gateway-db", "gateway_runtime", "gateway_migrator", "gateway_payments"),
    ):
        require(stack.sql(db, "runtime", """
            SELECT current_user, NOT rolsuper AND NOT rolcreatedb AND NOT rolcreaterole AND NOT rolbypassrls,
                   NOT has_schema_privilege('public','CREATE')
            FROM pg_roles WHERE rolname=current_user
        """) == runtime + "|t|t", "Unexpected deployed runtime identity or privileges.")
        require(stack.sql(db, "migration", "SELECT current_user, has_schema_privilege('public','CREATE')")
                == migration + "|t", "Unexpected migration identity or privileges.")
        stack.sql(db, "runtime", "CREATE TABLE public.smoke_forbidden (id int)", "42501")
        stack.sql(db, "runtime", f"DELETE FROM {table} WHERE false", "42501")
        stack.sql(db, "runtime", "DELETE FROM flyway_schema_history WHERE false", "42501")
        history_before[db] = stack.sql(db, "migration", schema_query)
        require(history_before[db], "Empty migration history.")
    stack.sql("backend-db", "runtime", "UPDATE audit_events SET occurred_at=occurred_at WHERE false", "42501")
    report("Privileges: both runtime credentials verified; live DDL, ledger/payment deletion and audit/history writes denied by SQLSTATE 42501.")

    stack.call("exec", "-T", "backend", "curl", "-fsS", "--max-time", "5",
               "--cacert", "/trust/gateway.pem", "https://gateway:8090/health/ready")
    stack.call("exec", "-T", "gateway", "curl", "-fsS", "--max-time", "5",
               "--cacert", "/trust/backend.pem", "https://backend:8080/health/ready")
    require(stack.call("exec", "-T", "backend", "curl", "-sS", "--max-time", "5",
                       "--cacert", "/trust/gateway.pem", "-o", "/dev/null", "-w", "%{http_code}",
                       "-H", "Authorization: Bearer synthetic-invalid",
                       "https://gateway:8090/payments/smoke-invalid") == "401",
            "Gateway accepted invalid authentication.")
    report("Gateway: verified TLS in both directions and invalid provider authentication rejected.")
    return history_before, schema_query


REQUEST_ID = re.compile(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")


def operational_records(text, service, event, **filters):
    for line in text.splitlines():
        line = line.lstrip()
        if not line.startswith("{") and " | " in line:
            line = line.split(" | ", 1)[1].lstrip()
        if not line.startswith("{"):
            continue
        try:
            item = json.loads(line)
        except ValueError:
            continue
        if (isinstance(item, dict) and item.get("service") == service and item.get("event") == event
                and all(item.get(key) == value for key, value in filters.items())):
            yield item


def valid_request_id(value):
    return isinstance(value, str) and REQUEST_ID.fullmatch(value) is not None


def record_ids(items, field):
    return {value for item in items if valid_request_id(value := item.get(field))}


def correlation_logs(stack, service, since):
    # Collect the operation window. A tail of raw lines can drop the early JSON
    # events after unrelated, multiline Hibernate SQL is printed.
    return stack.call("logs", "--no-color", "--no-log-prefix", "--since", since, service)


FORGED_TRACE = "f" * 32


def verify_gateway_traces(backend, gateway, anchor, callback_ids, recorded_calls, recorded_peers, report):
    def spans(text, service, operation, kind, **fields):
        return list(operational_records(text, service, "trace_completed", operation=operation, kind=kind, **fields))
    roots = spans(backend, "finwallet-backend", "POST /api/admin/funding/{reference}/gateway-reconcile",
                  "SERVER", requestId=anchor)
    clients = [span for span in spans(backend, "finwallet-backend", "retrieve", "CLIENT", requestId=anchor)
               if log_associates(span, recorded_calls)]
    peers = [span for span in spans(gateway, "finwallet-gateway", "retrieve", "SERVER")
             if log_associates(span, recorded_peers)]
    deliveries = [span for span in spans(gateway, "finwallet-gateway", "callback", "CLIENT")
                  if span.get("downstreamRequestId") in callback_ids]
    callbacks = [span for span in spans(backend, "finwallet-backend", "POST /api/webhooks/gateway", "SERVER")
                 if span.get("requestId") in callback_ids]
    root_logs = list(operational_records(backend, "finwallet-backend", "http_completed", requestId=anchor))
    dispatch_roots = spans(backend, "finwallet-backend", "gateway_dispatch", "INTERNAL")
    dispatch_clients = spans(backend, "finwallet-backend", "dispatch", "CLIENT")
    dispatch_peers = spans(gateway, "finwallet-gateway", "dispatch", "SERVER")
    report(f"Completed trace evidence: lookup roots={len(roots)}, clients={len(clients)}, peers={len(peers)}, "
           f"callback deliveries={len(deliveries)}, callback roots={len(callbacks)}, "
           f"dispatch roots={len(dispatch_roots)}.")
    require(len(roots) == 1 and roots[0].get("traceId") != FORGED_TRACE and log_associates(roots[0], root_logs)
            and gateway_chain(roots[0], clients, peers, deliveries, callbacks),
            "Lookup trace chain, public ingress isolation or independent signed callback trace failed.")
    require(any("parentSpanId" not in root and child(root, client) and child(client, peer)
                for root in dispatch_roots for client in dispatch_clients for peer in dispatch_peers),
            "Independent scheduled dispatch trace chain missing.")
    report("Completed spans verified: authenticated lookup parent chain, re-rooted callback and scheduled dispatch.")


def verify_gateway_correlation(stack, since, retrieve_root, report):
    backend = correlation_logs(stack, "backend", since)
    gateway = correlation_logs(stack, "gateway", since)
    outgoing = list(operational_records(backend, "finwallet-backend", "gateway_request",
                                       operation="retrieve", status=200))
    incoming = list(operational_records(gateway, "finwallet-gateway", "http_completed",
                                       operation="http", status=200))
    backend_roots = record_ids(outgoing, "correlationId")
    gateway_roots = record_ids(incoming, "correlationId")
    valid_root = valid_request_id(retrieve_root)
    matched_root = valid_root and retrieve_root in backend_roots & gateway_roots

    # Gateway workers use a separate local root. The backend starts another
    # root for the signed callback, which the worker links by response ID.
    callbacks = list(operational_records(gateway, "finwallet-gateway", "gateway_callback",
                                        operation="callback", status=204))
    callback_ids = {item["downstreamRequestId"] for item in callbacks
                    if valid_request_id(item.get("downstreamRequestId"))
                    and valid_request_id(item.get("correlationId"))
                    and item["downstreamRequestId"] != item["correlationId"]
                    and item["downstreamRequestId"] != retrieve_root
                    and item["correlationId"] != retrieve_root}
    received = list(operational_records(backend, "finwallet-backend", "http_completed",
                                        operation="http", status=204))
    received_ids = {item["requestId"] for item in received if valid_request_id(item.get("requestId"))
                    and item["requestId"] == item.get("correlationId")}
    callback_matches = callback_ids & received_ids

    report(f"Gateway correlation counts: retrieval events backend={len(outgoing)} gateway={len(incoming)}; "
           f"valid roots backend={len(backend_roots)} gateway={len(gateway_roots)}; "
           f"valid response anchor={int(valid_root)} matched anchor={int(matched_root)}; "
           f"callback events gateway={len(callbacks)} backend={len(received)}; "
           f"valid callback links gateway={len(callback_ids)} backend={len(received_ids)}; "
           f"callback matches={len(callback_matches)}.")
    require(matched_root, "No authenticated backend-to-gateway correlation for the deposit evidence lookup.")
    require(callback_matches, "No signed callback response link found in the deposit window.")
    report("Verified authenticated gateway evidence lookup correlation and the independent signed callback link.")
    return backend, gateway, callback_matches, outgoing, incoming


def verify_bff_correlation(stack, since, bff_log, report):
    backend = correlation_logs(stack, "backend", since)
    backend_ids = record_ids(operational_records(backend, "finwallet-backend", "http_completed"),
                             "requestId")
    frontend = bff_log.read_text()
    downstream = record_ids(operational_records(frontend, "finwallet-bff", "upstream_completed"),
                            "downstreamRequestId")
    matched = backend_ids & downstream
    report(f"BFF correlation counts: backend requests={len(backend_ids)} "
           f"BFF response links={len(downstream)} matches={len(matched)}.")
    require(matched, "No BFF-to-backend request link found.")
    report("Verified BFF response-ID links to Spring requests.")
    return backend, frontend


def verify_bff_traces(backend, frontend, report):
    logs = list(operational_records(frontend, "finwallet-bff", "upstream_completed"))
    servers = list(operational_records(frontend, "finwallet-bff", "trace_completed",
                                       operation="frontend_request", kind="SERVER"))
    outgoing = [span for span in operational_records(frontend, "finwallet-bff", "trace_completed",
                                                       operation="spring_api", kind="CLIENT")
                if log_associates(span, logs)]
    spring = list(operational_records(backend, "finwallet-backend", "trace_completed",
                                      operation="GET /api/wallets/me", kind="SERVER"))
    report(f"BFF trace samples: request spans={len(servers)}, logged client spans={len(outgoing)}, "
           f"wallet endpoint roots={len(spring)}.")
    require(bff_chain(servers, outgoing, spring), "No completed BFF trace with an independently rooted Spring response.")
    report("Completed BFF server/client spans linked by response ID to a separate Spring trace.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--monitoring", action="store_true", help="Exercise the optional monitoring overlay.")
    parser.add_argument("--artifact", required=True, type=Path)
    parser.add_argument("--platform", default="linux/amd64", choices=("linux/amd64", "linux/arm64"))
    args = parser.parse_args()
    evidence = Path(os.environ["CI_DIAGNOSTICS_DIR"])
    evidence.mkdir(parents=True, exist_ok=True)
    summary = evidence / "summary.txt"
    summary.write_text("")

    def report(message):
        print(message, flush=True)
        with summary.open("a") as output:
            output.write(message + "\n")

    os.umask(0o077)
    artifact = args.artifact.resolve()
    stage = "artifact and browser prerequisites"
    stack = None
    result = 1

    def interrupted(_signal, _frame):
        raise KeyboardInterrupt

    signal.signal(signal.SIGTERM, interrupted)
    with tempfile.TemporaryDirectory(prefix="finwallet-topology-") as temp:
        work = Path(temp)
        try:
            require(artifact.is_file() and (artifact.parent.parent / "public").is_dir(), "Missing compiled Node artifact.")
            require(os.environ.get("PLAYWRIGHT_BROWSERS_PATH"), "Set an isolated Playwright browser directory.")
            require(shutil.which("certutil"), "Install the NSS certutil CLI for isolated Firefox trust.")
            browser = ROOT / "scripts/ci/browser/smoke.mjs"
            require((browser.parent / "node_modules/playwright").is_dir(), "Missing pinned Playwright package.")
            stack = Stack(work, args.platform, args.monitoring)
            if stack.monitor:
                stack.monitor.report = report
            stage = "Compose config and image rebuild"
            prepare_application_images(stack, args.platform, report)
            stage = "Compose startup and deployed privileges"
            started = time.monotonic()
            stack.call("up", "-d", "--no-build", "--wait", "--wait-timeout", "180", "backend", timeout=210)
            histories, schema_query = verify_topology(stack, report)
            report(f"Startup and infrastructure checks completed in {time.monotonic() - started:.1f}s.")
            endpoint = stack.backend_endpoint()
            upstream_ca = work / "backend.pem"
            stack.call("cp", "backend:/trust/backend.pem", str(upstream_ca))
            api = Api("https://" + endpoint, upstream_ca)
            api.request("/health/ready")

            stage = "existing deposit and refund smoke"
            started = time.monotonic()
            command(["python3", str(ROOT / "scripts/compose-smoke.py"), "--project-name", stack.project,
                     "--env-file", str(work / "compose.env")], env=stack.env, timeout=125)
            report("Existing API smoke passed: 1000 sen deposit and 250 sen partial refund "
                   f"in {time.monotonic() - started:.1f}s.")
            if stack.monitor:
                stage = "pinned monitoring image acquisition"
                acquisition = time.monotonic()
                stack.call("pull", "prometheus", "grafana", timeout=300)
                report(f"Pinned monitoring images acquired in {time.monotonic() - acquisition:.1f}s.")
                stage = "optional monitoring container startup"
                startup = time.monotonic()
                stack.call("up", "-d", "--no-deps", "--pull", "never", "prometheus", "grafana")
                for name in ("prometheus", "grafana"):
                    require(stack.statuses().get(name, ("",))[0] == "running",
                            f"{name} container did not start.")
                report(f"Monitoring containers started in {time.monotonic() - startup:.1f}s.")
                stage = "optional monitoring readiness and privacy"
                stack.monitor.ready()
                report(f"Monitoring readiness and authenticated scrapes completed in {time.monotonic() - startup:.1f}s.")
                up = 'up{job=~"finwallet-backend|finwallet-gateway"}'
                stack.monitor.panel("finwallet-application", up, 1, job="finwallet-backend")
                stack.monitor.panel("finwallet-runtime", up, 1, job="finwallet-gateway")
            stage = "representative financial API smoke"
            started = time.monotonic()
            sender, recipient, sender_token, recipient_token, admin_token = financial_api(stack, api, report, LEDGER)
            if stack.monitor:
                stage = "Prometheus transfer and provider observations"
                stack.monitor.observe([
                    (TRANSITIONS, 1, {"kind": "transfer", "outcome": "posted"}),
                    (TRANSITIONS, 1, {"kind": "transfer", "outcome": "replayed"}),
                    (TRANSITIONS, 2, {"kind": "deposit", "outcome": "settled"}),
                    (PROVIDER, lambda n: n > 0, {"outcome": "verified"}),
                ], "controlled transfer, replay, deposit and verification")
                stack.monitor.panel("finwallet-financial",
                    'finwallet_transfer_attempts_total{job="finwallet-backend"}', lambda n: n > 0)
                stage = "live technical dashboard query observations"
                http_rate = ('sum by (method, uri) '
                             '(rate(http_server_requests_seconds_count{job="finwallet-backend"}[5m]))')
                http_latency = ('histogram_quantile(0.95, sum by (le, uri) '
                                '(rate(http_server_requests_seconds_bucket{job="finwallet-backend"}[5m])))')
                runtime_memory = 'sum by (job, area) (jvm_memory_used_bytes)'
                stack.monitor.observe([
                    (http_rate, lambda n: n > 0, {"uri": "/health/ready"}),
                    (http_latency, lambda n: n >= 0, {"uri": "/health/ready"}),
                    (runtime_memory, lambda n: n > 0, {"job": "finwallet-backend", "area": "heap"}),
                    (runtime_memory, lambda n: n > 0, {"job": "finwallet-gateway", "area": "heap"}),
                    ("finwallet_gateway_request_seconds_count", lambda n: n > 0,
                     {"job": "finwallet-backend", "operation": "dispatch"}),
                ], "HTTP throughput and histogram latency, both JVM heaps and gateway exchange activity")
                stack.monitor.panel("finwallet-application", http_rate, lambda n: n > 0, uri="/health/ready")
                stack.monitor.panel("finwallet-runtime", runtime_memory, lambda n: n > 0,
                                    job="finwallet-gateway", area="heap")
            observed = stack.sql("backend-db", "bootstrap", """
                SELECT string_agg(DISTINCT usename, ',') FROM pg_stat_activity
                WHERE datname=current_database() AND backend_type='client backend'
                    AND client_addr NOT IN ('127.0.0.1'::inet, '::1'::inet)
            """)
            require(observed == "finwallet_runtime", "Unexpected effective backend database session identity.")
            report("Observed deployed backend PostgreSQL sessions as finwallet_runtime after financial posting "
                   f"in {time.monotonic() - started:.1f}s.")

            stage = "private management health, isolation and metrics"
            verify_private_management(stack, api, report)

            stage = "compiled BFF HTTPS and release policy"
            root, cert, key = certificates(work)
            upstream = api.url + "/api"
            assets = [path for path in (artifact.parent.parent / "public").rglob("*") if path.is_file()]
            require(assets and not any(upstream.encode() in asset.read_bytes() for asset in assets),
                    "Browser assets are missing or contain the runtime upstream.")
            for invalid, mock in (("", "false"), ("http://" + endpoint + "/api", "false"), (upstream, "true")):
                log = work / "invalid-bff.log"
                with bff(artifact, invalid, upstream_ca, cert, key, log, mock) as url:
                    await_http(Api(url, root), "/login", 500)
                    require("INVALID_RELEASE_CONFIGURATION" in log.read_text(),
                            "BFF rejection lacked its release policy diagnostic.")
            report("BFF rejected missing/HTTP upstream and production mock mode over verified HTTPS.")

            stage = "Playwright browser smoke"
            bff_since = datetime.now(UTC).isoformat()
            started = time.monotonic()
            with bff(artifact, upstream, upstream_ca, cert, key, work / "bff.log") as url:
                bff_api = Api(url, root)
                await_http(bff_api, "/login", 200)
                bff_api.request("/actuator/prometheus", 404, decode=False)
                report("Browser-facing BFF does not serve the management scrape route.")
                fixture = work / "browser.json"
                fixture.write_text(json.dumps(dict(url=url, ca=str(root), sender=sender, recipient=recipient, upstream=upstream)))
                try:
                    output = run_browser(browser, fixture)
                except subprocess.CalledProcessError as error:
                    for line in error.output.splitlines():
                        if line.startswith("Browser scenario failed at:") or line in BROWSER:
                            report(line)
                    raise
                for line in verify_browser_evidence(output):
                    report(line)
            api.balance(sender_token, 675)
            api.balance(recipient_token, 325)
            require(stack.sql("backend-db", "runtime", """
                SELECT count(DISTINCT t.id), count(l.id), coalesce(sum(l.amount),0),
                       coalesce(sum(CASE l.entry_type WHEN 'DEBIT' THEN -l.amount ELSE l.amount END),0)
                FROM transfers t LEFT JOIN ledger_entries l ON l.transfer_id=t.id WHERE t.status='COMPLETED'
            """) == "2|4|650|0", "Browser transfer did not leave two complete balanced transfer journals.")
            require(stack.sql("backend-db", "runtime", """
                SELECT count(*) FROM refresh_sessions s JOIN users u ON u.id=s.user_id
                WHERE u.email='smoke-sender@example.test' AND s.revoked_at IS NOT NULL
            """) == "1", "Browser logout did not revoke its backend refresh family.")
            report("Browser transfer posted to real wallets: 675/325 sen, two balanced journals and one revoked "
                   f"refresh family in {time.monotonic() - started:.1f}s.")

            stage = "BFF response correlation"
            backend_logs, frontend_logs = verify_bff_correlation(stack, bff_since, work / "bff.log", report)
            verify_bff_traces(backend_logs, frontend_logs, report)

            stage = "controlled refund metric deltas"
            withdrawal_token = prepare_withdrawal_wallet(stack, api, report)
            if stack.monitor:
                stage = "Prometheus refund observation"
                stack.monitor.observe([(TRANSITIONS, 2, {"kind": "refund", "outcome": "settled"})],
                                      "controlled refund")
            stage = "restart, migration rerun and reconciliation"
            for name in ("backend-migrate", "gateway-migrate"):
                stack.call("run", "--rm", "--no-deps", name, timeout=90)
            stage = "withdrawal reservation and snapshot"
            withdrawal_path, withdrawal_deadline, previous_process = create_restart_withdrawal(
                stack, api, withdrawal_token, report)
            if stack.monitor:
                stage = "Prometheus pre-restart withdrawal snapshot"
                stack.monitor.observe([("finwallet_withdrawals_pending", 1, {}),
                                       (TRANSITIONS, 1, {"kind": "withdrawal", "outcome": "reserved"})],
                                      "persisted pending withdrawal and committed reservation",
                                      seconds=min(30, remaining(withdrawal_deadline)))
            stage = "restart and withdrawal snapshot reconstruction"
            restarted = int(time.time())
            stack.call("restart", "backend", "gateway", timeout=60)
            wait_for(lambda: all(stack.statuses().get(name, ("", "", 1))[1] == "healthy"
                                 for name in ("backend", "gateway")), 180, "Services did not recover after restart.")
            # Port zero is assigned by Docker and can be remapped when the service restarts.
            api = Api("https://" + stack.backend_endpoint(), upstream_ca)
            api.request("/health/ready")
            for db, expected in histories.items():
                require(stack.sql(db, "migration", schema_query) == expected, "Migration history changed after rerun.")
            api.balance(sender_token, 675)
            api.balance(recipient_token, 325)
            verify_withdrawal_restart(stack, api, withdrawal_token, withdrawal_path, restarted,
                                      withdrawal_deadline, previous_process, report)
            if stack.monitor:
                stage = "completed expiry trace and late signed settlement"
                verify_live_expiry(stack, api, withdrawal_token, report)
            stage = "authoritative reconciliation and financial metrics"
            before_reconciliation = backend_scrape(stack)
            reconcile_started = int(time.time())
            reconciled = api.request("/api/admin/reconciliation", token=admin_token)
            require(reconciled["status"] == "PASS" and reconciled["discrepancyCount"] == 0,
                    "Administrator reconciliation reported a discrepancy.")
            report("Migration rerun and service restart preserved histories and balances; reconciliation PASS, 0 discrepancies.")
            verify_reconciliation_metrics(before_reconciliation, backend_scrape(stack), reconcile_started, report)
            if stack.monitor:
                stage = "Prometheus settlement, reconciliation and persistence"
                stack.monitor.observe([
                    (TRANSITIONS, 2, {"kind": "withdrawal", "outcome": "settled"}),
                    (AGE + "_count", 2, {"kind": "withdrawal", "outcome": "settled"}),
                    (TRANSITIONS, 1, {"kind": "withdrawal", "outcome": "review_required"}),
                    ("finwallet_reconciliation_discrepancies", 0, {}),
                    ("finwallet_reconciliation_last_success_timestamp_seconds",
                     lambda n: reconcile_started <= n <= time.time(), {}),
                ], "terminal withdrawal and fresh authoritative reconciliation metric")
                stack.monitor.restart(lambda: api.balance(sender_token, 675))
            result = 0
        except (AssertionError, OSError, subprocess.SubprocessError, ValueError, KeyError, KeyboardInterrupt) as error:
            reason = str(error) if isinstance(error, AssertionError) else type(error).__name__
            report(f"Failed stage: {stage} ({reason}).")
            if (isinstance(error, subprocess.CalledProcessError) and os.environ.get("CI_KEEP_LOCAL_LOGS") == "1"
                    and os.environ.get("GITHUB_ACTIONS") != "true"):
                with tempfile.NamedTemporaryFile(mode="w", prefix="finwallet-smoke-error-", delete=False) as local:
                    local.write(error.output or "")
                    print(f"Private diagnostics: {local.name}")
            if stack:
                if stack.monitor and stage in {"pinned monitoring image acquisition",
                        "optional monitoring container startup", "optional monitoring readiness and privacy"}:
                    report_monitoring_failure(stack, stage, error, report)
                if os.environ.get("CI_KEEP_LOCAL_LOGS") == "1" and os.environ.get("GITHUB_ACTIONS") != "true":
                    try:
                        service_logs = stack.call("logs", "--no-color", "--tail", "120",
                                                  "backend", "gateway", "backend-migrate", "gateway-migrate")
                        with tempfile.NamedTemporaryFile(mode="w", prefix="finwallet-service-logs-", delete=False) as local:
                            local.write(service_logs)
                            print(f"Private service diagnostics: {local.name}")
                    except (OSError, subprocess.SubprocessError):
                        report("Private service diagnostics unavailable.")
                try:
                    for name, values in sorted(stack.statuses().items()):
                        report(f"Service {name}: state={values[0]}, health={values[1]}, exit={values[2]}.")
                except (OSError, subprocess.SubprocessError, ValueError, KeyError):
                    report("Compose service status unavailable.")
        finally:
            if stack:
                try:
                    stack.call("down", "--volumes", "--rmi", "local", "--remove-orphans", "--timeout", "8", timeout=80)
                    for kind in ("ps", "volume", "network"):
                        args = ("ps", "-aq") if kind == "ps" else (kind, "ls", "-q")
                        leftovers = command(["docker", *args, "--filter",
                                             f"label=com.docker.compose.project={stack.project}"], env=stack.env)
                        require(not leftovers, "Project resources remain after teardown.")
                    report("Cleanup: disposable Compose containers, volumes and networks removed.")
                except (OSError, subprocess.SubprocessError, AssertionError):
                    report("Cleanup failed for the isolated verification project.")
                    result = 1
    return result


if __name__ == "__main__":
    raise SystemExit(main())
