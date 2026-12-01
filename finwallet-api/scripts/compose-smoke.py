#!/usr/bin/env python3
"""Verify a running local simulator stack and leave a uniquely named synthetic wallet."""
import argparse
import json
import secrets
import ssl
import subprocess
import tempfile
import time
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen


def run(args):
    compose = ["docker", "compose", "--project-directory", str(Path(__file__).resolve().parents[1])]
    if args.env_file:
        compose += ["--env-file", args.env_file]
    if args.project_name:
        compose += ["--project-name", args.project_name]

    def command(*argv):
        return subprocess.check_output(compose + list(argv), text=True, timeout=30).strip()

    for service, table, update_column in (
        ("backend-db", "funding_ledger_entries", "amount"),
        ("gateway-db", "gateway_payments", "amount"),
    ):
        sql = (
            f"SELECT has_table_privilege('public.{table}', 'SELECT') "
            f"AND NOT has_column_privilege('public.{table}', '{update_column}', 'UPDATE') "
            f"AND NOT has_table_privilege('public.{table}', 'DELETE') "
            "AND NOT has_table_privilege('public.flyway_schema_history', 'INSERT') "
            "AND NOT has_schema_privilege('public', 'CREATE') "
            "AND NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = current_database() "
            "AND pg_get_userbyid(datdba) = current_user)"
        )
        result = command(
            "exec", "-T", service, "sh", "-ec",
            'PGPASSWORD="$RUNTIME_PASSWORD" psql -X -At -v ON_ERROR_STOP=1 '
            '-h 127.0.0.1 -U "$RUNTIME_USER" -d "$APP_DATABASE" -c "$1"', "sh", sql
        )
        if result != "t":
            raise RuntimeError(f"{service} runtime grants are incorrect")
        print(f"{service}: runtime connection and restricted privileges passed", flush=True)

    if command("exec", "-T", "redis", "redis-cli", "ping") != "PONG":
        raise RuntimeError("Redis did not respond with PONG")
    print("Redis connectivity passed", flush=True)
    command("exec", "-T", "backend", "curl", "-fsS", "--max-time", "5",
            "--cacert", "/trust/gateway.pem", "https://gateway:8090/health/ready")
    command("exec", "-T", "gateway", "curl", "-fsS", "--max-time", "5",
            "--cacert", "/trust/backend.pem", "https://backend:8080/health/ready")
    print("Both applications are ready and reachable over internal HTTPS", flush=True)

    with tempfile.TemporaryDirectory() as temp:
        ca = Path(temp) / "backend.pem"
        command("cp", "backend:/trust/backend.pem", str(ca))
        ssl_context = ssl.create_default_context(cafile=str(ca))
        endpoint = command("port", "backend", "8080")
        if not endpoint.startswith("127.0.0.1:"):
            raise RuntimeError("Backend port is not published exclusively on loopback")
        base = "https://" + endpoint

        def request(path, payload=None, token=None, expected=200):
            headers = {"Accept": "application/json"}
            if payload is not None:
                headers["Content-Type"] = "application/json"
            if token:
                headers["Authorization"] = "Bearer " + token
            req = Request(base + path, data=json.dumps(payload).encode() if payload is not None else None,
                          headers=headers)
            try:
                with urlopen(req, context=ssl_context, timeout=8) as response:
                    if response.status != expected:
                        raise RuntimeError(f"{path}: expected HTTP {expected}, got {response.status}")
                    body = response.read()
                    return json.loads(body) if body else None
            except HTTPError as error:
                raise RuntimeError(f"{req.method} {path}: HTTP {error.code}") from None

        def wait_for_completion(path, token):
            deadline = time.monotonic() + 45
            while time.monotonic() < deadline:
                operation = request(path, token=token)
                if operation["status"] == "COMPLETED":
                    return
                if operation["status"] in {"FAILED", "UNKNOWN"}:
                    raise RuntimeError(f"{path}: terminal status {operation['status']}")
                time.sleep(0.5)
            raise RuntimeError(f"{path}: did not complete within 45 seconds")

        run_id = secrets.token_hex(10)
        login = {"email": f"compose-{run_id}@example.test", "password": secrets.token_urlsafe(24)}
        request("/health/ready")
        request("/api/auth/register", {**login, "fullName": "Compose Smoke Test"}, expected=201)
        token = request("/api/auth/login", login)["accessToken"]
        deposit = request("/api/deposits", {"amount": 1000, "idempotencyKey": "deposit-" + run_id},
                          token, expected=201)
        wait_for_completion("/api/funding/" + deposit["reference"], token)
        refund = request("/api/funding/" + deposit["reference"] + "/refunds",
                         {"amount": 250, "idempotencyKey": "refund-" + run_id}, token, expected=201)
        wait_for_completion("/api/refunds/" + refund["reference"], token)
        wallet = request("/api/wallets/me", token=token)
        if (wallet["currency"], wallet["balance"], wallet["reservedBalance"], wallet["availableBalance"]) != (
            "MYR", 750, 0, 750
        ):
            raise RuntimeError("Unexpected post-refund wallet balance or reservation")
    print("Synthetic deposit (1,000 sen) and partial refund (250 sen) settled; wallet has 750 sen", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--env-file")
    parser.add_argument("-p", "--project-name")
    run(parser.parse_args())
