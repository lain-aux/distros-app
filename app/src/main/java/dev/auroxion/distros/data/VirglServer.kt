package dev.auroxion.distros.data

import android.content.Context
import java.io.File

/**
 * The VirGL server, shipped inside the app.
 *
 * Droidspaces starts this server from Termux when a container has "Configure VirGL
 * 3D Acceleration" on, and bridges the socket it listens on into the container.
 * This app carries the same server so Termux is not a prerequisite:
 *
 *   - the binary is virglrenderer's own `virgl_test_server` (Termux's
 *     virglrenderer-bin 1.3.0, arm64), shipped as libvirglserver.so so Android
 *     extracts it into the app's native library directory, where a file may be
 *     executed (a file in the app's data directory may not);
 *   - it links `libvirglrenderer.so` by name with RUNPATH `$ORIGIN`, so that
 *     library is shipped beside it and found there;
 *   - the socket path Droidspaces bridges from is a compile-time constant of its
 *     own, `/.old_root/data/data/com.termux/files/usr/tmp/.virgl_test`
 *     (src/android/socket.c and src/include/android/android.h), and the server's
 *     own compiled-in default is that same path. So the directory is created here,
 *     by the app, as root, with no Termux present.
 *
 * Everything the screens show comes from one read: [State.phase]. There is no
 * second variable that can disagree with it, which is what made one card say
 * "running" and "stopped" in the same breath.
 */
object VirglServer {

    /** Where Droidspaces looks for the socket, on the host. */
    const val SOCKET_DIR = "/data/data/com.termux/files/usr/tmp"
    const val SOCKET = "$SOCKET_DIR/.virgl_test"
    /** The fallback the app binds when the Termux path cannot take a socket. */
    const val FALLBACK = "/data/local/tmp/distros-virgl/.virgl_test"

    private const val LIB = "libvirglserver.so"
    private const val LOG = "/data/local/tmp/distros-virgl.log"
    private const val FALLBACK_LOG = "/data/local/tmp/distros-virgl-fallback.log"
    // The bracket keeps the pattern from matching the shell command that carries
    // it, which is the classic way a pgrep finds itself.
    private const val MATCH = "libvirglserver[.]so"
    private const val TERMUX_MATCH = "virgl_test_server_android"

    /** The one value the card is rendered from. */
    enum class Phase { Missing, NotRunning, Starting, Listening, NoSocket, Failed }

    data class State(
        val phase: Phase = Phase.NotRunning,
        val pid: String = "",
        val ours: Boolean = false,
        val termux: Boolean = false,
        val socket: Boolean = false,
        /** Where the socket the app made is, when it had to move it. */
        val socketAt: String = SOCKET,
        val log: String = "",
    ) {
        val running: Boolean get() = phase == Phase.Listening || phase == Phase.NoSocket
        val canStart: Boolean get() = phase == Phase.NotRunning || phase == Phase.NoSocket || phase == Phase.Failed
        val canStop: Boolean get() = phase == Phase.Listening || phase == Phase.NoSocket

        val line: String
            get() = when (phase) {
                Phase.Missing -> "Not in this install: $LIB is missing from the app's library directory"
                Phase.NotRunning -> "Not running. It starts by itself when a launch needs it"
                Phase.Starting -> "Starting…"
                Phase.Listening ->
                    if (socketAt == SOCKET) "Listening on $SOCKET${if (pid.isNotBlank()) " (pid $pid)" else ""}"
                    else "Listening on $socketAt, linked to the path Droidspaces reads"
                Phase.NoSocket -> when {
                    termux -> "Termux's VirGL server is running (pid $pid) but has no socket at $SOCKET"
                    ours -> "The app's own VirGL server is running (pid ${pid.ifBlank { "unknown" }}) but has no socket at $SOCKET"
                    else -> "Something holds $SOCKET (pid ${pid.ifBlank { "unknown" }}) but the socket file is not there"
                }
                Phase.Failed -> "It did not come up"
            }

        /** The second line, when the phase has something more to say. */
        val detail: String
            get() = when (phase) {
                Phase.Missing -> "The app ships it as a native library; a build without the arm64 library cannot run it."
                Phase.NotRunning -> "Droidspaces reads $SOCKET when it starts a container, so the app starts this first."
                Phase.Starting -> ""
                Phase.Listening -> "Droidspaces bridges it into the container at /tmp/.virgl_test when the container starts."
                Phase.NoSocket -> "Its own output is below. A server with no socket leaves the desktop on software rendering, so the next launch replaces it."
                Phase.Failed -> "Its own output is below."
            }
    }

    /** The last failure this app saw, so a read after a failed start still says
     * Failed rather than pretending nothing happened. */
    @Volatile
    private var lastFailure: String? = null
    @Volatile
    private var lastLog: String = ""

    fun binaryPath(context: Context): String =
        File(context.applicationInfo.nativeLibraryDir, LIB).absolutePath

    /**
     * Puts the bundled server where Droidspaces looks for it.
     *
     * Droidspaces does not only want a socket: it checks the Termux binary path
     * itself first and prints "VirGL: server binary not found at
     * /data/data/com.termux/files/usr/bin/virgl_test_server_android - skipping
     * start", then checks the socket and skips the bridge. A symlink from that path
     * to the app's own library satisfies the first check, and the server keeps its
     * compiled-in socket path, so the second one follows.
     *
     * A real Termux binary already there is left alone: it is not this app's to
     * replace. Returns null when the path is in place, or what went wrong.
     */
    /**
     * Whether the real Termux package is installed, and nothing more.
     *
     * This used to put a symlink to the app's own copy at the Termux path, which made
     * the app report the server as "in place" for a phone that has no VirGL server at
     * all: the bundled binary is not the Termux package, and Droidspaces could not use
     * the link anyway. A missing package is now reported as missing, with the command
     * that installs it.
     */
    suspend fun termuxState(): String? {
        val link = "/data/data/com.termux/files/usr/bin/virgl_test_server_android"
        val r = Shell.su(
            "if [ -L '$link' ]; then echo __SYMLINK__; " +
                "elif [ -x '$link' ]; then echo __REAL__; else echo __ABSENT__; fi",
            20_000,
        ).output
        return when {
            r.contains("__REAL__") -> null
            r.contains("__SYMLINK__") ->
                "Only a link to the app's own copy is at $link, not Termux's package. " +
                    "The app's own server is what a launch uses, so this is not needed."
            else ->
                "Termux's VirGL package is not installed. The app carries its own server, so a launch does not need it; " +
                    "this line is only here so the Termux path is known to be empty."
        }
    }

    /** One root shell for the whole answer. */
    suspend fun state(context: Context): State {
        val bin = binaryPath(context)
        // The socket is the truth, and the process is whoever holds it. A name match
        // is not evidence: pgrep -f 'virgl_test_server_android' matches any shell whose
        // command line carries that string, including the probe's own, which is how a
        // stopped server was reported as running.
        val script = "if [ -x '$bin' ]; then echo __BIN__yes; else echo __BIN__no; fi; " +
            "if [ -S '$SOCKET' ]; then echo __SOCK__yes; else echo __SOCK__no; fi; " +
            "if [ -L '$SOCKET' ]; then echo __LINK__\$(readlink '$SOCKET'); fi; " +
            "if [ -S '$FALLBACK' ]; then echo __FB__yes; fi; " +
            "u=\$(grep -F ' $SOCKET' /proc/net/unix 2>/dev/null | awk '{print \$7}' | head -n 1); " +
            "if [ -n \"\$u\" ]; then echo __UINODE__\$u; " +
            "for d in /proc/[0-9]*; do if ls -l \$d/fd 2>/dev/null | grep -q \"socket:\\[\$u\\]\"; then " +
            "echo __UPID__\${d#/proc/}; echo __UEXE__\$(readlink \$d/exe 2>/dev/null); break; fi; done; fi"
        val r = Shell.su(script, 20_000)
        var present = false
        var ours = ""
        var termux = ""
        var socket = false
        var link = ""
        var termuxExe = ""
        var fallback = false
        var listener = ""
        var listenerExe = ""
        r.output.lines().forEach { raw ->
            val line = raw.trim()
            when {
                line.startsWith("__BIN__") -> present = line.removePrefix("__BIN__").startsWith("yes")
                line.startsWith("__SOCK__") -> socket = line.removePrefix("__SOCK__").startsWith("yes")
                line.startsWith("__LINK__") -> link = line.removePrefix("__LINK__")
                line.startsWith("__UINODE__") -> listener = line.removePrefix("__UINODE__")
                line.startsWith("__UPID__") -> termux = line.removePrefix("__UPID__")
                line.startsWith("__UEXE__") -> listenerExe = line.removePrefix("__UEXE__")
                line.startsWith("__FB__") -> fallback = true
            }
        }
        // The path our server is started from is the Termux one (a link to our own
        // library), so the process name matches both patterns. The executable it
        // really is decides which it is.
        val ourLib = binaryPath(context)
        // The listener's own executable says whose it is; with no listener there is
        // nothing running, whatever a process name might suggest. A server left over
        // from an earlier install has a deleted path as its executable, and it is
        // still ours: matching only the current install's path called that one
        // Termux's, so the app left it alone and started nothing.
        val listenerIsOurs = listenerExe.contains("libvirglserver.so")
        val listenerIsTermux = !listenerIsOurs && listenerExe.contains("virgl_test_server_android")
        ours = if (listener.isNotBlank() && listenerIsOurs) termux else ""
        val running = listener.isNotBlank()
        val phase = when {
            !present -> Phase.Missing
            socket && running -> Phase.Listening
            running -> Phase.NoSocket
            lastFailure != null -> Phase.Failed
            else -> Phase.NotRunning
        }
        return State(
            phase = phase,
            pid = ours.ifBlank { termux },
            ours = ours.isNotBlank() || listenerIsOurs,
            termux = listenerIsTermux,
            socket = socket,
            socketAt = when {
                socket && link.isNotBlank() -> link
                socket -> SOCKET
                fallback -> FALLBACK
                else -> SOCKET
            },
            log = when {
                phase == Phase.Failed || phase == Phase.NoSocket -> lastLog.ifBlank { logTail() }
                else -> ""
            },
        )
    }

    /** What the server itself printed, without the probe's own markers. */
    private fun serverLines(out: String): String =
        out.substringAfter("__LOG__", "")
            .lines()
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.startsWith("__") }
            .joinToString("\n")
            .trim()

    /**
     * The server's own words, and nothing else. The two logs are read together and
     * separated here rather than by a marker in the output: a marker that reaches a
     * screen is a bug, and it did reach one.
     */
    private suspend fun logTail(): String {
        val out = Shell.su(
            "echo __A__; tail -n 20 $LOG 2>/dev/null; echo __B__; tail -n 12 $FALLBACK_LOG 2>/dev/null",
            15_000,
        ).output
        val first = out.substringAfter("__A__", "").substringBefore("__B__").trim()
        val second = out.substringAfter("__B__", "").trim()
        return listOf(first, second).filter { it.isNotBlank() }
            .joinToString("\n")
            .lines().filterNot { it.contains("__") }.joinToString("\n").trim()
    }

    /**
     * Starts the server if nothing is serving, and waits a bounded time for the
     * socket Droidspaces will look for. Two attempts, because there are two things
     * that can stop a bind: the server refusing the path, and the Termux directory
     * refusing the socket. The second attempt binds somewhere root certainly can,
     * and links the path Droidspaces reads to it.
     *
     * The answer is always a [State]: the same value the card renders, so nothing
     * can say "running" in one line and "stopped" in the next.
     */
    suspend fun ensureRunning(context: Context, waitMs: Int = 8_000): State {
        val now = state(context)
        if (now.phase == Phase.Listening) return now
        if (now.termux) {
            // Only a server we did not start is left alone; one of ours that did not
            // bind goes on to the fallback below instead of stopping here.
            lastFailure = "Termux's VirGL server is running but its socket is not at $SOCKET"
            return now.copy(phase = Phase.NoSocket, log = now.log.ifBlank { logTail() })
        }
        if (now.phase == Phase.Missing) return now

        // A server that is running but holds no socket file is worse than none: it
        // keeps the kernel's record of the path, so the next bind sees an address
        // that is already taken and no desktop can ever connect. That is what a
        // server left behind by an earlier install of this app looks like. It is
        // replaced, not reused.
        if (now.phase == Phase.NoSocket && !now.termux) {
            Shell.su(
                "pkill -f '$MATCH' 2>/dev/null; i=0; while pgrep -f '$MATCH' >/dev/null 2>&1 && [ \$i -lt 25 ]; do sleep 0.2; i=\$((i+1)); done; " +
                    "rm -f '$SOCKET'",
                20_000,
            )
            Journal.record(
                "VirGL server: replaced a server that was running without a socket",
                0,
                now.line + " · its pid was stopped and $SOCKET cleared before starting a fresh one",
            )
        }

        // Start it the way Droidspaces would, from the path Droidspaces starts it
        // from, when the link is in place: one program, one path, one process.
        val link = "/data/data/com.termux/files/usr/bin/virgl_test_server_android"
        val linked = Shell.su("test -x '$link' && echo yes || echo no", 15_000).output.contains("yes")
        val bin = if (linked) link else binaryPath(context)
        val libDir = File(binaryPath(context)).parent ?: ""
        val tries = (waitMs / 200).coerceAtLeast(1)

        // First attempt: the socket path is stated on the command line rather than left
        // to the binary's compiled-in default, and TMPDIR is set to the same directory,
        // because both decide where the socket lands.
        val first = Shell.su(
            "mkdir -p '$SOCKET_DIR' && chmod 0777 '$SOCKET_DIR' && rm -f '$SOCKET' && " +
                "cd '$libDir' && export TMPDIR='$SOCKET_DIR' HOME='$SOCKET_DIR' LD_LIBRARY_PATH='$libDir' && " +
                ": > $LOG && " +
                // setsid where the phone has it: the server has to outlive the shell
                // that starts it, and nohup alone leaves it in the su session's
                // process group.
                "( if command -v setsid >/dev/null 2>&1; then setsid '$bin' --socket-path '$SOCKET' </dev/null >$LOG 2>&1 & " +
                "else nohup '$bin' --socket-path '$SOCKET' </dev/null >$LOG 2>&1 & fi; echo \$! > /data/local/tmp/distros-virgl.pid ) ; " +
                "i=0; while [ ! -S '$SOCKET' ] && [ \$i -lt $tries ]; do sleep 0.2; i=\$((i+1)); done; " +
                "echo __PID__\$(cat /data/local/tmp/distros-virgl.pid 2>/dev/null); " +
                "if [ -S '$SOCKET' ]; then echo __SOCK__yes; else echo __SOCK__no; fi; " +
                "p=\$(cat /data/local/tmp/distros-virgl.pid 2>/dev/null); " +
                "if [ -n \"\$p\" ] && kill -0 \"\$p\" 2>/dev/null; then echo __ALIVE__yes; else echo __ALIVE__no; fi; " +
                "echo __LOG__; head -n 20 $LOG 2>/dev/null",
            waitMs.toLong() + 20_000,
        )
        if (first.output.contains("__SOCK__yes")) {
            lastFailure = null
            lastLog = ""
            Journal.record("VirGL server listening on $SOCKET", 0, serverLines(first.output))
            return state(context)
        }
        val firstWords = serverLines(first.output)
        val firstAlive = first.output.contains("__ALIVE__yes")
        Journal.record(
            "VirGL server did not listen on its first try",
            1,
            (if (firstAlive) "the process is still alive" else "the process had already exited") +
                (if (firstWords.isBlank()) "; it printed nothing" else ": " + firstWords.take(400)),
        )

        // Second attempt: bind where root certainly can, then link the path
        // Droidspaces stats. A symlink is followed by stat and by bind-mount, so the
        // bridge lands on the real socket.
        val fallbackDir = FALLBACK.substringBeforeLast('/')
        val second = Shell.su(
            "mkdir -p '$fallbackDir' && chmod 0777 '$fallbackDir' && rm -f '$FALLBACK' && " +
                "cd '$libDir' && : > $FALLBACK_LOG && " +
                "LD_LIBRARY_PATH='$libDir' nohup '$bin' --socket-path '$FALLBACK' </dev/null >$FALLBACK_LOG 2>&1 & " +
                "i=0; while [ ! -S '$FALLBACK' ] && [ \$i -lt $tries ]; do sleep 0.2; i=\$((i+1)); done; " +
                "if [ -S '$FALLBACK' ]; then mkdir -p '$SOCKET_DIR' && ln -sfn '$FALLBACK' '$SOCKET' && " +
                "if [ -S '$SOCKET' ]; then echo __LINKED__yes; else echo __LINKED__no; fi; " +
                "else echo __LINKED__no; fi; " +
                "echo __LOG__; head -n 20 $FALLBACK_LOG 2>/dev/null",
            waitMs.toLong() + 20_000,
        )
        if (second.output.contains("__LINKED__yes")) {
            lastFailure = null
            lastLog = ""
            Journal.record(
                "VirGL server listening on $FALLBACK, linked from $SOCKET",
                0,
                "the Termux directory would not take a socket; the path Droidspaces reads is a link to it",
            )
            return state(context)
        }

        // Nothing came up. Keep both logs: the second attempt's output is the one
        // that says why the fallback failed, the first says why the primary did.
        lastLog = (
            "first attempt, no flags:\n" + first.output.lines().filterNot { it.startsWith("__") }.joinToString("\n").trim() +
                "\n\nsecond attempt, --socket-path $FALLBACK:\n" +
                second.output.lines().filterNot { it.startsWith("__") }.joinToString("\n").trim()
            ).trim()
        val failure = lastLog.ifBlank { "the server printed nothing" }
        lastFailure = failure
        Journal.record("VirGL server did not open a socket", 1, failure.take(500))
        return state(context).copy(phase = Phase.Failed, log = lastLog)
    }

    /**
     * Puts the socket inside the container at /tmp/.virgl_test, which is what
     * Droidspaces' own bridge would have done.
     *
     * Droidspaces looks for the host socket at `/.old_root/data/data/com.termux/files/
     * usr/tmp/.virgl_test` after pivot_root and skips the bridge when that check
     * fails, which it does on this phone even while the host socket is listening. So
     * the app does the same mount itself, from inside the container, and measures
     * each step: a plain existence check on the old root, the socket under it, the
     * bind, and the socket at the path a client uses.
     *
     * The script is written into the container and run by name. It used to be one
     * quoted string, and nested quotes turned it into "Failed to execute command: No
     * such file or directory" in his journal.
     */
    suspend fun bridgeInto(name: String): String {
        val script = """
#!/bin/sh
host="/.old_root$SOCKET"
gl=no
for f in /usr/lib/libEGL.so* /usr/lib/*/libEGL.so* /usr/lib/libgallium*.so*; do
  [ -e "${'$'}f" ] && gl=yes
done
dri=${'$'}(ls /usr/lib/dri 2>/dev/null | head -n 4 | tr '\n' ' ')
echo "GL=${'$'}gl DRI=${'$'}dri"
if [ -S /tmp/.virgl_test ]; then echo "RESULT=already_in_container"; exit 0; fi
if [ ! -e /.old_root ]; then
  echo "RESULT=no_old_root"
  echo "old_root_missing"
  exit 0
fi
if [ ! -S "${'$'}host" ]; then
  echo "RESULT=host_socket_not_visible_under_old_root"
  echo "old_root=$(ls -ld /.old_root 2>/dev/null | awk '{print ${'$'}1, ${'$'}3, ${'$'}4}')"
  echo "data_dir=$(ls -ld /.old_root/data/data 2>/dev/null | awk '{print ${'$'}1, ${'$'}3}')"
  exit 0
fi
[ -e /tmp/.virgl_test ] || : > /tmp/.virgl_test
if mount --bind "${'$'}host" /tmp/.virgl_test 2>/tmp/.virgl-mount.err; then
  if [ -S /tmp/.virgl_test ]; then echo "RESULT=mounted"; else echo "RESULT=mounted_but_not_a_socket"; fi
else
  echo "RESULT=mount_failed"
  echo "err=$(cat /tmp/.virgl-mount.err 2>/dev/null)"
fi
"""
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray())
        val path = "/tmp/.distros-virgl-bridge.sh"
        Shell.su("${Ds.BIN} --name='$name' run 'echo $encoded | base64 -d > $path; chmod 700 $path'", 40_000)
        val out = Shell.su("${Ds.BIN} --name='$name' run 'sh $path'", 60_000).output.trim()
        val line = when {
            out.contains("RESULT=mounted") -> "the socket is mounted at /tmp/.virgl_test inside the container; Droidspaces' own bridge had skipped it"
            out.contains("RESULT=already_in_container") -> "the socket was already at /tmp/.virgl_test inside the container"
            out.contains("RESULT=no_old_root") -> "the container has no /.old_root, so Droidspaces' own check can never find the host socket"
            out.contains("RESULT=host_socket_not_visible_under_old_root") ->
                "the host socket is not visible under /.old_root from inside the container, so it could not be mounted"
            out.contains("RESULT=mount_failed") -> "the bind of the host socket into the container failed"
            out.contains("RESULT=mounted_but_not_a_socket") -> "the bind succeeded but /tmp/.virgl_test is not a socket"
            out.isBlank() -> "the container did not answer"
            else -> out.take(300)
        }
        // Whether the container has a GL to speak virpipe at all. Informational: an
        // image without one draws with pixman, which is a fact about the image, not a
        // failure of this launch.
        val glLine = out.lines().firstOrNull { it.startsWith("GL=") }.orEmpty()
        if (glLine.isNotBlank()) {
            val hasGl = glLine.contains("GL=yes")
            Journal.record(
                "GL in '$name' for VirGL",
                0,
                if (hasGl) "the container has a GL stack (" + glLine.removePrefix("GL=yes ").trim() + "), so virpipe has something to talk to"
                else "this image has no GL stack (no libEGL, no gallium), so the desktop draws with pixman whatever the socket does",
            )
        }
        Journal.record(
            "VirGL socket in '$name'",
            if (out.contains("RESULT=mounted") || out.contains("RESULT=already_in_container")) 0 else 1,
            line + (if (out.contains("RESULT=mounted") || out.contains("RESULT=already_in_container")) ""
            else " · " + out.lines().filterNot { it.startsWith("RESULT=") }.joinToString(" ").trim()),
        )
        return line
    }

    /** One shell, for the refresh path: stops the app's server if it is up. The
     * pattern only matches this app's own binary, so a Termux-started server is
     * never touched. */
    suspend fun stopIfRunning(): Boolean {
        val r = Shell.su(
            "if pgrep -f '$MATCH' >/dev/null 2>&1; then pkill -f '$MATCH' 2>/dev/null; echo stopped; else echo none; fi",
            15_000,
        )
        val stopped = r.output.contains("stopped")
        if (stopped) Journal.record("VirGL server stopped: nothing was running any more", 0, "no container was up")
        return stopped
    }

    /** Stops the server this app started, and clears the link it made. */
    suspend fun stop(context: Context): State {
        val before = state(context)
        if (before.termux && !before.ours) return before
        Shell.su(
            "pkill -f '$MATCH' 2>/dev/null; i=0; while pgrep -f '$MATCH' >/dev/null 2>&1 && [ \$i -lt 25 ]; do sleep 0.2; i=\$((i+1)); done; " +
                "if [ -L '$SOCKET' ]; then rm -f '$SOCKET'; fi; " +
                "if [ -S '$FALLBACK' ]; then rm -f '$FALLBACK'; fi",
            20_000,
        )
        lastFailure = null
        lastLog = ""
        val after = state(context)
        Journal.record("VirGL server stopped", 0, after.line)
        return after
    }
}
