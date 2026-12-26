package dev.auroxion.distros.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * zygone, owned by this app.
 *
 * zygone's own releases ship a Magisk/KernelSU module zip, and the module does
 * three things: it moves `bin/zygone` (or `bin/zygone-armhf` for a 32-bit
 * kernel) to /data/local/zygone/bin/zygone, it starts the daemon at boot from
 * post-fs-data.sh, and its uninstall script stops the daemon and deletes
 * /data/local/zygone. It carries no sepolicy, no rc file and no library: the
 * program is standalone, needs root, and makes its own guest folder.
 *
 * So the app can own it honestly: it takes the same binary out of the release
 * zip, puts it at the same path, starts the daemon itself and keeps it running
 * from its own boot receiver. Nothing about the module is needed to run it.
 */
object ZygoneManager {

    private const val API = "https://api.github.com/repos/ravindu644/zygone/releases/latest"
    private const val SHA_ASSET = "SHA256SUMS"

    data class Release(
        val tag: String,
        val version: String,
        val zipUrl: String,
        val zipName: String,
        val shaUrl: String?,
        val pageUrl: String,
        val sizeBytes: Long,
    )

    data class InstallResult(val version: String?, val error: String? = null)

    /** The version the installed program reports about itself. */
    suspend fun installedVersion(): String? {
        if (!Zy.present()) return null
        val out = Shell.su("${Zy.BIN} help", 15_000).output
        return Regex("Zygone v([0-9][^ ,\\n]*)").find(out)?.groupValues?.get(1)
    }

    suspend fun latestRelease(): Release = withContext(Dispatchers.IO) {
        // On IO: this used to run on the caller's dispatcher, which is the main
        // thread, and Android throws NetworkOnMainThreadException for that with no
        // message at all. That is where "Could not read the release: null" came from.
        val body = Reasons.get(API, "application/vnd.github+json")
        val o = runCatching { JSONObject(body) }.getOrElse {
            throw IOException("GitHub answered with something that is not a release: ${body.take(120)}")
        }
        val tag = o.optString("tag_name")
        val page = o.optString("html_url", "https://github.com/ravindu644/zygone/releases")
        val assets = o.optJSONArray("assets")
            ?: throw IOException("${tag.ifBlank { "The latest release" }} lists no assets")
        var zip: JSONObject? = null
        var sha: String? = null
        val names = mutableListOf<String>()
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val name = a.optString("name")
            names += name
            when {
                name == SHA_ASSET -> sha = a.optString("browser_download_url")
                name.startsWith("zygone-v") && name.endsWith(".zip") -> zip = a
            }
        }
        val chosen = zip ?: throw IOException(
            "${tag.ifBlank { "The latest release" }} has no zygone-v*.zip to take the program from. " +
                "It carries: ${names.joinToString(", ").ifBlank { "nothing" }}."
        )
        Release(
            tag = tag,
            version = tag.removePrefix("v"),
            zipUrl = chosen.optString("browser_download_url"),
            zipName = chosen.optString("name"),
            shaUrl = sha,
            pageUrl = page,
            sizeBytes = chosen.optLong("size"),
        )
    }

    /**
     * Download, verify against the release's own SHA256SUMS, take the program
     * out of the zip, and put it where the contract says it lives. Then stop the
     * old daemon and start the new one: zygone's own installer says a rename and
     * a restart are enough, no reboot.
     */
    suspend fun installOrUpdate(release: Release, cacheDir: File, onStage: (String) -> Unit): InstallResult =
        withContext(Dispatchers.IO) {
            try {
                onStage("Downloading ${release.zipName}")
                val zip = File(cacheDir, "zygone.zip")
                download(release.zipUrl, zip)

                if (release.shaUrl != null) {
                    onStage("Verifying the checksum")
                    val sums = Reasons.get(release.shaUrl)
                    val expected = sums.lineSequence()
                        .map { it.trim().split(Regex("\\s+")) }
                        .firstOrNull { it.size >= 2 && it.last() == release.zipName }
                        ?.firstOrNull()
                    if (expected != null) {
                        val actual = sha256(zip)
                        if (!actual.equals(expected, ignoreCase = true)) {
                            zip.delete()
                            return@withContext InstallResult(null, "The download's SHA-256 did not match ${SHA_ASSET}. Nothing was replaced.")
                        }
                    }
                }

                installZip(zip, cacheDir, onStage)
            } catch (t: Throwable) {
                InstallResult(null, t.message ?: "The update stopped")
            }
        }

    /**
     * The install steps, shared by the bundled zip and a downloaded one: take the
     * two programs out, let zygone's own `help` decide which runs on this kernel,
     * refuse a downgrade that loses the start verb, write it, restart the daemon.
     */
    private suspend fun installZip(zip: File, cacheDir: File, onStage: (String) -> Unit): InstallResult {
            onStage("Taking the program out of the zip")
            val extracted = File(cacheDir, "zygone.bin")
            val extracted32 = File(cacheDir, "zygone-armhf.bin")
            extractBinaries(zip, extracted, extracted32)
            zip.delete()
            if (!extracted.exists() && !extracted32.exists()) {
                return InstallResult(null, "The zip holds no bin/zygone. Nothing was replaced.")
            }

            // Which one runs on this kernel is zygone's own test: the 64-bit
            // program answers on a 64-bit kernel, the armhf one where it does not.
            onStage("Choosing the program this kernel runs")
            val install = Shell.su(
                "mkdir -p ${Zy.HOME}/bin && " +
                    "cp '${extracted.absolutePath}' /data/local/tmp/zygone.test64 2>/dev/null; " +
                    "cp '${extracted32.absolutePath}' /data/local/tmp/zygone.test32 2>/dev/null; " +
                    "chmod 0755 /data/local/tmp/zygone.test64 /data/local/tmp/zygone.test32 2>/dev/null; " +
                    "if /data/local/tmp/zygone.test64 help >/dev/null 2>&1; then PICK=/data/local/tmp/zygone.test64; " +
                    "elif /data/local/tmp/zygone.test32 help >/dev/null 2>&1; then PICK=/data/local/tmp/zygone.test32; " +
                    "else PICK=; fi; " +
                    "rm -f /data/local/tmp/zygone.test32; " +
                    "if [ -z \"${'$'}PICK\" ]; then rm -f /data/local/tmp/zygone.test64; echo 'nobinary'; exit 0; fi; " +
                    "OLD_START=0; if [ -x '${Zy.BIN}' ] && '${Zy.BIN}' help 2>/dev/null | grep -q '^  start'; then OLD_START=1; fi; " +
                    "NEW_START=0; if \"${'$'}PICK\" help 2>/dev/null | grep -q '^  start'; then NEW_START=1; fi; " +
                    "if [ \"${'$'}OLD_START\" = 1 ] && [ \"${'$'}NEW_START\" = 0 ]; then rm -f \"${'$'}PICK\"; echo 'kept-with-start'; exit 0; fi; " +
                    "mv -f \"${'$'}PICK\" '${Zy.BIN}' && chmod 0755 '${Zy.BIN}' && chown 0:0 '${Zy.BIN}' && echo replaced",
                90_000,
            )
            extracted.delete()
            extracted32.delete()
            if (install.output.contains("nobinary")) {
                return InstallResult(null, "Neither program in the zip runs on this kernel. Nothing was replaced.")
            }
            if (install.output.contains("kept-with-start")) {
                return InstallResult(
                    installedVersion(),
                    "Kept the zygone that is already installed: this release has no start verb, and the one on the phone does. " +
                        "`zygone start -n NAME` is the sequence that works here, so nothing was replaced.",
                )
            }
            if (!install.output.contains("replaced")) {
                return InstallResult(null, "Could not write ${Zy.BIN}: ${install.output.take(160)}")
            }

            onStage("Restarting the daemon")
            val wasRunning = Zy.status().daemonRunning
            Shell.su("${Zy.BIN} stop", 20_000)
            val daemon = if (wasRunning) Shell.su("${Zy.BIN} daemon", 30_000) else ShellResult(0, "daemon was not running")
            val version = installedVersion()
            if (wasRunning && !daemon.ok) {
                return InstallResult(
                    version,
                    "The new program is in place but its daemon did not start: ${daemon.output.take(160)}",
                )
            }
            return InstallResult(version)
    }

    /** The module zip this app carries. Installing from it never touches the network. */
    private const val BUNDLED = "zygone-module.zip"

    /** What is installed, said plainly: the version it reports and the hash of the file. */
    data class Installed(val version: String, val sha256: String)

    suspend fun installed(): Installed? {
        if (!Zy.present()) return null
        val version = installedVersion() ?: "unknown"
        val hash = Shell.su("sha256sum '${Zy.BIN}' 2>/dev/null | awk '{print \$1}'", 15_000).output.trim()
        return Installed(version, hash)
    }

    /**
     * Installs the zygone this app ships, out of its own assets.
     *
     * The app no longer fetches zygone from GitHub: the build it carries is the one
     * that works on this phone, and an update would silently replace it with an
     * upstream one that does not. A program already at the path is only replaced
     * when this is called explicitly; the launch path never installs over it.
     */
    suspend fun installBundled(context: android.content.Context, cacheDir: File, onStage: (String) -> Unit): InstallResult =
        withContext(Dispatchers.IO) {
            try {
                onStage("Taking the zygone this app carries")
                val zip = File(cacheDir, BUNDLED)
                context.assets.open(BUNDLED).use { input ->
                    zip.outputStream().use { out -> input.copyTo(out) }
                }
                installZip(zip, cacheDir, onStage)
            } catch (t: Throwable) {
                InstallResult(null, t.message ?: "The bundled install stopped")
            }
        }

    /** zygone's own uninstall, done by us: stop the daemon, then remove what it kept. */
    suspend fun remove(): String? {
        Shell.su("${Zy.BIN} stop", 20_000)
        val r = Shell.su("rm -rf ${Zy.HOME} && echo removed", 30_000)
        return if (r.output.contains("removed")) null else r.output.take(160)
    }

    suspend fun startDaemon(): ShellResult = Shell.su("${Zy.BIN} daemon", 30_000)

    private fun extractBinaries(zip: File, out64: File, out32: File) {
        ZipInputStream(zip.inputStream().buffered()).use { input ->
            var entry = input.nextEntry
            while (entry != null) {
                when {
                    entry.name == "bin/zygone" -> out64.outputStream().use { input.copyTo(it) }
                    entry.name == "bin/zygone-armhf" -> out32.outputStream().use { input.copyTo(it) }
                }
                input.closeEntry()
                entry = input.nextEntry
            }
        }
    }

    private suspend fun download(url: String, target: File) = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Distros/1.0 (Android)")
            setRequestProperty("Accept", "application/octet-stream")
        }
        val status = conn.responseCode
        if (status !in 200..299) {
            conn.disconnect()
            throw Reasons.HttpError(status, "", "The download answered HTTP $status")
        }
        conn.inputStream.use { input -> target.outputStream().use { input.copyTo(it) } }
        conn.disconnect()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
