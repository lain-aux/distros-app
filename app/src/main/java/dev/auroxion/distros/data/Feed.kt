package dev.auroxion.distros.data

import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

data class FeedEntry(
    val name: String,
    val author: String,
    val distro: String,
    val description: String,
    val architecture: String,
    val downloadUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val buildDate: String,
    val feedName: String,
    val feedUrl: String,
)

/**
 * rootfs.json as Droidspaces reads it: an array of objects with name, author,
 * distro, description, architecture, download_url, sha256, size_bytes and
 * build_date. Droidspaces' own parser ignores sha256, so verification is this
 * app's job.
 */
object Feeds {

    const val OFFICIAL_URL =
        "https://github.com/Droidspaces/Droidspaces-rootfs-builder/raw/refs/heads/main/rootfs.json"
    const val OFFICIAL_NAME = "Droidspaces Official"

    /** The architecture string the feed uses for this phone. */
    fun deviceArch(): String = when (Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a") {
        "arm64-v8a" -> "aarch64"
        "armeabi-v7a", "armeabi" -> "armhf"
        "x86_64" -> "x86_64"
        "x86" -> "x86"
        else -> "aarch64"
    }

    suspend fun fetch(url: String, feedName: String): List<FeedEntry> = withContext(Dispatchers.IO) {
        require(url.startsWith("https://", ignoreCase = true)) { "A feed must be https" }
        val body = Reasons.get(url, "application/vnd.github+json")
        val entries = runCatching { parse(body, feedName, url) }.getOrElse {
            throw java.io.IOException(
                "$feedName did not answer with a rootfs.json: ${body.take(80).replace('\n', ' ')}"
            )
        }
        if (entries.isEmpty()) {
            throw java.io.IOException("$feedName lists no builds at all")
        }
        entries
    }

    fun parse(body: String, feedName: String, feedUrl: String): List<FeedEntry> {
        val arr = JSONArray(body)
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("download_url", "")
                if (url.isBlank()) continue
                add(
                    FeedEntry(
                        name = o.optString("name", "Unnamed build"),
                        author = o.optString("author", feedName),
                        distro = o.optString("distro", o.optString("name", "")),
                        description = o.optString("description", ""),
                        architecture = o.optString("architecture", ""),
                        downloadUrl = url,
                        sha256 = o.optString("sha256", ""),
                        sizeBytes = o.optLong("size_bytes", 0L),
                        buildDate = o.optString("build_date", ""),
                        feedName = feedName,
                        feedUrl = feedUrl,
                    )
                )
            }
        }
    }

    fun forDevice(entries: List<FeedEntry>): List<FeedEntry> {
        val arch = deviceArch()
        return entries.filter { it.architecture.isBlank() || it.architecture == arch }
    }
}
