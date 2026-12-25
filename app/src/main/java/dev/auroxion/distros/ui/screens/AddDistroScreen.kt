package dev.auroxion.distros.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.auroxion.distros.ui.ScreenScaffold
import dev.auroxion.distros.ui.SetupStep
import dev.auroxion.distros.ui.StateCard
import dev.auroxion.distros.ui.nav.Dest
import dev.auroxion.distros.ui.nav.NavEnv

@Composable
fun AddDistroScreen(env: NavEnv) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val name = uri.lastPathSegment?.substringAfterLast('/') ?: "rootfs.tar.gz"
            env.nav.push(Dest.FromFile(uri.toString(), name))
        }
    }

    ScreenScaffold(env = env, title = "Add a distro") { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SetupStep(step = 1, of = 3, label = "Source")
            Text(
                "Two ways in. A repository is a catalogue of builds; a file is one you already have.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            WayCard(
                title = "From a repository",
                body = "Browse feeds of zygone-prepared builds, filtered to this phone's architecture. Nothing is polled; you reload when you want to.",
                onClick = { env.nav.push(Dest.Repositories) },
            )
            WayCard(
                title = "From a file",
                body = "Pick a rootfs tarball already on the phone. Its checks are shown before anything is handed to Droidspaces.",
                onClick = { picker.launch(arrayOf("application/gzip", "application/x-gzip", "application/x-xz", "application/octet-stream", "*/*")) },
            )

            WayCard(
                title = "Which desktop",
                body = "Phosh, set up the way the image's own desktop command expects it. This is a step of its own so more can be added without reworking the flow.",
                onClick = { env.nav.push(Dest.DesktopChoice) },
            )

            Spacer(Modifier.height(8.dp))
            StateCard(
                title = "What happens next",
                body = "Either way the tarball ends up in Downloads and Droidspaces' own installer opens on it. This app never extracts a rootfs; Droidspaces validates it, fixes the Android side and writes the image.",
                container = MaterialTheme.colorScheme.surfaceContainer,
            )
        }
    }
}

@Composable
private fun WayCard(title: String, body: String, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(32.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(Modifier.padding(22.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(6.dp))
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            Icon(Icons.Filled.KeyboardArrowRight, contentDescription = null)
        }
    }
}
