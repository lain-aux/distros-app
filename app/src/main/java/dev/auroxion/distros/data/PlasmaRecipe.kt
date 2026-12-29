package dev.auroxion.distros.data

/**
 * Desktop Plasma, as its own recipe.
 *
 * Separate from Plasma Mobile on purpose: a different package set, a different
 * zygone unit (zygone-plasma.service, which ends in startplasma-wayland) and a
 * different session. Keeping them apart means a fix to one cannot quietly change
 * the other, and the two are listed as what they are rather than as one recipe
 * with a flag.
 *
 * The ordering is the same lesson the mobile recipe learned on a real phone: the
 * unit carries ConditionPathExists=/run/zygone/wayland-0, systemd evaluates it
 * once at boot before the socket exists and never retries, so the app starts the
 * unit itself at the moment the socket is confirmed.
 */
object PlasmaRecipe {

    /** zygone's own desktop-Plasma unit. */
    private const val SERVICE_UNIT = """[Unit]
Description=Plasma on Zygone's screen
Conflicts=zygone-plasma-mobile.service zygone-xfce.service zygone-x.service
After=dbus.service
# Skipped, without an error, while Zygone's daemon is not running.
ConditionPathExists=/run/zygone/wayland-0

[Service]
Environment=HOME=/root XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=/run/zygone/wayland-0
ExecStartPre=/bin/mkdir -p -m 700 /run/user/0
ExecStartPre=-/usr/bin/pulseaudio --daemonize=yes --exit-idle-time=-1
# dbus.service is the system bus. Plasma quits without a session bus, so it gets its own.
ExecStart=/usr/bin/dbus-run-session /usr/bin/startplasma-wayland
TimeoutStopSec=5

[Install]
WantedBy=multi-user.target
"""

    const val UNIT_SERVICE = "zygone-plasma.service"

    data class Report(
        val family: String = "",
        val already: List<String> = emptyList(),
        val installed: List<String> = emptyList(),
        val notPackaged: List<String> = emptyList(),
        val session: String = "",
        val audio: String = "",
        val failure: String? = null,
        val log: List<String> = emptyList(),
    ) {
        val ok: Boolean get() = failure == null
    }

    /** Packages and the unit. No session is started here. */
    suspend fun setUp(name: String): Report {
        val log = mutableListOf<String>()
        val reading = runCatching { DesktopInstall.read(name) }.getOrElse { failure ->
            return Report(failure = "The container did not answer with /etc/os-release: ${Reasons.describe(failure)}")
        }
        val plan = DesktopInstall.plasmaPlan(reading)
            ?: return Report(
                family = reading.pretty,
                failure = "This container says ID=${reading.id.ifBlank { "(nothing)" }}" +
                    (if (reading.idLike.isNotBlank()) " and ID_LIKE=${reading.idLike}" else "") +
                    ".\n\nThe app has a desktop Plasma package set for Arch, Debian, Fedora and Alpine only, " +
                    "so it will not invent package names for this one. Nothing was installed.",
            )
        val unreachable = runCatching { DesktopInstall.network(name, plan.mirrorHost) }.getOrNull()
        if (unreachable != null) {
            return Report(family = plan.family, failure = "No network in $name: $unreachable. Nothing was installed.", log = log)
        }
        val already = runCatching { DesktopInstall.installedIn(name, plan.manager, plan.packages) }.getOrElse { emptySet() }
        val missing = plan.packages - already
        val available = if (missing.isEmpty()) emptySet()
        else runCatching { DesktopInstall.availableIn(name, plan.manager, missing) }.getOrElse { missing.toSet() }
        val notPackaged = (missing - available).sorted()
        val toInstall = missing.filter { it in available }
        log += "${plan.family}: already " + (already.sorted().joinToString(" ").ifBlank { "(none)" }) +
            ", missing " + (missing.joinToString(" ").ifBlank { "(none)" })
        if (notPackaged.isNotEmpty()) log += "not in this distro's repository: " + notPackaged.joinToString(" ")

        val installedNow = mutableListOf<String>()
        if (toInstall.isNotEmpty()) {
            val command = DesktopInstall.installCommand(plan.manager, toInstall)
            log += command
            val r = runCatching { DesktopInstall.install(name, command) }.getOrNull()
            if (r == null || !r.ok) {
                return Report(
                    family = plan.family, already = already.sorted(), notPackaged = notPackaged,
                    failure = "${plan.manager} did not finish.\n\nThe command was:\n$command\n\nIts own words, last lines:\n" +
                        (r?.output?.lines()?.takeLast(15)?.joinToString("\n").orEmpty().ifBlank { "(it printed nothing)" }),
                    log = log,
                )
            }
            installedNow += runCatching { DesktopInstall.installedIn(name, plan.manager, toInstall) }.getOrElse { emptySet() }.sorted()
        }
        val audio = runCatching { AudioSetup.apply(name) }.getOrNull()
        audio?.note()?.let { log += it }
        return Report(
            family = plan.family,
            already = already.sorted(),
            installed = installedNow,
            notPackaged = notPackaged,
            audio = audio?.note().orEmpty(),
            log = log,
        )
    }

    /**
     * The unit, the software-GL drop-in, and the start, with the same three checks
     * the mobile recipe makes: the unit active, KWin still alive, zygone seeing a
     * window.
     */
    suspend fun startSession(name: String): String {
        val present = runCatching {
            Shell.su("${Ds.BIN} --name='$name' run 'test -f /etc/systemd/system/$UNIT_SERVICE && echo yes || echo no'", 20_000)
                .output.contains("yes")
        }.getOrDefault(false)
        var source = "the unit already in the container"
        var unit = SERVICE_UNIT
        if (!present) {
            val version = runCatching { Zy.capabilities().version }.getOrNull()
            val tags = listOfNotNull(version?.let { "v$it" }, version, "main").distinct()
            source = "the app's own copy"
            for (tag in tags) {
                val s = fetch("https://raw.githubusercontent.com/ravindu644/zygone/$tag/docs/desktops/plasma/zygone-plasma.service")
                if (s != null && s.contains("ExecStart")) {
                    unit = s
                    source = "zygone's docs at $tag"
                    break
                }
            }
        }
        val script = buildString {
            append("set -u\n")
            if (!present) {
                append("printf '%s' ").append(shellQuote(unit)).append(" > /etc/systemd/system/$UNIT_SERVICE\n")
            }
            append("mkdir -p /etc/systemd/system/$UNIT_SERVICE.d\n")
            append("printf '%s\\n' '[Service]' 'Environment=LIBGL_ALWAYS_SOFTWARE=1' > /etc/systemd/system/$UNIT_SERVICE.d/50-distros-software-gl.conf\n")
            append("systemctl daemon-reload\n")
            append("test -e /usr/lib/libEGL.so.1 && echo mesa=yes || echo mesa=no\n")
            append("systemctl start $UNIT_SERVICE 2>&1; echo start-rc=\$?\n")
            append("sleep 2\n")
            append("systemctl is-active $UNIT_SERVICE 2>&1\n")
        }
        val encoded = android.util.Base64.encodeToString(script.toByteArray(), android.util.Base64.NO_WRAP)
        val r = Shell.su(
            "${Ds.BIN} --name='$name' run 'echo $encoded | base64 -d > /tmp/distros-plasma-units.sh && " +
                "chmod 0755 /tmp/distros-plasma-units.sh && /tmp/distros-plasma-units.sh'",
            120_000,
        )
        Journal.record("desktop Plasma unit in '$name'", r.code, r.output.take(2500))
        val out = r.output
        val mesaThere = out.contains("mesa=yes")
        val active = out.lines().map { it.trim() }.any { it == "active" } && out.contains("start-rc=0")
        var kwinAlive = false
        if (active) {
            for (i in 0 until 5) {
                kotlinx.coroutines.delay(2_000)
                kwinAlive = runCatching {
                    Shell.su("${Ds.BIN} --name='$name' run 'ps -A -o comm= 2>/dev/null | grep -qx kwin_wayland && echo yes || echo no'", 20_000)
                        .output.contains("yes")
                }.getOrDefault(false)
                if (kwinAlive) break
            }
        }
        val kwinLines = if (active && !kwinAlive) {
            runCatching { Ds.unitJournal(name, UNIT_SERVICE) }.getOrDefault("")
                .lines().filter { it.contains("kwin", true) || it.contains("composit", true) }
                .takeLast(6).joinToString(" ")
        } else ""
        val window = if (kwinAlive) runCatching { Zy.showDesktop().output.contains("shown", true) }.getOrDefault(false) else false
        return when {
            active && kwinAlive && window -> "Desktop Plasma is up: the container's unit started it ($source), KWin is running and zygone has its window."
            active && kwinAlive -> "Desktop Plasma's session is up and KWin is running ($source), but zygone does not see a window yet."
            active -> "Desktop Plasma is installed and the container is fine, but the compositor will not start in it: KWin exited after the unit started" +
                (if (!mesaThere) ", and mesa is not in the container" else "") +
                (if (kwinLines.isNotBlank()) ". Its last lines: $kwinLines" else "") +
                ". That is this display path, not the install."
            else -> "Desktop Plasma is installed, but its unit would not start ($source); systemd's own words are in the journal."
        }
    }

    private fun fetch(url: String): String? = runCatching {
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 5_000
        c.readTimeout = 5_000
        c.requestMethod = "GET"
        try {
            if (c.responseCode != 200) return null
            c.inputStream.bufferedReader().readText().takeIf { it.isNotBlank() }
        } finally {
            c.disconnect()
        }
    }.getOrNull()

    private fun shellQuote(text: String): String = "'" + text.replace("'", "'\\''") + "'"

    fun describe(r: Report): String = buildString {
        if (r.family.isNotBlank()) append("Desktop Plasma on ${r.family}.\n\n")
        if (r.already.isNotEmpty()) append("Already there: ${r.already.joinToString(" ")}.\n")
        if (r.installed.isNotEmpty()) append("Installed now: ${r.installed.joinToString(" ")}.\n")
        if (r.notPackaged.isNotEmpty()) append("This distro does not package: ${r.notPackaged.joinToString(" ")}.\n")
        if (r.audio.isNotBlank()) append(r.audio + "\n")
        if (r.session.isNotBlank()) append("\n${r.session}\n")
        r.failure?.let { append("\n$it") }
    }.trim()
}
