"""Summarize private subprocess output without emitting any of its original text."""

from pathlib import Path
import re
import sys

LIMIT = 32_768
PATTERNS = (
    ("database authentication", r"password authentication failed|\b28P01\b"),
    ("database authorization", r"permission denied for (schema|relation|table|database)|\b42501\b"),
    ("database connectivity", r"connection (refused|reset)|could not connect|\b08001\b|\b08006\b"),
    ("Flyway validation", r"FlywayValidateException|validate failed: migrations"),
    ("Flyway configuration", r"Flyway configuration|no database found to handle|unsupported database"),
    ("Flyway migration", r"FlywayMigrateException|migration .{0,160} failed|failed to execute script"),
    ("Maven dependency resolution", r"could not resolve dependencies|non-resolvable parent|could not transfer artifact"),
    ("Maven compilation", r"compilation failure|compilation error"),
    ("process deadline", r"deadline exceeded|timed out|\btimeout expired\b"),
    ("mount configuration", r"error mounting|invalid mount config|\bnot a directory\b"),
    ("filesystem access", r"permission denied|read-only file system|operation not permitted"),
    ("network or address allocation", r"failed to (set up container networking|create endpoint)|address already in use|cannot assign requested address|invalid endpoint settings|network .{0,120} not found"),
    ("port publication", r"port is already allocated|failed to bind host port"),
    ("runtime executable", r"exec format error|executable file not found"),
    ("runtime resource exhaustion", r"no space left on device|out of memory|cannot allocate memory"),
    ("runtime credential or TLS file", r"error loading .{0,120}(certificate|credential)|failed to read .{0,120}(certificate|credential)"),
    ("OCI runtime start", r"OCI runtime create failed|failed to create task|failed to start container"),
)


def classify(output):
    if isinstance(output, bytes):
        output = output.decode("utf-8", "replace")
    sampled = (output or "")[:LIMIT] + "\n" + (output or "")[-LIMIT:]
    return ", ".join(label for label, pattern in PATTERNS if re.search(pattern, sampled, re.I)) or "unclassified"


def classify_file(path):
    with Path(path).open("rb") as source:
        head = source.read(LIMIT)
        source.seek(max(0, source.seek(0, 2) - LIMIT))
        return classify(head + b"\n" + source.read(LIMIT))


def container_fields(snapshot):
    status = snapshot.get("Status")
    if status not in {"created", "running", "paused", "restarting", "removing", "exited", "dead"}:
        status = "unknown"
    health = (snapshot.get("Health") or {}).get("Status")
    if health not in {"starting", "healthy", "unhealthy"}:
        health = "unavailable"
    exit_code = snapshot.get("ExitCode")
    if type(exit_code) is not int or not 0 <= exit_code <= 255:
        exit_code = "unavailable"
    oom = {True: "yes", False: "no"}.get(snapshot.get("OOMKilled"), "unavailable")
    error = snapshot.get("Error")
    category = classify(error) if isinstance(error, str) and error else "none reported"
    return f"state={status}, health={health}, exit={exit_code}, oom={oom}, runtime category={category}"


if __name__ == "__main__":
    try:
        print(classify_file(sys.argv[1]))
    except OSError:
        print("unavailable")
