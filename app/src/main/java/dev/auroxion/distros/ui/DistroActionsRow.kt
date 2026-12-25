package dev.auroxion.distros.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * The distro's actions as one row of expressive buttons.
 *
 * Four things that used to be four explained rows, now one thumb-height row: each
 * is a squircle that presses with a spring, with its name under it. The sentence
 * that used to sit beside the row is not gone: a long press opens it, so the row
 * stays short without becoming a puzzle. The destructive one is drawn in the error
 * colours and sits last, where a thumb reaches it by intent rather than by habit.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DistroActionsRow(
    running: Boolean,
    desktopDetail: String,
    onStartAgain: () -> Unit,
    onDesktop: () -> Unit,
    onShortcut: () -> Unit,
    launching: Boolean,
    onLogs: () -> Unit,
    onExplain: (String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val startWhy = "The full chain: zygone stop, its daemon, the container, the desktop. This is what Launch does when nothing is running."
    val desktopWhy = desktopDetail
    val shortcutWhy = "Asks Android to pin this distro's shortcut, so one tap opens the starting box and the desktop. The launcher shows its own confirm."
    val logsWhy = "This launch's record: every command it ran, zygone's log, and the container's. Copy takes all of it."

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        // Not while a launch is in flight: the primary button on the screen already
        // says "Starting ...", and the row must not say it a second time.
        if (running && !launching) {
            ActionButton(
                label = "Start again",
                icon = Icons.Filled.Refresh,
                why = startWhy,
                onClick = onStartAgain,
                onExplain = onExplain,
            )
        }
        ActionButton(
            label = "Shortcut",
            icon = Icons.Filled.Share,
            why = shortcutWhy,
            onClick = onShortcut,
            onExplain = onExplain,
        )
        ActionButton(
            label = "Logs",
            icon = Icons.Filled.List,
            why = logsWhy,
            onClick = onLogs,
            onExplain = onExplain,
        )
        ActionButton(
            label = "Options",
            icon = Icons.Filled.Settings,
            why = desktopWhy,
            onClick = onDesktop,
            onExplain = onExplain,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ActionButton(
    label: String,
    icon: ImageVector,
    why: String,
    onClick: () -> Unit,
    onExplain: (String, String) -> Unit,
    destructive: Boolean = false,
    busy: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // Expressive press: it sinks and softens, then springs back.
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = 700f),
        label = "action-press",
    )
    val container = if (destructive) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    val content = if (destructive) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(72.dp)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
                onLongClick = { onExplain(label, why) },
            )
            .padding(vertical = 4.dp),
    ) {
        Surface(
            modifier = Modifier
                .size(60.dp)
                .scale(scale),
            shape = RoundedCornerShape(percent = if (pressed) 50 else 34),
            color = container,
        ) {
            Column(
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (busy) {
                    AppLoading(size = 22.dp, color = content)
                } else {
                    Icon(icon, contentDescription = label, tint = content, modifier = Modifier.size(24.dp))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
