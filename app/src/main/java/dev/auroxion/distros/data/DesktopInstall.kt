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
    fun plan(reading: Reading): Plan? {
        val f = reading.family
        fun has(vararg words: String) = words.any { f.split(' ', '=').any { w -> w == it } }
        return when {
            has("alpine") -> Plan(
                "Alpine",
                "apk",
                listOf("phosh"),
                "apk add --no-cache phosh",
                "Alpine's phosh is in community (edge carries 0.59.0), so this needs the community repository enabled, which the image's own /etc/apk/repositories decides.",
                "dl-cdn.alpinelinux.org",
            )
            has("debian", "ubuntu") -> Plan(
                "Debian",
                "apt",
                listOf("phosh"),
                "apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends phosh",
                "Debian's phosh (trixie carries 0.46.0) comes from the image's own sources; no repository is added.",
                "deb.debian.org",
            )
            has("arch") -> Plan(
                "Arch",
                "pacman",
                listOf("phosh", "squeekboard"),
                "pacman -Sy --noconfirm phosh squeekboard",
                "Arch's phosh is in extra (0.59.0), with squeekboard as its on-screen keyboard.",
                "archlinux.org",
            )
            has("fedora") -> Plan(
                "Fedora",
                "dnf",
                listOf("phosh", "stevia-phosh-osk-provider"),
                "dnf install -y phosh stevia-phosh-osk-provider",
                "Fedora's phosh, with stevia as the on-screen keyboard provider.",
                "dl.fedoraproject.org",
            )
            else -> null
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
