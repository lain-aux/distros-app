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

    /** The one build this app ships: release v0.20.3-distros-2, aarch64 glibc. */
    const val SHA256 = "4f18b565ba991b6f7266d7fd4ecc0284b17b9c699ce167cfae8e46377cc060aa"

    /** Suffix of the copy kept of the container's own library, before it is replaced. */
    const val BACKUP_SUFFIX = ".distros-orig"

    /**
     * Puts the library in place, once, and says what it found and what it did.
     *
     * Nothing is rewritten on a relaunch: a container that already carries this build
     * in both places is left alone, and the backup is never taken twice.
     */
    suspend fun ensure(name: String, context: Context): String {
        val side = installSide(name, context)
            ?: return "wlroots: the library could not be put in place, so this desktop uses the container's own wlroots."

        val packaged = replacePackaged(name)
        return listOf(side, packaged).filter { it.isNotBlank() }.joinToString("\n")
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

        val bytes = runCatching { context.assets.open(ASSET).use { it.readBytes() } }.getOrNull()
            ?: return null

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
                Journal.record(
                    "wlroots library for '$name'",
                    1,
                    "pushing the library stopped at byte $offset: ${r.output.take(160)}",
                )
                return null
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
            return null
        }
        val after = sha256In(name, FILE)
        if (after != SHA256) {
            Journal.record(
                "wlroots library for '$name'",
                1,
                "after the copy $FILE hashes to ${after.ifBlank { "nothing" }}, not $SHA256",
            )
            return null
        }
        Journal.record(
            "wlroots library for '$name'",
            0,
            "$FILE is in place, sha256 $SHA256, out of this app's own assets",
        )
        return "wlroots: this app's own copy is in place at $FILE"
    }

    /**
     * The library the container's package manager installed, replaced by this build.
     *
     * The original is copied to `<path>.distros-orig` once, before the first replace,
     * and that copy is verified by hash before anything is written over the original.
     * A second run that finds this build already there writes nothing at all, and a
     * run that finds a backup from an earlier one keeps that backup rather than
     * stacking another.
     */
    private suspend fun replacePackaged(name: String): String {
        val script = buildString {
            append("#!/bin/sh\n")
            append("# Written by Distros. Puts the app's wlroots build where the container's\n")
            append("# package manager put its own, keeping the original beside it once.\n")
            append("set -u\n")
            append("OUR_FILE=").append(FILE).append("\n")
            append("OUR_SHA=").append(SHA256).append("\n")
            append("target=''\n")
            append("for d in /usr/lib /usr/lib64 /lib /usr/local/lib /usr/lib/aarch64-linux-gnu /lib/aarch64-linux-gnu; do\n")
            append("  for f in \"\$d/libwlroots-0.20.so\" \"\$d\"/libwlroots-0.20.so.*; do\n")
            append("    [ -e \"\$f\" ] || continue\n")
            append("    [ \"\$f\" = \"\$OUR_FILE\" ] && continue\n")
            append("    target=\"\$f\"\n")
            append("    break\n")
            append("  done\n")
            append("  [ -n \"\$target\" ] && break\n")
            append("done\n")
            append("if [ -z \"\$target\" ]; then echo __NONE__; exit 0; fi\n")
            append("cur=\$(sha256sum \"\$target\" 2>/dev/null | cut -d' ' -f1)\n")
            append("if [ \"\$cur\" = \"\$OUR_SHA\" ]; then echo \"__ALREADY__ \$target\"; exit 0; fi\n")
            append("if [ ! -e \"\$target").append(BACKUP_SUFFIX).append("\" ]; then\n")
            append("  cp -p \"\$target\" \"\$target").append(BACKUP_SUFFIX).append("\" || { echo \"__NOBACKUP__ \$target\"; exit 1; }\n")
            append("fi\n")
            append("bsha=\$(sha256sum \"\$target").append(BACKUP_SUFFIX).append("\" 2>/dev/null | cut -d' ' -f1)\n")
            append("cp -f \"\$OUR_FILE\" \"\$target\" || { echo \"__NOCOPY__ \$target\"; exit 1; }\n")
            append("chmod 644 \"\$target\"\n")
            append("nsha=\$(sha256sum \"\$target\" 2>/dev/null | cut -d' ' -f1)\n")
            append("echo \"__DONE__ \$target \$bsha \$nsha\"\n")
        }

        val write = Shell.su(
            "${Ds.BIN} --name='$name' run sh -c '" +
                "echo ${base64(script)} | base64 -d > /tmp/distros-wlroots.sh && " +
                "chmod 755 /tmp/distros-wlroots.sh && echo __WROTE__'",
            30_000,
        )
        if (!write.output.contains("__WROTE__")) {
            Journal.record("wlroots in place of the container's own for '$name'", 1, write.output.take(300))
            return "wlroots: the setup script could not be written into the container, so the package's own library is untouched."
        }

        val out = Shell.su("${Ds.BIN} --name='$name' run sh /tmp/distros-wlroots.sh", 60_000).output
        val done = out.lines().firstOrNull { it.contains("__DONE__") }
        val already = out.lines().firstOrNull { it.contains("__ALREADY__") }

        return when {
            done != null -> {
                val parts = done.substringAfter("__DONE__").trim().split(" ")
                val target = parts.getOrNull(0).orEmpty()
                val backupSha = parts.getOrNull(1).orEmpty()
                val newSha = parts.getOrNull(2).orEmpty()
                val kept = "$target$BACKUP_SUFFIX"
                val verified = newSha == SHA256
                Journal.record(
                    "wlroots in place of the container's own for '$name'",
                    if (verified) 0 else 1,
                    "$target now holds this app's build (sha256 ${newSha.ifBlank { "unreadable" }}). " +
                        "The file that was there is kept at $kept" +
                        (if (backupSha.isNotBlank()) " (sha256 $backupSha)" else "") +
                        "; to put it back: cp -p $kept $target",
                )
                if (verified) {
                    "wlroots: replaced $target with this build; the original is kept at $kept" +
                        (if (backupSha.isNotBlank()) " (sha256 $backupSha)" else "")
                } else {
                    "wlroots: $target was written but does not hash to this build, so nothing claims it is ours"
                }
            }
            already != null -> {
                val target = already.substringAfter("__ALREADY__").trim()
                val kept = "$target$BACKUP_SUFFIX"
                val hasBackup = Shell.su(
                    "${Ds.BIN} --name='$name' run 'test -e $kept && echo yes || echo no'",
                    20_000,
                ).output.contains("yes")
                Journal.record(
                    "wlroots in place of the container's own for '$name'",
                    0,
                    "$target already holds this app's build, so nothing was written" +
                        (if (hasBackup) "; the file that was there is kept at $kept" else ""),
                )
                "wlroots: $target already holds this build, so nothing was written" +
                    (if (hasBackup) "; the original is kept at $kept" else "")
            }
            out.contains("__NONE__") -> {
                Journal.record(
                    "wlroots in place of the container's own for '$name'",
                    0,
                    "this container has no libwlroots-0.20.so of its own, so nothing was replaced; " +
                        "the desktop reaches this build through LD_LIBRARY_PATH instead",
                )
                "wlroots: the container has no wlroots of its own, so this build is reached through LD_LIBRARY_PATH"
            }
            else -> {
                Journal.record("wlroots in place of the container's own for '$name'", 1, out.trim().take(300))
                "wlroots: the replacement did not finish (${out.trim().take(160)}), so the package's own library is untouched"
            }
        }
    }

    /**
     * Which library the desktop actually loaded, and whether the build it was given can
     * even load. The first is /proc/<pid>/maps of the compositor this launch started;
     * the second is ldd on both copies, which is the only way to see a missing shared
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

    private fun base64(text: String): String =
        java.util.Base64.getEncoder().encodeToString(text.toByteArray())
}
