package dev.auroxion.distros.data

import org.json.JSONObject

/**
 * The Droidspaces backend, as it actually behaves.
 *
 * Everything here was read from Droidspaces' own command line reference and
 * source (ravindu644/Droidspaces-OSS, 2026): the binary path, the workspace
 * layout, the JSON field names and the exit codes.
 */
object Ds {

    /** The Droidspaces app's own install path. */
    const val DEFAULT_BIN = "/data/local/Droidspaces/bin/droidspaces"

    /**
     * Which binary this app speaks to: the preinstalled one, or the copy this app
     * carries at a path he chooses. Set once at start from the setting, and by the
     * source switch when it changes, so every command in the app uses one binary.
     */
    @Volatile
    var BIN: String = DEFAULT_BIN
        private set

    fun configure(path: String?) {
        BIN = if (path.isNullOrBlank()) DEFAULT_BIN else path
    }
    const val WORKSPACE = "/data/local/Droidspaces"
    const val PACKAGE = "com.droidspaces.app"
    const val MAIN_ACTIVITY = "com.droidspaces.app.MainActivity"
    const val ACTION_INSTALL_ROOTFS = "com.droidspaces.app.action.INSTALL_ROOTFS"
    const val EXTRA_ROOTFS_FILE = "rootfs_file"

    data class Running(
        val name: String,
        val pid: Int,
        val os: String?,
        val hostname: String?,
        val ip: String?,
        val uptimeSec: Long,
        val ramUsedKb: Long,
        val cpuPermill: Int,
        val ramLimitKb: Long,
        val anlandSock: String?,
    )

    data class Show(val total: Int, val ramTotalKb: Long, val running: List<Running>)

    data class Check(
        val answered: Boolean,
        val version: String?,
        val requirementsMet: Boolean,
        val missing: List<String>,
        val raw: String,
    )

    /** Spaces in a container name become dashes in its paths. */
    fun dirName(name: String): String = name.replace(" ", "-")

    fun containerDir(name: String): String = "$WORKSPACE/Containers/${dirName(name)}"

    fun configPath(name: String): String = "${containerDir(name)}/container.config"

    fun logPath(name: String): String = "$WORKSPACE/Logs/${dirName(name)}/log"

    suspend fun present(): Boolean =
        Shell.su("test -x $BIN && echo present || echo missing").output.contains("present")

    suspend fun show(): Show? {
        val r = Shell.su("$BIN --json show")
        if (!r.ok) return null
        return runCatching {
            parseShow(r.output)
        }.getOrNull()
    }

    /** The same JSON, parsed from text another shell call already fetched. */
    fun parseShow(text: String): Show? = runCatching {
            val o = JSONObject(text.substringAfter("{").let { "{" + it })
            val running = o.optJSONArray("running") ?: return@runCatching Show(o.optInt("total"), o.optLong("ram_total_kb"), emptyList())
            val list = buildList {
                for (i in 0 until running.length()) {
                    val c = running.getJSONObject(i)
                    add(
                        Running(
                            name = c.optString("name"),
                            pid = c.optInt("pid"),
                            os = c.optString("os").ifBlank { null },
                            hostname = c.optString("hostname").ifBlank { null },
                            ip = c.optString("ip").ifBlank { null },
                            uptimeSec = c.optLong("uptime_sec"),
                            ramUsedKb = c.optLong("ram_used_kb"),
                            cpuPermill = c.optInt("cpu_permill"),
                            ramLimitKb = c.optLong("ram_limit_kb"),
                            anlandSock = c.optString("anland_sock").ifBlank { null },
                        )
                    )
                }
            }
            Show(o.optInt("total"), o.optLong("ram_total_kb"), list)
        }.getOrNull()

    suspend fun check(): Check {
        val r = Shell.su("$BIN --json check")
        if (!r.ok) return Check(false, null, false, emptyList(), r.output)
        val o = runCatching { JSONObject(r.output.substringAfter("{")) }.getOrNull()
            ?: return Check(false, null, false, emptyList(), r.output)
        val required = listOf("root", "kernel_version", "pid_ns", "mnt_ns", "uts_ns", "ipc_ns", "pivot_root", "procfs", "sysfs", "seccomp")
        val missing = required.filter { o.optInt(it, 0) == 0 }
        return Check(
            answered = true,
            version = o.optString("version").ifBlank { null },
            requirementsMet = o.optInt("requirements_met", 0) == 1,
            missing = missing,
            raw = r.output,
        )
    }

    /**
     * Whether a daemon is serving commands.
     *
     * Every command the CLI runs can be relayed to droidspacesd, which runs it in
     * its own SELinux domain (u:r:droidspacesd:s0). Without a daemon the CLI does
     * the work in whatever domain called it, and the container comes up without a
     * network namespace of its own: "[NET] ... is the host's own network namespace
     * - refusing to use it", and no internet. The daemon listens on an abstract
     * unix socket named "droidspaces", which is what /proc/net/unix shows.
     */
    suspend fun daemonServing(): Boolean =
        Shell.su("grep -q '@droidspaces' /proc/net/unix 2>/dev/null && echo serving || echo none", 15_000)
            .output.contains("serving")

    /**
     * Makes sure a daemon is serving before anything is started through it, and
     * says what it did. The daemon is started from the same binary, so there is no
     * version to disagree with.
     */
    suspend fun ensureDaemon(): String {
        if (daemonServing()) return "droidspacesd is serving, so commands run in its own domain"
        Shell.su("nohup $BIN daemon >/dev/null 2>&1 & echo launched", 20_000)
        var waited = 0
        while (waited < 50 && !daemonServing()) {
            kotlinx.coroutines.delay(200)
            waited++
        }
        val serving = daemonServing()
        val mode = Shell.su("$BIN mode", 15_000).output.trim()
        Journal.record(
            "droidspaces daemon",
            if (serving) 0 else 1,
            if (serving) "started it for this launch; mode says: ${mode.ifBlank { "(nothing)" }}"
            else "it did not start; mode says: ${mode.ifBlank { "(nothing)" }}",
        )
        return if (serving) "droidspacesd was started, so the container starts in its domain"
        else "droidspacesd did not start (mode: ${mode.ifBlank { "no answer" }}), so the container starts in this shell's domain"
    }

    suspend fun start(name: String): ShellResult = Shell.su("$BIN --name='$name' start", 90_000)

    /**
     * A start that also gives the container zygone's folder at /run/zygone, which
     * is the only way its desktop can reach the socket. zygone's own takeover
     * starts containers exactly this way (`-B HOST_DIR:GUEST_DIR`), and
     * Droidspaces keeps the bind in the container's settings and skips a duplicate,
     * so a later plain start has it too.
     */
    /**
     * The same call the Droidspaces app makes when he starts a container there:
     * `droidspaces -n NAME start`, with the container's own config deciding the
     * network mode and the bind mounts. NAT works from the app because nothing
     * overrides that config; a start that also carried --net=nat or -B did not
     * produce the same container, so nothing is passed any more.
     */
    suspend fun startWithZygoneBind(name: String): ShellResult =
        Shell.su("$BIN --name='$name' start", 120_000)

    /** The documented flag, used once and only when the config has no bind yet. */
    suspend fun startWithBind(name: String): ShellResult =
        Shell.su("$BIN --name='$name' --bind='${Zy.GUEST}:/run/zygone' start", 120_000)

    /**
     * How this build of Droidspaces gives a container zygone's screen.
     *
     * Read from the installed binary, never from a version number: a build can
     * carry the flag in its help text, or the key in a container's settings, or
     * neither. What was measured on a phone (v7.5.0) is that neither is there and
     * a hand-written `--bind=/data/local/zygone/guest:/run/zygone` does not take,
     * so the bind is not the route this app should take at all.
     */
    enum class ZygoneDisplay { CLI_FLAG, CONFIG_KEY, NONE }

    suspend fun zygoneDisplaySupport(name: String): ZygoneDisplay {
        val help = Shell.su("$BIN --help 2>&1", 20_000).output
        if (Regex("--zygone\\b").containsMatchIn(help)) return ZygoneDisplay.CLI_FLAG
        if (hasConfigKey(name, "enable_zygone")) return ZygoneDisplay.CONFIG_KEY
        return ZygoneDisplay.NONE
    }

    /** One key from the container's settings, as written. */
    suspend fun configKey(name: String, key: String): String? {
        val cfg = configPath(name)
        val out = Shell.su("grep -E '^[[:space:]]*${'$'}key[[:space:]]*=' '$cfg' 2>/dev/null | head -n 1", 20_000).output
        val line = out.lines().firstOrNull { it.contains("=") } ?: return null
        return line.substringAfter("=").trim()
    }

    /** Writes one key in the container's own settings, keeping a copy beside it. */
    suspend fun setConfigKey(name: String, key: String, value: String): ShellResult {
        val cfg = configPath(name)
        return Shell.su(
            "cp -f '$cfg' '$cfg.bak-distros' 2>/dev/null; " +
                "if grep -qE '^[[:space:]]*${'$'}key[[:space:]]*=' '$cfg'; then " +
                "sed -i -E 's/^[[:space:]]*${'$'}key[[:space:]]*=.*/${'$'}key=${'$'}value/' '$cfg'; " +
                "else printf '\\n${'$'}key=${'$'}value\\n' >> '$cfg'; fi; " +
                "grep -E '^[[:space:]]*${'$'}key[[:space:]]*=' '$cfg'",
            20_000,
        )
    }

    /** Whether the container can see a DRM render node, which KWin needs to draw. */
    suspend fun guestRenderNode(name: String): Boolean =
        Shell.su("$BIN --name='$name' run 'ls /dev/dri 2>/dev/null | grep -c ^renderD'", 20_000)
            .output.trim().toIntOrNull()?.let { it > 0 } ?: false

    /** Whether the container's own settings carry this key at all. */
    suspend fun hasConfigKey(name: String, key: String): Boolean =
        Shell.su("grep -qE '^[[:space:]]*${'$'}key[[:space:]]*=' '${configPath(name)}' 2>/dev/null && echo yes || echo no")
            .output.contains("yes")

    /** The start that lets Droidspaces do the mount itself. */
    suspend fun startWithZygoneFlag(name: String): ShellResult =
        Shell.su("$BIN --name='$name' --zygone start", 120_000)

    /**
     * The container's own Zygone Display switch, written where Droidspaces keeps it.
     *
     * A copy is kept beside it first: this is the daemon's file, and the app edits
     * one line of it, so a wrong edit has to be recoverable.
     */
    suspend fun setZygoneKey(name: String, on: Boolean): ShellResult {
        val cfg = configPath(name)
        val value = if (on) "1" else "0"
        return Shell.su(
            "cp -f '$cfg' '$cfg.bak-distros' 2>/dev/null; " +
                "if grep -qE '^[[:space:]]*enable_zygone[[:space:]]*=' '$cfg'; then " +
                "sed -i -E 's/^[[:space:]]*enable_zygone[[:space:]]*=.*/enable_zygone=${'$'}value/' '$cfg'; " +
                "else printf '\\nenable_zygone=${'$'}value\\n' >> '$cfg'; fi; " +
                "grep -E '^[[:space:]]*enable_zygone[[:space:]]*=' '$cfg'",
            20_000,
        )
    }

    /** Where a detached start writes Droidspaces' own words. */
    fun startLogPath(name: String): String = "/data/local/tmp/distros-start-${dirName(name)}.log"

    suspend fun startLog(name: String, lines: Int = 20): String =
        Shell.su("tail -n $lines '${startLogPath(name)}' 2>/dev/null", 20_000).output

    /**
     * A start that does not hold the caller open.
     *
     * `droidspaces start` blocks until the container is up, and on this phone that
     * has taken longer than two minutes. Holding a launch service open for it means
     * the start is torn down with the service if Android stops it. Started detached,
     * the start finishes on its own, its output is a file, and the caller only polls
     * Droidspaces' own state for the answer.
     */
    suspend fun startDetached(name: String, binds: List<String>): ShellResult {
        val args = "--name='$name'" + binds.joinToString("") { " --bind='$it'" } + " start"
        val log = startLogPath(name)
        return Shell.su(
            "rm -f '$log'; " +
                "if command -v setsid >/dev/null 2>&1; then setsid $BIN $args >'$log' 2>&1 </dev/null & " +
                "else nohup $BIN $args >'$log' 2>&1 </dev/null & fi; echo started",
            30_000,
        )
    }

    suspend fun stop(name: String): ShellResult = Shell.su("$BIN --name='$name' stop", 60_000)

    suspend fun config(name: String): Map<String, String> {
        val r = Shell.su("cat '${configPath(name)}' 2>/dev/null")
        if (!r.ok || r.output.isBlank()) return emptyMap()
        return r.output.lineSequence()
            .mapNotNull { line ->
                val t = line.trim()
                if (t.isEmpty() || t.startsWith("#") || !t.contains("=")) null
                else t.substringBefore("=").trim() to t.substringAfter("=").trim()
            }
            .toMap()
    }

    /**
     * Whether the container's own settings carry zygone's folder.
     *
     * Read from the config file itself, not from the parsed map: Droidspaces can
     * write one bind_mounts line per mount, and a map keeps only the last one.
     */
    /** Whether zygone's socket exists inside the container, which is what a desktop
     * needs before it can be started at all. */
    suspend fun guestSocket(name: String): Boolean =
        Shell.su("${BIN} --name='$name' run 'test -S /run/zygone/wayland-0 && echo yes || echo no'", 25_000)
            .output.contains("yes")

    suspend fun hasZygoneBind(name: String): Boolean = hasBind(name, "/run/zygone")

    /** Whether the container's settings carry a bind whose container path is this. */
    suspend fun hasBind(name: String, guestPath: String): Boolean =
        Shell.su("grep -q '$guestPath' '${configPath(name)}' 2>/dev/null && echo yes || echo no")
            .output.contains("yes")

    suspend fun configExists(name: String): Boolean =
        Shell.su("test -f '${configPath(name)}' && echo yes || echo no").output.contains("yes")

    suspend fun logTail(name: String, lines: Int = 25): String {
        val r = Shell.su("tail -n $lines '${logPath(name)}' 2>/dev/null")
        return if (r.output.isBlank()) "No log yet at ${logPath(name)}." else r.output
    }

    suspend fun isRunning(name: String): Boolean =
        show()?.running?.any { it.name == name } == true

    data class DesktopDiagnosis(
        val runDir: Boolean,
        val socket: Boolean,
        val units: List<String>,
        val enabledUnits: List<String>,
    ) {
        /** One sentence naming the link in the chain that is missing. */
        fun sentence(): String = when {
            !runDir ->
                "Inside the container there is no /run/zygone at all, so zygone's folder did not reach it; the bind in its settings is missing."
            !socket ->
                "/run/zygone is there but holds no wayland-0, so zygone's daemon is not serving into it."
            units.isEmpty() ->
                "The socket is there, but this container has no zygone desktop unit (zygone-plasma, zygone-plasma-mobile or zygone-xfce), so nothing inside ever starts a desktop on it."
            enabledUnits.isEmpty() ->
                "Its desktop units are installed but none is enabled: ${units.joinToString(", ") { it.substringAfterLast('/') }}. Enable one with systemctl enable --now <name>.path inside the container."
            else ->
                "The desktop units are enabled (${enabledUnits.joinToString(", ") { it.substringAfterLast('/') }}), so the desktop itself did not come up; its own log inside the container says why."
        }
    }

    /**
     * Asks the container itself where the chain broke, so a failed launch names
     * the missing link instead of repeating "no desktop".
     */
    suspend fun diagnoseDesktop(name: String): DesktopDiagnosis {
        val runDir = Shell.su("$BIN --name='$name' run test -d /run/zygone", 20_000).ok
        val socket = if (runDir) Shell.su("$BIN --name='$name' run test -S /run/zygone/wayland-0", 20_000).ok else false
        val units = if (runDir) {
            Shell.su("$BIN --name='$name' run 'ls /etc/systemd/system/zygone-* 2>/dev/null'", 25_000)
                .output.lines().map { it.trim() }.filter { it.isNotBlank() && it.contains("zygone-") }
        } else emptyList()
        val enabled = units.filter { unit ->
            Shell.su(
                "$BIN --name='$name' run 'systemctl is-enabled ${unit.substringAfterLast('/')} 2>/dev/null'",
                20_000,
            ).output.contains("enabled")
        }
        return DesktopDiagnosis(runDir, socket, units, enabled)
    }

    /** The container's own test for a live Wayland socket, as the launch step 4 needs. */
    /**
     * What has to be true for a desktop in this container to reach zygone's
     * socket, checked where it has to be true. From zygone's own units
     * (its docs/desktops folder) the four things are: /run/zygone bound in, the
     * socket in it, an env file naming the socket, and a runtime dir the desktop
     * can own. Then the desktop's own log says what it did with them.
     */
    suspend fun guestReport(name: String): String {
        // One script, written into the container and run by name, instead of a dozen
        // commands each wrapped in single quotes. That wrapping is what silently broke
        // the accounts check: the caller's quotes ended at the first inner one, so the
        // container got a fragment and the report read "can't create =: Read-only file
        // system". A file has no quoting problem at all.
        val script = """
echo "== the bind, as the container sees it"; grep /run/zygone /proc/mounts 2>&1
echo; echo "== the folder, as the container sees it"; ls -la /run/zygone 2>&1
echo; echo "== the socket"; test -S /run/zygone/wayland-0 && echo present || echo missing
echo; echo "== the env file"; cat /run/zygone/env 2>&1
echo; echo "== the runtime dirs"; ls -ld /run/user/* 2>&1
echo; echo "== the desktop process"; ps -o pid,user,args -p "${'$'}(cat /tmp/zygone-desktop.pid 2>/dev/null)" 2>/dev/null
echo; echo "== the image's desktop command"; ls -l /usr/local/bin/desktop /usr/bin/desktop 2>&1; head -n 1 /usr/local/bin/desktop 2>/dev/null
echo; echo "== the accounts in this distro"; awk -F: '${'$'}3 >= 1000 && ${'$'}3 < 65534 {print ${'$'}1, ${'$'}3, ${'$'}6}' /etc/passwd 2>&1; id -un
echo; echo "== /dev/shm"; touch /dev/shm/.probe && echo writable || echo not-writable; rm -f /dev/shm/.probe
echo; echo "== the desktop pid"; cat /tmp/zygone-desktop.pid 2>/dev/null; kill -0 "${'$'}(cat /tmp/zygone-desktop.pid 2>/dev/null)" 2>/dev/null && echo alive || echo dead
echo; echo "== the desktop log"; tail -n 25 /tmp/zygone-desktop.log 2>&1
echo; echo "== systemd, if the image has it"
if command -v systemctl >/dev/null 2>&1; then
  systemctl --failed --no-legend 2>&1 | head -10
  ls /etc/systemd/system/zygone-* 2>/dev/null
  for f in /etc/systemd/system/zygone-*.service; do
    [ -e "${'$'}f" ] || continue
    u=${'$'}(basename "${'$'}f")
    echo; echo "== unit ${'$'}u: status"; systemctl status "${'$'}u" --no-pager -l 2>&1 | head -n 30
    echo "== unit ${'$'}u: journal"; journalctl -u "${'$'}u" --no-pager -n 80 2>&1 | tail -n 80
  done
else
  echo "no systemd in this image"
fi
echo; echo "== the GPU nodes in the container"; ls -l /dev/dri 2>&1; echo "renderD: ${'$'}(ls /dev/dri 2>/dev/null | grep -c '^renderD')"
echo; echo "== the kernel config in the container"; zcat /proc/config.gz 2>/dev/null | grep -E "CONFIG_DRM_VGEM|CONFIG_MALI_DMA_FENCE|CONFIG_DRM_VIRTIO_GPU" || echo "no /proc/config.gz in the container"
echo; echo "== vulkan in the container"; ls /usr/share/vulkan/icd.d 2>&1; command -v vulkaninfo >/dev/null 2>&1 && vulkaninfo --summary 2>&1 | head -40 || echo "vulkaninfo is not installed in this image"
"""
        val encoded = android.util.Base64.encodeToString(script.toByteArray(), android.util.Base64.NO_WRAP)
        val out = Shell.su(
            "$BIN --name='$name' run 'echo $encoded | base64 -d > /tmp/distros-report.sh && " +
                "chmod 0755 /tmp/distros-report.sh && /tmp/distros-report.sh'",
            120_000,
        ).output
        return out.ifBlank { "(the container gave no answer)" }
    }

    /**
     * Whether the container is in the host's own network namespace.
     *
     * Droidspaces refuses to wire NAT into that ("is the host's own network
     * namespace - refusing to use it", src/net/netns.c), and then the container
     * has no internet. A container that shares the host's netns means it was not
     * given one of its own, so the app says so plainly instead of reporting a
     * vague network failure.
     */
    suspend fun netnsIsHost(name: String): Boolean? {
        val out = Shell.su(
            "pid=\$($BIN --name='$name' pid 2>/dev/null); " +
                "[ -n \"\$pid\" ] || exit 1; " +
                "a=\$(stat -Lc %i /proc/\$pid/ns/net 2>/dev/null); " +
                "b=\$(stat -Lc %i /proc/self/ns/net 2>/dev/null); " +
                "[ -n \"\$a\" ] && [ \"\$a\" = \"\$b\" ] && echo host-netns || echo own-netns",
            20_000,
        ).output
        return when {
            out.contains("host-netns") -> true
            out.contains("own-netns") -> false
            else -> null
        }
    }

    /**
     * Whether a process inside the container holds zygone's socket open.
     *
     * The socket file's own inode is not the number /proc/<pid>/fd shows: a socket
     * there reads `socket:[N]` where N is its sockfs inode. So the number is taken
     * from /proc/net/unix, the line whose path is the socket, and that number is
     * what is looked for in the containers' file descriptors. zygone's daemon runs
     * on the host, so a holder inside the container is the guest's own compositor.
     */
    suspend fun desktopConnected(name: String): Boolean {
        val out = Shell.su(
            "${BIN} --name='$name' run 'ino=\$(grep \" /run/zygone/wayland-0\" /proc/net/unix 2>/dev/null | head -n 1 | awk \"{print \\$7}\"); " +
                "if [ -z \"\$ino\" ]; then echo no-socket; exit 0; fi; " +
                "if ls -l /proc/[0-9]*/fd/* 2>/dev/null | grep -q \"socket:\\[\$ino\\]\"; then echo connected; " +
                "else echo not-connected; fi'",
            30_000,
        ).output
        return out.contains("connected") && !out.contains("not-connected")
    }

    /**
     * A compositor running inside the container, by its own process list.
     *
     * This exists because the socket-holder check is not dependable in every
     * network namespace: the guest's socket belongs to the namespace it was made
     * in, so /proc/net/unix inside the container does not always list it. A
     * session process that is up is a second, independent answer, and the two
     * together are what "a guest is connected" means here.
     */
    suspend fun desktopProcessRunning(name: String): Boolean {
        val out = Shell.su(
            "${BIN} --name='$name' run 'ps -A -o args 2>/dev/null || ps -ef 2>/dev/null'",
            25_000,
        ).output
        val names = listOf(
            "phoc", "phosh", "gnome-shell", "startplasma", "plasmashell", "xfce4-session",
            "sway", "labwc", "cage", "weston", "Xwayland", "dbus-run-session", "ztmetro",
        )
        return out.lines().any { line -> names.any { n -> line.contains(n, ignoreCase = true) } }
    }

    /**
     * The one answer the screens use: is a desktop live in this container?
     * Socket present, and either a process holds it or a session process is up.
     * Null when zygone's daemon is not running, which is "not known", not "no".
     */
    /**
     * Everything the live screens need, in one root shell: what Droidspaces says
     * is running, what zygone says about its daemon, and for each running
     * container whether a guest is live.
     *
     * One su spawn instead of 2 + 3 per running container. Entering a container
     * through droidspaces is the expensive part of a tick, and the three probes
     * for a guest are one script inside one entry rather than three entries.
     */
    data class Live(
        val show: Show?,
        val zygoneRunning: Boolean,
        /** Connected: something in the container holds zygone's socket open. */
        val guests: Map<String, Boolean?>,
        /** A desktop process is up in the container, connected or not. */
        val sessions: Map<String, Boolean> = emptyMap(),
    )

    suspend fun live(): Live {
        val out = Shell.su(
            "ZY_BIN=${Zy.BIN}; $BIN --json show 2>/dev/null; echo; echo __ZYGONE__; \"\$ZY_BIN\" status 2>/dev/null",
            30_000,
        ).output
        val parts = out.split("__ZYGONE__")
        val show = runCatching { parseShow(parts.getOrNull(0).orEmpty()) }.getOrNull()
        val zygoneText = parts.getOrNull(1).orEmpty()
        val zygoneRunning = zygoneText.contains("running") && !zygoneText.contains("not running")

        // One entry per running container, and inside it one script that answers
        // all three questions in words rather than exit codes.
        val guests = mutableMapOf<String, Boolean?>()
        val sessions = mutableMapOf<String, Boolean>()
        show?.running.orEmpty().forEach { c ->
            val answer = Shell.su("$BIN --name='${c.name}' run '$GUEST_PROBE'", 30_000).output
            val socket = answer.contains("socket=yes")
            val session = answer.contains("session=yes")
            // Connected means the socket is there and a session process is up in the
            // container. That is the one signal the container can actually answer:
            // the holder check is gone, because a socket inode inside the container's
            // network namespace never matches the host's table.
            val connected = socket && session
            guests[c.name] = if (zygoneRunning) connected else false
            sessions[c.name] = session
        }
        return Live(show, zygoneRunning, guests, sessions)
    }

    /**
     * The guest probe, as one script inside one container entry.
     *
     * socket=yes when the bind carried zygone's socket in; session=yes when a
     * session process is in the container's own process list.
     *
     * There used to be a third answer, holder=yes, read from /proc/net/unix. It is
     * gone: the container runs in its own network namespace, so the socket's inode
     * there is not the inode the host's table lists, and the check answered "no" in
     * every dump whether a desktop was running or not. A signal that is always the
     * same answer is noise, and it made a wrong-desktop launch look like a socket
     * problem. zygone's own answer is the honest one for "is a desktop shown".
     */
    private val GUEST_PROBE = "s=\$(test -S /run/zygone/wayland-0 && echo yes || echo no); " +
        "p=no; if (ps -A -o comm= 2>/dev/null || ps -ef 2>/dev/null) | grep -Eq \"^(phoc|phosh|gnome-shell|plasmashell|kwin_wayland|xfce4-session|sway|labwc|cage|weston|Xwayland|ztmetro)\"; then p=yes; fi; " +
        "echo \"socket=\$s session=\$p\""

    /**
     * Whether systemd is the init in this container.
     *
     * A unit file in an image says nothing on its own: it can be shipped without
     * being enabled, and an image whose init is not systemd cannot start it at all.
     * Asked, not assumed, before anything waits on a unit.
     */
    suspend fun systemdIsInit(name: String): Boolean =
        Shell.su("$BIN --name='$name' run 'test -d /run/systemd/system && echo yes || echo no'", 20_000)
            .output.contains("yes")

    /**
     * Whether the unit is enabled, compared exactly.
     *
     * "contains" is what made this wrong once already: "disabled" contains
     * "enabled", and "inactive" contains "active", so a substring test answers yes
     * for both. The exit code is checked too, because a unit that does not exist
     * exits non-zero with nothing on stdout.
     */
    suspend fun unitEnabled(name: String, unit: String): Boolean {
        val r = Shell.su("$BIN --name='$name' run 'systemctl is-enabled $unit 2>/dev/null'", 20_000)
        val answer = r.output.trim().lineSequence().firstOrNull()?.trim().orEmpty()
        return r.ok && (answer == "enabled" || answer == "enabled-runtime")
    }

    /** Whether the unit is active, compared exactly against "active". */
    suspend fun unitActive(name: String, unit: String): Boolean {
        val r = Shell.su("$BIN --name='$name' run 'systemctl is-active $unit 2>/dev/null'", 20_000)
        return r.ok && r.output.trim() == "active"
    }

    /** The unit's state as its own words, for the journal. */
    suspend fun unitState(name: String, unit: String): String =
        Shell.su("$BIN --name='$name' run 'systemctl is-enabled $unit 2>&1; systemctl is-active $unit 2>&1; echo rc=\$?'", 20_000)
            .output.trim().replace("\n", " / ")

    /**
     * The command a unit runs, as the unit file writes it.
     *
     * Read so a container's own desktop unit is never started for a desktop it does
     * not run: a leftover zygone-plasma.service whose startplasma-wayland is gone
     * fails every fifteen seconds and feeds nothing but its own restart.
     */
    suspend fun unitExec(name: String, unit: String): String =
        Shell.su(
            "$BIN --name='$name' run 'systemctl show -p ExecStart --value $unit 2>/dev/null; " +
                "grep -h \"^ExecStart\" /etc/systemd/system/$unit 2>/dev/null'",
            25_000,
        ).output.trim()

    /** What the unit itself says, and what it logged: the evidence a failed unit owes. */
    suspend fun unitStatus(name: String, unit: String): String =
        Shell.su("$BIN --name='$name' run 'systemctl status $unit --no-pager -l 2>&1 | head -n 30'", 30_000).output

    suspend fun unitJournal(name: String, unit: String): String =
        Shell.su("$BIN --name='$name' run 'journalctl -u $unit -n 40 --no-pager 2>&1'", 30_000).output

    /**
     * Starts the container's own desktop unit, and enables it when it was shipped
     * disabled. `enable --now` is the one call that covers both.
     */
    suspend fun startUnit(name: String, unit: String, enable: Boolean): ShellResult =
        Shell.su(
            "$BIN --name='$name' run 'systemctl ${if (enable) "enable --now" else "start"} $unit 2>&1'",
            90_000,
        )

    /**
     * Stops a unit that belongs to another desktop.
     *
     * `stop`, never `disable`: the unit is the container owner's, and stopping it is
     * what keeps a stale zygone-plasma.service from holding the socket this launch
     * is about to use. It stays enabled, so the card says so and the way to stop it
     * coming back is one command the user can run himself.
     */
    suspend fun stopUnit(name: String, unit: String): ShellResult =
        Shell.su("$BIN --name='$name' run 'systemctl stop $unit 2>&1'", 60_000)

    /**
     * The guest flag for one container, from the same script live() runs, so the
     * two can never answer differently.
     */
    suspend fun guestLive(name: String, daemonRunning: Boolean): Boolean? {
        if (!daemonRunning) return false
        val answer = Shell.su("$BIN --name='$name' run '$GUEST_PROBE'", 30_000).output
        if (answer.isBlank()) return null
        // The socket is there and a session process is up. See live(): the holder
        // check was dropped because it cannot see across the container's network
        // namespace and answered "no" in every dump.
        return answer.contains("socket=yes") && answer.contains("session=yes")
    }

    /** Whether a desktop process is up in there, connected to zygone or not. */
    suspend fun sessionRunning(name: String): Boolean {
        val answer = Shell.su("$BIN --name='$name' run '$GUEST_PROBE'", 30_000).output
        return answer.contains("session=yes")
    }

    suspend fun desktopSocketAnswers(name: String): Boolean =
        Shell.su("$BIN --name='$name' run test -S /run/zygone/wayland-0", 20_000).ok
}
