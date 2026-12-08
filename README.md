# MyCraftLauncher — Unofficial Modified Version

A Minecraft: Java Edition launcher for Android phones. **Owner: MF.**

> **Honest status.** The launcher's own logic is written and covered by 565 unit tests that pass. The Android app around
> it (screens, game window, build files) was built by the GitHub workflow in this repository on 2026-12-06: the app code and
> the native engine compiled, the unit tests passed there, and signed APKs came out. **It has never been run on a phone by
> the person who wrote it**, and "it builds" is not "it plays". Read
> [`mycraft-core-STATUS.md`](mycraft-core-STATUS.md) for the exact pass / fail / not-run list.

## What it is

- A launcher screen: offline player name, download and remove game versions, memory / graphics / Java / resolution /
  camera settings, game log, About and licences.
- A game screen with touch controls (move pad, jump, hit, use, sneak, run, menu, inventory, chat, hotbar, on-screen
  keyboard) and support for a hardware keyboard.
- **Features**: a "Features" button on the launcher screen opens a bottom sheet with "+ Add feature from store" and every
  installed feature (icon, name, trash icon; deleting asks first). The **Feature Store** lists what is on offer with
  Install / Installed, a loading state, an error state with Retry, a progress bar while downloading, and a saved copy of the
  list for offline use. Two features are in the store from the start: **Server Stats** (real status, player count and ping
  of the servers you save, using the game's own server-list protocol) and **Social Hub** (a friends list and which friends
  are online on servers you add). See [`store/README.md`](store/README.md) for how the store works and its limits.
- The **game engine** (Java runtimes 8, 17 and 21, the native bridge that runs the game's Java VM inside the app, the
  graphics layers GL4ES and Krypton Wrapper, LWJGL, OpenAL) comes from **Zalith Launcher 2**, a GPL-3.0 project
  (<https://github.com/ZalithLauncher/zalithlauncher2>), at the exact commit named in
  [`scripts/engine-source.txt`](scripts/engine-source.txt). Everything else — downloading and verifying versions, building
  the start command, the settings, the screens, the touch controls — was written for this project.

This is an **unofficial modified version**. It is not made, endorsed or supported by the Zalith Launcher developers,
Mojang or Microsoft. Minecraft is a trademark of Mojang Studios; the game itself is not part of this app and is downloaded
from Mojang's servers.

## Getting an APK

No APK file is stored in the source tree; GitHub builds them. The quickest way to get one is the **Releases** page of this
repository: open **MyCraftLauncher test build** and tap one of the `.apk` files (`arm64` for most phones). It is replaced
by every new build of the `main` branch. The other way is the build run itself:

1. Open the **Actions** tab and choose the newest green **MyCraftLauncher build** run (a change to the app code starts one
   by itself; you can also start one with **Run workflow**).
2. Under **Artifacts** at the bottom of that run, download one:
   - `MyCraftLauncher-arm64-apk` — for 64-bit phones (most phones from the last years),
   - `MyCraftLauncher-arm-apk` — for 32-bit phones (some older and Android Go phones),
   - `MyCraftLauncher-universal-apk` — contains both, much larger.
3. Unzip it, copy the `.apk` to the phone and open it (Android asks to allow installing from this source).

If a run is red, the log shows the first error. Artifacts are kept for 30 days. (One run once failed only because Maven Central briefly answered "too many requests"; running the failed jobs again fixed it.)

## What works, what does not (by design, today)

| Area | State |
| --- | --- |
| Offline account | Yes. Name of 3–16 letters, digits or underscores. |
| Microsoft login | **Not available.** It needs a registered Microsoft app id that only the owner can create; the launcher never asks for a Microsoft password. |
| Versions | Download from Mojang (release, snapshots, old versions), checked with SHA-1; remove (worlds are kept). |
| Minecraft 26.x and newer (SDL 3 window) | **Refused** with a clear message before anything is downloaded. |
| Mod loaders (Forge, Fabric, …), modpacks, Modrinth / CurseForge | **Not included.** |
| Game pads, physical mouse | **Not supported.** |
| Leaving the game while it runs | **Not reliable.** There is no background service; Android may stop the game. The launcher tells you when that happened. |
| Download while the app is in the background | The download continues only as long as Android keeps the app alive. |

## Controls

Playing: the left pad walks, a finger on the free area turns the camera, a short tap uses / places, holding a finger still
hits / breaks. Menus: a finger is the mouse; hold still for a right click; two fingers scroll.
**Hold the Menu button for 1.5 seconds to stop a game that does not answer.**

## Build it yourself

Needs JDK 17, Android SDK platform 35 + build-tools 35.0.0 + NDK 25.2.9519653, Gradle 8.9 (there is no Gradle wrapper in
this repository), `git` and `python3`.

```bash
base64 -d app/sideload.jks.base64 > app/sideload.jks   # the public signing key (the GitHub workflow does this too)
bash scripts/sync-engine.sh --abis arm64-v8a            # or armeabi-v7a, or both (comma separated); downloads about 100 MB
gradle -Darch=arm64 assembleRelease                # arm64, arm or all
gradle testDebugUnitTest                           # the unit tests (no engine files needed)
```

`sync-engine.sh` fetches only the files the app needs from the pinned engine commit and checks that the commit is the one
it expects. Its output (`app/src/main/jni`, `jniLibs`, parts of `assets`) is not stored in this repository.

## Security notes

- The launcher's own network traffic (version lists and downloads) is HTTPS only, to an allow-list of Mojang's hosts (plus Maven Central for three replacement libraries);
  TLS checks are never disabled. Every downloaded game file is verified against the SHA-1 Mojang publishes.
- Archives from the app are extracted with path and link checks; the launcher refuses anything that would leave its folder.
- No credentials are collected or stored. There is no analytics or tracking.
- **The APK is signed with the key in `app/sideload.jks.base64` (the build turns it back into `app/sideload.jks`), which is public in this repository.** That is fine for installing
  on your own phone and for later versions to install over earlier ones, but anyone could sign an app that Android would
  treat as an update to this one. Do not treat the signature as proof of origin. For a real release, replace the key and
  keep it secret.
- Game folders: every version has its own folder (`instances/<version>`) with worlds and settings. Removing a version never
  deletes it.

## Tests

`app/src/test` holds 565 unit tests of the launcher logic (version metadata and rules, secure downloading and archive
extraction, installation against a local test server, the start command, engine file preparation, the touch-control
logic, state files, and the Feature Store: catalog and offline copy, installing and removing features, the Features menu and
delete question, saved servers, friends and online status, and real server pings against a fake Minecraft server on this
machine). They run with `gradle testDebugUnitTest` and ran here with the real JUnit runner. They do **not** test the
screens, the native engine, rendering or anything that needs a phone.

## Licence and credits

This project is free software under the **GNU General Public License v3** (see [`LICENSE`](LICENSE)); the engine files it
contains are Zalith Launcher 2's, also GPL-3.0. Third-party components and their licences are listed in
[`NOTICE.md`](NOTICE.md) and, inside the app, under **About and licences**. If you share the APK you must also offer its
source code; see the GPL.
