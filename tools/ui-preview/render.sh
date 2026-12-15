#!/usr/bin/env bash
# Render the app's pure-Compose screens to PNG on the desktop JVM.
#   tools/ui-preview/render.sh [PreviewMainClass]   (default: PreviewKt)
# Output: tools/ui-preview/build/png/*.png
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
app="$root/app/src/main/java/com/azzahid/jezail"
cd "$here"

if [ ! -d build/libs ] || [ ! -d build/compiler ]; then
  gradle -q --no-daemon copyLibs copyCompiler
fi

compiler_cp="$(ls build/compiler/*.jar | grep -v compose-compiler-plugin | paste -sd:)"
plugin="$(ls build/compiler/kotlin-compose-compiler-plugin-embeddable-*.jar)"
libs="$(ls build/libs/*.jar | paste -sd:)"

# Only Android-free sources compile here: the ui models, design system, components and screens, plus the preview fixtures.
sources=()
for d in ui/model ui/design ui/components ui/screens; do
  [ -d "$app/$d" ] && while IFS= read -r f; do sources+=("$f"); done < <(grep -L "^import android\.\|^import androidx\.activity\|^import androidx\.lifecycle\.viewmodel" -r "$app/$d" --include=*.kt 2>/dev/null)
done
while IFS= read -r f; do sources+=("$f"); done < <(find src -name '*.kt')

rm -rf build/classes && mkdir -p build/classes build/png
java -cp "$compiler_cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
  -Xplugin="$plugin" -cp "$libs" -d build/classes -jvm-target 17 "${sources[@]}" 2>&1 | grep -v "^Picked up" || true
java -Djava.awt.headless=true -cp "build/classes:$libs" "${1:-PreviewKt}" 2>&1 | grep -v "^Picked up"
echo "PNGs in $here/build/png"
