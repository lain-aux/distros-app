package dev.auroxion.distros.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import dev.auroxion.distros.DistrosApp
import dev.auroxion.distros.MainActivity
import dev.auroxion.distros.R
import dev.auroxion.distros.data.Downloads
import dev.auroxion.distros.data.InstallStage
import dev.auroxion.distros.data.InstallState
import dev.auroxion.distros.data.Registry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * The install runs here, not in a screen, so leaving the app does not stop it
 * and the notification carries the same stage the screen shows.
 *
 * Nothing is extracted. The tarball is downloaded, hashed, saved into public
 * Downloads under the name Droidspaces will look up, and handed to Droidspaces'
 * own installer through its INSTALL_ROOTFS intent.
 */
class InstallService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DistrosApp.createChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            // Cancelling stops the work, and then says what it left behind rather
            // than leaving a stalled bar on the screen. The download is this app's
            // own file, so it goes; anything Droidspaces was already handed is not
            // ours to delete quietly.
            val id = intent.getStringExtra(EXTRA_ID).orEmpty()
            val distro = intent.getStringExtra(EXTRA_DISTRO) ?: "the distro"
            val was = id.takeIf { it.isNotBlank() }?.let { Registry.installs.value[it] }
            job?.cancel()
            job = null

            val partial = File(File(cacheDir, "rootfs"), "download.bin")
            val hadPartial = partial.exists()
            if (hadPartial) partial.delete()

            if (was != null) {
                val left = buildString {
                    append("Stopped at ${was.stage.label}.\n\n")
                    when (was.stage) {
                        InstallStage.Download, InstallStage.Verify ->
                            append(if (hadPartial) "The partial download was deleted; nothing was handed to Droidspaces." else "Nothing was downloaded yet.")
                        InstallStage.Save ->
                            append("The file may already be in Downloads; it is yours to delete. Nothing was handed to Droidspaces.")
                        InstallStage.HandOff ->
                            append("The hand-off had started, so Droidspaces may already hold a container called ${was.distro}. " +
                                "This app does not remove it quietly: check Droidspaces, and uninstall it here if it appears.")
                    }
                }
                Registry.install(
                    was.copy(
                        percent = was.percent,
                        detail = "Stopped",
                        failure = left,
                        finished = true,
                    )
                )
            }
            notify(buildNotification(distro, "Install stopped", 0, id, done = true, failed = true))
            stopSelf()
            return START_NOT_STICKY
        }

        val id = intent?.getStringExtra(EXTRA_ID) ?: return START_NOT_STICKY
        val distro = intent.getStringExtra(EXTRA_DISTRO) ?: "the distro"
        val url = intent.getStringExtra(EXTRA_URL) ?: return START_NOT_STICKY
        val sha = intent.getStringExtra(EXTRA_SHA256).orEmpty()
        val fileName = intent.getStringExtra(EXTRA_FILE_NAME) ?: return START_NOT_STICKY
        val sizeBytes = intent.getLongExtra(EXTRA_SIZE, 0L)

        startForeground(NOTIFICATION_ID, buildNotification(distro, "Starting the download", 0, id))

        job = scope.launch {
            var temp: File? = null
            try {
                val dir = File(cacheDir, "rootfs")
                dir.mkdirs()
                temp = File(dir, "download.bin")

                Registry.install(
                    InstallState(
                        id, distro, InstallStage.Download, 0f, "Connecting", fileName,
                        url = url, sha256 = sha, sizeBytes = sizeBytes,
                    )
                )

                val digest = MessageDigest.getInstance("SHA-256")
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = true
                }
                if (conn.responseCode !in 200..299) error("The download answered HTTP ${conn.responseCode}")
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: sizeBytes
                var done = 0L
                var lastPercent = -1

                conn.inputStream.use { input ->
                    temp.outputStream().use { out ->
                        val buffer = ByteArray(1 shl 16)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            done += n
                            val percent = if (total > 0) ((done * 100) / total).toInt() else 0
                            if (percent != lastPercent) {
                                lastPercent = percent
                                val mb = done / (1024.0 * 1024.0)
                                val totalMb = total / (1024.0 * 1024.0)
                                val detail = if (total > 0) "%.1f of %.1f MB".format(mb, totalMb) else "%.1f MB".format(mb)
                                Registry.install(InstallState(id, distro, InstallStage.Download, percent / 100f, detail, fileName))
                                notify(buildNotification(distro, "Downloading, $percent%", percent, id))
                            }
                        }
                    }
                }
                conn.disconnect()

                Registry.install(InstallState(id, distro, InstallStage.Verify, 1f, "Hashing the file", fileName))
                notify(buildNotification(distro, "Verifying SHA-256", 100, id))

                if (sha.isNotBlank()) {
                    val actual = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actual.equals(sha, ignoreCase = true)) {
                        temp.delete()
                        fail(id, distro, "The SHA-256 did not match. The file was not handed to Droidspaces.", fileName)
                        return@launch
                    }
                }

                Registry.install(InstallState(id, distro, InstallStage.Save, 1f, "Saving to Downloads", fileName))
                notify(buildNotification(distro, "Saving to Downloads", 100, id))
                val saved = Downloads.publish(this@InstallService, fileName, temp)
                temp.delete()
                if (!saved) {
                    fail(id, distro, "Could not write to Downloads. Nothing was handed over.", fileName)
                    return@launch
                }

                Registry.install(InstallState(id, distro, InstallStage.HandOff, 1f, "Opening Droidspaces", fileName))
                notify(buildNotification(distro, "Handing to Droidspaces", 100, id))
                val handed = Downloads.handOff(this@InstallService, fileName)
                if (!handed) {
                    fail(
                        id,
                        distro,
                        "Droidspaces did not accept the hand-off. The tarball is in Downloads as $fileName; open Droidspaces and install it from there.",
                        fileName,
                    )
                    return@launch
                }

                Registry.install(
                    InstallState(id, distro, InstallStage.HandOff, 1f, "Droidspaces has the file", fileName, finished = true)
                )
                notify(buildNotification(distro, "Handed to Droidspaces", 100, id, done = true))
            } catch (t: Throwable) {
                temp?.delete()
                fail(id, distro, t.message ?: "The install stopped", fileName)
            } finally {
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun fail(id: String, distro: String, reason: String, fileName: String?) {
        Registry.install(
            InstallState(id, distro, InstallStage.Verify, 0f, "Stopped", fileName, failure = reason)
        )
        notify(buildNotification(distro, reason, 0, id, failed = true))
    }

    private fun notify(notification: Notification) {
        runCatching {
            androidx.core.app.NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(
        distro: String,
        line: String,
        percent: Int,
        id: String,
        done: Boolean = false,
        failed: Boolean = false,
    ): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val cancel = PendingIntent.getService(
            this,
            1,
            Intent(this, InstallService::class.java)
                .setAction(ACTION_CANCEL)
                .putExtra(EXTRA_ID, id)
                .putExtra(EXTRA_DISTRO, distro),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, DistrosApp.CHANNEL_INSTALLS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(distro)
            .setContentText(line)
            .setContentIntent(open)
            .setOngoing(!done && !failed)
            .setOnlyAlertOnce(true)
            .apply {
                if (!done && !failed) {
                    setProgress(100, percent, percent == 0)
                    addAction(0, "Cancel", cancel)
                }
            }
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "dev.auroxion.distros.INSTALL"
        const val ACTION_CANCEL = "dev.auroxion.distros.INSTALL_CANCEL"
        const val EXTRA_ID = "id"
        const val EXTRA_DISTRO = "distro"
        const val EXTRA_URL = "url"
        const val EXTRA_SHA256 = "sha256"
        const val EXTRA_FILE_NAME = "file_name"
        const val EXTRA_SIZE = "size"
        private const val NOTIFICATION_ID = 4201

        fun start(
            context: Context,
            id: String,
            distro: String,
            url: String,
            sha256: String,
            fileName: String,
            sizeBytes: Long,
        ) {
            val intent = Intent(context, InstallService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_ID, id)
                putExtra(EXTRA_DISTRO, distro)
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_SHA256, sha256)
                putExtra(EXTRA_FILE_NAME, fileName)
                putExtra(EXTRA_SIZE, sizeBytes)
            }
            context.startForegroundService(intent)
        }
    }
}
