# Debian rootfs, desktop profiles and runtime boundaries

## What runs today

The app keeps an ARM64 Debian Bookworm root filesystem under its private files directory. PRoot launches Debian's Bash on a native Android PTY and bind-mounts the Android-provided /dev, /proc and /sys views plus the app's shared folder.

This is a rootless userspace environment, not an LXC container. PRoot translates filesystem and process behavior; it does not create Linux namespaces, grant Android root, or bypass SELinux.

## Reproducible base and first-run provisioning

The Debian base archive is pinned by release URL and SHA-256 in BootActivity. The archive is downloaded to a temporary file, verified, and only then extracted. A failed or partial download is never treated as a valid rootfs.

Desktop packages are installed as a separate versioned profile. DesktopEnvironment.kt is the source of truth for profile ID, package list, session command and profile version. A successful profile install creates a marker below:

    /var/lib/droidian-desktop/profiles/

At startup the app checks the marker, the expected session executable and the XKB data directory. It only runs apt-get when one of those checks fails. Increment the profile version whenever its package list or provisioning behavior changes.

This gives us a repeatable, testable provisioning recipe without putting hundreds of megabytes of preinstalled desktop packages in the APK. It is not yet a byte-for-byte reproducible rootfs image: APT still resolves package versions from the configured Bookworm repository. The next step for bit-reproducible images is to select a Debian snapshot timestamp, lock package versions, and build/export a versioned rootfs artifact in CI.

## Desktop profile boundary

DesktopEnvironment describes Debian-side software only:

- LXQt is the default profile for a phone-sized screen. Its package set contains lxqt-core, XFWM4, D-Bus/X11, XKB data and terminal tools.
- XFCE is retained as a fallback profile.

The profile does not start or configure Lorie. It only installs Debian packages and supplies the session command (startlxqt or startxfce4).

## Graphics backend boundary

LorieServerService owns the embedded X server in Android process :lorie. It does not know which desktop environment is installed. The Android launcher:

1. starts Debian under PRoot;
2. prepares the selected Debian profile;
3. starts the Lorie service with Debian's TMPDIR and XKB path;
4. waits for the real X11 Unix socket at TMPDIR/.X11-unix/X0;
5. opens the Android Lorie activity;
6. launches the selected session on DISPLAY=:0.

The Lorie process writes startup failures to TMPDIR/.droidian-lorie-error-<token>. The per-start started/error markers carry a unique token so stale files from an earlier Lorie process cannot satisfy a new readiness check; this also avoids using SharedPreferences as a cross-process readiness channel.

## LXC feasibility gate

Do not replace PRoot with LXC based only on package availability. Before implementing an LXC backend on a device, probe and document:

- user, mount, PID and network namespace availability;
- cgroup v2 controllers and delegation;
- mount propagation and permission to create required mounts;
- seccomp and SELinux restrictions for the app UID;
- Android service lifecycle and foreground-service constraints;
- display, input and GPU sharing requirements.

A normal unprivileged Android app may not have the kernel privileges needed by an LXC container. Until a real-device capability probe succeeds, PRoot remains the supported backend.
