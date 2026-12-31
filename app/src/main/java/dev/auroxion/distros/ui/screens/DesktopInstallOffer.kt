package dev.auroxion.distros.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.auroxion.distros.data.DesktopInstall
import dev.auroxion.distros.data.Registry
import dev.auroxion.distros.ui.nav.NavEnv

/**
 * "This distro is here, but it has no graphical environment on it."
 *
 * The dialog is a real path, not a stub: it reads the family from the container's
 * own /etc/os-release, shows the exact command before anything runs, and only runs
 * it on the tap. A family with no package set says so and shows no command. While
 * it runs, the same card shows the package manager's stage and elapsed time, and
 * can stop it.
 */
@Composable
fun DesktopInstallOffer(env: NavEnv, name: String) {
    val vm = env.vm
    val installs by Registry.deskInstalls.collectAsState()
    val state = installs[name]
    var plan by remember(name) { mutableStateOf<DesktopInstall.Plan?>(null) }
    var kdePlan by remember(name) { mutableStateOf<DesktopInstall.Plan?>(null) }
    var plasmaPlan by remember(name) { mutableStateOf<DesktopInstall.Plan?>(null) }
    var reading by remember(name) { mutableStateOf<DesktopInstall.Reading?>(null) }
    // Which of the plan's packages the image already carries: the card has to say
    // whether this downloads anything, because the container may have no network.
    var present by remember(name) { mutableStateOf<List<String>>(emptyList()) }
    var asking by remember(name) { mutableStateOf(false) }

    // The plan is read when the offer is shown, not when it is installed, so the
    // command in the dialog is the command that will run.
    LaunchedEffect(name, asking) {
        if (asking && plan == null && reading == null) {
            val r = runCatching { DesktopInstall.read(name) }.getOrNull()
            reading = r ?: DesktopInstall.Reading("", "", "")
            plan = r?.let { DesktopInstall.plan(it) }
            kdePlan = r?.let { DesktopInstall.kdePlan(it) }
            plasmaPlan = r?.let { DesktopInstall.plasmaPlan(it) }
            plan?.let { p -> present = runCatching { DesktopInstall.present(name, p) }.getOrDefault(emptyList()) }
        }
    }

    if (asking) {
        val known = plan
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("No graphical environment") },
            text = {
                Column {
                    Text("$name is here, but it doesn't seem to have a graphical environment on it.")
                    Spacer(Modifier.height(12.dp))
                    if (known == null) {
                        Text(
                            buildString {
                                append("This container says ")
                                append(
                                    listOfNotNull(
                                        reading?.id?.takeIf { it.isNotBlank() }?.let { "ID=$it" },
                                        reading?.idLike?.takeIf { it.isNotBlank() }?.let { "ID_LIKE=$it" },
                                    ).joinToString(" and ").ifBlank { "(it gave no /etc/os-release)" }
                                )
                                append(". This app has a package set for Alpine, Debian, Arch and Fedora only, so it ")
                                append("will not invent a package name for this one. Nothing will be installed.")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Text(
                            "Install ${known.packages.joinToString(" ")} with ${known.manager} (${known.family}).",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        ) {
                            Text(
                                known.command,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            known.source,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            buildString {
                                val total = known.packages.size
                                val have = present.size
                                val need = total - have
                                when {
                                    need <= 0 -> append("All $total packages are already in the image, so this installs nothing and downloads nothing. Only the desktop's own setup files are written.")
                                    have == 0 -> append("None of the $total packages are in the image: all of them are downloaded from ${known.mirrorHost} over the network, so $name needs a working network before this can run.")
                                    else -> append("$have of the $total packages are already in the image; the other $need are downloaded from ${known.mirrorHost} over the network.")
                                }
                                append(" It is run inside $name by its own package manager, after checking the container can reach the network. Nothing else in the container is changed.")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                if (known != null) {
                    TextButton(onClick = {
                        asking = false
                        vm.installDesktop(name, DesktopInstall.PHOSH)
                    }) { Text("Install Phosh") }
                    // GNOME goes through the same path with a different package set
                    // and a different session binary, not a second architecture.
                    TextButton(onClick = {
                        asking = false
                        vm.installDesktop(name, DesktopInstall.GNOME)
                    }) { Text("Install GNOME") }
                }
                // Plasma Mobile is the other real path, and it is set up in its own
                // order: packages, then KDE's own files, and the screen last.
                kdePlan?.let {
                    TextButton(onClick = {
                        asking = false
                        vm.installKde(name)
                    }) { Text("Set up Plasma Mobile") }
                }
                plasmaPlan?.let {
                    TextButton(onClick = {
                        asking = false
                        vm.installPlasma(name)
                    }) { Text("Set up Plasma") }
                }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
        )
    }

    state?.let { s ->
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = if (s.failure != null) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.tertiaryContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (s.family.isNotBlank()) "Installing a desktop (${s.family})" else "A desktop",
                    style = MaterialTheme.typography.titleSmall,
                    color = if (s.failure != null) MaterialTheme.colorScheme.onErrorContainer
                    else MaterialTheme.colorScheme.onTertiaryContainer,
                )
                Text(
                    if (s.running && s.elapsedSec > 0) "${s.stage}, ${s.elapsedSec}s" else s.stage,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (s.failure != null) MaterialTheme.colorScheme.onErrorContainer
                    else MaterialTheme.colorScheme.onTertiaryContainer,
                )
                if (s.running) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (s.command.isNotBlank()) {
                    Text(
                        s.command,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (s.failure != null) MaterialTheme.colorScheme.onErrorContainer
                        else MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
                s.failure?.let { why ->
                    Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (s.running) {
                        TextButton(onClick = { vm.cancelInstallDesktop(name) }) { Text("Stop") }
                    } else if (s.failure != null) {
                        TextButton(onClick = { asking = true }) { Text("Try again") }
                    }
                }
            }
        }
    }

    if (state == null) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.tertiaryContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("No desktop in $name", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
                Text(
                    "$name is here, but it doesn't seem to have a graphical environment on it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
                TextButton(onClick = { asking = true }) { Text("Install a desktop…") }
            }
        }
    }
}
