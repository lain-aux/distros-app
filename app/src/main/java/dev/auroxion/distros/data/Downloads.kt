package dev.auroxion.distros.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The hand-off. This app never extracts a rootfs: it saves the tarball where
 * Droidspaces looks for it and asks Droidspaces to install it.
 *
 * Droidspaces' findDownloaded() resolves a bare file name against MediaStore's
 * Downloads collection by DISPLAY_NAME, so the row has to exist under exactly
 * the name we pass in the intent.
 */
object Downloads {

    fun fileNameFor(entry: FeedEntry): String {
        val ext = if (entry.downloadUrl.endsWith(".tar.gz")) ".tar.gz" else ".tar.xz"
        val base = "${entry.name} ${entry.author}"
            .replace(Regex("[^A-Za-z0-9._-]"), "-")
            .replace(Regex("-{2,}"), "-")
            .trim('-')
            .ifBlank { "rootfs" }
        val stamp = entry.buildDate.ifBlank { "build" }.replace(Regex("[^A-Za-z0-9._-]"), "-")
        val arch = entry.architecture.ifBlank { "unknown" }.replace(Regex("[^A-Za-z0-9._-]"), "-")
        // The whole name has to be one Droidspaces can look up by DISPLAY_NAME:
        // no slashes, nothing a path would eat.
        return "$base-$arch-$stamp$ext".replace(Regex("[^A-Za-z0-9._-]"), "-")
    }

    /** Copy a finished download into the public Downloads folder. */
    suspend fun publish(context: Context, displayName: String, source: File): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val resolver = context.contentResolver
                val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
                resolver.delete(
                    collection,
                    "${MediaStore.Downloads.DISPLAY_NAME}=?",
                    arrayOf(displayName),
                )
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/gzip")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(collection, values) ?: return@runCatching false
                resolver.openOutputStream(uri)?.use { out ->
                    source.inputStream().use { input -> input.copyTo(out) }
                } ?: return@runCatching false
                resolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                    null,
                    null,
                )
                true
            }.getOrDefault(false)
        }

    fun installed(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(Ds.PACKAGE, 0)
        true
    }.getOrDefault(false)

    /**
     * Droidspaces exports MainActivity but declares no intent filter for
     * INSTALL_ROOTFS, so this has to be an explicit intent. It is the same
     * action and extra its own download service uses.
     */
    fun handOff(context: Context, fileName: String): Boolean = runCatching {
        val intent = Intent(Ds.ACTION_INSTALL_ROOTFS).apply {
            setClassName(Ds.PACKAGE, Ds.MAIN_ACTIVITY)
            putExtra(Ds.EXTRA_ROOTFS_FILE, fileName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    fun openDroidspaces(context: Context): Boolean = runCatching {
        val intent = context.packageManager.getLaunchIntentForPackage(Ds.PACKAGE)
            ?: return@runCatching false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    fun contentUriFor(fileName: String): Uri =
        Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, fileName)
}
