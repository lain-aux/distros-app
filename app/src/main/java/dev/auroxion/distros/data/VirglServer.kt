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
 *   - the binary is virglrenderer's own `virgl_test_server`, built here from
 *     virglrenderer 1.3.0 with the NDK against Android's own EGL and GLES, and
 *     shipped as libvirglserver.so so Android extracts it into the app's native
 *     library directory, where a file may be executed (a file in the app's data
 *     directory may not). It is not Termux's build: that one carries
 *     /data/data/com.termux/files/usr/lib in its own dlopen paths, so it dies on
 *     a phone without Termux;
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

    /**
     * The socket lives in a directory the app owns, and nothing else.
     *
     * It used to live under /data/data/com.termux/files/usr/tmp, where Droidspaces'
     * own bridge looked for it. That path is another app's private data, this app
     * depends on nothing outside itself, and the container cannot reach it anyway (it
     * has no /.old_root). The app binds this directory into the container itself.
     */
    const val SHARED_HOST_DIR = "/data/local/tmp/distros-virgl"
    const val SHARED_GUEST_DIR = "/var/lib/distros-virgl"
    val SHARED_BIND: String get() = "$SHARED_HOST_DIR:$SHARED_GUEST_DIR"
    const val SOCKET_DIR = SHARED_HOST_DIR
    const val SOCKET = "$SHARED_HOST_DIR/.virgl_test"

    private const val LIB = "libvirglserver.so"
    private const val LOG = "/data/local/tmp/distros-virgl.log"
    private const val FALLBACK_LOG = "/data/local/tmp/distros-virgl-fallback.log"
    // The bracket keeps the pattern from matching the shell command that carries
    // it, which is the classic way a pgrep finds itself.
    /**
     * The server's flags, in one place.
     *
     * "--multi-clients" alone: upstream's default shape, a forked child per client,
     * so the compositor and every GL client get their own process, renderer and EGL
     * context.
     *
     * This is the second attempt at it. On 1 Jan the same shape bound its socket and
     * then accepted nothing (the app's connect was refused, the desktop user's connect
     * was refused with errno 111), so the app moved to "--no-fork --multi-clients",
     * which did serve clients. What that shape cannot do is survive a bad client: one
     * process serves every connection in a single thread, and his 2 Jan dump has the
     * devkit's own vtest connection reset by the server ("lost connection to rendering
     * server on 8 read -1 104" - that 8 is the byte count of a vtest header, not a
     * descriptor) with no probe running. A forked child per client is the one shape
     * where a client's stream cannot disturb another's.
     *
     * Since 1 Jan the socket mode (0777), the staging of the libraries and the
     * container-side connect all changed, which is why it is retried now. If it binds
     * and refuses again, the journal says where: "app-side connect to the VirGL
     * socket was refused" carries the server's own log and whether the process was
     * alive, and "VirGL server did not listen on its first try" carries the rest.
     */
    private const val SERVER_FLAGS = "--multi-clients"
    private const val MATCH = "libvirglserver[.]so"
    private const val TERMUX_MATCH = "virgl_test_server_android"

    /** The one value the card is rendered from. */
    enum class Phase { Missing, NotRunning, Starting, Listening, NoSocket, Failed }

    data class State(
        val phase: Phase = Phase.NotRunning,
        val pid: String = "",
        val exe: String = "",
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
            "if [ -S '$SOCKET' ]; then echo __FB__yes; fi; " +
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
            exe = listenerExe,
            ours = ours.isNotBlank() || listenerIsOurs,
            termux = listenerIsTermux,
            socket = socket,
            socketAt = when {
                socket && link.isNotBlank() -> link
                else -> SOCKET
            },
            log = when {
                phase == Phase.Failed || phase == Phase.NoSocket -> lastLog.ifBlank { logTail() }
                else -> ""
            },
        )
    }

    /**
     * What the server is doing right now, in one line: how many clients it serves
     * and how many of them have a GL context on the phone's GPU.
     *
     * Read from /proc, not from the server's log. The log is block-buffered when it
     * is redirected to a file, so counting its lines answered "nothing happened" all
     * day while six clients were connected.
     *
     * Two shapes, and the count has to be right in both. With --multi-clients the
     * server forks a child per client, so a child is a client and a child holding
     * /dev/mali0 is a client drawing on the Mali. This app runs it with --no-fork,
     * where there are no children at all: counting children there answered "0
     * client(s)" for ever, whatever was connected. In that shape the server holds
     * every accepted socket itself, so a connected unix socket in its fd table is a
     * client, and /dev/mali0 in the same table is a context open in the server.
     *
     * What this cannot say, and must not be printed as if it did: how many clients
     * are drawing. Under --no-fork one process serves every connection, a connection
     * outlives the client that made it, and a Mali context belongs to the server
     * rather than to a connection. His 22:49 dump has the server reporting "0 with a
     * Mali context" while a GL client in the same container read "virgl (Mali-G57)":
     * the count is of connections and of an fd, and the client's own renderer string
     * is the measurement of what draws.
     */
    suspend fun clients(): String {
        val script = """
sp=${'$'}(pgrep -f '$MATCH' | head -n 1)
if [ -z "${'$'}sp" ]; then echo "no server is running"; exit 0; fi
# The server and any process it forked for a client. With --multi-clients a child
# is a client; with --no-fork there are no children and the server itself holds
# every accepted socket, which is the case this app runs.
tree="${'$'}sp"
for d in /proc/[0-9]*; do
  p=${'$'}{d#/proc/}
  [ "${'$'}p" = "${'$'}sp" ] && continue
  pp=${'$'}(awk '/^PPid:/{print ${'$'}2}' "${'$'}d/status" 2>/dev/null)
  [ "${'$'}pp" = "${'$'}sp" ] && tree="${'$'}tree ${'$'}p"
done
kids=0
mali=0
socks=""
for p in ${'$'}tree; do
  if [ "${'$'}p" != "${'$'}sp" ]; then
    kids=${'$'}((kids+1))
    if ls -l "${'$'}/proc/${'$'}p/fd" 2>/dev/null | grep -q 'mali0'; then mali=${'$'}((mali+1)); fi
  else
    if ls -l "${'$'}/proc/${'$'}p/fd" 2>/dev/null | grep -q 'mali0'; then mali=${'$'}((mali+1)); fi
  fi
  socks="${'$'}socks ${'$'}(ls -l "/proc/${'$'}p/fd" 2>/dev/null | sed -n 's/.*socket:\[\([0-9]*\)\].*/\1/p')"
done
# A connected unix socket is a client the server is serving right now; the
# listening socket is not. /proc/net/unix: field 6 is the state, 7 the inode.
connected=0
for i in ${'$'}socks; do
  st=${'$'}(awk -v i="${'$'}i" '${'$'}7 == i {print ${'$'}6; exit}' /proc/net/unix 2>/dev/null)
  [ "${'$'}st" = "03" ] && connected=${'$'}((connected+1))
done
echo "${'$'}connected connection(s) open in the server"
if [ "${'$'}kids" -eq 0 ]; then
  echo "(one server process, --no-fork: a connection is not a context. This count says how many sockets the server holds; what draws is the GL client's own renderer string)"
fi
"""
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray())
        val out = runCatching {
            Shell.su(
                "echo $encoded | base64 -d > /data/local/tmp/distros-virgl-status.sh && " +
                    "sh /data/local/tmp/distros-virgl-status.sh 2>&1",
                25_000,
            ).output
        }.getOrDefault("")
        return out.lines().map { it.trim() }.filter { it.isNotBlank() }.joinToString(" · ")
    }

    /**
     * Whether the socket actually accepts a connection, asked by connecting.
     *
     * A socket file is not a listener: a server that bound and then died leaves the
     * file behind, and every client that connects to it gets ECONNREFUSED while an
     * existence check reports a healthy server. This is the only question the
     * desktop actually asks, so it is asked the same way.
     */
    private fun acceptsConnection(path: String, timeoutMs: Int = 2_000): Boolean {
        val sock = android.net.LocalSocket()
        return try {
            sock.connect(
                android.net.LocalSocketAddress(path, android.net.LocalSocketAddress.Namespace.FILESYSTEM),
                timeoutMs,
            )
            true
        } catch (t: Throwable) {
            false
        } finally {
            runCatching { sock.close() }
        }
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
    /**
     * Which libraries the server resolves, read on every VirGL launch rather than only
     * when the server is started. An EGL name that resolves to nothing is the failure
     * that killed the server on its first client, so it has to be visible on the launch
     * that matters, including the ones where the server was already listening.
     */
    suspend fun libraryReport(context: Context): String {
        val bin = binaryPath(context)
        val out = Shell.su(
            "d='$SOCKET_DIR/egl'; ls -l \"\$d\" 2>&1 | awk '{print \$9, \$10, \$11}' | tr '\\n' ' '; " +
                "echo __LDD__; ldd '$bin' 2>&1 | tr '\\n' ' ' | cut -c1-300",
            15_000,
        ).output
        val parts = out.split("__LDD__")
        val names = parts.getOrNull(0)?.trim().orEmpty()
        val ldd = parts.getOrNull(1)?.trim().orEmpty()
        return (if (names.isBlank()) "no EGL names in $SOCKET_DIR/egl" else "EGL names: $names") +
            (if (ldd.isBlank()) "" else " · ldd: $ldd")
    }

    /**
     * What the server itself has written, read after a client has been and gone.
     * Its stderr is unbuffered, so anything it said about a client is in the file
     * while the process is still running; stdout is block-buffered into the same file
     * and may show nothing yet.
     */
    suspend fun logTail(lines: Int = 20): String = Shell.su("tail -n $lines $LOG 2>/dev/null", 10_000)
        .output.lines().filterNot { it.startsWith("__") }.joinToString("\n").trim()

    suspend fun ensureRunning(context: Context, waitMs: Int = 8_000): State {
        var now = state(context)
        // A server still running from an earlier install of this app is not this
        // build: its binary and its environment are the old ones, so a launch would
        // test yesterday's server and report it as today's. It is replaced.
        // Compared with the path this app starts the server from, which is the staged
        // copy, not the app's library directory: the server is always run from
        // $SHARED_HOST_DIR so its libraries resolve, so comparing with the library
        // path matched every healthy server and replaced it on every launch.
        if (now.phase == Phase.Listening && now.ours && now.exe.isNotBlank() &&
            now.exe != "$SHARED_HOST_DIR/$LIB"
        ) {
            Shell.su(
                "pkill -f '$MATCH' 2>/dev/null; i=0; while pgrep -f '$MATCH' >/dev/null 2>&1 && [ \$i -lt 25 ]; do sleep 0.2; i=\$((i+1)); done; " +
                    "rm -f '$SOCKET'",
                20_000,
            )
            Journal.record(
                "VirGL server: replaced the server of an earlier install",
                0,
                "it was running " + now.exe + ", this build runs " + binaryPath(context) +
                    "; it was stopped and $SOCKET cleared before starting a fresh one",
            )
            now = state(context)
        }
        if (now.phase == Phase.Listening) return now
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

        // One program, one path, one process: the binary this app ships, staged
        // together with the two libraries it needs.
        //
        // The server is a file in the app's native library directory, and that
        // directory is not a place a root shell's child may resolve libraries from:
        // Android's linker only honours a search path the process's namespace
        // permits, and /data/app is not one of them. The server's own $ORIGIN
        // RUNPATH is enough for libvirglrenderer.so, which sits beside it, but
        // RUNPATH is not inherited: libvirglrenderer's own NEEDED libepoxy.so had
        // nowhere to look, and the exec died with
        //   CANNOT LINK EXECUTABLE "linker64": library "libepoxy.so" not found
        // before the server ever ran. So all three are copied into this app's own
        // directory under /data/local/tmp, which the namespace does permit, and the
        // server is started from there.
        val nativeDir = File(context.applicationInfo.nativeLibraryDir).absolutePath
        val bin = "$SHARED_HOST_DIR/$LIB"
        val libDir = SHARED_HOST_DIR
        val tries = (waitMs / 200).coerceAtLeast(1)
        val staged = Shell.su(
            "mkdir -p '$SHARED_HOST_DIR' && chmod 0755 '$SHARED_HOST_DIR' && " +
                "for f in $LIB libvirglrenderer.so libepoxy.so; do " +
                "cp -f '$nativeDir'/\$f '$SHARED_HOST_DIR'/\$f && chmod 0755 '$SHARED_HOST_DIR'/\$f || echo __MISSING__\$f; done; " +
                "echo __EPOXY__\$(sha256sum '$SHARED_HOST_DIR'/libepoxy.so 2>/dev/null | cut -d' ' -f1); " +
                "echo __STAGED__\$(ls '$SHARED_HOST_DIR' | tr '\n' ' ')",
            40_000,
        ).output
        val missing = staged.lines().firstOrNull { it.contains("__MISSING__") }?.substringAfter("__MISSING__")?.trim()
        if (missing != null) {
            Journal.record(
                "VirGL server libraries",
                1,
                "$missing could not be staged into $SHARED_HOST_DIR, so the server would fail to link",
            )
            return state(context).copy(
                phase = Phase.Failed,
                log = "$missing is missing from this install, so the server cannot start.",
            )
        }
        Journal.record(
            "VirGL server libraries",
            0,
            "staged into $SHARED_HOST_DIR and loaded from there: $LIB, libvirglrenderer.so, " +
                "libepoxy.so (sha256 " +
                (staged.lines().firstOrNull { it.contains("__EPOXY__") }
                    ?.substringAfter("__EPOXY__")?.trim().orEmpty().ifBlank { "unreadable" }) +
                "). The app's native library directory is not a path a root shell's child may " +
                "resolve from, which is why they are copied here first.",
        )

        // The socket path is stated on the command line rather than left to the
        // binary's compiled-in default, and TMPDIR is set to the same directory,
        // because both decide where the socket lands. The directory is the app's own:
        // it is the one the app binds into the container.
        // The shell that starts the server, waits for its socket and opens the socket
        // to every user. One string, used by the first start and by the one restart
        // below, so a restart cannot start a server with a different environment.
        val envAndStart =
                // Android's own libEGL and libGLESv2, under the names epoxy asks for.
                // libvirglrenderer.so has no NEEDED libEGL: it dlopens libEGL.so.1 and
                // libGLESv2.so.2, and Android calls them libEGL.so and libGLESv2.so, so
                // a name-only search finds nothing. The symlinks live in the app's own
                // directory, which is on the path below, and point at the system
                // libraries the vendor driver backs: the phone's own driver is what
                // virgl should expose, so it is tried before any second GL stack.
                "EGLDIR='$SOCKET_DIR/egl'; mkdir -p \"\$EGLDIR\"; " +
                "ln -sfn /system/lib64/libEGL.so \"\$EGLDIR/libEGL.so.1\"; " +
                "ln -sfn /system/lib64/libGLESv2.so \"\$EGLDIR/libGLESv2.so.2\"; " +
                "ln -sfn /system/lib64/libGLESv1_CM.so \"\$EGLDIR/libGLESv1_CM.so.1\"; " +
                // The vtest server's GLES mode, and it has to be the environment:
                // upstream reads VTEST_USE_GLES and overwrites its own --use-gles flag
                // with it, so the flag alone does nothing. Without it the server asks
                // EGL for EGL_OPENGL_API and an EGL_OPENGL_BIT config, which Android's
                // driver cannot give; with it, it asks for OpenGL ES 2 and gets the
                // configs the phone actually has.
                "export VTEST_USE_GLES=1 " +
                "TMPDIR='$SOCKET_DIR' HOME='$SOCKET_DIR' " +
                "LD_LIBRARY_PATH='$libDir':\"\$EGLDIR\":/system/lib64:/vendor/lib64:/vendor/lib64/egl && " +
                ": > $LOG && " +
                // setsid where the phone has it: the server has to outlive the shell
                // that starts it, and nohup alone leaves it in the su session's
                // process group.
                //
                // SERVER_FLAGS is "--multi-clients": a forked child per client, so the
                // compositor and every GL client render in their own processes. A child
                // that dies cannot reset another client's stream, which is what the
                // single-process shape did to the devkit. The children are counted from
                // /proc, so nothing here depends on the log being unbuffered.
                // No stdbuf. It was here to unbuffer the log, and it is a glibc
                // coreutils trick: it sets LD_PRELOAD to libstdbuf.so and re-execs, and
                // bionic has no such library. A launch that wrapped the server in it
                // produced a completely empty log and a server that never accepted,
                // while the same binary started by hand without it answered a handshake
                // and served six clients. The client and context counts are read from
                // /proc, so nothing here needs the log to be unbuffered.
                "( if command -v setsid >/dev/null 2>&1; then setsid '$bin' $SERVER_FLAGS --socket-path '$SOCKET' </dev/null >$LOG 2>&1 & " +
                "else nohup '$bin' $SERVER_FLAGS --socket-path '$SOCKET' </dev/null >$LOG 2>&1 & fi; echo \$! > /data/local/tmp/distros-virgl.pid ) ; " +
                "i=0; while [ ! -S '$SOCKET' ] && [ \$i -lt $tries ]; do sleep 0.2; i=\$((i+1)); done; " +
                "echo __PID__\$(cat /data/local/tmp/distros-virgl.pid 2>/dev/null); " +
                "if [ -S '$SOCKET' ]; then echo __SOCK__yes; else echo __SOCK__no; fi; " +
                // The socket file itself, not only the directory: connecting to a unix
                // socket needs write permission on the socket, and the server creates
                // it with its own umask (0755), which the container's desktop user
                // does not have. A client that cannot connect fails much later, in
                // mesa, with an error that never names the permission.
                //
                // Do not remove this as cosmetic. Measured on the phone: without it the
                // socket comes up 0755 root:root and the desktop's own account cannot
                // connect at all, so the compositor dies at GL init while the server
                // looks healthy. It is checked after the start below, not assumed.
                "if [ -S '$SOCKET' ]; then if chmod 0777 '$SOCKET' 2>$SOCKET_DIR/.chmod.err; then " +
                "echo __SOCKMODE__\$(stat -c %a '$SOCKET' 2>/dev/null); " +
                "else echo __CHMODFAIL__\$(cat $SOCKET_DIR/.chmod.err 2>/dev/null); fi; fi; " +
                "p=\$(cat /data/local/tmp/distros-virgl.pid 2>/dev/null); " +
                "if [ -n \"\$p\" ] && kill -0 \"\$p\" 2>/dev/null; then echo __ALIVE__yes; else echo __ALIVE__no; fi; " +
                "echo __EGLSYMS__\$(ls -l \"\$EGLDIR\" 2>&1 | awk '{print \$9, \$10, \$11}' | tr '\\n' ' '); " +
                "echo __LDD__\$(ldd '$bin' 2>&1 | tr '\\n' ' ' | cut -c1-300); " +
                "echo __LOG__; head -n 20 $LOG 2>/dev/null"
        val first = Shell.su(
            "mkdir -p '$SHARED_HOST_DIR' && chmod 0777 '$SHARED_HOST_DIR' && rm -f '$SOCKET' && " +
                "cd '$libDir' && " + envAndStart,
            waitMs.toLong() + 20_000,
        )
        if (first.output.contains("__SOCK__yes")) {
            lastFailure = null
            lastLog = ""
            Journal.record("VirGL server listening on $SOCKET", 0, serverLines(first.output))
            val mode = first.output.lines().firstOrNull { it.startsWith("__SOCKMODE__") }
                ?.removePrefix("__SOCKMODE__")?.trim().orEmpty()
            val refused = first.output.lines().firstOrNull { it.startsWith("__CHMODFAIL__") }
                ?.removePrefix("__CHMODFAIL__")?.trim().orEmpty()
            // Which libraries the server actually got, never inferred again: the names
            // epoxy resolves for EGL, and what the linker says about the binary.
            val eglSyms = first.output.lines().firstOrNull { it.startsWith("__EGLSYMS__") }
                ?.removePrefix("__EGLSYMS__")?.trim().orEmpty()
            val ldd = first.output.lines().firstOrNull { it.startsWith("__LDD__") }
                ?.removePrefix("__LDD__")?.trim().orEmpty()
            Journal.record(
                "VirGL server libraries",
                if (eglSyms.isBlank()) 1 else 0,
                (if (eglSyms.isBlank()) "the EGL names were not read" else "EGL names: $eglSyms") +
                    (if (ldd.isBlank()) "" else " · ldd: $ldd"),
            )
            Journal.record(
                "VirGL socket opened for every user",
                if (refused.isNotEmpty()) 1 else 0,
                when {
                    refused.isNotEmpty() ->
                        "chmod 0777 on $SOCKET was refused ($refused), so a client that is not root cannot connect"
                    mode.isNotEmpty() -> "$SOCKET is mode $mode, so any user in the container can connect"
                    else -> "$SOCKET was chmod 0777; its mode was not read back"
                },
            )
            // A file is not a listener, so a connection is asked - but the answer here
            // is advisory only, and it never kills the server.
            //
            // This connect comes from the app's own uid to a socket created by root in
            // /data/local/tmp. SELinux can refuse exactly that, and a refusal would look
            // identical to a dead server; killing a healthy server on that evidence is
            // how a working launch turned into a CPU one. The authority is the client
            // that matters, the desktop's own user inside the container
            // (LaunchService.virglConnectAs), and that one decides VirGL or CPU.
            if (!acceptsConnection(SOCKET)) {
                // Exactly where acceptance fails, when it does: the shape, whether the
                // process is still alive, and what the server itself printed.
                Journal.record(
                    "app-side connect to the VirGL socket was refused",
                    1,
                    "$SOCKET exists and the server process is there, but a connect from this app's own uid was " +
                        "refused. Advisory only: the server is left alone, and the desktop's own client inside the " +
                        "container decides whether this launch is VirGL or CPU. If the desktop's client connects, " +
                        "this was the app's label, not the server. · shape: $SERVER_FLAGS · process alive: " +
                        (first.output.contains("__ALIVE__yes")) + " · it printed: " +
                        serverLines(first.output).ifBlank { "(nothing)" }.take(600),
                )
            } else {
                Journal.record("app-side connect to the VirGL socket", 0, "a connect to $SOCKET succeeded")
            }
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

        // One directory, one attempt: the app's own. Nothing came up, so its own
        // output is the whole answer.
        lastLog = first.output.lines().filterNot { it.startsWith("__") }.joinToString("\n").trim()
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
shared="$SHARED_GUEST_DIR/.virgl_test"
gl=no
for f in /usr/lib/libEGL.so* /usr/lib/*/libEGL.so* /usr/lib/libgallium*.so*; do
  [ -e "${'$'}f" ] && gl=yes
done
dri=${'$'}(ls /usr/lib/dri 2>/dev/null | head -n 4 | tr '\n' ' ')
echo "GL=${'$'}gl DRI=${'$'}dri"
if [ -S /tmp/.virgl_test ]; then echo "RESULT=already_in_container"; exit 0; fi
if [ ! -S "${'$'}shared" ]; then
  echo "RESULT=no_socket_in_shared_dir"
  echo "shared=$(ls -ld $SHARED_GUEST_DIR 2>/dev/null | awk '{print ${'$'}1, ${'$'}3}')"
  exit 0
fi
rm -f /tmp/.virgl_test
if mount --bind "${'$'}shared" /tmp/.virgl_test 2>/tmp/.virgl-mount.err && [ -S /tmp/.virgl_test ]; then
  echo "RESULT=mounted"
  exit 0
fi
# A bind can be refused; a symlink is enough for a client opening the path.
ln -sfn "${'$'}shared" /tmp/.virgl_test
if [ -S /tmp/.virgl_test ]; then echo "RESULT=linked"; else echo "RESULT=failed"; echo "err=$(cat /tmp/.virgl-mount.err 2>/dev/null)"; fi
"""
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray())
        val path = "/tmp/.distros-virgl-bridge.sh"
        Shell.su("${Ds.BIN} --name='$name' run 'echo $encoded | base64 -d > $path; chmod 700 $path'", 40_000)
        val out = Shell.su("${Ds.BIN} --name='$name' run 'sh $path'", 60_000).output.trim()
        val ok = out.contains("RESULT=mounted") || out.contains("RESULT=linked") || out.contains("RESULT=already_in_container")
        val line = when {
            out.contains("RESULT=mounted") -> "the socket is at /tmp/.virgl_test inside the container, bound from $SHARED_HOST_DIR"
            out.contains("RESULT=linked") -> "the socket is at /tmp/.virgl_test inside the container, linked to $SHARED_HOST_DIR (a bind was refused)"
            out.contains("RESULT=already_in_container") -> "the socket was already at /tmp/.virgl_test inside the container"
            out.contains("RESULT=no_socket_in_shared_dir") ->
                "$SHARED_HOST_DIR is bound in but has no socket in it, so the server is not listening there"
            out.contains("RESULT=failed") -> "the socket could not be placed at /tmp/.virgl_test inside the container"
            out.isBlank() -> "the container did not answer"
            else -> out.take(300)
        }
        val glLine = out.lines().firstOrNull { it.startsWith("GL=") }.orEmpty()
        if (glLine.isNotBlank()) {
            Journal.record(
                "GL in '$name' for VirGL",
                0,
                if (glLine.contains("GL=yes")) "the container has a GL stack (" + glLine.removePrefix("GL=yes").trim() + "), so virpipe has something to talk to"
                else "this image has no GL stack (no libEGL, no gallium), so the desktop draws with pixman whatever the socket does",
            )
        }
        Journal.record(
            "VirGL socket in '$name'",
            if (ok) 0 else 1,
            line + (if (ok) "" else " · " + out.lines().filterNot { it.startsWith("RESULT=") }.joinToString(" ").trim()),
        )
        return line
    }

    /**
     * Whether a GL context can actually be made in the container, and mesa's own words
     * when it cannot.
     *
     * wlroots does not say why it fell back to pixman, so this asks directly: is the
     * DRI module that carries virgl/virpipe on this distro present, and does an EGL
     * probe binary open a display and make a context. When no probe binary is
     * installed, that is said rather than guessed at.
     */
    /** The last probe's answer: null when it has not run, false when no context. */
    @Volatile
    var lastProbeOk: Boolean? = null
        private set

    suspend fun glProbe(name: String): String {
        val script = """
#!/bin/sh
mod=no
for f in /usr/lib/dri/virtio_gpu_dri.so /usr/lib/dri/virgl_dri.so /usr/lib/dri/virtio-gpu_dri.so; do
  [ -e "${'$'}f" ] && mod="yes:${'$'}f"
done
echo "DRI_MODULE=${'$'}mod"
export GALLIUM_DRIVER=virpipe MESA_LOADER_DRIVER_OVERRIDE=virpipe EGL_LOG_LEVEL=debug LIBGL_DEBUG=verbose
export EGL_PLATFORM=surfaceless
if command -v python3 >/dev/null 2>&1; then
  echo "PROBE=python3"
  cat > /tmp/.distros-egl.py <<'PYEOF'
import ctypes, os, sys
def say(m):
    print(m)
try:
    egl = ctypes.CDLL("libEGL.so.1")
except OSError as e:
    say("dlopen libEGL failed: %s" % e); sys.exit(0)
EGLint = ctypes.c_int
egl.eglGetDisplay.restype = ctypes.c_void_p
egl.eglGetDisplay.argtypes = [ctypes.c_void_p]
egl.eglInitialize.argtypes = [ctypes.c_void_p, ctypes.POINTER(EGLint), ctypes.POINTER(EGLint)]
egl.eglQueryString.restype = ctypes.c_char_p
egl.eglQueryString.argtypes = [ctypes.c_void_p, EGLint]
egl.eglChooseConfig.argtypes = [ctypes.c_void_p, ctypes.POINTER(EGLint), ctypes.POINTER(ctypes.c_void_p), EGLint, ctypes.POINTER(EGLint)]
egl.eglCreateContext.restype = ctypes.c_void_p
egl.eglCreateContext.argtypes = [ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p, ctypes.POINTER(EGLint)]
egl.eglMakeCurrent.argtypes = [ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p]
egl.eglGetError.restype = EGLint
dpy = egl.eglGetDisplay(ctypes.c_void_p(0))
say("eglGetDisplay=%s" % ("ok" if dpy else "NULL"))
if not dpy:
    say("eglGetError=0x%x" % egl.eglGetError()); sys.exit(0)
maj = EGLint(); mnr = EGLint()
if not egl.eglInitialize(ctypes.c_void_p(dpy), ctypes.byref(maj), ctypes.byref(mnr)):
    say("eglInitialize failed, eglGetError=0x%x" % egl.eglGetError()); sys.exit(0)
say("eglInitialize ok %d.%d" % (maj.value, mnr.value))
for name, q in (("vendor", 0x3053), ("version", 0x3054), ("apis", 0x3055)):
    v = egl.eglQueryString(ctypes.c_void_p(dpy), q)
    say("egl%s=%s" % (name, v.decode() if v else "(null)"))
cfgattr = (EGLint * 5)(0x3040, 0x0004, 0x3033, 0x0001, 0x3038)
cfg = ctypes.c_void_p(); n = EGLint()
if not egl.eglChooseConfig(ctypes.c_void_p(dpy), cfgattr, ctypes.byref(cfg), 1, ctypes.byref(n)):
    say("eglChooseConfig failed, eglGetError=0x%x" % egl.eglGetError()); sys.exit(0)
say("eglChooseConfig ok n=%d" % n.value)
ctxattr = (EGLint * 3)(0x3098, 2, 0x3038)
ctx = egl.eglCreateContext(ctypes.c_void_p(dpy), cfg, ctypes.c_void_p(0), ctxattr)
say("eglCreateContext=%s" % ("ok" if ctx else "NULL"))
if not ctx:
    say("eglGetError=0x%x" % egl.eglGetError()); sys.exit(0)
if egl.eglMakeCurrent(ctypes.c_void_p(dpy), ctypes.c_void_p(0), ctypes.c_void_p(0), ctypes.c_void_p(ctx)):
    say("eglMakeCurrent ok (surfaceless)")
else:
    say("eglMakeCurrent failed, eglGetError=0x%x" % egl.eglGetError())
# The strings the driver itself reports. A context that was created is not an
# answer: llvmpipe and virpipe both make one. GL_RENDERER is the answer.
try:
    gles = ctypes.CDLL("libGLESv2.so.2")
    gles.glGetString.restype = ctypes.c_char_p
    gles.glGetString.argtypes = [ctypes.c_uint]
    for label, q in (("glvendor", 0x1F00), ("glrenderer", 0x1F01), ("glversion", 0x1F02)):
        v = gles.glGetString(q)
        say("%s=%s" % (label, v.decode("utf-8", "replace") if v else "(null)"))
except OSError as e:
    say("glstrings=unavailable: %s" % e)
PYEOF
  python3 /tmp/.distros-egl.py 2>&1 | head -n 40
elif command -v cc >/dev/null 2>&1 || command -v gcc >/dev/null 2>&1; then
  echo "PROBE=cc"
  cat > /tmp/.distros-egl.c <<'CEOF'
#include <stdio.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES2/gl2.h>
int main(void) {
    EGLDisplay d = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (d == EGL_NO_DISPLAY) { printf("eglGetDisplay=NULL err=0x%x\n", eglGetError()); return 0; }
    EGLint maj, min;
    if (!eglInitialize(d, &maj, &min)) { printf("eglInitialize failed err=0x%x\n", eglGetError()); return 0; }
    printf("eglInitialize ok %d.%d\nvendor=%s\nversion=%s\n", maj, min, eglQueryString(d, EGL_VENDOR), eglQueryString(d, EGL_VERSION));
    EGLint cfgattr[] = { EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT, EGL_NONE };
    EGLConfig cfg; EGLint n;
    if (!eglChooseConfig(d, cfgattr, &cfg, 1, &n)) { printf("eglChooseConfig failed err=0x%x\n", eglGetError()); return 0; }
    printf("eglChooseConfig ok n=%d\n", n);
    EGLint ctxattr[] = { EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE };
    EGLContext c = eglCreateContext(d, cfg, EGL_NO_CONTEXT, ctxattr);
    printf("eglCreateContext=%s\n", c == EGL_NO_CONTEXT ? "NULL" : "ok");
    if (c == EGL_NO_CONTEXT) { printf("err=0x%x\n", eglGetError()); return 0; }
    if (eglMakeCurrent(d, EGL_NO_SURFACE, EGL_NO_SURFACE, c)) printf("eglMakeCurrent ok (surfaceless)\n");
    else printf("eglMakeCurrent failed err=0x%x\n", eglGetError());
    printf("glvendor=%s\nglrenderer=%s\nglversion=%s\n",
           glGetString(GL_VENDOR), glGetString(GL_RENDERER), glGetString(GL_VERSION));
    return 0;
}
CEOF
  (cc -o /tmp/.distros-egl /tmp/.distros-egl.c -lEGL -lGLESv2 2>/tmp/.distros-egl-build.err || \
   gcc -o /tmp/.distros-egl /tmp/.distros-egl.c -lEGL -lGLESv2 2>>/tmp/.distros-egl-build.err) && /tmp/.distros-egl 2>&1 | head -n 40 || \
   { echo "build failed:"; head -n 5 /tmp/.distros-egl-build.err; }
elif command -v eglinfo >/dev/null 2>&1; then
  echo "PROBE=eglinfo"
  eglinfo -B 2>&1 | head -n 30
elif command -v es2_info >/dev/null 2>&1; then
  echo "PROBE=es2_info"
  es2_info 2>&1 | head -n 30
else
  echo "PROBE=none"
fi
"""
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray())
        val path = "/tmp/.distros-gl-probe.sh"
        Shell.su("${Ds.BIN} --name='$name' run 'echo $encoded | base64 -d > $path; chmod 700 $path'", 40_000)
        val out = Shell.su("${Ds.BIN} --name='$name' run 'sh $path'", 120_000).output.trim()
        val module = out.lines().firstOrNull { it.startsWith("DRI_MODULE=") }?.removePrefix("DRI_MODULE=") ?: "no"
        val probe = out.lines().firstOrNull { it.startsWith("PROBE=") }?.removePrefix("PROBE=") ?: "none"
        val body = out.lines().filterNot { it.startsWith("DRI_MODULE=") || it.startsWith("PROBE=") }
            .joinToString("\n").trim()
        val contextOk = out.contains("eglMakeCurrent ok") || out.contains("eglCreateContext=ok")
        // What the driver called itself. A context existing says nothing about which
        // driver made it: llvmpipe and virpipe both create one, and the server's log
        // is the other half of the answer (no "client context created" line means the
        // context never reached the server at all).
        val renderer = out.lines().firstOrNull { it.startsWith("glrenderer=") }
            ?.removePrefix("glrenderer=")?.trim()?.takeIf { it.isNotBlank() && it != "(null)" }
        val vendor = out.lines().firstOrNull { it.startsWith("glvendor=") }
            ?.removePrefix("glvendor=")?.trim()?.takeIf { it.isNotBlank() && it != "(null)" }
        val strings = when {
            renderer != null -> " · GL_RENDERER \"$renderer\"" + (if (vendor != null) ", GL_VENDOR \"$vendor\"" else "")
            contextOk -> " · the driver did not report GL_RENDERER, so which driver made that context is not established"
            else -> ""
        }
        val line = when {
            contextOk -> "a GLES2 context was created in the container with virpipe (probe $probe, DRI module $module)" + strings
            probe == "none" ->
                "the container has no way to test EGL (no python3, no compiler, no eglinfo/es2_info); DRI module $module"
            module == "no" ->
                "the container has no DRI module for virgl, so virpipe cannot work there; probe $probe"
            else -> "the container has the DRI module ($module) but no GLES2 context could be made (probe $probe)" + strings
        }
        lastProbeOk = contextOk
        Journal.record(
            "GL context in '$name'",
            if (contextOk) 0 else 1,
            line + (if (body.isBlank()) "" else "\n" + body.take(1200)),
        )
        // The measurement the card quotes. Taken here, before the desktop starts, and
        // not again afterwards: this server runs --no-fork, one client at a time, and a
        // second GL client connecting while the desktop is drawing is not something to
        // risk on a running session (his 22:49 log lost the desktop's rendering
        // connection in the same second an eglinfo probe ran as the desktop user).
        if (renderer != null) {
            DesktopLauncher.lastRendererSaid[name] =
                "GL_RENDERER \"$renderer\"" + (if (vendor != null) ", GL_VENDOR \"$vendor\"" else "") +
                    " (surfaceless, with this launch's environment, before the desktop started)"
        }
        // The other half of the same question, asked straight after the probe: what
        // the server is serving. A context that is on the phone's GPU has a client at
        // the server; a context that is llvmpipe has none, and the server's log then
        // has no "client context created" line either.
        val served = runCatching { clients() }.getOrNull()
        if (!served.isNullOrBlank()) {
            Journal.record(
                "virgl clients after the GL probe in '$name'",
                if (served.contains(" 0 with") || served.contains("0 client")) 1 else 0,
                served + (if (contextOk && renderer == null) " · the probe made a context; see GL_RENDERER above" else ""),
            )
        }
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
                "if [ -S '$SOCKET' ]; then rm -f '$SOCKET'; fi",
            20_000,
        )
        lastFailure = null
        lastLog = ""
        val after = state(context)
        Journal.record("VirGL server stopped", 0, after.line)
        return after
    }
}
