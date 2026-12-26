package dev.auroxion.distros.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import dev.auroxion.distros.data.ContainerUi
import dev.auroxion.distros.data.PrimaryAction
import dev.auroxion.distros.data.Registry
import dev.auroxion.distros.data.SessionCard
import dev.auroxion.distros.ui.AppLoading
import dev.auroxion.distros.ui.DistroMark
import dev.auroxion.distros.ui.ExpressiveRefreshIndicator
import dev.auroxion.distros.ui.ScreenScaffold
import dev.auroxion.distros.ui.SectionTitle
import dev.auroxion.distros.ui.SkeletonCard
import dev.auroxion.distros.ui.StateCard
import dev.auroxion.distros.ui.nav.Dest
import dev.auroxion.distros.ui.nav.NavEnv
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LibraryScreen(env: NavEnv) {
    val vm = env.vm
    val containers by vm.containers.collectAsState()
    val preflight by vm.preflight.collectAsState()
    val installs by Registry.installs.collectAsState()
    val zygone by vm.zygone.collectAsState()
    val busy by vm.busy.collectAsState()

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var menuOpen by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        vm.refresh()
        vm.ensureZygone()
    }

    // A failure anywhere in the zygone work is worth a snackbar with the retry,
    // because the first-run install happens without him asking for it.
    LaunchedEffect(zygone.message) {
        val message = zygone.message ?: return@LaunchedEffect
        val failed = !zygone.installed ||
            message.contains("Could not", ignoreCase = true) ||
            message.contains("did not", ignoreCase = true) ||
            message.contains("No network", ignoreCase = true)
        if (failed) {
            val result = snackbar.showSnackbar(message, actionLabel = "Retry", duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) vm.installZygone()
        }
    }

    // A launch that has just finished is what makes (or unmakes) the session card,
    // so the state is read again as soon as one ends.
    val launches by Registry.launches.collectAsState()
    LaunchedEffect(launches.values.count { it.finished }) {
        if (launches.values.any { it.finished }) vm.refresh()
    }

    // The hero card is the active zygone session and nothing else. The rule is in
    // SessionCard, which reads the two flags and never a log line, so an old
    // "showing the guest" cannot bring a card back.
    val candidates = containers.map { SessionCard.Candidate(it.name, it.running, it.guest) }
    val sessionName = SessionCard.active(candidates)
    val session = containers.firstOrNull { it.name == sessionName }
    val listedNames = SessionCard.listed(candidates)
    val listed = containers.filter { it.name in listedNames }

    // A desktop can end while this screen is open, and the card has to go with it.
    // Only the guest probe is repeated, and only while something is running: it is
    // one shell command per running container, nothing else is re-read.
    // Only while the app is actually in front: a poll that keeps running behind
    // another app, or through the transition home, is CPU the launcher needs there.
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        while (true) {
            kotlinx.coroutines.delay(15_000)
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) &&
                vm.containers.value.any { it.running }
            ) {
                vm.refreshGuests()
            }
        }
    }
    val installing = installs.values.filterNot { it.finished }
    val loading = !preflight.checked && containers.isEmpty()

    ScreenScaffold(
        env = env,
        title = "Distros",
        actions = {
            IconButton(onClick = { scope.launch { vm.refresh() } }) {
                Icon(Icons.Filled.Refresh, contentDescription = "Refresh")
            }
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = "More")
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("Refresh") }, onClick = { menuOpen = false; vm.refresh() })
                DropdownMenuItem(text = { Text("Repositories") }, onClick = { menuOpen = false; env.nav.push(Dest.Repositories) })
                DropdownMenuItem(text = { Text("Setup and prerequisites") }, onClick = { menuOpen = false; env.nav.push(Dest.Setup) })
                DropdownMenuItem(text = { Text("Settings") }, onClick = { menuOpen = false; env.nav.push(Dest.Settings) })
                DropdownMenuItem(text = { Text("Design system") }, onClick = { menuOpen = false; env.nav.push(Dest.DesignSystem) })
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { env.nav.push(Dest.Add) },
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text("Add a distro") },
            )
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = busy,
            onRefresh = { vm.refresh() },
            indicator = { ExpressiveRefreshIndicator(busy, Modifier.align(Alignment.TopCenter)) },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (loading) {
                    items(3) { index -> SkeletonCard(lines = if (index == 0) 3 else 2) }
                    return@LazyColumn
                }

                if (preflight.checked && (!preflight.root || !preflight.droidspaces)) {
                    item("setup") {
                        Card(
                            onClick = { env.nav.push(Dest.Setup) },
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                            shape = RoundedCornerShape(28.dp),
                        ) {
                            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Something is missing", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                                    Text(
                                        buildString {
                                            if (!preflight.root) append("No root. ")
                                            if (!preflight.droidspaces) append("No Droidspaces backend. ")
                                        }.trim(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                }
                                Icon(Icons.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                            }
                        }
                    }
                }

                if (zygone.busy) {
                    item("zygone") {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                            shape = RoundedCornerShape(28.dp),
                        ) {
                            Column(Modifier.padding(20.dp)) {
                                Text("Setting up zygone", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
                                Spacer(Modifier.height(10.dp))
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    zygone.stage ?: "Working",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                            }
                        }
                    }
                }

                items(installing.toList(), key = { it.id }) { state ->
                    Card(
                        onClick = { env.nav.push(Dest.Installing(state.id)) },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                        shape = RoundedCornerShape(28.dp),
                    ) {
                        Column(Modifier.padding(20.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                DistroMark(state.distro)
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(state.distro, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
                                    Text(
                                        "${state.stage.label}: ${state.detail}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    )
                                }
                                Icon(Icons.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
                            }
                            Spacer(Modifier.height(10.dp))
                            LinearProgressIndicator(
                                progress = { state.percent.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                session?.let { active ->
                    item("session-title") { SectionTitle("The zygone session") }
                    item("session") { HeroCard(env, active) }
                }

                // Installed means Droidspaces has a container for it. A name with
                // no container cannot launch, so it does not sit under Installed and
                // gets no launch: it is waiting for Droidspaces, and the way out of
                // that state is setting it up.
                val ready = listed.filter { it.hasContainer }
                val waiting = listed.filterNot { it.hasContainer }

                if (waiting.isNotEmpty()) {
                    item("waiting-title") { SectionTitle("Waiting for Droidspaces") }
                    items(waiting, key = { "waiting-" + it.name }) { container ->
                        DistroCard(env, container, launches, pending = true)
                    }
                }

                if (ready.isNotEmpty()) {
                    item("list-title") { SectionTitle("Installed") }
                } else if (containers.isEmpty() && waiting.isEmpty()) {
                    item("list-title") { SectionTitle("Nothing installed yet") }
                }

                if (containers.isEmpty() && waiting.isEmpty()) {
                    item("empty") {
                        StateCard(
                            title = "Install a zygone-prepared distro",
                            body = "Add one from a repository or from a file already on the phone. Droidspaces does the installing; this app opens it, launches it and puts it on the home screen.",
                        )
                    }
                }

                items(ready, key = { "row-" + it.name }) { container ->
                    DistroCard(env, container, launches)
                }
            }
        }
    }
}

@Composable
fun HeroCard(env: NavEnv, container: ContainerUi, onShow: (() -> Unit)? = null) {
    val shared = env.shared
    val bounds = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.geometry.Rect>()
    val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    with(shared) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .sharedBounds(
                    sharedContentState = rememberSharedContentState("distro-${container.name}"),
                    animatedVisibilityScope = env.av,
                    boundsTransform = { _, _ -> bounds },
                ),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            shape = RoundedCornerShape(36.dp),
        ) {
            Column(Modifier.padding(22.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DistroMark(container.name, size = 60.dp)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(container.shownName, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        AnimatedContent(
                            targetState = container.os ?: container.ip ?: "Running",
                            transitionSpec = { fadeIn(fade) togetherWith fadeOut(fade) },
                            label = "heroSubtitle",
                        ) { subtitle ->
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Stat("Uptime", formatUptime(container.uptimeSec))
                    Stat("RAM", "${container.ramUsedKb / 1024} MB")
                    Stat("CPU", "${container.cpuPermill / 10}%")
                }
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            // A button that says show must show: `zygone show` only,
                            // never the launch chain.
                            onShow?.invoke() ?: env.vm.showDesktop(container.name)
                        },
                        enabled = container.guest && container.guestKnown,
                        shape = RoundedCornerShape(50),
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Return to desktop")
                    }
                    IconButton(onClick = { env.nav.push(Dest.Detail(container.name)) }) {
                        Icon(Icons.Filled.KeyboardArrowRight, contentDescription = "Details")
                    }
                }
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.35f),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DistroCard(
    env: NavEnv,
    container: ContainerUi,
    launches: Map<String, dev.auroxion.distros.data.LaunchState>,
    onLaunch: (() -> Unit)? = null,
    onOpen: (() -> Unit)? = null,
    /** Listed without a container in Droidspaces: there is nothing to launch. */
    pending: Boolean = false,
) {
    val shared = env.shared
    val bounds = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.geometry.Rect>()
    with(shared) {
        Card(
            onClick = {
                if (container.hasContainer) env.nav.push(Dest.Detail(container.name))
                else env.nav.push(Dest.Add)
            },
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            shape = RoundedCornerShape(32.dp),
        ) {
            Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                DistroMark(container.name)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(container.shownName, style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            !container.hasContainer -> "No container in Droidspaces yet"
                            // Running, but nothing inside is talking to zygone: there
                            // is no desktop to show, so the row says what it is and
                            // offers the launch instead.
                            container.running && container.desktopMissing ->
                                "Running · this image has no desktop for zygone"
                            container.desktopMissing -> "No desktop for zygone in this image"
                            // A desktop process is up but is not holding zygone's
                            // socket: a launch that did not get a session. It is its
                            // own state, and it is not "connected".
                            container.running && container.sessionOnly ->
                                "Running · a desktop process is up but it is not connected to zygone"
                            container.running -> "Running · no desktop connected yet"
                            // Droidspaces' own refusal, remembered: a container with no
                            // rootfs cannot start, and the row should not invite it.
                            dev.auroxion.distros.data.Registry.launches.value[container.name]
                                ?.failure?.contains("No rootfs target specified") == true -> "No rootfs yet"
                            else -> listOfNotNull(
                                container.netMode?.let { "net $it" },
                                container.initPath?.substringAfterLast('/'),
                            ).joinToString(" · ").ifBlank { "Stopped" }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // The row starts the launch and stays where it is: the state is in
                // this row, not on a screen it would open.
                val launch = launches[container.name]
                // From Droidspaces' state, bounded by the start window: a container that
                // is not running is not "starting", and a launch record left behind by a
                // killed service must not keep saying it is.
                val starting = dev.auroxion.distros.data.Registry.isStarting(launch, container.running)
                val lost = dev.auroxion.distros.data.Registry.startLost(launch, container.running)
                if (starting) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AppLoading(color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Starting...",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (lost) {
                    // Droidspaces says it is not running, and the start window has
                    // passed: that is a start that did not land, said plainly, with
                    // whatever the launch recorded last.
                    Column {
                        Text(
                            "Start did not land",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Text(
                            launch?.failure ?: launch?.detail?.take(120) ?: "Droidspaces reports no container running",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (pending || !container.hasContainer) {
                    // The only action that changes this state is creating the
                    // container, and that happens in the add flow.
                    TextButton(onClick = { onOpen?.invoke() ?: env.nav.push(Dest.Add) }) {
                        Text("Set up")
                    }
                } else {
                    // The same decision the distro screen uses: a live guest means
                    // show, never a launch.
                    val rowDecision = PrimaryAction.decide(
                        present = true,
                        running = container.running,
                        guest = container.guest,
                        guestKnown = container.guestKnown,
                        starting = false,
                    )
                    if (rowDecision.kind == PrimaryAction.Kind.Unknown && !container.desktopMissing) {
                        // Nothing to offer yet: the probe has not answered.
                    } else if (container.desktopMissing) {
                        TextButton(onClick = { onOpen?.invoke() ?: env.nav.push(Dest.Detail(container.name)) }) {
                            Text("Install a desktop")
                        }
                    } else IconButton(
                        enabled = rowDecision.enabled,
                        onClick = {
                            onLaunch?.invoke() ?: run {
                                if (PrimaryAction.showsDesktop(rowDecision.kind)) {
                                    env.vm.showDesktop(container.name)
                                } else {
                                    env.vm.launchContainer(container.name, env.vm.settings.value.replaceDesktopByDefault, "library tile, ${container.name}")
                                }
                            }
                        },
                    ) {
                        // The glyph is the decision's own: a live guest returns to
                        // the desktop (the arrow leaving the app), anything that has
                        // to start carries the launch glyph. A refresh arrow here
                        // said "reload", which this row never does.
                        Icon(
                            when (rowDecision.kind) {
                                PrimaryAction.Kind.ReturnToDesktop ->
                                    Icons.AutoMirrored.Filled.ExitToApp
                                PrimaryAction.Kind.Launch,
                                PrimaryAction.Kind.LaunchDesktop -> Icons.Filled.PlayArrow
                                else -> Icons.Filled.PlayArrow
                            },
                            contentDescription = rowDecision.kind.label,
                        )
                    }
                }
            }
        }
    }
}

fun formatUptime(seconds: Long): String {
    if (seconds <= 0) return "-"
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    return when {
        h > 0 -> "${h}h ${m}m"
        m > 0 -> "${m}m"
        else -> "${seconds}s"
    }
}
