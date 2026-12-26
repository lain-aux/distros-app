package dev.auroxion.distros.data

import kotlinx.coroutines.flow.MutableStateFlow

enum class InstallStage(val label: String) {
    Download("Download"),
    Verify("Verify"),
    Save("Save to Downloads"),
    HandOff("Hand to Droidspaces"),
}

data class InstallState(
    val id: String,
    val distro: String,
    val stage: InstallStage,
    val percent: Float,
    val detail: String,
    val fileName: String? = null,
    val failure: String? = null,
    val finished: Boolean = false,
    /** Kept so a failed install can be retried without going back to the feed. */
    val url: String = "",
    val sha256: String = "",
    val sizeBytes: Long = 0L,
)

enum class LaunchStage(val label: String) {
    Preflight("Preflight"),
    Clear("Clear the last session"),
    Zygone("zygone"),
    Daemon("Daemon"),
    Start("Bind and start the container"),
    Desktop("Start the desktop"),
    Show("Show the desktop"),
}

/** One desktop a container has, offered when there is more than one. */
data class DesktopChoice(val id: String, val label: String)

data class LaunchState(
    val name: String,
    val stage: LaunchStage,
    val detail: String,
    val failure: String? = null,
    val finished: Boolean = false,
    val logTail: String? = null,
    /** What the app had to do for itself, when it is worth saying: the desktop
     * it started by hand, or why Android's UI is still running. */
    val note: String = "",
    /** The stages whose own work actually ran and succeeded. A stage that is not
     * in here is never ticked, whatever stage the launch has moved on to. */
    val completed: Set<LaunchStage> = emptySet(),
    /** Desktops this container has, when there is more than one and the app will not
     * pick for him. Not a failure: the launch waits for one tap. */
    val choices: List<DesktopChoice> = emptyList(),
    /** When this launch was recorded. A launch with no end is bounded by it. */
    val startedAt: Long = System.currentTimeMillis(),
)

/**
 * The services own the long work, so the state lives outside the composables:
 * leaving the screen does not stop an install or a launch, and coming back
 * finds the same stages.
 */
object Registry {

    /**
     * Whether a launch may still be shown as "starting".
     *
     * Droidspaces' own state is the answer: while the container is running, it is
     * running, and this flag only explains a start that has not landed yet. Once the
     * start window has passed with the container still not up, the launch is over,
     * whatever the record says: a service that was killed leaves the last stage
     * behind, and that must not read as progress for ever.
     */
    fun isStarting(launch: LaunchState?, running: Boolean, now: Long = System.currentTimeMillis()): Boolean =
        launch != null && !launch.finished && launch.failure == null && !running &&
            now - launch.startedAt < START_WINDOW_MS

    /** A launch that claims to be under way but produced no container. */
    fun startLost(launch: LaunchState?, running: Boolean, now: Long = System.currentTimeMillis()): Boolean =
        launch != null && !launch.finished && launch.failure == null && !running &&
            now - launch.startedAt >= START_WINDOW_MS

    const val START_WINDOW_MS = 90_000L

    /**
     * The last launch that failed, kept on disk so it is still on the screen after
     * the app's process is gone. A failure is never hidden and Retry never
     * disappears because Android reclaimed the app; a later success clears it.
     */
    private var lastFailureFile: java.io.File? = null

    fun attach(target: java.io.File) {
        lastFailureFile = target
        restoreLastFailure()
    }

    private fun restoreLastFailure() {
        val f = lastFailureFile ?: return
        val raw = runCatching { if (f.exists()) f.readText() else "" }.getOrDefault("")
        if (raw.isBlank()) return
        runCatching {
            val o = org.json.JSONObject(raw)
            val name = o.optString("name")
            val failure = o.optString("failure")
            if (name.isBlank() || failure.isBlank()) return
            val stage = runCatching { LaunchStage.valueOf(o.optString("stage")) }
                .getOrDefault(LaunchStage.Preflight)
            launches.value = launches.value + (
                name to LaunchState(name, stage, "Stopped", failure = failure, finished = true)
                )
        }
    }

    private fun saveLastFailure(state: LaunchState) {
        val f = lastFailureFile ?: return
        runCatching {
            if (state.failure.isNullOrBlank()) {
                if (f.exists()) f.delete()
                return
            }
            f.writeText(
                org.json.JSONObject()
                    .put("name", state.name)
                    .put("stage", state.stage.name)
                    .put("failure", state.failure)
                    .toString()
            )
        }
    }

    /**
     * A line for wherever the user is looking: the answer to Show desktop, said
     * at the place the button was tapped instead of on a screen of its own.
     *
     * When there is no desktop to bring back, the notice carries the distro it is
     * about, so the snackbar's own action can start it. The sentence and the fix
     * then sit in the same place instead of the user hunting for the button.
     */
    data class Notice(val text: String, val launchName: String? = null) {
        val actionLabel: String? get() = if (launchName != null) "Launch" else null
    }

    val notice = MutableStateFlow<Notice?>(null)

    fun say(text: String, launchName: String? = null) {
        notice.value = Notice(text, launchName)
    }

    val installs = MutableStateFlow<Map<String, InstallState>>(emptyMap())

    /**
     * A desktop being installed into a container that has none. Kept here, not in
     * a composable, for two reasons: the screen has to show its progress, and an
     * install must never run twice for the same container.
     */
    data class DeskInstall(
        val name: String,
        val stage: String,
        val command: String = "",
        val family: String = "",
        val detail: String = "",
        val running: Boolean = false,
        val finished: Boolean = false,
        val failure: String? = null,
        val elapsedSec: Int = 0,
    )

    val deskInstalls = MutableStateFlow<Map<String, DeskInstall>>(emptyMap())

    fun deskInstall(state: DeskInstall) {
        deskInstalls.value = deskInstalls.value + (state.name to state)
    }

    fun deskInstallRunning(name: String): Boolean = deskInstalls.value[name]?.running == true
    val launches = MutableStateFlow<Map<String, LaunchState>>(emptyMap())

    fun install(state: InstallState) {
        val previous = installs.value[state.id]
        val merged = if (previous == null) state else state.copy(
            url = state.url.ifBlank { previous.url },
            sha256 = state.sha256.ifBlank { previous.sha256 },
            sizeBytes = if (state.sizeBytes == 0L) previous.sizeBytes else state.sizeBytes,
        )
        installs.value = installs.value + (state.id to merged)
    }

    /** When each launch entered its current stage, so a stall has a number. */
    private val stageEntered = mutableMapOf<String, Pair<LaunchStage, Long>>()

    fun launch(state: LaunchState) {
        val kept = launches.value[state.name]?.completed.orEmpty()
        val before = launches.value[state.name]
        launches.value = launches.value + (state.name to state.copy(completed = state.completed + kept))
        if (state.finished) saveLastFailure(state)
        // Every stage is entered and left in the journal, with its duration: a launch
        // that stops advancing then names the step it stopped in instead of showing
        // dots for ever.
        if (before?.stage != state.stage) {
            stageEntered[state.name]?.let { (stage, at) ->
                if (stage != state.stage) {
                    Journal.record(
                        "step '${stage.label}' left for '${state.name}'",
                        0,
                        "after ${System.currentTimeMillis() - at} ms",
                    )
                }
            }
            stageEntered[state.name] = state.stage to System.currentTimeMillis()
            Journal.record(
                "step '${state.stage.label}' entered for '${state.name}'",
                0,
                state.detail.take(160),
            )
        }
    }

    /**
     * Ends a launch as failed, from outside the launch itself.
     *
     * The launch service uses this when Android destroys it mid-launch: nothing else
     * would ever write the failure, and the screen would keep the last stage for ever.
     */
    fun fail(name: String, reason: String) {
        val state = launches.value[name]
        val failed = (state ?: LaunchState(name, LaunchStage.Preflight, "")).copy(
            failure = reason,
            finished = true,
        )
        launches.value = launches.value + (name to failed)
        saveLastFailure(failed)
    }

    /** Marks a stage done: called only after the commands it runs have exited 0. */
    fun complete(name: String, stage: LaunchStage) {
        val state = launches.value[name] ?: return
        launches.value = launches.value + (name to state.copy(completed = state.completed + stage))
        val at = stageEntered[name]?.takeIf { it.first == stage }?.second
        Journal.record(
            "step '${stage.label}' done for '$name'",
            0,
            if (at == null) "" else "took ${System.currentTimeMillis() - at} ms",
        )
    }

    fun clearInstall(id: String) {
        installs.value = installs.value - id
    }

    fun clearLaunch(name: String) {
        launches.value = launches.value - name
    }
}
