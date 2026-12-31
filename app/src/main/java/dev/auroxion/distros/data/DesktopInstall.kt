package dev.auroxion.distros.data

/**
 * Installing a graphical environment into a container that has none.
 *
 * The distro is there and zygone is ready, but nothing inside can draw: the probe
 * found no session. This is the path that fixes that, and it is deliberately
 * narrow: the family is read from the container's own /etc/os-release, never from
 * its name; the exact command is shown before anything runs; the network is
 * checked first, because a container in the host's network namespace has none;
 * and a family this app has no package set for is said so, with no package name
 * invented for it.
 */
object DesktopInstall {

    data class Reading(val id: String, val idLike: String, val pretty: String) {
        val family: String get() = listOf(id, idLike).joinToString(" ").lowercase()
    }

    data class Plan(
        val family: String,
        val manager: String,
        val packages: List<String>,
        val command: String,
        /** Where the package set comes from, in the plan's own words. */
        val source: String,
        val mirrorHost: String,
    )

    /**
     * Which of a plan's packages the image already carries.
     *
     * The question the card has to answer is not "which packages" but "will this
     * download anything", because a container in the host's network namespace has no
     * network of its own. Each family's own database is asked; a package whose name
     * the database does not know is simply not in the list.
     */
    suspend fun present(name: String, plan: Plan): List<String> {
        if (plan.packages.isEmpty()) return emptyList()
        val test = when (plan.manager) {
            "apt" -> "dpkg -s"
            "pacman" -> "pacman -Q"
            "dnf" -> "rpm -q"
            "apk" -> "apk info -e"
            else -> return emptyList()
        }
        val names = plan.packages.joinToString(" ")
        val out = Shell.su(
            "${Ds.BIN} --name='$name' run 'for p in $names; do $test ${'$'}p >/dev/null 2>&1 && echo ${'$'}p; done'",
            30_000,
        ).output
        val found = out.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return plan.packages.filter { pkg -> found.any { it == pkg || it.startsWith("$pkg-") } }
    }

    /** What the container says about itself. Its own file, not its name. */
    suspend fun read(name: String): Reading {
        val out = Shell.su("${Ds.BIN} --name='$name' run 'cat /etc/os-release 2>/dev/null'", 25_000).output
        val map = out.lines().mapNotNull { line ->
            val t = line.trim()
            if (!t.contains("=") || t.startsWith("#")) null
            else t.substringBefore("=").trim() to t.substringAfter("=").trim().trim('"', '\'')
        }.toMap()
        return Reading(map["ID"].orEmpty(), map["ID_LIKE"].orEmpty(), map["PRETTY_NAME"].orEmpty())
    }

    /**
     * The package set for that family, or null when there is none. Null is an
     * answer: it means the app will not invent a package name for a family it
     * does not know.
     */
    /** The desktops this installer knows how to put in a container. */
    const val PHOSH = "phosh"
    const val GNOME = "gnome"

    /**
     * The package set for a desktop, or null when there is none for that family.
     *
     * One seam, two desktops: the family is read from the container and the desktop
     * is a parameter, so adding GNOME did not fork the install path. Everything
     * downstream (the probe, the launcher, the launch) is unchanged.
     */
    fun plan(reading: Reading, desktop: String = PHOSH): Plan? = when (desktop) {
        GNOME -> gnomePlan(reading)
        else -> phoshPlan(reading)
    }

    /**
     * GNOME, for a phone-sized screen.
     *
     * The session binary is gnome-shell, and GNOME's own way to run a shell in a
     * window is a nested one inside a session bus, which is exactly the shape this
     * app launches a desktop in. Which argument does that depends on the build:
     * GNOME 49 removed --nested with the X11 backend and replaced it with --devkit,
     * which launches the separate mutter-devkit binary (Debian and Ubuntu ship it in
     * mutter-dev-bin). The app reads gnome-shell's own --help and uses what it finds.
     */
    fun gnomePlan(reading: Reading): Plan? {
        val f = reading.family
        fun has(vararg words: String) = words.any { f.split(' ', '=').any { w -> w == it } }
        return when {
            has("arch") -> Plan(
                "Arch", "pacman",
                listOf("gnome-shell", "gnome-session", "gnome-control-center", "gnome-terminal", "xdg-desktop-portal-gnome", "mutter-devkit"),
                "",
                "Arch's gnome-shell pulls mutter and the rest of the shell; gnome-session gives it a session, the portal its file dialogs and gnome-terminal a terminal to open. mutter-devkit is here because GNOME 49's nested shell is the devkit and Arch ships it as its own package, installing the binary at /usr/lib/mutter-devkit.",
                "archlinux.org",
            )
            has("debian", "ubuntu") -> Plan(
                "Debian", "apt",
                listOf("gnome-shell", "gnome-session", "gnome-control-center", "gnome-terminal", "xdg-desktop-portal-gnome", "mutter-dev-bin"),
                "",
                "Debian trixie's gnome-shell with gnome-session; the shell binary is what the app starts, nested. mutter-dev-bin is here because GNOME 49's nested shell is the devkit, and that binary is a separate package on Debian and Ubuntu.",
                "deb.debian.org",
            )
            has("fedora") -> Plan(
                "Fedora", "dnf",
                listOf("gnome-shell", "gnome-session", "gnome-control-center", "gnome-terminal", "xdg-desktop-portal-gnome", "mutter-devkit"),
                "",
                "Fedora's gnome-shell with gnome-session, plus mutter-devkit for the nested shell.",
                "dl.fedoraproject.org",
            )
            has("alpine") -> Plan(
                "Alpine", "apk",
                listOf("gnome-shell", "gnome-session", "gnome-terminal"),
                "",
                "Alpine carries gnome-shell in community, so that repository has to be enabled by the image itself. On Alpine the devkit binary (/usr/libexec/mutter-devkit) is inside the mutter package, which gnome-shell already pulls in, so no separate package is listed here.",
                "dl-cdn.alpinelinux.org",
            )
            else -> null
        }
    }

    fun phoshPlan(reading: Reading): Plan? {
        val f = reading.family
        fun has(vararg words: String) = words.any { f.split(' ', '=').any { w -> w == it } }
        return when {
            has("alpine") -> Plan(
                "Alpine",
                "apk",
                listOf("phosh", "pulseaudio"),
                "apk add --no-cache phosh pulseaudio",
                "Alpine's phosh is in community (edge carries 0.59.0), so this needs the community repository enabled, which the image's own /etc/apk/repositories decides.",
                "dl-cdn.alpinelinux.org",
            )
            has("debian", "ubuntu") -> Plan(
                "Debian",
                "apt",
                listOf("phosh", "pulseaudio"),
                "apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends phosh pulseaudio",
                "Debian's phosh (trixie carries 0.46.0) comes from the image's own sources; no repository is added.",
                "deb.debian.org",
            )
            has("arch") -> Plan(
                "Arch",
                "pacman",
                listOf("phosh", "squeekboard", "pulseaudio"),
                "pacman -Sy --noconfirm phosh squeekboard pulseaudio",
                "Arch's phosh is in extra (0.59.0), with squeekboard as its on-screen keyboard.",
                "archlinux.org",
            )
            has("fedora") -> Plan(
                "Fedora",
                "dnf",
                listOf("phosh", "stevia-phosh-osk-provider", "pulseaudio"),
                "dnf install -y phosh stevia-phosh-osk-provider pulseaudio",
                "Fedora's phosh, with stevia as the on-screen keyboard provider.",
                "dl.fedoraproject.org",
            )
            else -> null
        }
    }

    /**
     * The KDE Plasma Mobile set for that family.
     *
     * Read from the distributions themselves: Arch's plasma-mobile depends on kwin,
     * plasma-workspace, plasma-nano, plasma-nm, plasma-pa, plasma-keyboard, powerdevil,
     * milou and layer-shell-qt, and carries kscreen, plasma-settings and bluedevil as
     * optional; Debian trixie's plasma-mobile depends on the same shell pieces with
     * maliit-keyboard instead of plasma-keyboard and xdg-desktop-portal-kde alongside.
     * The keyboard package is the one that really differs, which is why it is named
     * per family rather than assumed.
     */
    fun kdePlan(reading: Reading): Plan? {
        val f = reading.family
        fun has(vararg words: String) = words.any { f.split(' ', '=').any { w -> w == it } }
        return when {
            has("arch") -> Plan(
                "Arch",
                "pacman",
                listOf(
                    "plasma-mobile", "plasma-settings", "plasma-keyboard", "plasma-nm", "plasma-pa",
                    "powerdevil", "milou", "kscreen", "xdg-desktop-portal-kde", "bluedevil", "pulseaudio", "mesa",
                ),
                "",
                "Arch's plasma-mobile is in extra and pulls kwin, plasma-workspace and plasma-nano itself; plasma-settings, kscreen and bluedevil are its optional pieces, named here because a phone needs them.",
                "archlinux.org",
            )
            has("debian", "ubuntu") -> Plan(
                "Debian",
                "apt",
                listOf(
                    "plasma-mobile", "plasma-settings", "maliit-keyboard", "kscreen",
                    "xdg-desktop-portal-kde", "bluedevil", "pulseaudio", "mesa",
                ),
                "",
                "Debian trixie's plasma-mobile pulls plasma-workspace, plasma-nano, plasma-nm, plasma-pa, powerdevil and milou, and depends on maliit-keyboard rather than plasma-keyboard.",
                "deb.debian.org",
            )
            has("fedora") -> Plan(
                "Fedora",
                "dnf",
                listOf("plasma-mobile", "plasma-settings", "kscreen", "xdg-desktop-portal-kde", "pulseaudio", "mesa"),
                "",
                "Fedora packages plasma-mobile officially; the keyboard comes from whatever the shell pulls, so this set names no keyboard of its own.",
                "dl.fedoraproject.org",
            )
            has("alpine") -> Plan(
                "Alpine",
                "apk",
                listOf("plasma-mobile", "pulseaudio", "mesa"),
                "",
                "Alpine carries plasma-mobile in community (edge), so the community repository has to be enabled by the image's own /etc/apk/repositories.",
                "dl-cdn.alpinelinux.org",
            )
            else -> null
        }
    }

    /**
     * Desktop Plasma, which is a different session from Plasma Mobile.
     *
     * KWin plus plasma-desktop, no mobile shell, and the same two pieces a container
     * needs regardless: a compositor with software GL (there is no GPU render node
     * in there) and pulseaudio, because zygone's unit starts it as a pre-step.
     */
    fun plasmaPlan(reading: Reading): Plan? {
        val f = reading.family
        fun has(vararg words: String) = words.any { f.split(' ', '=').any { w -> w == it } }
        return when {
            has("arch") -> Plan(
                "Arch", "pacman",
                listOf("plasma-desktop", "plasma-workspace", "kscreen", "xdg-desktop-portal-kde", "pulseaudio", "mesa"),
                "",
                "Arch's plasma-desktop and plasma-workspace from extra, which pull kwin; kscreen for the output, the portal for file dialogs, pulseaudio for the unit's pre-step and mesa for software GL.",
                "archlinux.org",
            )
            has("debian", "ubuntu") -> Plan(
                "Debian", "apt",
                listOf("plasma-desktop", "plasma-workspace", "kwin-wayland", "kscreen", "xdg-desktop-portal-kde", "pulseaudio", "mesa"),
                "",
                "Debian trixie names the compositor kwin-wayland, so it is asked for by that name rather than assumed from plasma-desktop.",
                "deb.debian.org",
            )
            has("fedora") -> Plan(
                "Fedora", "dnf",
                listOf("plasma-desktop", "kwin", "kscreen", "xdg-desktop-portal-kde", "pulseaudio", "mesa"),
                "",
                "Fedora's plasma-desktop with kwin named separately.",
                "dl.fedoraproject.org",
            )
            has("alpine") -> Plan(
                "Alpine", "apk",
                listOf("plasma-desktop", "kwin", "kscreen", "pulseaudio", "mesa"),
                "",
                "Alpine's plasma-desktop is in community, so that repository has to be enabled by the image itself.",
                "dl-cdn.alpinelinux.org",
            )
            else -> null
        }
    }

    /** Which of these the container already has, asked with its own package manager. */
    suspend fun installedIn(name: String, manager: String, pkgs: List<String>): Set<String> {
        if (pkgs.isEmpty()) return emptySet()
        val list = pkgs.joinToString(" ")
        val loop = when (manager) {
            "pacman" -> "for p in $list; do pacman -Q \"\$p\" >/dev/null 2>&1 && echo \"\$p\"; done"
            "apt" -> "for p in $list; do dpkg -s \"\$p\" >/dev/null 2>&1 && echo \"\$p\"; done"
            "dnf" -> "for p in $list; do rpm -q \"\$p\" >/dev/null 2>&1 && echo \"\$p\"; done"
            "apk" -> "for p in $list; do apk info -e \"\$p\" >/dev/null 2>&1 && echo \"\$p\"; done"
            else -> return emptySet()
        }
        val out = Shell.su("${Ds.BIN} --name='$name' run '$loop'", 60_000).output
        return out.lines().map { it.trim() }.filter { it in pkgs }.toSet()
    }

    /**
     * Which of these the distro's own repository offers, asked before anything is
     * installed. A name the repository does not have is named in the report instead
     * of failing the whole run.
     */
    suspend fun availableIn(name: String, manager: String, pkgs: List<String>): Set<String> {
        if (pkgs.isEmpty()) return emptySet()
        val list = pkgs.joinToString(" ")
        val loop = when (manager) {
            "pacman" -> "for p in $list; do pacman -Si \"\$p\" >/dev/null 2>&1 && echo \"\$p\"; done"
            "apt" -> "for p in $list; do apt-cache show \"\$p\" >/dev/null 2>&1 && echo \"\$p\"; done"
            "dnf" -> "for p in $list; do dnf -q info \"\$p\" >/dev/null 2>&1 && echo \"\$p\"; done"
            "apk" -> "for p in $list; do apk search -e \"\$p\" >/dev/null 2>&1 && echo \"\$p\"; done"
            else -> return emptySet()
        }
        val out = Shell.su("${Ds.BIN} --name='$name' run '$loop'", 90_000).output
        return out.lines().map { it.trim() }.filter { it in pkgs }.toSet()
    }

    /** The install for exactly the names that are missing, in one transaction. */
    fun installCommand(manager: String, pkgs: List<String>): String {
        val list = pkgs.joinToString(" ")
        return when (manager) {
            "pacman" -> "pacman -Sy --noconfirm $list"
            "apt" -> "apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends $list"
            "dnf" -> "dnf install -y $list"
            "apk" -> "apk add --no-cache $list"
            else -> ""
        }
    }

    /**
     * Whether the container can reach the network at all. Null means it answered,
     * a string means it could not (and says how it was asked). A container with
     * no checking tool at all is reported as unknown, not as reachable.
     */
    suspend fun network(name: String, host: String): String? {
        val probe = "h=$host; " +
            "if command -v curl >/dev/null 2>&1; then curl -fsS -m 8 -o /dev/null https://\$h/ && echo reachable || echo blocked; " +
            "elif command -v wget >/dev/null 2>&1; then wget -q --spider -T 8 https://\$h/ && echo reachable || echo blocked; " +
            "elif command -v nc >/dev/null 2>&1; then nc -z -w 8 \$h 443 && echo reachable || echo blocked; " +
            "elif command -v ping >/dev/null 2>&1; then ping -c 1 -W 5 \$h >/dev/null 2>&1 && echo reachable || echo blocked; " +
            "else echo unknown; fi"
        val out = Shell.su("${Ds.BIN} --name='$name' run '$probe'", 40_000).output.lowercase()
        return when {
            out.contains("reachable") -> null
            out.contains("unknown") ->
                "nothing inside it can check the network (no curl, wget, nc or ping), so this cannot be confirmed first"
            else -> "it could not reach $host"
        }
    }

    /** Runs the install in the container. Long: a package manager on a phone is slow. */
    suspend fun install(name: String, command: String): ShellResult =
        Shell.su("${Ds.BIN} --name='$name' run '$command'", 20 * 60_000L)
}
