package dev.auroxion.distros.ui.screens

import android.net.Uri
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.auroxion.distros.data.CheckLine
import dev.auroxion.distros.data.Downloads
import dev.auroxion.distros.data.RootfsCheck
import dev.auroxion.distros.ui.CheckRow
import dev.auroxion.distros.ui.ScreenScaffold
import dev.auroxion.distros.ui.SectionTitle
import dev.auroxion.distros.ui.StateCard
import dev.auroxion.distros.ui.nav.NavEnv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun FromFileScreen(env: NavEnv, uriString: String, fileName: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var checks by remember { mutableStateOf<List<CheckLine>?>(null) }
    var containerName by remember { mutableStateOf(fileName.substringBeforeLast(".tar").substringBeforeLast(".tar")) }
    var working by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(uriString) {
        withContext(Dispatchers.IO) {
            runCatching {
                val target = File(context.cacheDir, "picked.tar")
                context.contentResolver.openInputStream(Uri.parse(uriString))?.use { input ->
                    target.outputStream().use { out -> input.copyTo(out) }
                }
                checks = RootfsCheck.inspect(target)
            }.onFailure {
                checks = listOf(CheckLine("Archive", dev.auroxion.distros.data.Tri.Unknown, it.message ?: "could not be read"))
            }
        }
    }

    ScreenScaffold(env = env, title = "From a file") { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(fileName, style = MaterialTheme.typography.titleMedium)
            Text(
                "Read out of the archive itself, without extracting it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(6.dp))
            val lines = checks
            if (lines == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Text("Reading the archive, without extracting it", style = MaterialTheme.typography.bodySmall)
            } else {
                lines.forEach { CheckRow(it) }
            }

            Spacer(Modifier.height(10.dp))
            SectionTitle("Container name")
            OutlinedTextField(
                value = containerName,
                onValueChange = { containerName = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("What Droidspaces will call it") },
            )

            Spacer(Modifier.height(10.dp))
            result?.let {
                StateCard(title = "Done", body = it, container = MaterialTheme.colorScheme.secondaryContainer)
            }

            Button(
                onClick = {
                    working = true
                    scope.launch {
                        val target = File(context.cacheDir, "picked.tar")
                        val name = fileName
                        val saved = withContext(Dispatchers.IO) { Downloads.publish(context, name, target) }
                        val handed = if (saved) Downloads.handOff(context, name) else false
                        result = when {
                            !saved -> "Could not write $name into Downloads. Nothing was handed over."
                            !handed -> "The tarball is in Downloads as $name, but Droidspaces did not open on it. Open Droidspaces and install it from there."
                            else -> "Saved as $name and handed to Droidspaces. Its installer is open; finish it there."
                        }
                        working = false
                    }
                },
                enabled = !working && checks != null,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(50),
            ) {
                Text(if (working) "Handing over…" else "Save to Downloads and hand to Droidspaces")
            }

            Text(
                "The name is kept for the hand-off only. Droidspaces reads the tarball's own name from Downloads, so nothing here renames the file.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
