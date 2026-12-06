# MyCraftLauncher: status (honest)

Last updated 2026-12-06. This file lists what was actually run, what was not, and what is blocked. Nothing here is a claim
that the app plays Minecraft on a phone: **GitHub's build machine has built it into signed APKs, but it has never been run on a phone.**

## PASS (run in the cloud workspace where this was written)

| Check | How it was run | Result |
| --- | --- | --- |
| 565 JUnit 4.13.2 unit tests: 377 of the launcher logic (version metadata and rules, secure downloading and archive extraction, installation against a local test server, start command, engine file preparation, touch-control logic, run/exit state files, install job) and 188 of the Feature Store | Kotlin 2.0.21 compiler and the real JUnit runner on a desktop JDK 21 | PASS, 565 of 565 |
| All Kotlin and Java sources type-check | `kotlinc` and `javac` against the real `android-34.jar`, gson, commons-compress | PASS, no errors (one deprecation warning for `nextTarEntry`) |
| Feature Store flows: open the Features menu, open the store (loading, list, error and Retry), install with progress, cancel an install, open an installed feature, delete, cancel the delete, delete refused while the feature is updating, update that keeps saved data, restart (list and deletion survive, a cut-short deletion is finished), offline copy of the store list | The controllers behind the screens (`FeaturesMenu`, `FeatureStoreController`) run with the real installer, real files and a real HTTP store on this machine | PASS (part of the 565) |
| Server Stats and Social Hub logic: real Minecraft server-list pings (handshake, status, ping and pong) against a fake server on a real TCP socket, with every kind of bad answer (silent, hangs up, too big, garbage, slow drip, wrong pong); saved servers, friends list, online status, checking many servers at once | JUnit, real sockets and threads on this machine. The pings were **not** run against a public Minecraft server | PASS (part of the 565) |
| The committed `store/` folder (catalog, packages, icons of Server Stats and Social Hub) | Served over HTTP on this machine and installed, opened from the menu, restarted and deleted with the real installer; `python3 scripts/build_store.py --check` confirms the files match `store/sources` | PASS |
| Mutation check of the Feature Store code: 139 deliberate bugs, one at a time | A script changes one line and the tests must fail | 119 caught at once. 20 slipped through: for 16 a test was added and they are caught now; 1 was a line that did nothing and was removed; 3 change nothing a person can see (a size check that only avoids reading a big file, a check that a second check already covers, and the atomic file replace that matters only if the phone loses power mid-write). This shows the tests notice these 139 changes, not that no bug exists |
| Native method names and signatures between the Java bridge and the engine's C code | Read side by side (not run) | MATCH |
| `scripts/sync-engine.sh` | Run for real against GitHub earlier in this work | PASS: fetched the pinned engine commit and checked it |
| Checksums of the three replacement libraries (jna 5.13.0, oshi-core 6.3.0, asm-all 5.0.4) | Compared with the `.sha1` files Maven Central publishes, on 2026-10-23 (the jars themselves were not downloaded) | MATCH |
| Mutation check of the start-command assembler: 87 deliberate bugs, one at a time | A script changes one line of the launcher's code and the tests must fail | all 87 caught (one needed an extra test, added) |
| Mutation check of the small helper classes (key map, options file, DNS file, RAM rules, version ids, launch request, engine paths, JNA store, core): 166 deliberate bugs | same | all 166 accounted for. 155 were caught at once. 8 slipped through and a test was added for each (key constants, version ids with + or capital letters, two log file names, an error message, a file-name check in the JNA unpacker); all 8 are caught now. 1 was only a failed compile in the batch and is caught on a rerun. 1 changes nothing (a directory skip that the filter right after it makes redundant). 1 cannot be built (the compiler needs that null check). This shows these tests notice these 166 changes, not that no bug exists |
| Gradle build script (`app/build.gradle.kts`) | Evaluated with Gradle 8.14.3 against a stand-in for the Android plugin: it parses; a build without engine files stops with "engine files are missing … run scripts/sync-engine.sh"; the same build passes when the files exist; `-Darch=bogus` is refused; unit tests do not need the engine files | PASS **against the stand-in only** |
| **GitHub Actions build** (`.github/workflows/android-build.yml`, run 47674179934, commit b088118, 2026-12-06), with the real Android Gradle Plugin, SDK 35 and NDK 25 | Pushed the branch `from-scratch-core` to GitHub and let the workflow run | **PASS** after one fix and one re-run. Unit tests and the library checksum check passed on GitHub's machine. The app's Kotlin, the engine's native C code and the resources compiled. The workflow produced the `arm64`, `arm` and `universal` APKs, `apksigner verify` accepted each one (APK Signature Scheme v2, one signer), and the universal APK contains `libpojavexec.so` and `libexithook.so` for both phone types. The first attempt found a real problem: three test files used the JDK's built-in web server class, which Android's test setup cannot see, so the tests did not compile there. They now use `LocalHttpServer`, a small test server made from plain sockets, and all 565 tests pass locally and on GitHub. On the first attempt the `arm64` and `arm` jobs also failed because Maven Central answered 429 (too many requests) to three builds starting at once; the re-run of those two jobs passed. An APK that builds is not an APK that plays |

## NOT RUN

- Installing an APK on a phone. The APKs exist only as GitHub build outputs; nobody has installed one.
- Anything on a phone: starting the game's Java VM, rendering, touch controls on a real screen, sound, the screens themselves. That includes the **Features button, the bottom sheet, the Feature Store screen, the Server Stats and Social Hub screens and the delete dialog**: they type-check against the real `android-34.jar` and the logic behind them is tested, but nobody has seen them drawn, tapped or scrolled. Their XML resources (icons, slide animation) were checked only as well-formed XML, not compiled with `aapt2`.
- The Feature Store on the internet: the app reads `https://raw.githubusercontent.com/hsudais201-ops/mycraftlauncher/main/store/catalog.json`, which does not exist until `store/` is on the `main` branch of that repository (today only the branch `from-scratch-core` has it). Until then the store screen shows its error screen with Retry (no list has been saved yet to fall back on).
- Server Stats against real public servers, and Social Hub's friends status in real use.
- A real download from Mojang's servers (the tests use a local test server shaped like Mojang's).
- Decompressing the engine's `.tar.xz` Java runtimes (the tests use gzip), and running `libunpack200` from the app.

## BLOCKED

- Merging `from-scratch-core` into `main` (which also publishes `store/`): not done yet, because it changes the repository's main branch and was not asked for.

## Not built, by design or for lack of time

- Microsoft login (needs an app id that only the owner can register at Microsoft; the launcher never asks for a Microsoft password).
- Minecraft 26.x and newer (they need an SDL 3 window); refused before anything is downloaded.
- Old versions that use the legacy asset layouts (refused with a message).
- Mod loaders (Forge, Fabric, Quilt, NeoForge), modpacks, Modrinth and CurseForge.
- Feature Store limits: the screen of a feature is part of the app (the store delivers a feature's name, description, icon, version and files, not new screen code), so a new kind of feature needs an app update; Server Stats does not follow SRV records and speaks the protocol of Minecraft 1.7 and newer; Social Hub shows a friend as online only when a server's player list names them, which servers give only in part (so "not seen online" is not "offline"), and has no Microsoft/Xbox friends because the launcher has no Microsoft login.
- A background service: Android may stop the game or a download while the app is not in front. Game pads and a physical mouse.
- Java 25.

## Other things to know

- The APK is signed with the key stored as text in `app/sideload.jks.base64` (restored to `app/sideload.jks` at build time), a key that is public in this repository. Good enough for installing on your own phone; it proves nothing about who made the app.
- The game engine files come from Zalith Launcher 2 (GPL-3.0) at the commit in `scripts/engine-source.txt`; this project is GPL-3.0 as well. Whoever receives the APK has a right to its source code (see `README.md`, `NOTICE.md`). The "source" link in the About screen points to the owner's repository, so that repository must be public for the offer to be real.
