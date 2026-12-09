import unittest

from wait_release_checks import RERUN_GRACE_SECONDS, evaluate_run, trusted_run


REPO = "joy-arz/komori-reader"
COMMIT = "a" * 40


def run(status, conclusion="", attempt=1):
    return {
        "status": status,
        "conclusion": conclusion,
        "url": "https://example.invalid/run",
        "attempt": attempt,
    }


class WaitReleaseChecksTest(unittest.TestCase):
    def test_accepts_only_canonical_main_pushes_of_exact_sha(self):
        good = dict(head_sha=COMMIT, head_branch="main", event="push",
                    head_repository={"full_name": REPO}, repository={"full_name": REPO},
                    path=".github/workflows/android.yml", html_url="https://example.invalid/run",
                    run_attempt=3, status="completed", conclusion="success")
        for changes in ({"head_branch": "refs/tags/v1.0.0"}, {"event": "workflow_dispatch"},
                        {"event": "pull_request"}, {"head_sha": "b" * 40},
                        {"head_repository": {"full_name": "fork/komori-reader"}},
                        {"head_repository": None},
                        {"repository": {"full_name": "fork/komori-reader"}},
                        {"path": ".github/workflows/device-checks.yml"}):
            with self.subTest(changes=changes):
                wrong = {**good, **changes}
                self.assertIsNone(trusted_run({"workflow_runs": [wrong]}, REPO, "android.yml", COMMIT))
                accepted = trusted_run({"workflow_runs": [wrong, good]}, REPO, "android.yml", COMMIT)
                self.assertEqual(3, accepted["attempt"])

    def test_latest_eligible_failure_cannot_be_skipped(self):
        old = dict(head_sha=COMMIT, head_branch="main", event="push",
                   head_repository={"full_name": REPO}, repository={"full_name": REPO},
                   path=".github/workflows/android.yml", html_url="https://example.invalid/run",
                   run_attempt=1, status="completed", conclusion="success")
        current = {**old, "conclusion": "failure", "run_attempt": 2}
        result = trusted_run({"workflow_runs": [current, old]}, REPO, "android.yml", COMMIT)
        self.assertEqual("failure", result["conclusion"])

    def test_failed_attempt_waits_for_re_run(self):
        failures = {}
        state, _ = evaluate_run(
            "device-checks.yml", run("completed", "failure", 1), 100.0, failures
        )
        self.assertEqual("wait", state)
        state, _ = evaluate_run(
            "device-checks.yml", run("in_progress", "", 2), 130.0, failures
        )
        self.assertEqual("wait", state)
        self.assertNotIn("device-checks.yml", failures)
        state, _ = evaluate_run(
            "device-checks.yml", run("completed", "success", 2), 160.0, failures
        )
        self.assertEqual("verified", state)

    def test_persistent_failure_blocks_after_grace(self):
        failures = {}
        evaluate_run(
            "device-checks.yml", run("completed", "failure", 1), 100.0, failures
        )
        state, message = evaluate_run(
            "device-checks.yml",
            run("completed", "failure", 1),
            100.0 + RERUN_GRACE_SECONDS,
            failures,
        )
        self.assertEqual("blocked", state)
        self.assertIn("failure", message)

    def test_missing_or_running_checks_wait(self):
        failures = {}
        state, _ = evaluate_run("android.yml", None, 0.0, failures)
        self.assertEqual("wait", state)
        state, _ = evaluate_run("android.yml", run("queued"), 0.0, failures)
        self.assertEqual("wait", state)

    def test_success_is_verified(self):
        state, message = evaluate_run(
            "android.yml", run("completed", "success"), 0.0, {}
        )
        self.assertEqual("verified", state)
        self.assertIn("Verified android.yml", message)


if __name__ == "__main__":
    unittest.main()
