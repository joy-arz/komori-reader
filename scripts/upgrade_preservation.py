#!/usr/bin/env python3
"""Build/run an additive real v0.8.25 → working-tree candidate Android upgrade check.

Use a factory-clean disposable emulator, already booted by the operator:
  python3 scripts/upgrade_preservation.py build --artifacts /tmp/komori-upgrade
  python3 scripts/upgrade_preservation.py run --artifacts /tmp/komori-upgrade \\
      --serial emulator-5554 --disposable-emulator

Build needs JDK 17+ and Android SDK 36 (local.properties or SDK environment).
Both APKs use the local default debug key, and install into the .debug package.
No root, uninstall, clear, device creation, or release-signing credentials.
The fixture remains installed after success or failure; rerun on a fresh AVD.
Build snapshots sources in temporary directories, not in the current checkout.

To reuse the final CI/local debug build (code 151), build with --baseline-only,
then use `pair --artifacts DIR --app APP_APK --test ANDROID_TEST_APK`. The
test APK must contain this checkout's upgrade test/runner. For a binary-compatible
candidate it can be DIR/baseline/test.apk; the test runs in the candidate app.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import uuid


ROOT = Path(__file__).resolve().parent.parent
BASELINE = "df37f56c25ae8404c06219f2d24fbf1cc334d235"  # v0.8.25
PRODUCTION_PACKAGE = "app.komori.reader"
PACKAGE = PRODUCTION_PACKAGE + ".debug"
TEST_PACKAGE = PACKAGE + ".test"
RUNNER = TEST_PACKAGE + "/app.komori.KomoriTestRunner"
TEST = "app.komori.UpgradePreservationTest"
TEST_DIR = Path("app/src/androidTest/java/app/komori")
APK_FILES = {
    "app.apk": "app/build/outputs/apk/debug/app-debug.apk",
    "test.apk": "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk",
}


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT)


def digest(path):
    hashed = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            hashed.update(block)
    return hashed.hexdigest()


def stage_candidate(destination):
    # Scope includes newly added/unstaged Android source, but no ignored build output,
    # unrelated iOS/docs work, release keystores, or changes from another checkout.
    paths = git("ls-files", "-z", "--cached", "--others", "--exclude-standard", "--",
                "app", "gradle", "gradlew", "settings.gradle.kts",
                "build.gradle.kts", "gradle.properties").split(b"\0")
    for path in sorted(set(paths) - {b""}):
        relative = Path(os.fsdecode(path))
        if (ROOT / relative).is_file():
            (destination / relative).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(ROOT / relative, destination / relative)


def build(artifacts, baseline_only):
    if git("rev-parse", "refs/tags/v0.8.25^{commit}").decode().strip() != BASELINE:
        raise RuntimeError("v0.8.25 does not resolve to the expected released commit")
    if (artifacts / "artifacts.json").exists():
        raise RuntimeError("Use a new --artifacts directory for each build")
    artifacts.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="komori-upgrade-") as name:
        staging = Path(name)
        old = staging / "baseline"
        candidate = staging / "candidate"
        old.mkdir()
        candidate.mkdir()
        archive = staging / "baseline.tar"
        with archive.open("wb") as stream:
            subprocess.run(["git", "archive", BASELINE], cwd=ROOT, stdout=stream, check=True)
        subprocess.run(["tar", "-xf", str(archive), "-C", str(old)], check=True)
        # Only androidTest code is overlaid in the release-tag snapshot. That code
        # compiles against and instruments the real baseline (no SQL import).
        harness = [TEST_DIR / name for name in ("KomoriTestRunner.kt", "UpgradePreservationTest.kt")]
        for path in harness:
            shutil.copy2(ROOT / path, old / path)

        metadata = {"baseline_commit": BASELINE, "sha256": {}}
        stages = [("baseline", old, "150")]
        if not baseline_only:
            stages.append(("candidate", candidate, "151"))
        for label, directory, version in stages:
            if label == "candidate":
                stage_candidate(candidate)
                if any(digest(old / path) != digest(candidate / path) for path in harness):
                    raise RuntimeError("Upgrade harness changed during baseline build; rerun with stable test sources")
                metadata["candidate_head"] = git("rev-parse", "HEAD").decode().strip()
            if (ROOT / "local.properties").is_file():
                shutil.copy2(ROOT / "local.properties", directory / "local.properties")
            env = {k: v for k, v in os.environ.items() if not k.startswith("SIGNING_")}
            env.update(VERSION_CODE=version)
            env.pop("VERSION_NAME", None)
            if label == "baseline":
                env["VERSION_NAME"] = "0.8.25"
            print(f"Building {label} debug application and instrumentation", flush=True)
            subprocess.run([str(directory / "gradlew"), "--no-daemon",
                            ":app:assembleDebug", ":app:assembleDebugAndroidTest"],
                           cwd=directory, env=env, check=True)
            for filename, generated in APK_FILES.items():
                target = artifacts / label / filename
                target.parent.mkdir(exist_ok=True)
                shutil.copy2(directory / generated, target)
                metadata["sha256"][f"{label}/{filename}"] = digest(target)
        (artifacts / "artifacts.json").write_text(json.dumps(metadata, indent=2) + "\n")
    print(f"{'Baseline ready; pair with the candidate APKs' if baseline_only else 'Ready for the device phase'}: {artifacts}")


def verified_artifacts(artifacts, *labels):
    manifest = json.loads((artifacts / "artifacts.json").read_text())
    if manifest["baseline_commit"] != BASELINE:
        raise RuntimeError("Artifacts were not built from the required baseline")
    for label in labels:
        for filename in APK_FILES:
            relative = f"{label}/{filename}"
            expected = manifest["sha256"].get(relative)
            if not expected:
                raise RuntimeError(f"Incomplete artifacts: {relative}; build or pair it first")
            if digest(artifacts / relative) != expected:
                raise RuntimeError(f"APK changed after build: {relative}")
    return manifest


def pair(artifacts, app_apk, test_apk):
    manifest = verified_artifacts(artifacts, "baseline")
    if not app_apk.is_file() or not test_apk.is_file() or app_apk == test_apk:
        raise RuntimeError("Pair requires two distinct APK files: the app and its instrumentation")
    destination = artifacts / "candidate"
    destination.mkdir(exist_ok=True)
    for source, filename in ((app_apk, "app.apk"), (test_apk, "test.apk")):
        target = destination / filename
        if source != target:
            shutil.copy2(source, target)
        manifest["sha256"][f"candidate/{filename}"] = digest(target)
    manifest.pop("candidate_head", None)
    manifest["candidate_origin"] = "externally built debug APK pair"
    (artifacts / "artifacts.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print(f"Paired the baseline with the supplied debug APKs: {artifacts}")


def upgrade(args):
    artifacts = args.artifacts
    manifest = verified_artifacts(artifacts, "baseline", "candidate")

    def adb(*command, timeout=30):
        result = subprocess.run([args.adb, "-s", args.serial, *command],
                                text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                timeout=timeout)
        if result.returncode:
            raise RuntimeError(f"adb {' '.join(command)} failed ({result.returncode}):\n{result.stdout}")
        return result.stdout.strip()

    def shell(*command, **kwargs):
        return adb("shell", *command, **kwargs)

    if not (args.disposable_emulator and re.fullmatch(r"emulator-\d+", args.serial)):
        raise RuntimeError("An explicit disposable emulator serial and --disposable-emulator are required")
    if shell("getprop", "ro.kernel.qemu") != "1" or shell("getprop", "sys.boot_completed") != "1":
        raise RuntimeError("Refusing a physical device or emulator that has not finished booting")
    if re.findall(r"UserInfo\{(\d+):", shell("pm", "list", "users")) != ["0"]:
        raise RuntimeError("Expected a clean emulator with only Android user 0")
    if shell("am", "get-current-user") != "0":
        raise RuntimeError("Expected to run under Android user 0")
    installed = set(re.findall(r"^package:(\S+)$", shell("pm", "list", "packages", "-u", "--user", "0"), re.M))
    if not installed or installed.intersection({PACKAGE, TEST_PACKAGE, PRODUCTION_PACKAGE, PRODUCTION_PACKAGE + ".test"}):
        raise RuntimeError("Refusing to run with an existing Komori install or an unverified package list")

    token = uuid.uuid4().hex

    def install(label, filename, replace=False):
        flags = (["-r"] if replace else []) + (["-t"] if filename == "test.apk" else [])
        result = adb("install", *flags, str(artifacts / label / filename), timeout=180)
        if result.splitlines()[-1:] != ["Success"]:
            raise RuntimeError(f"Install failed for {label}/{filename}: {result}")

    def package_identity():
        details = shell("dumpsys", "package", PACKAGE)
        uid = re.search(r"^\s*(?:appId|userId)=(\d+)\s*$", details, re.M)
        first_install = re.search(r"^\s*firstInstallTime=(.+)$", details, re.M)
        if not uid or not first_install:
            raise RuntimeError(f"Could not read package UID and first install time:\n{details}")
        return uid[1], first_install[1]

    def instrument(phase, method):
        output = shell("am", "instrument", "-w", "-r", "-e", "class", f"{TEST}#{method}",
                       "-e", "upgradePreservationPhase", phase,
                       "-e", "upgradeFixtureToken", token, RUNNER, timeout=90)
        print(output, flush=True)
        (artifacts / f"{phase}.log").write_text(output + "\n")
        if (not re.search(r"^OK \(1 test\)$", output, re.M)
                or f"INSTRUMENTATION_STATUS: upgradePreservationCompleted={phase}" not in output):
            raise RuntimeError(f"{phase} instrumentation did not pass; see {artifacts / (phase + '.log')}")

    try:
        print("Installing v0.8.25, then creating the fixture through the old application", flush=True)
        install("baseline", "app.apk")
        install("baseline", "test.apk")
        initial_identity = package_identity()
        instrument("seed", "seedOldInstall")
        shell("am", "force-stop", PACKAGE)
        print("Replacing the APK in place and verifying from a new candidate process", flush=True)
        install("candidate", "app.apk", replace=True)
        if package_identity() != initial_identity:
            raise RuntimeError("App UID or first-install time changed during replacement")
        if manifest["sha256"]["candidate/test.apk"] != manifest["sha256"]["baseline/test.apk"]:
            install("candidate", "test.apk", replace=True)
        instrument("verify", "verifyUpdatedInstall")
        print("PASS: v0.8.25 → candidate, in-place identity, Room, DataStore, downloaded bytes/manifest and offline reader lookup")
    finally:
        print("Leaving the disposable emulator and its installed fixture intact.", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    for name in ("build", "pair", "run"):
        command = commands.add_parser(name)
        command.add_argument("--artifacts", type=lambda path: Path(path).resolve(), required=True)
        if name == "build":
            command.add_argument("--baseline-only", action="store_true")
        elif name == "pair":
            command.add_argument("--app", type=lambda path: Path(path).resolve(), required=True)
            command.add_argument("--test", type=lambda path: Path(path).resolve(), required=True)
        else:
            command.add_argument("--adb", default="adb")
            command.add_argument("--serial", required=True)
            command.add_argument("--disposable-emulator", action="store_true", required=True)
    args = parser.parse_args()
    if args.command == "build":
        build(args.artifacts, args.baseline_only)
    elif args.command == "pair":
        pair(args.artifacts, args.app, args.test)
    else:
        upgrade(args)


if __name__ == "__main__":
    main()
