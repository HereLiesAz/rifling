# ui-preview

Renders the app's pure-Compose screens to PNG on the desktop JVM, so a design can be looked at without a device.

~~~bash
tools/ui-preview/render.sh
~~~

First run resolves Compose Desktop 1.12, Convey 0.8.13 (desktop) and the Kotlin 2.5.0 compiler with its Compose plugin through Gradle
(needs network: Maven Central, Google Maven, JitPack). Then it compiles `ui/model`, `ui/design`, `ui/components` and `ui/screens` (files that import
`android.*` are skipped) plus `src/*.kt` (fixtures and the preview `main`) and writes `build/png/*.png`.

Limits: desktop Material3 is not the Android BOM's, fonts differ, there are no insets, IME or TalkBack. This is a layout and design
check, not a device check.
