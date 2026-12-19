# Rooted-device verification checklist

What no emulator run has covered. Do these on a rooted phone with the release APK, in order. Mark each pass or fail; for a fail, note what the screen said.

Already verified on an emulator (no root): install and launch, all five screens, Check now, a recording from start to export, choosing a real 64 MB APK with progress.

## 1. Root and bridge
- [ ] Bridge screen: the chip says Root after granting; Start bridge works; the address shows `http://127.0.0.1:<port>`.
- [ ] Pairing: `adb forward tcp:8080 tcp:8080`, open `http://localhost:8080/pair`, enter the PIN, the API answers with the token.
- [ ] Settings, Endpoints: MCP shows `http://127.0.0.1:<port>/api/mcp`.

## 2. HTTPS on the network
- [ ] Bridge, Network: "Hold to allow other devices" does nothing on a tap and works on a hold.
- [ ] Restart the bridge. The address is `https://<device-ip>:<port>`; the fingerprint is shown.
- [ ] From another computer, open the address. The browser warns about the certificate; its SHA-256 fingerprint equals the one on the phone.
- [ ] After continuing, pairing works and the web UI loads, including pages that use WebSockets (logs). Note any page that fails.
- [ ] `curl -k https://<ip>:8080/api/status` answers; plain `http://<ip>:8080` does not.
- [ ] Turn it off with one tap; the bridge is loopback only again.

## 3. Debuggable mode
- [ ] Bridge, Debuggable device mode: hold to turn on. State reads "On after a restart"; a reminder notification appears.
- [ ] Hold to restart. After boot the notification returns by itself, the state reads "On: every app is debuggable", and `adb jdwp` lists app processes.
- [ ] Swipe the notification away: it comes back.
- [ ] Turn off, restart, and confirm the notification is gone and `getprop ro.debuggable` is 0.

## 4. Call capture
- [ ] Record, call capture on: "Install injector" shows download progress (about 85 MB) and finishes Ready.
- [ ] Record a running app with Network on and one Java class named. After Stop, Review shows "Captured calls" with counts, and the export has a `calls` section.
- [ ] Confirm no secret in the exported call text (tokens, cookies) and that the app still behaves.
- [ ] Let a recording run past the 10 minute limit: the injector process is gone afterwards (`pgrep -f frida-inject`).

## 5. Other root features
- [ ] Logcat capture on a recording: lines appear in the export, redacted.
- [ ] Start at boot (Bridge, Startup): reboot, the bridge starts. This was broken before the receiver fix.
- [ ] ADB over TCP needs the network switch; stop it and confirm `getprop service.adb.tcp.port` is -1.

## 6. Patch workspace
- [ ] Choose a base APK plus its split APKs together; the progress reads Copying, Reading, Merging, Writing, Aligning; the result names the merged APK.
- [ ] Choose a patch set and a keystore, Build: progress shows, the result is signed, saving writes the APK and its provenance.
- [ ] `apksigner verify` and `zipalign -c -P 16 4` pass on the saved APK; install it.

## 7. Assistant
- [ ] Choose a model from Azphalt Store; "Download weights" shows a percentage and the digest check passes.
