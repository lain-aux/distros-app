package dev.auroxion.distros.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.auroxion.distros.data.DesktopOption
import dev.auroxion.distros.data.Desktops
import dev.auroxion.distros.ui.ScreenScaffold
import dev.auroxion.distros.ui.SectionTitle
import dev.auroxion.distros.ui.SetupStep
import dev.auroxion.distros.ui.nav.NavEnv

/**
 * The install step that asks which desktop the distro is for.
 *
 * One decision, on one screen, at thumb height: the options are large cards, the
 * chosen one is the only one that can be continued with, and the button sits at
 * the bottom where a hand already is. Phosh is the only one that is built; the
 * others are shown with the reason they are not, so adding one later is a new
 * entry in Desktops.options and nothing else.
 */
@Composable
fun DesktopChoiceScreen(env: NavEnv) {
    val settings by env.vm.settings.collectAsState()
    var chosen by remember { mutableStateOf(settings.desktopChoice.ifBlank { Desktops.PHOSH }) }

    ScreenScaffold(env = env, title = "Which desktop") { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SetupStep(step = 2, of = 3, label = "Desktop")
            Text(
                "The distro comes with a desktop, and this is where it is chosen. One is enough to start with; the rest arrive as they are built.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SectionTitle("Desktops")
            Desktops.options.forEach { option ->
                DesktopRow(
                    option = option,
                    selected = chosen == option.id,
                    onSelect = { if (option.available) chosen = option.id },
                )
            }

            Spacer(Modifier.height(10.dp))
            Button(
                onClick = {
                    env.vm.setDesktopChoice(chosen)
                    env.nav.pop()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                shape = RoundedCornerShape(28.dp),
            ) {
                Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text("Use ${Desktops.byId(chosen).label}")
            }
            Text(
                "Used the next time a distro is set up on this phone. A distro already installed keeps the desktop it was set up with.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

@Composable
private fun DesktopRow(option: DesktopOption, selected: Boolean, onSelect: () -> Unit) {
    val container by animateColorAsState(
        targetValue = when {
            selected -> MaterialTheme.colorScheme.primaryContainer
            option.available -> MaterialTheme.colorScheme.surfaceContainerHigh
            else -> MaterialTheme.colorScheme.surfaceContainer
        },
        animationSpec = spring(),
        label = "desktop-card",
    )
    Card(
        onClick = onSelect,
        enabled = option.available,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = container),
    ) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.Top) {
            RadioButton(selected = selected, onClick = onSelect, enabled = option.available)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    option.label,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    option.blurb,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!option.available && option.notYet.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Not yet: ${option.notYet}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (option.packages.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Packages: " + option.packages.entries.joinToString(" · ") { "${it.key}: ${it.value}" },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
