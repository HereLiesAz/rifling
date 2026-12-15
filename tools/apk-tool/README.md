# apk-tool

Merge split APKs into one, make the result debuggable, sign it with the debug key and optionally reinstall it. Standalone: not part of the app build.

## Use

~~~bash
tools/apk-tool/make-debuggable.sh <apk | split APKs... | dir of APKs | .apks/.xapk/.apkm> [--out file.apk] [--install]
~~~

1. Merge: one APK is only normalised; a base with its splits, a directory of APKs or a bundle is merged into one APK (`SplitApkMerger`, shared with the app's patch workspace).
2. Patch the binary manifest with ARSCLib: `android:debuggable="true"`.
3. Normalise (`ApkArchive`): `resources.arsc` and `lib/*.so` stored, 4-byte alignment (16384 for `.so`), old signatures dropped.
4. Sign v1, v2 and v3 with the debug key (`~/.android/debug-auto.p12`, created with `keytool` on first use, store password `android`).
5. With `--install`: `adb uninstall`, then `adb install`. Uninstalling removes the app's data; without `--install` nothing touches a device.

Needs a JDK 17+, Gradle (first run only, to fetch ARSCLib, apksig and the Kotlin compiler into `build/`), and `adb` for `--install`.

## Checks used on a real release APK

~~~bash
apksigner verify out.apk
aapt2 dump badging out.apk | grep application-debuggable
zipalign -c -P 16 -v 4 out.apk
~~~

## Limits

All inputs must be one package and one version code, with exactly one base APK that has a launcher activity. The output is signed with the debug key, so it cannot update an install signed with another key: uninstall first.
