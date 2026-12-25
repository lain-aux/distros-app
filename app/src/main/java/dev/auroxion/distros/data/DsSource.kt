package dev.auroxion.distros.data

import android.content.Context
import java.io.File

/**
 * Which Droidspaces binary this app speaks to, and proof of which one answered.
 *
 * Two sources:
 *
 *   Preinstalled  the copy already on the phone, /data/local/Droidspaces/bin/droidspaces,
 *                 which is what the Droidspaces app installed and updates.
 *   Bundled       the copy shipped in this app (arm64, v7.6.0), placed at a path
 *                 under /data/local that he can see and change.
 *
 * Why the switch has to be explicit: droidspacesd is a singleton. Every command
 * the CLI runs is relayed to it over the abstract unix socket "droidspaces"
 * (src/daemon/client.c, ds_client_run) and executed there, in its own SELinux
 * domain; the protocol carries no version negotiation. So two binaries must never
 * be in play at once: one daemon, serving the selected binary, and commands only
 * from that one. Switching therefore stops the serving daemon and starts one from
 * the selected binary, and the state says which path is serving rather than which
 * mode is selected.
 */
object DsSource {

    enum class Mode(val id: String, val label: String) {
        Installed("installed", "Preinstalled"),
        Bundled("bundled", "Bundled"),
    }

    /** The Droidspaces app's own install path. */
    const val INSTALLED_BIN = "/data/local/Droidspaces/bin/droidspaces"
    /** Where the bundled copy goes by default; he can change it. */
    const val DEFAULT_DIR = "/data/local/Distros/droidspaces"
    private const val PIDFILE = "/data/local/Droidspaces/droidspacesd.pid"

    fun of(id: String?): Mode = Mode.entries.firstOrNull { it.id == id } ?: Mode.Installed

    fun pathFor(mode: Mode, dir: String): String = when (mode) {
        Mode.Installed -> INSTALLED_BIN
        Mode.Bundled -> (dir.ifBlank { DEFAULT_DIR }).trimEnd('/') + "/droidspaces"
    }

    /** One answer for the screen: what is selected, what exists, what is serving. */
    data class State(
        val mode: Mode = Mode.Installed,
        val dir: String = DEFAULT_DIR,
        val path: String = INSTALLED_BIN,
        val exists: Boolean = false,
        val version: String = "",
        val servingPid: String = "",
        val servingPath: String = "",
        val servingVersion: String = "",
        /** The daemon is serving a different binary than the one selected. */
        val mixed: Boolean = false,
        val daemonServing: Boolean = false,
        /** The daemon's SELinux context: droidspacesd is what makes NAT work. */
        val servingContext: String = "",
    ) {
        val line: String
            get() = when {
                !exists -> "${mode.label}: ${path} is not there"
                !daemonServing -> "${mode.label}: ${path} (${version}). No daemon is serving"
                mixed -> "Mixed: ${mode.label} is selected, but ${servingPath.ifBlank { "another binary" }} is serving"
                else -> "${mode.label}: ${path} (${version}) is serving"
            }
    }

    /** `droidspaces version` on a binary, first line that names a version. */
    suspend fun version(bin: String): String {
        val out = Shell.su("test -x '$bin' && '$bin' version 2>&1 | head -n 3", 20_000).output
        return out.lines().map { it.trim() }.firstOrNull { it.contains("v", ignoreCase = true) && it.any(Char::isDigit) }
            ?: out.lines().firstOrNull { it.isNotBlank() }.orEmpty()
    }

    private suspend fun servingPid(): String =
        Shell.su(
            "p=\$(cat '$PIDFILE' 2>/dev/null); if [ -n \"\$p\" ] && kill -0 \"\$p\" 2>/dev/null; then echo \$p; " +
                "else ps -A -o pid,args 2>/dev/null | grep '[d]roidspaces daemon' | awk '{print \$1}' | head -n 1; fi",
            20_000,
        ).output.trim()

    suspend fun state(context: Context, mode: Mode, dir: String): State {
        val path = pathFor(mode, dir)
        val exists = Shell.su("test -x '$path' && echo yes || echo no", 15_000).output.contains("yes")
        val version = if (exists) version(path) else ""
        val pid = servingPid()
        val servingPath = if (pid.isNotBlank()) {
            Shell.su("readlink /proc/$pid/exe 2>/dev/null", 15_000).output.trim()
        } else ""
        val servingVersion = if (servingPath.isNotBlank()) version(servingPath) else ""
        // The domain is what decides whether a container gets its own network
        // namespace, so it is read rather than assumed.
        val servingContext = if (pid.isNotBlank()) {
            Shell.su("cat /proc/$pid/attr/current 2>/dev/null", 15_000).output.trim()
        } else ""
        return State(
            mode = mode,
            dir = dir,
            path = path,
            exists = exists,
            version = version,
            servingPid = pid,
            servingPath = servingPath,
            servingVersion = servingVersion,
            mixed = servingPath.isNotBlank() && servingPath != path,
            daemonServing = pid.isNotBlank(),
            servingContext = servingContext,
        )
    }

    /**
     * Puts the bundled binary at [dir], executable, and reads its version back from
     * the binary itself. Returns null on success, or what went wrong.
     */
    suspend fun installBundled(context: Context, dir: String): String? {
        val from = File(context.applicationInfo.nativeLibraryDir, "libdroidspaces.so").absolutePath
        val to = pathFor(Mode.Bundled, dir)
        if (!File(from).exists()) return "The bundled binary is missing from this install ($from)"
        val r = Shell.su(
            "mkdir -p '${to.substringBeforeLast('/')}' && cp -f '$from' '$to' && chmod 755 '$to' && " +
                "if [ -x '$to' ]; then echo __OK__; fi",
            40_000,
        )
        if (!r.output.contains("__OK__")) return "The bundled binary was not written to $to: ${r.output.take(160)}"
        val said = version(to)
        Journal.record("bundled Droidspaces placed", 0, "$to — $said")
        return if (said.isBlank()) "The bundled binary was written to $to but printed no version" else null
    }

    /**
     * Stops the serving daemon and starts one from [path]. Containers keep running:
     * the daemon is the command server, not the container. Returns null on success.
     */
    suspend fun restartDaemon(path: String): String? {
        val pid = servingPid()
        if (pid.isNotBlank()) {
            Shell.su("kill '$pid' 2>/dev/null; i=0; while kill -0 '$pid' 2>/dev/null && [ \$i -lt 30 ]; do sleep 0.2; i=\$((i+1)); done; true", 20_000)
        }
        if (servingPid().isNotBlank()) return "The old daemon (pid $pid) did not stop"
        Shell.su("nohup '$path' daemon >/dev/null 2>&1 & echo launched", 20_000)
        var waited = 0
        while (waited < 60 && servingPid().isBlank()) {
            kotlinx.coroutines.delay(200)
            waited++
        }
        val newPid = servingPid()
        if (newPid.isBlank()) return "$path did not start a daemon"
        val exe = Shell.su("readlink /proc/$newPid/exe 2>/dev/null", 15_000).output.trim()
        val ctx = Shell.su("cat /proc/$newPid/attr/current 2>/dev/null", 15_000).output.trim()
        Journal.record(
            "droidspaces daemon restarted",
            if (exe == path) 0 else 1,
            "pid $newPid, exe $exe, context $ctx, asked for $path",
        )
        return if (exe == path) null else "A daemon is serving from $exe, not $path"
    }

    /**
     * The guard every container action goes through: one binary, one daemon, and
     * the daemon serving the selected binary. A mixed state is fixed by an explicit
     * restart, never by guessing; if the restart fails, the action is refused.
     */
    suspend fun ensureServing(context: Context, mode: Mode, dir: String): String? {
        val now = state(context, mode, dir)
        if (!now.exists) return "${now.path} is not there, so no container can be started or stopped with it"
        if (now.daemonServing && !now.mixed) {
            Ds.configure(now.path)
            return null
        }
        val error = restartDaemon(now.path)
        Ds.configure(now.path)
        return error
    }
}
