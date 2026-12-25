package dev.auroxion.distros.data

/**
 * The desktop a distro is set up for.
 *
 * Phosh is the one that is built and proven: the ZygOS-DroidSpaces image ships
 * /usr/local/bin/desktop, which sources /run/zygone/env, sets HOME and
 * XDG_RUNTIME_DIR, and ends in `exec dbus-run-session -- phoc -S --no-xwayland
 * -C /usr/share/phosh/phoc.ini -E start-phosh`. The other desktops are listed
 * only where zygone itself ships a unit for them, and are marked not-yet so the
 * step exists without promising anything.
 *
 * What each distribution packages, checked against its own package index:
 *  - Alpine (edge): `phosh` 0.59.0 in community, which pulls phoc.
 *  - Debian 13 (trixie): `phosh` 0.46.0, which pulls phoc and squeekboard.
 *  - Arch (Extra): `phosh` 0.59.0, plus squeekboard and phosh-mobile-settings.
 *  - Fedora: `phosh`, plus stevia-phosh-osk-provider for the keyboard.
 * On all four the session is started the same way: phoc as a Wayland client of
 * the socket zygone provides, under dbus-run-session, with
 * WAYLAND_DISPLAY=/run/zygone/wayland-0 and a writable XDG_RUNTIME_DIR. Only the
 * Alpine image is proven end to end on a phone so far.
 */
data class DesktopOption(
    val id: String,
    val label: String,
    val blurb: String,
    val available: Boolean,
    val packages: Map<String, String>,
    val notYet: String = "",
)

object Desktops {

    const val PHOSH = "phosh"

    val options = listOf(
        DesktopOption(
            id = PHOSH,
            label = "Phosh",
            blurb = "The phone shell from GNOME. Runs as a Wayland client of zygone's socket, so the whole distro is one window on this screen.",
            available = true,
            packages = mapOf(
                "alpine" to "phosh (community)",
                "debian" to "phosh (trixie)",
                "arch" to "phosh (extra) + squeekboard",
                "fedora" to "phosh + stevia-phosh-osk-provider",
            ),
        ),
        DesktopOption(
            id = "plasma-mobile",
            label = "Plasma Mobile",
            blurb = "KDE's phone desktop. zygone ships a unit for it, but this app does not set it up yet.",
            available = false,
            packages = mapOf("debian" to "plasma-mobile", "arch" to "plasma-mobile"),
            notYet = "zygone has a unit for it; the app's own setup for it is not written.",
        ),
        DesktopOption(
            id = "xfce",
            label = "XFCE",
            blurb = "A desktop through Xwayland. zygone ships units for it, and it is the lightest of the three.",
            available = false,
            packages = mapOf("alpine" to "xfce4", "debian" to "xfce4", "arch" to "xfce4", "fedora" to "xfce4-session"),
            notYet = "zygone has units for it; the app's own setup for it is not written.",
        ),
    )

    fun byId(id: String?): DesktopOption = options.firstOrNull { it.id == id } ?: options.first()
}
