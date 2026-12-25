package dev.auroxion.distros.shortcut

import android.os.Bundle
import androidx.activity.ComponentActivity
import dev.auroxion.distros.service.LaunchService
import android.content.Intent

/**
 * The shortcut's landing point: no layout, no window, no frame to see.
 * It hands the work to the launch service and finishes in the same frame.
 */
class TrampolineActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val name = intent.getStringExtra(EXTRA_NAME).orEmpty()
        if (name.isNotBlank()) {
            // A shortcut opens the starting activity, which starts the distro and
            // shows the one small box with the words "Starting Distro" until the
            // desktop is up. This activity itself still draws nothing, so there is
            // no window to flash before that.
            startActivity(
                Intent(this, StartingActivity::class.java)
                    .putExtra(StartingActivity.EXTRA_NAME, name)
                    .putExtra(
                        StartingActivity.EXTRA_STRAIGHT_IN,
                        intent.getBooleanExtra(EXTRA_STRAIGHT_IN, false),
                    )
            )
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        const val ACTION_LAUNCH = "dev.auroxion.distros.action.SHORTCUT_LAUNCH"
        const val EXTRA_NAME = "name"
        const val EXTRA_STRAIGHT_IN = "straight_in"
    }
}
