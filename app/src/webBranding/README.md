# Web interface branding

The bridge's web interface is a pinned, SHA-256-verified third-party build (`jezail_ui`). After it is verified and extracted, the
`brandWebAssets` task in `app/build.gradle.kts` rewrites its title, manifest, visible name and tagline, source link and colours, and
replaces its icons with the ones here (made from `res/drawable-nodpi/rifling_launcher_art.webp`). The task fails the build if a string
it expects is missing, so raising the pinned version cannot silently lose the branding.
