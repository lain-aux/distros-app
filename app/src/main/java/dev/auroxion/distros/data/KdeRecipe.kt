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
                return Screen(route, true, "The container has zygone's socket at /run/zygone/wayland-0, by $route.")
            }
            kotlinx.coroutines.delay(1_000)
            waited += 1
        }
        return Screen(route, false, "The screen was arranged by $route, but /run/zygone/wayland-0 is not in the container after 40 seconds.")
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
        r.failure?.let { append("\n$it") }
    }.trim()
}
