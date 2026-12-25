package dev.auroxion.distros.ui.nav

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import dev.auroxion.distros.data.DistrosViewModel
import dev.auroxion.distros.ui.screens.AddDistroScreen
import dev.auroxion.distros.ui.screens.DesignSystemScreen
import dev.auroxion.distros.ui.screens.DesktopChoiceScreen
import dev.auroxion.distros.ui.screens.DetailScreen
import dev.auroxion.distros.ui.screens.FromFileScreen
import dev.auroxion.distros.ui.screens.InstallingScreen
import dev.auroxion.distros.ui.screens.LaunchingScreen
import dev.auroxion.distros.ui.screens.LibraryScreen
import dev.auroxion.distros.ui.screens.RepositoriesScreen
import dev.auroxion.distros.ui.screens.SettingsScreen
import dev.auroxion.distros.ui.screens.SetupScreen
import dev.auroxion.distros.ui.screens.PreviewGalleryScreen
import dev.auroxion.distros.ui.screens.ShortcutScreen
import kotlinx.coroutines.CancellationException

/** One destination graph, one screen per destination, sheets for details. */
sealed interface Dest {
    data object Library : Dest
    data object Add : Dest
    data object Repositories : Dest
    data object DesktopChoice : Dest
    data object Setup : Dest
    data object Settings : Dest
    data object DesignSystem : Dest
    data object PreviewGallery : Dest
    data class Detail(val name: String) : Dest
    data class Launching(val name: String) : Dest
    data class Installing(val id: String) : Dest
    data class FromFile(val uri: String, val fileName: String) : Dest
}

class Nav {
    val stack = mutableStateListOf<Dest>(Dest.Library)
    var forward by mutableStateOf(true)
        private set

    val current: Dest get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1

    fun push(dest: Dest) {
        forward = true
        stack.add(dest)
    }

    fun pop(): Boolean {
        if (!canGoBack) return false
        forward = false
        stack.removeAt(stack.lastIndex)
        return true
    }

    fun replace(dest: Dest) {
        forward = true
        stack[stack.lastIndex] = dest
    }

    fun backToLibrary() {
        forward = false
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
    }
}

class NavEnv(
    val vm: DistrosViewModel,
    val nav: Nav,
    val shared: SharedTransitionScope,
    val av: AnimatedVisibilityScope,
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppRoot(vm: DistrosViewModel) {
    val nav = remember { Nav() }
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()

    // The gesture's own animation belongs to the window. This handler only decides
    // whether to pop: it used to scale and fade the whole screen on every frame of
    // the gesture, which relaid out every visible row and is the lag on the way
    // home.
    PredictiveBackHandler(enabled = nav.canGoBack) { progress ->
        try {
            progress.collect { }
            nav.pop()
        } catch (c: CancellationException) {
            throw c
        }
    }

    // Whatever the app has to say to the user says it where they are, not on a
    // screen of its own: the answer to Show desktop lands here.
    val notice by dev.auroxion.distros.data.Registry.notice.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(notice) {
        val line = notice ?: return@LaunchedEffect
        // A notice that knows the fix says it here: the action starts the distro
        // the sentence is about, so nobody has to go looking for the button.
        val result = snackbar.showSnackbar(
            message = line.text,
            actionLabel = line.actionLabel,
            withDismissAction = line.actionLabel != null,
            duration = if (line.actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short,
        )
        if (result == SnackbarResult.ActionPerformed) {
            line.launchName?.let { name ->
                vm.launchContainer(
                    name,
                    vm.settings.value.replaceDesktopByDefault,
                    "launch from the show-desktop notice, $name",
                )
            }
        }
        dev.auroxion.distros.data.Registry.notice.value = null
    }

    Box(Modifier.fillMaxSize()) {
    SharedTransitionLayout {
        AnimatedContent(
            targetState = nav.current,
            transitionSpec = {
                if (nav.forward) {
                    (slideInHorizontally(tween(220)) { it / 10 } + fadeIn(tween(180))) togetherWith
                        fadeOut(tween(140))
                } else {
                    fadeIn(tween(180)) togetherWith
                        (slideOutHorizontally(tween(220)) { it / 10 } + fadeOut(tween(140)))
                }
            },
            label = "destination",
        ) { dest ->
            val env = NavEnv(vm, nav, this@SharedTransitionLayout, this)
            // No transform on the way out. The back gesture already animates the
            // window; scaling and fading the whole screen on top of it means a
            // relayout of every visible row on each frame of the gesture, which is
            // the lag he feels when leaving.
            Box(Modifier.fillMaxSize()) {
                when (dest) {
                    Dest.Library -> LibraryScreen(env)
                    Dest.Add -> AddDistroScreen(env)
                    Dest.Repositories -> RepositoriesScreen(env)
                    Dest.DesktopChoice -> DesktopChoiceScreen(env)
                    Dest.Setup -> SetupScreen(env)
                    Dest.Settings -> SettingsScreen(env)
                    Dest.DesignSystem -> DesignSystemScreen(env)
                    Dest.PreviewGallery -> PreviewGalleryScreen(env)
                    is Dest.Detail -> DetailScreen(env, dest.name)
                    is Dest.Launching -> LaunchingScreen(env, dest.name)
                    is Dest.Installing -> InstallingScreen(env, dest.id)
                    is Dest.FromFile -> FromFileScreen(env, dest.uri, dest.fileName)
                }
            }
        }
    }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}
