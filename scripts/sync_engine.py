#!/usr/bin/env python3
"""Copies the game engine's files from a checkout of the pinned upstream commit into app/src/main.

Run it through scripts/sync-engine.sh (which also downloads the engine's sources). What ends up where:

  app/src/main/jni/                                   the engine's C sources (built by the NDK, see app/build.gradle.kts)
  app/src/main/jniLibs/<abi>/                         libgl4es_114.so, libunpack200.so, libjnidispatch.so (prebuilt, copied)
                                                      libng_gl4es.so ("Krypton" renderer), libopenal.so (taken out of two .aar files)
  app/src/main/assets/runtimes/jre-{8,17,21}/         the Java runtimes (universal part + the part for the chosen phone families)
  app/src/main/assets/runtimes/jna/                   JNA's native part for many JNA versions
  app/src/main/assets/app_runtime/lwjgl/<version>/    LWJGL jars and, taken out of two .aar files, its native libraries per ABI
  app/src/main/assets/components/                     helper jars (game start, Java window support) and the log4j files
  app/src/main/assets/licenses/                       the licence texts of everything above
  app/src/main/assets/engine-source.txt               where the files came from (shown in the app's About screen)

Only the Python standard library is used. Nothing is copied that is not in the lists below, and every file the lists name must
exist, otherwise the script stops with an error and the build must not go on.
"""
import argparse
import os
import re
import shutil
import sys
import zipfile

ABI_TO_CPU = {"arm64-v8a": "arm64", "armeabi-v7a": "arm"}
JRES = ["jre-8", "jre-17", "jre-21"]
LWJGL_VERSIONS = ["3.3.3", "3.4.1"]
PREBUILT_LIBS = ["libgl4es_114.so", "libunpack200.so", "libjnidispatch.so"]
COMPONENT_DIRS = ["launcher", "caciocavallo", "caciocavallo17"]
LOG4J_FILES = ["log4j-1.7.xml", "log4j-1.12.xml"]
LICENCE_FILES = [
    "lwjgl_license", "gl4es_license", "ng_gl4es_license", "bhook_license", "fcl_license", "hmcl_license",
    "apache_license_2", "lgpl_3_license", "xz_java_license",
]
# folders this script owns inside app/src/main: they are emptied before every run
OWNED = ["jni", "jniLibs", "assets/runtimes", "assets/app_runtime", "assets/components", "assets/licenses", "assets/engine-source.txt"]

SAFE_NAME = re.compile(r"^[A-Za-z0-9_.+-]+$")


class SyncError(Exception):
    pass


def fail(message):
    raise SyncError(message)


def need_file(path):
    if not os.path.isfile(path):
        fail("The engine sources lack a file the app needs: " + path)
    if os.path.getsize(path) == 0:
        fail("The engine file is empty: " + path)
    return path


def copy_file(src, dst):
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    shutil.copyfile(need_file(src), dst)


def copy_tree(src, dst):
    if not os.path.isdir(src):
        fail("The engine sources lack a folder the app needs: " + src)
    shutil.copytree(src, dst, ignore=shutil.ignore_patterns(".git*"))


def clean(app_main):
    for name in OWNED:
        target = os.path.join(app_main, name)
        if os.path.islink(target) or os.path.isfile(target):
            os.remove(target)
        elif os.path.isdir(target):
            shutil.rmtree(target)


def extract_matching(aar_path, pattern, destination_for):
    """Copies every member of the .aar (a zip file) whose name matches [pattern]; [destination_for] maps the match to a path
    (or None to skip the member). Destination paths are built from the regex groups, which only allow safe characters,
    never from the member name, so a made-up archive cannot write outside the target."""
    count = 0
    with zipfile.ZipFile(need_file(aar_path)) as archive:
        for info in archive.infolist():
            if info.is_dir():
                continue
            match = pattern.match(info.filename)
            if not match:
                continue
            destination = destination_for(match)
            if destination is None:
                continue
            os.makedirs(os.path.dirname(destination), exist_ok=True)
            with archive.open(info) as source, open(destination, "wb") as target:
                shutil.copyfileobj(source, target)
            count += 1
    return count


def sync(engine_src, app_main, abis, repository, commit):
    module = os.path.join(engine_src, "ZalithLauncher")
    main = os.path.join(module, "src", "main")
    assets_src = os.path.join(main, "assets")
    libs = os.path.join(module, "libs")
    assets = os.path.join(app_main, "assets")
    jni_libs = os.path.join(app_main, "jniLibs")
    summary = []

    need_file(os.path.join(main, "jni", "Android.mk"))
    clean(app_main)

    # ---- native sources
    copy_tree(os.path.join(main, "jni"), os.path.join(app_main, "jni"))
    summary.append("native sources: " + str(sum(len(files) for _, _, files in os.walk(os.path.join(app_main, "jni")))) + " files")

    # ---- prebuilt libraries per phone family
    for abi in abis:
        for name in PREBUILT_LIBS:
            copy_file(os.path.join(main, "jniLibs", abi, name), os.path.join(jni_libs, abi, name))

    # ---- libraries that are only shipped inside .aar files
    def aar_libs(aar_name, wanted):
        pattern = re.compile(r"^jni/(arm64-v8a|armeabi-v7a)/(" + "|".join(re.escape(w) for w in wanted) + r")$")
        found = extract_matching(
            os.path.join(libs, aar_name), pattern,
            lambda m: os.path.join(jni_libs, m.group(1), m.group(2)) if m.group(1) in abis else None,
        )
        if found != len(abis) * len(wanted):
            fail("%s should hold %d library file(s) for %s, found %d" % (aar_name, len(abis) * len(wanted), ",".join(abis), found))

    aar_libs("NG-GL4ES-release.aar", ["libng_gl4es.so"])
    aar_libs("openal-soft-release.aar", ["libopenal.so"])
    summary.append("native libraries per ABI: " + ", ".join(sorted(os.listdir(os.path.join(jni_libs, abis[0])))))

    # ---- Java runtimes
    for jre in JRES:
        source = os.path.join(assets_src, "runtimes", jre)
        target = os.path.join(assets, "runtimes", jre)
        copy_file(os.path.join(source, "version"), os.path.join(target, "version"))
        copy_file(os.path.join(source, "universal.tar.xz"), os.path.join(target, "universal.tar.xz"))
        for abi in abis:
            name = "bin-%s.tar.xz" % ABI_TO_CPU[abi]
            copy_file(os.path.join(source, name), os.path.join(target, name))
    summary.append("Java runtimes: " + ", ".join(JRES))

    # ---- JNA
    for name in ("version", "jna-arm64.zip"):
        copy_file(os.path.join(assets_src, "runtimes", "jna", name), os.path.join(assets, "runtimes", "jna", name))

    # ---- LWJGL: jars and version marker from the sources, native libraries from the .aar files
    for version in LWJGL_VERSIONS:
        source = os.path.join(assets_src, "app_runtime", "lwjgl", version)
        target = os.path.join(assets, "app_runtime", "lwjgl", version)
        need_file(os.path.join(source, "version"))
        jars = sorted(n for n in os.listdir(source) if n.endswith(".jar"))
        if not any(n.startswith("lwjgl-%s-merged-modules" % version) or n == "lwjgl.jar" for n in jars):
            fail("The LWJGL %s folder holds no LWJGL jar" % version)
        for name in ["version"] + jars:
            copy_file(os.path.join(source, name), os.path.join(target, name))

        pattern = re.compile(r"^assets/app_runtime/lwjgl/(" + re.escape(version) + r")/natives/(arm64-v8a|armeabi-v7a)/([A-Za-z0-9_.+-]+\.so)$")
        found = extract_matching(
            os.path.join(libs, "lwjgl-%s-natives-release.aar" % version), pattern,
            lambda m: os.path.join(assets, "app_runtime", "lwjgl", m.group(1), "natives", m.group(2), m.group(3)) if m.group(2) in abis else None,
        )
        for abi in abis:
            core = os.path.join(assets, "app_runtime", "lwjgl", version, "natives", abi, "liblwjgl.so")
            if not os.path.isfile(core):
                fail("LWJGL %s has no liblwjgl.so for %s" % (version, abi))
        summary.append("LWJGL %s: %d jars, %d native libraries" % (version, len(jars), found))

    # ---- helper components
    for name in COMPONENT_DIRS:
        copy_tree(os.path.join(assets_src, "components", name), os.path.join(assets, "components", name))
        need_file(os.path.join(assets, "components", name, "version"))
    for name in LOG4J_FILES:
        copy_file(os.path.join(assets_src, "components", name), os.path.join(assets, "components", name))

    # ---- licences: the engine's own texts, the ones inside the .aar files, and the GPL of the whole work
    licences = os.path.join(assets, "licenses")
    for name in LICENCE_FILES:
        copy_file(os.path.join(main, "res", "raw", name + ".txt"), os.path.join(licences, name + ".txt"))
    copy_file(os.path.join(engine_src, "LICENSE"), os.path.join(licences, "GPL-3.0-engine.txt"))
    licence_pattern = re.compile(r"^assets/licenses/([A-Za-z0-9_.+-]+)$")
    for aar_name in ["openal-soft-release.aar", "lwjgl-3.3.3-natives-release.aar", "lwjgl-3.4.1-natives-release.aar"]:
        extract_matching(
            os.path.join(libs, aar_name), licence_pattern,
            lambda m: os.path.join(licences, m.group(1) if "." in m.group(1) else m.group(1) + ".txt"),
        )
    summary.append("licence texts: %d" % len(os.listdir(licences)))

    # ---- where it all came from
    with open(os.path.join(assets, "engine-source.txt"), "w", encoding="utf-8") as out:
        out.write("repository=%s\ncommit=%s\nabis=%s\n" % (repository, commit, ",".join(abis)))

    return summary


def check_complete(app_main, abis):
    """A last look at the result: the files the build and the app cannot work without."""
    problems = []
    must = ["jni/Android.mk", "jni/Application.mk", "assets/engine-source.txt", "assets/licenses/GPL-3.0-engine.txt"]
    for jre in JRES:
        must += ["assets/runtimes/%s/version" % jre, "assets/runtimes/%s/universal.tar.xz" % jre]
        must += ["assets/runtimes/%s/bin-%s.tar.xz" % (jre, ABI_TO_CPU[abi]) for abi in abis]
    must += ["assets/runtimes/jna/version", "assets/runtimes/jna/jna-arm64.zip"]
    for version in LWJGL_VERSIONS:
        must += ["assets/app_runtime/lwjgl/%s/version" % version]
        must += ["assets/app_runtime/lwjgl/%s/natives/%s/liblwjgl.so" % (version, abi) for abi in abis]
    for name in COMPONENT_DIRS:
        must.append("assets/components/%s/version" % name)
    must += ["assets/components/" + name for name in LOG4J_FILES]
    for abi in abis:
        must += ["jniLibs/%s/%s" % (abi, name) for name in PREBUILT_LIBS + ["libng_gl4es.so", "libopenal.so"]]
    for relative in must:
        path = os.path.join(app_main, relative)
        if not os.path.isfile(path) or os.path.getsize(path) == 0:
            problems.append(relative)
    return problems


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--engine-src", required=True, help="folder with the engine's sources (contains ZalithLauncher/)")
    parser.add_argument("--app-main", required=True, help="app/src/main of this project")
    parser.add_argument("--abis", default="arm64-v8a,armeabi-v7a")
    parser.add_argument("--repository", required=True)
    parser.add_argument("--commit", required=True)
    args = parser.parse_args()

    abis = [a for a in args.abis.split(",") if a]
    if not abis or any(a not in ABI_TO_CPU for a in abis) or len(set(abis)) != len(abis):
        print("--abis must list arm64-v8a and/or armeabi-v7a, each at most once", file=sys.stderr)
        return 2
    if not re.fullmatch(r"[0-9a-f]{40}", args.commit):
        print("--commit must be a full commit id", file=sys.stderr)
        return 2
    try:
        summary = sync(args.engine_src, args.app_main, abis, args.repository, args.commit)
        problems = check_complete(args.app_main, abis)
    except SyncError as error:
        print("ENGINE SYNC FAILED: %s" % error, file=sys.stderr)
        return 1
    if problems:
        print("ENGINE SYNC FAILED: these files are missing after the copy:", file=sys.stderr)
        for p in problems:
            print("  " + p, file=sys.stderr)
        return 1
    total = 0
    for name in OWNED:
        path = os.path.join(args.app_main, name)
        if os.path.isfile(path):
            total += os.path.getsize(path)
        for folder, _, files in os.walk(path):
            total += sum(os.path.getsize(os.path.join(folder, f)) for f in files)
    for line in summary:
        print("  " + line)
    print("Engine files are in place for %s (%.1f MB)." % (", ".join(abis), total / 1048576.0))
    return 0


if __name__ == "__main__":
    sys.exit(main())
