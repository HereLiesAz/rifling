# Updates

When the app opens, Rifling asks GitHub for the newest release of this project and, if a newer build exists, shows a popup with the release notes. It is one HTTPS request to `api.github.com/repos/HereLiesAz/rifling/releases`, made at most every 12 hours, with a generic user agent: nothing about the device or the user is sent. Turn it off, or check by hand, in Settings, Updates.

- **Which build is newest:** builds are published as `Rifling-<version>-release.apk` assets, several per release page. The newest is the highest version among the assets of all published releases (drafts and pre-releases are ignored). A build whose version cannot be read (a custom build) is never offered an update.
- **The popup:** Download opens the release page in the browser (nothing is downloaded or installed by the app), Later asks again at the next check, Skip this version stops the automatic popup for that version (a newer one is offered again; Check now always answers).
- **Only this project's own release pages** (`https://github.com/HereLiesAz/rifling/`) are ever offered or opened.
- A failed scheduled check is silent and tried again next time; a failed manual check says why. Checks are audit-logged (`update.check`).

Not verified on a device.

## Progress

Anything that takes more than a moment is shown on the control that started it, as a Convey offer in its Progress phase. Where the work has a size or steps it is determinate (the offer fills, with a percentage in its words); otherwise it works rhythmically in place. Covered: the Frida injector download and install, the assistant's model download, choosing and merging APKs in the patch workspace (copy, then read, merge, write, align), saving the patched APK, building, the bridge and ADB starting, debuggable mode changes, recording start, export, update checks.
