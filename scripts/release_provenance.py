#!/usr/bin/env python3
"""Confirm the event resolves to the current canonical tag on trusted main."""
import argparse
import re
import subprocess


REPOSITORY = "joy-arz/komori-reader"
SHA = r"[0-9a-f]{40}"
TAG_PATTERN = r"v[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9]+(?:[.-][A-Za-z0-9]+)*)?"


def git(*args):
    return subprocess.run(["git", *args], text=True, check=True,
                          stdout=subprocess.PIPE, timeout=60).stdout.strip()


def tag_commit(lines, ref, event_sha):
    refs = {}
    for line in lines.splitlines():
        sha, name = line.split("\t")
        if name not in (ref, ref + "^{}") or name in refs or not re.fullmatch(SHA, sha):
            raise ValueError("Invalid remote tag response")
        refs[name] = sha
    if ref not in refs:
        raise ValueError("Tag no longer exists")
    commit = refs.get(ref + "^{}", refs[ref])
    if event_sha not in (commit, refs[ref]):
        raise ValueError("Tag no longer resolves to the release event")
    return commit


def verify(repo, tag, event_sha):
    if repo != REPOSITORY or not re.fullmatch(TAG_PATTERN, tag) or not re.fullmatch(SHA, event_sha):
        raise ValueError("Expected a version tag push to the canonical repository")
    ref = f"refs/tags/{tag}"
    commit = tag_commit(git("ls-remote", f"https://github.com/{repo}.git", ref, ref + "^{}"),
                        ref, event_sha)
    # Workflow checks out main (full history), not branch or tag contents chosen by the event.
    main = git("rev-parse", "refs/remotes/origin/main^{commit}")
    if git("merge-base", main, commit) != commit:
        raise ValueError("Release tag is not on trusted main ancestry")
    return commit


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", required=True)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--event-sha", required=True)
    args = parser.parse_args()
    print(verify(args.repo, args.tag, args.event_sha))
