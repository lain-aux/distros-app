# Distros

An Android app that installs and launches Linux desktops on a rooted phone.

It drives [Droidspaces](https://github.com/ravindu644/Droidspaces-OSS) containers and
[zygone](https://github.com/ravindu644/zygone)'s Wayland socket: pick a distro, install it,
and launch its desktop on the phone's own screen with one tap, plus a home screen shortcut
for each one. Distros never updates, upgrades or reinstalls anything inside a container;
that is the distro's own business.

The app itself does nothing privileged beyond calling `droidspaces` and `zygone` through
`su`. It never extracts a rootfs inside the app, and it does not modify either project.

## Requirements

- A rooted phone (Magisk, KernelSU or APatch) with a kernel that runs containers.
- **Droidspaces 7.6.0** for the full feature set, or **7.5.0** if you prefer the installed
  copy. A statically linked arm64 `droidspaces` 7.6.0 is bundled in
  `app/src/main/jniLibs/arm64-v8a/libdroidspaces.so` and can be used instead of an
  installed one; the app has a setting for which to use, and only one daemon can run at a
  time.
- **zygone 1.4.0**, installed at `/data/local/zygone`. It supplies `/run/zygone/wayland-0`
  in the container, which the app binds in as `/run/zygone`. zygone 1.4.0's verb for
  opening a session is `takeover`; there is no `start`.
- Android 12 (API 31) or newer on arm64.

Some features depend on the phone's kernel, not on the app: sandboxed image decoding and
web content need `CONFIG_USER_NS`, Droidspaces' macvlan network mode needs
`CONFIG_MACVLAN`, and IPv6 NAT needs it built in. The app reads those from the kernel and
says what is missing rather than offering a switch that cannot work.

## Build

Needs JDK 17 and Android SDK platform 37.1 (`compileSdk 37`, `compileSdkMinor 1`).

    ./gradlew :app:assembleDebug

The debug APK lands in `app/build/outputs/apk/debug/app-debug.apk`. It is debug-signed;
nothing here is set up for a release build or a Play upload.

Versions this project is pinned to: Gradle 9.9.4, AGP 9.5.3, Compose BOM 2026.12.00,
Compose 1.13 / Material3 1.5, Kotlin Compose plugin 2.2.10. AGP 9 refuses the
`org.jetbrains.kotlin.android` plugin, so the project uses AGP's built-in Kotlin support.

`.github/workflows/build.yml` builds the debug APK on every push.

## Layout

- `data/` — Droidspaces, zygone, feeds, Downloads hand-off, root shell, rootfs checks,
  graphics modes, network mode, kernel facts, accounts inside a container.
- `service/` — the install and launch foreground services.
- `shortcut/` — dynamic shortcuts and the translucent trampoline activity.
- `ui/` — theme (expressive motion, reduce-motion), navigation, screens.

## Licence

GPL-3.0. See `LICENSE`.

Bundled third-party binaries keep their own licences, reproduced in
`app/src/main/assets/licenses/`: Droidspaces (GPL-3.0), virglrenderer and libepoxy (MIT),
gl4es (MIT). zygone is not vendored here; install it separately.
