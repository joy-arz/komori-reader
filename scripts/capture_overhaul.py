#!/usr/bin/env python3
"""Capture native overhaul layouts using installed debug and instrumentation APKs.

Run only on a disposable emulator. The test adds synthetic titles and downloads;
it never needs production credentials or a live manga source.
"""
import argparse
from pathlib import Path
import re
import subprocess


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--disposable-emulator", action="store_true", required=True)
    parser.add_argument("--size", choices=["360x640", "411x891", "800x1024"])
    parser.add_argument("--theme", choices=["light", "dark"])
    parser.add_argument("--large", action="store_true", help="Also capture 200%% with system animations disabled")
    args = parser.parse_args()

    def adb(*command):
        return subprocess.check_output(["adb", "-s", args.serial, *command], text=True, timeout=180).strip()

    if not re.fullmatch(r"emulator-\d+", args.serial) or adb("shell", "getprop", "ro.kernel.qemu") != "1":
        parser.error("A disposable emulator is required.")
    args.output.mkdir(parents=True, exist_ok=True)
    sizes = [args.size] if args.size else ["360x640", "411x891", "800x1024"]
    themes = [args.theme] if args.theme else ["light", "dark"]
    screens = ["library", "library-empty", "discover", "discover-error", "authors", "downloads", "settings", "title", "reader"]
    keys = {"system": ("font_scale",), "global": ("animator_duration_scale", "transition_animation_scale", "window_animation_scale")}
    original = {(ns, key): adb("shell", "settings", "get", ns, key) for ns in keys for key in keys[ns]}
    geometry = {kind: re.search(r"Override \w+: (\S+)", adb("shell", "wm", kind)) for kind in ("size", "density")}
    try:
        adb("shell", "wm", "density", "160")
        for scale in ["1.0", "2.0"] if args.large else ["1.0"]:
            adb("shell", "settings", "put", "system", "font_scale", scale)
            for key in keys["global"]:
                adb("shell", "settings", "put", "global", key, "0" if scale == "2.0" else "1")
            for size in sizes:
                adb("shell", "wm", "size", size)
                for theme in themes:
                    name = f"{size}-{theme}" + ("-large" if scale == "2.0" else "")
                    output = adb("shell", "am", "instrument", "-w", "-r",
                                 "-e", "class", "app.komori.OverhaulScreensTest#capturesNativeScreens",
                                 "-e", "capture", name,
                                 "app.komori.reader.debug.test/app.komori.KomoriTestRunner")
                    (args.output / f"{name}.log").write_text(output + "\n")
                    if not re.search(r"^OK \(1 test\)$", output, re.M):
                        raise RuntimeError(f"Capture failed: {name}\n{output}")
                    for screen in screens:
                        file = f"komori-{name}-{screen}.png"
                        adb("pull", f"/data/local/tmp/{file}", str(args.output / file))
                    print(name, "captured", flush=True)
    finally:
        for (ns, key), value in original.items():
            if value == "null":
                adb("shell", "settings", "delete", ns, key)
            else:
                adb("shell", "settings", "put", ns, key, value)
        for kind, previous in geometry.items():
            adb("shell", "wm", kind, previous[1] if previous else "reset")


if __name__ == "__main__":
    main()
