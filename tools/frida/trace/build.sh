#!/usr/bin/env bash
# Compile index.js (with the Java bridge, which Frida 17 no longer bundles) into app/src/main/assets/frida/trace.js.
# The output is a plain (iife) script: the app prepends `globalThis.RIFLING_CONFIG = {...};` and runs it with the pinned frida-inject.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
out="$here/../../../app/src/main/assets/frida/trace.js"
cd "$here"
[ -d node_modules ] || npm ci --no-audit --no-fund 2>/dev/null || npm install --no-audit --no-fund
mkdir -p "$(dirname "$out")"
npx frida-compile index.js -o "$out" -B iife -c -S -T none
echo "wrote $out ($(wc -c < "$out") bytes)"
