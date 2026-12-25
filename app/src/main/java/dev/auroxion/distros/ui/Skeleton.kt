package dev.auroxion.distros.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp

/**
 * A skeleton placeholder for a list that is still loading: the shape of what is
 * coming, pulsing, so the layout does not jump when the real rows land.
 *
 * Material has no skeleton composable of its own; this is layout and an alpha
 * animation over the theme's surface colours, not a re-implementation of a
 * component.
 */
@Composable
fun SkeletonCard(modifier: Modifier = Modifier, lines: Int = 2) {
    val transition = rememberInfiniteTransition(label = "skeleton")
    val pulse by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.75f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "skeletonAlpha",
    )
    val shape = RoundedCornerShape(28.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, shape)
            .padding(20.dp)
            .alpha(pulse),
    ) {
        Spacer(
            Modifier
                .fillMaxWidth(0.45f)
                .height(18.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(9.dp))
        )
        repeat(lines) {
            Spacer(Modifier.height(10.dp))
            Spacer(
                Modifier
                    .fillMaxWidth(if (it == lines - 1) 0.7f else 0.9f)
                    .height(12.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(6.dp))
            )
        }
    }
}
