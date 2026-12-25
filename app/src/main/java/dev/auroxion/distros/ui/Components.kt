package dev.auroxion.distros.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.auroxion.distros.R
import dev.auroxion.distros.data.CheckLine
import dev.auroxion.distros.data.DistroLook
import dev.auroxion.distros.data.Tri
import kotlinx.coroutines.launch

/** The distro's own mark, from Simple Icons (CC0 1.0); each mark belongs to its
 * distribution and is used here only to identify it. */
private val DISTRO_LOGOS = listOf(
    "alpine" to R.drawable.ic_distro_alpine,
    "almalinux" to R.drawable.ic_distro_alma,
    "arch" to R.drawable.ic_distro_arch,
    "centos" to R.drawable.ic_distro_centos,
    "debian" to R.drawable.ic_distro_debian,
    "deepin" to R.drawable.ic_distro_deepin,
    "devuan" to R.drawable.ic_distro_devuan,
    "elementary" to R.drawable.ic_distro_elementary,
    "endeavour" to R.drawable.ic_distro_endeavour,
    "fedora" to R.drawable.ic_distro_fedora,
    "garuda" to R.drawable.ic_distro_garuda,
    "gentoo" to R.drawable.ic_distro_gentoo,
    "kali" to R.drawable.ic_distro_kali,
    "kdeneon" to R.drawable.ic_distro_kdeneon,
    "manjaro" to R.drawable.ic_distro_manjaro,
    "mint" to R.drawable.ic_distro_mint,
    "nix" to R.drawable.ic_distro_nixos,
    "opensuse" to R.drawable.ic_distro_opensuse,
    "suse" to R.drawable.ic_distro_opensuse,
    "parrot" to R.drawable.ic_distro_parrot,
    "popos" to R.drawable.ic_distro_popos,
    "raspbian" to R.drawable.ic_distro_raspbian,
    "rocky" to R.drawable.ic_distro_rocky,
    "silverblue" to R.drawable.ic_distro_silverblue,
    "slackware" to R.drawable.ic_distro_slackware,
    "solus" to R.drawable.ic_distro_solus,
    "tumbleweed" to R.drawable.ic_distro_tumbleweed,
    "ubuntu" to R.drawable.ic_distro_ubuntu,
    "void" to R.drawable.ic_distro_void,
    "zorin" to R.drawable.ic_distro_zorin,
)

/** The names the picker shows for each key, in the same order. */
val DISTRO_MARK_LABELS: Map<String, String> = linkedMapOf(
    "alpine" to "Alpine", "almalinux" to "AlmaLinux", "arch" to "Arch",
    "centos" to "CentOS", "debian" to "Debian", "deepin" to "deepin",
    "devuan" to "Devuan", "elementary" to "elementary OS", "endeavour" to "EndeavourOS",
    "fedora" to "Fedora", "garuda" to "Garuda Linux", "gentoo" to "Gentoo",
    "kali" to "Kali Linux", "kdeneon" to "KDE neon", "manjaro" to "Manjaro",
    "mint" to "Linux Mint", "nix" to "NixOS", "opensuse" to "openSUSE",
    "parrot" to "Parrot OS", "popos" to "Pop!_OS", "raspbian" to "Raspberry Pi OS",
    "rocky" to "Rocky Linux", "silverblue" to "Fedora Silverblue", "slackware" to "Slackware",
    "solus" to "Solus", "tumbleweed" to "openSUSE Tumbleweed", "ubuntu" to "Ubuntu",
    "void" to "Void Linux", "zorin" to "Zorin OS",
)

/** Which mark a name gets, if the app has one. A container is named after its
 * image, so the mark is matched on what that name contains. */
fun distroLogoFor(name: String): Int? =
    DISTRO_LOGOS.firstOrNull { name.contains(it.first, ignoreCase = true) }?.second

/** Every mark the app ships, by the key an edit stores. */
val DISTRO_MARK_KEYS: List<String> = DISTRO_LOGOS.map { it.first }.distinct()

/** A mark by its stored key, for a distro whose icon was chosen. */
fun markFor(key: String?): Int? =
    key?.let { k -> DISTRO_LOGOS.firstOrNull { it.first == k }?.second }

/**
 * The distro's mark on its tile: one box, one optical size, never stretched.
 *
 * It reads the stored look itself rather than taking one from a caller, so every
 * surface that shows a distro (row, card, header, sheet preview) shows the same
 * thing, and a change reaches all of them at once. With no look it is exactly as
 * before: the distro's own mark, or its initials.
 */
@Composable
fun DistroMark(name: String, size: Dp = 52.dp) {
    val revision by DistroLook.revisionFlow.collectAsState()
    val look: DistroLook.Look = androidx.compose.runtime.remember(name, revision) { DistroLook.of(name) }
    val logo = markFor(look.mark) ?: distroLogoFor(name)
    val chosen: androidx.compose.ui.graphics.Color? = look.accentArgb?.let { androidx.compose.ui.graphics.Color(it) }
    val tile = chosen ?: MaterialTheme.colorScheme.surfaceContainerHighest
    val initials = (look.displayName?.takeIf { it.isNotBlank() } ?: name).take(2).uppercase()
    Box(
        modifier = Modifier
            .size(size)
            .background(tile, RoundedCornerShape(percent = 30)),
        contentAlignment = Alignment.Center,
    ) {
        if (logo != null) {
            Icon(
                painter = painterResource(logo),
                contentDescription = name,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(size * 0.58f),
            )
        } else {
            Text(
                text = initials,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 4.dp, top = 8.dp, bottom = 4.dp),
    )
}

@Composable
fun StateCard(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    /** A small close in the header: the card can be put away, and only the card. */
    onDismiss: (() -> Unit)? = null,
    content: (@Composable () -> Unit)? = null,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = container),
        shape = RoundedCornerShape(28.dp),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (onDismiss != null) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(
                            androidx.compose.material.icons.Icons.Filled.Close,
                            contentDescription = "Dismiss",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (content != null) {
                Spacer(Modifier.height(14.dp))
                content()
            }
        }
    }
}

@Composable
fun StageRow(
    label: String,
    detail: String,
    state: StageState,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
            when (state) {
                StageState.Done -> Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                StageState.Active -> AppLoading(size = 20.dp)
                StageState.Failed -> Icon(
                    Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp),
                )
                StageState.Pending -> Box(
                    Modifier
                        .size(10.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant, CircleShape)
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (state == StageState.Pending) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onSurface,
            )
            if (detail.isNotBlank()) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

enum class StageState { Pending, Active, Done, Failed }

@Composable
fun CheckRow(line: CheckLine) {
    val (tint, icon) = when (line.state) {
        Tri.Ok -> MaterialTheme.colorScheme.primary to Icons.Filled.Check
        Tri.Fail -> MaterialTheme.colorScheme.error to Icons.Filled.Clear
        Tri.Unknown -> MaterialTheme.colorScheme.outline to Icons.Filled.Warning
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column {
            Text(line.title, style = MaterialTheme.typography.bodyLarge)
            Text(
                line.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun Pill(text: String, selected: Boolean = false, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
fun EmptyLine(text: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 24.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Puts a whole log on the clipboard with the facts needed to read it: what it is,
 * which container, which command ran, which stage it stopped at. Screenshots of a
 * log lose the lines above and below it; this does not.
 */
@Composable
fun CopyLogButton(
    label: String = "Copy logs",
    modifier: Modifier = Modifier,
    onCopied: (String) -> Unit = {},
    text: suspend () -> String,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    OutlinedButton(
        onClick = {
            scope.launch {
                val clip = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clip.setPrimaryClip(ClipData.newPlainText("Distros logs", text()))
                onCopied("Copied to the clipboard")
            }
        },
        modifier = modifier,
        shape = RoundedCornerShape(50),
    ) {
        Text(label)
    }
}

/**
 * Where a setup flow is: one line, three steps, the current one carrying its
 * weight. The shape comes from the first-run wizard PixelPlayer uses (a paged
 * flow, one decision per page, one primary action), without any of its assets.
 */
@Composable
fun SetupStep(step: Int, of: Int, label: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        repeat(of) { index ->
            Box(
                Modifier
                    .weight(if (index + 1 == step) 2f else 1f)
                    .height(4.dp)
                    .background(
                        if (index + 1 <= step) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceContainerHighest,
                        RoundedCornerShape(50),
                    ),
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            "Step $step of $of · $label",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
