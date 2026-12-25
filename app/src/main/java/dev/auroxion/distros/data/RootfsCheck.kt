package dev.auroxion.distros.data

import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

enum class Tri { Ok, Fail, Unknown }

data class CheckLine(val title: String, val state: Tri, val detail: String)

/**
 * The checks frame 05 shows before the hand-off: rootfs layout, architecture,
 * init, zygone unit. They are read out of the tarball itself, streaming, with
 * nothing extracted and nothing written.
 *
 * A gzip tarball can be listed here. An xz one cannot: Android has no lzma in
 * the standard library, so the frame says so instead of pretending.
 */
object RootfsCheck {

    private val INIT_PATHS = setOf(
        "sbin/init", "usr/sbin/init", "init", "sbin/openrc-init", "usr/lib/systemd/systemd", "lib/systemd/systemd",
    )

    fun inspect(file: File): List<CheckLine> = runCatching { scan(file) }
        .getOrElse { e -> listOf(CheckLine("Archive", Tri.Unknown, e.message ?: "the archive could not be read")) }

    private fun scan(file: File): List<CheckLine> {
        val raw = BufferedInputStream(file.inputStream(), 1 shl 16)
        raw.mark(8)
        val magic = ByteArray(6)
        val read = raw.read(magic)
        raw.reset()

        val stream: InputStream = when {
            read >= 2 && magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte() ->
                GZIPInputStream(raw, 1 shl 16)

            read >= 6 && magic[0] == 0xfd.toByte() && magic[1] == 0x37.toByte() ->
                return listOf(
                    CheckLine("Archive", Tri.Unknown, "xz-compressed: this app cannot list it without extracting it"),
                    CheckLine("Rootfs layout", Tri.Unknown, "not inspected"),
                    CheckLine("Architecture", Tri.Unknown, "not inspected"),
                    CheckLine("Init", Tri.Unknown, "not inspected"),
                    CheckLine("zygone unit", Tri.Unknown, "not inspected"),
                )

            else -> raw
        }

        var sawOsRelease = false
        var sawBin = false
        var initPath: String? = null
        var zygoneEntry: String? = null
        var machine: Int? = null
        var entries = 0

        val header = ByteArray(512)
        val head = ByteArray(20)

        while (true) {
            var filled = 0
            while (filled < 512) {
                val n = stream.read(header, filled, 512 - filled)
                if (n < 0) break
                filled += n
            }
            if (filled < 512) break
            if (header.all { it == 0.toByte() }) break

            val name = String(header, 0, 100, Charsets.UTF_8).substringBefore('\u0000')
            val prefix = String(header, 345, 155, Charsets.UTF_8).substringBefore('\u0000')
            val full = if (prefix.isBlank()) name else "$prefix/$name"
            val sizeField = String(header, 124, 12, Charsets.UTF_8).trim().trimEnd('\u0000')
            val size = sizeField.toLongOrNull(8) ?: 0L
            val type = header[156].toInt().toChar()

            entries++
            if (full.endsWith("etc/os-release")) sawOsRelease = true
            if (full.startsWith("usr/bin/") || full.startsWith("bin/") || full.startsWith("usr/sbin/") || full.startsWith("sbin/")) sawBin = true
            if (full in INIT_PATHS || full.endsWith("/sbin/init")) initPath = full
            if (full.contains("zygone")) zygoneEntry = full

            val dataBlocks = ((size + 511) / 512) * 512
            if (type == '0' && machine == null && (full.startsWith("usr/bin/") || full.startsWith("bin/"))) {
                // Read the ELF header of the first program we meet, then keep streaming.
                var got = 0
                val take = minOf(20L, size).toInt()
                while (got < take) {
                    val n = stream.read(head, got, take - got)
                    if (n < 0) break
                    got += n
                }
                if (got >= 20 && head[0] == 0x7f.toByte() && head[1] == 'E'.code.toByte()) {
                    machine = (head[18].toInt() and 0xff) or ((head[19].toInt() and 0xff) shl 8)
                }
                val remaining = dataBlocks - got
                skip(stream, remaining)
            } else {
                skip(stream, dataBlocks)
            }
        }

        val archName = when (machine) {
            0xB7 -> "aarch64"
            0x28 -> "arm"
            0x3E -> "x86_64"
            0x03 -> "x86"
            else -> null
        }
        val wanted = Feeds.deviceArch()
        val archLine = when {
            archName == null -> CheckLine("Architecture", Tri.Unknown, "no program found to read; this phone needs $wanted")
            archName == wanted -> CheckLine("Architecture", Tri.Ok, "$archName, which is this phone")
            else -> CheckLine("Architecture", Tri.Fail, "the archive holds $archName; this phone needs $wanted")
        }

        return listOf(
            CheckLine("Archive", Tri.Ok, "$entries entries, listed without extracting"),
            CheckLine(
                "Rootfs layout",
                if (sawOsRelease && sawBin) Tri.Ok else Tri.Fail,
                if (sawOsRelease && sawBin) "etc/os-release and a bin tree are present"
                else "missing " + listOfNotNull(
                    "etc/os-release".takeUnless { sawOsRelease },
                    "a bin tree".takeUnless { sawBin },
                ).joinToString(" and "),
            ),
            archLine,
            CheckLine(
                "Init",
                if (initPath != null) Tri.Ok else Tri.Fail,
                initPath ?: "no init found at /sbin/init or /usr/lib/systemd/systemd",
            ),
            CheckLine(
                "zygone unit",
                if (zygoneEntry != null) Tri.Ok else Tri.Unknown,
                zygoneEntry ?: "no zygone unit in the archive; the desktop still connects once the container binds /run/zygone",
            ),
        )
    }

    private fun skip(stream: InputStream, count: Long) {
        var left = count
        val scratch = ByteArray(1 shl 14)
        while (left > 0) {
            val n = stream.read(scratch, 0, minOf(scratch.size.toLong(), left).toInt())
            if (n < 0) return
            left -= n
        }
    }
}
