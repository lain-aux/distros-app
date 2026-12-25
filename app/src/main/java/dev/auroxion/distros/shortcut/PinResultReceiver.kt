package dev.auroxion.distros.shortcut

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.auroxion.distros.data.Journal

/**
 * What the system says back about a pin request: accepted or refused. Android
 * delivers it only when the launcher implements the callback, so a missing line
 * here means the launcher took the request and said nothing, which is worth
 * knowing too.
 */
class PinResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val name = intent.getStringExtra(EXTRA_NAME).orEmpty()
        val accepted = intent.getBooleanExtra(EXTRA_PIN_ACCEPTED, false)
        Journal.record(
            "pin shortcut for '$name': the system answered " + if (accepted) "accepted" else "refused",
            0,
            "",
        )
    }

    companion object {
        const val ACTION_PIN_RESULT = "dev.auroxion.distros.PIN_RESULT"
        const val EXTRA_NAME = "name"
        const val EXTRA_PIN_ACCEPTED = "android.intent.extra.shortcut.ACCEPTED"
    }
}
