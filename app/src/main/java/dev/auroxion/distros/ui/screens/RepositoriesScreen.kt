package dev.auroxion.distros.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.auroxion.distros.data.Downloads
import dev.auroxion.distros.data.FeedEntry
import dev.auroxion.distros.service.InstallService
import dev.auroxion.distros.ui.DistroMark
import dev.auroxion.distros.ui.EmptyLine
import dev.auroxion.distros.ui.ExpressiveRefreshIndicator
import dev.auroxion.distros.ui.ScreenScaffold
import dev.auroxion.distros.ui.SectionTitle
import dev.auroxion.distros.ui.SkeletonCard
import dev.auroxion.distros.ui.StateCard
import dev.auroxion.distros.ui.nav.Dest
import dev.auroxion.distros.ui.nav.NavEnv

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RepositoriesScreen(env: NavEnv) {
    val vm = env.vm
    val feeds by vm.feeds.collectAsState()
    val catalog by vm.catalog.collectAsState()
    val context = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(Unit) { vm.loadCatalog() }

    LaunchedEffect(catalog.error) {
        val error = catalog.error ?: return@LaunchedEffect
        val result = snackbar.showSnackbar(error, actionLabel = "Retry", duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) vm.loadCatalog()
    }

    ScreenScaffold(
        env = env,
        title = "Repositories",
        actions = {
            IconButton(onClick = { vm.loadCatalog() }) {
                Icon(Icons.Filled.Refresh, contentDescription = "Reload")
            }
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = "More")
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("Add a feed") }, onClick = { menuOpen = false; adding = true })
                DropdownMenuItem(text = { Text("Reload every feed") }, onClick = { menuOpen = false; vm.loadCatalog() })
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = catalog.loading,
            onRefresh = { vm.loadCatalog() },
            indicator = { ExpressiveRefreshIndicator(catalog.loading, Modifier.align(Alignment.TopCenter)) },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item("feeds-title") { SectionTitle("Feeds") }
                items(feeds, key = { it.url }) { feed ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        shape = RoundedCornerShape(24.dp),
                    ) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(feed.name, style = MaterialTheme.typography.titleSmall)
                                Text(feed.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                            if (feeds.size > 1) {
                                IconButton(onClick = { vm.removeFeed(feed.url) }) {
                                    Icon(Icons.Filled.Clear, contentDescription = "Remove feed")
                                }
                            }
                        }
                    }
                }

                item("builds-title") { SectionTitle("Builds for ${vm.preflight.value.deviceArch.ifBlank { "this phone" }}") }

                if (catalog.loading && catalog.entries.isEmpty()) {
                    items(3) { index -> SkeletonCard(lines = if (index == 0) 3 else 2) }
                }

                if (!catalog.loading && catalog.entries.isEmpty() && catalog.error == null) {
                    item("none") {
                        EmptyLine("No builds in these feeds yet. Reload, or add another feed from the menu.")
                    }
                }

                items(catalog.entries, key = { it.feedUrl + it.downloadUrl }) { entry ->
                    BuildCard(env, entry) {
                        val id = "install-" + System.currentTimeMillis()
                        InstallService.start(
                            context = context,
                            id = id,
                            distro = entry.name,
                            url = entry.downloadUrl,
                            sha256 = entry.sha256,
                            fileName = Downloads.fileNameFor(entry),
                            sizeBytes = entry.sizeBytes,
                        )
                        env.nav.push(Dest.Installing(id))
                    }
                }
            }
        }
    }

    if (adding) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("Add a feed") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "A feed is a rootfs.json on https. It adds installable builds and nothing else.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true)
                    OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("https://…/rootfs.json") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.addFeed(name, url)
                        adding = false
                        vm.loadCatalog()
                    },
                    enabled = url.startsWith("https://"),
                ) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun BuildCard(env: NavEnv, entry: FeedEntry, onInstall: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = RoundedCornerShape(28.dp),
    ) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DistroMark(entry.name)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(entry.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        listOfNotNull(
                            entry.author.takeIf { it.isNotBlank() },
                            entry.architecture.takeIf { it.isNotBlank() },
                            entry.buildDate.takeIf { it.isNotBlank() },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (entry.description.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(entry.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (entry.sizeBytes > 0) "%.1f MB".format(entry.sizeBytes / (1024.0 * 1024.0)) else "size unknown",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                FilledTonalButton(onClick = onInstall, shape = RoundedCornerShape(50)) { Text("Install") }
            }
        }
    }
}
