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
 * Off unless the launch asks for it, and additive where it is used: the library goes
 * into a directory of this app's own and reaches the desktop through LD_LIBRARY_PATH
 * on that desktop's environment. No file the container's package manager owns is
 * written, moved or replaced.
 */
object WlrootsLib {
    /** Where the copy lives inside the container. This app's own directory. */
    const val DIR = "/usr/local/lib/distros-wlroots"

    /** The file the desktop's loader picks up from [DIR]. */
    const val FILE = "$DIR/libwlroots-0.20.so"

    /** The copy in this app's assets. */
    const val ASSET = "wlroots/libwlroots-0.20.so"

    /** The one build this app ships: release v0.20.3-distros-2, aarch64 glibc. */
    const val SHA256 = "4f18b565ba991b6f7266d7fd4ecc0284b17b9c699ce167cfae8e46377cc060aa"

    /**
     * Puts the library in place when the container does not already have this exact
     * build, and says which of the two happened. A container that already carries it
     * is left alone: nothing is rewritten on every launch.
     */
    suspend fun ensure(name: String, context: Context): String {
        val there = sha256In(name, FILE)
        if (there == SHA256) {
            return "wlroots: the shared-memory build is already in place at $FILE"
        }

        val bytes = runCatching { context.assets.open(ASSET).use { it.readBytes() } }.getOrNull()
            ?: return "wlroots: the copy this app carries is missing from this install, so the container's own library was left alone."

        Shell.su("${Ds.BIN} --name='$name' run 'rm -f /tmp/libwlroots.b64'", 30_000)
        val encoder = java.util.Base64.getEncoder()
        val chunk = 384 * 1024
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(offset + chunk, bytes.size)
            val part = encoder.encodeToString(bytes.copyOfRange(offset, end))
            val r = Shell.su(
                "${Ds.BIN} --name='$name' run 'printf %s \"$part\" >> /tmp/libwlroots.b64'",
                60_000,
            )
            if (!r.ok) {
                return "wlroots: pushing the library stopped at byte $offset (${r.output.take(120)}), so nothing was installed " +
                    "and the container's own library is still the one it uses."
            }
            offset = end
        }

        val put = Shell.su(
            "${Ds.BIN} --name='$name' run 'mkdir -p $DIR && chmod 755 $DIR && " +
                "base64 -d /tmp/libwlroots.b64 > $FILE && rm -f /tmp/libwlroots.b64 && chmod 644 $FILE && " +
                "echo __PUT__'",
            120_000,
        )
        if (!put.output.contains("__PUT__")) {
            Journal.record("wlroots library for '$name'", 1, put.output.take(300))
            return "wlroots: the library could not be written to $FILE (${put.output.trim().take(160)}), " +
                "so this desktop uses the container's own wlroots."
        }
        val after = sha256In(name, FILE)
        if (after != SHA256) {
            Journal.record(
                "wlroots library for '$name'",
                1,
                "after the copy $FILE hashes to ${after.ifBlank { "nothing" }}, not $SHA256",
            )
            return "wlroots: the copy at $FILE does not match the build this app ships " +
                "(sha256 ${after.ifBlank { "unreadable" }}), so nothing here claims it is in use."
        }
        Journal.record(
            "wlroots library for '$name'",
            0,
            "$FILE is in place, sha256 $SHA256, out of this app's own assets; the container's own files are untouched",
        )
        return "wlroots: the shared-memory build is in place at $FILE (sha256 $SHA256)"
    }

    /**
     * Which library the desktop actually loaded, and whether the copy it was given can
     * even load. The first is /proc/<pid>/maps of the compositor this launch started;
     * the second is ldd on the file, which is the only way to see a missing shared
     * library before the desktop dies with "cannot open shared object".
     */
    suspend fun evidence(name: String): String {
        val pid = Shell.su("${Ds.BIN} --name='$name' run 'cat /tmp/zygone-desktop.pid 2>/dev/null'", 20_000)
            .output.lines().map { it.trim() }
            .firstOrNull { it.isNotEmpty() && it.all(Char::isDigit) }.orEmpty()

        val missing = Shell.su(
            "${Ds.BIN} --name='$name' run 'ldd $FILE 2>&1 | grep \"not found\" | head -n 6'",
            40_000,
        ).output.trim().lines().filter { it.contains("not found") }

        val maps: List<String> = if (pid.isBlank()) emptyList() else Shell.su(
            "${Ds.BIN} --name='$name' run 'grep -m 3 libwlroots /proc/$pid/maps 2>/dev/null'",
            20_000,
        ).output.trim().lines().filter { it.contains("libwlroots") }

        val loaded = if (maps.isEmpty()) {
            "wlroots: /proc/$pid/maps has no libwlroots line" + when {
                pid.isBlank() -> ", and the launch left no pid to read"
                else -> ", so this desktop did not load the library"
            }
        } else {
            "wlroots: the desktop loaded it - " + maps.first().trim().replace(Regex("\\s+"), " ")
        }

        val deps = when {
            missing.isEmpty() -> "wlroots: every shared library it needs is present"
            else -> "wlroots: ${missing.size} of its dependencies are missing: " +
                missing.joinToString("; ") { it.trim().replace(Regex("\\s+"), " ") }
        }

        Journal.record("wlroots loaded by the desktop for '$name'", if (maps.isEmpty()) 1 else 0, loaded)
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
}
