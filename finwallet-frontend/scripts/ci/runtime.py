"""Exercise compiled Node release policy using only loopback HTTP clients."""

import http.client
import os
from pathlib import Path
import socket
import subprocess
import tempfile
import time

CANARY = "fw-ci-upstream-canary.invalid"


def probe(label, settings, status):
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
    env = {
        "PATH": os.environ["PATH"], "HOST": "127.0.0.1", "PORT": str(port),
        "NODE_ENV": "production", **settings,
    }
    with tempfile.TemporaryFile() as log:
        with subprocess.Popen(["node", ".output/server/index.mjs"], env=env, stdout=log, stderr=log) as process:
            try:
                deadline = time.monotonic() + 15
                while time.monotonic() < deadline:
                    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=2)
                    try:
                        connection.request("GET", "/login")
                        response = connection.getresponse()
                        body = response.read()
                        if response.status != status or CANARY.encode() in body or response.getheader("Set-Cookie"):
                            raise SystemExit(f"Runtime check failed: {label} (HTTP {response.status}).")
                        if status == 500 and not response.getheader("X-Request-ID"):
                            raise SystemExit(f"Missing correlated release rejection: {label}.")
                        break
                    except ConnectionRefusedError:
                        if process.poll() is not None:
                            raise SystemExit(f"Compiled server exited early: {label}.") from None
                        time.sleep(0.1)
                    finally:
                        connection.close()
                else:
                    raise SystemExit(f"Compiled server was not ready: {label}.")
                if status == 500:
                    log.seek(0)
                    if b"INVALID_RELEASE_CONFIGURATION" not in log.read():
                        raise SystemExit(f"Missing release policy diagnostic: {label}.")
            finally:
                if process.poll() is None:
                    process.terminate()
                    try:
                        process.wait(timeout=5)
                    except subprocess.TimeoutExpired:
                        process.kill()
                        process.wait()
    print(f"Compiled runtime verified: {label} (HTTP {status}).")


def main():
    assets = [path for path in Path(".output/public").rglob("*") if path.is_file()]
    if not assets or any(CANARY.encode() in path.read_bytes() for path in assets):
        raise SystemExit("Browser assets are missing or contain the synthetic upstream hostname.")
    valid = {"FINWALLET_API_BASE_URL": f"https://{CANARY}/api"}
    probe("valid HTTPS configuration", valid, 200)
    probe("missing upstream", {}, 500)
    probe("HTTP upstream", {"FINWALLET_API_BASE_URL": "http://127.0.0.1/api"}, 500)
    probe("production mock mode", {**valid, "VITE_USE_MOCK_API": "true"}, 500)
    probe("unsupported truthy mock value", {**valid, "VITE_USE_MOCK_API": "yes"}, 500)
    probe("release build with runtime NODE_ENV override", {"NODE_ENV": "development"}, 500)


if __name__ == "__main__":
    main()
