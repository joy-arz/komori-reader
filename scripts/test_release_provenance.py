from pathlib import Path
import tempfile
import subprocess
import unittest
from unittest.mock import patch

import release_provenance as provenance


class ReleaseProvenanceTest(unittest.TestCase):
    def test_remote_tag_resolution(self):
        ref = "refs/tags/v0.8.28"
        tag, commit = "a" * 40, "b" * 40
        annotated = f"{tag}\t{ref}\n{commit}\t{ref}^{{}}"
        self.assertEqual(commit, provenance.tag_commit(annotated, ref, tag))
        self.assertEqual(commit, provenance.tag_commit(annotated, ref, commit))
        self.assertEqual(commit, provenance.tag_commit(f"{commit}\t{ref}", ref, commit))
        with self.assertRaisesRegex(ValueError, "no longer resolves"):
            provenance.tag_commit(annotated, ref, "c" * 40)
        with self.assertRaisesRegex(ValueError, "no longer exists"):
            provenance.tag_commit("", ref, commit)

    def test_only_commits_on_main_are_allowed(self):
        with tempfile.TemporaryDirectory() as folder:
            def git(*args):
                return subprocess.run(["git", *args], cwd=folder, check=True,
                                      text=True, stdout=subprocess.PIPE).stdout.strip()

            git("init", "-q", "--initial-branch=main")
            git("config", "user.name", "Fixture")
            git("config", "user.email", "fixture@example.invalid")
            git("config", "commit.gpgsign", "false")
            (Path(folder) / "test").write_text("main ancestry\n")
            git("add", "test")
            git("commit", "-qm", "shared")
            shared = git("rev-parse", "HEAD")
            git("commit", "--allow-empty", "-qm", "main-only")
            git("update-ref", "refs/remotes/origin/main", git("rev-parse", "HEAD"))
            git("checkout", "-qb", "other", shared)
            git("commit", "--allow-empty", "-qm", "off main")
            other = git("rev-parse", "HEAD")
            tag = "v0.8.29"

            def check(commit):
                def remote_git(*args):
                    if args[0] == "ls-remote":
                        return f"{commit}\trefs/tags/{tag}"
                    return git(*args)
                with patch.object(provenance, "git", side_effect=remote_git):
                    return provenance.verify(provenance.REPOSITORY, tag, commit)

            self.assertEqual(shared, check(shared))
            with self.assertRaisesRegex(ValueError, "not on trusted main"):
                check(other)

    def test_rejects_other_repositories_before_git(self):
        with patch.object(provenance, "git") as git:
            with self.assertRaisesRegex(ValueError, "canonical repository"):
                provenance.verify("someone/other", "v0.8.29", "a" * 40)
            git.assert_not_called()
