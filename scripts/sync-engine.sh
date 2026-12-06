#!/usr/bin/env bash
# Copies the game engine's files into this project (they are not stored in this repository).
#
#   scripts/sync-engine.sh [--abis arm64-v8a,armeabi-v7a] [--engine-src FOLDER]
#
#   --abis        the phone families to prepare: arm64-v8a (64-bit phones), armeabi-v7a (32-bit phones). Default: both.
#   --engine-src  a folder that already holds the engine's sources at the commit named in scripts/engine-source.txt;
#                 without it the script downloads exactly that commit (only the files needed, about 100 MB).
#
# What it copies, and where to, is described at the top of scripts/sync_engine.py.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/.." && pwd)"
abis="arm64-v8a,armeabi-v7a"
engine_src=""

while [ $# -gt 0 ]; do
  case "$1" in
    --abis) abis="${2:?--abis needs a value}"; shift 2 ;;
    --engine-src) engine_src="${2:?--engine-src needs a folder}"; shift 2 ;;
    -h|--help) sed -n '2,10p' "$0"; exit 0 ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

repository="$(sed -n 's/^repository=//p' "$here/engine-source.txt" | head -n 1)"
commit="$(sed -n 's/^commit=//p' "$here/engine-source.txt" | head -n 1)"
if [ -z "$repository" ] || [ -z "$commit" ]; then
  echo "scripts/engine-source.txt must name a repository and a commit" >&2
  exit 1
fi
case "$commit" in
  *[!0-9a-f]*|"") echo "The commit in scripts/engine-source.txt is not a full lower-case hexadecimal id" >&2; exit 1 ;;
esac
if [ "${#commit}" -ne 40 ]; then
  echo "The commit in scripts/engine-source.txt must have 40 characters" >&2
  exit 1
fi

# one path per line: exactly the files the app needs from the engine's repository
sparse_paths() {
  local engine_assets="/ZalithLauncher/src/main/assets"
  echo "/LICENSE"
  echo "/ZalithLauncher/src/main/jni/"
  echo "/ZalithLauncher/libs/NG-GL4ES-release.aar"
  echo "/ZalithLauncher/libs/openal-soft-release.aar"
  echo "/ZalithLauncher/libs/lwjgl-3.3.3-natives-release.aar"
  echo "/ZalithLauncher/libs/lwjgl-3.4.1-natives-release.aar"
  echo "$engine_assets/app_runtime/lwjgl/"
  echo "$engine_assets/components/launcher/"
  echo "$engine_assets/components/caciocavallo/"
  echo "$engine_assets/components/caciocavallo17/"
  echo "$engine_assets/components/log4j-1.7.xml"
  echo "$engine_assets/components/log4j-1.12.xml"
  echo "$engine_assets/runtimes/jna/"
  local abi cpu jre
  for abi in ${abis//,/ }; do
    echo "/ZalithLauncher/src/main/jniLibs/$abi/libgl4es_114.so"
    echo "/ZalithLauncher/src/main/jniLibs/$abi/libunpack200.so"
    echo "/ZalithLauncher/src/main/jniLibs/$abi/libjnidispatch.so"
    case "$abi" in
      arm64-v8a) cpu=arm64 ;;
      armeabi-v7a) cpu=arm ;;
      *) echo "Unknown ABI: $abi (use arm64-v8a and/or armeabi-v7a)" >&2; exit 2 ;;
    esac
    for jre in jre-8 jre-17 jre-21; do
      echo "$engine_assets/runtimes/$jre/bin-$cpu.tar.xz"
    done
  done
  for jre in jre-8 jre-17 jre-21; do
    echo "$engine_assets/runtimes/$jre/version"
    echo "$engine_assets/runtimes/$jre/universal.tar.xz"
  done
  local licence
  for licence in lwjgl_license gl4es_license ng_gl4es_license bhook_license fcl_license hmcl_license apache_license_2 lgpl_3_license xz_java_license; do
    echo "/ZalithLauncher/src/main/res/raw/$licence.txt"
  done
}

fetch_engine() {
  local dir="$1"
  if [ -d "$dir/.git" ] && [ "$(git -C "$dir" rev-parse HEAD 2>/dev/null || true)" = "$commit" ]; then
    # same commit: only (re)apply the file list, the ABIs may have changed
    :
  else
    rm -rf "$dir"
    mkdir -p "$dir"
    git -C "$dir" init -q
    git -C "$dir" remote add origin "$repository"
  fi
  sparse_paths | git -C "$dir" sparse-checkout set --no-cone --stdin
  if [ "$(git -C "$dir" rev-parse HEAD 2>/dev/null || true)" != "$commit" ]; then
    git -C "$dir" fetch -q --depth 1 --filter=blob:none origin "$commit"
    git -C "$dir" checkout -q --detach FETCH_HEAD
  else
    git -C "$dir" checkout -q --detach "$commit"
  fi
  local actual
  actual="$(git -C "$dir" rev-parse HEAD)"
  if [ "$actual" != "$commit" ]; then
    echo "The downloaded engine is commit $actual, but scripts/engine-source.txt asks for $commit" >&2
    exit 1
  fi
}

if [ -z "$engine_src" ]; then
  engine_src="$root/.engine-src"
  echo "Fetching the engine files at commit ${commit:0:12} from $repository"
  fetch_engine "$engine_src"
else
  echo "Using the engine sources in $engine_src"
  if [ -d "$engine_src/.git" ]; then
    actual="$(git -C "$engine_src" rev-parse HEAD 2>/dev/null || true)"
    if [ -n "$actual" ] && [ "$actual" != "$commit" ]; then
      echo "Warning: $engine_src is at commit $actual, not at the pinned $commit" >&2
    fi
  fi
fi

python3 -I "$here/sync_engine.py" \
  --engine-src "$engine_src" \
  --app-main "$root/app/src/main" \
  --abis "$abis" \
  --repository "$repository" \
  --commit "$commit"
