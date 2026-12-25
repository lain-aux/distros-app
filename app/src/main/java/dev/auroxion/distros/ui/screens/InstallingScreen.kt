package dev.auroxion.distros.ui.screens

import android.content.Intent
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.auroxion.distros.data.Downloads
import dev.auroxion.distros.data.InstallStage
import dev.auroxion.distros.data.Journal
import dev.auroxion.distros.service.InstallService
import dev.auroxion.distros.ui.CopyLogButton
import dev.auroxion.distros.ui.ScreenScaffold
import dev.auroxion.distros.ui.StageRow
import dev.auroxion.distros.ui.StageState
import dev.auroxion.distros.ui.StateCard
import dev.auroxion.distros.ui.nav.NavEnv
import kotlinx.coroutines.launch

@Composable
fun InstallingScreen(env: NavEnv, id: String) {
    val context = LocalContext.current
    val installs by dev.auroxion.distros.data.Registry.installs.collectAsState()
    val state = installs[id]
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    ScreenScaffold(
        env = env,
        title = state?.distro ?: "Installing",
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state == null) {
                StateCard(
                    title = "Nothing is running",
                    body = "This install has finished or was never started. Its result is in the notification and in the Library.",
                )
                return@Column
            }

            LinearProgressIndicator(
                progress = { if (state.finished || state.failure != null) 1f else state.percent },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp),
                strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
            )
            Spacer(Modifier.height(4.dp))

            InstallStage.entries.forEach { stage ->
                val current = state.stage
                val stageState = when {
                    state.failure != null && stage == current -> StageState.Failed
                    state.finished && stage.ordinal <= current.ordinal -> StageState.Done
                    stage.ordinal < current.ordinal -> StageState.Done
                    stage == current -> StageState.Active
                    else -> StageState.Pending
                }
                StageRow(
                    label = stage.label,
                    detail = if (stage == current) state.detail else "",
                    state = stageState,
                )
            }

            state.failure?.let { reason ->
                StateCard(
                    title = "It stopped",
                    body = reason,
                    container = MaterialTheme.colorScheme.errorContainer,
                )
                CopyLogButton(onCopied = { scope.launch { snackbar.showSnackbar(it) } }) {
                    buildString {
                        append("Distros: installing ${state.distro}\n")
                        append("Source: ${state.url.ifBlank { state.fileName ?: "unknown" }}\n")
                        append("sha256: ${state.sha256.ifBlank { "(none)" }}\n")
                        append("Stage: ${state.stage.label} (${state.detail})\n")
                        append("Failure: $reason\n")
                        append("\nEvery command the app ran, and what came back:\n")
                        append(Journal.text().ifBlank { "(nothing recorded)" })
                    }
                }
            }

            if (state.finished && state.fileName != null) {
                StateCard(
                    title = "Droidspaces has the file",
                    body = "Its installer is open on ${state.fileName}. Finish it there: that is where the rootfs is validated and the Android side is written. This app never extracts a rootfs.",
                    container = MaterialTheme.colorScheme.secondaryContainer,
                )
            }

            Spacer(Modifier.height(8.dp))
            when {
                state.finished -> {
                    Button(
                        onClick = { Downloads.openDroidspaces(context) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(50),
                    ) { Text("Open Droidspaces") }
                    FilledTonalButton(
                        onClick = {
                            dev.auroxion.distros.data.Registry.clearInstall(id)
                            env.nav.backToLibrary()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(50),
                    ) { Text("Done") }
                }
                state.failure != null -> {
                    Button(
                        onClick = { env.vm.retryInstall(state) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(50),
                        enabled = state.url.isNotBlank(),
                    ) { Text("Retry the install") }
                    FilledTonalButton(
                        onClick = {
                            dev.auroxion.distros.data.Registry.clearInstall(id)
                            env.nav.backToLibrary()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(50),
                    ) { Text("Back to the library") }
                }
                else -> {
                    FilledTonalButton(
                        onClick = {
                            context.startService(
                                Intent(context, InstallService::class.java)
                                    .setAction(InstallService.ACTION_CANCEL)
                                    .putExtra(InstallService.EXTRA_ID, id)
                                    .putExtra(InstallService.EXTRA_DISTRO, state.distro)
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(50),
                    ) { Text("Cancel") }
                    Text(
                        "It keeps going if you leave this screen; the notification carries the same stages.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
