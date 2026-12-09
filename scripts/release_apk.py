#!/usr/bin/env python3
"""Pin the production signer and carry verified APK bytes through release acceptance."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile

from release_provenance import REPOSITORY, TAG_PATTERN


PACKAGE = "app.komori.reader"
# Observed with apksigner 35.0.0 --print-certs on the public v0.8.28 APK after
# matching its SHA-256 (068382bef90b7abe928d210bf23a33278cc2e0919316e16a700853ddca48d11c)
# to the GitHub release API, published SHA256SUMS.txt and update.json.
SIGNER = "0f654f439d6059cf8caea9fa1d5403342cc47b1b5a8228bf90e2858ec423d5fd"
HEX = r"[a-f0-9]{64}"


def command(*args):
    return subprocess.run(args, check=True, text=True, stdout=subprocess.PIPE,
                          timeout=120).stdout


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def require_hash(path, expected):
    if not re.fullmatch(HEX, expected) or sha256(path) != expected:
        raise ValueError(f"Unexpected SHA-256: {path}")


def apk_identity(apk):
    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools" / "35.0.0"
    certs = command(str(tools / "apksigner"), "verify", "--verbose", "--print-certs", str(apk))
    signers = re.findall(r"^Signer #\d+ certificate SHA-256 digest: (\w+)\s*$", certs, re.M)
    if signers != [SIGNER] or "Number of signers: 1" not in certs.splitlines():
        raise ValueError(f"APK does not have exactly the pinned production signer: {apk}")
    badging = command(str(tools / "aapt"), "dump", "badging", str(apk))
    package = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'", badging, re.M)
    if not package or package[1] != PACKAGE or "application-debuggable" in badging.splitlines():
        raise ValueError(f"APK is not a production {PACKAGE} release: {apk}")
    return package[3], int(package[2])


def stable_asset(release):
    tag = release["tag_name"]
    if release["draft"] or release["prerelease"] or not re.fullmatch(TAG_PATTERN, tag) or "-" in tag:
        raise ValueError("Expected a published stable baseline")
    name = f"komori-{tag[1:]}.apk"
    assets = [a for a in release["assets"] if a["name"].endswith(".apk")]
    if len(assets) != 1:
        raise ValueError("Expected exactly one stable APK")
    asset = assets[0]
    if asset["name"] != name or asset["state"] != "uploaded" or not re.fullmatch(
            "sha256:" + HEX, asset.get("digest") or ""):
        raise ValueError("Stable APK lacks the canonical name or GitHub SHA-256 digest")
    return {"tag": tag, "release_id": release["id"], "asset_id": asset["id"],
            "sha256": asset["digest"].removeprefix("sha256:"), "name": name}


def latest_stable():
    return stable_asset(json.loads(command("gh", "api", f"repos/{REPOSITORY}/releases/latest")))


def download_stable(directory):
    baseline = latest_stable()
    directory.mkdir()
    with tempfile.TemporaryDirectory() as temporary:
        downloaded = Path(temporary) / baseline["name"]
        command("gh", "release", "download", baseline["tag"], "--repo", REPOSITORY,
                "--pattern", baseline["name"], "--dir", temporary)
        require_hash(downloaded, baseline["sha256"])
        version, _ = apk_identity(downloaded)
        if version != baseline["tag"][1:]:
            raise ValueError("Stable APK versionName does not match its tag")
        (directory / "app.apk").write_bytes(downloaded.read_bytes())
    (directory / "stable.json").write_text(json.dumps(baseline) + "\n")


def validate_pair(baseline, candidate, version, code):
    old_version, old_code = apk_identity(baseline)
    if apk_identity(candidate) != (version, code) or code <= old_code:
        raise ValueError(f"Candidate identity must be {PACKAGE} {version} ({code}), "
                         f"and versionCode must exceed stable {old_version} ({old_code})")


def artifact_digests(dist, version):
    expected = {f"komori-{version}.apk", "SHA256SUMS.txt", "update.json"}
    if {p.name for p in dist.iterdir()} != expected:
        raise ValueError("Unexpected release asset set")
    return {name: sha256(dist / name) for name in sorted(expected)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("download", "verify", "digests", "verify-dist", "still-current", "hash"))
    parser.add_argument("--baseline", type=Path)
    parser.add_argument("--candidate", type=Path)
    parser.add_argument("--stable-metadata")
    parser.add_argument("--version")
    parser.add_argument("--code", type=int)
    parser.add_argument("--expected")
    args = parser.parse_args()
    if args.operation == "download":
        download_stable(args.baseline)
    elif args.operation == "verify":
        validate_pair(args.baseline, args.candidate, args.version, args.code)
    elif args.operation == "still-current":
        if latest_stable() != json.loads(args.stable_metadata):
            raise ValueError("Latest stable changed since acceptance; re-run the entire release")
    elif args.operation in ("digests", "verify-dist"):
        digests = artifact_digests(args.candidate, args.version)
        if args.operation == "digests":
            print(json.dumps(digests, separators=(",", ":")))
        elif digests != json.loads(args.expected):
            raise ValueError("Publication assets differ from the signed build")
    else:
        require_hash(args.candidate, args.expected)


if __name__ == "__main__":
    main()
