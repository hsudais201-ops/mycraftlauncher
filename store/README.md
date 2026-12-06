# The Feature Store

This folder is what the launcher downloads its **Features** from. The app's store screen reads
`https://raw.githubusercontent.com/hsudais201-ops/mycraftlauncher-/main/store/catalog.json`, so the store is "live" as
soon as this folder is on the `main` branch of the repository. Until then the store screen in the app shows its error
screen with a Retry button (or the saved list, if it was loaded once before).

```
store/
  sources/<id>/manifest.json   what a feature is            (edit by hand)
  sources/<id>/icon.png        its icon, 96x96 PNG          (edit by hand)
  packages/<id>-<version>.zip  the package the app installs (generated)
  icons/<id>.png               the icon the store shows     (generated)
  catalog.json                 the list, with SHA-256 and sizes of every file (generated)
```

Build and check:

```
python3 scripts/build_store.py           # rebuilds packages/, icons/ and catalog.json from sources/
python3 scripts/build_store.py --check   # changes nothing; fails if the generated files are out of date (CI runs this)
```

## What a package is, and what it is not

A package is a small zip with `manifest.json` and `icon.png`. The app downloads it, checks its SHA-256 and size against
the catalog, unpacks it into `features/<id>/` (refusing unsafe file names, a `data/` folder, too many or too large
files), and checks that the manifest says exactly what the catalog said. Installing a feature adds it to the Features
menu; deleting it removes its folder and everything it saved.

**The screen of a feature is part of the app, not of the package.** A package says *which* screen opens
(`entryScreen`); the launcher has to contain that screen. `server_stats` and `social_hub` are in the app today. The
store cannot deliver new screen code (a launcher that downloaded and ran code from the internet would be a security hole,
and Android does not allow it from the app's own files for good reason). So:

- A package whose `entryScreen` this launcher does not know is refused with "needs a newer version", and
  `build_store.py` refuses to build a package for a screen that is not in the app.
- Adding a **new kind of feature** = write its screen class, add one `screens.register(...)` line in
  `FeatureRegistry.kt`, ship an app update, then add `store/sources/<new-id>/` and run the build script. The menu, the
  store and the installer are not touched.
- Changing a feature's **version, name, description or icon**, or removing it from the store, needs no app update.

## Adding or updating a feature in the store

1. Create or edit `store/sources/<id>/manifest.json` (`id` = folder name; lower-case letters, digits and `-`).
   Raise `version` when anything changes (`1.0.1`, `1.1.0`, ...): the app offers "Update" when the store's version is
   higher than the installed one, and an update keeps the feature's saved data.
2. Put its `icon.png` (PNG, at most 256 KB) next to it.
3. `python3 scripts/build_store.py`, then commit `store/`.
