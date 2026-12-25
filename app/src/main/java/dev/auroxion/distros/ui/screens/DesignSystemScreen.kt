package dev.auroxion.distros.ui.screens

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.auroxion.distros.ui.ScreenScaffold
import dev.auroxion.distros.ui.SectionTitle
import dev.auroxion.distros.ui.nav.NavEnv

@Composable
fun DesignSystemScreen(env: NavEnv) {
    ScreenScaffold(env = env, title = "Design system") { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionTitle("Colour roles, filled from the wallpaper")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Swatch("primary", MaterialTheme.colorScheme.primary)
                Swatch("secondary", MaterialTheme.colorScheme.secondary)
                Swatch("tertiary", MaterialTheme.colorScheme.tertiary)
                Swatch("error", MaterialTheme.colorScheme.error)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Swatch("surface", MaterialTheme.colorScheme.surface)
                Swatch("container", MaterialTheme.colorScheme.surfaceContainerHigh)
                Swatch("highest", MaterialTheme.colorScheme.surfaceContainerHighest)
                Swatch("outline", MaterialTheme.colorScheme.outline)
            }

            SectionTitle("Type scale")
            Text("Display, for the hero", style = MaterialTheme.typography.displaySmall)
            Text("Headline, for a distro's name", style = MaterialTheme.typography.headlineSmall)
            Text("Title, for a card", style = MaterialTheme.typography.titleMedium)
            Text("Body, for what a card says", style = MaterialTheme.typography.bodyMedium)
            Text("Label, for a pill", style = MaterialTheme.typography.labelLarge)

            SectionTitle("Shape family")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(12.dp, 20.dp, 28.dp, 36.dp).forEach { radius ->
                    Surface(
                        modifier = Modifier.size(56.dp),
                        shape = RoundedCornerShape(radius),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {}
                }
            }
            Text(
                "Small radii for rows, large ones for cards, a circle for every action.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SectionTitle("Motion rules")
            Text(
                "Springs, not durations: every animation asks the theme's motion scheme for its spec, so the expressive spring runs everywhere and the reduce-motion setting turns the same tokens into snaps.\n\n" +
                    "Screen changes are forward and backward slides with a fade. A card opening its distro is a container transform through a shared element. State changes cross-fade in place instead of jumping the layout. Progress moves in named stages rather than a spinner. Back is predictive: the gesture pulls the screen before it commits.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Swatch(label: String, color: Color) {
    Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
        Surface(modifier = Modifier.size(52.dp), shape = CircleShape, color = color) {}
        Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
    }
}
