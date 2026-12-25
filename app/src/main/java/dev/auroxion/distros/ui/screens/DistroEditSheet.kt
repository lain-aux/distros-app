package dev.auroxion.distros.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.auroxion.distros.data.DistroLook
import dev.auroxion.distros.ui.DISTRO_MARK_LABELS
import dev.auroxion.distros.ui.DistroMark
import dev.auroxion.distros.ui.markFor

/**
 * Editing what the app shows for a distro: its display name, its mark, its accent.
 *
 * The container's own name is the identity and is shown underneath as fixed, so
 * nobody expects this to rename the container. Nothing here runs a command or
 * touches Droidspaces' directory: it is a local preference, saved as it is changed.
 */
@Composable
fun DistroEditSheet(
    containerName: String,
    look: DistroLook.Look,
    onChange: (DistroLook.Look) -> Unit,
    onReset: () -> Unit,
) {
    var name by remember(containerName) { mutableStateOf(look.displayName.orEmpty()) }

    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 560.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Edit this distro", style = MaterialTheme.typography.headlineSmall)
        Text(
            "What this app shows. The container's name in Droidspaces stays $containerName; nothing here renames it or changes the container.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            DistroMark(containerName, size = 56.dp)
            Spacer(Modifier.width(16.dp))
            Column {
                Text(name.ifBlank { containerName }, style = MaterialTheme.typography.titleMedium)
                Text(containerName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        OutlinedTextField(
            value = name,
            onValueChange = { typed ->
                // A sensible limit, and empty means the container's own name.
                val clean = typed.take(24)
                name = clean
                onChange(look.copy(displayName = clean.ifBlank { null }))
            },
            label = { Text("Display name") },
            supportingText = { Text("Empty shows $containerName.") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Text("Mark", style = MaterialTheme.typography.titleSmall)
        Text(
            "Every mark is drawn from the distribution's own artwork. A distro with no mark here uses its initials, which is the honest fallback rather than a borrowed logo.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                MarkChoice(selected = look.mark == null, label = "Own", painter = null, initials = containerName.take(2).uppercase()) {
                    onChange(look.copy(mark = null))
                }
            }
            items(DISTRO_MARK_LABELS.keys.toList()) { key ->
                MarkChoice(selected = look.mark == key, label = DISTRO_MARK_LABELS[key] ?: key, painter = markFor(key)) {
                    onChange(look.copy(mark = key))
                }
            }
        }

        Text("Accent", style = MaterialTheme.typography.titleSmall)
        // A real picker, not a palette: hue and lightness with a hex field, the
        // current value as a swatch, and Default to clear it.
        val current = look.accentArgb
        var hue by remember(current) {
            mutableStateOf(
                if (current != null) {
                    val c = androidx.compose.ui.graphics.Color(current)
                    val hsv = FloatArray(3)
                    android.graphics.Color.colorToHSV(current, hsv)
                    hsv[0]
                } else 210f
            )
        }
        var light by remember(current) {
            mutableStateOf(
                if (current != null) {
                    val hsv = FloatArray(3)
                    android.graphics.Color.colorToHSV(current, hsv)
                    hsv[2].coerceIn(0.2f, 0.95f)
                } else 0.55f
            )
        }
        fun picked(h: Float, l: Float): Int =
            android.graphics.Color.HSVToColor(floatArrayOf(((h % 360f) + 360f) % 360f, 0.55f, l.coerceIn(0.2f, 0.95f)))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(44.dp)
                    .background(
                        androidx.compose.ui.graphics.Color(current ?: picked(hue, light)),
                        RoundedCornerShape(percent = 40),
                    )
                    .border(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant,
                        RoundedCornerShape(percent = 40),
                    ),
            )
            Spacer(Modifier.width(14.dp))
            Text(
                current?.let { String.format("#%06X", 0xFFFFFF and it) } ?: "Default (the theme's colour)",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Text("Hue", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        androidx.compose.material3.Slider(
            value = hue,
            onValueChange = {
                hue = it
                onChange(look.copy(accentArgb = picked(hue, light)))
            },
            valueRange = 0f..360f,
            modifier = Modifier.fillMaxWidth(),
        )
        Text("Lightness", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        androidx.compose.material3.Slider(
            value = light,
            onValueChange = {
                light = it
                onChange(look.copy(accentArgb = picked(hue, light)))
            },
            valueRange = 0.2f..0.95f,
            modifier = Modifier.fillMaxWidth(),
        )

        var hex by remember(current) {
            mutableStateOf(current?.let { String.format("%06X", 0xFFFFFF and it) } ?: "")
        }
        OutlinedTextField(
            value = hex,
            onValueChange = { typed ->
                // Only hex characters, at most six; a valid value is applied, an
                // incomplete one is left alone rather than half-applied.
                val clean = typed.uppercase().filter { it in "0123456789ABCDEF" }.take(6)
                hex = clean
                if (clean.length == 6) {
                    clean.toIntOrNull(16)?.let { rgb ->
                        onChange(look.copy(accentArgb = (0xFF000000.toInt() or rgb)))
                    }
                }
            },
            label = { Text("Hex") },
            prefix = { Text("#") },
            supportingText = { Text("Six hex digits. Empty or Default follows the theme.") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        TextButton(onClick = {
            hex = ""
            onChange(look.copy(accentArgb = null))
        }) { Text("Default colour") }

        Text(
            "This reaches the distro's shortcut too, its label and its icon. A shortcut already pinned to the home screen is Android's own copy: it keeps the old icon until it is pinned again, which no app can do silently.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(4.dp))
        TextButton(onClick = {
            name = ""
            onReset()
        }) { Text("Reset all three") }
    }
}

@Composable
private fun MarkChoice(
    selected: Boolean,
    label: String,
    painter: Int?,
    initials: String = "",
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .size(56.dp)
            .clickable(onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (painter != null) {
                Icon(
                    painter = painterResource(painter),
                    contentDescription = label,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(26.dp),
                )
            } else {
                Text(initials, style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

@Composable
private fun AccentChoice(
    selected: Boolean,
    colour: androidx.compose.ui.graphics.Color,
    label: String,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(40.dp)
                .background(colour, RoundedCornerShape(percent = 40))
                .border(
                    width = if (selected) 3.dp else 1.dp,
                    color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant,
                    shape = RoundedCornerShape(percent = 40),
                )
                .clickable(onClick = onClick),
        )
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
