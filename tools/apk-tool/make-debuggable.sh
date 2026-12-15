#!/usr/bin/env bash
# Merge split APKs into one, make it debuggable, sign it with the debug key, optionally install it.
#   tools/apk-tool/make-debuggable.sh <apk | split APKs... | dir of APKs | .apks/.xapk/.apkm> [--out file.apk] [--install]
set -euo pipefail
caller="$PWD"
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
managers="$root/app/src/main/java/com/azzahid/jezail/features/managers"
cd "$here"

if [ ! -d build/libs ] || [ ! -d build/compiler ]; then
  gradle -q --no-daemon copyLibs copyCompiler
fi

libs="$(ls "$here"/build/libs/*.jar | paste -sd:)"
compiler_cp="$(ls "$here"/build/compiler/*.jar | paste -sd:)"
stdlib="$(ls "$here"/build/compiler/kotlin-stdlib-*.jar | head -1)"

# Rebuild when a source is newer than the last build.
if [ ! -f build/classes/.stamp ] || [ -n "$(find src "$managers/SplitApkMerger.kt" "$managers/ApkArchive.kt" -newer build/classes/.stamp 2>/dev/null)" ]; then
  rm -rf build/classes && mkdir -p build/classes
  java -cp "$compiler_cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -cp "$libs:$stdlib" -d build/classes -jvm-target 17 \
    src/MakeDebuggable.kt "$managers/SplitApkMerger.kt" "$managers/ApkArchive.kt" 2>&1 | grep -v "^Picked up" || true
  [ -f build/classes/MakeDebuggableKt.class ] && touch build/classes/.stamp || { echo "Compile failed" >&2; exit 1; }
fi

# Run where the caller was, so relative paths mean what the caller expects.
cd "$caller"
exec java -cp "$here/build/classes:$libs:$stdlib" MakeDebuggableKt "$@"
