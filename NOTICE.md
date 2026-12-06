# Notices and credits

**MyCraftLauncher — Unofficial Modified Version.** Owner: MF.

This work as a whole is distributed under the GNU General Public License, version 3 (see `LICENSE`).

## Zalith Launcher 2 (the game engine)

The native bridge that runs the game's Java VM inside an Android app, the Java runtimes, the graphics layers and the other
engine files in this app come from **Zalith Launcher 2** by MovTery and contributors, licensed under GPL-3.0:
<https://github.com/ZalithLauncher/zalithlauncher2>. The exact commit that was used is written in
`scripts/engine-source.txt`, and `scripts/sync-engine.sh` fetches exactly that commit. The few Java classes that connect to
the engine's native code (`org.lwjgl.glfw.CallbackBridge`, `com.movtery.zalithlauncher.bridge.*`,
`com.oracle.dalvik.VMLauncher`) were written for this project, but their names and signatures are fixed by the engine's C
code, which looks them up by name. Everything else under `app/src/main/java/com/mf/minecraftlauncher`, the build files and
the scripts was written for this project.

This version is **not** made, endorsed or supported by the Zalith Launcher developers.

## Components that travel with the engine

Their licence texts are copied into the app (**About and licences** shows them) by `scripts/sync-engine.sh`:

| Component | Notes |
| --- | --- |
| Zalith Launcher 2 | GPL-3.0 (`GPL-3.0-engine.txt`) |
| PojavLauncher-derived native code, FCL, HMCL | credited in the engine's licence files (`fcl_license`, `hmcl_license`) |
| LWJGL 3 | `lwjgl_license` |
| GL4ES, NG-GL4ES ("Krypton Wrapper") | `gl4es_license`, `ng_gl4es_license` |
| ByteHook | `bhook_license` |
| OpenAL Soft | LGPL, see the licence files from its package |
| OpenJDK runtimes 8, 17, 21 | GPL-2.0 with Classpath Exception; the legal notices are inside each runtime |
| JNA, Caciocavallo, others | their licence files are copied from the engine when present |
| Apache Commons Compress, Gson | Apache License 2.0 (`apache_license_2`) |
| XZ for Java | `xz_java_license` |

## Icons of the Features screens

The small vector icons used on the Features screens (trash, plus, back, check mark, and the standard feature icon in
`app/src/main/res/drawable/ic_trash.xml`, `ic_plus.xml`, `ic_back.xml`, `ic_check.xml`, `ic_feature.xml`) use the path data of
Google's **Material Icons** (delete, add, arrow back, check, extension), licensed under the Apache License 2.0
(<https://github.com/google/material-design-icons>). The two feature icons in `store/sources/*/icon.png` were drawn for
this project by `scripts/make_store_icons.py`.

## Mojang and Microsoft

Minecraft is a trademark of Mojang Studios / Microsoft. This launcher does not contain the game. It downloads the game
and its libraries from Mojang's servers, and each download is checked against the SHA-1 checksum Mojang publishes.
