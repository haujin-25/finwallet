"""Build and verify supported FinWallet images without starting Compose services."""

import argparse
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from uuid import uuid4
from zipfile import BadZipFile, ZipFile

ROOT = Path(__file__).resolve().parents[2]
JAR = "/app/finwallet.jar"
MARKER = b"FINWALLET_CI_SYNTHETIC_EXCLUDED_FILE"
ENTRYPOINTS = {
    "backend": ["java", "-jar", JAR],
    "gateway": ["java", "-Dloader.main=finwallet_gateway.GatewayApplication", "-cp",
                JAR, "org.springframework.boot.loader.launch.PropertiesLauncher"],
    "migrator": ["/bin/sh", "/app/migrate.sh"],
}
APP_FILES = {
    "backend": {"finwallet.jar"},
    "gateway": {"finwallet.jar"},
    "migrator": {"finwallet.jar", "migrate.sh", "grant-runtime-privileges.sql",
                 "grant-gateway-runtime.sql"},
}
CANARIES = (
    ".env", ".git/config", ".mvn/settings.xml", "src/main/resources/.env.local",
    "src/main/resources/private.p12", "src/main/resources/private.key",
    "target/stale.jar", "target/surefire-reports/report.xml", "node_modules/stale",
    "startup.log", "dump.sql", "src/test/resources/test-fixture.txt",
    "docker/private-config", "scripts/stale-output",
)


def docker(*args, timeout=60, **kwargs):
    return subprocess.run(["docker", *args], check=True, timeout=timeout,
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT, **kwargs).stdout


def require(condition, message):
    if not condition:
        raise ValueError(message)


def validate_compose(scratch):
    names = (
        "JWT_SECRET", "GATEWAY_API_SECRET", "GATEWAY_WEBHOOK_SECRET",
        "BACKEND_POSTGRES_PASSWORD", "BACKEND_MIGRATION_PASSWORD",
        "BACKEND_RUNTIME_PASSWORD", "BACKEND_TLS_PASSWORD",
        "GATEWAY_POSTGRES_PASSWORD", "GATEWAY_MIGRATION_PASSWORD",
        "GATEWAY_RUNTIME_PASSWORD", "GATEWAY_TLS_PASSWORD",
    )
    env_file = scratch / "compose.env"
    env_file.write_text("".join(f"{name}=synthetic-ci-{index:02d}\n" for index, name in enumerate(names)))
    allowed = {"PATH", "HOME", "DOCKER_CONFIG", "DOCKER_HOST", "DOCKER_CONTEXT"}
    env = {key: val for key, val in os.environ.items() if key in allowed}
    compose = ["compose", "--env-file", str(env_file), "--project-directory", str(ROOT)]
    variants = (("compose.yml",), ("compose.redis.yml",), ("compose.mailpit.yml",),
                ("compose.yml", "compose.mailpit.yml"))
    for variant in variants:
        flags = [item for name in variant for item in ("-f", str(ROOT / name))]
        docker(*compose, *flags, "config", "--quiet", env=env)
    model = json.loads(docker(*compose, "config", "--format", "json", env=env))["services"]
    for name, target in (("backend", "backend"), ("gateway", "gateway"),
                         ("backend-migrate", "migrator"), ("gateway-migrate", "migrator")):
        service = model[name]
        build = service["build"]
        require(Path(build["context"]).resolve() == ROOT and build["target"] == target
                and build.get("dockerfile", "Dockerfile") == "Dockerfile"
                and not any(build.get(option) for option in ("args", "secrets", "privileged", "ssh")),
                f"Unexpected Compose build inputs for {name}.")
    for name, migration, db_user, flyway_key in (
        ("backend", "backend-migrate", "finwallet_runtime", "SPRING_FLYWAY_ENABLED"),
        ("gateway", "gateway-migrate", "gateway_runtime", "GATEWAY_FLYWAY_ENABLED"),
    ):
        service = model[name]
        user_key = "SPRING_DATASOURCE_USERNAME" if name == "backend" else "GATEWAY_DB_USER"
        migrator = model[migration]
        require(service["environment"][user_key] == db_user
                and service["environment"][flyway_key] == "false"
                and service["depends_on"][migration]["condition"] == "service_completed_successfully"
                and migrator["command"] == [name]
                and migrator["environment"]["RUNTIME_USER"] == db_user
                and migrator["environment"]["MIGRATION_USER"] != db_user,
                f"Unexpected migration/runtime configuration for {name}.")

    require(model["backend-db"]["image"] == model["gateway-db"]["image"],
            "Expected matching PostgreSQL image references.")
    return {"postgres": model["backend-db"]["image"], "redis": model["redis"]["image"]}


def stage_context(scratch, platform):
    context = scratch / "context"
    for relative in ("Dockerfile", ".dockerignore", "pom.xml", "mvnw",
                     ".mvn/wrapper/maven-wrapper.properties", "docker/migrate.sh",
                     "docker/grant-gateway-runtime.sql", "scripts/grant-runtime-privileges.sql"):
        path = context / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(ROOT / relative, path)
    shutil.copytree(ROOT / "src/main", context / "src/main")
    for relative in CANARIES:
        path = context / relative
        require(not path.exists(), "A context canary would overwrite an existing source file.")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(MARKER)
    output = scratch / "filtered-context"
    docker("buildx", "build", "--platform", platform, "--file", "-", "--output", f"type=local,dest={output}",
           str(context), input=b"FROM scratch\nCOPY . /\n", timeout=120)
    require((output / "pom.xml").is_file() and (output / "src/main").is_dir(),
            "Required source files are missing from the filtered build context.")
    included = [path for path in CANARIES if (output / path).exists()]
    require(not included, "Excluded synthetic paths reached the build context: " + ", ".join(included))
    return context


def verify_image(tag, target, platform):
    image, = json.loads(docker("image", "inspect", tag))
    config = image["Config"]
    require(f"{image['Os']}/{image['Architecture']}" == platform, f"Wrong platform for {target}.")
    require(config["Entrypoint"] == ENTRYPOINTS[target] and not config.get("Cmd")
            and config["User"] == "10001:10001" and config["WorkingDir"] == "/app",
            f"Unexpected entrypoint, command, user or working directory for {target}.")
    require(not config.get("Volumes") and not config.get("ExposedPorts")
            and not config.get("Healthcheck"), f"Unexpected image runtime declarations for {target}.")
    require(all(not re.search(r"PASSWORD|SECRET|TOKEN|CREDENTIAL|SPRING_|GATEWAY_", entry.split("=", 1)[0])
                and MARKER not in entry.encode() for entry in config["Env"]),
            f"Unexpected embedded application configuration for {target}.")

    run = ["run", "--rm", "--platform", platform, "--network", "none", "--read-only",
           "--cap-drop", "ALL", "--security-opt", "no-new-privileges"]
    probe = """
        set -eu
        test "$(id -u):$(id -g)" = 10001:10001
        test ! -w /app
        if command -v mvn || command -v javac; then exit 1; fi
        command -v curl >/dev/null
        ls -A /app
    """
    files = set(docker(*run, "--entrypoint", "/bin/sh", tag, "-ec", probe).decode().splitlines())
    require(files == APP_FILES[target], f"Unexpected packaged /app files for {target}.")
    version = docker(*run, "--entrypoint", "java", tag, "-version").decode()
    match = re.search(r'version "(21(?:\.\d+)+)"', version)
    require(match, f"Unexpected Java runtime for {target}.")
    if target == "migrator":
        docker(*run, "--entrypoint", "psql", tag, "--version")
        docker(*run, "--entrypoint", "/bin/sh", tag, "-n", "/app/migrate.sh")

    if target in {"gateway", "migrator"}:
        try:
            docker(*run, tag, *(["invalid-target"] if target == "migrator" else []))
        except subprocess.CalledProcessError as error:
            rejected = (error.returncode == 2 if target == "migrator" else
                        b"GATEWAY_API_SECRET must be configured" in error.output)
            require(rejected, f"Unexpected unconfigured {target} entrypoint failure.")
        else:
            raise ValueError(f"Unconfigured {target} entrypoint unexpectedly succeeded.")

    artifact = docker(*run, "--entrypoint", "cat", tag, JAR)
    with ZipFile(io.BytesIO(artifact)) as jar:
        manifest = jar.read("META-INF/MANIFEST.MF")
        require(b"Start-Class: finwallet_api.FinwalletApiApplication" in manifest
                and b"Main-Class: org.springframework.boot.loader.launch.JarLauncher" in manifest,
                f"Incorrect Spring Boot artifact in {target}.")
        paths = set(jar.namelist())
        for path in (
            "finwallet_api/FinwalletApiApplication.class", "finwallet_gateway/GatewayApplication.class",
            "finwallet_gateway/DatabaseMigration.class", "application.properties",
        ):
            require(f"BOOT-INF/classes/{path}" in paths, f"Required packaged resource missing in {target}.")
        for location in ("db/migration/", "gateway/db/migration/"):
            require(any(path.startswith("BOOT-INF/classes/" + location) and path.endswith(".sql") for path in paths),
                    f"Required migration history missing in {target}.")
        require(not any(f"BOOT-INF/classes/{path.removeprefix('src/main/resources/')}" in paths
                        for path in CANARIES) and MARKER not in artifact,
                f"Excluded fixture reached {target} artifact.")
    return match[1], image["Size"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--platform", choices=("linux/amd64", "linux/arm64"), default="linux/amd64")
    parser.add_argument("--security", action="store_true", help="Require vulnerability assessment of the built images.")
    args = parser.parse_args()
    evidence = Path(os.environ["CI_DIAGNOSTICS_DIR"])
    evidence.mkdir(parents=True, exist_ok=True)
    summary = evidence / "summary.txt"
    summary.write_text("")

    def record(message):
        print(message, flush=True)
        with summary.open("a") as handle:
            handle.write(message + "\n")

    tags = []
    stage = "Compose configuration"
    try:
        with tempfile.TemporaryDirectory(prefix="finwallet-build-") as temp:
            scratch = Path(temp)
            service_images = validate_compose(scratch)
            record("Compose base, Redis, Mailpit and base-plus-Mailpit validated.")
            stage = "filtered Docker context"
            context = stage_context(scratch, args.platform)
            record("Filtered build context excluded every synthetic fixture.")
            run_id = uuid4().hex
            for target in ENTRYPOINTS:
                tag = f"finwallet-ci-{run_id}:{target}"
                tags.append(tag)
                stage = f"{target} image build"
                docker("buildx", "build", "--platform", args.platform, "--target", target,
                       "--load", "--tag", tag, str(context), timeout=1200)
                stage = f"{target} image verification"
                version, size = verify_image(tag, target, args.platform)
                record(f"{target}: {args.platform}, Java {version}, UID:GID 10001:10001, {size} bytes; verified.")
            if args.security:
                from security_scan import assess_images

                stage = "mandatory image vulnerability assessment"
                require(assess_images(dict(zip(ENTRYPOINTS, tags, strict=True)), service_images, args.platform,
                                      evidence),
                        "Image security evidence is incomplete or violates policy.")
    except (subprocess.SubprocessError, OSError, ValueError, KeyError, BadZipFile) as error:
        detail = f"exit {error.returncode}" if isinstance(error, subprocess.CalledProcessError) else type(error).__name__
        if isinstance(error, ValueError) and not isinstance(error, (UnicodeError, json.JSONDecodeError)):
            detail = str(error)
        record(f"Failed stage: {stage} ({detail}).")
        if (isinstance(error, subprocess.SubprocessError) and getattr(error, "output", None)
                and os.environ.get("CI_KEEP_LOCAL_LOGS") == "1" and os.environ.get("GITHUB_ACTIONS") != "true"):
            with tempfile.NamedTemporaryFile(prefix="finwallet-docker-", suffix=".log", delete=False) as log:
                log.write(error.output)
                print(f"Private diagnostic log: {log.name}")
        return 1
    finally:
        for tag in tags:
            subprocess.run(["docker", "image", "rm", tag], check=False,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
