package dev.auroxion.distros.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.auroxion.distros.data.ContainerUi
import dev.auroxion.distros.data.InstallStage
import dev.auroxion.distros.data.InstallState
import dev.auroxion.distros.data.LaunchStage
import dev.auroxion.distros.data.LaunchState
import dev.auroxion.distros.data.PrimaryAction
import dev.auroxion.distros.ui.AppLoading
import dev.auroxion.distros.ui.DistroActionsRow
import dev.auroxion.distros.ui.ScreenScaffold
import dev.auroxion.distros.ui.SectionTitle
import dev.auroxion.distros.ui.StageRow
import dev.auroxion.distros.ui.StageState
import dev.auroxion.distros.ui.StateCard
import dev.auroxion.distros.ui.nav.Dest
import dev.auroxion.distros.ui.nav.NavEnv

/**
 * The layout gallery: every screen and every state, opened from Settings with the
 * developer switch on.
 *
 * The frames are the app's own composables with fixture values, not mockups. They
 * are inert: a preview frame consumes pointer events before its children see them,
 * so nothing in here can run a command, install, stop, uninstall or launch. The
 * banner says it is a preview, so a screenshot cannot be mistaken for the app.
 */
private data class Entry(val group: String, val title: String, val body: @Composable () -> Unit)

@Composable
fun PreviewGalleryScreen(env: NavEnv) {
    val entries = remember { galleryEntries() }
    var open by remember { mutableStateOf<Entry?>(null) }

    ScreenScaffold(env = env, title = "Layout gallery") { padding ->
        val current = open
        if (current == null) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PreviewBanner()
                entries.groupBy { it.group }.forEach { (group, groupEntries) ->
                    SectionTitle(group)
                    groupEntries.forEach { entry ->
                        TextButton(
                            onClick = { open = entry },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                entry.title,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        } else {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PreviewBanner()
                Text(current.title, style = MaterialTheme.typography.titleLarge)
                PreviewFrame { current.body() }
                TextButton(onClick = { open = null }) { Text("Back to the list") }
            }
        }
    }
}

@Composable
fun PreviewBanner() {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            "Preview · this is a layout gallery, not the app's real state. Nothing here acts on the system.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.padding(12.dp),
        )
    }
}

/** A frame that shows real composables and cannot be tapped through to anything. */
@Composable
fun PreviewFrame(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }
            },
    ) { content() }
}

// ---- fixtures ----

private fun stopped(name: String) = ContainerUi(
    name = name, running = false, pid = null, os = "Arch Linux ARM", ip = null,
    uptimeSec = 0, ramUsedKb = 0, cpuPermill = 0, rootfsPath = "/data/rootfs/$name",
    netMode = "nat", initPath = "/sbin/init", bindCount = 1,
)

private fun running(name: String, guest: Boolean, known: Boolean = true) = stopped(name).copy(
    running = true, pid = 4242, ip = "10.0.0.4", uptimeSec = 3_720,
    ramUsedKb = 512_000, cpuPermill = 143, guest = guest, guestKnown = known,
)

private fun galleryEntries(): List<Entry> = listOf(
    Entry("Library", "No distros", {
        StateCard(
            title = "Install a zygone-prepared distro",
            body = "Add one from a repository or from a file already on the phone.",
        )
    }),
    Entry("Library", "Rows: stopped, no desktop for zygone", {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            DistroRowFixture(stopped("Arch"))
            DistroRowFixture(running("Debian", guest = false).copy(desktopMissing = true))
        }
    }),
    Entry("Library", "Live session card", { HeroFixture(running("Arch", guest = true)) }),
    Entry("Library", "Setup in progress row", {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
            shape = RoundedCornerShape(28.dp),
        ) {
            Column(Modifier.padding(20.dp)) {
                Text("Debian", style = MaterialTheme.typography.titleMedium)
                Text("Hand off: handing the rootfs to Droidspaces", style = MaterialTheme.typography.bodySmall)
            }
        }
    }),
    Entry("Distro screen", "Stopped", { PrimaryFixture(running("Arch", guest = false).copy(running = false)) }),
    Entry("Distro screen", "Running, live guest", { PrimaryFixture(running("Arch", guest = true)) }),
    Entry("Distro screen", "Running, no guest", { PrimaryFixture(running("Arch", guest = false)) }),
    Entry("Distro screen", "Probe unanswered", { PrimaryFixture(running("Arch", guest = false, known = false)) }),
    Entry("Distro screen", "Launching", { PrimaryFixture(running("Arch", guest = false), starting = true) }),
    Entry("Distro screen", "Failed", {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryFixture(running("Arch", guest = false).copy(running = false))
            StateCard(
                title = "It stopped",
                body = "Droidspaces could not start Arch: Missing 1 required feature(s).",
                container = MaterialTheme.colorScheme.errorContainer,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {}, shape = RoundedCornerShape(50)) { Text("Retry") }
                TextButton(onClick = {}) { Text("Logs") }
            }
        }
    }),
    Entry("Distro screen", "Install-a-desktop offer", {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.tertiaryContainer,
        ) {
            Column(Modifier.padding(18.dp)) {
                Text("No desktop in Arch", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Arch is here, but it doesn't seem to have a graphical environment on it.",
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = {}) { Text("Install a desktop…") }
            }
        }
    }),
    Entry("Shortcut", "Starting", { StartingBoxFixture(starting = true) }),
    Entry("Shortcut", "Something went wrong", { StartingBoxFixture(starting = false) }),
    Entry("Installing", "Each stage", {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            InstallStage.entries.forEachIndexed { index, stage ->
                StageRow(
                    label = stage.label,
                    detail = if (index == 1) "Hashing the file" else "",
                    state = when {
                        index == 0 -> StageState.Done
                        index == 1 -> StageState.Active
                        else -> StageState.Pending
                    },
                )
            }
        }
    }),
    Entry("Installing", "Cancelled", {
        StateCard(
            title = "Stopped at Verify",
            body = "The partial download was deleted; nothing was handed to Droidspaces.",
            container = MaterialTheme.colorScheme.errorContainer,
        )
    }),
    Entry("Installing", "Failed", {
        StateCard(
            title = "It stopped",
            body = "The SHA-256 did not match. The file was not handed to Droidspaces.",
            container = MaterialTheme.colorScheme.errorContainer,
        )
    }),
    Entry("Logs sheet", "With a failure", {
        Column {
            Text("A launch that failed, with the failure on top of this launch's journal.", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            LogSheet(name = "Arch", failure = "Droidspaces could not start Arch: Missing 1 required feature(s).", onCopied = {})
        }
    }),
    Entry("Logs sheet", "Empty", { LogSheet(name = "Arch", failure = null, onCopied = {}) }),
    Entry("Setup", "Prerequisites", {
        StateCard(
            title = "zygone",
            body = "Installed, v1.4.0, the daemon is answering.",
            container = MaterialTheme.colorScheme.secondaryContainer,
        )
    }),
    Entry("Repositories", "A feed", {
        StateCard(title = "distros.example/feeds/main.json", body = "6 builds for arm64-v8a")
    }),
    Entry("Uninstall", "Confirm", {
        StateCard(
            title = "Uninstall Arch?",
            body = "Everything inside is deleted: packages, files, accounts. No copy is kept anywhere, here or in Droidspaces. Getting it back means installing it again as a fresh system.",
            container = MaterialTheme.colorScheme.errorContainer,
        )
    }),
    Entry("Design system", "Colour, type, shape, motion", {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Display", style = MaterialTheme.typography.displaySmall)
            Text("Title", style = MaterialTheme.typography.titleLarge)
            Text("Body", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    MaterialTheme.colorScheme.primary,
                    MaterialTheme.colorScheme.secondary,
                    MaterialTheme.colorScheme.tertiary,
                    MaterialTheme.colorScheme.error,
                ).forEach { colour ->
                    Surface(color = colour, shape = RoundedCornerShape(16.dp), modifier = Modifier.size(40.dp)) {}
                }
            }
        }
    }),
)

@Composable
private fun DistroRowFixture(container: ContainerUi) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        dev.auroxion.distros.ui.DistroMark(container.name)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(container.name, style = MaterialTheme.typography.titleMedium)
            Text(
                when {
                    container.desktopMissing -> "No desktop for zygone in this image"
                    container.running -> "Running · no desktop connected yet"
                    else -> "Stopped"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HeroFixture(container: ContainerUi) {
    Surface(
        shape = RoundedCornerShape(36.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(22.dp)) {
            Text(container.name, style = MaterialTheme.typography.headlineSmall)
            Text("running", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {}, shape = RoundedCornerShape(50)) { Text("Return to desktop") }
                Button(onClick = {}, shape = RoundedCornerShape(50)) { Text("Stop") }
            }
        }
    }
}

/** The distro screen's launch block, with the same decision the real screen makes. */
@Composable
private fun PrimaryFixture(container: ContainerUi, starting: Boolean = false) {
    val decision = PrimaryAction.decide(
        present = true,
        running = container.running,
        guest = container.guest,
        guestKnown = container.guestKnown,
        starting = starting,
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = {},
                enabled = decision.enabled,
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp),
                shape = RoundedCornerShape(26.dp),
            ) {
                if (starting) {
                    AppLoading(color = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.width(12.dp))
                }
                Text(
                    when (decision.kind) {
                        PrimaryAction.Kind.ReturnToDesktop -> "Return to desktop"
                        PrimaryAction.Kind.LaunchDesktop -> "Launch a desktop"
                        PrimaryAction.Kind.Launch -> "Launch"
                        PrimaryAction.Kind.Unknown -> "Checking…"
                        PrimaryAction.Kind.Starting -> "Starting ${container.name}..."
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            if (container.running || starting) {
                Button(onClick = {}, shape = RoundedCornerShape(26.dp)) { Text("Stop") }
            }
        }
        DistroActionsRow(
            running = container.running,
            desktopDetail = "the image's own desktop command",
            onStartAgain = {},
            onDesktop = {},
            onShortcut = {},
            launching = starting,
            onLogs = {},
            onExplain = { _, _ -> },
        )
    }
}

@Composable
private fun StartingBoxFixture(starting: Boolean) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(220.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (starting) {
                AppLoading(size = 44.dp, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(20.dp))
                Text("Starting Distro", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                Spacer(Modifier.height(6.dp))
                Text("Arch", style = MaterialTheme.typography.bodyMedium)
            } else {
                Icon(
                    Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(44.dp),
                )
                Spacer(Modifier.height(20.dp))
                Text("Something went wrong", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                Spacer(Modifier.height(20.dp))
                Button(onClick = {}, shape = RoundedCornerShape(50)) { Text("View logs") }
            }
        }
    }
}
