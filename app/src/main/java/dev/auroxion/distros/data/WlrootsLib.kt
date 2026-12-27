package dev.auroxion.distros.data

import android.content.Context

/**
 * The wlroots this app carries: upstream 0.20.3 plus one mode of its own, an output
 * path through shared memory.
 *
 * The case is a phone. Its GPU is /dev/mali0, not a DRM render node, and the frames
 * come from a VirGL server over a socket, so the client driver has no native handles
 * and its EGL display advertises no EGL_EXT_image_dma_buf_import. wlroots' GLES2
 * renderer refuses to be created without that extension, because its render targets
 * are dma-bufs. With WLR_RENDERER_SHM=1 it is created anyway, offers shared-memory
 * buffers, and reads each finished frame back into the buffer's mapping.
 *
 * Setting it up is this app's job, not his:
 *
 *  1. a copy goes into a directory of this app's own, /usr/local/lib/distros-wlroots,
 *     which reaches the desktop through LD_LIBRARY_PATH. That copy is what makes the
 *     library work in a container that has no wlroots of its own at all;
 *  2. the library the container's own package manager installed is replaced by that
 *     same build, so a compositor that looks for it on the default path finds ours
 *     without any environment at all. The original is copied once to
 *     `<path>.distros-orig` before it is replaced, and that path is journaled, so it
 *     can be put back by hand. A second launch finds our build already in place and
 *     writes nothing: no stacked backups, no rewrite.
 */
object WlrootsLib {
    /** Where the copy lives inside the container. This app's own directory. */
    const val DIR = "/usr/local/lib/distros-wlroots"

    /** The file the desktop's loader picks up from [DIR]. */
    const val FILE = "$DIR/libwlroots-0.20.so"

    /** The copy in this app's assets. */
    const val ASSET = "wlroots/libwlroots-0.20.so"

    /** The one build this app ships: release v0.20.3-distros-3, aarch64 glibc. */
    const val SHA256 = "0fdc107f7fe0cd9d6a66b29e3e72c8ba812cdcd040389e0ea4dd056ce3a4194c"

    /** Suffix of the copy kept of the container's own library, before it is replaced. */
    const val BACKUP_SUFFIX = ".distros-orig"

    /**
     * How much of the asset is read, and sent, at a time. One chunk is one short shell
     * argument: 64 KB of bytes becomes about 87 KB of base64, which is the whole of
     * this transfer's memory cost, whatever the size of the library.
     */
    private const val CHUNK = 64 * 1024

    /**
     * The chunk used when the payload has to travel as shell arguments. The daemon
     * that runs a command in a container answers "bad request" to a long one, so this
     * stays small enough that the argument is never the problem.
     */
    private const val SMALL_CHUNK = 6 * 1024

    /**
     * Puts the library in place, once, and says what it found and what it did.
     *
     * Nothing is rewritten on a relaunch: a container that already carries this build
     * in both places is left alone, and the backup is never taken twice.
     */
    data class Ensure(val note: String, val failed: Boolean = false)

    suspend fun ensure(name: String, context: Context): Ensure {
        val side = installSide(name, context)
            ?: return Ensure(
                "wlroots: the library could not be put into the container, so this launch stops here rather than " +
                    "starting a desktop with a renderer that cannot work. Nothing in the container was changed.",
                failed = true,
            )

        val packaged = replacePackaged(name)
        return Ensure(listOf(side, packaged).filter { it.isNotBlank() }.joinToString("\n"))
    }

    /**
     * The copy in this app's own directory: the fallback for a container that has no
     * wlroots at all, and the source of the build that replaces the package's file.
     * Returns null when it is not there and could not be written.
     */
    private suspend fun installSide(name: String, context: Context): String? {
        if (sha256In(name, FILE) == SHA256) {
            return "wlroots: this app's own copy is in place at $FILE"
        }
        val pushed = push(name, FILE, context)
        if (pushed != null) {
            Journal.record("wlroots library for '$name'", 1, pushed)
            return null
        }
        return "wlroots: this app's own copy is in place at $FILE"
    }

    /**
     * Puts the copy this app carries where the container can read it, and renames it
     * into place there.
     *
     * Two transports, and neither is a long shell argument. `droidspaces run` is
     * spoken to a daemon that answers "bad request" to a command line above its own
     * limit, which is what a base64 chunk of a library is: the first attempt moved
     * zero bytes and said so. So:
     *
     *  1. the directory this app already binds into the container for VirGL
     *     (/data/local/tmp/distros-virgl, seen inside as /var/lib/distros-virgl) is
     *     written directly from the AssetManager by the app itself, a few KB at a
     *     time, and the container copies the file from there;
     *  2. if that directory is not mounted, the same stream goes in as small base64
     *     chunks, sized to stay far below the daemon's limit.
     *
     * Either way the bytes land in `<target>.distros-new`, are hashed there against
     * the hash of the build this app ships, and only then renamed over the target.
     * Returns null when the file is in place and matches, or what went wrong.
     */
    private suspend fun push(name: String, target: String, context: Context): String? {
        val staged = "$target.distros-new"
        val stream = runCatching { context.assets.open(ASSET) }.getOrNull()
            ?: return "the copy this app carries is missing from this install, so nothing was written"

        Shell.quiet("${Ds.BIN} --name='$name' run 'rm -f $staged.b64 $staged'", 30_000)

        // 1. Through the shared directory, when it is mounted in the container.
        val hostCopy = java.io.File(VirglServer.SHARED_HOST_DIR, "libwlroots-0.20.so")
        val shared = Shell.quiet(
            "mkdir -p '${VirglServer.SHARED_HOST_DIR}' && chmod 0777 '${VirglServer.SHARED_HOST_DIR}' && " +
                "${Ds.BIN} --name='$name' run 'test -d ${VirglServer.SHARED_GUEST_DIR} && echo __SHARED__yes'",
            30_000,
        ).output.contains("__SHARED__yes")

        if (shared) {
            val written = runCatching {
                java.io.FileOutputStream(hostCopy).use { out ->
                    val buffer = ByteArray(CHUNK)
                    var total = 0L
                    while (true) {
                        val read = stream.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        total += read
                    }
                    total
                }
            }.getOrNull()
            if (written == null || written <= 0) {
                // The app itself may not be allowed to write there (an app's own
                // SELinux domain does not always reach /data/local/tmp), so this is a
                // transport that did not work, not a failure: the chunked path below
                // is tried instead.
                Journal.record(
                    "wlroots library for '$name'",
                    0,
                    "${hostCopy.path} could not be written from the app, so the copy goes in as chunks instead",
                )
                hostCopy.delete()
                return pushChunks(name, target, context)
            }
            hostCopy.setReadable(true, false)
            val finish = Shell.quiet(
                "${Ds.BIN} --name='$name' run 'cp -f ${VirglServer.SHARED_GUEST_DIR}/libwlroots-0.20.so $staged && " +
                    "chmod 644 $staged && sha256sum $staged | cut -d\" \" -f1'",
                120_000,
            )
            val got = firstHash(finish.output)
            if (got != SHA256) {
                Shell.quiet("${Ds.BIN} --name='$name' run 'rm -f $staged'", 30_000)
                Journal.record(
                    "wlroots library for '$name'",
                    1,
                    "the copy the container read from ${VirglServer.SHARED_GUEST_DIR} hashes to " +
                        "${got.ifBlank { "nothing" }}, not $SHA256, so nothing was changed",
                )
                return "the copy that arrived hashes to ${got.ifBlank { "nothing" }}, not $SHA256, so nothing was changed"
            }
            val move = Shell.quiet("${Ds.BIN} --name='$name' run 'mv -f $staged $target && echo __MOVED__'", 30_000)
            if (!move.output.contains("__MOVED__")) {
                Shell.quiet("${Ds.BIN} --name='$name' run 'rm -f $staged'", 30_000)
                return "the checked copy could not be renamed to $target (${move.output.trim().take(120)}), so nothing was changed"
            }
            Journal.record(
                "wlroots library for '$name'",
                0,
                "$target is in place, sha256 $SHA256, streamed through ${VirglServer.SHARED_HOST_DIR} into the container " +
                    "and checked there against this app's own hash",
            )
            return null
        }

        // The directory is not mounted in the container, so the chunks are the way in.
        return pushChunks(name, target, context)
    }

    /** The fallback transport: small base64 chunks, small enough for the daemon. */
    private suspend fun pushChunks(name: String, target: String, context: Context): String? {
        val staged = "$target.distros-new"
        val stream = runCatching { context.assets.open(ASSET) }.getOrNull()
            ?: return "the copy this app carries is missing from this install, so nothing was written"
        Shell.quiet("${Ds.BIN} --name='$name' run 'rm -f $staged.b64 $staged'", 30_000)
        try {
            stream.use { input ->
                val buffer = ByteArray(SMALL_CHUNK)
                while (true) {
                    var filled = 0
                    while (filled < buffer.size) {
                        val read = input.read(buffer, filled, buffer.size - filled)
                        if (read <= 0) break
                        filled += read
                    }
                    if (filled <= 0) break
                    val part = android.util.Base64.encodeToString(
                        if (filled == buffer.size) buffer else buffer.copyOf(filled),
                        android.util.Base64.NO_WRAP,
                    )
                    val r = Shell.quiet(
                        "${Ds.BIN} --name='$name' run 'printf %s \"$part\" >> $staged.b64'",
                        60_000,
                    )
                    if (!r.ok) {
                        Shell.quiet("${Ds.BIN} --name='$name' run 'rm -f $staged.b64 $staged'", 30_000)
                        return "pushing the library stopped (${r.output.take(120)}), so nothing was changed"
                    }
                    if (filled < buffer.size) break
                }
            }
        } finally {
            runCatching { stream.close() }
        }
        val finish = Shell.quiet(
            "${Ds.BIN} --name='$name' run 'base64 -d $staged.b64 > $staged && rm -f $staged.b64 && " +
                "chmod 644 $staged && sha256sum $staged | cut -d\" \" -f1'",
            120_000,
        )
        val got = firstHash(finish.output)
        if (got != SHA256) {
            Shell.quiet("${Ds.BIN} --name='$name' run 'rm -f $staged'", 30_000)
            Journal.record(
                "wlroots library for '$name'",
                1,
                "the copy that arrived hashes to ${got.ifBlank { "nothing" }}, not $SHA256, so nothing was changed",
            )
            return "the copy that arrived hashes to ${got.ifBlank { "nothing" }}, not $SHA256, so nothing was changed"
        }
        val move = Shell.quiet("${Ds.BIN} --name='$name' run 'mv -f $staged $target && echo __MOVED__'", 30_000)
        if (!move.output.contains("__MOVED__")) {
            Shell.quiet("${Ds.BIN} --name='$name' run 'rm -f $staged'", 30_000)
            return "the checked copy could not be renamed to $target (${move.output.trim().take(120)}), so nothing was changed"
        }
        Journal.record(
            "wlroots library for '$name'",
            0,
            "$target is in place, sha256 $SHA256, pushed in small chunks and checked against this app's own hash",
        )
        return null
    }

    private fun firstHash(text: String): String =
        text.lines().map { it.trim() }
            .firstOrNull { it.length == 64 && it.all { c -> c.isDigit() || c in 'a'..'f' } }.orEmpty()

    /**
     * Every libwlroots-0.20.so in the container, replaced by this build.
     *
     * A fixed list of directories was not enough. A compositor may carry a DT_RPATH
     * pointing at the directory it was built against, and RPATH is searched before
     * LD_LIBRARY_PATH, so the file at that path is what decides which library it
     * loads. The search is the container's own `find` over its root filesystem,
     * symlinks are resolved first, and the original at each resolved path is copied
     * once to `<path>.distros-orig` before anything is written over it.
     *
     * Always journaled, including when nothing was found: one line naming what was
     * searched, what was found, and the sha256 now at each path.
     */
    private suspend fun replacePackaged(name: String): String {
        val script = buildString {
            append("#!/bin/sh\n")
            append("# Written by Distros. Puts the app's wlroots build where the container's own\n")
            append("# libraries live, keeping each original beside it once.\n")
            append("set -u\n")
            append("OUR_DIR=").append(DIR).append("\n")
            append("OUR_FILE=").append(FILE).append("\n")
            append("OUR_SHA=").append(SHA256).append("\n")
            append("found=\$(find / -xdev \\( -path /proc -o -path /sys -o -path /dev -o -path /run \\) -prune -o " +
                "-name 'libwlroots-0.20.so*' -print 2>/dev/null | head -n 20)\n")
            append("echo \"__FOUND__ \$(echo \$found | tr '\\n' ' ')\"\n")
            append("for f in \$found; do\n")
            append("  case \"\$f\" in \"\$OUR_DIR\"/*) echo \"__SKIP__ \$f\"; continue;; esac\n")
            append("  [ -f \"\$f\" ] || continue\n")
            append("  real=\$(readlink -f \"\$f\" 2>/dev/null || echo \"\$f\")\n")
            append("  cur=\$(sha256sum \"\$real\" 2>/dev/null | cut -d' ' -f1)\n")
            append("  if [ \"\$cur\" = \"\$OUR_SHA\" ]; then echo \"__ALREADY__ \$f -> \$real\"; continue; fi\n")
            append("  if [ ! -e \"\$real").append(BACKUP_SUFFIX).append("\" ]; then\n")
            append("    cp -p \"\$real\" \"\$real").append(BACKUP_SUFFIX).append("\" || { echo \"__NOBACKUP__ \$real\"; continue; }\n")
            append("  fi\n")
            append("  bsha=\$(sha256sum \"\$real").append(BACKUP_SUFFIX).append("\" 2>/dev/null | cut -d' ' -f1)\n")
            append("  cp -f \"\$OUR_FILE\" \"\$real.distros-new\" || { echo \"__NOCOPY__ \$real\"; continue; }\n")
            append("  chmod 644 \"\$real.distros-new\"\n")
            append("  ssha=\$(sha256sum \"\$real.distros-new\" 2>/dev/null | cut -d' ' -f1)\n")
            append("  if [ \"\$ssha\" != \"\$OUR_SHA\" ]; then rm -f \"\$real.distros-new\"; echo \"__BADSTAGE__ \$real \$ssha\"; continue; fi\n")
            append("  mv -f \"\$real.distros-new\" \"\$real\" || { echo \"__NOCOPY__ \$real\"; continue; }\n")
            append("  nsha=\$(sha256sum \"\$real\" 2>/dev/null | cut -d' ' -f1)\n")
            append("  echo \"__DONE__ \$f -> \$real \$bsha \$nsha\"\n")
            append("done\n")
            append("echo __END__\n")
        }

        val write = Shell.su(
            "${Ds.BIN} --name='$name' run sh -c '" +
                "echo ${base64(script)} | base64 -d > /tmp/distros-wlroots.sh && " +
                "chmod 755 /tmp/distros-wlroots.sh && echo __WROTE__'",
            30_000,
        )
        if (!write.output.contains("__WROTE__")) {
            Journal.record(
                "wlroots in place of the container's own for '$name'",
                1,
                "the setup script could not be written into the container, so nothing was searched or replaced: " +
                    write.output.take(200),
            )
            return "wlroots: the setup script could not be written into the container, so the package's own library is untouched."
        }

        val out = Shell.su("${Ds.BIN} --name='$name' run sh /tmp/distros-wlroots.sh", 90_000).output
        val foundLine = out.lines().firstOrNull { it.contains("__FOUND__") }
            ?.substringAfter("__FOUND__")?.trim().orEmpty()
        val done = out.lines().filter { it.contains("__DONE__") }
        val already = out.lines().filter { it.contains("__ALREADY__") }
        val failed = out.lines().filter {
            it.contains("__NOBACKUP__") || it.contains("__NOCOPY__") || it.contains("__BADSTAGE__")
        }

        val summary = buildString {
            append("searched the container's root filesystem for libwlroots-0.20.so*")
            append(if (foundLine.isBlank()) ", found none" else ", found: $foundLine")
            done.forEach { line ->
                val parts = line.substringAfter("__DONE__").trim().split(" ")
                val shown = parts.getOrNull(0).orEmpty()
                val real = parts.getOrNull(1).orEmpty()
                val bsha = parts.getOrNull(2).orEmpty()
                val nsha = parts.getOrNull(3).orEmpty()
                append(" · replaced $shown (-> $real, now sha256 ${nsha.ifBlank { "unreadable" }}), original kept at $real$BACKUP_SUFFIX")
                if (bsha.isNotBlank()) append(" (sha256 $bsha)")
            }
            already.forEach { line ->
                append(" · already this build: ${line.substringAfter("__ALREADY__").trim()}")
            }
            failed.forEach { line -> append(" · failed: ${line.trim()}") }
        }
        Journal.record(
            "wlroots in place of the container's own for '$name'",
            if (failed.isEmpty()) 0 else 1,
            summary,
        )
        return when {
            done.isNotEmpty() -> "wlroots: replaced " +
                done.joinToString("; ") { it.substringAfter("__DONE__").trim().substringBefore(" ") } +
                " with this build; each original is kept beside it as $BACKUP_SUFFIX"
            already.isNotEmpty() -> "wlroots: the container's own libwlroots is already this build"
            foundLine.isBlank() -> "wlroots: no libwlroots-0.20.so anywhere in the container; this build is reached through LD_LIBRARY_PATH"
            else -> "wlroots: found $foundLine but nothing was replaced (${failed.joinToString("; ").take(160)})"
        }
    }

    suspend fun evidence(name: String, command: String? = null): String {
        val pid = Shell.su("${Ds.BIN} --name='$name' run 'cat /tmp/zygone-desktop.pid 2>/dev/null'", 20_000)
            .output.lines().map { it.trim() }
            .firstOrNull { it.isNotEmpty() && it.all(Char::isDigit) }.orEmpty()

        val missing = Shell.su(
            "${Ds.BIN} --name='$name' run 'ldd $FILE 2>&1 | grep \"not found\" | head -n 6'",
            40_000,
        ).output.trim().lines().filter { it.contains("not found") }

        // The process that has it mapped, not the pid the launcher wrote: the
        // compositor sits behind a shell and a wrapper in this image, so the pid in
        // the pid file is the shell's, and reading that one's maps proved nothing.
        val base = command?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: ""
        val script = """
#!/bin/sh
echo "__PIDFILE__ $pid"
for m in /proc/[0-9]*/maps; do
  grep -q 'libwlroots' "${'$'}m" 2>/dev/null || continue
  p=${'$'}{m#/proc/}
  p=${'$'}{p%/maps}
  echo "__MAP__ ${'$'}p | $(tr '\0' ' ' < /proc/${'$'}p/cmdline 2>/dev/null | cut -c1-120) | $(grep -m1 'libwlroots' "${'$'}m" | tr -s ' ')"
done
echo "__ENDMAPS__"
# Whether the desktop is still running at all: a check that finds no library in a
# process that has already exited says nothing about which library it loaded.
for c in /proc/[0-9]*/cmdline; do
  [ -r "${'$'}c" ] || continue
  line=$(tr '\0' ' ' < "${'$'}c" 2>/dev/null | cut -c1-120)
  case "${'$'}line" in
    *"$base"*) echo "__LIVE__ ${'$'}{c#/proc/} | ${'$'}line";;
  esac
done
echo "__ENDLIVE__"
"""
        val mapsOut = Shell.su(
            "${Ds.BIN} --name='$name' run sh -c 'echo ${base64(script)} | base64 -d > /tmp/distros-wlroots-maps.sh && " +
                "chmod 755 /tmp/distros-wlroots-maps.sh && sh /tmp/distros-wlroots-maps.sh'",
            40_000,
        ).output
        val mapLines = mapsOut.lines().filter { it.contains("__MAP__") }
            .map { it.substringAfter("__MAP__").trim() }

        val liveLines = mapsOut.lines().filter { it.contains("__LIVE__") }
            .map { it.substringAfter("__LIVE__").trim() }

        val loaded = when {
            mapLines.isNotEmpty() -> "wlroots: the desktop loaded it - pid " + mapLines.joinToString(" ; pid ")
            liveLines.isEmpty() -> "wlroots: the compositor had already exited when this ran, so this line says nothing " +
                "about which library it loaded" +
                (if (pid.isBlank()) "; the launch left no pid to read" else " (the launcher's pid was $pid)")
            else -> "wlroots: the desktop is running (pid ${liveLines.joinToString(" ; pid ")}) but no process in the " +
                "container has libwlroots mapped, so it carries wlroots inside the binary rather than loading it"
        }

        val deps = when {
            missing.isEmpty() -> "wlroots: every shared library it needs is present"
            else -> "wlroots: ${missing.size} of its dependencies are missing: " +
                missing.joinToString("; ") { it.trim().replace(Regex("\\s+"), " ") }
        }

        Journal.record("wlroots loaded by the desktop for '$name'", if (mapLines.isEmpty()) 1 else 0, loaded)
        Journal.record("wlroots dependencies for '$name'", if (missing.isEmpty()) 0 else 1, deps)
        return loaded + "\n" + deps
    }

    /** The sha256 of one file inside the container, or empty when it is not there. */
    private suspend fun sha256In(name: String, path: String): String =
        Shell.su(
            "${Ds.BIN} --name='$name' run 'sha256sum $path 2>/dev/null | cut -d\" \" -f1'",
            30_000,
        ).output.lines().map { it.trim() }.firstOrNull { it.length == 64 && it.all { c -> c.isDigit() || c in 'a'..'f' } }
            .orEmpty()

    private fun base64(text: String): String =
        java.util.Base64.getEncoder().encodeToString(text.toByteArray())
}
