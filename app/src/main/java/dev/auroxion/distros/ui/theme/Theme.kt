package dev.auroxion.distros.ui.theme

import android.os.Build
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * The motion scheme in use. Every screen asks the theme for its specs instead of
 * hard-coding durations, so the reduce-motion switch and any future scheme change
 * reach all motion at once.
 *
 * Material's expressive scheme is the default: it overshoots with a spring, which
 * is what makes the app feel alive. When the system asks for less motion the same
 * tokens resolve to snap(), so nothing travels.
 */
private object SnapMotionScheme : MotionScheme {
    override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = snap()
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DistrosTheme(
    reduceMotion: Boolean = rememberReduceMotion(),
    content: @Composable () -> Unit,
) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current

    // The wallpaper supplies the palette: the app takes the phone's colour instead
    // of shipping one. Android 12+ always has dynamic colour, so there is no
    // hand-written fallback palette in the common case.
    val colorScheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }

    val motion = remember(reduceMotion) {
        if (reduceMotion) SnapMotionScheme else MotionScheme.expressive()
    }

    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = motion,
        content = content,
    )
}

/** Shorthand used across screens: the theme's default spatial spec. */
@Composable
fun spatialSpec(): FiniteAnimationSpec<androidx.compose.ui.unit.IntOffset> =
    MaterialTheme.motionScheme.defaultSpatialSpec()

@Composable
fun effectsSpec(): FiniteAnimationSpec<Float> =
    MaterialTheme.motionScheme.defaultEffectsSpec()
