package dev.auroxion.distros.ui.screens

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import dev.auroxion.distros.R
import dev.auroxion.distros.shortcut.TrampolineActivity
import dev.auroxion.distros.ui.DistroMark
import dev.auroxion.distros.ui.ScreenScaffold
import dev.auroxion.distros.ui.SectionTitle
import dev.auroxion.distros.ui.StateCard
import dev.auroxion.distros.ui.nav.NavEnv
import kotlinx.coroutines.launch

@Composable
fun ShortcutScreen(env: NavEnv, name: String) {
    val vm = env.vm
    val settings by vm.settings.collectAsState()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    ScreenScaffold(env = env, title = "Shortcut", snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DistroMark(name, size = 72.dp)
                Spacer(Modifier.width(18.dp))
                Column {
                    Text(name, style = MaterialTheme.typography.headlineSmall)
                    Text("Its own icon on the home screen", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            SectionTitle("Accent")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(
                    MaterialTheme.colorScheme.primary,
                    MaterialTheme.colorScheme.secondary,
                    MaterialTheme.colorScheme.tertiary,
                ).forEach { color ->
                    Spacer(
                        Modifier
                            .size(36.dp)
                            .background(color, CircleShape)
                    )
                }
            }
            Text(
                "The tile takes the wallpaper's palette, so the accent follows the phone rather than shipping its own colour.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SectionTitle("Behaviour")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Open straight into the desktop", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "On: the shortcut fires the launch and never opens this app. Off: it opens the distro's screen first.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = settings.openStraightIntoDesktop,
                    onCheckedChange = { vm.setOpenStraightIntoDesktop(it) },
                )
            }

            Spacer(Modifier.height(4.dp))
            Button(
                onClick = {
                    val shortcut = ShortcutInfoCompat.Builder(context, "distro:$name")
                        .setShortLabel(name.take(14))
                        .setLongLabel(name)
                        .setIcon(IconCompat.createWithResource(context, R.drawable.ic_launcher_foreground))
                        .setIntent(
                            Intent(context, TrampolineActivity::class.java)
                                .setAction(TrampolineActivity.ACTION_LAUNCH)
                                .putExtra(TrampolineActivity.EXTRA_NAME, name)
                                .putExtra(TrampolineActivity.EXTRA_STRAIGHT_IN, settings.openStraightIntoDesktop)
                        )
                        .build()
                    val asked = runCatching { ShortcutManagerCompat.requestPinShortcut(context, shortcut, null) }
                        .getOrDefault(false)
                    scope.launch {
                        snackbar.showSnackbar(
                            if (asked) "Shortcut requested. Your launcher may ask you to confirm it."
                            else "This launcher does not take pinned shortcuts. The shortcut is still in the app's long-press menu."
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(50),
            ) { Text("Add to the home screen") }

            StateCard(
                title = "No frame to see",
                body = "The shortcut fires a trampoline activity with a translucent, no-display theme: it starts the launch and finishes in the same frame, so nothing flashes before the desktop. Whether your launcher animates it anyway is one of the things only the phone can answer.",
            )
        }
    }
}
