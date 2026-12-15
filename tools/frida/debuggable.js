// Make an app believe it is debuggable, without changing its APK. Spawn mode, so it runs before the app's own code:
//
//   frida-compile tools/frida/debuggable.js -o debuggable.compiled.js    (Frida 17 no longer bundles the Java bridge; this pulls it in)
//   frida -U -f <package> -l debuggable.compiled.js
//
// Needs the frida-java-bridge package next to the script (npm install frida-java-bridge) for frida-compile.
//
// What it does: the app's own reads of FLAG_DEBUGGABLE return true, WebView remote debugging is switched on, and
// Debug.isDebuggerConnected()/waitingForDebugger() report no debugger.
// What it cannot do: attach a JDWP debugger, or make `run-as` work. Android decides both when it starts the process, from the
// installed manifest; for that use the Debuggable device mode in Rifling's Bridge screen (ro.debuggable=1, needs a restart).
//
// Not run on a device by its author: treat it as a starting point and check it against the app you are looking at.
import Java from "frida-java-bridge";

const FLAG_DEBUGGABLE = 2; // ApplicationInfo.FLAG_DEBUGGABLE
const HIDE_DEBUGGER = true; // set false to leave Debug.isDebuggerConnected() alone

Java.perform(() => {
  const mark = (info) => {
    if (info !== null) info.flags.value = info.flags.value | FLAG_DEBUGGABLE;
    return info;
  };

  // ContextWrapper.getApplicationInfo(): what an app reads about itself.
  const ContextWrapper = Java.use("android.content.ContextWrapper");
  ContextWrapper.getApplicationInfo.implementation = function () {
    return mark(this.getApplicationInfo());
  };

  // ApplicationPackageManager.getApplicationInfo / getPackageInfo: what an app reads through the package manager.
  const Pm = Java.use("android.app.ApplicationPackageManager");
  for (const overload of Pm.getApplicationInfo.overloads) {
    overload.implementation = function () {
      return mark(overload.apply(this, arguments));
    };
  }
  for (const overload of Pm.getPackageInfo.overloads) {
    overload.implementation = function () {
      const info = overload.apply(this, arguments);
      if (info !== null && info.applicationInfo.value !== null) mark(info.applicationInfo.value);
      return info;
    };
  }

  // WebView: keep remote debugging on whatever the app asks for, and ask for it now.
  const WebView = Java.use("android.webkit.WebView");
  WebView.setWebContentsDebuggingEnabled.implementation = function (_enabled) {
    this.setWebContentsDebuggingEnabled(true);
  };
  Java.scheduleOnMainThread(() => WebView.setWebContentsDebuggingEnabled(true));

  if (HIDE_DEBUGGER) {
    const Debug = Java.use("android.os.Debug");
    Debug.isDebuggerConnected.implementation = () => false;
    Debug.waitingForDebugger.implementation = () => false;
  }

  console.log("[rifling] debuggable preset active");
});
