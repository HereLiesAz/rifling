// Rifling call capture: one Frida script, run on the device by the pinned frida-inject, attached to the recorded app's process.
// It reports what the app does, as one line per event on stdout:   RIFLING:{"t":<epoch ms>,"k":"<kind>",...}
// The app prepends `globalThis.RIFLING_CONFIG = {...};` (see CaptureConfig.kt). No bodies, payloads or headers are ever read:
// the arguments (and, if asked, return values) of the Java methods the operator chose are stringified and truncated here, and redacted on the app side before they are saved.
import Java from "frida-java-bridge";

const config = Object.assign(
  { javaMethods: [], network: true, returns: false, maxArgChars: 160, maxHooks: 200, maxEventsPerSecond: 400 },
  globalThis.RIFLING_CONFIG || {},
);

// ---- output, with a rate limit so a hot method cannot flood the device ---------------------------------------------------
let windowStart = Date.now();
let inWindow = 0;
let dropped = 0;

function emit(event) {
  const now = Date.now();
  if (now - windowStart >= 1000) {
    if (dropped > 0) console.log("RIFLING:" + JSON.stringify({ t: now, k: "dropped", n: dropped }));
    windowStart = now;
    inWindow = 0;
    dropped = 0;
  }
  if (inWindow >= config.maxEventsPerSecond) {
    dropped++;
    return;
  }
  inWindow++;
  event.t = now;
  console.log("RIFLING:" + JSON.stringify(event));
}

function clip(text) {
  const s = String(text);
  return s.length > config.maxArgChars ? s.substring(0, config.maxArgChars) + "…" : s;
}

function show(value) {
  if (value === null || value === undefined) return "null";
  try {
    if (typeof value === "object" && value.$className === undefined && value.length !== undefined && value.constructor === Array) {
      return "[" + value.length + " items]";
    }
    return clip(value);
  } catch (e) {
    return "<unprintable>";
  }
}

function warn(message) {
  emit({ k: "warn", msg: clip(message) });
}

let hooked = 0;

// ---- Java: the methods the operator asked for --------------------------------------------------------------------------
function traceJava(spec) {
  const [className, methodName] = spec.split("!");
  let klass;
  try {
    klass = Java.use(className);
  } catch (e) {
    warn("no class " + className);
    return;
  }
  const names = new Set();
  const declared = klass.class.getDeclaredMethods();
  for (let i = 0; i < declared.length; i++) names.add(declared[i].getName());
  for (const name of names) {
    if (methodName && methodName !== "*" && methodName !== name) continue;
    if (hooked >= config.maxHooks) {
      warn("hook limit reached at " + className);
      return;
    }
    const method = klass[name];
    if (!method || !method.overloads) continue;
    for (const overload of method.overloads) {
      if (hooked >= config.maxHooks) return;
      try {
        overload.implementation = function () {
          const args = [];
          for (let i = 0; i < arguments.length; i++) args.push(show(arguments[i]));
          const result = overload.apply(this, arguments);
          const event = { k: "java", cls: className, m: name, args };
          if (config.returns) event.ret = show(result);
          emit(event);
          return result;
        };
        hooked++;
      } catch (e) {
        warn("cannot hook " + className + "." + name);
      }
    }
  }
}

// ---- Network: where the app connects and what it asks for (no content) ------------------------------------------------
function tryJava(label, block) {
  try {
    block();
  } catch (e) {
    // Another OkHttp version or a different platform build: not an error, just not present.
  }
}

function networkJava() {
  tryJava("okhttp-call", () => {
    for (const name of ["okhttp3.internal.connection.RealCall", "okhttp3.RealCall"]) {
      let klass;
      try {
        klass = Java.use(name);
      } catch (e) {
        continue;
      }
      for (const method of ["execute", "enqueue"]) {
        if (!klass[method]) continue;
        for (const overload of klass[method].overloads) {
          overload.implementation = function () {
            try {
              const request = this.request();
              emit({ k: "http", via: "okhttp", method: String(request.method()), url: clip(request.url().toString()) });
            } catch (e) {
              emit({ k: "http", via: "okhttp" });
            }
            return overload.apply(this, arguments);
          };
          hooked++;
        }
      }
    }
  });
  tryJava("url", () => {
    const URL = Java.use("java.net.URL");
    for (const overload of URL.openConnection.overloads) {
      overload.implementation = function () {
        emit({ k: "http", via: "URL.openConnection", url: clip(this.toString()) });
        return overload.apply(this, arguments);
      };
      hooked++;
    }
  });
  tryJava("socket", () => {
    const Socket = Java.use("java.net.Socket");
    for (const overload of Socket.connect.overloads) {
      overload.implementation = function () {
        emit({ k: "net", via: "Socket.connect", addr: show(arguments[0]) });
        return overload.apply(this, arguments);
      };
      hooked++;
    }
  });
  tryJava("dns", () => {
    const InetAddress = Java.use("java.net.InetAddress");
    for (const overload of InetAddress.getAllByName.overloads) {
      overload.implementation = function () {
        emit({ k: "dns", via: "InetAddress.getAllByName", host: show(arguments[0]) });
        return overload.apply(this, arguments);
      };
      hooked++;
    }
  });
}

// ---- Native: connect() and getaddrinfo() in libc, which every runtime and library ends up calling -----------------------
function libc() {
  for (const name of ["libc.so", "libc.so.6"]) {
    try {
      return Process.getModuleByName(name);
    } catch (e) {
      // try the next name
    }
  }
  return null;
}

function sockaddr(pointer) {
  const family = pointer.readU16();
  const port = (pointer.add(2).readU8() << 8) | pointer.add(3).readU8();
  if (family === 2) {
    const b = pointer.add(4).readByteArray(4);
    const v = new Uint8Array(b);
    return v.join(".") + ":" + port;
  }
  if (family === 10) {
    const v = new Uint8Array(pointer.add(8).readByteArray(16));
    const groups = [];
    for (let i = 0; i < 16; i += 2) groups.push(((v[i] << 8) | v[i + 1]).toString(16));
    return "[" + groups.join(":") + "]:" + port;
  }
  return null;
}

function networkNative() {
  const module = libc();
  if (module === null) return warn("no libc to hook");
  try {
    Interceptor.attach(module.getExportByName("connect"), {
      onEnter(args) {
        try {
          const addr = sockaddr(args[1]);
          if (addr !== null) emit({ k: "net", via: "connect", addr });
        } catch (e) {
          // an address this reader does not understand is skipped
        }
      },
    });
    hooked++;
  } catch (e) {
    warn("cannot hook connect");
  }
  try {
    Interceptor.attach(module.getExportByName("getaddrinfo"), {
      onEnter(args) {
        try {
          if (!args[0].isNull()) emit({ k: "dns", via: "getaddrinfo", host: clip(args[0].readUtf8String()) });
        } catch (e) {
          // skipped
        }
      },
    });
    hooked++;
  } catch (e) {
    warn("cannot hook getaddrinfo");
  }
}

// ---- extension point ---------------------------------------------------------------------------------------------------
// The app appends the operator's own hook script after this bundle (Patch, "Frida script"), so it can run without a compiler. It sees
// `rifling`: the Java bridge, `emit` (one RIFLING event per call, rate limited like every other), `clip`, `show`, `warn` and the config.
globalThis.rifling = Object.freeze({ Java, emit, clip, show, warn, config });

// ---- start -------------------------------------------------------------------------------------------------------------
if (config.network) networkNative();

if (Java.available) {
  Java.perform(() => {
    if (config.network) networkJava();
    for (const spec of config.javaMethods) traceJava(spec);
    emit({ k: "status", msg: "ready", hooks: hooked, java: true });
  });
} else {
  emit({ k: "status", msg: "ready", hooks: hooked, java: false });
}
