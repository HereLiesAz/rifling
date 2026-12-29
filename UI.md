# Embedded browser interface

Rifling is a native Android application. Its primary screens are implemented in the Android app; the browser interface is a separately maintained Flutter web project whose compiled static assets are embedded into the APK and served by Rifling's local HTTP server.

The embedded interface is an additional control surface, not a separate Android app and not an independently hosted service.

## Access

1. Open Rifling and start the bridge from the **Bridge** screen.
2. For local access from a development computer, forward the bridge port:

   ```bash
   adb forward tcp:8080 tcp:8080
   ```

3. Complete PIN pairing at `http://localhost:8080/pair`.
4. Open `http://localhost:8080/` for the browser interface.

The default listener is loopback-only. LAN access must be explicitly enabled in the app; it uses HTTPS with a device-generated certificate. Verify the fingerprint displayed by Rifling before trusting that certificate. Protected API routes require a bearer token issued by pairing.

## Embedded assets

The app build downloads the pinned web-asset release from the external `jezail_ui` project. The current pin is declared in `app/build.gradle.kts` by `jezailUiVersion`, `jezailUiSha256`, and `jezailUiDownloadUrl`. Gradle verifies the downloaded archive before adding the generated assets to the app build.

The source for the browser UI is maintained separately:

- [jezail_ui source repository](https://github.com/zahidaz/jezail_ui)
- [Rifling releases](https://github.com/HereLiesAz/rifling/releases)

## Updating the embedded UI dependency

1. Review the candidate `jezail_ui` release and its contents.
2. Obtain the SHA-256 digest of the exact release asset from the downloaded bytes; do not copy a digest from a different archive or tag.
3. Update the version, download URL and digest together in `app/build.gradle.kts`.
4. Build and inspect the generated assets and verify the browser interface against the current REST API.
5. Confirm the Android CI result before treating the update as complete.

Do not manually copy arbitrary web output into the APK. The pinned release and checksum are the build's source of truth. The embedded web UI may lag native screens; consult the native feature documentation when a capability is not represented in the browser interface.
