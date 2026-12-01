"""Executable PR36 guard regressions. No Docker, SQL, network or real credentials.

Executes the real authorization preamble with an isolated event and mocked local
Git/Docker inspection. Also exercises the real Bash guard before Java starts.
"""
import re
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

LAB = Path(__file__).resolve().parent
SOURCE = LAB / "actions-lab.py"
PREAMBLE = SOURCE.read_text(encoding="utf-8").split("\nBASE = ", 1)[0]
REPO = "carloscamelo2008-lang/la-exclusiva-p3"
SHA = "a" * 40
BRANCH = "feature/ui-individual-debts"

class PortfolioAuthorizationTest(unittest.TestCase):
    def setup_case(self):
        env = dict(GITHUB_ACTIONS="true", GITHUB_REPOSITORY=REPO,
                   GITHUB_EVENT_NAME="pull_request", GITHUB_HEAD_REF=BRANCH,
                   GITHUB_REF="refs/pull/36/merge", LAB_SOURCE_HEAD=SHA,
                   IDENTITY_LAB_AUTHORIZED="pr36-portfolio")
        payload = {"number": 36, "pull_request": {"number": 36, "state": "open",
                   "head": {"ref": BRANCH, "sha": SHA, "repo": {"full_name": REPO, "fork": False}},
                   "base": {"ref": "develop", "repo": {"full_name": REPO}}}}
        return env, payload

    def execute(self, env, payload, checkout=SHA, context="default", endpoint="unix:///var/run/docker.sock"):
        calls = []
        def inspect(command, **kwargs):
            calls.append(command)
            if command == ["git", "rev-parse", "HEAD"]: return checkout + "\n"
            if command == ["docker", "context", "show"]: return context + "\n"
            if command == ["docker", "context", "inspect", "default"]:
                return json.dumps([{"Endpoints": {"docker": {"Host": endpoint}}}])
            raise AssertionError("No execution other than read-only inspection is allowed")
        with tempfile.TemporaryDirectory(prefix="pr36-guard-") as folder:
            event = Path(folder) / "event.json"
            event.write_text(json.dumps(payload), encoding="utf-8")
            env = dict(env, GITHUB_EVENT_PATH=str(event))
            scope = {"__file__": str(SOURCE)}
            with patch.dict(os.environ, env, clear=True), patch("subprocess.check_output", side_effect=inspect):
                exec(compile(PREAMBLE, str(SOURCE), "exec"), scope)
        return scope, calls

    def test_exact_same_repository_pr36_is_accepted(self):
        scope, calls = self.execute(*self.setup_case())
        self.assertEqual("36", scope["ENV"]["LAB_PR_NUMBER"])
        self.assertEqual(SHA, scope["ENV"]["LAB_VERIFIED_HEAD"])
        self.assertEqual(3, len(calls))

    def test_stale_checkout_is_rejected(self):
        with self.assertRaises(SystemExit): self.execute(*self.setup_case(), checkout="b" * 40)

    def test_nondefault_docker_context_is_rejected(self):
        with self.assertRaises(SystemExit): self.execute(*self.setup_case(), context="remote")

    def test_remote_docker_endpoint_is_rejected(self):
        with self.assertRaises(SystemExit): self.execute(*self.setup_case(), endpoint="tcp://remote:2375")

    def test_pr37_and_pr39_authorization_paths_remain_unchanged(self):
        for number, branch, token in [(37, "feature/jesus-general-obligations", "pr37-obligations"),
                                      (39, "feature/jesus-commercial-startup", "pr39-startup")]:
            env, payload = self.setup_case()
            env.update(GITHUB_HEAD_REF=branch, GITHUB_REF=f"refs/pull/{number}/merge", IDENTITY_LAB_AUTHORIZED=token)
            payload["number"] = payload["pull_request"]["number"] = number
            payload["pull_request"]["head"]["ref"] = branch
            scope, _ = self.execute(env, payload)
            self.assertEqual(token, scope["expected_authorization"])

    def shell(self, overrides):
        bash = shutil.which("bash")
        if not bash and Path(r"C:\Program Files\Git\bin\bash.exe").is_file():
            bash = r"C:\Program Files\Git\bin\bash.exe"
        self.assertIsNotNone(bash, "Bash is required for the runner authorization tests")
        env = {key: value for key, value in os.environ.items()
               if not key.startswith(("LAB_", "LAEXCLUSIVA_", "IDENTITY_LAB_", "PG"))}
        env.update(LAB_SOURCE_BRANCH=BRANCH, IDENTITY_LAB_AUTHORIZED="pr36-portfolio",
                   LAB_PR_NUMBER="36", LAB_REPOSITORY=REPO, LAB_SOURCE_HEAD=SHA,
                   LAB_VERIFIED_HEAD=SHA, LAB_EVENT="pull_request", LAB_SCENARIO="commercial",
                   LAEXCLUSIVA_TEST_DB_URL="jdbc:postgresql://127.0.0.1:5432/la_exclusiva_test",
                   LAEXCLUSIVA_DB_USER="identity_validation_owner")
        env.update(overrides)
        guards = (LAB / "run-java.sh").read_text(encoding="utf-8").split("java -version", 1)[0]
        return subprocess.run([bash, "--noprofile", "--norc", "-c", guards + '\nprintf "guard-accepted\\n"'],
                              env=env, capture_output=True, text=True, timeout=15)

    def test_shell_accepts_verified_pr36_commercial_scenario(self):
        result = self.shell({})
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("guard-accepted", result.stdout)


def deny_env(name, value):
    def test(self):
        env, payload = self.setup_case()
        env[name] = value
        with self.assertRaises(SystemExit): self.execute(env, payload)
    return test

for name, value in {
    "GITHUB_EVENT_NAME": "push", "GITHUB_ACTIONS": "false", "GITHUB_REPOSITORY": "outsider/repository",
    "GITHUB_HEAD_REF": "feature/other", "GITHUB_REF": "refs/heads/feature/ui-individual-debts",
    "IDENTITY_LAB_AUTHORIZED": "pr37-obligations", "LAB_SOURCE_HEAD": "invalid",
    "DOCKER_HOST": "tcp://external:2375", "DOCKER_CONTEXT": "remote",
    "LAEXCLUSIVA_DB_URL": "not-a-destination", "LAEXCLUSIVA_TEST_DB_URL": "not-a-destination",
    "LAEXCLUSIVA_DB_PASSWORD": "temporary-guard-marker", "LAEXCLUSIVA_DB_USER": "unexpected",
    "LAEXCLUSIVA_LAB_SECRET_FILE": "/unexpected", "PGHOST": "external", "PGPORT": "5433",
    "PGDATABASE": "external", "PGUSER": "external", "PGPASSWORD": "temporary-guard-marker",
    "PGSERVICE": "external", "PGSERVICEFILE": "/unexpected", "PGPASSFILE": "/unexpected",
}.items():
    setattr(PortfolioAuthorizationTest, "test_reject_env_" + name.lower(), deny_env(name, value))

def deny_payload(path, value):
    def test(self):
        env, payload = self.setup_case()
        parent = payload
        for field in path[:-1]: parent = parent[field]
        parent[path[-1]] = value
        with self.assertRaises(SystemExit): self.execute(env, payload)
    return test

for name, path, value in [
    ("pr_number", ["number"], 37), ("nested_number", ["pull_request", "number"], 37),
    ("closed_pr", ["pull_request", "state"], "closed"),
    ("head_repo", ["pull_request", "head", "repo", "full_name"], "outsider/repository"),
    ("fork", ["pull_request", "head", "repo", "fork"], True),
    ("head_branch", ["pull_request", "head", "ref"], "feature/other"),
    ("head_sha", ["pull_request", "head", "sha"], "b" * 40),
    ("base_branch", ["pull_request", "base", "ref"], "main"),
    ("base_repo", ["pull_request", "base", "repo", "full_name"], "outsider/repository"),
]:
    setattr(PortfolioAuthorizationTest, "test_reject_payload_" + name, deny_payload(path, value))

def deny_shell(name, value):
    def test(self):
        result = self.shell({name: value})
        self.assertNotEqual(0, result.returncode)
        self.assertNotIn("guard-accepted", result.stdout)
    return test

for name, value in {
    "LAB_PR_NUMBER": "37", "LAB_EVENT": "workflow_dispatch", "LAB_REPOSITORY": "outsider/repository",
    "LAB_SOURCE_HEAD": "invalid", "LAB_VERIFIED_HEAD": "b" * 40,
    "LAB_SOURCE_BRANCH": "feature/other", "IDENTITY_LAB_AUTHORIZED": "other",
    "LAEXCLUSIVA_TEST_DB_URL": "not-a-destination", "LAEXCLUSIVA_DB_USER": "unexpected",
    "LAEXCLUSIVA_DB_URL": "not-a-destination", "LAEXCLUSIVA_DB_PASSWORD": "temporary-guard-marker",
}.items():
    setattr(PortfolioAuthorizationTest, "test_reject_shell_" + name.lower(), deny_shell(name, value))

# Push and dispatch must fail even with the exact branch/token; never reach Docker.
for event in ("push", "workflow_dispatch", "pull_request_target"):
    def test(self, event=event):
        env, payload = self.setup_case()
        env.update(GITHUB_EVENT_NAME=event, GITHUB_REF_NAME=BRANCH)
        with self.assertRaises(SystemExit): self.execute(env, payload)
    setattr(PortfolioAuthorizationTest, "test_reject_event_" + event, test)



def workflow_expression(expression, github):
    def field(match):
        value = github
        for key in match.group()[7:].split("."):
            value = value.get(key, "") if isinstance(value, dict) else ""
        return repr(value)
    expression = re.sub(r"github\.[A-Za-z_.]+", field, expression)
    expression = expression.replace("&&", " and ").replace("||", " or ")
    return eval("(" + expression.strip() + ")", {"__builtins__": {}}, {})

class WorkflowAuthorizationTest(unittest.TestCase):
    def test_real_workflow_expressions_only_enable_the_exact_pr36_context(self):
        workflow = (LAB.parents[2] / ".github/workflows/identity-postgres.yml").read_text()
        gate = workflow.split("    if: >", 1)[1].split("    runs-on:", 1)[0]
        token = workflow.split("      IDENTITY_LAB_AUTHORIZED: ${{ ", 1)[1].split(" }}", 1)[0]
        github = {"repository": REPO, "event_name": "pull_request", "ref": "refs/pull/36/merge",
                  "event": {"pull_request": {"number": 36,
                    "head": {"ref": BRANCH, "repo": {"full_name": REPO}},
                    "base": {"ref": "develop", "repo": {"full_name": REPO}}}}}
        self.assertTrue(workflow_expression(gate, github))
        self.assertEqual("pr36-portfolio", workflow_expression(token, github))
        for path, value in [
            (["repository"], "outside/repository"), (["event_name"], "push"),
            (["event_name"], "workflow_dispatch"), (["event_name"], "pull_request_target"),
            (["ref"], "refs/pull/37/merge"),
            (["event", "pull_request", "number"], 37),
            (["event", "pull_request", "head", "ref"], "feature/other"),
            (["event", "pull_request", "head", "repo", "full_name"], "outside/repository"),
            (["event", "pull_request", "base", "ref"], "main"),
            (["event", "pull_request", "base", "repo", "full_name"], "outside/repository"),
        ]:
            import copy
            altered = copy.deepcopy(github)
            parent = altered
            for key in path[:-1]: parent = parent[key]
            parent[path[-1]] = value
            with self.subTest(path=path):
                self.assertFalse(workflow_expression(gate, altered))
                self.assertNotEqual("pr36-portfolio", workflow_expression(token, altered))
        for number, branch, expected in [(37, "feature/jesus-general-obligations", "pr37-obligations"),
                                         (39, "feature/jesus-commercial-startup", "pr39-startup")]:
            github["ref"] = f"refs/pull/{number}/merge"
            github["event"]["pull_request"]["number"] = number
            github["event"]["pull_request"]["head"]["ref"] = branch
            self.assertTrue(workflow_expression(gate, github))
            self.assertEqual(expected, workflow_expression(token, github))

if __name__ == "__main__":
    unittest.main(verbosity=2)
