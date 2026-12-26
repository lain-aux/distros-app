package dev.auroxion.distros.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.auroxion.distros.data.DesktopLauncher
import dev.auroxion.distros.data.Ds
import dev.auroxion.distros.data.Journal
import dev.auroxion.distros.data.SessionLog
import dev.auroxion.distros.data.Zy
import dev.auroxion.distros.ui.CopyLogButton

/**
 * The logs, in a sheet instead of on the screen.
 *
 * What is shown is this session's own record: the journal is truncated when a
 * launch begins, so the copy is what this launch did and nothing from earlier
 * ones. The two logs that belong to other programs, zygone's and the container's,
 * are read fresh when the sheet opens, so a copy taken after the app was restarted
 * still has them. A failure is shown here too, at the top, in full.
 */
@Composable
fun LogSheet(
    name: String,
    failure: String?,
    onCopied: (String) -> Unit,
) {
    var journal by remember { mutableStateOf("") }
    var containerLog by remember { mutableStateOf("") }
    var zygoneLog by remember { mutableStateOf("") }
    var zygoneStatus by remember { mutableStateOf("") }
    var desktopLog by remember { mutableStateOf("") }

    LaunchedEffect(name) {
        journal = Journal.text()
        containerLog = runCatching { Ds.logTail(name, 40) }.getOrDefault("")
        zygoneStatus = runCatching { Zy.status().text }.getOrDefault("")
        // From where this session begins in zygone's log, never from the top:
        // the daemon's log still holds what earlier launches did.
        zygoneLog = runCatching { Zy.logForSession(SessionLog.baseline()) }.getOrDefault("")
        // The whole of the desktop's own log, not a tail: the reason a session
        // died is usually not in its last twenty lines.
        desktopLog = runCatching { DesktopLauncher.logTail(name, 400) }.getOrDefault("")
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Logs", style = MaterialTheme.typography.headlineSmall)
        Text(
            "$name · this launch only",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // The copy comes first, above the failure block in particular: a failure text
        // fills a phone screen, and a button placed under it is a button nobody
        // reaches. The payload still carries the whole failure text.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            CopyLogButton(onCopied = onCopied) {
                buildString {
                    append("Distros: $name\n")
                    if (!failure.isNullOrBlank()) append("Failure: $failure\n")
                    append("\nThis launch:\n").append(journal.ifBlank { "(nothing recorded)" })
                    append("\n\nzygone status:\n").append(zygoneStatus)
                    append("\n\nzygone's log, this session only (${Zy.LOG}):\n").append(zygoneLog.ifBlank { "(empty)" })
                    append("\n\nThe container's log (${Ds.logPath(name)}):\n").append(containerLog.ifBlank { "(no log yet)" })
                    append("\n\nThe desktop's own log (/tmp/zygone-desktop.log):\n").append(desktopLog.ifBlank { "(no log yet)" })
                }
            }
        }

        if (!failure.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.errorContainer,
            ) {
                Text(
                    // Capped here so the sheet can still be scrolled to the logs; the
                    // copy above carries the whole text.
                    dev.auroxion.distros.data.FailurePanel.short(failure),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                )
            }
        }

        LogBlock("This launch", journal.ifBlank { "Nothing recorded yet." })
        LogBlock(
            "zygone, this session only (${Zy.LOG})",
            (zygoneStatus + "\n\n" + zygoneLog).trim().ifBlank { "Empty." },
        )
        LogBlock("The container (${Ds.logPath(name)})", containerLog.ifBlank { "No log yet." })
        LogBlock(
            "The desktop's own log (/tmp/zygone-desktop.log in the container)",
            desktopLog.ifBlank { "No log yet: the desktop has not been started in this container." },
        )

        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun LogBlock(title: String, body: String) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
        ) {
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 180.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
            )
        }
    }
}
