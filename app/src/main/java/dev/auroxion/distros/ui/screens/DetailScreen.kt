package dev.auroxion.distros.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.size
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.ui.text.style.TextAlign
import dev.auroxion.distros.data.LaunchStage
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.auroxion.distros.data.Ds
import dev.auroxion.distros.data.Graphics
import dev.auroxion.distros.data.Journal
import dev.auroxion.distros.data.PrimaryAction
import dev.auroxion.distros.data.Registry
import dev.auroxion.distros.data.Zy
import dev.auroxion.distros.ui.DistroMark
import dev.auroxion.distros.ui.ScreenScaffold
import dev.auroxion.distros.ui.SectionTitle
import dev.auroxion.distros.ui.AppLoading
import dev.auroxion.distros.ui.CopyLogButton
import dev.auroxion.distros.ui.DistroActionsRow
import dev.auroxion.distros.ui.StateCard
import dev.auroxion.distros.ui.nav.Dest
import dev.auroxion.distros.ui.nav.NavEnv
import kotlinx.coroutines.launch

/** The stage in one line of plain words, for a screen that is not showing the
 * full list. */
private fun LaunchStage.plainLine(): String = when (this) {
    LaunchStage.Preflight -> "checking root and Droidspaces"
    LaunchStage.Clear -> "clearing the last session"
    LaunchStage.Zygone -> "preparing zygone"
    LaunchStage.Daemon -> "starting zygone's daemon"
    LaunchStage.Start -> "starting the container"
    LaunchStage.Desktop -> "starting the desktop"
    LaunchStage.Show -> "waiting for zygone"
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DetailScreen(env: NavEnv, name: String) {
    val vm = env.vm
    val containers by vm.containers.collectAsState()
    val settings by vm.settings.collectAsState()
    val graphicsUiByName by vm.graphics.collectAsState()
    val accountsByName by vm.accounts.collectAsState()
    val netByName by vm.net.collectAsState()
    val gpuByName by vm.gpu.collectAsState()
    val virglServer by vm.virgl.collectAsState()
    // This container's slice only: a tick that changes a different container must
    // not recompose this screen.
    val container by remember(name) {
        derivedStateOf { containers.firstOrNull { it.name == name } }
    }
    val launches by Registry.launches.collectAsState()
    // A launch in flight: the row says so instead of looking idle.
    val launching = launches[name]?.let { !it.finished } == true

    var showLog by remember { mutableStateOf(false) }
    var explained by remember { mutableStateOf<Pair<String, String>?>(null) }
    var confirmUninstall by remember { mutableStateOf(false) }
    var optionsOpen by remember { mutableStateOf(false) }
    LaunchedEffect(optionsOpen, name) {
        if (optionsOpen) {
            vm.loadAccounts(name)
            vm.loadNet(name)
            vm.loadGpu(name)
        }
    }
    var desktopCommandDraft by remember(name) { mutableStateOf(vm.desktopCommand(name).orEmpty()) }
    var desktopUserDraft by remember(name) { mutableStateOf(vm.desktopUser(name)) }
    var launchModeDraft by remember(name) { mutableStateOf(vm.launchMode(name)) }
    var finding by remember { mutableStateOf(false) }
    var editLook by remember { mutableStateOf(false) }
    // A launch that would stop another distro waits for this answer.
    var confirmStops by remember(name) { mutableStateOf<String?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    // This launch's own answer, when he changes it here. Null means "follow the
    // setting", which is what the switch shows until it is touched.
    var replaceOverride by remember(name) { mutableStateOf<Boolean?>(null) }
    var uninstalling by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState()

    // The distro screen is live: container state from Droidspaces' own show and
    // the guest state from the same probe the library uses, every few seconds, so
    // nothing here is stale until the page is re-entered. Also immediately when a
    // launch starts, ends or fails.
    // Only while something is live: a stopped distro cannot change by itself, so
    // there is nothing to poll for. 7s rather than 4s: each tick is a root shell
    // plus one container entry, which is the expensive thing here.
    val somethingLive = container?.running == true || launches[name]?.finished == false
    // In front only: the poll is for a screen he is looking at, not for one behind
    // the launcher.
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(name, somethingLive, lifecycle) {
        if (!somethingLive) return@LaunchedEffect
        vm.refreshState()
        while (true) {
            kotlinx.coroutines.delay(7_000)
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                vm.refreshState()
            }
        }
    }
    LaunchedEffect(launches[name]?.stage, launches[name]?.finished, launches[name]?.failure) {
        vm.refreshState()
    }

    explained?.let { (title, body) ->

        ModalBottomSheet(onDismissRequest = { explained = null }, sheetState = sheetState) {
            Column(Modifier.padding(24.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    ScreenScaffold(
        env = env,
        title = container?.shownName ?: name,
        actions = {
            IconButton(onClick = { editLook = true }) {
                Icon(Icons.Filled.Edit, contentDescription = "Edit this distro")
            }
        },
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
            val bounds = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.geometry.Rect>()
            with(env.shared) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .sharedBounds(
                            sharedContentState = rememberSharedContentState("distro-$name"),
                            animatedVisibilityScope = env.av,
                            boundsTransform = { _, _ -> bounds },
                        ),
                    shape = RoundedCornerShape(32.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        DistroMark(name, size = 64.dp)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(container?.shownName ?: name, style = MaterialTheme.typography.headlineSmall)
                            Text(
                                if (container == null) "No container in Droidspaces yet"
                                else listOfNotNull(
                                    container?.os,
                                    container?.ip,
                                    if (container?.running == true) "running" else "stopped",
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // An image with no session zygone can use says so here, with the one
            // action that can change it.
            if (container?.desktopMissing == true) {
                DesktopInstallOffer(env, name)
                Spacer(Modifier.height(12.dp))
            }

            if (container == null) {
                // Nothing here can start: Droidspaces has no container by this
                // name, so the only honest action is the way to create one.
                StateCard(
                    title = "Not in Droidspaces",
                    body = "Droidspaces has no container called $name. Set it up there and it appears here, ready to launch.",
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { env.nav.push(Dest.Add) },
                    shape = RoundedCornerShape(50),
                ) { Text("Add a distro") }
            } else Card(
                shape = RoundedCornerShape(32.dp),
                // A plain surface like the rest of the screen: the accent belongs to
                // the action inside it, not to a block of colour around it.
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(20.dp)) {
                    // The launch happens here, in this button. Nothing is pushed:
                    // the button morphs into its own loading state, says what is
                    // happening in one line under it, and comes back when the
                    // launch ends. A failure is shown in this same place.
                    val launch = launches[name]
                    val starting = launch != null && !launch.finished && launch.failure == null
                    // One value decides the button: container state from
                    // Droidspaces' show, guest state from the live probe, and the
                    // launch in flight. The label and the action both read it.
                    val decision = PrimaryAction.decide(
                        present = container != null,
                        running = container?.running == true,
                        guest = container?.guest == true,
                        guestKnown = container?.guestKnown == true,
                        starting = starting,
                    )

                    AnimatedContent(
                        targetState = starting,
                        transitionSpec = {
                            (fadeIn() + scaleIn(initialScale = 0.96f)) togetherWith fadeOut()
                        },
                        label = "launch-button",
                    ) { isStarting ->
                        if (isStarting) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = {},
                                    enabled = false,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(52.dp),
                                    shape = RoundedCornerShape(26.dp),
                                    // White on black, explicitly. The card behind it
                                    // is a container colour of its own, and the
                                    // button's default content colour came out
                                    // near-black on it: this is the one place the
                                    // contrast has to be stated rather than
                                    // inherited.
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color.White,
                                        contentColor = Color.Black,
                                        disabledContainerColor = Color.White,
                                        disabledContentColor = Color.Black,
                                    ),
                                ) {
                                    // M3E's loading indicator, in the button's own
                                    // content colour, which is black here.
                                    AppLoading(color = Color.Black)
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        "Starting $name...",
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                }
                                // Stop is available while it launches, not only once
                                // a session is up: a launch that is wrong must be
                                // stoppable from here.
                                Button(
                                    onClick = { vm.stopContainer(name) },
                                    modifier = Modifier.height(52.dp),
                                    shape = RoundedCornerShape(26.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.errorContainer,
                                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                    ),
                                ) {
                                    Text("Stop", style = MaterialTheme.typography.titleMedium)
                                }
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    // The label and the action come from the same
                                    // decision, so they cannot disagree: a live guest
                                    // means `zygone show` and nothing else.
                                    onClick = {
                                        if (PrimaryAction.showsDesktop(decision.kind)) {
                                            vm.showDesktop(name)
                                        } else if (decision.enabled) {
                                            // Only one desktop at a time: name the distro
                                            // that this launch would stop, and stop
                                            // nothing until he says yes.
                                            val other = vm.otherRunning(name)
                                            if (other != null) confirmStops = other
                                            else vm.requestLaunch(name, replaceOverride ?: settings.replaceDesktopByDefault, "distro screen, $name")
                                        }
                                    },
                                    enabled = decision.enabled,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(52.dp),
                                    shape = RoundedCornerShape(26.dp),
                                    // White on black, explicitly: it is the one
                                    // action that hands the screen over, and it has
                                    // to read as intentional on the coloured card
                                    // rather than as the theme's accent.
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color.White,
                                        contentColor = Color.Black,
                                    ),
                                ) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        when (decision.kind) {
                                            PrimaryAction.Kind.ReturnToDesktop -> "Return to desktop"
                                            PrimaryAction.Kind.LaunchDesktop -> "Launch a desktop"
                                            PrimaryAction.Kind.Launch -> "Launch"
                                            PrimaryAction.Kind.Unknown -> "Checking…"
                                            PrimaryAction.Kind.Starting -> "Starting $name..."
                                        },
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                }
                                // Stop sits beside the action, in its own colours: it
                                // is not a chip and not part of the chip row.
                                if (container?.running == true) {
                                    Button(
                                        onClick = { vm.stopContainer(name) },
                                        modifier = Modifier.height(52.dp),
                                        shape = RoundedCornerShape(26.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.errorContainer,
                                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                        ),
                                    ) {
                                        Text("Stop", style = MaterialTheme.typography.titleMedium)
                                    }
                                }
                            }
                        }
                    }

                    // One line, from the stage, while it runs.
                    // No stage line under the button: the label in it carries the
                    // state, and the stage itself is in the logs sheet and in the
                    // stage list when "Show launch details" is on.

                    // More than one desktop in the container: the app does not pick
                    // for him. One tap starts the one he wants, and the pick is
                    // remembered for the next launch.
                    launch?.choices?.takeIf { it.isNotEmpty() }?.let { choices ->
                        Spacer(Modifier.height(12.dp))
                        StateCard(
                            title = "Which desktop?",
                            body = "$name has more than one desktop installed. Pick the one to start; the app remembers it.",
                            onDismiss = { Registry.clearLaunch(name) },
                        )
                        choices.forEach { choice ->
                            TextButton(
                                onClick = { vm.chooseDesktop(name, choice.id) },
                                shape = RoundedCornerShape(50),
                            ) { Text("Start ${choice.label}") }
                        }
                    }

                    // A failure is never hidden, whatever the detail setting says:
                    // it lands here, with Retry and the way to the logs beside it.
                    launch?.failure?.takeIf { it.isNotBlank() }?.let { reason ->
                        Spacer(Modifier.height(12.dp))
                        StateCard(
                            title = "It stopped",
                            // Capped here as well as when stored: a summary written by
                            // an older build is still on disk after an update.
                            body = dev.auroxion.distros.data.FailurePanel.short(reason),
                            onDismiss = {
                                // Hides the card and forgets the stored summary for this
                                // launch. The journal and the Logs sheet are untouched.
                                Registry.clearLaunch(name)
                            },
                            container = MaterialTheme.colorScheme.errorContainer,
                        )
                        // Logs, on the failed card itself: this is the state where the
                        // text matters most, and without a route from here there is no
                        // way to copy it.
                        TextButton(onClick = { showLog = true }, shape = RoundedCornerShape(50)) {
                            Text("Logs")
                        }
                    }

                    // With "Show launch details" on, the stages appear here, below
                    // the button, instead of on a screen of their own.
                    if (settings.showLaunchDetails && launch != null) {
                        Spacer(Modifier.height(12.dp))
                        LaunchStage.entries.forEach { stage ->
                            val mark = when {
                                launch.failure != null && stage == launch.stage -> "✕"
                                stage in launch.completed -> "✓"
                                launch.stage == stage -> "•"
                                else -> "·"
                            }
                            Text(
                                "$mark  ${stage.label}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 2.dp),
                            )
                        }
                    }
                    // One row of expressive actions, inside the launch card: the
                    // actions belong to the launch, not to a block of their own. Each
                    // keeps its explanation, opened by a long press.
            // press opens it, so nothing that used to be written out is lost.
            // Remembered: a fresh lambda on every recomposition defeats skipping
            // in the row that receives it.
            val onStartAgain = remember(name) {
                { vm.requestLaunch(name, replaceOverride ?: settings.replaceDesktopByDefault, "start it again, $name") }
            }
            val onDesktop = remember { { optionsOpen = true } }
            val onLogs = remember { { showLog = true } }
            val onShortcut: () -> Unit = remember(name) {
                {
                    // From the visible activity: the platform needs a foreground
                    // activity for a pin dialog, and an application context is one
                    // of the documented ways this returns false.
                    val result = vm.pinShortcut(name, context)
                    scope.launch {
                        snackbar.showSnackbar(
                            when {
                                // Both facts, because the support check is known to
                                // lie on launchers that do support it.
                                result.requested && result.supported ->
                                    "Asked Android to pin $name. If nothing appears, the launcher took the request and showed no dialog; long-pressing the Distros icon always works."
                                result.requested && !result.supported ->
                                    "Android's support check said no, but the pin request was sent anyway. If no dialog appears, long-press the Distros icon instead."
                                else ->
                                    "The pin request did not go through. Long-press the Distros icon to get the shortcut."
                            }
                        )
                    }
                }
            }
            val onExplain = remember { { title: String, body: String -> explained = title to body } }
            DistroActionsRow(
                running = container?.running == true,
                desktopDetail = remember(name) {
                    vm.desktopCommand(name)?.let { "$it as ${vm.desktopUser(name)}" }
                        ?: "Found automatically when a launch needs it; set it here to be exact"
                },
                onStartAgain = onStartAgain,
                onDesktop = onDesktop,
                onShortcut = onShortcut,
                launching = launching,
                onLogs = onLogs,
                onExplain = onExplain,
                    )
                }
            }

            if (showLog) {
                ModalBottomSheet(onDismissRequest = { showLog = false }) {
                    LogSheet(
                        name = name,
                        failure = launches[name]?.failure,
                        onCopied = { scope.launch { snackbar.showSnackbar(it) } },
                    )
                }
            }

            SectionTitle("The container's real shape")
            StateCard(
                title = "From its own config",
                body = buildString {
                    append("rootfs: ${container?.rootfsPath ?: "unknown"}\n")
                    append("init: ${container?.initPath ?: "/sbin/init (default)"}\n")
                    append("network: ${container?.netMode ?: "nat (default)"}\n")
                    append("bind mounts: ${container?.bindCount ?: 0}")
                },
            )

            if (uninstalling) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Text("Stopping it and deleting its directory", style = MaterialTheme.typography.bodySmall)
            }

            error?.let {
                StateCard(title = "It did not go", body = it, container = MaterialTheme.colorScheme.errorContainer)
            }

            TextButton(
                onClick = { confirmUninstall = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(8.dp))
                Text("Uninstall", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    confirmStops?.let { other ->
        AlertDialog(
            onDismissRequest = { confirmStops = null },
            title = { Text("$other is running") },
            text = {
                Text(
                    "Starting $name stops $other. Only one desktop runs at a time: its container " +
                        "is stopped first, and anything open in it closes.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmStops = null
                    vm.requestLaunch(name, replaceOverride ?: settings.replaceDesktopByDefault, "distro screen, $name")
                }) { Text("Start $name") }
            },
            dismissButton = { TextButton(onClick = { confirmStops = null }) { Text("Cancel") } },
        )
    }

    if (optionsOpen) {
        ModalBottomSheet(onDismissRequest = { optionsOpen = false }) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("Options", style = MaterialTheme.typography.headlineSmall)
                Text(
                    name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                SectionTitle("Desktop behaviour")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Replace the desktop", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Off by default. On: zygone start gets -t, so it stops Android's UI and boots the container itself. Apps close, no calls or data, and Volume Down held for 5s brings Android back.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = replaceOverride ?: settings.replaceDesktopByDefault,
                        onCheckedChange = { replaceOverride = it },
                        enabled = container?.running != true && !launching,
                    )
                }

                SectionTitle("How it launches")
                listOf(
                    Triple(
                        "start",
                        "Start the container",
                        "Starts it if it is not running and applies this sheet's settings. If it is running without zygone's folder, it restarts it once to add the bind.",
                    ),
                    Triple(
                        "attach",
                        "Attach to a running one",
                        "Uses the container exactly as it is: no settings changed, no restart. If it is not running, or was started without zygone's folder, there is nothing to attach to, and the app says so instead of restarting it.",
                    ),
                ).forEach { (mode, title, detail) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                launchModeDraft = mode
                                vm.setLaunchMode(name, mode)
                            }
                            .padding(vertical = 4.dp),
                    ) {
                        RadioButton(
                            selected = launchModeDraft == mode,
                            onClick = {
                                launchModeDraft = mode
                                vm.setLaunchMode(name, mode)
                            },
                        )
                        Column {
                            Text(title, style = MaterialTheme.typography.titleSmall)
                            Text(
                                detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                SectionTitle("Rendering")
                // The four rows are Droidspaces' own three ways to render plus Auto,
                // which picks one from what this phone reports and what Droidspaces has
                // on. A launch applies the answer to the compositor's own environment,
                // so a mode here is not a stored preference with nothing behind it.
            val graphicsUi = graphicsUiByName[name]
            LaunchedEffect(name) {
                vm.loadGraphics(name)
                vm.loadVirgl()
            }
            Card(
                shape = RoundedCornerShape(32.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(18.dp)) {
                    Text("This phone", style = MaterialTheme.typography.titleSmall)
                    Text(
                        graphicsUi?.host?.summary ?: "Reading what this phone reports…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    graphicsUi?.let { ui ->
                        Graphics.notListedNote(ui.host)?.let { note ->
                            Text(
                                note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    // The four modes: Droidspaces' own three ways to render, plus
                    // Auto. A row that cannot be honoured here is listed with the
                    // reason rather than hidden, so the set never looks like a menu of
                    // things that silently do nothing.
                    val chosenMode = graphicsUi?.mode ?: vm.graphicsMode(name)
                    graphicsUi?.offers?.forEach { offer ->
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = chosenMode == offer.mode,
                                onClick = { vm.setGraphics(name, offer.mode) },
                                enabled = offer.available,
                            )
                            Column(Modifier.weight(1f)) {
                                Text(offer.mode.label, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    offer.reason,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    // VirGL is two halves: the server that draws, which the app
                    // carries itself, and Droidspaces' switch that bridges it in.
                    // The server's own block is rendered from one value, so a line
                    // and a button can never disagree.
                    Spacer(Modifier.height(8.dp))
                    Text("VirGL server", style = MaterialTheme.typography.titleSmall)
                    Text(
                        virglServer.state.line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    graphicsUi?.let { ui ->
                        Text(
                            Graphics.droidspacesLine(ui.toggles),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { vm.startVirgl() },
                            enabled = virglServer.busy != true && virglServer.state.canStart,
                            shape = RoundedCornerShape(50),
                        ) { Text("Start it") }
                        OutlinedButton(
                            onClick = { vm.stopVirgl() },
                            enabled = virglServer.busy != true && virglServer.state.canStop,
                            shape = RoundedCornerShape(50),
                        ) { Text("Stop it") }
                    }
                    virglServer.state.detail.takeIf { it.isNotBlank() }?.let { said ->
                        Text(
                            said,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    virglServer.state.log.takeIf { it.isNotBlank() }?.let { said ->
                        Text(
                            said,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = { vm.checkRenderer(name) },
                            enabled = container?.running == true && graphicsUi?.checking != true,
                            shape = RoundedCornerShape(50),
                        ) {
                            Text(if (graphicsUi?.checking == true) "Asking…" else "Check what it draws with")
                        }
                        // VirGL is Droidspaces' switch, not this app's: the app can
                        // flip the documented key, and says whose setting it is.
                        // The Droidspaces half is the app's to set, so the action is
                        // offered whenever that half is off and the Termux half can
                        // serve it.
                        if (graphicsUi?.toggles?.virgl == false && graphicsUi?.host?.virgl?.binary == true) {
                            OutlinedButton(
                                onClick = {
                                    vm.setVirgl(name, true) { error ->
                                        scope.launch {
                                            snackbar.showSnackbar(
                                                error
                                                    ?: "VirGL is on in Droidspaces for $name. It takes effect at the next start."
                                            )
                                        }
                                    }
                                },
                                enabled = container?.running != true && graphicsUi?.busy != true,
                                shape = RoundedCornerShape(50),
                            ) { Text("Turn on VirGL in Droidspaces") }
                        }
                    }
                    graphicsUi?.renderer?.let { answer ->
                        Spacer(Modifier.height(10.dp))
                        Text(
                            answer,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "A change takes effect at the next launch.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                // The driver inside the container, chosen from what this phone actually
                // is and what the container already has. Nothing is installed when the
                // container already has a driver, or when no package is known for the
                // combination.
                SectionTitle("Driver in the container")
                val gpuHere = gpuByName[name]
                if (gpuHere?.plan == null) {
                    Text(
                        if (gpuHere?.busy == true) "Reading this phone and the container…"
                        else "This phone's GPU and the container's own files are read here to choose a driver.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        gpuHere.plan.detected,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(gpuHere.plan.action, style = MaterialTheme.typography.bodySmall)
                    if (gpuHere.plan.install) {
                        Spacer(Modifier.height(6.dp))
                        FilledTonalButton(
                            onClick = { vm.installGpu(name) },
                            enabled = !gpuHere.busy && container?.running == true,
                            shape = RoundedCornerShape(50),
                        ) { Text(if (gpuHere.busy) "Installing…" else "Install the driver") }
                        if (container?.running != true) {
                            Text(
                                "Start the container first: the driver is installed inside it.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    gpuHere.result?.let {
                        Spacer(Modifier.height(6.dp))
                        Text(it, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { vm.loadGpu(name) }, shape = RoundedCornerShape(50)) {
                        Text("Read again")
                    }
                }
                }
            }


                SectionTitle("Network")
                val netHere = netByName[name]
                if (netHere == null) {
                    Text(
                        "Reading this container's network setting…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        "Mode in its own config: ${netHere.mode}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        netHere.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (netHere.sharesHost == true && netHere.mode != "host") MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (netHere.mode != "nat") {
                        TextButton(
                            onClick = {
                                vm.useNat(name) { error ->
                                    scope.launch {
                                        snackbar.showSnackbar(
                                            error ?: "net_mode is nat now; Droidspaces reads it at the next start"
                                        )
                                    }
                                }
                            },
                            shape = RoundedCornerShape(50),
                        ) { Text("Use NAT (applies at the next start)") }
                    }
                }

                SectionTitle("Desktop")
                Text(
                    "How this distro starts its desktop. Only used when the container has no zygone unit of its own.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = desktopCommandDraft,
                    onValueChange = { desktopCommandDraft = it },
                    label = { Text("Command, for example /usr/bin/phosh-session") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                // The accounts are the container's own, read from its /etc/passwd,
                // not a name typed from memory. The account chosen here is the one
                // that owns the desktop's files.
                val here = accountsByName[name]
                val chosen = here?.accounts?.firstOrNull { it.name == desktopUserDraft }
                Text("User", style = MaterialTheme.typography.titleSmall)
                if (chosen != null) {
                    Text(
                        "${chosen.name} · uid ${chosen.uid} · ${chosen.home}" +
                            if (chosen.ownsFiles) " · holds files" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (here?.accounts?.isNotEmpty() == true) {
                    Text(
                        "$desktopUserDraft is not an account in this distro",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                when {
                    here == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Reading the accounts in $name…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    here.accounts.isEmpty() -> Column {
                        Text(
                            "Could not read the accounts in this distro: ${here.error ?: "no answer"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = desktopUserDraft,
                            onValueChange = { desktopUserDraft = it },
                            label = { Text("Name the account yourself") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    else -> Column {
                        here.accounts.forEach { account ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        desktopUserDraft = account.name
                                        vm.setDesktopCommand(name, desktopCommandDraft, account.name)
                                    }
                                    .padding(vertical = 4.dp),
                            ) {
                                RadioButton(
                                    selected = desktopUserDraft == account.name,
                                    onClick = {
                                        desktopUserDraft = account.name
                                        vm.setDesktopCommand(name, desktopCommandDraft, account.name)
                                    },
                                )
                                Column {
                                    Text(
                                        account.name + if (account.name == "root") " · system" else "",
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        "uid ${account.uid} · ${account.home}" +
                                            if (account.ownsFiles) " · holds files" else "",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        TextButton(
                            onClick = { vm.loadAccounts(name) },
                            shape = RoundedCornerShape(50),
                        ) { Text("Read the accounts again") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = {
                            vm.setDesktopCommand(name, desktopCommandDraft, desktopUserDraft)
                            scope.launch { snackbar.showSnackbar("Saved for $name") }
                        },
                        shape = RoundedCornerShape(50),
                    ) { Text("Save") }
                    OutlinedButton(
                        onClick = {
                            finding = true
                            scope.launch {
                                val plan = dev.auroxion.distros.data.DesktopLauncher.discover(name)
                                desktopCommandDraft = plan.command.orEmpty()
                                desktopUserDraft = plan.user
                                finding = false
                            }
                        },
                        enabled = !finding,
                        shape = RoundedCornerShape(50),
                    ) { Text(if (finding) "Looking…" else "Find it") }
                }
                if (finding) LinearProgressIndicator(Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
            }
        }
    }

    if (editLook) {
        ModalBottomSheet(onDismissRequest = { editLook = false }) {
            DistroEditSheet(
                containerName = name,
                look = container?.look ?: dev.auroxion.distros.data.DistroLook.Look(),
                onChange = { vm.setLook(name, it) },
                onReset = { vm.resetLook(name) },
            )
        }
    }

    if (editLook) {
        ModalBottomSheet(onDismissRequest = { editLook = false }) {
            DistroEditSheet(
                containerName = name,
                look = container?.look ?: dev.auroxion.distros.data.DistroLook.Look(),
                onChange = { vm.setLook(name, it) },
                onReset = { vm.resetLook(name) },
            )
        }
    }

    val zygoneWarning by vm.zygoneWarning.collectAsState()
    zygoneWarning?.let { warning ->
        AlertDialog(
            onDismissRequest = { vm.dismissPendingLaunch() },
            title = { Text("zygone is already running") },
            text = { Text(warning.text) },
            confirmButton = {
                TextButton(onClick = { vm.confirmPendingLaunch() }) { Text("Start anyway") }
            },
            dismissButton = {
                TextButton(onClick = { vm.dismissPendingLaunch() }) { Text("Leave it") }
            },
        )
    }

    if (confirmUninstall) {
        ModalBottomSheet(onDismissRequest = { confirmUninstall = false }, sheetState = sheetState) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Delete $name?", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Everything inside the container is deleted: packages, files, accounts, anything made in it. No copy is kept here or in Droidspaces. Getting the distro back means installing it again from a feed or a file.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = {
                        scope.launch {
                            confirmUninstall = false
                            uninstalling = true
                            vm.uninstall(name) { failure ->
                                uninstalling = false
                                if (failure == null) {
                                    scope.launch { snackbar.showSnackbar("$name is deleted. Nothing was kept.") }
                                    env.nav.backToLibrary()
                                } else {
                                    error = failure
                                    scope.launch { snackbar.showSnackbar(failure) }
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(50),
                ) { Text("Delete it") }
                FilledTonalButton(
                    onClick = { confirmUninstall = false },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(50),
                ) { Text("Keep it") }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun RowItem(title: String, subtitle: String, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Filled.KeyboardArrowRight, contentDescription = null)
        }
    }
}
