"""Laboratorio autorizado de identidad: ejecuta SQL solo mediante Docker exec verificado.

No tiene ruta de conexión a bases del host ni utiliza secretos del repositorio.
"""
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[3]
LAB = ROOT / "database/validation/identity"
ENV = os.environ.copy()
AUTHORIZED_BRANCHES = {
    "feature/daniel-identity-users": "pr22",
    "feature/identity-app-integration": "pr24",
    "feature/purchases-app-integration": "purchases",
    "feature/smart-reminders-security": "collections",
    "feature/jesus-customers-crud": "pr29-customers",
    "feature/jesus-db-deployment": "pr30-deployment",
    "feature/commercial-transformation": "pr31-commercial",
    "feature/commercial-reports": "pr33-reports",
    "feature/sale-actor-persistence": "pr45-sale-actor",
    "feature/commercial-sales-integration-acceptance": "pr46-sales-acceptance",
    "feature/ui-individual-debts": "pr36-portfolio",
    "feature/jesus-general-obligations": "pr37-obligations",
    "feature/jesus-commercial-startup": "pr39-startup",
    "feature/jesus-consistent-account-statement": "pr40-account-statement",
    "feature/jesus-account-statement-line-items": "pr41-line-items",
    "feature/financial-acceptance-baseline": "financial-acceptance",
}
STATEMENT_PRS = {"pr40-account-statement": 40, "pr41-line-items": 41}
event = ENV.get("GITHUB_EVENT_NAME")
branch = ENV.get("GITHUB_HEAD_REF") if event == "pull_request" else ENV.get("GITHUB_REF_NAME")
expected_authorization = AUTHORIZED_BRANCHES.get(branch)
if (event not in {"pull_request", "push", "workflow_dispatch"}
        or ENV.get("GITHUB_ACTIONS") != "true"
        or ENV.get("GITHUB_REPOSITORY") != "carloscamelo2008-lang/la-exclusiva-p3"
        or not expected_authorization
        or ENV.get("IDENTITY_LAB_AUTHORIZED") != expected_authorization):
    raise SystemExit("Solo el job efímero expresamente autorizado puede ejecutar este laboratorio.")
if event == "pull_request":
    event_file = Path(ENV["GITHUB_EVENT_PATH"])
    payload = json.loads(event_file.read_text(encoding="utf-8"))
    head = payload["pull_request"]["head"]
    if (head["repo"]["full_name"] != ENV["GITHUB_REPOSITORY"]
            or head["ref"] != branch or head["sha"] != ENV["LAB_SOURCE_HEAD"]
            or (expected_authorization == "pr29-customers" and payload["number"] != 29)
            or (expected_authorization == "pr30-deployment" and payload["number"] != 30)
            or (expected_authorization == "pr31-commercial" and payload["number"] != 31)
            or (expected_authorization == "pr33-reports" and payload["number"] != 33)
            or (expected_authorization == "pr37-obligations" and payload["number"] != 37)
            or (expected_authorization in STATEMENT_PRS and (payload["number"] != STATEMENT_PRS[expected_authorization]
                or payload["pull_request"]["base"]["ref"] != "develop"
                or payload["pull_request"]["base"]["repo"]["full_name"] != ENV["GITHUB_REPOSITORY"]))
            or (expected_authorization == "pr39-startup" and (payload["number"] != 39
                or payload["pull_request"]["base"]["ref"] != "develop"
                or payload["pull_request"]["base"]["repo"]["full_name"] != ENV["GITHUB_REPOSITORY"]))
            or (expected_authorization == "financial-acceptance" and (
                payload["pull_request"]["state"] != "open"
                or payload["pull_request"]["base"]["ref"] != "develop"
                or payload["pull_request"]["base"]["repo"]["full_name"] != ENV["GITHUB_REPOSITORY"]
                or payload["pull_request"]["head"]["repo"]["fork"] is not False))):
        raise SystemExit("La referencia de origen debe ser el HEAD actual de un PR del mismo repositorio.")
if expected_authorization == "pr45-sale-actor":
    if event != "pull_request":
        raise SystemExit("H1 requiere un pull request de la rama autorizada.")
    pr = payload["pull_request"]
    source_head = ENV.get("LAB_SOURCE_HEAD", "")
    if (payload.get("number") != 45 or pr.get("number") != 45
            or pr.get("state") != "open" or pr["base"]["ref"] != "develop"
            or pr["base"]["repo"]["full_name"] != ENV["GITHUB_REPOSITORY"]
            or head["repo"].get("fork") is not False
            or not re.fullmatch(r"[0-9a-f]{40}", source_head)
            or ENV.get("GITHUB_REF") != "refs/pull/45/merge"
            or any(ENV.get(key) for key in ("LAEXCLUSIVA_DB_URL", "LAEXCLUSIVA_TEST_DB_URL",
                                            "LAEXCLUSIVA_DB_USER", "LAEXCLUSIVA_DB_PASSWORD"))):
        raise SystemExit("H1 requiere el PR abierto del repositorio y credenciales del laboratorio.")
    checked_out = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if checked_out != source_head:
        raise SystemExit("El checkout no coincide con el HEAD del PR de H1.")
    ENV.update(LAB_PR_NUMBER="45", LAB_VERIFIED_HEAD=checked_out,
               LAB_EVENT=event, LAB_REPOSITORY=ENV["GITHUB_REPOSITORY"])
if expected_authorization == "pr46-sales-acceptance":
    pr = payload.get("pull_request", {}) if event == "pull_request" else {}
    source_head = ENV.get("LAB_SOURCE_HEAD", "")
    head_repository = pr.get("head", {}).get("repo") or {}
    base_repository = pr.get("base", {}).get("repo") or {}
    external_database_environment = (
        "LAEXCLUSIVA_DB_URL", "LAEXCLUSIVA_TEST_DB_URL", "LAEXCLUSIVA_DB_USER",
        "LAEXCLUSIVA_DB_PASSWORD", "LAEXCLUSIVA_LAB_SECRET_FILE", "PGHOST", "PGPORT",
        "PGDATABASE", "PGUSER", "PGPASSWORD", "PGSERVICE", "PGSERVICEFILE", "PGPASSFILE",
    )
    if (event != "pull_request"
            or payload.get("number") != 46 or pr.get("number") != 46 or pr.get("state") != "open"
            or ENV.get("GITHUB_REPOSITORY") != "carloscamelo2008-lang/la-exclusiva-p3"
            or branch != "feature/commercial-sales-integration-acceptance"
            or pr.get("head", {}).get("ref") != branch
            or head_repository.get("full_name") != ENV["GITHUB_REPOSITORY"]
            or head_repository.get("fork") is not False
            or pr.get("base", {}).get("ref") != "develop"
            or base_repository.get("full_name") != ENV["GITHUB_REPOSITORY"]
            or ENV.get("GITHUB_BASE_REF") != "develop"
            or ENV.get("GITHUB_HEAD_REF") != "feature/commercial-sales-integration-acceptance"
            or ENV.get("GITHUB_REF") != "refs/pull/46/merge"
            or ENV.get("LAB_SCENARIO") != "sales-acceptance"
            or not re.fullmatch(r"[0-9a-f]{40}", source_head)
            or head.get("sha") != source_head
            or any(ENV.get(key) for key in external_database_environment)):
        raise SystemExit("El laboratorio de ventas requiere exactamente el PR 46, su HEAD y PostgreSQL efímero.")
    checked_out = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if checked_out != source_head:
        raise SystemExit("El checkout no coincide con el HEAD actual autorizado del PR 46.")
    ENV.update(LAB_PR_NUMBER="46", LAB_VERIFIED_HEAD=checked_out,
               LAB_EVENT=event, LAB_REPOSITORY=ENV["GITHUB_REPOSITORY"],
               LAB_GITHUB_REF=ENV["GITHUB_REF"])
if ENV.get("DOCKER_HOST") or ENV.get("DOCKER_CONTEXT"):
    raise SystemExit("No se permiten endpoints Docker alternativos.")
if expected_authorization == "pr46-sales-acceptance":
    context = subprocess.check_output(["docker", "context", "show"], cwd=ROOT, text=True).strip()
    endpoint = json.loads(subprocess.check_output(
        ["docker", "context", "inspect", "default"], cwd=ROOT, text=True))[0]["Endpoints"]["docker"]["Host"]
    if context != "default" or endpoint != "unix:///var/run/docker.sock":
        raise SystemExit("El laboratorio del PR 46 requiere el Docker local del runner.")
if expected_authorization == "pr36-portfolio":
    source_head = ENV.get("LAB_SOURCE_HEAD", "")
    pr = payload.get("pull_request", {}) if event == "pull_request" else {}
    if (event != "pull_request" or not re.fullmatch(r"[0-9a-f]{40}", source_head)
            or payload.get("number") != 36 or pr.get("number") != 36
            or pr.get("state") != "open"
            or ENV.get("GITHUB_REF") != "refs/pull/36/merge"
            or pr.get("base", {}).get("ref") != "develop"
            or pr.get("base", {}).get("repo", {}).get("full_name") != ENV["GITHUB_REPOSITORY"]
            or pr.get("head", {}).get("repo", {}).get("fork") is not False):
        raise SystemExit("El laboratorio requiere el PR 36 abierto y sus referencias exactas.")
    if any(ENV.get(key) for key in ("LAEXCLUSIVA_DB_URL", "LAEXCLUSIVA_TEST_DB_URL",
                                   "LAEXCLUSIVA_DB_USER", "LAEXCLUSIVA_DB_PASSWORD",
                                   "LAEXCLUSIVA_LAB_SECRET_FILE", "PGHOST", "PGPORT", "PGDATABASE",
                                   "PGUSER", "PGPASSWORD", "PGSERVICE", "PGSERVICEFILE", "PGPASSFILE")):
        raise SystemExit("No se admiten destinos ni credenciales externos en el laboratorio del PR 36.")
    checked_out = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if checked_out != source_head:
        raise SystemExit("El checkout no coincide con el HEAD autorizado del PR 36.")
    context = subprocess.check_output(["docker", "context", "show"], cwd=ROOT, text=True).strip()
    endpoint = json.loads(subprocess.check_output(
        ["docker", "context", "inspect", "default"], cwd=ROOT, text=True))[0]["Endpoints"]["docker"]["Host"]
    if context != "default" or endpoint != "unix:///var/run/docker.sock":
        raise SystemExit("El laboratorio requiere el Docker local del runner.")
    ENV.update(LAB_PR_NUMBER="36", LAB_VERIFIED_HEAD=checked_out,
               LAB_EVENT=event, LAB_REPOSITORY=ENV["GITHUB_REPOSITORY"])
if expected_authorization == "pr39-startup" or expected_authorization in STATEMENT_PRS:
    pr_number = str(STATEMENT_PRS.get(expected_authorization, 39))
    if expected_authorization in STATEMENT_PRS and (event != "pull_request" or ENV.get("LAEXCLUSIVA_DB_URL")
                              or ENV.get("LAEXCLUSIVA_DB_PASSWORD")):
        raise SystemExit(f"El laboratorio del PR {pr_number} requiere un evento pull_request y credenciales efímeras.")
    source_head = ENV.get("LAB_SOURCE_HEAD", "")
    if (event not in {"pull_request", "workflow_dispatch"}
            or not re.fullmatch(r"[0-9a-f]{40}", source_head)
            or (event == "workflow_dispatch" and (
                ENV.get("GITHUB_REF") != "refs/heads/feature/jesus-commercial-startup"
                or ENV.get("GITHUB_SHA") != source_head
                or ENV.get("LAB_PR39_DISPATCH_HEAD") != source_head))):
        raise SystemExit(f"El laboratorio requiere el HEAD autorizado del PR {pr_number}.")
    checked_out = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if checked_out != source_head:
        raise SystemExit(f"El checkout no coincide con el HEAD autorizado del PR {pr_number}.")
    context = subprocess.check_output(["docker", "context", "show"], cwd=ROOT, text=True).strip()
    endpoint = json.loads(subprocess.check_output(
        ["docker", "context", "inspect", "default"], cwd=ROOT, text=True))[0]["Endpoints"]["docker"]["Host"]
    if context != "default" or endpoint != "unix:///var/run/docker.sock":
        raise SystemExit("El laboratorio requiere el Docker local del runner.")
    ENV.update(LAB_PR_NUMBER=pr_number, LAB_VERIFIED_HEAD=checked_out,
               LAB_EVENT=event, LAB_REPOSITORY=ENV["GITHUB_REPOSITORY"])
if expected_authorization == "financial-acceptance":
    source_head = ENV.get("LAB_SOURCE_HEAD", "")
    if (event != "pull_request" or ENV.get("LAB_SCENARIO") != "financial"
            or not re.fullmatch(r"[0-9a-f]{40}", source_head)
            or any(ENV.get(key) for key in ("LAEXCLUSIVA_DB_URL", "LAEXCLUSIVA_TEST_DB_URL",
                                           "LAEXCLUSIVA_DB_USER", "LAEXCLUSIVA_DB_PASSWORD",
                                           "LAEXCLUSIVA_LAB_SECRET_FILE", "PGHOST", "PGPORT", "PGDATABASE",
                                           "PGUSER", "PGPASSWORD", "PGSERVICE", "PGSERVICEFILE", "PGPASSFILE"))):
        raise SystemExit("El laboratorio financiero requiere exclusivamente el PR y PostgreSQL efímero.")
    checked_out = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if checked_out != source_head:
        raise SystemExit("El checkout no coincide con el HEAD autorizado del PR financiero.")
    context = subprocess.check_output(["docker", "context", "show"], cwd=ROOT, text=True).strip()
    endpoint = json.loads(subprocess.check_output(
        ["docker", "context", "inspect", "default"], cwd=ROOT, text=True))[0]["Endpoints"]["docker"]["Host"]
    if context != "default" or endpoint != "unix:///var/run/docker.sock":
        raise SystemExit("El laboratorio financiero requiere el Docker local del runner.")
    ENV.update(LAB_PR_NUMBER=str(payload["number"]), LAB_VERIFIED_HEAD=checked_out,
               LAB_EVENT=event, LAB_REPOSITORY=ENV["GITHUB_REPOSITORY"])
BASE = Path(ENV["LAB_ROOT"]).resolve()
if not BASE.is_relative_to(Path(ENV["RUNNER_TEMP"]).resolve()):
    raise SystemExit("LAB_ROOT debe estar dentro del temporal del runner.")
PROJECT = "identity-pg-" + ENV["GITHUB_RUN_ID"] + "-" + ENV["GITHUB_RUN_ATTEMPT"]
if not re.fullmatch(r"identity-pg-\d+-\d+", PROJECT):
    raise SystemExit("Proyecto Docker inválido.")
EVIDENCE = BASE / "evidence"
EVIDENCE.mkdir(parents=True, exist_ok=True)
PASSWORD = BASE / "password"
ENV.update(LAEXCLUSIVA_LAB_SECRET_FILE=str(PASSWORD), LAEXCLUSIVA_MAVEN_REPOSITORY=str(BASE / "m2/repository"), LAB_EVIDENCE=str(EVIDENCE))
COMPOSE = ["docker", "compose", "-p", PROJECT, "-f", str(LAB / "compose.yaml"), "-f", str(LAB / "compose.ci.yaml")]
secret = ""
verified = None
report = {"source_head": ENV["LAB_SOURCE_HEAD"], "cycles": [], "migrations": {}, "completed": False}


def clean_text(value):
    if secret:
        value = value.replace(secret, "[secret-redacted]")
    return re.sub(r"(?:\$pbkdf2-sha256\$|SCRAM-SHA-256\$)[^\s<>\"']+", "[hash-redacted]", value)


def run(args, check=True, timeout=600):
    result = subprocess.run(args, cwd=ROOT, env=ENV, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout)
    result.stdout = clean_text(result.stdout)
    if check and result.returncode:
        print(result.stdout, flush=True)
        raise RuntimeError("Comando del laboratorio falló: " + args[0] + "; código " + str(result.returncode))
    return result


def compose(*args, **kwargs):
    return run(COMPOSE + list(args), **kwargs)


def save(name, value):
    (EVIDENCE / name).write_text(clean_text(value), encoding="utf-8")


def cleanup():
    global verified
    ids = run(["docker", "ps", "-aq", "--filter", "label=com.docker.compose.project=" + PROJECT]).stdout.split()
    for container in ids:
        info = json.loads(run(["docker", "inspect", container]).stdout)[0]
        labels = info["Config"]["Labels"]
        assert labels.get("com.docker.compose.project") == PROJECT
        assert labels.get("com.docker.compose.service") in ("postgres", "java")
        run(["docker", "rm", "--force", container])
    networks = run(["docker", "network", "ls", "-q", "--filter", "label=com.docker.compose.project=" + PROJECT]).stdout.split()
    for network in networks:
        info = json.loads(run(["docker", "network", "inspect", network]).stdout)[0]
        assert info["Internal"] and info["Labels"].get("com.docker.compose.project") == PROJECT
        run(["docker", "network", "rm", network])
    assert not run(["docker", "ps", "-aq", "--filter", "label=com.docker.compose.project=" + PROJECT]).stdout.strip()
    volumes = run(["docker", "volume", "ls", "-q", "--filter", "label=com.docker.compose.project=" + PROJECT]).stdout.split()
    expected_volume = PROJECT + "_postgres-data"
    if expected_authorization == "financial-acceptance":
        assert all(volume == expected_volume for volume in volumes), volumes
        for volume in volumes:
            info = json.loads(run(["docker", "volume", "inspect", volume]).stdout)[0]
            labels = info["Labels"] or {}
            assert info["Name"] == expected_volume and info["Driver"] == "local"
            assert labels.get("com.docker.compose.project") == PROJECT
            assert labels.get("com.laexclusiva.purpose") == "financial-disposable-validation"
            run(["docker", "volume", "rm", volume])
        assert not run(["docker", "volume", "ls", "-q", "--filter", "label=com.docker.compose.project=" + PROJECT]).stdout.strip()
    else:
        assert not volumes, volumes
    verified = None


def inspect_container(container, java=False):
    info = json.loads(run(["docker", "inspect", container]).stdout)[0]
    host = info["HostConfig"]
    assert not host.get("PortBindings") and not any((info["NetworkSettings"].get("Ports") or {}).values())
    assert host["NetworkMode"] != "host" and not host["Privileged"]
    volumes = [mount for mount in info["Mounts"] if mount["Type"] == "volume"]
    if java or expected_authorization != "financial-acceptance":
        assert not volumes
    else:
        assert len(volumes) == 1
        data_volume = volumes[0]
        expected_volume = PROJECT + "_postgres-data"
        assert data_volume["Name"] == expected_volume
        assert data_volume["Destination"] == "/var/lib/postgresql/data" and data_volume["RW"]
        volume_info = json.loads(run(["docker", "volume", "inspect", expected_volume]).stdout)[0]
        labels = volume_info["Labels"] or {}
        assert volume_info["Driver"] == "local"
        assert labels.get("com.docker.compose.project") == PROJECT
        assert labels.get("com.laexclusiva.purpose") == "financial-disposable-validation"
    assert all(not mount["RW"] or (java and mount["Destination"] == "/evidence")
               for mount in info["Mounts"] if mount["Type"] == "bind")
    assert "/workspace" in host["Tmpfs"] if java else "/var/lib/postgresql" in host["Tmpfs"]
    if java:
        assert host["NetworkMode"] == "container:" + verified
    else:
        networks = info["NetworkSettings"]["Networks"]
        assert len(networks) == 1
        for network in networks.values():
            assert json.loads(run(["docker", "network", "inspect", network["NetworkID"]]).stdout)[0]["Internal"]
    return {"container": container, "image_id": info["Image"], "ports": host["PortBindings"],
            "mounts": [{"type": m["Type"], "target": m["Destination"], "rw": m["RW"]} for m in info["Mounts"]],
            "network_mode": host["NetworkMode"], "tmpfs": host["Tmpfs"]}


def start(cycle):
    global verified
    config = json.loads(compose("config", "--format", "json").stdout)
    pg = config["services"]["postgres"]
    assert not pg.get("ports")
    for volume in pg["volumes"]:
        if volume["type"] == "bind":
            assert volume["read_only"]
        else:
            assert (expected_authorization == "financial-acceptance"
                    and volume["type"] == "volume" and volume["source"] == "postgres-data"
                    and volume["target"] == "/var/lib/postgresql/data"
                    and volume.get("volume", {}).get("nocopy") is True), volume
    assert config["networks"]["isolated"]["internal"]
    assert not compose("ps", "-aq").stdout.strip(), "No reutilizar un laboratorio existente"
    compose("up", "-d", "--wait", "postgres", timeout=120)
    verified = compose("ps", "-q", "postgres").stdout.strip()
    assert verified
    save(cycle + "-isolation.json", json.dumps(inspect_container(verified), indent=2))
    print("Aislamiento verificado: " + cycle, flush=True)


def psql(files=(), query=None, check=True):
    assert verified, "No hay contenedor verificado para SQL"
    inspect_container(verified)
    args = ["docker", "exec", verified, "psql", "-X", "-w", "-U", "identity_validation_owner", "-d", "la_exclusiva_test", "-v", "ON_ERROR_STOP=1"]
    args += ["-f", "/workspace/database/validation/identity/guard.psql"]
    for file in files:
        args += ["-f", "/workspace/" + file]
    if query:
        args += ["-At", "-c", query]
    return run(args, check=check, timeout=120)


def java_tests(cycle):
    scenario = cycle if cycle in ("application", "financial", "incomplete", "commercial", "sales-acceptance") else "identity"
    ENV["LAB_SCENARIO"] = scenario
    ENV["LAB_SOURCE_BRANCH"] = branch
    runner = (LAB / "run-java.sh").read_text(encoding="utf-8")
    selectors = re.search(rf"^  {scenario}\)\n\s+mvn -o[^\n]*\n\s+'-Dtest=([^']+)'",
                          runner, re.MULTILINE)
    assert selectors, f"No se encontraron las suites del escenario {scenario}"
    selected_tests = selectors[1].split(",")
    expected_suites = {selector.split("#", 1)[0] for selector in selected_tests}
    if expected_authorization == "pr46-sales-acceptance":
        assert selected_tests == [
            "JdbcSalesWorkflowPostgresIntegrationTest#concurrentSalesPersistDistinctActorsAndRetriesKeepHistoricalIdentity"
        ], selected_tests
    compose("--profile", "java", "create", "--no-recreate", "java")
    java = compose("--profile", "java", "ps", "-aq", "java").stdout.strip()
    save(cycle + "-java-isolation.json", json.dumps(inspect_container(java, java=True), indent=2))
    output = run(["docker", "start", "--attach", java], check=False)
    save(cycle + "-maven.log", output.stdout)
    code = int(run(["docker", "inspect", "--format", "{{.State.ExitCode}}", java]).stdout)
    suites = list((EVIDENCE / "surefire-reports").glob("TEST-*.xml"))
    totals = {name: 0 for name in ("tests", "failures", "errors", "skipped")}
    executed = set()
    for file in suites:
        file.write_text(clean_text(file.read_text()), encoding="utf-8")
        suite = ET.parse(file).getroot()
        executed.add(suite.attrib["name"].rsplit(".", 1)[-1])
        assert int(suite.attrib["tests"]) > 0, file.name
        for key in totals:
            totals[key] += int(suite.attrib[key])
    assert executed == expected_suites and len(suites) == len(expected_suites), {
        "missing": sorted(expected_suites - executed), "unexpected": sorted(executed - expected_suites)}
    assert all(totals[key] == 0 for key in ("failures", "errors", "skipped")), totals
    if expected_authorization in STATEMENT_PRS:
        assert scenario == "application"
        obligation_report = next(file for file in suites if file.name.endswith(".GeneralObligationsPostgresIntegrationTest.xml"))
        cases = ET.parse(obligation_report).getroot().findall("testcase")
        assert any(case.get("name") == "accountStatementKeepsOneSnapshotWhileConcurrentPaymentsCommit"
                   for case in cases), "Falta la prueba de concurrencia del estado de cuenta."
        if expected_authorization == "pr41-line-items":
            assert any(case.get("name") == "accountStatementDoesNotReplacePersistedLineValuesWithCatalogEdits"
                       for case in cases), "Falta la prueba de líneas históricas del estado de cuenta."
    if expected_authorization == "pr45-sale-actor" and scenario == "application":
        assert "IdentityApplicationPostgresIntegrationTest" in executed
        actor_report = next(file for file in suites if file.name.endswith(".JdbcSalesWorkflowPostgresIntegrationTest.xml"))
        cases = ET.parse(actor_report).getroot().findall("testcase")
        assert any(case.get("name") == "concurrentSalesPersistDistinctActorsAndRetriesKeepHistoricalIdentity"
                   for case in cases), "Falta la prueba PostgreSQL del actor de venta."
    if expected_authorization == "pr46-sales-acceptance":
        test_name = "concurrentSalesPersistDistinctActorsAndRetriesKeepHistoricalIdentity"
        assert scenario == "sales-acceptance"
        assert executed == {"JdbcSalesWorkflowPostgresIntegrationTest"}
        actor_report = next(file for file in suites
                            if file.name.endswith(".JdbcSalesWorkflowPostgresIntegrationTest.xml"))
        cases = ET.parse(actor_report).getroot().findall("testcase")
        assert len(cases) == 1 and cases[0].get("name") == test_name, {
            "expected": test_name, "executed": [case.get("name") for case in cases]}
        assert all(int(cases[0].attrib.get(key, "0")) == 0 for key in ("failures", "errors", "skipped"))
        report["sales_acceptance_test"] = {
            "class": "JdbcSalesWorkflowPostgresIntegrationTest",
            "test": test_name,
            "tests": totals["tests"],
            "failures": totals["failures"],
            "errors": totals["errors"],
            "skipped": totals["skipped"],
        }
    if scenario == "commercial":
        if expected_authorization == "pr45-sale-actor":
            assert "PostgresStartupVerifierIntegrationTest" in executed
        assert totals["tests"] == 4, "Deben ejecutarse la verificación comercial y el alta inicial."
    assert code == 0 and "BUILD SUCCESS" in output.stdout
    (EVIDENCE / "surefire-reports").rename(EVIDENCE / (cycle + "-surefire"))
    print(cycle + " Java 17: " + json.dumps(totals), flush=True)
    report["cycles"].append({"cycle": cycle, "java": totals, "suites": len(suites), "scenario": scenario})


def snapshot():
    return psql(query="SELECT id,account_instance_id,security_version FROM public.user_account ORDER BY id").stdout


def seed_maven_repository():
    """Copia solo los artefactos Maven cacheados a la carpeta temporal de este job."""
    source = Path.home() / ".m2" / "repository"
    destination = BASE / "m2" / "repository"
    home = Path.home().resolve()
    if source.is_symlink():
        raise SystemExit("La caché Maven del runner no puede ser un enlace simbólico.")
    if not source.exists():
        summary = {"restored": False, "files": 0, "bytes": 0}
        save("maven-cache.json", json.dumps(summary, indent=2))
        report["maven_cache"] = summary
        return

    resolved_source = source.resolve()
    if not resolved_source.is_relative_to(home) or not resolved_source.is_dir():
        raise SystemExit("La caché Maven debe ser un directorio dentro del perfil del runner.")
    files = 0
    size = 0
    for entry in resolved_source.rglob("*"):
        if entry.is_symlink():
            raise SystemExit("La caché Maven contiene un enlace simbólico no permitido.")
        if entry.is_file():
            files += 1
            size += entry.stat().st_size
    if destination.exists():
        raise SystemExit("El destino de caché Maven temporal ya existe.")
    shutil.copytree(resolved_source, destination)
    summary = {"restored": True, "files": files, "bytes": size}
    save("maven-cache.json", json.dumps(summary, indent=2))
    report["maven_cache"] = summary


def run_application():
    start("application")
    save("application-schema.log", psql(["database/validation/identity/application.psql"]).stdout)
    save("application-catalog.log", psql(["database/validation/identity/inspect.psql"]).stdout)
    java_tests("application")
    cleanup()


def restart_financial_persistence():
    marker = f"financial-restart-{ENV['GITHUB_RUN_ID']}-{ENV['GITHUB_RUN_ATTEMPT']}-{secrets.token_hex(6)}"
    assert len(marker) <= 64

    def scalar(query, check=True):
        result = psql(query=query, check=check)
        lines = [line.strip() for line in result.stdout.splitlines() if line.strip()]
        return result, lines[-1] if lines else ""

    _, initial = scalar(f"SELECT count(*) FROM public.cash_movement WHERE idempotency_key = '{marker}'")
    assert initial == "0", initial
    save("financial-restart-insert.log", psql(query=f"""
        INSERT INTO public.cash_movement
            (direction, category, amount, occurred_at, description, idempotency_key,
             request_fingerprint, source_type, source_reference)
        VALUES ('INCOME', 'OTHER_INCOME', 7.00, CURRENT_TIMESTAMP,
                'Fixture ficticio de persistencia tras reinicio', '{marker}', repeat('a', 64),
                'MANUAL', '{marker}')
    """).stdout)
    _, before = scalar(f"SELECT count(*) || '|' || sum(amount)::numeric(19,2)::text "
                       f"FROM public.cash_movement WHERE idempotency_key = '{marker}'")
    assert before == "1|7.00", before
    container = verified
    inspect_container(container)
    compose("restart", "--timeout", "20", "postgres", timeout=120)
    assert compose("ps", "-q", "postgres").stdout.strip() == container
    after = None
    for _ in range(30):
        result, after = scalar(f"SELECT count(*) || '|' || sum(amount)::numeric(19,2)::text "
                               f"FROM public.cash_movement WHERE idempotency_key = '{marker}'", check=False)
        if result.returncode == 0:
            break
        after = None
        time.sleep(1)
    assert after == "1|7.00", f"El movimiento sintético no sobrevivió al reinicio PostgreSQL: {after!r}"
    save("financial-restart-after.log", result.stdout)
    report["postgres_restart_persistence"] = "one synthetic cash movement survived a PostgreSQL container restart"
    report["postgres_restart_fixture_cleanup"] = "synthetic row is confined to the verified disposable volume removed by lab teardown"


def run_financial_acceptance():
    ENV["LAB_POSTGRES_VOLUME"] = PROJECT + "_postgres-data"
    COMPOSE.extend(["-f", str(LAB / "compose.financial.yaml")])
    start("financial")
    save("financial-schema.log", psql(["database/validation/identity/application.psql"]).stdout)
    save("financial-catalog.log", psql(["database/validation/identity/inspect.psql"]).stdout)
    java_tests("financial")
    restart_financial_persistence()
    cleanup()

def main():
    global secret
    if "--cleanup" in sys.argv:
        cleanup()
        PASSWORD.unlink(missing_ok=True)
        return
    assert not PASSWORD.exists()
    os.chmod(BASE, 0o700)
    secret = secrets.token_urlsafe(32)
    with open(os.open(PASSWORD, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o444), "w") as file:
        file.write(secret)
    (BASE / "m2").mkdir()
    seed_maven_repository()
    for key in ("LAEXCLUSIVA_PG18_IMAGE", "LAEXCLUSIVA_JAVA17_IMAGE"):
        image = ENV[key]
        assert re.fullmatch(r"(?:postgres|maven):[^@]+@sha256:[0-9a-f]{64}", image)
        run(["docker", "pull", image])
        report[key] = image
        save(key + ".json", run(["docker", "image", "inspect", image]).stdout)
    # Preparación online de dependencias, ANTES de crear PostgreSQL, sin ejecutar pruebas.
    warm = run(["docker", "run", "--rm", "--mount", "type=bind,src=" + str(ROOT) + ",dst=/source,readonly",
                "--mount", "type=bind,src=" + str(BASE / "m2") + ",dst=/root/.m2", "--tmpfs", "/workspace",
                "-w", "/workspace", ENV["LAEXCLUSIVA_JAVA17_IMAGE"], "bash", "-c",
                "set -e; cp /source/pom.xml .; cp -a /source/src /source/database /source/docs /source/.github .; java -version; mvn -version; mvn -B -ntp -Dtest=IdentityValidationPlanTest test"], timeout=600)
    save("dependency-preparation.log", warm.stdout)
    migration_names = ("V001__initial_schema.sql", "V004__purchase_orders.sql", "V002__payment_idempotency.sql",
                       "V100__sale_creation_idempotency.sql", "V101__general_debt_ledger.sql",
                       "V102__cash_ledger.sql", "V103__enforce_sale_request_identity_coherence.sql",
                       "V104__user_security_version.sql", "V105__unique_active_user_seller.sql",
                       "V106__user_account_instance_identity.sql", "V107__customer_collection_preferences.sql",
                       "V108__administrative_audit.sql", "V109__reminder_review_and_delivery_reconciliation.sql",
                       "V110__customer_phone_uniqueness.sql", "V111__customer_credit_limit.sql",
                       "V112__audit_actors_and_payment_methods.sql", "V113__retire_customer_credit_limit.sql",
                       "V114__product_image_reference.sql", "V115__individual_general_obligations.sql",
                       "V116__sale_line_historical_product_name.sql", "V117__sale_registered_by_user_id.sql",
                       "V118__supplier_obligations_and_payments.sql")
    application_sql = (LAB / "application.psql").read_text(encoding="utf-8")
    applied = tuple(re.findall(r"^\\ir ../../migrations/(V[^\s]+\.sql)$", application_sql, re.MULTILINE))
    assert applied == migration_names, "La secuencia SQL no coincide con las migraciones esperadas."
    report["application_migration_order"] = list(applied)
    for name in migration_names:
        report["migrations"][name] = hashlib.sha256((ROOT / "database/migrations" / name).read_bytes()).hexdigest()
    if expected_authorization == "financial-acceptance":
        run_financial_acceptance()
        report["completed"] = True
        return
    if expected_authorization == "pr46-sales-acceptance":
        start("application")
        save("application-schema.log", psql(["database/validation/identity/application.psql"]).stdout)
        save("application-catalog.log", psql(["database/validation/identity/inspect.psql"]).stdout)
        java_tests("sales-acceptance")
        cleanup()
        report["completed"] = True
        return
    if expected_authorization == "pr45-sale-actor":
        run_application()
        start("commercial")
        save("commercial-schema.log", psql(["database/deployment/install.psql"]).stdout)
        java_tests("commercial")
        cleanup()
        report["completed"] = True
        return
    if expected_authorization in STATEMENT_PRS:
        run_application()
        report["completed"] = True
        return
    for cycle in ("first", "repeat"):
        start(cycle)
        save(cycle + "-sql.log", psql(["database/validation/identity/validate.psql"]).stdout)
        save(cycle + "-catalog.log", psql(["database/validation/identity/inspect.psql"]).stdout)
        java_tests(cycle)
        before = snapshot()
        catalog = psql(["database/validation/identity/inspect.psql"]).stdout
        for migration, state in (("V001__initial_schema.sql", "42P07"), ("V104__user_security_version.sql", "42701"), ("V105__unique_active_user_seller.sql", "42P07"), ("V106__user_account_instance_identity.sql", "42701")):
            retry = psql(["database/migrations/" + migration], check=False)
            save(cycle + "-reapply-" + migration + ".log", retry.stdout)
            assert retry.returncode != 0 and state in retry.stdout, "Reaplicación no rechazada como se esperaba"
            assert before == snapshot(), "Reaplicación alteró UUID/versiones"
            assert catalog == psql(["database/validation/identity/inspect.psql"]).stdout, "Reaplicación alteró catálogos"
        report["cycles"][-1]["sql_assertions_and_reapply"] = "passed"
        cleanup()
    start("recovery")
    negative = psql(["database/validation/identity/reject-duplicates.psql"], check=False)
    save("recovery-negative.log", negative.stdout)
    assert negative.returncode != 0 and "23505" in negative.stdout
    state = psql(query="SELECT to_regclass('public.uq_user_account_active_seller') IS NULL AND NOT EXISTS(SELECT FROM information_schema.columns WHERE table_schema='public' AND table_name='user_account' AND column_name='account_instance_id') AND (SELECT count(*) FROM public.user_account)=2").stdout
    assert state.strip().endswith("t"), state
    # Recuperación explícita SOLO del fixture sintético conocido, no reparación de datos reales.
    psql(query="UPDATE public.user_account SET active=FALSE WHERE username='iv_duplicate_b'")
    save("recovery-applied.log", psql(["database/migrations/V105__unique_active_user_seller.sql", "database/migrations/V106__user_account_instance_identity.sql"]).stdout)
    state = psql(query="SELECT count(*)=2 AND count(DISTINCT account_instance_id)=2 AND max(security_version)=1 FROM public.user_account").stdout
    assert state.strip().endswith("t"), state
    save("recovery-catalog.log", psql(["database/validation/identity/inspect.psql"]).stdout)
    report["recovery"] = "23505 rejected; V104 preserved; scoped fixture correction; V105/V106 applied"
    cleanup()
    run_application()
    start("incomplete")
    save("incomplete-schema.log", psql(["database/validation/identity/incomplete.psql"]).stdout)
    java_tests("incomplete")
    cleanup()
    if expected_authorization == "pr36-portfolio":
        start("commercial")
        save("commercial-schema.log", psql(["database/deployment/install.psql"]).stdout)
        java_tests("commercial")
        cleanup()
    if expected_authorization in ("pr30-deployment", "pr31-commercial", "pr37-obligations", "pr39-startup"):
        start("commercial")
        save("commercial-schema.log", psql(["database/deployment/install.psql"]).stdout)
        java_tests("commercial")
        cleanup()
    report["completed"] = True


try:
    main()
finally:
    try:
        cleanup()
        report["destroyed"] = True
    finally:
        PASSWORD.unlink(missing_ok=True)
        # Sanitiza también informes de fallo antes de publicar artefactos.
        for file in EVIDENCE.rglob("*"):
            if file.is_file():
                file.write_text(clean_text(file.read_text(errors="replace")), encoding="utf-8")
        if "--cleanup" not in sys.argv:
            save("summary.json", json.dumps(report, indent=2))
            if report["completed"] and report.get("destroyed"):
                if expected_authorization == "pr46-sales-acceptance":
                    result = report["sales_acceptance_test"]
                    print("PR 46 sales acceptance: " + json.dumps(result), flush=True)
                    print("Laboratorio del PR 46 completado y destruido.", flush=True)
                elif expected_authorization == "financial-acceptance":
                    financial = next(c for c in report["cycles"] if c["scenario"] == "financial")
                    print(f"Finanzas: {financial['suites']} suites y {financial['java']['tests']} pruebas PostgreSQL.", flush=True)
                    print(report["postgres_restart_persistence"], flush=True)
                    print("Laboratorio financiero completado y destruido.", flush=True)
                else:
                    application = next(c for c in report["cycles"] if c["scenario"] == "application")
                    print(f"Aplicacion: {application['suites']} suites y {application['java']['tests']} pruebas PostgreSQL.", flush=True)
                    if expected_authorization in STATEMENT_PRS or expected_authorization == "pr45-sale-actor":
                        print("Laboratorio completado y destruido.", flush=True)
                    else:
                        print("Laboratorio completado y destruido; recuperación aprobada.", flush=True)
