"""Exercise the inline CI guards offline with fake GitHub and Central responses."""

import json
import os
from pathlib import Path
import subprocess
import textwrap
import unittest


WORKFLOW = (Path(__file__).resolve().parents[1] / ".github/workflows/ci.yml").read_text()
VERSION = "1.2.3"


def step(name):
    block = WORKFLOW.split(f"      - name: {name}\n", 1)[1].split("\n      - ", 1)[0]
    return textwrap.dedent(block.split("        run: |\n", 1)[1])


VALIDATE = step("Validate Central recovery request")
HISTORY = step("Check whether earlier attempts skipped Central")
PUBLISH = step("Publish the verified bundle to Maven Central")

MOCKS = r"""
gh() { echo "$JOBS"; }
base64() { cat >/dev/null; }
curl() {
  case "${!#}" in
    */published\?*) echo "$PUBLICATION" ;;
    */upload\?*)
      echo "UPLOAD $*" >&2
      echo "$DEPLOYMENT" ;;
    */status\?id="$DEPLOYMENT")
      printf '{"deploymentId":"%s","deploymentState":"%s"}\n' "$DEPLOYMENT" "$STATE" ;;
    *) return 1 ;;
  esac
}
sleep() { echo "still pending" >&2; exit 1; }
"""


def run(script, **env):
    return subprocess.run(
        ["bash", "-e", "-c", MOCKS + script],
        env={
            "PATH": os.environ["PATH"],
            "GITHUB_REF": "refs/heads/main",
            "GITHUB_EVENT_NAME": "workflow_dispatch",
            "VERSION": VERSION,
            "CONFIRM_ABSENT_VERSION": "",
            "CENTRAL_USERNAME": "",
            "CENTRAL_PASSWORD": "",
            "FIRST_UPLOAD": "true",
            "PUBLICATION": '{"published":false}',
            "DEPLOYMENT": "00000000-0000-0000-0000-000000000000",
            "STATE": "PUBLISHED",
            **env,
        },
        capture_output=True,
        text=True,
        timeout=5,
    )


class Central(unittest.TestCase):
    def test_request(self):
        for ref in ("refs/heads/topic", "refs/tags/main", "refs/heads/Main"):
            result = run(VALIDATE, GITHUB_REF=ref, CONFIRM_ABSENT_VERSION=VERSION)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("requires the main branch", result.stdout)
        self.assertEqual(run(VALIDATE, VERSION="", GITHUB_REF="refs/heads/topic").returncode, 0)
        self.assertEqual(run(VALIDATE, CONFIRM_ABSENT_VERSION=VERSION).returncode, 0)
        self.assertNotEqual(run(VALIDATE, CONFIRM_ABSENT_VERSION="1.2.4").returncode, 0)
        self.assertNotEqual(run(VALIDATE, VERSION="", CONFIRM_ABSENT_VERSION=VERSION).returncode, 0)

    def test_initial_and_confirmed_recovery(self):
        for env in ({"GITHUB_EVENT_NAME": "push"}, {"CONFIRM_ABSENT_VERSION": VERSION}):
            result = run(PUBLISH, **env)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(result.stderr.count("UPLOAD"), 1)
            self.assertIn("bundle=@putio-sdk-kotlin-1.2.3.zip", result.stderr)

    def test_pending_then_fresh_dispatch(self):
        initial = run(PUBLISH, GITHUB_EVENT_NAME="push", STATE="PENDING")
        self.assertNotEqual(initial.returncode, 0)
        self.assertIn("still pending", initial.stderr)
        for confirmation in ("", "1.2.4"):
            fresh = run(PUBLISH, CONFIRM_ABSENT_VERSION=confirmation)
            self.assertNotEqual(fresh.returncode, 0)
            self.assertNotIn("UPLOAD", fresh.stderr)

    def test_unknown_and_published(self):
        for response in ("{}", '{"published":"false"}', '{"published":false}\n{}', "invalid"):
            result = run(PUBLISH, PUBLICATION=response, CONFIRM_ABSENT_VERSION=VERSION)
            self.assertNotEqual(result.returncode, 0)
            self.assertNotIn("UPLOAD", result.stderr)
        result = run(PUBLISH, PUBLICATION='{"published":true}', FIRST_UPLOAD="")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertNotIn("UPLOAD", result.stderr)

    def test_retry(self):
        for conclusion in ("skipped", "failure", "cancelled", None):
            job = dict(name="central", run_id=42, run_attempt=1, head_sha="abc",
                       status="completed", conclusion=conclusion, steps=[])
            jobs = [] if conclusion is None else [job]
            history = run(HISTORY, GITHUB_RUN_ATTEMPT="2", GITHUB_RUN_ID="42",
                          GITHUB_SHA="abc", GITHUB_REPOSITORY="owner/repo",
                          GITHUB_OUTPUT="/dev/stdout",
                          JOBS=json.dumps(dict(total_count=len(jobs), jobs=jobs)))
            self.assertEqual(history.returncode, 0, history.stderr)
            first = history.stdout.strip().removeprefix("first=")
            result = run(PUBLISH, FIRST_UPLOAD=first, CONFIRM_ABSENT_VERSION=VERSION)
            self.assertEqual(result.returncode == 0, conclusion == "skipped", result.stderr)
            self.assertEqual(result.stderr.count("UPLOAD"), int(conclusion == "skipped"))


if __name__ == "__main__":
    unittest.main()
