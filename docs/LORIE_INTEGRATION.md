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
