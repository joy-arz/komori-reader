#!/usr/bin/env python3
"""Offline upgrade/navigation acceptance on a disposable Android emulator.

Uses synthetic pages only. --seed-disposable-fixture replaces this app's test
metadata and is refused on a physical device. Run after instrumentation, whose
normal cleanup can uninstall the debug package.
"""
import argparse
import atexit
from contextlib import closing
import hashlib
import struct
import zlib
import json
from pathlib import Path
import re
import sqlite3
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent.parent
BOOK = "11111111-1111-4111-8111-111111111111"
CHAPTER = "22222222-2222-4222-8222-222222222222"
CHAPTER_KEY = f"{BOOK}|en|?|1"
PREFERENCE = "showContinue"


def read_varint(data, pos):
    value = 0
    for shift in range(0, 70, 7):
        byte = data[pos]
        pos += 1
        value |= (byte & 127) << shift
        if byte < 128:
            return value, pos
    raise ValueError("Invalid protobuf varint")


def protobuf_fields(data):
    pos = 0
    while pos < len(data):
        tag, pos = read_varint(data, pos)
        if tag & 7 == 0:
            value, pos = read_varint(data, pos)
        elif tag & 7 == 2:
            count, pos = read_varint(data, pos)
            if pos + count > len(data):
                raise ValueError("Truncated protobuf field")
            value = data[pos:pos + count]
            pos += count
        else:
            raise ValueError("Unsupported protobuf field")
        yield tag >> 3, value


def continue_preference(preferences):
    # DataStore PreferencesMap: map entry #1, key #1, value #2, boolean #1.
    value = None
    for tag, entry in protobuf_fields(preferences):
        if tag == 1:
            fields = dict(protobuf_fields(entry))
            if fields.get(1) == PREFERENCE.encode():
                value = dict(protobuf_fields(fields[2]))[1]
    return value


def seeded_preferences(preferences):
    if continue_preference(preferences) is not None:
        raise ValueError("Expected a fresh preferences file")
    key = PREFERENCE.encode()
    entry = b"\x0a" + bytes([len(key)]) + key + b"\x12\x02\x08\x00"
    return preferences + b"\x0a" + bytes([len(entry)]) + entry


def seed_room(db, version):
    db.execute("INSERT INTO manga (id,title,description,cover,creatorsJson,status,tagsJson) VALUES (?,?,'','','[]','','[]')",
               (BOOK, "Recovery fixture"))
    db.execute("INSERT INTO shelf (mangaId,saved,liked,status,lastRelease,touched) VALUES (?,1,1,'Reading',?,1)",
               (BOOK, CHAPTER))
    chapter = {"id": CHAPTER, "attributes": {"chapter": "1", "translatedLanguage": "en", "pages": 3},
               "relationships": [{"id": BOOK, "type": "manga"}]}
    db.execute("INSERT INTO chapters (id,mangaId,json) VALUES (?,?,?)", (CHAPTER, BOOK, json.dumps(chapter)))
    db.execute("INSERT INTO progress (releaseId,mangaId,chapterKey,page,completed,scroll) VALUES (?,?,?,1,0,0.0)",
               (CHAPTER, BOOK, CHAPTER_KEY))
    if version >= 8:
        db.execute("INSERT INTO chapter_index (releaseId,mangaId,chapterKey,language,active) VALUES (?,?,?,'en',1)",
                   (CHAPTER, BOOK, CHAPTER_KEY))
        db.execute("INSERT INTO chapter_feeds (mangaId,language,releaseIds,fetchedAt) VALUES (?,'en',?,1)",
                   (BOOK, json.dumps([CHAPTER])))
        db.execute("INSERT INTO downloads (releaseId,mangaId,label,total,done,state,error,dataSaver,queuePosition) "
                   "VALUES (?,?,'Ch. 1',3,3,'Complete','',1,0)", (CHAPTER, BOOK))
    else:
        db.execute("INSERT INTO downloads VALUES (?, ?, 'Ch. 1', 3, 3, 'Complete', '', 1)", (CHAPTER, BOOK))


def synthetic_png():
    def chunk(kind, payload):
        body = kind + payload
        return struct.pack(">I", len(payload)) + body + struct.pack(">I", zlib.crc32(body))
    width, height = 40, 60
    rows = b"".join(b"\x00" + bytes((32, 96, 160)) * width for _ in range(height))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))

PNG = synthetic_png()


def find_ui_node(tree, label, package):
    return next((node for node in tree.iter("node")
                 if node.get("package") == package
                 and label in (node.get("text"), node.get("content-desc"))), None)


def offline_download_action(tree, package):
    return next((node for label in ("Read offline", "Recovery fixture")
                 if (node := find_ui_node(tree, label, package)) is not None), None)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--package", choices=["app.komori.reader", "app.komori.reader.debug"], required=True)
    parser.add_argument("--baseline", type=Path)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--stable-fixture", action="store_true",
                        help="Seed the actual stable schema and require pre/post upgrade checks")
    parser.add_argument("--metrics", type=Path)
    parser.add_argument("--seed-disposable-fixture", action="store_true", required=True)
    args = parser.parse_args()
    adb = [args.adb, "-s", args.serial]

    def run(*command, binary=False):
        result = subprocess.check_output([*adb, *command], text=not binary, timeout=120 if command[0] == "install" else 60)
        return result if binary else result.strip()

    def shell(command):
        return run("shell", command)

    def wait_for(check, message, seconds=30):
        until = time.monotonic() + seconds
        while time.monotonic() < until:
            if check():
                return
            time.sleep(.5)
        raise AssertionError(message)

    if not re.fullmatch(r"emulator-\d+", args.serial) or shell("getprop ro.kernel.qemu") != "1":
        raise SystemExit("Refusing to seed a physical device.")
    if args.stable_fixture:
        if not args.baseline or args.baseline.resolve() == args.candidate.resolve():
            parser.error("Stable acceptance requires distinct baseline and candidate APKs")
        installed = shell("pm list packages -u --user 0").splitlines()
        if (shell("getprop sys.boot_completed") != "1" or shell("am get-current-user") != "0"
                or re.findall(r"UserInfo\{(\d+):", shell("pm list users")) != ["0"]
                or not installed or any(p.startswith("package:app.komori.reader") for p in installed)):
            raise SystemExit("Stable acceptance requires a fresh disposable emulator with only user 0")
    def root_ready():
        try:
            if shell("getprop ro.kernel.qemu") != "1":
                return False
            if shell("id -u") == "0":
                return True
            run("root")
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            # Restarting adbd can drop the transport before `adb root` returns.
            pass
        return False

    wait_for(root_ready, "A rootable disposable emulator is required.", seconds=45)
    def restore_network():
        for service in ("wifi", "data"):
            subprocess.run([*adb, "shell", f"svc {service} enable"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=15)
    atexit.register(restore_network)
    shell("svc power stayon true")
    shell("settings put system screen_off_timeout 2147483647")
    shell("input keyevent KEYCODE_WAKEUP")
    shell("wm dismiss-keyguard || true")
    shell("input keyevent 82")
    if args.stable_fixture:
        # API 26's unused RCS process can crash/obscure the activity during boot.
        if "package:com.google.android.apps.messaging" in shell("pm list packages com.google.android.apps.messaging"):
            shell("am force-stop com.google.android.apps.messaging")
            shell("pm disable-user --user 0 com.google.android.apps.messaging")
        shell("svc wifi disable"); shell("svc data disable")
    baseline = args.baseline or args.candidate
    assert run("install", *(("-r",) if not args.stable_fixture else ()), str(baseline.resolve())).splitlines()[-1] == "Success"
    package = args.package
    data = f"/data/data/{package}"
    datastore = f"{data}/files/datastore/settings.preferences_pb"
    remote_db = f"{data}/databases/komori.db"
    shell(f"am start -W -n {package}/app.komori.MainActivity")
    if args.stable_fixture:
        wait_for(lambda: shell(f"test -s {datastore} && test -s {remote_db} && echo ready || true") == "ready",
                 "Baseline did not create Room and DataStore files")
    else:
        time.sleep(2)
    shell(f"am force-stop {package}")
    owner = shell(f"stat -c %u {data}")
    if not owner.isdigit():
        raise AssertionError("Invalid app owner")
    schema_directory = ROOT / "app/schemas/app.komori.data.LibraryDatabase"
    target_version = max(int(path.stem) for path in schema_directory.glob("*.json"))
    schema = json.loads((schema_directory / "5.json").read_text())["database"]
    def copy_room(path):
        path.write_bytes(run("exec-out", "cat", remote_db, binary=True))
        if shell(f"test -s {remote_db}-wal && echo yes || true") == "yes":
            Path(str(path) + "-wal").write_bytes(run("exec-out", "cat", f"{remote_db}-wal", binary=True))

    def install_identity():
        details = shell(f"dumpsys package {package}")
        first = re.search(r"^\s*firstInstallTime=(.+)$", details, re.M)
        if not first:
            raise AssertionError("Could not determine first installation time")
        return shell(f"stat -c %u {data}"), first[1]

    with tempfile.TemporaryDirectory(prefix="komori-acceptance-") as folder:
        path = Path(folder) / "fixture.db"
        if args.stable_fixture:
            copy_room(path)
        with closing(sqlite3.connect(path)) as db:
            if args.stable_fixture:
                seed_version = db.execute("PRAGMA user_version").fetchone()[0]
                assert 8 <= seed_version <= target_version, f"Unexpected baseline Room schema {seed_version}"
            else:
                seed_version = 5
                for entity in schema["entities"]:
                    db.execute(entity["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
                    for index in entity.get("indices", []):
                        db.execute(index["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
                for query in schema["setupQueries"]:
                    db.execute(query)
                db.execute("PRAGMA user_version = 5")
            seed_room(db, seed_version)
            db.commit()
            db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        # Only this explicitly disposable app fixture is replaced.
        shell(f"rm -f {data}/databases/komori.db {data}/databases/komori.db-wal {data}/databases/komori.db-shm")
        run("push", str(path), "/data/local/tmp/komori-acceptance.db")
        shell(f"mkdir -p {data}/databases {data}/files/chapters/{CHAPTER}")
        shell(f"cp /data/local/tmp/komori-acceptance.db {data}/databases/komori.db")
        page = Path(folder) / "page.png"
        page.write_bytes(PNG)
        run("push", str(page), "/data/local/tmp/komori-acceptance.png")
        saved_files = {f"{index}.img": PNG for index in range(3)}
        if args.stable_fixture:
            preferences = Path(folder) / "settings.pb"
            preferences.write_bytes(seeded_preferences(run("exec-out", "cat", datastore, binary=True)))
            run("push", str(preferences), "/data/local/tmp/komori-acceptance.pb")
            shell(f"cat /data/local/tmp/komori-acceptance.pb > {datastore}")
            digest = hashlib.sha256(PNG).hexdigest()
            saved_files.update({f"{index}.img.sha256": digest.encode() for index in range(3)})
            for index in range(3):
                shell(f"printf '%s' {digest} > {data}/files/chapters/{CHAPTER}/{index}.img.sha256")
        for index in range(3):
            shell(f"cp /data/local/tmp/komori-acceptance.png {data}/files/chapters/{CHAPTER}/{index}.img")
        shell(f"chown -R {owner}:{owner} {data}/databases {data}/files/chapters")
        shell(f"restorecon -R {data}/databases {data}/files")

        def tree():
            shell("rm -f /data/local/tmp/komori-acceptance.xml")
            shell("uiautomator dump /data/local/tmp/komori-acceptance.xml >/dev/null")
            try:
                return ET.fromstring(shell("cat /data/local/tmp/komori-acceptance.xml 2>/dev/null || true"))
            except ET.ParseError:
                # UIAutomator can return a null root during the first activity frame.
                # Return no nodes so the existing bounded wait retries the capture.
                return ET.Element("hierarchy")

        def tap_node(node):
            if node is None:
                return False
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
            shell(f"input tap {(x1+x2)//2} {(y1+y2)//2}")
            return True

        def tap(text):
            return tap_node(find_ui_node(tree(), text, package))

        def visible(text):
            return find_ui_node(tree(), text, package) is not None

        def confirm_fullscreen_tutorial():
            if shell("settings get secure immersive_mode_confirmations") == "confirmed":
                return
            deadline = time.monotonic() + 5
            while time.monotonic() < deadline:
                for node in tree().iter("node"):
                    if node.get("package") in ("android", "com.android.systemui") and node.get("text", "").casefold() == "got it":
                        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
                        shell(f"input tap {(x1+x2)//2} {(y1+y2)//2}")
                        return

        def library_ready():
            if visible("Snooze 24h"):
                tap("Snooze 24h")
            return visible("Recovery fixture")

        if args.stable_fixture:
            print(f"Checking the baseline can open its seeded Room {seed_version} Library", flush=True)
            shell(f"am start -n {package}/app.komori.MainActivity")
            wait_for(library_ready, "Baseline could not read the fixture before upgrade")
            shell(f"am force-stop {package}")
            assert continue_preference(run("exec-out", "cat", datastore, binary=True)) == 0
            initial_identity = install_identity()
        assert run("install", "-r", str(args.candidate.resolve())).splitlines()[-1] == "Success"
        if args.stable_fixture:
            assert install_identity() == initial_identity, "Package UID or first install time changed"
        shell("svc wifi disable"); shell("svc data disable")
        start = time.monotonic()
        shell(f"am start -n {package}/app.komori.MainActivity")
        print("Checking upgraded Library fixture", flush=True)
        wait_for(library_ready, "Library fixture missing after upgrade")
        library_ms = round((time.monotonic() - start) * 1000)
        wait_for(lambda: tap("Downloads"), "Downloads action missing")
        def open_offline_download():
            snapshot = tree()
            action = offline_download_action(snapshot, package)
            if action is None:
                return False
            if find_ui_node(snapshot, "Read offline", package) is None:
                # Grouped Downloads opens the title before showing its chapter actions.
                tap_node(action)
                return False
            return tap_node(action)

        start = time.monotonic()
        wait_for(open_offline_download, "Offline download could not be opened from its chapter action")
        confirm_fullscreen_tutorial()
        wait_for(lambda: visible("2 / 3"), "Saved page was not restored")
        reader_ms = round((time.monotonic() - start) * 1000)
        if args.metrics:
            args.metrics.with_suffix(".launch.gfxinfo.txt").write_text(shell(f"dumpsys gfxinfo {package} framestats"))
        print("Saved page restored; killing background process", flush=True)
        shell("am start -W -a android.intent.action.MAIN -c android.intent.category.HOME")
        time.sleep(2)
        original_pids = shell(f"pidof {package} || true").split()
        assert original_pids, "App process disappeared before the process-death exercise"
        shell(f"am kill {package}")
        time.sleep(1)
        # Some API levels retain an important background process despite am kill.
        # Root-only emulator SIGKILL models process eviction without force-stopping
        # the package or removing its saved activity/task state.
        remaining = set(shell(f"pidof {package} || true").split())
        for pid in original_pids:
            if pid in remaining:
                assert pid.isdecimal()
                shell(f"kill -9 {pid}")
        def original_processes_exited():
            running = set(shell(f"pidof {package} || true").split())
            return not running.intersection(original_pids)
        wait_for(original_processes_exited, "Original background app process did not exit")
        # API 26 can display the restored task while am start -W never returns.
        # The actual page assertion below is the readiness check.
        shell(f"am start -n {package}/app.komori.MainActivity")
        confirm_fullscreen_tutorial()
        wait_for(lambda: visible("2 / 3"), "Reader navigation lost after process death")
        print("Reader restored after process death", flush=True)
        try:
            shell("svc wifi disable"); shell("svc data disable")
            def next_page():
                if tap("Next page"):
                    return True
                # New reader sessions start immersive. Reveal controls through the viewport center.
                tap("Reading area")
                return False
            wait_for(next_page, "Next-page action missing after a reader-center tap")
            wait_for(lambda: visible("3 / 3"), "Cached reading failed without network")
        finally:
            shell("svc wifi enable"); shell("svc data enable")
        if args.metrics:
            args.metrics.write_text(json.dumps({
                "library_ui_probe_ms": library_ms, "offline_reader_ui_probe_ms": reader_ms,
                "note": "Coarse emulator timing includes ADB and UIAutomator polling; not a performance budget.",
            }, indent=2) + "\n")
            args.metrics.with_suffix(".restored.gfxinfo.txt").write_text(shell(f"dumpsys gfxinfo {package} framestats"))
        shell(f"am force-stop {package}")
        snapshot = Path(folder) / "candidate.db"
        copy_room(snapshot)
        with closing(sqlite3.connect(snapshot)) as db:
            assert db.execute("PRAGMA user_version").fetchone()[0] == target_version
            assert db.execute("SELECT saved, liked FROM shelf WHERE mangaId=?", (BOOK,)).fetchone() == (1, 1)
            assert db.execute("SELECT count(*) FROM progress WHERE mangaId=?", (BOOK,)).fetchone()[0] == 1
            assert db.execute("SELECT total,done,state FROM downloads WHERE releaseId=?", (CHAPTER,)).fetchone() == (3, 3, "Complete")
        if args.stable_fixture:
            assert continue_preference(run("exec-out", "cat", datastore, binary=True)) == 0, "Non-default DataStore preference lost"
            for filename, expected in saved_files.items():
                assert run("exec-out", "cat", f"{data}/files/chapters/{CHAPTER}/{filename}", binary=True) == expected, filename
        print(f"PASS: schema {seed_version}→{target_version}, saved/liked/progress retention, process-death reader restoration, offline page navigation")
        if args.stable_fixture:
            print("PASS: unchanged package identity, DataStore preference, saved pages and checksums")


if __name__ == "__main__":
    main()
