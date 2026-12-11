"""Run Trivy with fresh evidence and retain only reviewed diagnostic fields."""

from collections import Counter
from datetime import UTC, date, datetime, timedelta
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from time import monotonic
from urllib.parse import quote

API = Path(__file__).resolve().parents[2]
ROOT = API.parent
TRIVY_VERSION = "0.76.2"
SEVERITIES = {"UNKNOWN", "LOW", "MEDIUM", "HIGH", "CRITICAL"}
BLOCK = {"HIGH", "CRITICAL"}
SAFE = re.compile(r"[A-Za-z0-9_@./:+~(),;=!<> -]{1,220}")
EXCEPTION_KEYS = ("target", "scope", "id", "package", "installed")


class SecurityEvidenceError(ValueError):
    """An assessment failure with a diagnostic safe for hosted output."""


def check(condition, reason):
    if not condition:
        raise SecurityEvidenceError(reason)


def load(path):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, UnicodeError, ValueError):
        raise SecurityEvidenceError("Missing or malformed mandatory security report.") from None


def safe(value):
    check(isinstance(value, str) and SAFE.fullmatch(value), "Malformed report field.")
    return value


def exceptions(records, today):
    check(isinstance(records, list), "Invalid vulnerability exception policy.")
    approved = {}
    for item in records:
        check(isinstance(item, dict), "Invalid vulnerability exception.")
        key = tuple(safe(item.get(field)) for field in EXCEPTION_KEYS)
        check(key not in approved and all(isinstance(item.get(field), str) and item[field].strip()
                                          for field in ("owner", "reason", "approval")),
              "Duplicate or undocumented vulnerability exception.")
        expiry = date.fromisoformat(item["expires"])
        check(today <= expiry <= today + timedelta(days=90), "Expired or overlong vulnerability exception.")
        approved[key] = expiry.isoformat()
    return approved


def validate_database(metadata, now, max_age):
    def timestamp(name):
        value = datetime.fromisoformat(metadata[name].replace("Z", "+00:00"))
        check(value.utcoffset() is not None, "Database timestamp lacks timezone.")
        return value

    updated = timestamp("UpdatedAt")
    check(now - max_age <= updated <= now + timedelta(minutes=5) and timestamp("NextUpdate") >= now,
          "Vulnerability database is stale, expired or dated in the future.")
    return updated.isoformat()


def parse_report(data, target, expected, scopes=None, allow_empty_secret_results=False):
    check(isinstance(data, dict) and data.get("SchemaVersion") == 2 and
          isinstance(data.get("ArtifactName"), str) and bool(data["ArtifactName"]),
          "Malformed Trivy report header.")
    rows = data.get("Results", [] if allow_empty_secret_results else None)
    check(isinstance(rows, list), "Mandatory Trivy results are missing.")
    check(all(isinstance(row, dict) for row in rows), "Malformed Trivy result.")
    inventory = Counter()
    findings = []
    for row in rows:
        packages = row.get("Packages", [])
        check(isinstance(packages, list), "Malformed package inventory.")
        if packages:
            key = "os-pkgs" if row.get("Class") == "os-pkgs" else safe(row["Type"])
            inventory[key] += len(packages)
        dev = {pkg.get("ID"): pkg.get("Dev", False) for pkg in packages} if scopes == "bun" else {}
        vulnerabilities = row.get("Vulnerabilities", [])
        check(isinstance(vulnerabilities, list), "Malformed vulnerability list.")
        for vuln in vulnerabilities:
            check(isinstance(vuln, dict), "Malformed vulnerability record.")
            severity = safe(vuln["Severity"])
            check(severity in SEVERITIES, "Unsupported severity.")
            name = safe(vuln["PkgName"])
            version = safe(vuln["InstalledVersion"])
            scope = target
            if scopes == "bun":
                check(vuln.get("PkgID") in dev, "Bun finding lacks its package scope.")
                scope = "development" if dev[vuln["PkgID"]] else "runtime"
            source = vuln.get("SeveritySource") or vuln.get("DataSource", {}).get("ID") or "unknown"
            findings.append(dict(target=target, id=safe(vuln["VulnerabilityID"]), package=name,
                                 installed=version, fixed=safe(vuln.get("FixedVersion") or "unavailable"),
                                 severity=severity, source=safe(source), scope=scope))
    check(all(inventory[key] > 0 for key in expected), "Required analyzer inventory is empty.")
    return inventory, findings


def secret_evidence(data, scanned_paths):
    parse_report(data, "secrets", (), allow_empty_secret_results=True)
    findings = []
    for row in data.get("Results", []):
        entries = row.get("Secrets", [])
        check(isinstance(entries, list), "Malformed secret result.")
        if not entries:
            continue
        target = Path(row["Target"]).as_posix()
        check(target in scanned_paths, "Secret report refers to an unexpected path.")
        for secret in entries:
            line = secret["StartLine"]
            check(type(line) is int and line > 0, "Malformed secret location.")
            findings.append(dict(path=target, line=line, rule=safe(secret["RuleID"])))
    return findings


def execute(args, cwd=None, timeout=600, env=None):
    result = subprocess.run(args, cwd=cwd, timeout=timeout, env=env, text=True,
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    check(result.returncode == 0, f"Mandatory command {Path(args[0]).name} exit {result.returncode}.")
    return result.stdout


def maven_inventories(tree):
    scopes = {"maven-runtime": {}, "maven-test": {}}
    pending = list(tree["children"])
    while pending:
        item = pending.pop()
        pending.extend(item.get("children", []))
        if item["type"] != "jar":
            continue
        group, name, version = (item[key] for key in ("groupId", "artifactId", "version"))
        purl = f"pkg:maven/{quote(group, safe='')}/{quote(name, safe='')}@{quote(version, safe='')}"
        scope = "maven-test" if item["scope"] == "test" else "maven-runtime"
        scopes[scope][purl] = dict(type="library", group=group, name=name, version=version,
                                  purl=purl, **{"bom-ref": purl})
    scopes["maven-test"] = {key: pkg for key, pkg in scopes["maven-test"].items()
                            if key not in scopes["maven-runtime"]}
    return scopes


class Scan:
    def __init__(self, work, output, java=False):
        self.work = work
        self.output = output
        self.cache = Path(os.environ.get("CI_TRIVY_CACHE_DIR", work / "cache")).resolve()
        self.env = {key: os.environ[key] for key in ("PATH", "HOME", "DOCKER_HOST", "DOCKER_CONTEXT", "DOCKER_CONFIG")
                    if key in os.environ}
        self.config = work / "trivy.yaml"
        self.config.write_text("{}\n")
        self.ignore = work / "empty.trivyignore"
        self.ignore.touch()
        self.report = dict(scanner=f"Trivy {TRIVY_VERSION}",
                           revision=execute(["git", "rev-parse", "HEAD"], ROOT).strip(),
                           working_tree_changes=bool(execute(["git", "status", "--porcelain"], ROOT).strip()),
                           databases={}, scans=[], findings=[], secrets=[], complete=False)
        self.save()
        self.approved = exceptions(load(Path(__file__).with_name("vulnerability-exceptions.json")), datetime.now(UTC).date())
        check(f"Version: {TRIVY_VERSION}" in execute(["trivy", "--version"], env=self.env).splitlines(),
              "Unexpected Trivy version.")
        for directory, flag, version, age in [
            ("db", "--download-db-only", 2, timedelta(hours=36)),
            *([("java-db", "--download-java-db-only", 1, timedelta(days=3))] if java else []),
        ]:
            started = monotonic()
            self.trivy("image", flag, "--no-progress")
            meta = load(self.cache / directory / "metadata.json")
            check(meta["Version"] == version, "Unexpected scanner database schema.")
            updated = validate_database(meta, datetime.now(UTC), age)
            self.report["databases"][directory] = dict(updated_utc=updated, next_update_utc=meta["NextUpdate"],
                                                       elapsed_seconds=round(monotonic() - started, 2))
        self.save()

    def trivy(self, *args):
        return execute(["trivy", "--cache-dir", str(self.cache), "--config", str(self.config), *args], env=self.env)

    @staticmethod
    def evidence(path, began, source, artifact_type):
        raw = load(path)
        check(isinstance(raw, dict) and raw.get("Trivy") == {"Version": TRIVY_VERSION}
              and raw.get("ArtifactType") == artifact_type and raw.get("ArtifactName") == str(source),
              "Report scanner, type or artifact does not match the current scan.")
        created = datetime.fromisoformat(raw["CreatedAt"])
        check(began - timedelta(seconds=1) <= created <= datetime.now(UTC) + timedelta(seconds=5),
              "Report timestamp does not match the current scan.")
        return raw

    def scan(self, mode, target, source, expected, scopes=None, options=(), base=None):
        dest = self.work / f"{target}.json"
        started = monotonic()
        began = datetime.now(UTC)
        self.trivy(mode, "--ignorefile", str(self.ignore), "--no-progress", "--offline-scan",
                   "--skip-db-update", "--scanners", "vuln", "--list-all-pkgs", "--format", "json",
                   "--output", str(dest), *options, str(source))
        raw = self.evidence(dest, began, source, {"fs": "filesystem", "sbom": "cyclonedx",
                                                 "image": "container_image"}[mode])
        inventory, findings = parse_report(raw, target, expected, scopes)
        metadata = raw.get("Metadata", {})
        result = dict(target=target, inventory=dict(inventory), elapsed_seconds=round(monotonic() - started, 2))
        if mode == "image":
            if base:
                result["application_base"] = base
            result["image_id"] = safe(metadata["ImageID"])
            result["repository_digests"] = [safe(digest) for digest in metadata.get("RepoDigests", [])]
            config = metadata["ImageConfig"]
            result["platform"] = safe(config["os"] + "/" + config["architecture"])
            check(result["platform"] == options[options.index("--platform") + 1],
                  "Scan evidence is for the wrong platform.")
            os_info = metadata.get("OS")
            if target != "prometheus" or os_info:
                check(isinstance(os_info, dict), "Missing image operating system evidence.")
                result["os"] = safe(os_info["Family"] + " " + os_info["Name"])
                result["end_of_life"] = os_info.get("EOSL", False)
            else:
                result["os"] = "not identified; Go binary inventory required"
                result["end_of_life"] = False
        for item in findings:
            key = tuple(item[field] for field in EXCEPTION_KEYS)
            item["disposition"] = ("approved-until-" + self.approved[key] if key in self.approved else
                                   "blocked" if item["severity"] in BLOCK else "review")
        self.report["scans"].append(result)
        self.report["findings"].extend(findings)
        self.save()

    def save(self):
        self.output.write_text(json.dumps(self.report, indent=2, ensure_ascii=True) + "\n")

    def finish(self, required):
        check(Counter(scan["target"] for scan in self.report["scans"]) == Counter(required),
              "Missing mandatory assessment coverage.")
        self.report["complete"] = True
        blocked = sum(item["disposition"] == "blocked" for item in self.report["findings"])
        self.report["policy_passed"] = (not blocked and not self.report["secrets"] and
                                        not any(row.get("end_of_life") for row in self.report["scans"]))
        self.save()
        print(f"Security evidence: {len(required)} scans; {blocked} blocking advisories; "
              f"{len(self.report['secrets'])} credential findings.")
        return self.report["policy_passed"]


def repository_scan(scan):
    maven_env = {key: os.environ[key] for key in ("PATH", "HOME", "JAVA_HOME") if key in os.environ}
    tree = scan.work / "maven.json"
    repository = os.environ.get("CI_MAVEN_REPOSITORY")
    settings = scan.work / "settings.xml"
    settings.write_text("<settings/>\n")
    execute(["./mvnw", "-B", "-ntp", "-s", str(settings), *([f"-Dmaven.repo.local={repository}"] if repository else []),
             "org.apache.maven.plugins:maven-dependency-plugin:3.10.0:tree",
             "-DoutputType=json", f"-DoutputFile={tree}"], API, env=maven_env)
    for target, components in maven_inventories(load(tree)).items():
        sbom = scan.work / f"{target}.cdx.json"
        sbom.write_text(json.dumps(dict(bomFormat="CycloneDX", specVersion="1.5", version=1,
                                        components=list(components.values()))))
        scan.scan("sbom", target, sbom, ("jar",))
    scan.scan("fs", "frontend", ROOT / "finwallet-frontend/bun.lock", ("bun",),
              scopes="bun", options=("--include-dev-deps",))
    scan.scan("fs", "browser-test", API / "scripts/ci/browser/bun.lock", ("bun",),
              options=("--include-dev-deps",))

    started = monotonic()
    snapshot = scan.work / "checkout"
    paths = set()
    for name in execute(["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"], ROOT).split("\0"):
        source = ROOT / name
        if not name or source.is_symlink() or not source.is_file() or not source.resolve().is_relative_to(ROOT):
            continue
        target = snapshot / name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, target)
        paths.add(name)
    check(bool(paths), "Empty checkout secret scan.")
    report = scan.work / "secrets.json"
    began = datetime.now(UTC)
    scan.trivy("fs", "--ignorefile", str(scan.ignore), "--scanners", "secret", "--format", "json",
               "--output", str(report), str(snapshot))
    scan.report["secrets"] = secret_evidence(scan.evidence(report, began, snapshot, "filesystem"), paths)
    scan.report["scans"].append(dict(target="secrets", files=len(paths),
                                     elapsed_seconds=round(monotonic() - started, 2)))
    return scan.finish(("maven-runtime", "maven-test", "frontend", "browser-test", "secrets"))


def assess_images(tags, service_images, platform, evidence):
    def run(scan):
        check(set(tags) == {"backend", "gateway", "migrator"} and
              set(service_images) == {"postgres", "redis", "prometheus", "grafana"},
              "Missing or unexpected mandatory image target.")
        images = {**tags, **service_images}
        base = re.search(r"^FROM (\S+@sha256:[0-9a-f]{64}) AS application$", (API / "Dockerfile").read_text(),
                         re.MULTILINE)
        check(base is not None, "Expected a digest-pinned application base.")
        for target, tag in images.items():
            application = target in tags
            inventory = ("os-pkgs", "jar") if application else {
                "prometheus": ("gobinary",), "grafana": ("os-pkgs", "gobinary"),
            }.get(target, ("os-pkgs",))
            scan.scan("image", target, tag, inventory,
                      options=("--skip-java-db-update", "--image-src", "docker" if application else "remote",
                               "--platform", platform), base=base[1] if application else None)
        return scan.finish(tuple(images))

    return assess(run, evidence, java=True)


def assess(run, evidence, java=False):
    evidence.mkdir(parents=True, exist_ok=True)
    output = evidence / "security-report.json"
    output.unlink(missing_ok=True)
    try:
        with tempfile.TemporaryDirectory(prefix="finwallet-security-") as scratch:
            return run(Scan(Path(scratch), output, java=java))
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError) as error:
        detail = str(error) if isinstance(error, SecurityEvidenceError) else type(error).__name__
        print(f"Security assessment incomplete. {detail}", flush=True)
        return False


if __name__ == "__main__":
    raise SystemExit(0 if assess(repository_scan, Path(os.environ["CI_DIAGNOSTICS_DIR"])) else 1)
