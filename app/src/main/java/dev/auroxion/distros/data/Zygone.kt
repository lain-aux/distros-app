package dev.auroxion.distros.data

/**
 * The zygone side of the launch, read from zygone's own source
 * (ravindu644/zygone v1.2.0): the binary is not on PATH, the daemon keeps its
 * files in /data/local/zygone/guest, and a container's desktop connects to
 * /run/zygone/wayland-0 once the folder is bound in.
 */
object Zy {

    const val BIN = "/data/local/zygone/bin/zygone"
    const val HOME = "/data/local/zygone"
    const val GUEST = "/data/local/zygone/guest"
    const val GUEST_SOCKET = "/data/local/zygone/guest/wayland-0"

    data class Status(val daemonRunning: Boolean, val text: String)

    suspend fun present(): Boolean =
        Shell.su("test -x $BIN && echo present || echo missing").output.contains("present")

    suspend fun status(): Status {
        val r = Shell.su("$BIN status", 15_000)
        val text = r.output.ifBlank { r.code.toString() }
        val running = r.ok && text.contains("running") && !text.contains("not running")
        return Status(running, text)
    }

    /** The daemon's socket exists on the host side: proof the daemon is serving. */
    suspend fun socketPresent(): Boolean =
        Shell.su("test -S $GUEST_SOCKET && echo yes || echo no").output.contains("yes")

    suspend fun check(): String = Shell.su("$BIN check", 20_000).output

    /**
     * Starts the daemon and returns at once.
     *
     * `zygone daemon` in the foreground holds the terminal it was started from: run
     * through `su -c` its stdout is a pipe that never closes, so the call that started
     * it never came back and the whole launch stopped there, with nothing in the
     * journal to say where. Detached, with its own log, the same way `start` is run.
     */
    suspend fun startDaemon(): ShellResult =
        Shell.su("nohup $BIN daemon </dev/null >>$HOME/daemon.log 2>&1 & echo started", 25_000)

    suspend fun takeover(name: String): ShellResult =
        Shell.su("$BIN takeover -n '$name'", 120_000)

    /**
     * What the zygone on this phone can actually do.
     *
     * The binary the app installs (release v1.4.0) has no `start`; the one the
     * owner runs by hand does, and his proven sequence is
     * `zygone stop`, `zygone start -n NAME`, then the distro's own `desktop`
     * command. So the verb list is read from the installed binary at run time and
     * the launch follows whichever path it offers. Nothing here is assumed from a
     * version number.
     */
    data class Capabilities(
        val verbs: Set<String>,
        val usage: String,
        val isScript: Boolean,
        val version: String? = null,
    ) {
        val hasStart: Boolean get() = verbs.contains("start")

        /**
         * Whether this zygone's `show` answers at all. The version line decides it,
         * because the verb list does not: 1.4.0 answers "shown" through its answer
         * file, while the 1.1.0 shape only signals the daemon and prints nothing.
         * With no version to read, the absence of `start` is the fallback hint.
         */
        val showAnswers: Boolean
            get() = version?.let { atLeast(it, 1, 4) } ?: !hasStart

        val summary: String
            get() = (version?.let { "v$it, " } ?: "") +
                "verbs: " + verbs.sorted().joinToString(", ").ifBlank { "(the binary printed no verb list)" } +
                if (isScript) " (it is a script, not the binary)" else ""
    }

    /** "1.10.2" against (1, 4): true when it is at least that. */
    private fun atLeast(version: String, major: Int, minor: Int): Boolean {
        val parts = version.split('.').mapNotNull { it.takeWhile(Char::isDigit).toIntOrNull() }
        val foundMajor = parts.getOrNull(0) ?: return false
        val foundMinor = parts.getOrNull(1) ?: 0
        return foundMajor > major || (foundMajor == major && foundMinor >= minor)
    }

    suspend fun capabilities(): Capabilities {
        val help = Shell.su("$BIN help 2>&1", 20_000).output
        val firstLine = Shell.su("head -n 1 $BIN 2>/dev/null", 15_000).output.trim()
        val verbs = Regex("(?m)^\\s{2,}([a-z][a-z0-9-]*)\\b").findAll(help)
            .map { it.groupValues[1] }
            .filter { it !in setOf("the", "and", "its", "that", "with", "one", "which") }
            .toSet()
        val version = Regex("Zygone v([0-9][0-9.]*)").find(help)?.groupValues?.get(1)
        return Capabilities(verbs = verbs, usage = help, isScript = firstLine.startsWith("#!"), version = version)
    }

    /**
     * `zygone start -n NAME`, run in the background the way a terminal runs it: it
     * waits until something in the guest connects, which is after the desktop
     * starts, so the launch cannot block on it.
     */
    suspend fun startGuest(name: String, takeover: Boolean): ShellResult {
        // -t is what boots the container with it ("-n NAME boots with it"), so with
        // the switch on the app must not start the container first as well.
        val flag = if (takeover) " -t" else ""
        return Shell.su("nohup $BIN start -n '$name'$flag </dev/null >$HOME/start.log 2>&1 & echo started", 25_000)
    }

    suspend fun startLog(): String =
        Shell.su("tail -n 80 $HOME/start.log 2>/dev/null", 15_000).output

    /** zygone's own log: the only honest record of what it did with the screen. */
    const val LOG = "/data/local/zygone/log"

    suspend fun logSize(): Long =
        Shell.su("stat -c %s $LOG 2>/dev/null || echo 0", 15_000).output.trim().toLongOrNull() ?: 0L

    /** The daemon's own last lines: what it says about the screen and the guest. */
    suspend fun logTail(lines: Int = 120): String =
        Shell.su("tail -n $lines $LOG 2>/dev/null", 20_000).output

    suspend fun logSince(offset: Long): String =
        Shell.su("tail -c +${offset + 1} $LOG 2>/dev/null | tail -n 200", 20_000).output

    /**
     * zygone's log for the current session only. From the recorded baseline when
     * the file still reaches back past it, and the whole file when it does not,
     * which is what a daemon restart leaves: it opens that log with O_TRUNC, so
     * after a restart the whole file is this session.
     */
    suspend fun logForSession(baseline: Long): String {
        val size = logSize()
        return if (baseline <= 0L || size < baseline) logTail(400) else logSince(baseline)
    }

    /**
     * Take the screen for the desktop that is already shown: no -n, so zygone
     * neither starts nor stops a container. It answers "taking over, for the
     * desktop that is shown", or refuses when it is not safe to stop Android.
     */
    suspend fun takeoverShown(): ShellResult = Shell.su("$BIN takeover", 120_000)

    suspend fun showDesktop(): ShellResult = Shell.su("$BIN show", 20_000)

    /**
     * zygone's own answer to "is a desktop shown": `zygone show` exits 0 and
     * answers "shown" when one is (session.c: SHOWN, answered at 645 and asked at
     * 1196), and exits 1 with "the desktop has no window yet" or "no desktop is
     * waiting" when none is. A takeover that is running also means the guest has
     * the screen.
     */
    /**
     * How many times zygone has handed the screen to a guest, counted in its own
     * log. The count is what is compared, not a byte offset: the daemon opens that
     * file with O_TRUNC when it starts, so an offset into it means nothing.
     */
    suspend fun shownCount(): Int =
        Shell.su("grep -c 'showing the guest' $LOG 2>/dev/null || echo 0", 20_000).output.trim().toIntOrNull() ?: 0

    suspend fun isShown(): Boolean {
        val r = showDesktop()
        // Only an explicit answer counts. In the 1.1.0 shape `show` sends SIGUSR2
        // and prints nothing at all, exit 0 (session.c:734-745), so silence there
        // means "the signal was delivered", never "a desktop is shown".
        return r.output.contains("shown", ignoreCase = true) || r.output.contains("a takeover runs already")
    }

    /**
     * Whether this zygone's `show` answers at all. The 1.1.0 shape (the one with a
     * `start` verb) signals the daemon and prints nothing; the later shape (daemon
     * plus takeover) answers "shown" or "no desktop is waiting" through its answer
     * file. The verb list tells which one is installed.
     */
    suspend fun showAnswers(): Boolean {
        val caps = runCatching { capabilities() }.getOrNull() ?: return false
        return caps.showAnswers
    }

    /**
     * What zygone's answer to `show` actually means, in one sentence, for the four
     * answers its source produces (session.c: 645 for a shown desktop, 962 for
     * nothing waiting, 655 for a refusal).
     */
    fun describeShow(answer: String): String = when {
        answer.contains("shown", ignoreCase = true) ->
            "zygone says a desktop is on screen."
        answer.contains("no desktop is waiting") ->
            "zygone has no guest connected, so there is nothing to bring back."
        answer.contains("no window yet") ->
            "a guest is connected but has not drawn a window yet."
        answer.contains("takeover runs already") ->
            "a takeover holds the screen already, so the guest is on it."
        answer.contains("not safe now") ->
            "zygone will not touch Android's UI right now (its crash guard has acted); its log says why."
        else -> "zygone answered \"$answer\"."
    }

    /** What the daemon logged in the last few seconds, for a silent `show`. */
    suspend fun logTailLines(lines: Int = 8): List<String> =
        logTail(lines).lines().map { it.trim() }.filter { it.isNotEmpty() }

    suspend fun stop(): ShellResult = Shell.su("$BIN stop", 20_000)
}
