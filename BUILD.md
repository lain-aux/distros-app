# Distros

Debug build of the Distros app (Material 3 Expressive, Jetpack Compose).

## Build

Requires JDK 17 and Android SDK platform 37.1 (compileSdk 37, compileSdkMinor 1),
Gradle 9.9.4 and AGP 9.5.3. Compose 1.13 / Material3 1.5 refuse AGP 8.x, and AGP 9
refuses the org.jetbrains.kotlin.android plugin, so this project uses AGP built-in
Kotlin plus org.jetbrains.kotlin.plugin.compose 2.2.10.

    ./gradlew :app:assembleDebug

## Layout

- data/     Droidspaces, zygone, feeds, Downloads hand-off, root shell, rootfs checks
- service/  install and launch foreground services
- shortcut/ dynamic shortcuts and the translucent trampoline
- ui/       theme (expressive motion + reduce-motion), navigation, screens

## sudo in an image

The desktop account these images create (`aux`, uid 1000) has no password, so a
sudo that prompts cannot be used. An image that wants `sudo` to work out of the
box should carry:

- the `sudo` package (Alpine: `apk add --no-cache sudo`; Debian:
  `apt-get install -y --no-install-recommends sudo`);
- `aux` in the distro's admin group where one exists (`wheel` on Alpine/Fedora,
  `sudo` on Debian/Arch);
- `/etc/sudoers.d/90-distros-aux`, mode `0440`, containing
  `aux ALL=(ALL) NOPASSWD: ALL`.

The app does the same three steps at every launch for existing containers and
journals the result, so an image built without them still gets sudo. `visudo -c`
parses the file before it is used, and `su aux -c 'sudo -n true'` has to succeed
before the journal line says it works.
