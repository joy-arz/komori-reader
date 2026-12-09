#!/usr/bin/env python3
"""Compare minified APK reader PSS on a fresh, disposable rootable emulator.

Use local test-signed APKs with matching signatures. This is a paged,
synthetic offline workload, not a physical-device or worst-case benchmark.
The script refuses an existing app install and only creates new fixture files.
"""
import argparse
import json
from pathlib import Path
import re
import sqlite3
import struct
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET
import zlib


PACKAGE = "app.komori.reader"
BOOK = "11111111-1111-4111-8111-111111111111"
CHAPTER = "22222222-2222-4222-8222-222222222222"
ROOT = Path(__file__).resolve().parent.parent


def page_bytes():
    width, height = 1200, 1800

    def chunk(kind, body):
        data = kind + body
        return struct.pack(">I", len(body)) + data + struct.pack(">I", zlib.crc32(data))

    rows = b"".join(b"\x00" + (bytes((32, 68 + (y // 90) % 2 * 80, 130)) * width) for y in range(height))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--disposable-emulator", action="store_true", required=True)
    parser.add_argument("--baseline", type=Path, required=True)
    parser.add_argument("--candidate", type=Path, required=True)
    args = parser.parse_args()

    def adb(*command):
        return subprocess.check_output(["adb", "-s", args.serial, *command], text=True, timeout=120).strip()

    def shell(command):
        return adb("shell", command)

    if not re.fullmatch(r"emulator-\d+", args.serial) or shell("getprop ro.kernel.qemu") != "1":
        parser.error("A disposable emulator is required.")
    if shell("getprop sys.boot_completed") != "1" or shell("am get-current-user") != "0":
        parser.error("Wait for Android user 0 to finish booting.")
    installed = shell("pm list packages -u --user 0").splitlines()
    if not installed or any(p.removeprefix("package:").startswith(PACKAGE) for p in installed):
        parser.error("Use a fresh emulator without any Komori variant installed.")
    adb("root")
    adb("wait-for-device")
    if shell("id -u") != "0":
        parser.error("A rootable test system image is required.")
    shell("svc power stayon true; wm dismiss-keyguard; wm size 360x640; wm density 160")
    shell("settings put secure immersive_mode_confirmations confirmed")
    adb("install", "--no-incremental", str(args.baseline.resolve()))
    base = f"/data/data/{PACKAGE}"
    owner = shell(f"stat -c %u {base}")
    if not owner.isdecimal() or shell(f"test ! -e {base}/databases/komori.db && echo new") != "new":
        raise RuntimeError("The installed app is not a fresh fixture.")
    schema = json.loads((ROOT / "app/schemas/app.komori.data.LibraryDatabase/8.json").read_text())["database"]
    with tempfile.TemporaryDirectory(prefix="komori-reader-bench-") as directory:
        db = Path(directory) / "fixture.db"
        with sqlite3.connect(db) as connection:
            for entity in schema["entities"]:
                connection.execute(entity["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
                for index in entity.get("indices", []):
                    connection.execute(index["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
            for query in schema["setupQueries"]:
                connection.execute(query)
            connection.execute("PRAGMA user_version = 8")
            connection.execute("INSERT INTO manga (id,title,description,cover,creatorsJson,status,tagsJson) VALUES (?,?,'','','[]','','[]')",
                               (BOOK, "Offline benchmark"))
            connection.execute("INSERT INTO shelf (mangaId,saved,liked,status,lastRelease,touched) VALUES (?,1,0,'Reading',?,1)",
                               (BOOK, CHAPTER))
            chapter = {"id": CHAPTER, "attributes": {"chapter": "1", "translatedLanguage": "en", "pages": 3},
                       "relationships": [{"id": BOOK, "type": "manga"}]}
            connection.execute("INSERT INTO chapters VALUES (?,?,?)", (CHAPTER, BOOK, json.dumps(chapter)))
            connection.execute("INSERT INTO downloads (releaseId,mangaId,label,total,done,state,error,dataSaver,queuePosition) "
                               "VALUES (?,?,'Ch. 1',3,3,'Complete','',0,0)", (CHAPTER, BOOK))
        page = Path(directory) / "page.png"
        page.write_bytes(page_bytes())
        storage = f"{base}/files/chapters/{CHAPTER}"
        shell(f"mkdir -p {base}/databases {storage}")
        adb("push", str(db), f"{base}/databases/komori.db")
        for index in range(3):
            adb("push", str(page), f"{storage}/{index}.img")
        shell(f"chown -R {owner}:{owner} {base}/databases {base}/files/chapters; restorecon -R {base}/databases {base}/files/chapters")

    def find(label):
        shell("uiautomator dump /data/local/tmp/komori-reader-benchmark.xml >/dev/null")
        nodes = ET.fromstring(shell("cat /data/local/tmp/komori-reader-benchmark.xml")).iter("node")
        return next((n for n in nodes if label in (n.get("text"), n.get("content-desc"))), None)

    def reader_pss():
        shell(f"am start -S -W -n {PACKAGE}/app.komori.MainActivity --ez showDownloads true")
        download = find("Read offline")
        if download is None:
            raise RuntimeError("Offline fixture not visible.")
        left, top, right, bottom = map(int, re.findall(r"\d+", download.get("bounds")))
        shell(f"input tap {(left + right) // 2} {(top + bottom) // 2}")
        if find("1 / 3") is None:
            raise RuntimeError("Offline reader did not display the first page.")
        time.sleep(2)  # Let page presentation and preloading settle before sampling.
        samples = []
        for _ in range(3):
            match = re.search(r"TOTAL PSS:\s*(\d+)", shell(f"dumpsys meminfo {PACKAGE}"))
            if match is None:
                raise RuntimeError("Could not read app PSS.")
            samples.append(int(match[1]))
        return samples

    baseline = reader_pss()
    shell(f"am force-stop {PACKAGE}")
    adb("install", "--no-incremental", "-r", str(args.candidate.resolve()))
    print(json.dumps({"unit": "KiB PSS", "baseline": baseline, "candidate": reader_pss()}, indent=2))


if __name__ == "__main__":
    main()
