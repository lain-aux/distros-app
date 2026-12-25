package dev.auroxion.distros.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.auroxion.distros.data.Ds
import dev.auroxion.distros.data.Journal
import dev.auroxion.distros.data.LaunchStage
import dev.auroxion.distros.data.Zy
import dev.auroxion.distros.data.Registry
import dev.auroxion.distros.ui.ScreenScaffold
import dev.auroxion.distros.ui.StageRow
import dev.auroxion.distros.ui.StageState
import dev.auroxion.distros.ui.StateCard
import dev.auroxion.distros.ui.AppLoading
import dev.auroxion.distros.ui.CopyLogButton
import dev.auroxion.distros.ui.nav.NavEnv
import kotlinx.coroutines.launch

/** What the current stage is doing, in words, for the one line under the button. */
private fun LaunchStage.plain(): String = when (this) {
    LaunchStage.Preflight -> "checking root and Droidspaces"
    LaunchStage.Clear -> "clearing the last session"
    LaunchStage.Zygone -> "preparing zygone"
    LaunchStage.Daemon -> "starting zygone's daemon"
    LaunchStage.Start -> "starting the container"
    LaunchStage.Desktop -> "starting the desktop"
    LaunchStage.Show -> "waiting for zygone"
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LaunchingScreen(env: NavEnv, name: String) {
    val launches by Registry.launches.collectAsState()
    val settings by env.vm.settings.collectAsState()
    val state = launches[name]
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    ScreenScaffold(
        env = env,
        title = "Launching $name",
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (state == null) {
                StateCard(
                    title = "Nothing is launching yet",
                    body = "This screen shows a launch while one runs. Start $name and its stages appear here.",
                )
                Button(
                    onClick = {
                        Registry.clearLaunch(name)
                        env.vm.launchContainer(name, env.vm.settings.value.replaceDesktopByDefault, "launch screen, $name")
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(26.dp),
                ) { Text("Start $name") }
                OutlinedButton(
                    onClick = { env.nav.pop() },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(50),
                ) { Text("Back") }
                return@Column
            }

            val running = !state.finished && state.failure == null
            val showStages = settings.showLaunchDetails || state.failure != null

            // With the stage list hidden, the screen's resting state is the button
            // carrying the work: a spinner where its icon is, the words in it, and
            // one line under it saying what is happening now. A bare progress bar
            // with nothing written next to it is not a screen.
            if (running) {
                Button(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                    shape = RoundedCornerShape(28.dp),
                ) {
                    AppLoading()
                    Spacer(Modifier.width(12.dp))
                    Text("Starting $name...")
                }
                Text(
                    state.stage.plain(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                )
            }

            if (showStages) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(10.dp),
                    strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
                    progress = {
                        when {
                            state.finished && state.failure == null -> 1f
                            else -> (state.stage.ordinal + 1) / LaunchStage.entries.size.toFloat()
                        }
                    },
                )
                Spacer(Modifier.height(6.dp))
            }
            if (showStages) {
            LaunchStage.entries.forEach { stage ->
                // A stage is ticked only when its own work ran and succeeded.
                val stageState = when {
                    state.failure != null && stage == state.stage -> StageState.Failed
                    stage in state.completed -> StageState.Done
                    state.stage == stage -> StageState.Active
                    else -> StageState.Pending
                }
                StageRow(
                    label = stage.label,
                    detail = if (stage == state.stage) state.detail else "",
                    state = stageState,
                )
            }
            }

            // The probe found nothing to start: offer to install a graphical
            // environment instead of stopping here. A failure is still shown
            // above it; this is the path out of that failure.
            val noDesktop = (state.note.contains("no desktop found", ignoreCase = true) ||
                (state.failure?.contains("no desktop", ignoreCase = true) == true))
            if (noDesktop) DesktopInstallOffer(env, name)

            state.failure?.let { reason ->
                StateCard(
                    title = "It stopped",
                    body = reason,
                    container = MaterialTheme.colorScheme.errorContainer,
                )
                FilledTonalButton(
                    onClick = {
                        dev.auroxion.distros.data.Registry.clearLaunch(name)
                        env.vm.launchContainer(name, env.vm.settings.value.replaceDesktopByDefault, "launch screen, $name")
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(50),
                ) { Text("Retry") }
            }

            state.note.takeIf { it.isNotBlank() }?.let { note ->
                StateCard(
                    title = "What happened",
                    body = note,
                    container = MaterialTheme.colorScheme.secondaryContainer,
                )
            }

            if (showStages && !state.logTail.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Text(
                        state.logTail,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                    )
                }
            }

            if (state.failure != null || !state.logTail.isNullOrBlank()) {
                CopyLogButton(
                    onCopied = { scope.launch { snackbar.showSnackbar(it) } },
                ) {
                    buildString {
                        append("Distros: launching $name\n")
                        append("Stage: ${state.stage.label} (${state.detail})\n")
                        if (!state.failure.isNullOrBlank()) append("Failure: ${state.failure}\n")
                        if (state.note.isNotBlank()) append("Note: ${state.note}\n")
                        append("\nEvery command the app ran, in order, with its exit code and output:\n")
                        append(Journal.text().ifBlank { "(nothing recorded)" })
                        append("\n\nzygone status:\n")
                        append(Zy.status().text)
                        append("\n\nzygone's log, this session only (${Zy.LOG}):\n")
                        append(
                            Zy.logForSession(dev.auroxion.distros.data.SessionLog.baseline())
                                .ifBlank { "(empty)" }
                        )
                        append("\n\nWhat the container sees:\n")
                        append(runCatching { Ds.guestReport(name) }.getOrDefault("(the container did not answer)"))
                        append("\n\nThe container's own log (${Ds.logPath(name)}):\n")
                        append(state.logTail ?: "(nothing in it)")
                    }
                }
            }

            if (state.finished && state.failure == null) {
                StateCard(
                    title = "The desktop is up",
                    body = "zygone is showing it. The notification keeps Show desktop and Stop while it runs.",
                    container = MaterialTheme.colorScheme.secondaryContainer,
                )
            }

            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    env.vm.stopContainer(name)
                    Registry.clearLaunch(name)
                    env.nav.pop()
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(50),
            ) { Text("Stop the container") }
            FilledTonalButton(
                onClick = { env.nav.pop() },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(50),
            ) { Text("Back") }
        }
    }
}
