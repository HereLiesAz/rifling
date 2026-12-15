# Debuggable device mode

Bridge, Debuggable device mode. Needs root and a root manager that loads module properties at boot (Magisk, KernelSU or APatch).

## What it does

Sets `ro.debuggable=1`. Android then starts every app process with a debugger port, so `adb jdwp`, Android Studio and `jdb` can attach to any app, whatever its manifest says. It does not make `run-as` work for other apps: that reads the package's own flag.

The property is read-only and is read while the system starts, so it cannot be set on a running phone. The mode writes a small module, `/data/adb/modules/rifling_debuggable/` (`module.prop` and a `system.prop` holding `ro.debuggable=1`), which the root manager loads early at boot. Nothing else on the device is touched.

## States

| State | Meaning | Offered |
| --- | --- | --- |
| Off | Module absent, property off. | Hold to turn on |
| On after a restart | Module written, property not yet on. | Hold to restart; Cancel |
| On: every app is debuggable | Module present, property on. | Turn off |
| Off after a restart | Module removed, property still on. | Hold to restart |

The state is read from the system property itself, so it cannot drift from what the phone is doing. The restart is offered only while a change is pending, and only behind a press-and-hold; it is never automatic. Turning the mode off is one tap.

## Refusals

It will not turn on when: root is missing; there is no `/data/adb/modules`; the device is already debuggable (a userdebug build or another module); or notifications for the app are off. The last one is deliberate: the reminder below is part of the safety of the mode. A module that cannot be written and read back is removed and nothing is remembered.

## The reminder

One ongoing notification, "Debuggable mode is ON" (or "restart to apply", "restart to turn off"), is shown whenever the mode is on or a restart is owed, on the lock screen too. It is re-evaluated at app launch, at boot and after every change, from the system property. Android 14 lets a user swipe away an ongoing notification, so dismissing it fires a broadcast that puts it straight back. It disappears only when the mode is off and the phone has been restarted.

Every enable, disable, refusal and restart request is written to the audit log (`debugmode.*`).

## Not verified

Written against the documented module format. Not run on a device: not on Magisk, KernelSU or APatch, and not the restart. In particular, whether a given root manager loads `system.prop` from a module directory created outside its installer is unconfirmed here.

## Frida preset

`tools/frida/debuggable.js` is the in-process alternative: spoofs the app's own reads of `FLAG_DEBUGGABLE`, forces WebView debugging on and hides the debugger from the app. It cannot give a debugger access; see the header of the script for how to run it (Frida 17 needs the Java bridge compiled in). Not run on a device.
