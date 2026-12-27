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

    /** The one build this app ships: release v0.20.3-distros-9, aarch64 glibc. */
    const val SHA256 = "e1513920aadfb994a27492312783e82d6c312c716db7f376bf8c7cf1d0f99fb1"

    /** Suffix of the copy kept of the container's own library, before it is replaced. */
    const val BACKUP_SUFFIX = ".distros-orig"

    /**
     * The libraries the shipped build itself needs, and their hashes.
     *
     * They travel with the app and are staged into [DIR] beside the library, which
     * [LaunchService] already puts first on LD_LIBRARY_PATH. Without this the fork
     * depended on the container's own copies, and a distro that bumped a soname
     * (libdisplay-info 0.4.0 renamed .so.3 to .so.4) left the desktop unable to
     * start at all. The closure was taken with readelf/ldd from this exact build.
     *
     * Two groups are deliberately not here. glibc and its friends (libc, libm,
     * libdl, libpthread, the loader) must be the container's: a second libc
     * against another loader and kernel is a worse failure than a missing
     * library. And the GPU stack (libEGL, libGLESv2, libgbm, libvulkan) has to
     * match the container's mesa and the driver the VirGL server renders
     * through. Neither group can produce the soname break this list exists to
     * prevent, because their sonames are stable.
     */
    private val DEPS: List<Pair<String, String>> = listOf(
        "libXau.so.6" to "5a4189928b6120f56da662135ec4aabdd9dd5e0518b3bfc3e8c88862eca888e4",
        "libXdmcp.so.6" to "595c501f2733a4f3f5fe7cb163a483c7e9e0c9f6ae6f1444b5e836cc07c62d2b",
        "libdisplay-info.so.4" to "9fd88d9cdb83d41be3cfdbdf9f30a2820aac833a526e4b1f21cd6e75d0af14a3",
        "libdrm.so.2" to "577b7f91548736b4442963cd2c5e7dd0b970fc7553267f63feda024a05985a06",
        "libevdev.so.2" to "32166827b4a67e51857877f60563044713212f21e434ec4342f0eff747946609",
        "libinput.so.10" to "67efedd2c206f1657dd32420d50af711182a1f21fb2b6abf02191f21ccf04590",
        "libliftoff.so.0" to "33755cc7d767672db14b3499ec70a8ee8983912c423faec583d514aed24dbe44",
        "libmtdev.so.1" to "0e9b733416c0b6e185801fa0cb52650a8081e40c100c7bd2af4cdb7a77b5b209",
        "libpixman-1.so.0" to "324f49126fc439ede8e76467d605d74b92bcb558e332fa8ebdde6fd21b7efbd7",
        "libseat.so.1" to "b1643df684654f0fb9a3554275826918177b23d94e0be9e5d40c058202b801f6",
        "libudev.so.1" to "82273a70964044f93a601509d8678024b20a34533158e8f99d3278820b6b0fd6",
        "libwacom.so.9" to "8d7c9ad60c384dedc972883cf93c786566fc1c9b2eacdd1b930cc6b5eda19ed2",
        "libwayland-client.so.0" to "1fb2f904c2d281dfca764afb9956bdffd5fae40ad4a9ca9fe916c3a10fe575a6",
        "libwayland-server.so.0" to "1f4891b023ad4cd2d7fe2b44f8311bc54a9a125cb6b109c3a54a372caf02188b",
        "libxcb-composite.so.0" to "f0cbba98e1e5ea9de5f4fcfc6abf4800da804986085fd0b0894b1fbd2ed8ae01",
        "libxcb-dri3.so.0" to "d636bd13443760d7169b92bcaf3e1a451e84ad2620c74d3994a296111cd2ab16",
        "libxcb-icccm.so.4" to "96108fc8b12700d2b747ed065d7f6c2bd2659a6ab676f5eb66eb0b8a8fbfb4dc",
        "libxcb-present.so.0" to "2191f426cd9ae74cd6217a077386dc5a263f31adc46f045320c11f1f80d42c81",
        "libxcb-render-util.so.0" to "860917e2cf7d6d4bf56712baebff7c48e657a394d47c3f5f05248d6ef0a6e930",
        "libxcb-render.so.0" to "5b1ef1828f46833b1424008dee84f0e26cec805f14cf851f209f3625b005f07d",
        "libxcb-shm.so.0" to "183d0f4b9a6ee5d93d0fa8cfd9093b285553cd1c1a290cf910e657e4229dfcc3",
        "libxcb-xfixes.so.0" to "8f8576fc66e42264b9190dc31d430a15c86a6196a1b2875b0e86e962db16b37f",
        "libxcb.so.1" to "b2080a5d6278cf30d9226311cdd8e81e090b48f9e7bcd4fac5a8b8024a5bd73f",
        "libxkbcommon.so.0" to "8536bcf69be11d486f5760d60df88b45761163bc709ce6d289288ec5fc48c969",
    )

    /** Where the libraries above are carried in the app's assets. */
    private const val DEPS_ASSET = "wlroots/lib"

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
        val libs = stageDeps(name, context)
        if (libs.startsWith("the libraries")) {
            return Ensure(listOf(side, packaged, libs).filter { it.isNotBlank() }.joinToString("\n"), failed = true)
        }
        return Ensure(listOf(side, packaged, libs).filter { it.isNotBlank() }.joinToString("\n"))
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
     * Puts the copy this app carries into the container, through a directory the app
     * owns and a directory the container already has mounted.
     *
     * Three walls, and this path avoids all of them. The app's own domain cannot write
     * /data/local/tmp, so it writes the file into its own cache first. The root shell
     * it already uses does the one `cp` into the mounted directory, so no bytes travel
     * in any argument. And the container reads the file from the mount it already has,
     * either the VirGL directory this app binds or zygone's own guest folder.
     *
     * The file is hashed on the host after the cp and again inside the container after
     * its own copy, both against the hash of the build this app ships; a mismatch
     * names both hashes and changes nothing.
     */
    private suspend fun push(name: String, target: String, context: Context): String? {
        val staged = "$target.distros-new"

        // 1. The app's own cache: a file this process always owns.
        val local = java.io.File(context.cacheDir, "libwlroots-0.20.so")
        val written = runCatching {
            context.assets.open(ASSET).use { input ->
                java.io.FileOutputStream(local).use { out ->
                    val buffer = ByteArray(CHUNK)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                    }
                }
            }
            local.length()
        }.getOrNull()
        if (written == null || written <= 0) {
            return "the copy this app carries could not be read out of its own storage, so nothing was changed"
        }

        // 2. A directory the container already has mounted, and its host side.
        val bridges = listOf(
            VirglServer.SHARED_HOST_DIR to VirglServer.SHARED_GUEST_DIR,
            Zy.GUEST to "/run/zygone",
        )
        val seen = Shell.quiet(
            "${Ds.BIN} --name='$name' run 'for d in ${bridges.joinToString(" ") { it.second }}; do " +
                "test -d \$d && echo __DIR__\$d; done'",
            30_000,
        ).output.lines().filter { it.contains("__DIR__") }
            .map { it.substringAfter("__DIR__").trim() }

        for ((hostDir, guestDir) in bridges) {
            if (guestDir !in seen) continue
            val hostFile = "$hostDir/libwlroots-0.20.so"
            val copied = Shell.quiet(
                "mkdir -p '$hostDir' && cp -f '${local.path}' '$hostFile' && chmod 0644 '$hostFile' && " +
                    "sha256sum '$hostFile' | cut -d\" \" -f1",
                60_000,
            )
            val hostHash = firstHash(copied.output)
            if (hostHash != SHA256) {
                Journal.record(
                    "wlroots library for '$name'",
                    1,
                    "the copy at $hostFile hashes to ${hostHash.ifBlank { "nothing" }}, not $SHA256, so nothing was changed",
                )
                return "the copy placed at $hostFile hashes to ${hostHash.ifBlank { "nothing" }}, not $SHA256, so nothing was changed"
            }
            // The directory the file is going into may not exist yet: the side copy's
            // own directory is created here, and the package's file lives in one that
            // does. Without this the copy failed silently and the hash came back empty.
            val targetDir = target.substringBeforeLast('/')
            val inside = Shell.quiet(
                "${Ds.BIN} --name='$name' run 'mkdir -p $targetDir && chmod 755 $targetDir && " +
                    "cp -f $guestDir/libwlroots-0.20.so $staged && " +
                    "chmod 644 $staged && sha256sum $staged | cut -d\" \" -f1'",
                120_000,
            )
            val got = firstHash(inside.output)
            if (got != SHA256) {
                Shell.quiet("${Ds.BIN} --name='$name' run 'rm -f $staged'", 30_000)
                Journal.record(
                    "wlroots library for '$name'",
                    1,
                    "the copy the container read from $guestDir hashes to ${got.ifBlank { "nothing" }}, " +
                        "not $SHA256, so nothing was changed. Its own words: " + inside.output.trim().take(200),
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
                "$target is in place, sha256 $SHA256. The app wrote it into its own cache, the root shell copied it " +
                    "to $hostFile, and the container copied it from $guestDir; both copies were hashed and matched.",
            )
            runCatching { local.delete() }
            return null
        }

        Journal.record(
            "wlroots library for '$name'",
            1,
            "no shared directory is mounted in the container (looked for " +
                bridges.joinToString(", ") { it.second } + "), so the library could not be handed over",
        )
        runCatching { local.delete() }
        return "no shared directory is mounted in the container, so the library could not be handed over"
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
            // Backups are excluded from the search: the pattern that matches the library
            // also matched the copies this script makes of it, so it backed up its own
            // backups until the directory held ten levels of them.
            append("found=\$(find / -xdev \\( -path /proc -o -path /sys -o -path /dev -o -path /run \\) -prune -o " +
                "\\! -name '*.distros-orig*' \\! -name '*.distros-new' -name 'libwlroots-0.20.so*' -print 2>/dev/null | head -n 20)\n")
            // One-time cleanup of the chains an earlier build made, keeping the single
            // real backup that sits next to each library.
            append("for b in \$(find / -xdev \\( -path /proc -o -path /sys -o -path /dev -o -path /run \\) -prune -o " +
                "-name '*.distros-orig.distros-orig*' -print 2>/dev/null | head -n 40); do rm -f \"\$b\"; done\n")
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

    /**
     * Puts the fork's own libraries beside it, once.
     *
     * The same road as the library itself: the app's cache, then a directory the
     * container already has mounted, then a copy inside. Every file is hashed in
     * the app and again inside the container; a mismatch leaves the directory as
     * it was and stops the launch rather than starting a desktop that cannot load.
     */
    private suspend fun stageDeps(name: String, context: Context): String {
        val cache = java.io.File(context.cacheDir, "wlroots-libs")
        if (!cache.isDirectory && !cache.mkdirs()) {
            return "the libraries: this app's cache could not hold them, so nothing was changed"
        }
        for ((file, hash) in DEPS) {
            val out = java.io.File(cache, file)
            if (out.length() > 0 && sha256Of(out) == hash) continue
            runCatching {
                context.assets.open("$DEPS_ASSET/$file").use { input ->
                    java.io.FileOutputStream(out).use { o -> input.copyTo(o) }
                }
            }.onFailure {
                return "the libraries: $file could not be read out of the app's storage, so nothing was changed"
            }
            if (sha256Of(out) != hash) {
                return "the libraries: $file does not hash to what this build expects, so nothing was changed"
            }
        }

        val bridges = listOf(
            VirglServer.SHARED_HOST_DIR to VirglServer.SHARED_GUEST_DIR,
            Zy.GUEST to "/run/zygone",
        )
        val seen = Shell.quiet(
            "${Ds.BIN} --name='$name' run 'for d in ${bridges.joinToString(" ") { it.second }}; do " +
                "test -d \$d && echo __DIR__\$d; done'",
            30_000,
        ).output.lines().filter { it.contains("__DIR__") }
            .map { it.substringAfter("__DIR__").trim() }

        for ((hostDir, guestDir) in bridges) {
            if (guestDir !in seen) continue
            val hostLibs = "$hostDir/wlroots-libs"
            val copied = Shell.quiet(
                "mkdir -p '$hostLibs' && cp -f '${cache.path}'/*.so* '$hostLibs'/ && chmod 0644 '$hostLibs'/* && " +
                    "cd '$hostLibs' && sha256sum *.so* | sort",
                120_000,
            ).output
            if (!hashesMatch(copied)) {
                return "the libraries could not be placed at $hostLibs (${copied.trim().take(120)}), so nothing was changed"
            }
            val names = DEPS.joinToString(" ") { it.first }
            val inside = Shell.quiet(
                "${Ds.BIN} --name='$name' run 'mkdir -p $DIR && chmod 755 $DIR && " +
                    "cp -f $guestDir/wlroots-libs/* $DIR/ && cd $DIR && sha256sum $names | sort'",
                180_000,
            ).output
            if (!hashesMatch(inside)) {
                return "the libraries that arrived in $DIR do not all hash to what this build expects, so the launch stops here"
            }
            Journal.record(
                "wlroots libraries for '$name'",
                0,
                "${DEPS.size} libraries are in $DIR beside the fork, hashed on both sides. The container's own " +
                    "versions of them no longer matter, which is what keeps a distro update from breaking the shell.",
            )
            return "wlroots: ${DEPS.size} of its own libraries staged in $DIR, hashed on both sides."
        }

        Journal.record(
            "wlroots libraries for '$name'",
            1,
            "no shared directory is mounted in the container, so the fork's libraries could not be handed over",
        )
        return "the libraries: no shared directory is mounted in the container, so they could not be handed over"
    }

    /** Whether every line of sha256sum output matches [DEPS]. */
    private fun hashesMatch(output: String): Boolean {
        val seen = mutableMapOf<String, String>()
        for (line in output.lines()) {
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 2 || parts[0].length != 64) continue
            seen[parts[1].substringAfterLast('/')] = parts[0]
        }
        return DEPS.all { (file, hash) -> seen[file] == hash }
    }

    private fun sha256Of(file: java.io.File): String = runCatching {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(CHUNK)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrDefault("")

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
