"""Summarize private subprocess output without emitting any of its original text."""

from pathlib import Path
import re
import sys
import subprocess
from xml.etree import ElementTree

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
    ("Compose configuration", r"required variable .{0,120} is missing|invalid interpolation|validating .{0,120} additional propert"),
    ("BuildKit solve", r"failed to solve|failed to compute cache key"),
    ("registry access", r"failed to (fetch|resolve) (oauth token|source metadata)|pull access denied|manifest unknown"),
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


def sample(output):
    output = output or ""
    if isinstance(output, bytes):
        output = output[:LIMIT] + b"\n" + output[-LIMIT:]
        return output.decode("utf-8", "replace")
    return output[:LIMIT] + "\n" + output[-LIMIT:]


def classify(output):
    sampled = sample(output)
    return ", ".join(label for label, pattern in PATTERNS if re.search(pattern, sampled, re.I)) or "unclassified"


def sample_file(path):
    with Path(path).open("rb") as source:
        head = source.read(LIMIT)
        source.seek(max(LIMIT, source.seek(0, 2) - LIMIT))
        return head + b"\n" + source.read(LIMIT)


BOOTSTRAP_SUITE = "finwallet_api.FinwalletApiApplicationTests"
REPORT_LIMIT = 256 * 1024
EXCEPTION = (r"(?:java|javax|jakarta|org|io|com|net|finwallet_api)"
             r"(?:\.[A-Za-z_$][A-Za-z0-9_$]{0,47}){1,10}"
             r"(?:Exception|Error|Failure|Throwable)")


def maven_details(log, xml_path):
    text = sample(log)
    report_status = "unavailable"
    test_names = []
    declared = []
    try:
        with Path(xml_path).open("rb") as source:
            xml = source.read(REPORT_LIMIT + 1)
        if len(xml) > REPORT_LIMIT or b"<!" in xml.replace(b"<![CDATA[", b""):
            report_status = "omitted"
        else:
            suite = ElementTree.fromstring(xml)
            if suite.tag == "testsuite" and suite.get("name") == BOOTSTRAP_SUITE:
                report_status = "read"
                for case in suite.findall("testcase"):
                    for failure in (*case.findall("failure"), *case.findall("error")):
                        if case.get("name") == "contextLoads":
                            test_names.append(f"{BOOTSTRAP_SUITE}#contextLoads")
                        kind = failure.get("type", "")
                        if re.fullmatch(EXCEPTION, kind):
                            declared.append(kind)
                        text += "\n" + sample(failure.text)
                        message = failure.get("message")
                        if message:
                            text += "\n" + sample(message)
                        break
    except (OSError, ElementTree.ParseError):
        pass
    causal = re.findall(rf"(?m)^\s*(?:Caused by:|Suppressed:)\s*({EXCEPTION})(?=[:\s]|$)", text)
    standalone = re.findall(rf"(?m)^\s*(?:\[ERROR\]\s*)?({EXCEPTION})(?=[:\s]|$)", text)
    states = re.findall(r"(?i)\bSQL\s*state\s*[:=]\s*([A-Z0-9]{5})\b", text)
    exceptions = list(dict.fromkeys(declared + causal[-8:] + standalone[-4:]))[:8]
    codes = list(dict.fromkeys(value.upper() for value in states))[:6]
    goals = re.findall(
        r"Failed to execute goal (org\.apache\.maven\.plugins:maven-[a-z-]{1,32}-plugin:"
        r"[0-9.]{1,18}:[a-z-]{1,30})(?=\s|$)", text)
    return (f"category={classify(text)}; surefire={report_status}; "
            f"Maven goal={goals[-1] if goals else 'unavailable'}; "
            f"failed test={', '.join(dict.fromkeys(test_names)) or 'unavailable'}; "
            f"exception types={', '.join(exceptions) or 'unavailable'}; SQLSTATE={', '.join(codes) or 'unavailable'}")


def subprocess_fields(error):
    status = error.returncode if isinstance(error, subprocess.CalledProcessError) else "unavailable"
    deadline = "expired" if isinstance(error, subprocess.TimeoutExpired) else "not indicated"
    return f"exit={status}, deadline={deadline}, output category={classify(getattr(error, 'output', None))}"


def compose_build_details(output):
    """Project only known target names and build milestones from plain Compose progress."""
    text = sample(output)
    targets = ("backend", "gateway", "backend-migrate", "gateway-migrate")
    evidence = []
    for target in targets:
        escaped = re.escape(target)
        if re.search(rf"(?m)\btarget {escaped}:\s*(?:failed|ERROR)|^#\d+ ERROR:.*\[{escaped}(?: |\])", text):
            evidence.append(f"{target}=failed")
        elif re.search(rf"(?m)^\s*(?:Image |Service )?(?:[a-z0-9_-]+-)?{escaped}\s+(?:Built|built)\b", text):
            evidence.append(f"{target}=built")
        elif re.search(rf"\[{escaped}(?: |\])", text):
            evidence.append(f"{target}=seen")
    return ", ".join(evidence) or "none identified"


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
        print(maven_details(sample_file(sys.argv[1]), sys.argv[2]))
    except OSError:
        print("unavailable")
