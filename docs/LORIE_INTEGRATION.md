# Native X11 desktop integration (Lorie)

## Status

This document records the replacement architecture for the former TigerVNC + websockify + noVNC + WebView desktop path.

The current app build at commit `84a5aff71b9160d23fd2c05d71d27efb65702a46` is green, but it is still a preparation/diagnostics build. It does **not** contain the native X11 desktop integration.

## Target runtime

- Android owns the UI and the native X11 display surface.
- Debian Bookworm ARM64 continues to run unprivileged under the app-bundled PRoot runtime.
- XFCE runs in Debian and connects to the Android-hosted X server through a local Unix-domain socket (or another explicitly validated local transport).
- The Android desktop screen embeds the native Lorie view; no browser, WebView, VNC framebuffer, or second companion APK is part of the target design.
- Touch, stylus, physical keyboard and mouse events are routed by the native view.
- The Debian rootfs and user files remain persistent in app-private storage; shared files remain mounted at `/mnt/shared`.

## Lorie source findings

Upstream: [termux/termux-x11](https://github.com/termux/termux-x11), GPL-3.0-or-later. The upstream repository is now pinned as a Git submodule at `third_party/termux-x11`, commit `9c566abe760ef2843403c058f538e3d5ac0a67b8`. Its nested native dependencies are declared by the upstream `.gitmodules`; initialize them recursively before attempting the native build. The current Android CI intentionally does not initialize or compile this submodule yet, so the existing green build must not be interpreted as a Lorie build.

The relevant implementation is larger than a view class:

- `lorie/src/main/java/com/termux/x11/LorieView.java` implements the Android rendering/input view and JNI calls.
- `lorie/src/main/java/com/termux/x11/CmdEntryPoint.java` is the command/server entry point and loads `libXlorie.so`.
- `lorie/src/main/java/com/termux/x11/MainActivity.java` receives the server Binder, obtains its X connection FD and attaches it to `LorieView`.
- `lorie/src/main/java/com/termux/x11/LorieApp.java` coordinates ACTION_START broadcasts and pending server connections.
- `lorie/src/main/cpp/CMakeLists.txt` builds Xorg server components and dependencies including xorgproto, fontenc, pixman, xshmfence, Xdmcp, Xau, Xfont2, xkbcomp and xserver.
- The Gradle library build configures a host application ID and native loader arguments. The upstream app manifest also declares the original Application, Activity, receiver and supporting services.

Therefore, importing only `LorieView.java`, or packaging the shell-loader, is insufficient. The shell-loader route expects a separately installed `com.termux.x11` package and is explicitly excluded from the single-APK design.

## Droidian host contract scaffold

A first app-owned contract now exists at `app/src/main/java/it/droidian/desktop/lorie/LorieHost.kt` (commit `4df8ac894a0dd535675e925aa4c3d7b1c121fb03`). It defines the callbacks for both Android surfaces, key dispatch, input-device refresh, optional extra-key handling, DeX detection, and immutable display/renderer settings. The display settings resolver mirrors Lorie's scaled/exact/custom sizing policy, including the custom-mode fallback and CVT width rounding. Unit tests cover the resolution policy (commit `f6bfd2008ba76736bbeb7b3da2eae0ed0c225141`).

**Scope warning:** this is the Droidian-side interface and tested policy only. The upstream `LorieView` has not yet been copied or changed to consume it, and no Lorie JNI/native library is packaged by this step. It is an executable integration seam, not a desktop implementation or a claim that the view is already decoupled.

## LorieView host contract (source audit at pinned commit)

A direct source audit of `LorieView.java` at the pinned upstream commit confirms that its Activity coupling is concentrated in a finite host contract, but it is not just a surface callback:

| Concern | Current upstream dependency | Droidian host seam required |
|---|---|---|
| Main-thread dispatch | `MainActivity.handler` | Main-thread `Handler` supplied by the host |
| Main/cursor surfaces | `windowChanged(Surface)`, `cursorWindowChanged(Surface)` | Surface sink that forwards both surfaces to the active X-server connection |
| Input routing | `handleKey(KeyEvent)`; `mInputHandler.refreshInputDevices()` | Key dispatcher plus input-device refresh callback |
| Extra-keys behavior | `mExtraKeys.withoutCtrlAlt()`, `unsetSpecialKeys()`, `useTermuxEKBarBehaviour` | Optional extra-keys controller; no-op implementation when the bar is absent |
| Display configuration | `displayResolutionMode`, `displayScale`, `displayResolutionExact`, `displayResolutionCustom`, `adjustResolution`, `displayStretch` | Immutable display-settings snapshot, read on layout/resize |
| Renderer/input preferences | `displayFilteringMode`, `zoomFollowsCursor`, `hardwareKbdScancodesWorkaround`, `clipboardEnable`, `enforceCharBasedInput` | Immutable renderer/input-settings snapshot |
| Display classification | `SamsungDexUtils.checkDeXEnabled(activity)` | Host query for DeX state (false on unsupported devices) |

This gives a concrete extraction boundary: introduce a small `LorieHost` interface and inject it into a Droidian-owned copy/fork of `LorieView`. Do not retain `MainActivity.findActivity(context)` or static access to the upstream Activity. Keep Android framework responsibilities (IME, clipboard, `SurfaceView`, `Choreographer`) inside the view; route only app/session responsibilities through the host.

The first adapter can deliberately omit optional Termux-only UI (extra-keys bar, DeX-specific classification) while preserving keyboard dispatch, surface lifecycle, input-device refresh, and settings. Upstream lifecycle detail: `onDetachedFromWindow()` destroys `mNativeContext`, while `onAttachedToWindow()` only registers the frame callback and does not recreate the native context. A Droidian fork must either guarantee a fresh LorieView instance after detach or make native context creation/destruction re-entrant. In either case, the X-server process/session must remain independent of view attachment so Activity recreation does not terminate Debian.

### Server bridge remains a separate blocker

The app-owned AIDL client now uses the upstream Binder descriptor `com.termux.x11.ICmdEntryInterface` and preserves the upstream transaction order (`getXConnection`, `getLogcatOutput`, `reportFatalError`, `windowChanged`, `cursorWindowChanged`, `isProbing`, `probeDrawn`). This replaces the earlier Droidian-only `it.droidian.desktop.lorie.ILorieServer` descriptor, which could not interoperate with an unmodified upstream endpoint. The Kotlin connection wrapper now binds to the compatible generated interface. This is protocol alignment only: there is still no in-app `ICmdEntryInterface.Stub`, no native X-server launcher, and no Lorie JNI library packaged.

The view's two surface callbacks are not a complete server API. Upstream `MainActivity.connectToService(IBinder)` obtains the command-entry service, attaches the X connection FD to `LorieView`, then calls `sendSurface()` and `reloadPreferences()`. `CmdEntryPoint` creates the ACTION_START intent targeted at the upstream application ID, and `LorieApp` receives it and tracks pending Binder connections. A single-APK implementation must replace this package-targeted broadcast with a Droidian-owned in-process/service bridge and define FD ownership, reconnection, and shutdown explicitly. Merely making the view compile will not start an X server.

## Integration milestones

1. **Vendor and audit upstream sources.** DONE: pin the upstream repository as a submodule at an exact commit. NEXT: initialize its nested submodules, inventory their licenses, and include GPL-3.0 license text, copyright notices, source modifications and all required third-party notices before distributing a combined APK.
2. **Decouple the Android host contract.** NEXT: fork/copy LorieView into a Droidian-owned source set and inject the audited LorieHost contract above. Add unit tests for settings mapping and host callbacks; preserve the upstream native JNI method signatures. Keep Termux-only extra-keys and DeX behavior optional.
3. **Build the native server in this app.** Adapt the Lorie Gradle/CMake module to DroidianDesktop's application ID and NDK/toolchain. Remove assumptions that a second Termux:X11 APK or shell-loader is installed.
4. **Create an in-app server lifecycle.** Start and stop the native X server under the user-started Linux session service. Replace the external ACTION_START/package broadcast dependency with an in-process or app-internal Binder/FD bridge. Preserve the upstream ownership/lifecycle guarantees for FDs and server shutdown.
5. **Embed the native display.** Add a desktop Activity/Compose AndroidView backed by LorieView and connect it to the in-app server. Keep Android input, resize, density and keyboard handling.
6. **Connect Debian.** Start XFCE with `DISPLAY=:0` and the verified X socket path. Do not install TigerVNC, websockify or noVNC.
7. **Validate rendering.** First prove software rendering and interaction. Then inspect the actual GL/EGL renderer and benchmark on target hardware before claiming GPU acceleration. Keep software rendering as fallback.

## Acceptance checks

- One APK; no Termux:X11 companion package.
- One tap starts/resumes Debian and presents the desktop in a native Android surface.
- No WebView/noVNC/VNC/websockify processes in the desktop path.
- XFCE can launch and render; touch, keyboard and mouse input work.
- Session survives Activity recreation and remains alive until the user explicitly stops it.
- Shared storage is visible inside Debian.
- CI builds ARM64 native libraries and verifies 16 KB ELF alignment.
- GPU acceleration is reported only when the selected renderer is confirmed on the actual device; otherwise report software rendering.

## Current blocker / engineering note

Lorie's view and X server communicate through a server-side Binder interface and file descriptors. The upstream launcher/service path is designed around the Termux:X11 application. The integration task has now been split into two independently testable seams: (1) the LorieView-to-Android-host contract, audited above, and (2) the native server Binder/FD lifecycle. Neither seam has yet been implemented in the app; the current APK remains preparatory only.


## JNI and server-connection audit (pinned upstream commit)

A second source audit reached into the native implementation. This changes the integration estimate materially: preserving the Java package name is necessary, but it is not sufficient to make the view standalone.

### JNI ABI constraints

- `lorie/src/main/cpp/lorie/activity/activity.cpp` registers native methods against the literal class names `com/termux/x11/LorieView`, `com/termux/x11/LorieView$CriticalNativeProbe`, and `com/termux/x11/MainActivity`.
- `nativeInit()` resolves `com/termux/x11/MainActivity` and caches method/field IDs for `clientConnectedStateChanged()` and `lastServerHeartbeat`; it also resolves view methods `resetIme()` and `setRendererViewport(IIIIFFFF)`.
- `LorieViewResources` reads the Java field `activity` with the exact descriptor `Lcom/termux/x11/MainActivity;` and retains it as a global JNI reference.
- `cmdentrypoint.cpp` separately registers natives against `com/termux/x11/CmdEntryPoint`.

Consequently, a package rename or a Kotlin-only `LorieHost` adapter cannot work by itself. A real fork must change Java and C++ together, replacing the cached Activity JNI contract with a deliberately designed host bridge, or provide a compatibility facade with the exact required methods/fields. The latter is not yet implemented and should not be faked with empty stubs.

### Actual X-server connection sequence

The upstream flow is not simply “start X server, then attach Surface”:

1. Native `CmdEntryPoint` starts the X server and creates an `ICmdEntryInterface` Binder endpoint.
2. The command entry point broadcasts `ACTION_START` to `BuildConfig.APPLICATION_ID`, carrying that Binder in a Bundle.
3. `LorieApp` receives the Binder and either holds it pending or calls `MainActivity.connectToService()`.
4. The Activity obtains logcat and X-connection `ParcelFileDescriptor` objects. It transfers ownership with `detachFd()` into `LorieView.startLogcat()` and `LorieView.connect()`.
5. The view sends both main and cursor surfaces through `ICmdEntryInterface.windowChanged()` / `cursorWindowChanged()`; it then reloads preferences and retries connection as needed.
6. Binder death/disconnect resets the view's connection state; the X server lifetime and the Android view lifetime are separate.

The single-APK implementation therefore needs a defined app-internal Binder/service endpoint (or an explicitly tested in-process equivalent), FD ownership/close rules, reconnection, Binder-death handling, and surface replay after view recreation. The current `LorieHost` contract does not yet model this server-connection lifecycle; it remains a view-host scaffold only.

### Decision before coding

Do not vendor only `LorieView.java` and do not add a facade `MainActivity` with placeholder methods. The next implementation unit must include the Java host adapter, the JNI Activity-reference removal in `activity.cpp`, the command-entry service bridge, and native build integration as one coherent change. Until that unit exists, the existing VNC/noVNC route remains the only runnable desktop path in the APK.


## Droidian-owned Binder/FD client bridge (first implementation)

The app now contains an AIDL contract at `app/src/main/aidl/it/droidian/desktop/lorie/ILorieServer.aidl` and a Kotlin client/lifecycle adapter at `LorieServerConnection.kt`. AIDL generation is explicitly enabled in the app Gradle configuration.

The adapter implements the Android-side protocol boundary:

- accepts a server Binder supplied by the future in-app launcher;
- links a Binder death recipient and rejects stale disconnect notifications;
- obtains logcat and X-connection `ParcelFileDescriptor` instances and transfers their raw descriptors with `detachFd()`;
- documents that the native callbacks take ownership and must close each FD;
- publishes both main and cursor surfaces after connection and supports replay after resize/view recreation;
- separates display-client detach from server/session shutdown, so detaching the UI does not implicitly terminate Debian or the X server.

**Integration boundary:** this is a concrete Android client-side Binder/FD component, not yet a running server. No native `CmdEntryPoint` implementation is currently creating an `ILorieServer.Stub`, no native callbacks are wired to `LorieView`, and the AIDL bridge is not yet invoked by the desktop Activity or Linux session service. The next code unit must implement the server-side Binder endpoint and native FD/surface callbacks, then connect this adapter to a real LorieView fork. CI must validate AIDL generation/compilation before treating this seam as build-verified.


## Embedded Android library build (integration milestone)

The root Gradle build now includes the pinned upstream `:lorie` Android library and its `:shell-loader:stub` compile-time module. The Droidian app depends on `:lorie`, uses the upstream `com.termux.x11.LorieApp` application lifecycle, and obtains `com.termux.x11.ICmdEntryInterface` from the library's own AIDL generation rather than maintaining a duplicate descriptor in the app. This preserves the upstream Java/JNI package names and the AIDL transaction codes expected by `libXlorie.so`.

CI installs the native build prerequisites (Bison, patch, Python) and now requires `libXlorie.so` to be present in the ARM64 APK with 16 KB PT_LOAD alignment, alongside the existing PRoot libraries. The library manifest also contributes the upstream receiver and Lorie activities; the Droidian launcher activity remains the app's own launcher.

This is the first attempt to compile and package the actual upstream X server as part of the single APK. It does not yet wire the Debian session launcher to start the X server, does not embed a `LorieView` in the Droidian desktop screen, and does not establish that the server renders on a physical device. CI results must be checked before claiming the native library is packaged successfully.


## In-process server launch wiring (implementation, CI pending)

The app now contains `com.termux.x11.LorieServerService`, declared in the isolated Android process `:lorie`. Its starter loads the upstream `libXlorie.so`, constructs the upstream `CmdEntryPoint` (which owns the native X-server Binder endpoint and ACTION_START broadcast), and uses the upstream `LorieApp` receiver/Activity path to attach the display surface. The server process is deliberately separate because upstream `lorieStartServer()` calls `exit(dix_main(...))` from its server thread; that must never terminate the Droidian UI process.

A small JNI helper compiled into the app's `libpty.so` sets `TMPDIR` and `XKB_CONFIG_ROOT` to the Android-visible paths inside the Debian rootfs. Debian preparation now installs XFCE, dbus-x11, xkb-data, fonts and xterm automatically; the launch flow starts the Lorie service and upstream native display Activity, then starts XFCE on `:0`. The old VNC/noVNC implementation has not been deleted yet, but this new launch path no longer invokes it.

Important verification boundary: the code is committed, but the latest GitHub Actions run must compile the integrated Gradle/native modules before this wiring can be considered build-valid. Even a successful CI build only proves compilation and packaging, not that the X server starts or that the Nothing Phone 3a Lite renders a usable surface. Device validation remains outstanding.
