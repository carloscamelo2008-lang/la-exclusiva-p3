"""Prueba las barreras exclusivas del laboratorio de ventas del PR 46 sin Docker ni SQL."""
import copy
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

LAB = Path(__file__).resolve().parent
SOURCE = LAB / "actions-lab.py"
WORKFLOW = LAB.parents[2] / ".github/workflows/identity-postgres.yml"
RUNNER = LAB / "run-java.sh"
REPOSITORY = "carloscamelo2008-lang/la-exclusiva-p3"
BRANCH = "feature/commercial-sales-integration-acceptance"
SHA = "a" * 40
AUTHORIZATION = "pr46-sales-acceptance"
TEST_NAME = "concurrentSalesPersistDistinctActorsAndRetriesKeepHistoricalIdentity"
PREAMBLE = SOURCE.read_text(encoding="utf-8").split("\nBASE = ", 1)[0]


def event_payload():
    return {
        "number": 46,
        "pull_request": {
            "number": 46,
            "state": "open",
            "head": {"ref": BRANCH, "sha": SHA,
                     "repo": {"full_name": REPOSITORY, "fork": False}},
            "base": {"ref": "develop", "repo": {"full_name": REPOSITORY}},
        },
    }


def workflow_expression(expression, github):
    def field(match):
        value = github
        for key in match.group()[7:].split("."):
            value = value.get(key, "") if isinstance(value, dict) else ""
        return repr(value)

    expression = re.sub(r"github\.[A-Za-z_.]+", field, expression)
    expression = expression.replace("&&", " and ").replace("||", " or ")
    expression = re.sub(r"\bfalse\b", "False", expression)
    return eval("(" + expression.strip() + ")", {"__builtins__": {}}, {})


class SalesLabAuthorizationTest(unittest.TestCase):
    def setup_case(self):
        environment = {
            "GITHUB_ACTIONS": "true",
            "GITHUB_REPOSITORY": REPOSITORY,
            "GITHUB_EVENT_NAME": "pull_request",
            "GITHUB_HEAD_REF": BRANCH,
            "GITHUB_BASE_REF": "develop",
            "GITHUB_REF": "refs/pull/46/merge",
            "LAB_SOURCE_HEAD": SHA,
            "LAB_SCENARIO": "sales-acceptance",
            "IDENTITY_LAB_AUTHORIZED": AUTHORIZATION,
        }
        return environment, event_payload()

    def execute_preamble(self, environment, payload, checkout=SHA,
                         context="default", endpoint="unix:///var/run/docker.sock"):
        calls = []

        def inspect(command, **kwargs):
            calls.append(command)
            if command == ["git", "rev-parse", "HEAD"]:
                return checkout + "\n"
            if command == ["docker", "context", "show"]:
                return context + "\n"
            if command == ["docker", "context", "inspect", "default"]:
                return json.dumps([{"Endpoints": {"docker": {"Host": endpoint}}}])
            raise AssertionError("El guard no debe ejecutar Docker ni SQL durante la validación")

        with tempfile.TemporaryDirectory(prefix="pr46-guard-") as folder:
            event_file = Path(folder) / "event.json"
            event_file.write_text(json.dumps(payload), encoding="utf-8")
            environment = dict(environment, GITHUB_EVENT_PATH=str(event_file))
            scope = {"__file__": str(SOURCE)}
            with patch.dict(os.environ, environment, clear=True), \
                    patch("subprocess.check_output", side_effect=inspect):
                exec(compile(PREAMBLE, str(SOURCE), "exec"), scope)
        return scope, calls

    def test_exact_pr46_head_and_default_docker_context_are_accepted(self):
        scope, calls = self.execute_preamble(*self.setup_case())
        self.assertEqual("46", scope["ENV"]["LAB_PR_NUMBER"])
        self.assertEqual(SHA, scope["ENV"]["LAB_VERIFIED_HEAD"])
        self.assertEqual("refs/pull/46/merge", scope["ENV"]["LAB_GITHUB_REF"])
        self.assertEqual(3, len(calls))

    def test_stale_checkout_and_nondefault_docker_context_are_rejected(self):
        with self.assertRaises(SystemExit):
            self.execute_preamble(*self.setup_case(), checkout="b" * 40)
        with self.assertRaises(SystemExit):
            self.execute_preamble(*self.setup_case(), context="remote")
        with self.assertRaises(SystemExit):
            self.execute_preamble(*self.setup_case(), endpoint="tcp://remote:2375")

    def test_real_workflow_expressions_allow_only_the_exact_pr46_context(self):
        workflow = WORKFLOW.read_text(encoding="utf-8")
        gate = workflow.split("    if: >", 1)[1].split("    runs-on:", 1)[0]
        authorization = workflow.split("      IDENTITY_LAB_AUTHORIZED: ${{ ", 1)[1].split(" }}", 1)[0]
        scenario = workflow.split("          LAB_SCENARIO: ${{ ", 1)[1].split(" }}", 1)[0]
        github = {
            "repository": REPOSITORY,
            "event_name": "pull_request",
            "ref": "refs/pull/46/merge",
            "event": {"pull_request": event_payload()["pull_request"]},
        }
        self.assertTrue(workflow_expression(gate, github))
        self.assertEqual(AUTHORIZATION, workflow_expression(authorization, github))
        self.assertEqual("sales-acceptance", workflow_expression(scenario, github))

        denied = [
            (["repository"], "outside/repository"),
            (["event_name"], "push"),
            (["event_name"], "workflow_dispatch"),
            (["event_name"], "pull_request_target"),
            (["ref"], "refs/pull/47/merge"),
            (["event", "pull_request", "number"], 47),
            (["event", "pull_request", "state"], "closed"),
            (["event", "pull_request", "head", "ref"], "feature/other"),
            (["event", "pull_request", "head", "repo", "full_name"], "outside/repository"),
            (["event", "pull_request", "head", "repo", "fork"], True),
            (["event", "pull_request", "base", "ref"], "main"),
            (["event", "pull_request", "base", "repo", "full_name"], "outside/repository"),
        ]
        for path, value in denied:
            altered = copy.deepcopy(github)
            parent = altered
            for key in path[:-1]:
                parent = parent[key]
            parent[path[-1]] = value
            with self.subTest(path=path):
                self.assertFalse(workflow_expression(gate, altered))
                self.assertNotEqual(AUTHORIZATION, workflow_expression(authorization, altered))

    def runner(self, overrides):
        bash = shutil.which("bash")
        if not bash and Path(r"C:\Program Files\Git\bin\bash.exe").is_file():
            bash = r"C:\Program Files\Git\bin\bash.exe"
        self.assertIsNotNone(bash, "Bash es necesario para verificar el guard Java")
        environment = {key: value for key, value in os.environ.items()
                       if not key.startswith(("LAB_", "LAEXCLUSIVA_", "IDENTITY_LAB_", "PG"))}
        environment.update(
            LAB_SOURCE_BRANCH=BRANCH,
            IDENTITY_LAB_AUTHORIZED=AUTHORIZATION,
            LAB_PR_NUMBER="46",
            LAB_REPOSITORY=REPOSITORY,
            LAB_GITHUB_REF="refs/pull/46/merge",
            LAB_SOURCE_HEAD=SHA,
            LAB_VERIFIED_HEAD=SHA,
            LAB_EVENT="pull_request",
            LAB_SCENARIO="sales-acceptance",
            LAEXCLUSIVA_TEST_DB_URL="jdbc:postgresql://127.0.0.1:5432/la_exclusiva_test",
            LAEXCLUSIVA_DB_USER="identity_validation_owner",
        )
        environment.update(overrides)
        guards = RUNNER.read_text(encoding="utf-8").split("java -version", 1)[0]
        return subprocess.run(
            [bash, "--noprofile", "--norc", "-c", guards + '\nprintf "guard-accepted\\n"'],
            env=environment, capture_output=True, text=True, timeout=15)

    def test_java_guard_accepts_only_the_verified_pr46_scenario(self):
        accepted = self.runner({})
        self.assertEqual(0, accepted.returncode, accepted.stdout + accepted.stderr)
        self.assertIn("guard-accepted", accepted.stdout)
        for key, value in {
            "LAB_PR_NUMBER": "47",
            "LAB_EVENT": "workflow_dispatch",
            "LAB_REPOSITORY": "outside/repository",
            "LAB_GITHUB_REF": "refs/pull/47/merge",
            "LAB_SOURCE_HEAD": "invalid",
            "LAB_VERIFIED_HEAD": "b" * 40,
            "LAB_SOURCE_BRANCH": "feature/other",
            "IDENTITY_LAB_AUTHORIZED": "other",
            "LAB_SCENARIO": "financial",
            "LAEXCLUSIVA_DB_URL": "not-a-destination",
            "LAEXCLUSIVA_DB_PASSWORD": "synthetic-guard-marker",
            "LAEXCLUSIVA_LAB_SECRET_FILE": "not-a-secret-file",
            "PGHOST": "external.invalid",
        }.items():
            with self.subTest(key=key):
                rejected = self.runner({key: value})
                self.assertNotEqual(0, rejected.returncode)
                self.assertNotIn("guard-accepted", rejected.stdout)


if __name__ == "__main__":
    unittest.main(verbosity=2)
