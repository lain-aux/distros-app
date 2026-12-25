package dev.auroxion.distros.shortcut

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.auroxion.distros.data.DistroLook
import dev.auroxion.distros.data.Ds
import dev.auroxion.distros.data.Registry
import dev.auroxion.distros.data.Zy
import dev.auroxion.distros.service.LaunchService
import dev.auroxion.distros.ui.AppLoading
import dev.auroxion.distros.ui.screens.LogSheet
import dev.auroxion.distros.ui.theme.DistrosTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What a home-screen shortcut opens: one small box, centred, with the loading
 * indicator and the words "Starting Distro". It closes itself the moment the
 * desktop is up.
 *
 * The activity is singleTop, and onNewIntent re-reads the distro from the new
 * intent and resets everything to it: a second shortcut tapped while this one is
 * on screen must land on its own distro, never keep the previous one's state.
 *
 * If another distro is running, it asks first and names the one that will be
 * stopped. Declining starts nothing and stops nothing.
 */
@OptIn(ExperimentalMaterial3Api::class)
class StartingActivity : ComponentActivity() {

    /** The distro this screen is about right now, replaced by each new intent. */
    private var target = mutableStateOf("")
    private var straightIn = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        target.value = intent.getStringExtra(EXTRA_NAME).orEmpty()
        straightIn.value = intent.getBooleanExtra(EXTRA_STRAIGHT_IN, false)
        if (target.value.isBlank()) {
            finish()
            return
        }
        setContent {
            DistrosTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    val name = target.value
                    var starting by remember(name) { mutableStateOf(false) }
                    var pendingOther by remember(name) { mutableStateOf<String?>(null) }
                    var asked by remember(name) { mutableStateOf(false) }
                    var failed by remember(name) { mutableStateOf<String?>(null) }
                    var showLogs by remember(name) { mutableStateOf(false) }
                    val launches by Registry.launches.collectAsState()
                    val state = launches[name]
                    val up = state != null && state.finished && state.failure == null

                    // Ask before stopping somebody else's desktop.
                    LaunchedEffect(name) {
                        if (asked) return@LaunchedEffect
                        asked = true
                        val other = withContext(Dispatchers.IO) {
                            runCatching {
                                Ds.show()?.running?.firstOrNull { it.name != name }?.name
                            }.getOrNull()
                        }
                        if (other != null) pendingOther = DistroLook.displayName(other)
                        else {
                            starting = true
                            LaunchService.open(this@StartingActivity, name, straightIn.value)
                        }
                    }

                    LaunchedEffect(up) {
                        if (up) finish()
                    }

                    LaunchedEffect(state?.failure) {
                        val reason = state?.failure?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
                        val live = withContext(Dispatchers.IO) {
                            runCatching { Ds.guestLive(name, Zy.status().daemonRunning) }.getOrNull() == true
                        }
                        if (live) finish() else failed = reason
                    }

                    val other = pendingOther
                    if (other != null) {
                        AlertDialog(
                            onDismissRequest = { finish() },
                            title = { Text("$other is running") },
                            text = {
                                Text(
                                    "Starting $name stops $other. Only one desktop runs at a time: " +
                                        "its container is stopped first, and anything open in it closes.",
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    pendingOther = null
                                    starting = true
                                    LaunchService.open(this@StartingActivity, name, straightIn.value)
                                }) { Text("Start $name") }
                            },
                            dismissButton = {
                                TextButton(onClick = { finish() }) { Text("Cancel") }
                            },
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val shown = DistroLook.displayName(name)
                        Box(
                            modifier = Modifier
                                .widthIn(max = 280.dp)
                                .height(220.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            AnimatedContent(
                                targetState = failed != null,
                                transitionSpec = { fadeIn() togetherWith fadeOut() },
                                label = "starting-box",
                            ) { isFailed ->
                                if (isFailed) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center,
                                    ) {
                                        Icon(
                                            Icons.Filled.Warning,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(44.dp),
                                        )
                                        Spacer(Modifier.height(20.dp))
                                        Text(
                                            "Something went wrong",
                                            style = MaterialTheme.typography.titleLarge,
                                            textAlign = TextAlign.Center,
                                        )
                                        Spacer(Modifier.height(20.dp))
                                        Button(
                                            onClick = { showLogs = true },
                                            shape = RoundedCornerShape(50),
                                        ) { Text("View logs") }
                                    }
                                } else {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center,
                                    ) {
                                        AppLoading(size = 44.dp, color = MaterialTheme.colorScheme.primary)
                                        Spacer(Modifier.height(20.dp))
                                        Text(
                                            "Starting Distro",
                                            style = MaterialTheme.typography.titleLarge,
                                            textAlign = TextAlign.Center,
                                        )
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            shown,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (showLogs) {
                        ModalBottomSheet(onDismissRequest = { showLogs = false }) {
                            LogSheet(name = name, failure = failed, onCopied = {})
                            Column(
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Button(
                                    onClick = {
                                        startActivity(
                                            Intent(this@StartingActivity, dev.auroxion.distros.MainActivity::class.java)
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                                        )
                                        finish()
                                    },
                                    shape = RoundedCornerShape(50),
                                ) { Text("Open Distros") }
                            }
                        }
                    }
                }
            }
        }
    }

    /** A second shortcut tapped while this one is on screen: the new intent wins. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val next = intent.getStringExtra(EXTRA_NAME).orEmpty()
        if (next.isBlank()) return
        // Re-target: the screen is rebuilt for the new distro, so nothing of the
        // previous one's state survives.
        target.value = next
        straightIn.value = intent.getBooleanExtra(EXTRA_STRAIGHT_IN, false)
    }

    companion object {
        const val EXTRA_NAME = "name"
        const val EXTRA_STRAIGHT_IN = "straight_in"
    }
}
