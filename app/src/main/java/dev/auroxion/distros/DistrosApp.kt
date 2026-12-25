package dev.auroxion.distros

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build

class DistrosApp : Application() {

    override fun onCreate() {
        dev.auroxion.distros.data.Journal.attach(java.io.File(filesDir, "launch-journal.log"))
        dev.auroxion.distros.data.Registry.attach(java.io.File(filesDir, "last-launch-failure.json"))
        dev.auroxion.distros.data.SessionLog.attach(java.io.File(filesDir, "zygone-session-start.txt"))
        dev.auroxion.distros.data.DesktopSupport.attach(java.io.File(filesDir, "desktop-support.txt"))
        dev.auroxion.distros.data.DistroLook.attach(getSharedPreferences("distros", 0))
        super.onCreate()
        createChannels(this)
    }

    companion object {
        const val CHANNEL_INSTALLS = "installs"
        const val CHANNEL_LAUNCH = "launch"

        fun createChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_INSTALLS,
                    "Installs",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { description = "Downloading and handing a rootfs to Droidspaces" }
            )
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_LAUNCH,
                    "Launches",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply { description = "Starting a container and waiting for its desktop" }
            )
        }
    }
}
