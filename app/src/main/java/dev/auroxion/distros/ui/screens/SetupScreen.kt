package dev.auroxion.distros.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.auroxion.distros.data.Downloads
import dev.auroxion.distros.data.Registry
import dev.auroxion.distros.data.Shell
import dev.auroxion.distros.data.Zy
import dev.auroxion.distros.ui.ScreenScaffold
import dev.auroxion.distros.ui.SectionTitle
import dev.auroxion.distros.ui.StateCard
import dev.auroxion.distros.ui.nav.Dest
import dev.auroxion.distros.ui.nav.NavEnv
import kotlinx.coroutines.launch

@Composable
fun SetupScreen(env: NavEnv) {
    val vm = env.vm
    val preflight by vm.preflight.collectAsState()
    val installs by Registry.installs.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var zyCheck by remember { mutableStateOf<String?>(null) }
    val checking by vm.busy.collectAsState()

    ScreenScaffold(env = env, title = "Setup") { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Three things have to be true before a distro can reach the screen. Each one is checked here, and each one has its own fix.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (checking) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp))
                Text("Checking root, the backend and zygone", style = MaterialTheme.typography.bodySmall)
            }

            Prerequisite(
                title = "Root",
                ok = preflight.root,
                body = if (preflight.root) "A root shell answered." else "No root shell answered. Droidspaces and zygone both need one; grant it in Magisk, KernelSU or APatch.",
                action = "Ask for root again",
                onAction = { vm.refresh() },
            )

            Prerequisite(
                title = "Droidspaces backend",
                ok = preflight.droidspaces,
                body = if (preflight.droidspaces) {
                    "Version ${preflight.droidspacesVersion ?: "unknown"}. " +
                        if (preflight.requirementsMet) "Every required kernel probe passed."
                        else "Missing probes: ${preflight.missingProbes.joinToString(", ").ifBlank { "unknown" }}."
                } else {
                    "Nothing at /data/local/Droidspaces/bin/droidspaces. Install the Droidspaces app and let it set up its backend."
                },
                action = if (preflight.droidspaces) "Open Droidspaces" else "Open the Droidspaces download page",
                onAction = {
                    if (!Downloads.openDroidspaces(context)) {
                        runCatching {
                            context.startActivity(
                                android.content.Intent(
                                    android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse("https://github.com/ravindu644/Droidspaces-OSS/releases/latest"),
                                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                },
            )

            Prerequisite(
                title = "zygone module",
                ok = preflight.zygone,
                body = if (preflight.zygone) {
                    "Installed at ${Zy.BIN}, owned by this app. " + if (preflight.zygoneDaemon) "Its daemon is answering." else "Its daemon is not answering."
                } else {
                    "Nothing at ${Zy.BIN}. zygone is what turns the screen into a Wayland socket; this app installs its program from the current release."
                },
                action = when {
                    !preflight.zygone -> "Install zygone"
                    !preflight.zygoneDaemon -> "Start its daemon"
                    else -> "Check again"
                },
                onAction = {
                    when {
                        !preflight.zygone -> vm.installZygone()
                        !preflight.zygoneDaemon -> scope.launch {
                            Zy.startDaemon()
                            vm.refresh()
                        }
                        else -> vm.refresh()
                    }
                },
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { vm.refresh() }, shape = RoundedCornerShape(50)) { Text("Check everything") }
                FilledTonalButton(
                    onClick = { scope.launch { zyCheck = Zy.check() } },
                    shape = RoundedCornerShape(50),
                ) { Text("zygone check") }
            }

            zyCheck?.let { report ->
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                    Text(
                        report.ifBlank { "zygone check printed nothing." },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                    )
                }
            }

            val failures = installs.values.filter { it.failure != null }
            if (failures.isNotEmpty()) {
                SectionTitle("Failed installs")
                failures.forEach { failed ->
                    StateCard(
                        title = failed.distro,
                        body = failed.failure ?: "",
                        container = MaterialTheme.colorScheme.errorContainer,
                    )
                }
            }

            SectionTitle("Design system")
            StateCard(
                title = "See the tokens",
                body = "Colour roles, type scale, shapes and the motion rules this app uses.",
            )
            FilledTonalButton(
                onClick = { env.nav.push(Dest.DesignSystem) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(50),
            ) { Text("Open the design system") }

            Spacer(Modifier.height(24.dp))
            Text(
                "This phone reports ${preflight.deviceArch.ifBlank { "unknown" }}.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Prerequisite(
    title: String,
    ok: Boolean,
    body: String,
    action: String,
    onAction: () -> Unit,
) {
    StateCard(
        title = title,
        body = body,
        container = if (ok) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.errorContainer,
    ) {
        Row {
            Button(onClick = onAction, shape = RoundedCornerShape(50)) { Text(action) }
        }
    }
}
