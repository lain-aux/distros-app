package dev.auroxion.distros.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The app's one loading indicator: Material 3 Expressive's own LoadingIndicator,
 * the shape-morphing one, at one size and with one colour rule.
 *
 * It exists so nothing in the app falls back to CircularProgressIndicator: a
 * screen that spins one way in one place and another way beside it reads as two
 * apps. The default colour is the content colour of whatever it sits in, so it
 * takes the button's, the card's or the row's own contrast instead of a tint that
 * only looks right on one background.
 */
/**
 * The pull-to-refresh indicator, which is the app's own loading indicator in a
 * small pill rather than the stock circular spinner. PullToRefreshBox draws its
 * own indicator unless it is given one, which is how a stock spinner survived
 * the sweep that replaced the others.
 */
@Composable
fun ExpressiveRefreshIndicator(isRefreshing: Boolean, modifier: Modifier = Modifier) {
    if (!isRefreshing) return
    // A disc with a circle in it, and nothing that changes shape. The M3E loading
    // indicator morphs between rounded shapes, and on a list that reads as a pile
    // rather than as a spinner; a pill behind it read as part of the same pile.
    // This is the one place a plain circular spinner is the right thing.
    androidx.compose.material3.Surface(
        modifier = modifier.padding(top = 12.dp).size(44.dp),
        shape = androidx.compose.foundation.shape.CircleShape,
        color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        androidx.compose.foundation.layout.Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
            androidx.compose.material3.CircularProgressIndicator(
                modifier = Modifier.size(24.dp),
                strokeWidth = 3.dp,
                color = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppLoading(
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    color: Color = LocalContentColor.current,
) {
    LoadingIndicator(
        modifier = modifier.size(size),
        color = color,
    )
}
