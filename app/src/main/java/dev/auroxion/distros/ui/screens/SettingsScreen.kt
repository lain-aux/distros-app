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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.auroxion.distros.ui.ScreenScaffold
import dev.auroxion.distros.ui.SectionTitle
import dev.auroxion.distros.ui.StateCard
import dev.auroxion.distros.data.DsSource
import dev.auroxion.distros.ui.nav.Dest
import dev.auroxion.distros.ui.nav.NavEnv
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
fun SettingsScreen(env: NavEnv) {
    val vm = env.vm
    val zygone by vm.zygone.collectAsState()
    val preflight by vm.preflight.collectAsState()
    val settings by vm.settings.collectAsState()
    val dsSource by vm.dsSource.collectAsState()
    val scope = rememberCoroutineScope()
    val snackbar = androidx.compose.material3.SnackbarHostState()
    var dirDraft by remember(settings.dsDir) { mutableStateOf(settings.dsDir) }
    LaunchedEffect(Unit) { vm.loadDsSource() }

    ScreenScaffold(env = env, title = "Settings", snackbarHost = { androidx.compose.material3.SnackbarHost(snackbar) }) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionTitle("Launch")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Replace the desktop", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Off by default, and anyone can set it. On: zygone start gets -t, so it stops Android's UI and boots the container itself. Apps close, no calls or data, and Volume Down held for 5s brings Android back. The switch on a distro's own screen can override this for one launch, and the log says which one was used.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = settings.replaceDesktopByDefault,
                    onCheckedChange = { vm.setReplaceDesktopDefault(it) },
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Show launch details", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Off by default. A launch shows what it is doing, not the stage list. Turn this on to watch each stage, and the commands behind it, as they run. A failure is always shown, whatever this is set to.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = settings.showLaunchDetails,
                    onCheckedChange = { vm.setShowLaunchDetails(it) },
                )
            }

            SectionTitle("Droidspaces")
            Card(
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(20.dp)) {
                    Text("Which Droidspaces this app uses", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Preinstalled is the copy the Droidspaces app installed, at ${DsSource.INSTALLED_BIN}. " +
                            "Bundled is the copy this app carries, put wherever the path below says.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    DsSource.Mode.entries.forEach { mode ->
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = settings.dsSource == mode.id,
                                onClick = { vm.setDsSource(mode) },
                            )
                            Column(Modifier.weight(1f)) {
                                Text(mode.label, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    if (mode == DsSource.Mode.Installed) DsSource.INSTALLED_BIN
                                    else "the copy shipped in this app, at the path below",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = dirDraft,
                        onValueChange = { dirDraft = it },
                        label = { Text("Bundled copy's folder") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { vm.setDsDir(dirDraft) }) { Text("Use this folder") }
                        TextButton(onClick = {
                            vm.installBundledDs { error ->
                                scope.launch { snackbar.showSnackbar(error ?: "The bundled copy is in place") }
                            }
                        }) { Text("Place the bundled copy") }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Actually serving",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        dsSource.line,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        if (dsSource.daemonServing)
                            "droidspacesd pid ${dsSource.servingPid}, ${dsSource.servingVersion.ifBlank { "version not read" }}"
                        else "No daemon is serving. Starting one is what makes containers start in its own domain, which is what makes their network work.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (dsSource.mixed) {
                        Text(
                            "The selected binary and the serving one are different. Commands are refused until the daemon is moved onto the selected one: one binary, one daemon, never both.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    FilledTonalButton(
                        onClick = {
                            vm.restartDsDaemon { error ->
                                scope.launch {
                                    snackbar.showSnackbar(
                                        error ?: "The daemon now serves ${dsSource.path}. Containers keep running; only the command server restarted."
                                    )
                                }
                            }
                        },
                        shape = RoundedCornerShape(50),
                    ) { Text("Restart the daemon on this binary") }
                    Text(
                        "Switching stops the serving droidspacesd and starts one from the selected binary. Running containers are not stopped: the daemon serves commands, it does not hold containers up. While it restarts, commands wait for it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            SectionTitle("zygone")
            Card(
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(20.dp)) {
                    Text(
                        if (zygone.installed) "Version ${zygone.version ?: "unknown"}" else "Not installed",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        when {
                            !zygone.installed -> "This app installs zygone itself, out of its own assets, at /data/local/zygone/bin/zygone."
                            zygone.daemonRunning -> "The daemon is answering."
                            else -> "The daemon is not answering."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Spacer(Modifier.height(14.dp))
                    if (zygone.busy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Spacer(Modifier.height(6.dp))
                        Text(
                            zygone.stage ?: "Working",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(Modifier.height(12.dp))
                    }

                    zygone.sha256?.takeIf { it.isNotBlank() }?.let { hash ->
                        Text(
                            "sha256 $hash",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Text(
                        "Install replaces the program at /data/local/zygone/bin/zygone with the one this app carries, " +
                            "even when one is already there. Nothing else ever replaces it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!zygone.installed) {
                            Button(onClick = { vm.installZygone() }, shape = RoundedCornerShape(50), enabled = !zygone.busy) {
                                Text("Install zygone")
                            }
                        } else {
                            // No update action: the app carries the build that works on
                            // this phone, and this only reports what is in place.
                            Button(
                                onClick = { vm.checkZygoneNow() },
                                shape = RoundedCornerShape(50),
                                enabled = !zygone.busy,
                            ) {
                                Text("Check what is installed")
                            }
                            FilledTonalButton(
                                onClick = { vm.startZygoneDaemon() },
                                shape = RoundedCornerShape(50),
                                enabled = !zygone.busy && !zygone.daemonRunning,
                            ) { Text("Start daemon") }
                        }
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Try virpipe on the software device, next launch", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Off by default. One launch keeps mesa's software EGL device and forces the virpipe driver on top of it, over the socket in the container. If the desktop reports virgl, the GPU is drawing with no DRM node; if it still reports llvmpipe, mesa refused to steer it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = settings.virpipeDiag,
                    onCheckedChange = { vm.setVirpipeDiag(it) },
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("wlroots debug log for the next launch", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Off by default. When on, the desktop is started with WLR_DEBUG=1, so its log carries the swapchain, commit and present lines. Turn it off again after the run you want to read.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = settings.wlrDebug,
                    onCheckedChange = { vm.setWlrDebug(it) },
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Keep zygone up to date", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Off, and not available: the app carries its own zygone, and nothing replaces the program at /data/local/zygone/bin/zygone. Put a different one there by hand and the app reports it rather than overwriting it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = false,
                    onCheckedChange = { vm.setZygoneAutoUpdate(it) },
                    enabled = false,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Last check", style = MaterialTheme.typography.titleSmall)
                    Text(
                        if (zygone.lastCheckedAt == 0L) "Never"
                        else DateFormat.getDateTimeInstance().format(Date(zygone.lastCheckedAt)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FilledTonalButton(onClick = { vm.checkZygoneNow() }, shape = RoundedCornerShape(50), enabled = !zygone.busy) {
                    Text("Check now")
                }
            }

            zygone.message?.let { message ->
                StateCard(
                    title = "zygone",
                    body = message,
                    container = MaterialTheme.colorScheme.secondaryContainer,
                )
            }

            Spacer(Modifier.height(6.dp))
            SectionTitle("Developer")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Layout gallery", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Off by default. On: a screen that shows every layout and state with fixture data, so a state can be looked at without staging it. Nothing in it acts on the system, and every frame says it is a preview.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = settings.developerPreviews,
                    onCheckedChange = { vm.setDeveloperPreviews(it) },
                )
            }
            if (settings.developerPreviews) {
                FilledTonalButton(
                    onClick = { env.nav.push(Dest.PreviewGallery) },
                    shape = RoundedCornerShape(50),
                ) { Text("Open the layout gallery") }
            }

            Spacer(Modifier.height(6.dp))
            SectionTitle("Elsewhere")
            Card(
                onClick = { env.nav.push(Dest.Setup) },
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Setup and prerequisites", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Root, the Droidspaces backend and zygone, each with its own fix.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(Icons.Filled.KeyboardArrowRight, contentDescription = null)
                }
            }
            Card(
                onClick = { env.nav.push(Dest.DesignSystem) },
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Design system", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Colour roles, type scale, shapes and the motion rules.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(Icons.Filled.KeyboardArrowRight, contentDescription = null)
                }
            }

            Spacer(Modifier.height(6.dp))

            StateCard(
                title = "About the zygone code",
                // GPL-3.0: this app ships a modified zygone, so the offer of source is
                // part of shipping it, not a courtesy.
                body = "The zygone this app installs is a modified build, GPL-3.0. " +
                    "Source: github.com/lain-aux/zygone, tag v1.4.0-distros " +
                    "(upstream: github.com/ravindu644/zygone). " +
                    "The change: a phone whose GPU is /dev/mali0 has no DRM node, and zygone now offers " +
                    "linux-dmabuf there anyway, because it reads guest buffers with the CPU.",
            )

            StateCard(
                title = "About the VirGL server",
                // MIT: attribution and the source pointer both, and this build is ours,
                // not Termux's, which is the point of it.
                body = "The VirGL server this app carries is virglrenderer 1.3.0, MIT, built here " +
                    "for Android. Source: github.com/lain-aux/virglrenderer, tag v1.3.0-distros " +
                    "(upstream: gitlab.freedesktop.org/virgl/virglrenderer). " +
                    "The change: no distribution prefix in the binary and no ANGLE branch to one, so EGL " +
                    "and GLES come from Android's own libraries. Server sha256 " +
                    "282ea2b79c8bc534136d3ec29f40f2d981d8c1d7eece611d646dcccb28bc5551.",
            )

            Text(
                "This phone reports ${preflight.deviceArch.ifBlank { "unknown" }}.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
