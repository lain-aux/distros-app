package dev.auroxion.distros.data

/**
 * Setting a container up for Plasma Mobile, in the order that survives failure.
 *
 * The order is the point. Packages first, then KDE's own files, and the screen
 * last: a screen that cannot be arranged must not throw away an install that
 * worked, which is what happened when the two were done in the other order on a
 * real phone. Every step reports what it found rather than assuming it: the
 * container's own package manager says what is installed and what its repository
 * has, and a name the distro does not package is named in the report instead of
 * failing the run.
 */
object KdeRecipe {

    data class Report(
        val family: String = "",
        val already: List<String> = emptyList(),
        val installed: List<String> = emptyList(),
        val notPackaged: List<String> = emptyList(),
        val settings: Boolean = false,
        val audio: String = "",
        val failure: String? = null,
        val log: List<String> = emptyList(),
    ) {
        val ok: Boolean get() = failure == null
    }

    /**
     * Packages and KDE's files. No screen, no launch: this is the half that must
     * succeed before anything is arranged.
     */
    suspend fun setUp(name: String, device: String = ""): Report {
        val log = mutableListOf<String>()
        val reading = runCatching { DesktopInstall.read(name) }.getOrElse { failure ->
            return Report(failure = "The container did not answer with /etc/os-release: ${Reasons.describe(failure)}")
        }
        val plan = DesktopInstall.kdePlan(reading)
            ?: return Report(
                family = reading.pretty,
                failure = "This container says ID=${reading.id.ifBlank { "(nothing)" }}" +
                    (if (reading.idLike.isNotBlank()) " and ID_LIKE=${reading.idLike}" else "") +
                    ".\n\nThe app has a Plasma Mobile package set for Arch, Debian, Fedora and Alpine only, " +
                    "so it will not invent package names for this one. Nothing was installed.",
            )
        log += "family ${plan.family}, manager ${plan.manager}"

        val unreachable = runCatching { DesktopInstall.network(name, plan.mirrorHost) }.getOrNull()
        if (unreachable != null) {
            return Report(family = plan.family, failure = "No network in $name: $unreachable. Nothing was installed.", log = log)
        }

        // What is there and what could be, both asked of the container itself.
        val already = runCatching { DesktopInstall.installedIn(name, plan.manager, plan.packages) }
            .getOrElse { emptySet() }
        val missing = plan.packages - already
        log += "already there: " + (already.sorted().joinToString(" ").ifBlank { "(none)" })
        val available = if (missing.isEmpty()) emptySet()
        else runCatching { DesktopInstall.availableIn(name, plan.manager, missing) }.getOrElse { missing.toSet() }
        val notPackaged = missing - available
        val toInstall = missing.filter { it in available }
        log += "missing: " + (missing.joinToString(" ").ifBlank { "(none)" })
        if (notPackaged.isNotEmpty()) log += "not in this distro's repository: " + notPackaged.joinToString(" ")

        val installedNow = mutableListOf<String>()
        if (toInstall.isNotEmpty()) {
            val command = DesktopInstall.installCommand(plan.manager, toInstall)
            log += command
            val r = runCatching { DesktopInstall.install(name, command) }.getOrNull()
            if (r == null || !r.ok) {
                return Report(
                    family = plan.family,
                    already = already.sorted(),
                    notPackaged = notPackaged.sorted(),
                    failure = "${plan.manager} did not finish.\n\nThe command was:\n$command\n\n" +
                        "Its own words, last lines:\n" +
                        (r?.output?.lines()?.takeLast(15)?.joinToString("\n").orEmpty().ifBlank { "(it printed nothing)" }),
                    log = log,
                )
            }
            // Asked again rather than assumed: the package manager's exit code is not
            // the same thing as the files being there.
            val after = runCatching { DesktopInstall.installedIn(name, plan.manager, toInstall) }.getOrElse { emptySet() }
            installedNow += after.sorted()
            log += "installed: " + (after.sorted().joinToString(" ").ifBlank { "(nothing landed)" })
        }

        val settings = runCatching { KdeSetup.apply(name, device) }.getOrNull()
        // Sound, before the session: the session then finds a working server, and a
        // silent desktop is a failure the note carries rather than one nobody sees.
        val audio = runCatching { AudioSetup.apply(name) }.getOrNull()
        audio?.note()?.let { log += it }
        val settingsOk = settings?.ok == true
        log += if (settingsOk) "KDE's own files written (lock on start, keyboard tuning, flashlight rule)"
        else "KDE's own files were not written: " + (settings?.output?.take(300) ?: "the container gave no answer")
        if (!settingsOk) {
            return Report(
                family = plan.family,
                already = already.sorted(),
                installed = installedNow,
                notPackaged = notPackaged.sorted(),
                failure = "The packages are in place but KDE's own settings files could not be written.",
                log = log,
            )
        }

        return Report(
            family = plan.family,
            already = already.sorted(),
            installed = installedNow,
            notPackaged = notPackaged.sorted(),
            settings = true,
            audio = audio?.note().orEmpty(),
            log = log,
        )
    }

    data class Screen(
        val route: String = "",
        val socket: Boolean = false,
        val note: String = "",
        val failure: String? = null,
    )

    /**
     * The screen, last and on its own.
     *
     * The route is whatever the installed build actually offers, asked of it: its
     * own Zygone Display flag, or the key in the container's settings, or nothing.
     * A build with neither gets zygone's documented takeover, which restarts the
     * container with the bind kept in its settings, and takes the screen while it
     * runs, so Android's own UI goes away until it ends. That is why this is a
     * separate step with its own words, and why it runs after the container is set
     * up: a screen that cannot be arranged must not cost the install.
     */
    suspend fun arrangeScreen(name: String): Screen {
        val support = runCatching { Ds.zygoneDisplaySupport(name) }.getOrNull()
        val route = support?.name ?: "UNKNOWN"
        when (support) {
            Ds.ZygoneDisplay.CLI_FLAG -> {
                runCatching { Ds.stop(name) }
                val r = runCatching { Ds.startWithZygoneFlag(name) }.getOrNull()
                if (r == null || !r.ok) {
                    return Screen(route, false, "Droidspaces did not accept --zygone: " + (r?.output?.take(300) ?: "no answer"))
                }
            }
            Ds.ZygoneDisplay.CONFIG_KEY -> {
                val w = runCatching { Ds.setZygoneKey(name, true) }.getOrNull()
                if (w == null || !w.ok) {
                    return Screen(route, false, "The container's settings could not take enable_zygone: " + (w?.output?.take(300) ?: "no answer"))
                }
                runCatching { Ds.stop(name) }
                val r = runCatching { Ds.start(name) }.getOrNull()
                if (r == null || !r.ok) {
                    return Screen(route, false, "The container did not start with its Zygone Display setting on: " + (r?.output?.take(300) ?: "no answer"))
                }
            }
            else -> {
                // No setting on this build: zygone's own takeover, which is the
                // documented route for exactly this case.
                val r = runCatching { Zy.takeover(name) }.getOrNull()
                if (r == null || !r.ok) {
                    return Screen(
                        route, false,
                        "This Droidspaces has no Zygone Display setting, and zygone's takeover did not take: " +
                            (r?.output?.take(300) ?: "no answer"),
                    )
                }
            }
        }
        // Asked, not assumed: the socket inside the container is the only proof.
        var waited = 0
        while (waited < 40) {
            if (runCatching { Ds.guestSocket(name) }.getOrDefault(false)) {
                // The socket is there, so the container's own path and service units
                // can do the starting: they are what zygone documents, and the app's
                // own session stays as the fallback when they do not.
                val units = runCatching { startService(name) }.getOrNull()
                val note = "The container has zygone's socket at /run/zygone/wayland-0, by $route." +
                    (units?.note?.let { " " + it } ?: "")
                return Screen(route, true, note)
            }
            kotlinx.coroutines.delay(1_000)
            waited += 1
        }
        return Screen(route, false, "The screen was arranged by $route, but /run/zygone/wayland-0 is not in the container after 40 seconds.")
    }

    /**
     * The container's own session unit, started directly once the socket is there.
     *
     * The unit carries ConditionPathExists=/run/zygone/wayland-0, which systemd
     * evaluates when the unit is started. At boot the socket does not exist yet, so
     * a unit enabled for boot is skipped with "start condition unmet", reported
     * inactive with an empty journal, and never retried. zygone ships a .path unit
     * for that, but a container may not have it, so the app does not depend on one:
     * it starts the service itself, at the moment it already knows the socket
     * exists, which is the condition the unit asks for.
     */
    private const val SERVICE_UNIT = """[Unit]
Description=Plasma Mobile on Zygone's screen
Conflicts=zygone-plasma.service zygone-xfce.service zygone-x.service
After=dbus.service
# Skipped, without an error, while Zygone's daemon is not running.
ConditionPathExists=/run/zygone/wayland-0

[Service]
Environment=HOME=/root XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=/run/zygone/wayland-0
ExecStartPre=/bin/mkdir -p -m 700 /run/user/0
ExecStartPre=-/usr/bin/pulseaudio --daemonize=yes --exit-idle-time=-1
# dbus.service is the system bus. Plasma quits without a session bus, so it gets its own.
ExecStart=/usr/bin/dbus-run-session /usr/bin/startplasmamobile
TimeoutStopSec=5

[Install]
WantedBy=multi-user.target
"""

    const val UNIT_SERVICE = "zygone-plasma-mobile.service"

    data class Units(
        val written: Boolean = false,
        val source: String = "",
        val active: Boolean = false,
        val conditionSkipped: Boolean = false,
        val note: String = "",
    )

    /**
     * Writes the unit when the container lacks it, starts it, and reports what
     * systemd says afterwards.
     *
     * The text comes from zygone's own docs at the version installed in the
     * container, with main as the fallback and the app's own copy last, so a
     * container with no network still gets a working unit.
     */
    suspend fun startService(name: String): Units {
        val present = runCatching {
            Shell.su("${Ds.BIN} --name='$name' run 'test -f /etc/systemd/system/$UNIT_SERVICE && echo yes || echo no'", 20_000)
                .output.contains("yes")
        }.getOrDefault(false)
        var source = "the unit already in the container"
        var service = SERVICE_UNIT
        if (!present) {
            val version = runCatching { Zy.capabilities().version }.getOrNull()
            val tags = listOfNotNull(version?.let { "v$it" }, version, "main").distinct()
            source = "the app's own copy"
            for (tag in tags) {
                val s = fetch("https://raw.githubusercontent.com/ravindu644/zygone/$tag/docs/desktops/plasma-mobile/zygone-plasma-mobile.service")
                if (s != null && s.contains("ExecStart")) {
                    service = s
                    source = "zygone's docs at $tag"
                    break
                }
            }
        }
        val script = buildString {
            append("set -u\n")
            if (!present) {
                append("printf '%s' ").append(shellQuote(service)).append(" > /etc/systemd/system/$UNIT_SERVICE\n")
                append("systemctl daemon-reload\n")
            }
            // Started now, while the socket is there, which is the condition it asks.
            // The container has no GPU render node, so KWin's compositing has to come
            // from software EGL. The drop-in is written before the first start, not
            // after a failure: on this display path the failure is "The used windowing
            // system requires compositing" and KWin quits itself.
            append("mkdir -p /etc/systemd/system/$UNIT_SERVICE.d\n")
            append("printf '%s\\n' '[Service]' 'Environment=LIBGL_ALWAYS_SOFTWARE=1' > /etc/systemd/system/$UNIT_SERVICE.d/50-distros-software-gl.conf\n")
            append("systemctl daemon-reload\n")
            append("test -e /usr/lib/libEGL.so.1 && echo mesa=yes || echo mesa=no\n")
            append("systemctl start $UNIT_SERVICE 2>&1; echo start-rc=\$?\n")
            append("sleep 2\n")
            append("systemctl is-active $UNIT_SERVICE 2>&1\n")
            append("systemctl status $UNIT_SERVICE --no-pager -l 2>&1 | head -n 25\n")
            append("echo '--- session processes ---'\n")
            append("ps -A -o comm= 2>/dev/null | grep -E '^(startplasma|plasma_session|kwin_wayland|ksplashqml|plasmashell|kded6)' | sort -u | tr '\\n' ' '\n")
            append("echo\n")
        }
        val r = runScript(name, script, 120_000)
        val out = r.output
        Journal.record("zygone session unit in '$name'", r.code, out.take(2500))
        val active = out.lines().map { it.trim() }.any { it == "active" } && out.contains("start-rc=0")
        val mesaThere = out.contains("mesa=yes")
        // "Active" is not the desktop. KWin is the compositor, and on this display
        // path it quits a few seconds in, leaving the rest of the session up with
        // nothing drawing. So it is asked again after a wait, and zygone is asked
        // whether it has a window.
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
                .lines().filter { it.contains("kwin", ignoreCase = true) || it.contains("composit", ignoreCase = true) }
                .takeLast(6).joinToString(" ")
        } else ""
        val window = if (kwinAlive) runCatching { Zy.showDesktop().output.contains("shown", ignoreCase = true) }.getOrDefault(false) else false
        val condition = out.lines().firstOrNull { it.contains("Condition", ignoreCase = true) && it.contains("was not met") }
        val skipped = out.contains("condition unmet", ignoreCase = true) || condition != null
        val sessionProcs = out.substringAfter("--- session processes ---", "").lines()
            .map { it.trim() }.firstOrNull { it.isNotBlank() }.orEmpty()
        val preStepFailed = out.contains("status=203") || out.contains("203/EXEC")
        return Units(
            written = r.ok && (!present || out.contains("start-rc=")),
            source = source,
            active = active,
            conditionSkipped = skipped,
            note = when {
                active && kwinAlive && window ->
                    "The container's own unit started the session ($source), KWin is running and zygone has its window" +
                        (if (sessionProcs.isNotBlank()) ", session: $sessionProcs" else "") + "."
                active && kwinAlive ->
                    "The session is up and KWin is running ($source), but zygone does not see a window yet."
                active ->
                    "The desktop is installed and the container is fine, but the compositor will not start in it: KWin exited after the unit started" +
                        (if (!mesaThere) ", and mesa is not in the container" else "") +
                        (if (kwinLines.isNotBlank()) ". Its last lines: $kwinLines" else "") +
                        ". That is this display path, not the install."
                active -> "The container's own unit started the session ($source)" +
                    (if (sessionProcs.isNotBlank()) ", running: $sessionProcs" else "") + "." +
                    (if (preStepFailed) " Its pulseaudio pre-step exited 203/EXEC (pulseaudio is not in that container), which does not stop the session." else "")
                skipped -> "The unit was skipped because its start condition was not met" +
                    (condition?.let { ": " + it.trim() } ?: "") +
                    ". That is an ordering problem, not a broken desktop: the socket was there when the app asked."
                else -> "The unit would not start ($source); systemd's own status is in the journal."
            },
        )
    }

    /** One unit file's text, or null when it cannot be had. */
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

    /** Runs a script inside the container by name, never as a quoted argument. */
    private suspend fun runScript(name: String, script: String, timeoutMs: Long): ShellResult {
        val encoded = android.util.Base64.encodeToString(script.toByteArray(), android.util.Base64.NO_WRAP)
        return Shell.su(
            "${Ds.BIN} --name='$name' run 'echo $encoded | base64 -d > /tmp/distros-kde-units.sh && " +
                "chmod 0755 /tmp/distros-kde-units.sh && /tmp/distros-kde-units.sh'",
            timeoutMs,
        )
    }

    /** The report as the words the screen shows. */
    fun describe(r: Report): String = buildString {
        if (r.family.isNotBlank()) append("Plasma Mobile on ${r.family}.\n\n")
        if (r.already.isNotEmpty()) append("Already there: ${r.already.joinToString(" ")}.\n")
        if (r.installed.isNotEmpty()) append("Installed now: ${r.installed.joinToString(" ")}.\n")
        if (r.notPackaged.isNotEmpty()) {
            append("This distro does not package: ${r.notPackaged.joinToString(" ")}. ")
            append("The session may start without it, and this is where it would show.\n")
        }
        if (r.settings) append("KDE's own files are in place: the screen locks on start, the keyboard is tuned, the flashlight rule is installed.\n")
        if (r.audio.isNotBlank()) append(r.audio + "\n")
        r.failure?.let { append("\n$it") }
    }.trim()
}
