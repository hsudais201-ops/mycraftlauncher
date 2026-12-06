#!/usr/bin/env python3
"""Builds the Feature Store that the launcher downloads from.

  store/sources/<id>/manifest.json + icon.png   what a feature is (edited by hand)
  store/packages/<id>-<version>.zip             the package the launcher installs (made here)
  store/icons/<id>.png                          the icon shown in the store before installing (made here)
  store/catalog.json                            the list of features, with SHA-256 and sizes (made here)

  python3 scripts/build_store.py           rebuilds the three generated parts
  python3 scripts/build_store.py --check    changes nothing; fails if the generated parts do not match the sources

The rules below are the same ones the app applies to what it downloads (FeatureModel.kt / FeatureCatalog.kt), and every
entryScreen must be a screen that the app really contains, so a package that the app would refuse cannot be published.
Packages are built the same way every time (fixed dates, fixed order) so --check is meaningful.
"""
import hashlib, io, json, os, re, sys, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
STORE = os.path.join(ROOT, "store")
SOURCES = os.path.join(STORE, "sources")
FEATURES_SRC = os.path.join(ROOT, "app", "src", "main", "java", "com", "mf", "minecraftlauncher", "features")

ID = re.compile(r"^[a-z0-9][a-z0-9-]{0,31}$")
VERSION = re.compile(r"^[0-9]{1,4}(\.[0-9]{1,4}){1,3}$")
SCREEN = re.compile(r"^[a-z0-9][a-z0-9_]{0,39}$")
ICON = re.compile(r"^[a-z0-9][a-z0-9_-]{0,31}\.png$")
MAX_NAME, MAX_DESCRIPTION = 40, 300
MAX_ICON, MAX_PACKAGE = 256 * 1024, 8 * 1024 * 1024
PNG_MAGIC = b"\x89PNG\r\n\x1a\n"


class Problem(Exception):
    pass


def known_screens():
    """The entryScreen names the app has a screen for: `const val ID = "..."` in the app's features folder."""
    found = set()
    for name in sorted(os.listdir(FEATURES_SRC)):
        if name.endswith(".kt"):
            with open(os.path.join(FEATURES_SRC, name), encoding="utf-8") as f:
                found.update(re.findall(r'const val ID = "([a-z0-9_]+)"', f.read()))
    return found


def clean_line(text, limit):
    return isinstance(text, str) and 0 < len(text.strip()) <= limit and text == text.strip() and not any(ord(c) < 32 or ord(c) == 127 for c in text)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def read_source(feature_id, screens):
    folder = os.path.join(SOURCES, feature_id)
    with open(os.path.join(folder, "manifest.json"), "rb") as f:
        manifest_bytes = f.read()
    manifest = json.loads(manifest_bytes.decode("utf-8"))
    with open(os.path.join(folder, "icon.png"), "rb") as f:
        icon = f.read()
    where = "store/sources/%s" % feature_id
    if manifest.get("id") != feature_id or not ID.match(feature_id):
        raise Problem("%s: the id in manifest.json must be the folder name, lower case letters, digits and hyphens" % where)
    if not clean_line(manifest.get("name"), MAX_NAME):
        raise Problem("%s: name must be one line of 1 to %d characters" % (where, MAX_NAME))
    if not clean_line(manifest.get("description"), MAX_DESCRIPTION):
        raise Problem("%s: description must be one line of 1 to %d characters" % (where, MAX_DESCRIPTION))
    if not VERSION.match(str(manifest.get("version", ""))):
        raise Problem("%s: version must look like 1.0.0" % where)
    if not SCREEN.match(str(manifest.get("entryScreen", ""))):
        raise Problem("%s: entryScreen is not a valid screen name" % where)
    if manifest["entryScreen"] not in screens:
        raise Problem("%s: the app has no screen called '%s' (screens it has: %s)" % (where, manifest["entryScreen"], ", ".join(sorted(screens)) or "none"))
    if manifest.get("icon") != "icon.png" or not ICON.match(manifest["icon"]):
        raise Problem('%s: "icon" must be "icon.png"' % where)
    if not icon.startswith(PNG_MAGIC) or len(icon) > MAX_ICON:
        raise Problem("%s: icon.png must be a PNG of at most %d bytes" % (where, MAX_ICON))
    # the package carries the manifest exactly as written
    return manifest, manifest_bytes, icon


def make_package(manifest_bytes, icon):
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for name, data in (("icon.png", icon), ("manifest.json", manifest_bytes)):
            info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            z.writestr(info, data)
    data = out.getvalue()
    if len(data) > MAX_PACKAGE:
        raise Problem("a package is bigger than %d bytes" % MAX_PACKAGE)
    return data


def build():
    """Returns {relative path inside store/: bytes} for everything that is generated."""
    screens = known_screens()
    ids = sorted(d for d in os.listdir(SOURCES) if os.path.isdir(os.path.join(SOURCES, d)))
    if not ids:
        raise Problem("store/sources has no features")
    files, entries = {}, []
    for feature_id in ids:
        manifest, manifest_bytes, icon = read_source(feature_id, screens)
        package = make_package(manifest_bytes, icon)
        package_path = "packages/%s-%s.zip" % (feature_id, manifest["version"])
        icon_path = "icons/%s.png" % feature_id
        files[package_path] = package
        files[icon_path] = icon
        entries.append({
            "id": feature_id, "name": manifest["name"], "description": manifest["description"],
            "version": manifest["version"], "entryScreen": manifest["entryScreen"],
            "icon": icon_path, "iconSha256": sha256(icon), "iconSize": len(icon),
            "package": package_path, "packageSha256": sha256(package), "packageSize": len(package),
        })
    catalog = json.dumps({"schema": 1, "features": entries}, indent=2, ensure_ascii=False) + "\n"
    if len(catalog.encode("utf-8")) > 256 * 1024:
        raise Problem("catalog.json is bigger than the 256 KB the launcher accepts")
    files["catalog.json"] = catalog.encode("utf-8")
    return files


def existing_generated():
    found = set()
    for sub in ("packages", "icons"):
        folder = os.path.join(STORE, sub)
        if os.path.isdir(folder):
            found.update("%s/%s" % (sub, n) for n in os.listdir(folder))
    if os.path.isfile(os.path.join(STORE, "catalog.json")):
        found.add("catalog.json")
    return found


def main(argv):
    check = "--check" in argv
    try:
        files = build()
    except (Problem, OSError, ValueError, KeyError) as e:
        print("store: %s" % e)
        return 1
    if check:
        bad = []
        for path, data in sorted(files.items()):
            full = os.path.join(STORE, path)
            if not os.path.isfile(full):
                bad.append("missing: store/%s" % path)
            elif open(full, "rb").read() != data:
                bad.append("out of date: store/%s" % path)
        for path in sorted(existing_generated() - set(files)):
            bad.append("not part of the store any more: store/%s" % path)
        if bad:
            print("store/ does not match store/sources. Run: python3 scripts/build_store.py\n  " + "\n  ".join(bad))
            return 1
        print("store ok: %d features, %d files match their sources" % (len(json.loads(files["catalog.json"])["features"]), len(files)))
        return 0
    for path in existing_generated() - set(files):
        os.remove(os.path.join(STORE, path))
    for path, data in files.items():
        full = os.path.join(STORE, path)
        os.makedirs(os.path.dirname(full), exist_ok=True)
        with open(full, "wb") as f:
            f.write(data)
    print("store built: %d features" % len(json.loads(files["catalog.json"])["features"]))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
