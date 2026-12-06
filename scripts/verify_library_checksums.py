#!/usr/bin/env python3
"""Checks the three replacement libraries named in AndroidLibraries.kt against Maven Central.

The launcher swaps a few of Minecraft's own libraries for newer ones that work on Android. Their SHA-1 and size are written
into app/src/main/java/com/mf/minecraftlauncher/core/AndroidLibraries.kt; a wrong value there can only make a download fail
(the launcher never installs a file that does not match), but this script finds such a mistake before anyone installs.

    python3 -I scripts/verify_library_checksums.py          download each file over HTTPS and compare
    python3 -I scripts/verify_library_checksums.py --list   only print what would be checked (no network)

Exit code: 0 all match, 1 a mismatch or a download problem, 2 the source file has an unexpected shape.
"""
import hashlib
import re
import sys
import urllib.request
from pathlib import Path

SOURCE = Path(__file__).resolve().parent.parent / "app/src/main/java/com/mf/minecraftlauncher/core/AndroidLibraries.kt"
PATTERN = re.compile(r'Replacement\("([A-Za-z0-9_.\-]+:[A-Za-z0-9_.\-]+:[A-Za-z0-9_.\-]+)",\s*"([0-9a-f]{40})",\s*(\d+)L\)')
MAX_BYTES = 64 * 1024 * 1024


def entries(text):
    found = []
    for coordinates, sha1, size in PATTERN.findall(text):
        group, artifact, version = coordinates.split(":")
        path = f"{group.replace('.', '/')}/{artifact}/{version}/{artifact}-{version}.jar"
        found.append((coordinates, f"https://repo1.maven.org/maven2/{path}", sha1, int(size)))
    return found


def main(argv):
    list_only = "--list" in argv
    found = entries(SOURCE.read_text(encoding="utf-8"))
    if len(found) != 3:
        print(f"expected 3 replacement libraries in {SOURCE.name}, found {len(found)}", file=sys.stderr)
        return 2
    failed = False
    for coordinates, url, sha1, size in found:
        if list_only:
            print(f"{coordinates}\n  {url}\n  sha1 {sha1}, {size} bytes")
            continue
        try:
            with urllib.request.urlopen(url, timeout=60) as response:  # https only: the URL is built above
                data = response.read(MAX_BYTES + 1)
        except Exception as error:  # a download problem is a failure, not a pass
            print(f"FAIL {coordinates}: could not download ({error})")
            failed = True
            continue
        actual = hashlib.sha1(data).hexdigest()
        if len(data) > MAX_BYTES or actual != sha1 or len(data) != size:
            print(f"FAIL {coordinates}: sha1 {actual} size {len(data)}, expected sha1 {sha1} size {size}")
            failed = True
        else:
            print(f"ok   {coordinates}")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
