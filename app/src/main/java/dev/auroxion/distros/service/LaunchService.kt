package dev.auroxion.distros.service

import dev.auroxion.distros.data.AudioSetup
import dev.auroxion.distros.data.KdeRecipe
import dev.auroxion.distros.data.PlasmaRecipe
import dev.auroxion.distros.data.FailurePanel

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.auroxion.distros.DistrosApp
import dev.auroxion.distros.MainActivity
import dev.auroxion.distros.R
import dev.auroxion.distros.data.DesktopInstall
import dev.auroxion.distros.data.DesktopSupport
import dev.auroxion.distros.data.DesktopLauncher
import dev.auroxion.distros.data.DistroLook
import dev.auroxion.distros.data.Ds
import dev.auroxion.distros.data.Journal
import dev.auroxion.distros.data.LaunchStage
import dev.auroxion.distros.data.LaunchState
import dev.auroxion.distros.data.Reasons
import dev.auroxion.distros.data.Registry
import dev.auroxion.distros.data.SessionLog
import dev.auroxion.distros.data.ShowNotice
import dev.auroxion.distros.data.WlrootsLib
import dev.auroxion.distros.data.Shell
import dev.auroxion.distros.data.Zy
import dev.auroxion.distros.data.ZygoneManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The launch switch.
 *
 * The container reaches the screen only through zygone's folder: Droidspaces
 * binds /data/local/zygone/guest to /run/zygone inside it, and zygone's own
 * takeover does exactly that with `-B`, keeping the bind in the container's
 * settings (src/target/container.c). A container started without that bind has
 * no /run/zygone, so its desktop can never connect, and `zygone show` answers
 * "no desktop is waiting" however long you wait.
 *
 * The other half of that lesson, from the same phone: zygone's daemon creates
 * wayland-0 when it starts, before any compositor connects. So the socket
 * existing inside the container proves nothing about the desktop. The only
 * honest readiness signal is `zygone show` succeeding, which is why the wait
 * polls it instead of testing the socket.
 */
class LaunchService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    /** The desktop install, kept so it can be stopped from the screen. */
    private var installJob: Job? = null
    /** Containers whose compositor this process started and has not stopped. */
    private val startedDesktopFor = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /**
     * Whether Android ended this service while a launch was still running.
     *
     * A destroyed service is not a broken container. Every check that runs after
     * this is set reports "unknown", never "missing" or "the wrong user": his 19:49
     * dump has the launch service destroyed at 19:51:12 and, in the same second,
     * "no mutter-devkit binary in the container" and "the wrapper reports uid
     * unknown" - both read off a container that had been torn down under them,
     * after the identical checks found /usr/lib/mutter-devkit and uid 1000 at 17:14.
     */
    @Volatile private var destroyed = false

    /** Set just before this service stops itself, so onDestroy can say which it was. */
    @Volatile private var stoppedByUs = false

    /** Held for the length of a launch: a wait on a container must not be suspended. */
    private var wakeLock: android.os.PowerManager.WakeLock? = null

    /** Samples what Android thinks of this process, and says so when it changes. */
    private var stateWatch: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DistrosApp.createChannels(this)
        // The first line of the next dump's answer to "who ended the launch".
        Journal.record("the launch service was created", 0, stateLine())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SHOW -> {
                val name = intent.getStringExtra(EXTRA_NAME).orEmpty()
                scope.launch {
                    val status = Zy.status()
                    if (!status.daemonRunning) {
                        // The daemon is what is missing, not necessarily the distro.
                        val line = noDesktopLine(name, ShowNotice.Why.ZygoneStopped)
                        Registry.say(line, launchName = name.ifBlank { null })
                        notify(buildNotification(name.ifBlank { "Desktop" }, line, showActions = true))
                        return@launch
                    }
                    val before = runCatching { Zy.shownCount() }.getOrDefault(0)
                    val r = Zy.showDesktop()
                    val answer = r.output.lines().firstOrNull { it.isNotBlank() }.orEmpty()
                    val shown = answer.contains("shown", ignoreCase = true) ||
                        answer.contains("a takeover runs already")
                    val broughtBack = runCatching { Zy.shownCount() }.getOrDefault(before) > before
                    when {
                        shown -> {
                            val said = Zy.describeShow(answer)
                            Registry.say(said)
                            notify(buildNotification(name.ifBlank { "Desktop" }, said, showActions = true))
                        }
                        // Nothing to bring back: say which state that is, and carry
                        // the launch in the notice so the fix is on the snackbar.
                        else -> {
                            val line = noDesktopLine(
                                name,
                                if (answer.isBlank()) ShowNotice.Why.Silent else ShowNotice.why(answer),
                            )
                            Registry.say(line, launchName = name.ifBlank { null })
                            notify(buildNotification(name.ifBlank { "Desktop" }, line, showActions = true))
                        }
                    }
                }
                return START_NOT_STICKY
            }

            ACTION_OPEN -> {
                val name = intent.getStringExtra(EXTRA_NAME).orEmpty()
                val replaceDesktop = intent.getBooleanExtra(EXTRA_REPLACE_DESKTOP, false)
                if (name.isBlank()) return START_NOT_STICKY
                scope.launch {
                    // Coming back to a desktop is `zygone show` and nothing else.
                    // zygone answers "shown" (exit 0) when one is on screen,
                    // "no desktop is waiting" or "the desktop has no window yet"
                    // (exit 1) when there is nothing to come back to. A daemon that
                    // is not running at all is the only case that needs a launch.
                    val status = Zy.status()
                    // One rule for show-versus-launch, shared with the screens: a
                    // container that runs is a way back to its desktop, and only a
                    // container that is not running is a launch. zygone's own answer
                    // decides whether there is a desktop to bring back; nothing on
                    // this path starts one, because a relaunch would replace the
                    // desktop he is already in.
                    val containerRunning = runCatching { Ds.isRunning(name) }.getOrDefault(false)
                    if (status.daemonRunning && containerRunning) {
                        val answers = Zy.showAnswers()
                        val before = runCatching { Zy.logTailLines(6) }.getOrDefault(emptyList())
                        val r = Zy.showDesktop()
                        val answer = r.output.lines().firstOrNull { it.isNotBlank() }.orEmpty()
                        // The 1.1.0 shape prints nothing at all from show, so its own
                        // log is the only evidence: "showing the guest again" is what
                        // it writes when it brings a hidden desktop back.
                        if (!answers) delay(1_500)
                        val after = runCatching { Zy.logTailLines(6) }.getOrDefault(emptyList())
                        val broughtBack = (after - before.toSet()).any { it.contains("showing the guest") }
                        val shown = if (answers) {
                            answer.contains("shown", ignoreCase = true) || answer.contains("a takeover runs already")
                        } else {
                            broughtBack
                        }
                        if (shown) DesktopSupport.markPresent(name)
                        val said = when {
                            answers && answer.isNotBlank() -> Zy.describeShow(answer)
                            answers -> "gave no answer at all, which its source cannot do: its log is the next thing to read"
                            broughtBack -> "brought the desktop back"
                            else -> "took the request and printed nothing; its log shows no desktop brought back"
                        }
                        // The reason there is nothing to come back to, built from the
                        // state the app can see: a distro that is running is never
                        // told to start, because the card beside this says it runs.
                        val noDesktop = if (shown) "" else noDesktopLine(
                            name,
                            if (answers && answer.isNotBlank()) ShowNotice.why(answer) else ShowNotice.Why.Silent,
                        )
                        // Not a launch: this only says what zygone answered. The
                        // launch screen's stages are left untouched, so nothing can be
                        // ticked for work that never ran.
                        if (shown) Registry.say(said) else Registry.say(noDesktop, launchName = name)
                        Registry.launch(
                            LaunchState(
                                name,
                                LaunchStage.Show,
                                "zygone: $said",
                                failure = if (shown) null else
                                    "$noDesktop\n\nNothing was started: switching to a desktop only asks zygone to show one.",
                                finished = true,
                                completed = if (shown) LaunchStage.entries.toSet() else emptySet(),
                            )
                        )
                        notify(
                            buildNotification(
                                name,
                                if (shown) "The desktop is back" else "zygone: $said",
                                showActions = true,
                            )
                        )
                        return@launch
                    }
                    // No daemon at all: this really is a launch, and it says so
                    // where the user is looking, and in the notification.
                    Registry.say("zygone is not running, so there is nothing to bring back. Starting the distro instead.")
                    notify(buildNotification(name, "No zygone daemon is running, so this is a full launch", showActions = false))
                    startService(
                        Intent(this@LaunchService, LaunchService::class.java)
                            .setAction(ACTION_START)
                            .putExtra(EXTRA_NAME, name)
                            .putExtra(EXTRA_REPLACE_DESKTOP, replaceDesktop)
                    )
                }
                return START_NOT_STICKY
            }

            ACTION_INSTALL_DESKTOP -> {
                val name = intent.getStringExtra(EXTRA_NAME).orEmpty()
                if (name.isBlank()) return START_NOT_STICKY
                // Never twice at once for one container.
                if (Registry.deskInstallRunning(name)) return START_NOT_STICKY
                val desktop = intent.getStringExtra(EXTRA_DESKTOP_KIND).orEmpty().ifBlank { DesktopInstall.PHOSH }
                installJob = scope.launch { installDesktop(name, desktop) }
                return START_NOT_STICKY
            }

            ACTION_INSTALL_PLASMA -> {
                val name = intent.getStringExtra(EXTRA_NAME).orEmpty()
                if (name.isBlank()) return START_NOT_STICKY
                if (Registry.deskInstallRunning(name)) return START_NOT_STICKY
                installJob = scope.launch { installPlasma(name) }
                return START_NOT_STICKY
            }

            ACTION_INSTALL_KDE -> {
                val name = intent.getStringExtra(EXTRA_NAME).orEmpty()
                if (name.isBlank()) return START_NOT_STICKY
                if (Registry.deskInstallRunning(name)) return START_NOT_STICKY
                installJob = scope.launch { installKde(name) }
                return START_NOT_STICKY
            }

            ACTION_CANCEL_INSTALL -> {
                val name = intent.getStringExtra(EXTRA_NAME).orEmpty()
                installJob?.cancel()
                installJob = null
                if (name.isNotBlank()) {
                    Registry.deskInstall(
                        Registry.DeskInstall(
                            name = name,
                            stage = "Stopped",
                            running = false,
                            finished = true,
                            failure = "The install was stopped. Whatever it had already put in the container stays there; " +
                                "running it again continues from that point.",
                        )
                    )
                }
                return START_NOT_STICKY
            }

            ACTION_STOP_CONTAINER -> {
                val name = intent.getStringExtra(EXTRA_NAME).orEmpty()
                scope.launch {
                    if (name.isNotBlank()) Ds.stop(name)
                    Zy.stop()
                    // No launch record for a stop: nothing launched. The screens read
                    // the running state from Droidspaces on their next tick.
                    if (name.isNotBlank()) Registry.clearLaunch(name)
                    notify(buildNotification(name.ifBlank { "Container" }, "Stopped", showActions = false))
                }
                return START_NOT_STICKY
            }
        }

        val name = intent?.getStringExtra(EXTRA_NAME) ?: return START_NOT_STICKY
        val replaceDesktop = intent.getBooleanExtra(EXTRA_REPLACE_DESKTOP, false)

        startForeground(NOTIFICATION_ID, buildNotification(name, "Starting", showActions = false))
        holdWakeLock()
        watchProcessState(name)

        job = scope.launch {
            try {
                // 1. Preflight. Each miss is named, not folded into "failed".
                Journal.clear()
                // First line of the journal: which container this launch is for, and
                // which button asked for it. A wrong target has to be visible here
                // before any command runs.
                Journal.record(
                    "launch requested for '$name' from ${intent.getStringExtra(EXTRA_ORIGIN) ?: "unknown"}",
                    0,
                    // Which build ran, in the log itself: a stale install and a fresh one
                    // are indistinguishable otherwise, and that cost us several rounds.
                    "app " + runCatching {
                        val info = packageManager.getPackageInfo(packageName, 0)
                        info.versionName + " (" + info.longVersionCode + ")"
                    }.getOrDefault("version unreadable") + ", wlroots " + WlrootsLib.SHA256.take(8),
                )
                Registry.launch(LaunchState(name, LaunchStage.Preflight, "Checking root, Droidspaces and the container"))
                notify(buildNotification(name, "Preflight", showActions = false))

                if (!Shell.hasRoot()) {
                    return@launch failed(name, "No root. zygone and Droidspaces both need a root shell.")
                }
                if (!Ds.present()) {
                    return@launch failed(name, "The Droidspaces backend is not at ${Ds.BIN}.")
                }
                // Whether a container exists is Droidspaces' answer, never a file of
                // ours to read: a container can exist without a container.config, and
                // Droidspaces still starts it. Its own start is the test, and its own
                // refusal is the only reason to stop.
                // Networking is Droidspaces' own: the app passes its documented
                // --net=nat on start and rewrites nothing. See Ds.netnsIsHost.
                val netNote = ""

                // 2. Clear the last session: every launch starts from a clean state
                // rather than inheriting a daemon left behind by an earlier attempt.
                Registry.launch(LaunchState(name, LaunchStage.Clear, "Stopping zygone, so this launch starts from a clean state"))
                notify(buildNotification(name, "Clearing the last session", showActions = false))
                Zy.stop()
                var cleared = Zy.status()
                var waited = 0
                while (cleared.daemonRunning && waited < 10) {
                    delay(500)
                    cleared = Zy.status()
                    waited++
                }
                if (cleared.daemonRunning) {
                    return@launch failed(name, "The previous zygone session would not stop, so this launch would inherit it: ${cleared.text.take(160)}")
                }

                Registry.complete(name, LaunchStage.Clear)

                // 3. zygone is this app's to install, so a first launch does it here,
                // as a stage the screen shows rather than a silent download.
                if (!Zy.present()) {
                    // The app carries zygone now, so this is a copy out of its own
                    // assets: no network, and nothing that could replace the build that
                    // works on this phone with an upstream one that does not.
                    Registry.launch(LaunchState(name, LaunchStage.Zygone, "zygone is not installed yet; putting the one this app carries in place"))
                    notify(buildNotification(name, "Installing zygone", showActions = false))
                    val result = ZygoneManager.installBundled(applicationContext, cacheDir) { stage ->
                        Registry.launch(LaunchState(name, LaunchStage.Zygone, stage))
                        notify(buildNotification(name, stage, showActions = false))
                    }
                    if (result.version == null || result.error != null) {
                        return@launch failed(name, result.error ?: "zygone could not be installed.")
                    }
                    Registry.launch(LaunchState(name, LaunchStage.Zygone, "zygone ${result.version} is installed"))
                }

                // 4. Which zygone this is. The owner's own sequence is `zygone stop`,
                // `zygone start -n NAME`, then the distro's `desktop` command, and the
                // zygone on his phone answers `start`. The release the app installs
                // does not. So the verb list is read from the binary that is there and
                // the launch follows whichever path it offers: nothing is assumed.
                Registry.launch(LaunchState(name, LaunchStage.Daemon, "Reading what this zygone can do"))
                notify(buildNotification(name, "Reading zygone's verbs", showActions = false))
                val caps = runCatching { Zy.capabilities() }.getOrNull()
                val useStart = caps?.hasStart == true
                Journal.record(
                    "zygone verbs for '$name'",
                    if (caps == null) 1 else 0,
                    caps?.let {
                        "start: " + (if (it.hasStart) "yes" else "no") + " · version " + (it.version ?: "unread") +
                            " · script: " + (if (it.isScript) "yes" else "no") + " · " + it.verbs.joinToString(" ")
                    } ?: "the verb list could not be read",
                )
                var status = Zy.status()

                // Graphics: resolved from what this phone reports and what
                // Droidspaces has switched on for this container, then put on the
                // compositor's own environment by DesktopLauncher.start.
                val graphicsAsked = dev.auroxion.distros.data.Graphics.of(
                    dev.auroxion.distros.data.SafePrefs.string(getSharedPreferences("distros", 0), "graphics_$name")
                )
                val gHost = runCatching { dev.auroxion.distros.data.Graphics.host() }
                    .getOrDefault(dev.auroxion.distros.data.Graphics.Host())
                val gToggles = dev.auroxion.distros.data.Graphics.toggles(
                    runCatching { Ds.config(name) }.getOrDefault(emptyMap())
                )
                var graphics = dev.auroxion.distros.data.Graphics.resolve(graphicsAsked, gHost, gToggles)
                // A container that has the PanVK payload gets Vulkan pointed at it. One
                // `run` to ask; nothing is installed here, that is the Options sheet's job.
                runCatching { dev.auroxion.distros.data.GpuSetup.container(name) }.getOrNull()
                    ?.takeIf { it.payload }
                    ?.let { installed ->
                        graphics = graphics.copy(
                            env = graphics.env + ("VK_ICD_FILENAMES" to
                                "/usr/share/vulkan/icd.d/panfrost_icd.aarch64.json"),
                        )
                        Journal.record(
                            "Vulkan pointed at the container's PanVK driver for '$name'",
                            0,
                            "VK_ICD_FILENAMES=/usr/share/vulkan/icd.d/panfrost_icd.aarch64.json",
                        )
                    }
                // Attach mode uses the container exactly as it is: its config is not
                // ours to change in that mode, so the VirGL key is left alone.
                // Which kernel is running, recorded once per launch: the phone's kernel
                // changed under this app before, and a log that does not say which one it
                // ran on cannot be compared with the next one.
                runCatching { dev.auroxion.distros.data.Kernel.facts() }.getOrNull()?.let { k ->
                    Journal.record(
                        "kernel for '$name': ${k.release.ifBlank { "unreadable" }}",
                        0,
                        "user namespaces " + when (k.userNamespaces) {
                            true -> "present"
                            false -> "absent"
                            null -> "unreadable"
                        } + " · macvlan " + when (k.macvlan) {
                            true -> "present"
                            false -> "absent"
                            null -> "unknown"
                        } + " · IPv6 NAT " + when (k.ipv6Nat) {
                            true -> "present"
                            false -> "absent"
                            null -> "unknown"
                        },
                    )
                }
                val attachOnly = (
                    dev.auroxion.distros.data.SafePrefs.string(
                        getSharedPreferences("distros", 0), "launch_mode_$name",
                    ) ?: "start"
                    ) == "attach"
                // Droidspaces reads enable_virgl when it starts the container, so it
                // is set before the start, not after: the app flips that one
                // documented key itself and reads the file back.
                var virglNote = ""
                // The virpipe diagnostic: keep mesa's software EGL device (the only one
                // that initialises without a DRM node) and try to force the gallium
                // driver on top of it. Off by default, one launch at a time, and it
                // uses the same socket, bind and server as a VirGL launch so the only
                // difference is which driver answers.
                val diagVirpipe = dev.auroxion.distros.data.SafePrefs.bool(
                    getSharedPreferences("distros", 0), "virpipe_diag", false,
                )
                var virglPath = graphics.resolved == dev.auroxion.distros.data.Graphics.Mode.VirGL || diagVirpipe
                // The server, whenever this launch resolves to VirGL. It used to sit
                // inside the block that flips Droidspaces' own enable_virgl key, so on a
                // container where that key was already on, nothing started it and nothing
                // said so: that is why the log had no "listening" and no "not listening".
                // The prelude's verdict, not only its words. A launch that goes on to
                // say "the phone's GPU draws through the VirGL server" after the app's
                // own connect test was refused is worse than no note at all: it points
                // every later look at the wrong layer. When the server will not accept a
                // connection, this launch draws on the CPU and says so.
                val prelude = virglPrelude(name, graphics, gHost, virglPath, attachOnly, virglNote)
                virglNote = prelude.first
                val virglUsable = prelude.second
                if (!virglUsable) {
                    virglPath = false
                    virglNote = (if (virglNote.isBlank()) "" else virglNote + " ") +
                        "VirGL was asked for and its server would not accept a connection, so this launch draws on the CPU."
                    Journal.record(
                        "VirGL unusable for '$name', drawing on the CPU",
                        1,
                        virglNote.take(500),
                    )
                }
                val serverNote = ""
                // Everything below that touches a container goes through droidspacesd
                // when one is serving, and droidspacesd runs it in its own SELinux
                // domain. Without it the CLI does the work in this shell's domain and
                // the container comes up without a network namespace of its own.
                val dsMode = dev.auroxion.distros.data.DsSource.of(
                    dev.auroxion.distros.data.SafePrefs.string(getSharedPreferences("distros", 0), "ds_source")
                )
                val dsDir = dev.auroxion.distros.data.SafePrefs.string(getSharedPreferences("distros", 0), "ds_dir")
                    ?: dev.auroxion.distros.data.DsSource.DEFAULT_DIR
                // One binary, one daemon: if the serving daemon is a different
                // binary, this launch moves it onto the selected one first, and
                // refuses rather than guessing if that does not work.
                val daemonError = runCatching {
                    dev.auroxion.distros.data.DsSource.ensureServing(applicationContext, dsMode, dsDir)
                }.getOrElse { it.message ?: "the daemon could not be checked" }
                if (daemonError != null) {
                    Journal.record("droidspaces source refused for '$name'", 1, daemonError)
                    return@launch failed(name, LaunchStage.Preflight, daemonError)
                }
                val dsState = runCatching {
                    dev.auroxion.distros.data.DsSource.state(applicationContext, dsMode, dsDir)
                }.getOrNull()
                val daemonNote = "droidspaces: ${dev.auroxion.distros.data.DsSource.pathFor(dsMode, dsDir)} is serving" +
                    (dsState?.let { " (pid ${it.servingPid}, context ${it.servingContext.ifBlank { "unknown" }})" } ?: "")
                Journal.record("droidspaces daemon before starting '$name'", 0, daemonNote)

                if (useStart) {
                    Registry.launch(
                        LaunchState(name, LaunchStage.Daemon, "zygone start brings its own daemon up; ${caps!!.summary}")
                    )
                } else {
                    Registry.launch(LaunchState(name, LaunchStage.Daemon, "No start verb here (${caps?.summary ?: "help did not answer"}); daemon it is"))
                    notify(buildNotification(name, "Daemon", showActions = false))
                    if (status.daemonRunning) {
                        Journal.record("zygone daemon for '$name'", 0, "already running, so nothing was started")
                    } else {
                        Journal.record(
                            "zygone daemon for '$name'",
                            0,
                            "not running; starting it detached with its own log, and not waiting on the process",
                        )
                        Zy.startDaemon()
                        // Bounded: a daemon that does not answer in ten seconds is a
                        // failure to report, not something to wait on for ever.
                        var polls = 0
                        while (polls < 25 && !status.daemonRunning) {
                            delay(400)
                            status = Zy.status()
                            polls++
                        }
                        Journal.record(
                            "zygone daemon for '$name'",
                            if (status.daemonRunning) 0 else 1,
                            (if (status.daemonRunning) "answering after $polls checks" else "still not answering after $polls checks") +
                                ": " + status.text.take(160),
                        )
                    }
                    if (!status.daemonRunning) {
                        return@launch failed(
                            name,
                            LaunchStage.Daemon,
                            "zygone's daemon is not answering: ${status.text.take(160)}. " +
                                "Its own log is ${Zy.HOME}/daemon.log.",
                        )
                    }
                    // The host side of the bind: the socket the guest has to reach.
                    Shell.su("ls -la ${Zy.GUEST}", 15_000)
                }

                Registry.complete(name, LaunchStage.Daemon)

                // Where this session starts in zygone's log. Everything the app shows
                // or copies from that log starts here, so a line from an earlier
                // launch cannot be read as something this one did. Taken before
                // anything is started or shown.
                SessionLog.begin(name, runCatching { Zy.logSize() }.getOrDefault(0L))

                // 5. Start. With a start verb, zygone starts the container itself, with
                // its folder bound in, exactly as he runs it by hand. Without one, the
                // app starts it with -B and never uses `takeover -n`, which would stop
                // and restart the container and stop it again when the takeover ends.
                val prefs = getSharedPreferences("distros", 0)
                val takeoverWanted = intent.getBooleanExtra(EXTRA_REPLACE_DESKTOP, dev.auroxion.distros.data.SafePrefs.bool(prefs, "replace_desktop", false))
                Journal.record(
                    "replace the desktop: " + (if (takeoverWanted) "on" else "off") + ", " +
                        (intent.getStringExtra(EXTRA_REPLACE_FROM) ?: "from the launch request"),
                    0,
                    "",
                )
                // Before anything attaches: the VirGL directory has to be in the
                // container's settings, and adding it means one restart. This runs
                // whether or not this launch starts the container itself, because a
                // container that was already up is exactly the case that used to skip it,
                // and a restart after zygone attaches would leave its session pointing at
                // a container that had been replaced.
                if (virglPath) {
                    val bindProblem = ensureVirglBind(name)
                    if (bindProblem != null) return@launch failed(name, LaunchStage.Start, bindProblem)
                }
                var startedByZygone = false
                if (useStart) {
                    if (!takeoverWanted) {
                        // No -t: the guest is shown with Android still up, and -n names a
                        // container that has to be running already, so the app starts it.
                        val hasZygoneBind = runCatching { Ds.hasZygoneBind(name) }.getOrDefault(false)
                        val wasRunning = Ds.isRunning(name)
                        when {
                            wasRunning && !hasZygoneBind -> {
                                // zygone needs the container's /run/zygone to be its own
                                // folder, and the bind is fixed when the container starts.
                                // His phosh image carried it in its config; a container
                                // that does not (ztmetro) gets it here, once, instead of
                                // failing later at the desktop with no socket to connect to.
                                Registry.launch(
                                    LaunchState(name, LaunchStage.Start, "Running without zygone's folder; restarting it once to bind /run/zygone")
                                )
                                notify(buildNotification(name, "Restarting it to give it zygone's folder", showActions = false))
                                Journal.record(
                                    "zygone's folder for '$name'",
                                    0,
                                    "its settings had no /run/zygone, so it is restarted once with --bind ${Zy.GUEST}:/run/zygone; " +
                                        "Droidspaces keeps that bind in its settings afterwards",
                                )
                                Ds.stop(name)
                                val why = startAndWait(name, binds = bindsFor(name, virgl = true))
                                if (why != null) return@launch failed(name, LaunchStage.Start, why)
                            }
                            wasRunning -> Registry.launch(LaunchState(name, LaunchStage.Start, "Already running, with zygone's folder bound in"))
                            else -> {
                                Registry.launch(
                                    LaunchState(
                                        name,
                                        LaunchStage.Start,
                                        if (hasZygoneBind) "Starting the container" else "Starting it with zygone's folder bound at /run/zygone",
                                    )
                                )
                                notify(buildNotification(name, "Starting the container", showActions = false))
                                val why = startAndWait(name, binds = bindsFor(name, virgl = virglPath))
                                if (why != null) return@launch failed(name, LaunchStage.Start, why)
                            }
                        }
                        val nowBound = runCatching { Ds.hasZygoneBind(name) }.getOrDefault(false)
                        Journal.record(
                            "zygone's folder in '$name' settings",
                            if (nowBound) 0 else 1,
                            if (nowBound) "${Zy.GUEST} -> /run/zygone"
                            else "still missing from the container's settings after the start",
                        )
                    }
                    Registry.launch(
                        LaunchState(
                            name,
                            LaunchStage.Start,
                            if (takeoverWanted) "zygone start -n $name -t: it boots the container itself and waits for the guest"
                            else "zygone start -n $name: Android stays up",
                        )
                    )
                    notify(buildNotification(name, "Starting $name with zygone", showActions = false))
                    val r = Zy.startGuest(name, takeover = takeoverWanted)
                    if (!r.ok) {
                        return@launch failed(name, LaunchStage.Start, "zygone start did not run: ${r.output.take(300)}")
                    }
                    startedByZygone = true
                    var up = 0
                    while (up < 60 && !Ds.isRunning(name)) {
                        delay(1_000)
                        up++
                    }
                    if (!Ds.isRunning(name)) {
                        return@launch failed(
                            name,
                            LaunchStage.Start,
                            "zygone start did not bring $name up within 60 seconds.\n\nzygone's own words:\n" +
                                Zy.startLog().take(600),
                        )
                    }
                    val stayedUp = stayedUp(name)
                    if (stayedUp != null) return@launch failed(name, LaunchStage.Start, stayedUp)
                } else {
                    val hasZygoneBind = runCatching { Ds.hasZygoneBind(name) }.getOrDefault(false)
                    val running = Ds.isRunning(name)
                    when {
                        // Attach is not a second way of starting the same thing: it
                        // changes nothing and can only use what is already there.
                        attachOnly && !running -> return@launch failed(
                            name,
                            LaunchStage.Start,
                            "$name is set to attach to a container that is already running, and it is not running. " +
                                "Choose Start the container to bring it up, which also applies this sheet's settings.",
                        )
                        attachOnly && !hasZygoneBind -> return@launch failed(
                            name,
                            LaunchStage.Start,
                            "$name is running without zygone's folder bound at /run/zygone, so there is no socket to attach to. " +
                                "Attaching cannot add it: the bind is fixed when the container starts. " +
                                "Start the container from here instead, which restarts it once with the bind.",
                        )
                        attachOnly -> Registry.launch(
                            LaunchState(name, LaunchStage.Start, "Attaching to $name as it is running; nothing in its settings is changed")
                        )
                        running && hasZygoneBind -> Registry.launch(
                            LaunchState(name, LaunchStage.Start, "Already running, with zygone's folder bound in")
                        )

                        running -> {
                            // Without the bind the guest has no /run/zygone, so it can never
                            // reach the socket. Restart it once, with the bind.
                            Registry.launch(LaunchState(name, LaunchStage.Start, "Running without zygone's folder; restarting it once to add it"))
                            notify(buildNotification(name, "Restarting it to give it zygone's folder", showActions = false))
                            Journal.record(
                                "zygone's folder for '$name'",
                                0,
                                "its settings had no /run/zygone, so it is restarted once with --bind ${Zy.GUEST}:/run/zygone",
                            )
                            Ds.stop(name)
                            val why = startAndWait(name, binds = bindsFor(name, virgl = true))
                            if (why != null) return@launch failed(name, LaunchStage.Start, why)
                        }

                        else -> {
                            Registry.launch(
                                LaunchState(
                                    name,
                                    LaunchStage.Start,
                                    if (hasZygoneBind) "Starting the container" else "Starting it with zygone's folder bound at /run/zygone",
                                )
                            )
                            notify(buildNotification(name, "Starting the container", showActions = false))
                            val why = startAndWait(name, binds = bindsFor(name, virgl = virglPath))
                            if (why != null) return@launch failed(name, LaunchStage.Start, why)
                            stayedUp(name)?.let { return@launch failed(name, LaunchStage.Start, it) }
                        }
                    }
                }

                Registry.complete(name, LaunchStage.Start)

                // The container's own GPU driver, when this phone and this container are a
                // pair the app has a package for. It runs with the container up, because
                // the payload is installed inside it, and it says which source it used.
                val gpuNote = gpuNotes(name)

                // 6. Desktop. The image's own `desktop` command wins, because that is
                // what he types in the distro's terminal. Then a zygone unit, if the
                // image ships one. Then a desktop this app knows how to start with the
                // environment zygone's own units set.
                // Counted before the desktop starts: any "showing the guest" after
                // this is the desktop this launch started, never an older line.
                val baseline = runCatching { Zy.shownCount() }.getOrDefault(0)
                val desktopOutcome = startDesktop(
                    name = name,
                    prefs = prefs,
                    desktopOverride = intent.getStringExtra(EXTRA_DESKTOP),
                    // The prelude's verdict decides the resolution this launch carries:
                    // a server that will not accept a connection means the CPU, and
                    // everything downstream then says CPU instead of claiming a GPU
                    // path that was just proved broken.
                    graphics = if (virglUsable) graphics else
                        dev.auroxion.distros.data.Graphics.forWayland(graphics, null).copy(
                            why = "the VirGL server would not accept a connection, so this launch draws on the CPU",
                        ),
                    virglPath = virglPath,
                    diagVirpipe = diagVirpipe,
                    gpuNote = gpuNote,
                    virglNote = virglNote,
                    serverNote = serverNote,
                    daemonNote = daemonNote,
                )
                if (desktopOutcome.stop) return@launch
                desktopOutcome.failure?.let { return@launch failed(name, LaunchStage.Desktop, it) }
                var desktopNote = desktopOutcome.desktopNote

                // 7. Show. zygone itself is asked whether a desktop is shown:
                // `zygone show` answers "shown" and exits 0 only when one is, and
                // that is the state the stage is about. Its log line "showing the
                // guest" is the same event, but the daemon truncates that file when
                // it starts, so a byte offset into it is not dependable.
                val netnsNote = if (runCatching { Ds.netnsIsHost(name) }.getOrNull() == true) {
                    "The container is in the host's own network namespace, so Droidspaces refused to wire NAT into it " +
                        "(its own log says so) and the container has no internet of its own."
                } else ""
                val guest = runCatching { Ds.guestReport(name) }.getOrDefault("(the container did not answer)")
                var shown = false
                var ended = ""
                val startedAt = System.currentTimeMillis()
                var diagnosed = false
                while (System.currentTimeMillis() - startedAt < DESKTOP_TIMEOUT_MS) {
                    val seconds = (System.currentTimeMillis() - startedAt) / 1000
                    // A minute in, with nothing connected, the launch asks the questions
                    // a person would otherwise have to type: is the devkit on zygone's
                    // socket at all, and what does zygone actually advertise.
                    if (!diagnosed && seconds >= 60) {
                        diagnosed = true
                        runCatching {
                            DesktopLauncher.collectDiagnostics(
                                name,
                                DesktopLauncher.lastUser[name] ?: "root",
                            )
                        }
                    }
                    Registry.launch(LaunchState(name, LaunchStage.Show, "Waiting for the desktop, ${seconds}s"))
                    notify(buildNotification(name, "Waiting for the desktop, ${seconds}s", showActions = false))

                    // zygone's log is the event; `show` is asked only now and then,
                    // because it signals the daemon and a storm of signals during a
                    // connection is not free.
                    // The desktop is connected when a process in the container holds
                    // zygone's socket open. That is the fact; zygone's log wording is
                    // only ever the second opinion.
                    // zygone's own statement first: a "showing the guest" line that
                    // appeared after this launch began is the answer.
                    // The fact first: a process inside the container holding
                    // zygone's socket open. That is what a connected desktop is, and
                    // it does not depend on zygone's log wording or on a unit having
                    // been started. The same probe the screens use, so the launch
                    // cannot call a desktop connected that the distro screen calls
                    // absent.
                    if (runCatching { Ds.guestLive(name, true) }.getOrDefault(false) == true) {
                        shown = true
                        DesktopSupport.markPresent(name)
                        break
                    }
                    // Second opinion: a "showing the guest" line that appeared after
                    // this launch began, in case the daemon was already running.
                    if (runCatching { Zy.shownCount() }.getOrDefault(0) > baseline) {
                        shown = true
                        DesktopSupport.markPresent(name)
                        break
                    }
                    // No `show` in this loop: each one signals the daemon and is
                    // logged by it as "no desktop is waiting", which is noise. The
                    // log line above is the event; the stage ends on it.
                    ended = when {
                        !Ds.isRunning(name) -> "The container stopped before a desktop appeared."
                        // Every desktop this app starts now writes the same pid
                        // file, so one check covers all of them.
                        // From the first seconds: a compositor that rejects its own
                        // command line is gone in six, and waiting ninety to say "no
                        // desktop appeared" hides the one line that explains it.
                        seconds >= 2 &&
                            !runCatching { DesktopLauncher.alivePid(name) }.getOrDefault(true) ->
                            "The compositor exited after ${seconds}s (" + (runCatching { DesktopLauncher.exitStatus(name) }.getOrNull()
                                ?: "no exit status was written") + "): " + DesktopLauncher.deathReason(name) +
                                runCatching { DesktopLauncher.logTail(name, 8) }.getOrNull()?.let { tail ->
                                    if (tail.isBlank()) "" else " Its own last lines: " + tail.lines().takeLast(6).joinToString(" ")
                                }.orEmpty()
                        else -> ""
                    }
                    if (ended.isNotEmpty()) break
                    delay(POLL_MS)
                }

                val containerLog = runCatching { Ds.logTail(name, 14) }.getOrDefault("")
                val zygoneLog = runCatching { Zy.logTail(40) }.getOrDefault("").trim()

                if (!shown) {
                    // With -t, zygone is holding Android's UI down and will wait for a
                    // guest that is not coming. Ending it gives the phone back; the app
                    // says so, and says what went down with it.
                    var endedTakeover = ""
                    if (startedByZygone && takeoverWanted) {
                        Zy.stop()
                        delay(500)
                        endedTakeover = "zygone start was ended so Android's UI comes back; a container it booted with -t goes down with it."
                    }
                    val stillRunning = runCatching { Ds.isRunning(name) }.getOrDefault(false)
                    // The container is the headline. Everything the desktop probes say
                    // after it ("Container 'phosh' is not running or invalid", repeated
                    // for every check) is downstream of this one fact, and it buried it.
                    val containerLog = runCatching { Ds.logTail(name, 20) }.getOrDefault("")
                    // The reason the session never came up, when its own log has one:
                    // that belongs before the timeout, not after it.
                    val diagnosis = runCatching { DesktopLauncher.diagnosis(name) }.getOrNull()
                    val reason = buildString {
                        if (diagnosis != null) {
                            append(diagnosis).append("\n\n")
                        }
                        append(
                            if (stillRunning) "The container is running but no desktop appeared in ${DESKTOP_TIMEOUT_MS / 1000} seconds."
                            else "The container is not running: Droidspaces reports no container called '$name', so nothing could start a desktop in it."
                        )
                        if (containerLog.isNotBlank()) {
                            append("\n\nDroidspaces' own log for this container, last lines:\n").append(containerLog.trim())
                        }
                        append("\n\nThen, for completeness: no desktop connected to zygone within ${DESKTOP_TIMEOUT_MS / 1000} seconds.")
                        if (ended.isNotEmpty()) append(" ").append(ended)
                        append(
                            if (stillRunning) " The container is still running; Stop the container ends it."
                            else " The container is not running either."
                        )
                        if (endedTakeover.isNotEmpty()) append(" ").append(endedTakeover)
                        if (netnsNote.isNotEmpty()) append("\n\n").append(netnsNote)
                        if (desktopNote.isNotEmpty()) append("\n\n").append(desktopNote)
                        if (zygoneLog.isNotEmpty()) append("\n\nzygone's log:\n").append(zygoneLog)
                        val desktopSaid = runCatching { DesktopLauncher.logTail(name, 12) }.getOrDefault("")
                        if (desktopSaid.isNotBlank()) append("\n\nThe desktop's own log:\n").append(desktopSaid)
                        if (startedByZygone) append("\n\nzygone start's own output:\n").append(Zy.startLog().take(800))
                        append("\n\nThe container, checked from inside:\n").append(guest)
                        append(notesFor(containerLog))
                    }
                    Registry.launch(
                        LaunchState(name, LaunchStage.Show, "No desktop connected", failure = reason, finished = true, logTail = containerLog)
                    )
                    notify(buildNotification(name, "The container is up, but no desktop connected", showActions = true))
                    return@launch
                }

                // 8. Take the screen. The desktop is on screen; with the setting on,
                // zygone now stops Android's UI so the guest has all of it. It is
                // asked for the desktop that is shown, so no container is touched.
                var takeoverNote = ""
                if (useStart && takeoverWanted) {
                    takeoverNote = "" // start -t took the screen itself
                } else if (dev.auroxion.distros.data.SafePrefs.bool(prefs, "replace_desktop", false)) {
                    Registry.launch(LaunchState(name, LaunchStage.Show, "Handing the screen to the desktop"))
                    notify(buildNotification(name, "Handing the screen to the desktop", showActions = false))
                    val t = runCatching { Zy.takeoverShown() }.getOrNull()
                    if (t == null || !t.ok) {
                        takeoverNote = "Android's UI is still running: zygone answered \"" + (t?.output?.take(160) ?: "no answer") +
                            "\". The desktop is on screen either way."
                    }
                }

                if (virglPath) journalRenderer(name)
                Registry.complete(name, LaunchStage.Show)
                Registry.launch(
                    LaunchState(
                        name,
                        LaunchStage.Show,
                        when {
                            useStart && takeoverWanted -> "The desktop is up, with Android's UI stopped (zygone start -t)"
                            takeoverNote.isEmpty() && dev.auroxion.distros.data.SafePrefs.bool(prefs, "replace_desktop", false) -> "The desktop is up, with Android's UI stopped"
                            else -> "The desktop is up, with Android still running behind it"
                        },
                        finished = true,
                        logTail = containerLog,
                        note = listOf(
                            if (netNote.isNotEmpty()) "Networking: $netNote" else "",
                            netnsNote,
                            desktopNote,
                            takeoverNote,
                        ).filter { it.isNotEmpty() }.joinToString("\n\n"),
                    )
                )
                notify(buildNotification(name, "The desktop is up", showActions = true))
            } catch (c: kotlinx.coroutines.CancellationException) {
                // The service was destroyed, or a newer launch replaced this one.
                // onDestroy already says so with the stage that was really running;
                // reporting it again from here as a Preflight failure is how a
                // cancelled launch read as "failed at Preflight" while the container
                // was up and the failure had nothing to do with preflight.
                throw c
            } catch (t: Throwable) {
                failed(name, Registry.launches.value[name]?.stage ?: LaunchStage.Preflight, Reasons.describe(t))
            } finally {
                stateWatch?.cancel()
                stateWatch = null
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_DETACH)
                stoppedByUs = true
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Plain notes for things his own log already said, so a slow or silent
     * desktop is not a mystery: the container asked for VirGL or PulseAudio and
     * Droidspaces could not find their sockets.
     */
    /**
     * The GPU-side notes for one launch: the container user's access to the GPU node,
     * sudo for that user, and the container's own Vulkan driver when this phone has a
     * package for it. Kept out of the launch coroutine so that body stays small enough
     * for the compiler, and because each part reports itself separately.
     */

    /**
     * The desktop stage of a launch: pick the desktop, give it a session to draw
     * into, and start it as the account that owns its paths. Its own function, not
     * a stretch of the launch coroutine: that coroutine had reached the JVM's
     * method-size ceiling, and this stage is the one that keeps growing.
     */
    private suspend fun startDesktop(
        name: String,
        prefs: android.content.SharedPreferences,
        desktopOverride: String?,
        graphics: dev.auroxion.distros.data.Graphics.Resolution,
        virglPath: Boolean,
        diagVirpipe: Boolean,
        gpuNote: String,
        virglNote: String,
        serverNote: String,
        daemonNote: String,
    ): DesktopOutcome {
        // 6. Desktop. The image's own `desktop` command wins, because that is
        // what he types in the distro's terminal. Then a zygone unit, if the
        // image ships one. Then a desktop this app knows how to start with the
        // environment zygone's own units set.
        // A unit file in the image is not a desktop that starts. An image can ship
        // one without enabling it, and an image whose init is not systemd cannot
        // start it at all. What was measured on a real phone: the unit present,
        // nothing enabled, nothing running, and a launch waiting on a socket that
        // nothing would ever connect to.
        var units = runCatching { DesktopLauncher.units(name) }.getOrDefault(emptyList())
        var unitNote = ""
        if (units.isNotEmpty() && !runCatching { Ds.systemdIsInit(name) }.getOrDefault(false)) {
            unitNote = "${units.first().substringAfterLast('/')} is in the image, but systemd is not this container's " +
                "init, so that unit cannot start; the app starts the session itself instead."
            Journal.record("desktop units in '$name'", 1, unitNote)
            units = emptyList()
        }
        var pick = resolveDesktop(name, prefs, desktopOverride, units)
        if (pick.ask) return DesktopOutcome("", stop = true)
        var plan = pick.plan
        // A command set on the distro's screen is used exactly as written, so
        // when it is not in the container that is the whole answer: say which
        // field it came from and what it is missing, instead of starting a path
        // that cannot run and reporting the shell's error afterwards.
        if (pick.override != null && pick.override.startsWith("/")) {
            val there = runCatching {
                Shell.su("${Ds.BIN} --name='$name' run 'test -x ${pick.override} && echo yes || echo no'", 20_000)
                    .output.contains("yes")
            }.getOrDefault(true)
            if (!there) {
                return DesktopOutcome(
                    "",
                    failure = "The command set for $name on its own screen is ${pick.override}, and there is no such executable in the container.\n\n" +
                        "That field is used exactly as written, so it needs the real path: the desktop's own start command as it is inside this container. " +
                        "Clear it to let the app look for a desktop instead.",
                )
            }
        }

        // zygone's table, applied where the desktop is known: a Wayland compositor is
        // never handed virpipe. The server stays up for the X11 path.
        var gfx = graphics
        if (plan.command != null && plan.label != "XFCE") {
            val node = runCatching { Ds.guestRenderNode(name) }.getOrDefault(false)
            // Which VirGL socket is actually listening inside the container, if any:
            // the app's own server behind the bind mount, or Droidspaces' bridge at
            // Mesa's default path. The renderer is chosen from the answer, so a
            // compositor is never handed virpipe with nothing to connect to.
            val socketProbe = runCatching {
                Shell.su(
                    // Droidspaces' bridge path first, because it is the one that has been
                    // serving the desktop all along; the app's own server second.
                    "${Ds.BIN} --name='$name' run 'for p in /tmp/.virgl_test " +
                        dev.auroxion.distros.data.Graphics.VIRGL_GUEST_SOCKET_SHARED + "; do " +
                        "[ -S ${'$'}p ] && { echo ${'$'}p; break; }; done'",
                    25_000,
                ).output.lines().map { it.trim() }.firstOrNull { it.startsWith("/") }
            }.getOrNull()
            Journal.record("VirGL socket in '$name'", if (socketProbe != null) 0 else 1, socketProbe ?: "none listening")
            val kgsl = runCatching {
                Shell.su("${Ds.BIN} --name='$name' run 'test -e /dev/kgsl-3d0 && echo yes || echo no'", 20_000)
                    .output.contains("yes")
            }.getOrDefault(false)
            // One decision, one line. The mode was resolved before the container
            // was up, so this is where the container's own facts (a render node, a
            // listening VirGL socket) are applied - once, by Graphics.forContainer -
            // and the line below is the only place a launch says what it draws with.
            val decided = dev.auroxion.distros.data.Graphics.forContainer(graphics, node, socketProbe)
            gfx = decided
            Journal.record(
                "renderer for '$name': using ${decided.resolved.label}",
                if (decided.fellBack) 1 else 0,
                decided.why + " · environment: " +
                    decided.env.joinToString(" ") { "${it.first}=${it.second}" }.ifBlank { "none" } +
                    " · the container has a DRM render node: " + (if (node) "yes" else "no") +
                    ", a VirGL socket in it: " + (socketProbe ?: "none"),
            )
            // Droidspaces' own switch is what puts GALLIUM_DRIVER=virpipe in the
            // container's environment, so it is turned off where the container allows
            // it. It is read when the container starts, so a running container keeps
            // the old value until its next start; this launch clears the variables
            // itself either way, and the note says which of the two happened.
            val virglOn = runCatching { dev.auroxion.distros.data.Graphics.toggles(Ds.config(name)).virgl }
                .getOrDefault(false)
            if (virglOn && gfx.resolved != dev.auroxion.distros.data.Graphics.Mode.VirGL) {
                val off = runCatching { dev.auroxion.distros.data.Graphics.setVirgl(name, false) }.getOrNull()
                Journal.record(
                    "Droidspaces VirGL switch for '$name'",
                    if (off == null) 0 else 1,
                    off ?: "turned off: a Wayland desktop must not inherit virpipe",
                )
                gfx = gfx.copy(
                    why = gfx.why + ". Droidspaces' VirGL switch for this container " +
                        (if (off == null) "is now off, so its next start carries no virpipe"
                        else "is still on ($off); this session clears the variables itself"),
                )
            }
        }

        plan = planEnvFor(name, plan, gfx, prefs, diagVirpipe, virglPath)

        // A graphical session is not a root thing. gnome-shell as root asks logind for
        // a session for uid 0, gets NoSuchUser, its state machine never starts, and the
        // shell sits there with no window while zygone waits: that is the launch that
        // looked like a graphics failure and was an account problem. phosh is in front
        // of the same wall, so both run as a real account, created if the image has
        // none. DESKTOP_USER is set as well, which is the variable zygone's own
        // helpers read.
        var accountNote = ""
        if (plan.command != null && (plan.label == "GNOME" || plan.label == "Phosh")) {
            val account = runCatching { DesktopLauncher.ensureDesktopUser(name) }.getOrNull()
            if (account != null) {
                if (plan.user != account) {
                    accountNote = "${plan.label} runs as $account, not ${plan.user}: a Wayland session needs a " +
                        "real account, and as root the shell cannot get a logind session."
                }
                plan = plan.copy(user = account, env = plan.env + ("DESKTOP_USER" to account))
            } else {
                accountNote = "${plan.label} is still set to run as ${plan.user} because no account could be " +
                    "made in the container, and a shell that runs as root will not get a logind session."
            }
        }

        var desktopNote = listOf(gpuNote, virglNote, serverNote.orEmpty(), daemonNote, unitNote, accountNote)
            .filter { it.isNotBlank() }.joinToString(" ")

        // The container's own unit, asked what it is doing rather than assumed from
        // its presence: enabled, active, or neither. Started when it is not running,
        // and when it will not run the app falls back to the session it knows how
        // to start rather than waiting on a socket nothing will connect.
        // Only the plan that actually is the image's unit may be served by a unit. A
        // desktop that was picked or detected is started directly, whatever units the
        // image ships: an active zygone-plasma.service from an earlier experiment is
        // not this launch's answer, and this launch will not wait on it.
        var useUnit = plan.command == null && units.isNotEmpty() && plan.foundBy == "the image's zygone unit"
        if (units.isNotEmpty() && !useUnit) {
            // A stale unit for another desktop is stopped before the session starts,
            // because an active one holds the socket this launch needs. Stopped, not
            // disabled: it is his container, and the card says how to stop it for good.
            val stale = units.first().substringAfterLast('/')
            val staleExec = runCatching { Ds.unitExec(name, stale) }.getOrDefault("")
            val wantedBinary = plan.command?.substringAfterLast('/')
            val otherDesktop = wantedBinary != null && staleExec.isNotBlank() && !staleExec.contains(wantedBinary)
            val staleActive = runCatching { Ds.unitActive(name, stale) }.getOrDefault(false)
            if (otherDesktop && staleActive) {
                val stop = runCatching { Ds.stopUnit(name, stale) }.getOrNull()
                val stopped = stop?.ok == true
                Journal.record(
                    "stale desktop unit '$stale' in '$name'",
                    if (stopped) 0 else 1,
                    "it runs " + staleExec.lines().firstOrNull().orEmpty().trim() +
                        ", which is not the desktop this launch starts; systemctl stop -> rc=${stop?.code ?: -1} " +
                        stop?.output.orEmpty().take(200),
                )
                unitNote = (unitNote + " The container was running its own $stale (" +
                    staleExec.lines().firstOrNull().orEmpty().trim() + "), which is a different desktop, so it was " +
                    (if (stopped) "stopped before this launch started its own session. It is still enabled: "
                    else "not stopped, and it may hold the socket: ") +
                    "`systemctl disable --now $stale` inside $name stops it for good.").trim()
            }
        }
        if (useUnit) {
            val unit = units.first().substringAfterLast('/')
            // A unit is only this launch's business when it runs the desktop being
            // launched. A leftover zygone-plasma.service with startplasma-wayland
            // missing, enabled and failing every fifteen seconds, is not.
            val unitExec = runCatching { Ds.unitExec(name, unit) }.getOrDefault("")
            // What he picked, not only what was detected: the point is to catch a
            // unit for a different desktop even when detection found nothing.
            val pickedId = desktopOverride ?: dev.auroxion.distros.data.SafePrefs.string(prefs, "desktop_id_$name")
            val wanted = plan.command?.substringAfterLast('/')
                ?: pickedId?.let { DesktopLauncher.recipeBinary(it) }
            val foreign = unitExec.isNotBlank() && wanted != null && !unitExec.contains(wanted)
            if (foreign) {
                Journal.record(
                    "container desktop unit '$unit' in '$name'",
                    1,
                    "not started: it runs something else. ExecStart says: " + unitExec.lines().first().trim(),
                )
                val enabledNow = runCatching { Ds.unitEnabled(name, unit) }.getOrDefault(false)
                unitNote = (unitNote + " The container has its own $unit, and it was not started because it does not run " +
                    "this desktop: it runs " + unitExec.lines().first().trim() + "." +
                    if (enabledNow) " It is enabled, so systemd starts it at every boot and it will keep failing until it is " +
                        "disabled. That is his container, so the app does not touch it: `systemctl disable --now $unit` " +
                        "inside $name stops it for good."
                    else "").trim()
                useUnit = false
            }
        }
        if (useUnit) {
            val unit = units.first().substringAfterLast('/')
            val enabled = runCatching { Ds.unitEnabled(name, unit) }.getOrDefault(false)
            val active = runCatching { Ds.unitActive(name, unit) }.getOrDefault(false)
            // The start is logged with its own exit code and words: "enable --now" that
            // silently does nothing leaves the unit disabled, which is exactly what a
            // real run showed, so the answer is kept rather than assumed.
            // The unit's own condition is the socket. The app starts it only once
            // the socket is really there, so the condition is met when systemd
            // evaluates it, which is the whole reason a unit enabled at boot never
            // runs: it is evaluated once, before zygone has served the container.
            var socketThere = runCatching { Ds.guestSocket(name) }.getOrDefault(false)
            if (!socketThere) {
                val until = System.currentTimeMillis() + SOCKET_WAIT_MS
                while (System.currentTimeMillis() < until && !socketThere) {
                    delay(1_000)
                    socketThere = runCatching { Ds.guestSocket(name) }.getOrDefault(false)
                }
            }
            if (!socketThere) {
                Journal.record(
                    "container desktop unit '$unit' in '$name'",
                    1,
                    "not started: /run/zygone/wayland-0 is not in the container, which is this unit's own start condition",
                )
                unitNote = (unitNote + " /run/zygone/wayland-0 is not in the container, so $unit would be skipped by its own " +
                    "start condition; the app started the session itself instead.").trim()
                useUnit = false
                plan = resolveDesktop(name, prefs, desktopOverride, emptyList()).plan
            }
            var startCode = 0
            var startWords = ""
            if (useUnit && !active) {
                val started = runCatching { Ds.startUnit(name, unit, enable = !enabled) }.getOrNull()
                startCode = started?.code ?: -1
                startWords = started?.output?.take(600).orEmpty()
                Journal.record(
                    "starting container desktop unit '$unit' in '$name'",
                    startCode,
                    (if (enabled) "systemctl start" else "systemctl enable --now") + " -> rc=$startCode " + startWords,
                )
            }
            // Asked again after the start, so what is reported is the unit's state
            // and not what was asked of it.
            val activeAfter = runCatching { Ds.unitActive(name, unit) }.getOrDefault(false)
            val enabledAfter = runCatching { Ds.unitEnabled(name, unit) }.getOrDefault(enabled)
            Journal.record(
                "container desktop unit '$unit' in '$name'",
                if (activeAfter) 0 else 1,
                "enabled=$enabled active=$active started=${!active} rc=$startCode -> enabled=$enabledAfter active=$activeAfter" +
                    (if (startWords.isBlank()) "" else " | start said: " + startWords.lines().take(3).joinToString(" ")),
            )
            // is-active is not proof that a desktop is running. The only proof is
            // the socket being held by a process inside the container (or a session
            // process in ps), so an active unit gets a short window to take it. One
            // that reports active and holds nothing has failed, whatever systemd
            // says, and its own status and journal are captured here because they
            // are the evidence that explains it.
            var unitHolds = false
            if (activeAfter) {
                Registry.launch(LaunchState(name, LaunchStage.Desktop, "The container's unit is active: $unit, waiting for it to take the socket"))
                notify(buildNotification(name, "Waiting for $unit to take the socket", showActions = false))
                // Two honest signals: a session process in the container, or zygone
                // itself handing the screen over (its own "showing the guest" count,
                // which has no side effect, unlike asking it to show). The socket
                // holder check is not one of them: it cannot see across the network
                // namespace and said "no" in every dump.
                val shownBefore = runCatching { dev.auroxion.distros.data.Zy.shownCount() }.getOrDefault(0)
                val startedAt = System.currentTimeMillis()
                while (System.currentTimeMillis() - startedAt < UNIT_PROOF_MS) {
                    if (runCatching { Ds.guestLive(name, true) }.getOrDefault(false) == true) { unitHolds = true; break }
                    if (runCatching { dev.auroxion.distros.data.Zy.shownCount() }.getOrDefault(0) > shownBefore) {
                        unitHolds = true
                        break
                    }
                    delay(1_000)
                }
            }
            // A KDE unit can be active with its compositor already dead: startplasma
            // stays alive after KWin quits, so "a session process exists" is not the
            // answer. KWin is asked for by name, and its own journal lines are kept
            // for the note when it is gone.
            val isKde = unit.contains("plasma", ignoreCase = true)
            var kwinAlive = true
            var kwinLines = ""
            if (unitHolds && isKde) {
                kwinAlive = false
                for (i in 0 until 5) {
                    delay(2_000)
                    kwinAlive = runCatching {
                        Shell.su("${Ds.BIN} --name='$name' run 'ps -A -o comm= 2>/dev/null | grep -qx kwin_wayland && echo yes || echo no'", 20_000)
                            .output.contains("yes")
                    }.getOrDefault(false)
                    if (kwinAlive) break
                }
                if (!kwinAlive) {
                    val renderNode = runCatching { Ds.guestRenderNode(name) }.getOrDefault(true)
                    if (!renderNode) {
                        desktopNote = (desktopNote + " There is no /dev/dri/renderD128 in this container, and KWin needs a DRM render node to " +
                            "draw; VirGL on or off does not change that. The desktop is installed and the session starts, but nothing can " +
                            "reach the screen until the container has a render node.").trim()
                        Journal.record("kwin in '$name': no render node", 1, desktopNote)
                    }
                    kwinLines = runCatching { Ds.unitJournal(name, unit) }.getOrDefault("")
                        .lines().filter { it.contains("kwin", true) || it.contains("composit", true) }
                        .takeLast(6).joinToString(" ")
                    Journal.record("kwin in '$name' after $unit started", 1, kwinLines.ifBlank { "(the journal has no kwin lines)" })
                }
            }
            if (unitHolds && kwinAlive) {
                Registry.launch(LaunchState(name, LaunchStage.Desktop, "The container's own desktop is running: $unit"))
            } else {
                val status = runCatching { Ds.unitStatus(name, unit) }.getOrDefault("(no status)")
                val journal = runCatching { Ds.unitJournal(name, unit) }.getOrDefault("(no journal)")
                Journal.record(
                    "container desktop unit '$unit' did not take the socket in '$name'",
                    1,
                    "enabled=$enabledAfter active=$activeAfter\n\n--- systemctl status ---\n$status\n\n--- journal ---\n$journal",
                )
                useUnit = false
                desktopNote = (desktopNote + " " + "The image's own unit $unit " +
                    (if (activeAfter && !kwinAlive) "reports active but its compositor is gone: kwin_wayland exited" +
                        (if (kwinLines.isNotBlank()) " (its last lines: $kwinLines)" else " (its journal has no kwin lines)")
                    else if (activeAfter) "reports active but nothing in the container is running a session and zygone " +
                        "never showed its guest" else "would not run") +
                    " (enabled=$enabledAfter, active=$activeAfter), so the app started the session itself. " +
                    "Its own status and journal are in the launch journal.").trim()
                plan = resolveDesktop(name, prefs, desktopOverride, emptyList()).plan
                Registry.launch(
                    LaunchState(name, LaunchStage.Desktop, "The container's unit $unit did not take the socket; starting the session directly")
                )
            }
        }
        if (useUnit) {
            // Nothing more to do here: the container's unit owns the session, and
            // the wait below looks for the socket being held, which is what the
            // unit produces when it works.
        } else {
            // A desktop from an earlier session holds the socket this launch
            // just replaced. It can never connect, so it is ended here rather
            // than waited for.
            val orphan = runCatching { DesktopLauncher.stopExisting(name) }.getOrDefault("")
            if (orphan.contains("killed")) {
                desktopNote = "A desktop from an earlier session was still running ($orphan) and held the old socket, " +
                    "so it was ended before this launch started a new one."
            }
            Registry.launch(LaunchState(name, LaunchStage.Desktop, "Waiting for the container's init"))
            notify(buildNotification(name, "Waiting for the container", showActions = false))
            val notReady = awaitDesktopReady(name, virglPath)
            if (notReady != null) return DesktopOutcome("", failure = notReady)
            if (plan.command == null) {
                Journal.record(
                    "desktop probe for '$name': nothing found",
                    1,
                    "looked for " + DesktopLauncher.LOOKED_FOR.joinToString(", "),
                )
                // A container prepared for Anland, Droidspaces' own KWin display
                // path, has no reason to carry a zygone-compatible session.
                val anland = runCatching {
                    Ds.show()?.running?.firstOrNull { it.name == name }?.anlandSock
                }.getOrNull()
                // A desktop that was picked and is not installed says so in its own
                // words: that is a different fault from "this image has no desktop",
                // and it is the one the user can fix by installing the desktop or
                // picking another.
                val pickedGone = plan.foundBy.startsWith("the desktop picked")
                DesktopSupport.markMissing(
                    name,
                    if (pickedGone) plan.foundBy + ". The binaries were looked for on PATH and at " +
                        DesktopLauncher.LOOKED_FOR.joinToString(", ") + ", and none of them is there. " +
                        "Install the desktop in $name, or pick one this container has."
                    else "no desktop found in $name. It was looked for on PATH and at " +
                        DesktopLauncher.LOOKED_FOR.joinToString(", ") + ", and none of them is there.",
                )
                val imageScript = runCatching { DesktopLauncher.desktopCommand(name) }.getOrNull()
                desktopNote = (if (pickedGone) plan.foundBy + ". " else "no desktop found in $name. ") +
                    "It was looked for on PATH and at " +
                    DesktopLauncher.LOOKED_FOR.joinToString(", ") + ", and none of them is there." +
                    (if (imageScript != null)
                        " The image ships its own $imageScript; the app no longer runs a script to start the desktop, so this one has to be named by hand."
                    else "") +
                    if (!anland.isNullOrBlank()) {
                        " This container is set up for Anland, Droidspaces' own display path (it has a live " +
                            "anland_sock), so it needs a desktop for zygone installed before this can work."
                    } else {
                        ""
                    }
            } else {
                Journal.record(
                    "desktop probe for '$name': ${plan.command} as ${plan.user}",
                    0,
                    plan.foundBy,
                )
                // The zygone session has to exist before a compositor is
                // exec'd. Without it the compositor has nothing to draw into,
                // exits at once, and the launch reads like a crash: that is the
                // launch that ended with "nothing is connected to zygone".
                var sessionProblem = ""
                if (runCatching { Zy.status() }.getOrNull()?.daemonRunning != true) {
                    Registry.launch(
                        LaunchState(name, LaunchStage.Desktop, "Starting zygone's daemon, which the desktop draws into")
                    )
                    Zy.startDaemon()
                    var waited = 0
                    while (waited < 50 && !Zy.socketPresent()) {
                        delay(200)
                        waited++
                    }
                }
                // A daemon with no session is not a session: after `zygone
                // stop` its socket, env and speaker are gone until something
                // opens one for a container. takeover is that verb in the
                // zygone this phone runs (v1.4.0 has no `start`), and it is
                // what makes /run/zygone/wayland-0 exist inside the container.
                var takeoverNote = ""
                if (!Zy.socketPresent()) {
                    Registry.launch(
                        LaunchState(name, LaunchStage.Desktop, "zygone has no session for $name; opening one")
                    )
                    val taken = runCatching { Zy.takeover(name) }.getOrNull()
                    var waited = 0
                    while (waited < 75 && !Zy.socketPresent()) {
                        delay(200)
                        waited++
                    }
                    takeoverNote = "zygone takeover -n $name: " +
                        (taken?.output?.lines()?.firstOrNull { it.isNotBlank() } ?: "no answer")
                    Journal.record(
                        "zygone session for '$name'",
                        if (Zy.socketPresent()) 0 else 1,
                        takeoverNote,
                    )
                }
                if (!Zy.socketPresent()) {
                    sessionProblem = "zygone's daemon is not serving: ${Zy.GUEST_SOCKET} is not there, " +
                        "so a compositor would have nothing to connect to. Nothing was started. " +
                        takeoverNote
                } else {
                    val inside = Shell.su(
                        "${Ds.BIN} --name='$name' run 'test -S /run/zygone/wayland-0 && echo yes || echo no'",
                        20_000,
                    ).output.contains("yes")
                    if (!inside) {
                        sessionProblem = "the container has no /run/zygone/wayland-0: the bind of zygone's " +
                            "folder did not land, so a compositor would have nothing to connect to. Nothing was started."
                    }
                }
                if (sessionProblem.isNotEmpty()) {
                    Journal.record("zygone session missing before the desktop for '$name'", 1, sessionProblem)
                    return DesktopOutcome("", failure = sessionProblem)
                }

                // VirGL, from the desktop user's side: a connect to the socket, as
                // that user, before anything starts. The socket is a unix socket, so
                // this is a permission question, and the answer decides whether virpipe
                // can work at all.
                //
                // It used to run only for wlroots desktops, because /tmp/.virgl_test
                // was the wlroots path for ztMETRO. That is why a GNOME launch could
                // report "listening" over a socket that refused a probe: nothing ever
                // asked. It is asked on every VirGL launch now, whatever the desktop.
                // zygone's own display socket, before anything starts: what it is, who
                // owns it and its mode, on the card and in the journal every launch. No
                // claim about why a connect fails - only what was read.
                val zyFacts = runCatching { DesktopLauncher.zygoneSocketFacts(name) }.getOrNull()
                if (!zyFacts.isNullOrBlank()) {
                    Journal.record("zygone display socket for '$name'", 0, zyFacts)
                    desktopNote = (if (desktopNote.isBlank()) "" else desktopNote + " ") + zyFacts + "."
                }
                val zyConnect = runCatching {
                    connectAs(name, plan.user, "/run/zygone/wayland-0", "zygone's display socket")
                }.getOrNull()
                if (zyConnect != null) {
                    Journal.record(
                        "connect as '${plan.user}' to zygone's display socket for '$name'",
                        if (zyConnect.ok == true) 0 else 1,
                        // zygone reads the peer's PID namespace after it accepts, and
                        // this helper exits as soon as connect() returns. A peer that
                        // is already gone has namespace 0, and zygone writes "refused
                        // pid N: its PID namespace 0 is not the one shown, 0" - a
                        // refusal this test itself causes, not the desktop being kept
                        // out. Said here so that line is never read as evidence about
                        // the devkit.
                        zyConnect.note + (if (zyConnect.ok == true)
                            " A bare connect is not admission: zygone reads the peer's PID namespace after it " +
                                "accepts, and this helper has already exited by then, so zygone's log records a " +
                                "refusal for a pid that is gone. That line is this test, not the desktop."
                        else ""),
                    )
                    if (zyConnect.ok == false) {
                        return DesktopOutcome(
                            desktopNote,
                            failure = "The desktop's account '${plan.user}' could not open zygone's display socket " +
                                "/run/zygone/wayland-0: " + zyConnect.note +
                                " The devkit is zygone's client, so it would fail to open the display and take the " +
                                "shell with it, so this launch stopped here rather than starting a compositor that " +
                                "cannot present.",
                        )
                    }
                }
                // The container's own client is the authority. The app-side connect is
                // advisory (its uid, its label); this one is the client that will draw,
                // so a refusal here is what turns the launch into a CPU one, and it says
                // so instead of starting a desktop that cannot reach the server.
                if (virglPath) {
                    val answer = runCatching { virglConnectAs(name, plan.user) }.getOrNull()
                    if (answer != null) {
                        desktopNote = (if (desktopNote.isBlank()) "" else desktopNote + " ") + answer.note
                        if (answer.ok == false) {
                            gfx = dev.auroxion.distros.data.Graphics.forWayland(graphics, null).copy(
                                why = "the desktop's own client was refused by the VirGL socket, so this launch draws on the CPU",
                            )
                            plan = planEnvFor(name, plan, gfx, prefs, diagVirpipe, false)
                            desktopNote = desktopNote + " VirGL was asked for, the desktop's own client could not " +
                                "connect, so this launch draws on the CPU."
                            Journal.record(
                                "VirGL refused by the container's own client for '$name'",
                                1,
                                answer.note,
                            )
                        }
                    }
                }
                Registry.launch(
                    LaunchState(name, LaunchStage.Desktop, "Starting ${plan.command} as ${plan.user}, from ${plan.foundBy}")
                )
                notify(buildNotification(name, "Starting the desktop inside the container", showActions = false))
                if (unwatched(name, "desktop user")) return DesktopOutcome(desktopNote, stop = true)
                val uidAnswer = runCatching { DesktopLauncher.effectiveUidAnswer(name, plan.user) }.getOrNull()
                val uid = uidAnswer?.value.orEmpty()
                // Three answers, not two: as asked, a real wrong uid, and no answer at
                // all. The last one used to be reported as "the wrapper reports uid
                // unknown ... the switch did not take", which reads as a fault in the
                // account when the container had simply stopped answering.
                Journal.record(
                    "desktop user: asked for ${plan.user}, the container reports uid ${uid.ifBlank { "unknown" }}",
                    0,
                    when {
                        plan.user == "root" -> ""
                        uidAnswer == null || !uidAnswer.answered ->
                            "unknown: the container did not answer, so whether the user switch took is not established"
                        uid == "0" -> "the switch did not take: it runs as uid 0"
                        else -> "as asked"
                    },
                )
                if (plan.user != "root" && uid == "0") {
                    desktopNote = "The app asked for ${plan.user} but the desktop runs as root (uid 0); " +
                        "the user switch did not take in this container."
                }
                // His rule first: the desktop's own paths belong to its user.
                val (desktopHome, desktopRuntime) = runCatching {
                    DesktopLauncher.homeAndRuntime(name, plan.user)
                }.getOrDefault("/root" to "/run/user/0")
                val ownershipNote = runCatching {
                    DesktopLauncher.ownUserPaths(name, plan.user, desktopHome, desktopRuntime)
                }.getOrDefault("")
                // Then the probe that decides which cause is real here: the
                // cache the glycin loader binds, and whether bwrap can make a
                // namespace as this account.
                val probe = runCatching { DesktopLauncher.probeLoader(name, plan.user, desktopHome) }.getOrNull()
                // The probe asks whether bwrap runs. The previous session's own
                // log says what actually happened to a desktop that died, and it
                // is the stronger evidence: a namespace hook can make the probe
                // pass while bwrap's full --unshare-all still fails.
                val evidence = runCatching { DesktopLauncher.sandboxEvidence(name) }.getOrNull()
                val sandbox = if (evidence != null) false else probe?.bwrap
                val sandboxNote = when {
                    evidence != null ->
                        "The last session's own log shows the image loader exiting 1 under bwrap, " +
                            "so the image and web sandboxes are off for this desktop: " + evidence
                    sandbox == true -> "bwrap works here, so the loader sandbox is left on"
                    sandbox == false -> "bwrap cannot run here" +
                        (if (probe?.detail.isNullOrBlank()) "" else " (${probe.detail})") +
                        ", so the image and web sandboxes are off for this desktop"
                    else -> "bwrap is not installed here, so the loader sandbox question does not arise"
                } + (if (probe?.cacheWritable == false)
                    "; and $desktopHome/.cache/glycin was not writable by ${plan.user}, which is the other candidate cause" else "")
                // The wlroots this app carries goes in before the start, and only for
                // the launch that asks for it: its own directory, never over a file the
                // container's package manager owns.
                if (plan.wlroots) {
                    val lib = WlrootsLib.ensure(name, applicationContext)
                    // A desktop started without the library this launch meant to put in
                    // place would fail exactly as it did before, and the log would look
                    // like a new problem. So a failed install stops the launch here.
                    if (lib.failed) return DesktopOutcome("", failure = lib.note)
                    desktopNote = listOf(desktopNote, lib.note).filter { it.isNotBlank() }.joinToString(" ")
                }
                // mutter on a vgem render node is mutter drawing on a device that cannot
                // accelerate: his 21:04 log has "Added device '/dev/dri/renderD128' (vgem)",
                // "GPU /dev/dri/renderD128 selected as primary" and then llvmpipe for every
                // pixel. On a VirGL launch for GNOME the node is hidden from mutter, so its
                // headless backend takes the surfaceless renderer the same container has
                // already been measured on with virpipe. The graphics environment is not
                // touched: this only decides which device mutter sees.
                if (gfx.resolved == dev.auroxion.distros.data.Graphics.Mode.VirGL &&
                    (plan.label == "GNOME" || plan.command?.contains("gnome-shell") == true)
                ) {
                    val vgem = runCatching { DesktopLauncher.ignoreVgemForMutter(name) }.getOrNull()
                    if (!vgem.isNullOrBlank()) {
                        desktopNote = (if (desktopNote.isBlank()) "" else desktopNote + " ") + vgem + "."
                    }
                }
                if (plan.args.contains("--devkit")) {
                    val devkit = runCatching { DesktopLauncher.devkit(name) }.getOrNull()
                    when {
                        devkit?.path != null ->
                            Journal.record("mutter devkit in '$name'", 0, devkit.path)
                        // No answer is not a missing package. A launch that was torn
                        // down under the check used to report "no mutter-devkit binary
                        // in the container" and send him after a package that was
                        // there all along (the same check found /usr/lib/mutter-devkit
                        // at 17:14).
                        devkit == null || !devkit.answered -> {
                            Journal.record(
                                "mutter devkit in '$name': unknown",
                                0,
                                if (destroyed)
                                    "the launch service was destroyed while this launch was running, so the container's own " +
                                        "state could not be read. Nothing here says the devkit is missing."
                                else
                                    "the container did not answer the check, so whether the devkit is there is not established. " +
                                        "Nothing here says it is missing.",
                            )
                            desktopNote = (desktopNote + " The mutter devkit could not be checked: the container did not " +
                                "answer, so this launch does not say it is missing.").trim()
                        }
                        else -> {
                            // Not a warning to log and step past. gnome-shell --devkit with
                            // no devkit runs a shell that never makes a window, and says so
                            // only in a libmutter warning inside the session bus: the launch
                            // looks like a desktop that started and drew nothing.
                            val pkg = runCatching { DesktopLauncher.devkitPackage(name) }.getOrNull()
                            val why = "GNOME's nested shell on this image is the mutter devkit, and the devkit binary is not " +
                                "in the container. gnome-shell looked for /usr/lib/mutter-devkit; the app looked for " +
                                "/usr/libexec/mutter-devkit, /usr/lib/mutter-devkit, /usr/lib/mutter-devkit/mutter-devkit, " +
                                "/usr/bin/mutter-devkit and mutter-devkit on PATH, and found none of them. " +
                                (if (pkg != null) "Install $pkg and launch again."
                                else "This image's family is not one the app knows a devkit package for, so the package has to be found by hand: the shell needs the file at /usr/lib/mutter-devkit.")
                            Journal.record("mutter devkit missing in '$name'", 1, why)
                            return DesktopOutcome(desktopNote, failure = why)
                        }
                    }
                }
                if (unwatched(name, "starting the desktop")) return DesktopOutcome(desktopNote, stop = true)
                var started = DesktopLauncher.start(name, plan, gfx, sandbox)
                if (started.ok) startedDesktopFor.add(name)
                if (!started.ok) {
                    desktopNote = "Starting the desktop inside the container failed: ${started.output.take(200)}"
                } else {
                    // The compositor is watched for as long as this launch owns it, not
                    // for a six-second window: his 00:00 dump has the shell die fourteen
                    // seconds in, and the app said nothing and restarted nothing. While
                    // it is up, the desktop's own socket fds and the server's connection
                    // count are written down whenever they change, so the next dump can
                    // match mesa's "lost connection to rendering server on 8" to a real
                    // socket and name the side that closed it.
                    var alive = true
                    var desktopLog = ""
                    var rendererNote = ""
                    var restartedOnce = false
                    var cpuRetried = false
                    var lastSockets = ""
                    var lastConnections = ""
                    var serverWasUp = false
                    var serverRestarted = false
                    val watchedFrom = System.currentTimeMillis()
                    while (true) {
                        delay(3_000)
                        val up = runCatching { DesktopLauncher.alivePid(name) }.getOrDefault(true)
                        val sockets = runCatching { DesktopLauncher.desktopClientSockets(name) }.getOrNull()
                        if (!sockets.isNullOrBlank() && sockets != lastSockets) {
                            Journal.record("the desktop's socket fds in '$name'", 0, sockets)
                            lastSockets = sockets
                        }
                        if (gfx.resolved == dev.auroxion.distros.data.Graphics.Mode.VirGL) {
                            val conns = runCatching { dev.auroxion.distros.data.VirglServer.clients() }.getOrNull()
                            if (!conns.isNullOrBlank() && conns != lastConnections) {
                                Journal.record("virgl server connections in '$name'", 0, conns)
                                lastConnections = conns
                            }
                            // The server is watched too, so that the desktop is never the
                            // thing that reports it died. If it goes while the desktop is
                            // up, that is written down with its own state and last words,
                            // and it is started once more.
                            val srv = runCatching {
                                dev.auroxion.distros.data.VirglServer.state(applicationContext)
                            }.getOrNull()
                            if (srv != null) {
                                if (srv.phase == dev.auroxion.distros.data.VirglServer.Phase.Listening) {
                                    serverWasUp = true
                                } else if (serverWasUp) {
                                    serverWasUp = false
                                    Journal.record(
                                        "the VirGL server went away during '$name'",
                                        1,
                                        srv.line + (if (srv.log.isBlank()) "" else " · it printed: " + srv.log.take(500)) +
                                            (if (lastConnections.isBlank()) "" else " · connections before: $lastConnections"),
                                    )
                                    if (!serverRestarted) {
                                        serverRestarted = true
                                        val back = runCatching {
                                            dev.auroxion.distros.data.VirglServer.ensureRunning(applicationContext)
                                        }.getOrNull()
                                        Journal.record(
                                            "restarting the VirGL server for '$name'",
                                            if (back?.phase == dev.auroxion.distros.data.VirglServer.Phase.Listening) 0 else 1,
                                            back?.line ?: "no answer",
                                        )
                                        if (back?.phase == dev.auroxion.distros.data.VirglServer.Phase.Listening) {
                                            serverWasUp = true
                                        }
                                    }
                                }
                            }
                        }
                        if (up) {
                            alive = true
                            if (System.currentTimeMillis() - watchedFrom > 120_000) break
                            continue
                        }
                        alive = false
                        desktopLog = runCatching { DesktopLauncher.logTail(name) }.getOrDefault("")
                        val exit = runCatching { DesktopLauncher.desktopExit(name) }.getOrNull()
                        val seconds = ((System.currentTimeMillis() - watchedFrom) / 1000).toInt()
                        val why = desktopLog.lines().firstOrNull {
                            it.contains("lost connection to rendering server", true) ||
                                it.contains("socket disconnected", true) ||
                                it.contains("Shutting down", true) ||
                                it.contains("Failed to open display", true)
                        }?.trim().orEmpty()
                        Journal.record(
                            "the desktop died in '$name'",
                            1,
                            "it was up for ${seconds}s · exit: " + (exit ?: "not recorded") +
                                (if (why.isBlank()) "" else " · its own words: $why") +
                                " · the desktop's fds were: " + lastSockets.ifBlank { "(not listed)" } +
                                " · the server held: " + lastConnections.ifBlank { "(not read)" },
                        )
                        if (!cpuRetried && dev.auroxion.distros.data.Graphics.looksLikeRenderFailure(desktopLog) &&
                            gfx.resolved != dev.auroxion.distros.data.Graphics.Mode.Software
                        ) {
                            val cpu = dev.auroxion.distros.data.Graphics.forWayland(gfx, null)
                            Journal.record(
                                "renderer fallback for '$name'",
                                1,
                                "the compositor exited with the rendering-server failure; restarting once on the CPU",
                            )
                            val retryPlan = planEnvFor(name, pick.plan, cpu, prefs, false, false)
                            runCatching { DesktopLauncher.stopExisting(name) }
                            delay(1_000)
                            val retried = runCatching { DesktopLauncher.start(name, retryPlan, cpu, sandbox) }.getOrNull()
                            cpuRetried = true
                            if (retried?.ok == true) {
                                plan = retryPlan
                                gfx = cpu
                                startedDesktopFor.add(name)
                                rendererNote = "VirGL was tried first and the compositor died on the rendering " +
                                    "server, so this launch was restarted on the CPU. "
                                continue
                            }
                            rendererNote = "VirGL failed on the rendering server and the CPU restart did not start either: " +
                                (retried?.output?.take(200) ?: "no answer") + ". "
                            break
                        }
                        if (restartedOnce) {
                            rendererNote = rendererNote + "It died again ${seconds}s after the restart and was left stopped. "
                            break
                        }
                        restartedOnce = true
                        Journal.record(
                            "restarting the desktop in '$name'",
                            1,
                            "it died ${seconds}s after it started" + (if (exit != null) " (exit $exit)" else "") +
                                "; starting it once more",
                        )
                        runCatching { DesktopLauncher.stopExisting(name) }
                        delay(1_000)
                        val again = runCatching { DesktopLauncher.start(name, plan, gfx, sandbox) }.getOrNull()
                        if (again?.ok == true) {
                            startedDesktopFor.add(name)
                            rendererNote = rendererNote + "It died ${seconds}s after it started" +
                                (if (exit != null) " (exit $exit)" else "") +
                                (if (why.isBlank()) "" else " (\"$why\")") + ", so it was started again once. "
                        } else {
                            rendererNote = rendererNote + "It died ${seconds}s after it started and the restart did " +
                                "not start: " + (again?.output?.take(200) ?: "no answer") + ". "
                            break
                        }
                    }
                    val sessions = runCatching { DesktopLauncher.sessionCount(name) }.getOrNull()
                    if (sessions != null && (plan.label == "GNOME" || plan.label == "Phosh")) {
                        desktopNote = "logind in the container reports $sessions session(s) after this launch. " +
                            (if (sessions == 0) "A Wayland shell with no session is the case gnome-shell refuses; " else "")
                    }
                    val used = runCatching { DesktopLauncher.lastRenderer[name] }.getOrNull()
                    val dri = runCatching { DesktopLauncher.lastDriNote[name] }.getOrNull()
                    // Asked for and answered are two different facts. The env says what
                    // this launch asked Mesa for; mutter's own lines say which device and
                    // renderer it built; a GL client in that session says what Mesa
                    // actually handed out. "virgl (Mali-G57)" and "llvmpipe" is the whole
                    // answer, and it is read, not inferred.
                    // And what the server itself is serving: clients, and how many of
                    // them hold a Mali context. That is the answer to "is this desktop
                    // rendering on the GPU", asked of the processes rather than inferred
                    // from a log that is block-buffered.
                    val virglClients = if (gfx.resolved == dev.auroxion.distros.data.Graphics.Mode.VirGL) {
                        runCatching { dev.auroxion.distros.data.VirglServer.clients() }.getOrNull()
                    } else null
                    if (!virglClients.isNullOrBlank()) {
                        Journal.record("virgl server connections for '$name'", 0, virglClients)
                    }
                    val mutterSaid = runCatching { DesktopLauncher.rendererEvidence(name) }.getOrNull()
                    // No GL client is started here, and that is deliberate. The VirGL
                    // server runs --no-fork, one client at a time, and his 22:49 dump has
                    // the desktop's own rendering connection reset ("lost connection to
                    // rendering server on 8 read -1 104", then mutter's "Client error:
                    // socket disconnected" and "Shutting down GNOME Shell") in the same
                    // second an eglinfo probe ran as the desktop user. The measurement is
                    // taken before the desktop starts instead, by the GL probe, and quoted
                    // from there.
                    val measured = DesktopLauncher.lastRendererSaid[name]
                    val rendererSaid = buildString {
                        if (used != null) append("renderer asked for: $used. ")
                        if (!mutterSaid.isNullOrBlank()) append("mutter itself: $mutterSaid. ")
                        if (!measured.isNullOrBlank()) append("a GL client in the container reads: $measured. ")
                        if (!virglClients.isNullOrBlank()) append("the VirGL server: $virglClients. ")
                        if (measured.isNullOrBlank() && mutterSaid.isNullOrBlank()) {
                            append("Nothing named a renderer, so which driver answered is not established. ")
                        }
                    }
                    desktopNote = desktopNote + "The app started the compositor itself: ${plan.command}" +
                        (if (plan.args.isNotBlank()) " ${plan.args}" else "") +
                        " as ${plan.user}, from ${plan.foundBy}. " +
                        (if (alive) "It was still running six seconds later." else "It exited within six seconds.") +
                        "\n" + rendererNote + "Graphics: " +
                        rendererSaid +
                        (if (!dri.isNullOrBlank()) dri + " " else "") +
                        (if (gfx.resolved == dev.auroxion.distros.data.Graphics.Mode.VirGL)
                            "GPU through VirGL (" + gfx.line + ")"
                        else if (gfx.why.contains("render node"))
                            "the DRM render node (" + gfx.line + ")"
                        else if (gfx.resolved == dev.auroxion.distros.data.Graphics.Mode.Software)
                            "CPU because VirGL refused (" + gfx.line + ")"
                        else gfx.line) +
                        (if (ownershipNote.isBlank()) "" else "\n$ownershipNote") +
                        "\n$sandboxNote" +
                        (if (desktopLog.isBlank()) "" else "\nIts own log:\n$desktopLog") +
                        (if (plan.wlroots) "\n" + WlrootsLib.evidence(name, plan.command) else "")
                }
            }
        }

        // VirGL end to end: Droidspaces bridges its server's socket into the
        // container at /tmp/.virgl_test. If that is missing, virpipe has
        // nothing to talk to and the desktop draws in software whatever the
        // environment says, so the launch says which it is.
        // KWin is not wlroots: /tmp/.virgl_test is the wlroots virgl path (it exists
        // for ztMETRO), so this question means nothing for a KDE desktop and its
        // answer was being read as "the desktop drew nothing".
        if (virglPath && plan.wlroots) {
            val bridged = runCatching {
                Shell.su(
                    "${Ds.BIN} --name='$name' run 'test -S ${dev.auroxion.distros.data.Graphics.VIRGL_GUEST_SOCKET} && echo yes || echo no'",
                    20_000,
                ).output.contains("yes")
            }.getOrDefault(false)
            val line = if (bridged)
                "VirGL: the server's socket is in the container at ${dev.auroxion.distros.data.Graphics.VIRGL_GUEST_SOCKET}"
            else
                "VirGL: no socket at ${dev.auroxion.distros.data.Graphics.VIRGL_GUEST_SOCKET} in the container, so this desktop cannot have drawn on the GPU"
            Journal.record("virgl bridge for '$name'", if (bridged) 0 else 1, line)
            desktopNote = (if (desktopNote.isBlank()) "" else desktopNote + " ") + line
        }
        Registry.complete(name, LaunchStage.Desktop)
        return DesktopOutcome(desktopNote)
    }

    private suspend fun gpuNotes(name: String): String {
        val prefs = getSharedPreferences("distros", 0)
        var gpuNote = ""
                    // The desktop user and the GPU node, before the desktop starts: the node
                    // is root:<gpu gid> 0660, and a regular account is in neither.
                    val gpuUser = dev.auroxion.distros.data.SafePrefs.string(prefs, "desktop_user_$name") ?: "root"
                    val gpuAccess = runCatching {
                        DesktopLauncher.ensureGpuAccess(name, gpuUser)
                    }.getOrNull()
                    if (gpuAccess != null) gpuNote = "GPU access: $gpuAccess"
                    val sudoLine = runCatching { DesktopLauncher.ensureSudo(name, gpuUser) }.getOrNull()
                    if (sudoLine != null) gpuNote = (if (gpuNote.isBlank()) "" else gpuNote + " ") + "sudo: $sudoLine"
                    runCatching {
                        val gpuContainer = dev.auroxion.distros.data.GpuSetup.container(name)
                        val gpuPlan = dev.auroxion.distros.data.GpuSetup.plan(
                            dev.auroxion.distros.data.GpuSetup.device(), gpuContainer,
                        )
                        if (gpuPlan.install) {
                            Registry.launch(
                                LaunchState(name, LaunchStage.Start, "Installing the GPU driver this phone needs"),
                            )
                            val error = dev.auroxion.distros.data.GpuSetup.install(name, gpuPlan, applicationContext)
                            gpuNote = if (error == null)
                                "GPU driver: the container now has the PanVK driver for this phone's GPU."
                            else "GPU driver: not installed ($error)"
                        }
                    }.onFailure { gpuNote = "GPU driver: the check itself failed (${it.message ?: "unknown"})" }
        return gpuNote
    }

    /**
     * Ready for a desktop means two things, and a container that is already up is
     * ready at once: Droidspaces says it is running, and the socket this launch will
     * connect to exists inside it. Waiting on a container that was up the whole time
     * is how a retry reported "waiting for init" and then failed against a healthy
     * container.
     *
     * Returns null when ready, or what is wrong when it is not.
     */
    /**
     * Starts a container without holding the launch open for the whole boot, and
     * waits for Droidspaces' own answer.
     *
     * The start itself is detached: if Android stops this service mid-boot, the
     * container still comes up, and the next launch finds it running instead of
     * failing against a container that was never actually broken. Returns null when
     * it is up, or what to tell him when it is not.
     */
    private suspend fun startAndWait(name: String, binds: List<String> = emptyList()): String? {
        val asked = Ds.startDetached(name, binds)
        if (!asked.ok) return "Droidspaces could not be asked to start $name: ${asked.output.take(300)}"
        var waited = 0
        while (waited < 240) {
            delay(2_000)
            waited += 2
            if (runCatching { Ds.isRunning(name) }.getOrDefault(false)) return null
            if (waited % 20 == 0) {
                Registry.launch(LaunchState(name, LaunchStage.Start, "Starting the container (${waited}s)"))
                notify(buildNotification(name, "Starting the container (${waited}s)", showActions = false))
            }
        }
        val log = runCatching { Ds.startLog(name) }.getOrDefault("")
        return "Droidspaces did not bring $name up within 240 seconds." +
            (if (log.isBlank()) "" else "\n\nIts own output:\n" + log.trim().take(600))
    }

    /**
     * The graphics line, written after the server has been started.
     *
     * The choice's own sentence is resolved before the server exists, so it says
     * "nothing is listening yet" by design. By the time this runs the answer is known,
     * and the line says what is true now instead of repeating what was true when the
     * choice was made.
     */
    /** What the launch resolved to start, and whether it stopped to ask. */
    private data class DesktopPick(
        val plan: DesktopLauncher.Plan,
        val ask: Boolean = false,
        val override: String? = null,
    )

    /**
     * What the desktop stage produced: the note the launch screen shows, and either a
     * reason to stop with a failure or a reason to stop without one (a desktop choice
     * still being asked for). Both empty means the stage ran.
     */
    private data class DesktopOutcome(
        val desktopNote: String,
        val failure: String? = null,
        val stop: Boolean = false,
    )

    /**
     * Which desktop this launch starts: what he typed, else the one he picked last
     * time, else the only one found, else a question. The app starts the desktop
     * itself, so an image's wrapper is never the path.
     */
    private suspend fun resolveDesktop(
        name: String,
        prefs: android.content.SharedPreferences,
        wanted: String?,
        units: List<String>,
    ): DesktopPick {
        val overrideCommand = dev.auroxion.distros.data.SafePrefs.string(prefs, "desktop_cmd_$name")
        val overrideUser = dev.auroxion.distros.data.SafePrefs.string(prefs, "desktop_user_$name") ?: "root"
        val stored = dev.auroxion.distros.data.SafePrefs.string(prefs, "desktop_id_$name")
        // Detection runs whether or not the container ships a zygone-* unit: a unit is
        // not a reason to stop looking for the desktop he picked, and a stale plasma
        // unit was taking the whole desktop stage before this.
        val found = if (overrideCommand == null) {
            runCatching { DesktopLauncher.detect(name) }.getOrDefault(emptyList())
        } else emptyList()
        if (wanted != null) prefs.edit().putString("desktop_id_$name", wanted).apply()
        val picked = when {
            wanted != null -> found.firstOrNull { it.id == wanted }
            stored != null -> found.firstOrNull { it.id == stored }
            found.size == 1 -> found.first()
            else -> null
        }
        if (overrideCommand == null && units.isEmpty() && picked == null && found.size > 1) {
            Journal.record(
                "desktop for '$name': ${found.size} found, waiting for a choice",
                0,
                found.joinToString(", ") { "${it.label} (${it.plan.command})" },
            )
            Registry.launch(
                LaunchState(
                    name,
                    LaunchStage.Desktop,
                    "More than one desktop is installed: pick the one to start",
                    choices = found.map { dev.auroxion.distros.data.DesktopChoice(it.id, it.label) },
                    finished = true,
                )
            )
            return DesktopPick(DesktopLauncher.Plan(null, overrideUser, "waiting for a choice"), ask = true)
        }
        // The desktop that was picked or detected comes first, and a unit only when
        // there is no such desktop. This order was the bug that turned a GNOME launch
        // into a fifteen-second wait on zygone-plasma.service: with any zygone-* unit
        // in the image, the unit branch won, the plan carried no command, and the
        // launch adopted a desktop for a different desktop that nobody asked for.
        val plan = when {
            overrideCommand != null -> DesktopLauncher.Plan(overrideCommand, overrideUser, "your setting")
            picked != null -> picked.plan
            wanted != null || stored != null -> DesktopLauncher.Plan(
                null,
                overrideUser,
                "the desktop picked for this container (" + (wanted ?: stored) + ") is not installed in it",
            )
            units.isNotEmpty() -> DesktopLauncher.Plan(null, overrideUser, "the image's zygone unit")
            else -> DesktopLauncher.Plan(null, overrideUser, "nothing found")
        }
        return DesktopPick(plan, override = overrideCommand)
    }
    /**
     * The VirGL half of a launch, before anything touches the container: start the
     * app's own server and journal whether it listens, and turn Droidspaces' own
     * VirGL key on when this launch needs it. Returns the note for the launch card.
     *
     * The server has to be listening before Droidspaces starts the container: it
     * looks for the socket at setup time. It ships with the app, so this does not
     * depend on Termux at all. When it cannot come up, the launch draws in software
     * instead of handing the compositor a virpipe that has nothing behind it: that
     * is what killed the desktop before it could connect to zygone.
     */
    private suspend fun virglPrelude(
        name: String,
        graphics: dev.auroxion.distros.data.Graphics.Resolution,
        host: dev.auroxion.distros.data.Graphics.Host,
        virglPath: Boolean,
        attachOnly: Boolean,
        noteIn: String,
    ): Pair<String, Boolean> {
        var virglNote = noteIn
        var serverState: dev.auroxion.distros.data.VirglServer.State? = null
        // True unless this launch asked for VirGL and the server could not serve it.
        var usable = true
        if (!attachOnly && virglPath) {
            val server = runCatching {
                dev.auroxion.distros.data.VirglServer.ensureRunning(applicationContext)
            }.getOrNull()
            serverState = server
            if (server?.phase != dev.auroxion.distros.data.VirglServer.Phase.Listening) {
                usable = false
                Journal.record(
                    "VirGL server for '$name' is not listening",
                    1,
                    (server?.line ?: "the start was not attempted") + " · " +
                        server?.log?.take(400).orEmpty(),
                )
                virglNote = "The VirGL server is not listening, so this desktop draws on the CPU: " +
                    (server?.line ?: "the start was not attempted")
            } else {
                Journal.record("VirGL server listening before the container start", 0, server.line)
                virglNote = "The VirGL server is listening: " + server.line
            }
        }
        if (!attachOnly && graphics.needsDroidspacesVirgl && virglPath) {
            // Written before anything starts the container: Droidspaces reads the
            // key at start.
            val error = dev.auroxion.distros.data.Graphics.setVirgl(
                name, true, requireStopped = false,
            )
            val line = if (error == null) {
                "Droidspaces' VirGL was off for this container; the app turned it on and " +
                    "the config reads back enable_virgl=true."
            } else {
                "Droidspaces' VirGL could not be turned on ($error), so this launch draws in software."
            }
            virglNote = (if (virglNote.isBlank()) "" else virglNote + " ") + line
            if (error != null) {
                Journal.record("VirGL needed for '$name' but not enabled", 1, error)
            }
        }
        // The server goes where Droidspaces looks for it on every launch, not only
        // when this launch resolved to VirGL: a stored Software choice must not
        // leave Droidspaces unable to start VirGL at all, and the note has to show
        // the path was really there before the start.
        journalGraphics(name, graphics, host, serverState)
        // On every VirGL launch, not only the ones that start the server: which EGL
        // names resolve and what the linker says about the binary is the fact that
        // named the last failure, and it belongs on the launch that matters.
        if (virglPath) {
            val libs = runCatching {
                dev.auroxion.distros.data.VirglServer.libraryReport(applicationContext)
            }.getOrDefault("")
            Journal.record(
                "VirGL server libraries",
                if (libs.isBlank()) 1 else 0,
                if (libs.isBlank()) "the library report printed nothing" else libs.take(700),
            )
        }
        return virglNote to usable
    }

    /**
     * The environment decisions for one launch, in one place: the debug switch, the
     * virpipe diagnostic, and the renderer a wlroots desktop needs in software mode.
     * Kept out of the launch coroutine because that body is already at the compiler's
     * limit, and because these three belong together.
     */
    private suspend fun planEnvFor(
        name: String,
        start: DesktopLauncher.Plan,
        graphics: dev.auroxion.distros.data.Graphics.Resolution,
        prefs: android.content.SharedPreferences,
        diagVirpipe: Boolean,
        virglPath: Boolean,
    ): DesktopLauncher.Plan {
        var plan = start
            // The diagnostic, when it is on: the software device stays (it is the
            // only EGL device that comes up without a DRM node) and virpipe is
            // forced on top of it. The desktop's own renderer line is what tells us
            // whether mesa accepted that; nothing here assumes it did.
            if (diagVirpipe && plan.wlroots && plan.command != null) {
                plan = plan.copy(
                    env = plan.env +
                        ("GALLIUM_DRIVER" to "virpipe") +
                        ("MESA_LOADER_DRIVER_OVERRIDE" to "virpipe") +
                        ("VTEST_SOCKET_NAME" to dev.auroxion.distros.data.Graphics.VIRGL_GUEST_SOCKET) +
                        ("WLR_RENDERER" to "gles2") +
                        ("WLR_RENDERER_FORCE_SOFTWARE" to "1") +
                        // Software mode sets this, and mesa's EGL reads it as "open
                        // swrast": it would answer llvmpipe whatever driver was asked
                        // for, and the run would prove nothing. Off for this launch,
                        // so the driver override is the only thing steering mesa.
                        ("LIBGL_ALWAYS_SOFTWARE" to "0"),
                )
                Journal.record(
                    "virpipe on the software device for '$name'",
                    0,
                    "diagnostic launch: software EGL device with GALLIUM_DRIVER=virpipe and " +
                        "MESA_LOADER_DRIVER_OVERRIDE=virpipe, over the socket in the container; " +
                        "the desktop's own renderer line says whether mesa steered it",
                )
            }

            // Software mode, and only for a wlroots renderer: wlroots 0.20 refuses
            // a GLES2 renderer without a DRM fd ("no DRM FD available" in
            // render/wlr_renderer.c), and this phone exposes Mali only as /dev/mali0,
            // which is not a DRM device. WLR_RENDERER_FORCE_SOFTWARE is the one path
            // that needs no DRM node: wlroots then picks mesa's software EGL device
            // and makes a GLES2 renderer through it, which is what gets a wlroots
            // desktop on screen here at all. Desktops that are not wlroots do not get
            // these: the variables mean nothing to them.
            if (graphics.resolved == dev.auroxion.distros.data.Graphics.Mode.Software &&
                plan.wlroots && plan.command != null
            ) {
                if (dev.auroxion.distros.data.SafePrefs.bool(prefs, "wlr_debug", false)) {
                    // One launch at a time, off by default: wlroots then prints its
                    // swapchain, commit and present lines, which is the only way to
                    // see what the compositor did with the frames.
                    plan = plan.copy(env = plan.env + ("WLR_DEBUG" to "1"))
                    Journal.record("WLR_DEBUG=1 for '$name'", 0, "the debug switch is on, so this launch's wlroots log is verbose")
                }
                if (plan.needsGles2) {
                    plan = plan.copy(
                        env = plan.env + ("WLR_RENDERER" to "gles2") + ("WLR_RENDERER_FORCE_SOFTWARE" to "1"),
                    )
                    Journal.record(
                        "wlroots software renderer for '$name'",
                        0,
                        "this desktop refuses a non-GLES2 renderer, so WLR_RENDERER=gles2 and " +
                            "WLR_RENDERER_FORCE_SOFTWARE=1 give it one on mesa's software device, with no DRM node",
                    )
                } else {
                    // Left alone on purpose: wlroots chooses pixman, the shm allocator
                    // applies, and the wayland backend's shm swapchain works without a
                    // DRM node and without linux-dmabuf. Forcing gles2 here would take
                    // the udmabuf allocator and dead-end at the swapchain.
                    Journal.record(
                        "wlroots renderer for '$name'",
                        0,
                        "left to choose: it picks pixman, whose shm buffers need no DRM node and no linux-dmabuf",
                    )
                }
            }

            // VirGL mode, for the same reason and only for the same desktop: wlroots
            // 0.20 will not build a GLES2 renderer without a DRM fd, and this phone has
            // no render node, so WLR_RENDERER_FORCE_SOFTWARE is what lets the renderer
            // exist at all (render/wlr_renderer.c: open_preferred_drm_fd answers a -1
            // fd) and mesa's software EGL device is then the one that comes up. This
            // mode's own env already steers that device to virpipe through
            // GALLIUM_DRIVER and MESA_LOADER_DRIVER_OVERRIDE; LIBGL_ALWAYS_SOFTWARE=0
            // is set so mesa cannot answer llvmpipe over the driver override. A wlroots
            // desktop that accepts pixman (phosh, sway, labwc, cage) gets none of this,
            // and neither does any desktop that is not wlroots.
            if (graphics.resolved == dev.auroxion.distros.data.Graphics.Mode.VirGL &&
                plan.wlroots && plan.command != null && plan.needsGles2
            ) {
                plan = plan.copy(
                    env = plan.env +
                        ("WLR_RENDERER" to "gles2") +
                        ("WLR_RENDERER_FORCE_SOFTWARE" to "1") +
                        ("LIBGL_ALWAYS_SOFTWARE" to "0"),
                )
                Journal.record(
                    "wlroots software renderer for '$name'",
                    0,
                    "this desktop refuses a non-GLES2 renderer and VirGL is the mode, so WLR_RENDERER=gles2 " +
                        "and WLR_RENDERER_FORCE_SOFTWARE=1 give it one on mesa's software device with no DRM node, " +
                        "while GALLIUM_DRIVER=virpipe keeps that device on the socket and LIBGL_ALWAYS_SOFTWARE=0 " +
                        "stops mesa answering llvmpipe instead",
                )
            }

            // A wlroots desktop on this phone draws through a driver that cannot hand
            // out dma-bufs: with virpipe there is no native handle, and the software
            // EGL device has no import path either. Either way the GLES2 renderer is
            // refused for want of EGL_EXT_image_dma_buf_import, so the library this app
            // carries is put in front of the container's own and told to render through
            // shared memory. Both lines are set here, on the desktop's own environment,
            // and nowhere else: a desktop that is not wlroots never sees them, and a
            // container with no wlroots of its own gets them from the side directory.
            if (plan.wlroots && plan.command != null) {
                plan = plan.copy(
                    env = plan.env +
                        // Appended, not replaced: an image that sets its own search path
                        // keeps it, and the trailing-colon form is avoided because an
                        // empty field in LD_LIBRARY_PATH means the current directory.
                        ("LD_LIBRARY_PATH" to
                            WlrootsLib.DIR + "\${LD_LIBRARY_PATH:+:\$LD_LIBRARY_PATH}") +
                        ("WLR_RENDERER_SHM" to "1") +
                        // One line per session from the renderer itself: the first, middle
                        // and last pixel of the first frame it copies, with the buffer's
                        // format and stride. That is what says whether the frame is in
                        // the buffer at all.
                        ("WLR_RENDERER_SHM_DEBUG" to "1"),
                )
                Journal.record(
                    "wlroots shared-memory output for '$name'",
                    0,
                    "this desktop cannot get EGL_EXT_image_dma_buf_import on this phone, so " +
                        "WLR_RENDERER_SHM=1 and ${WlrootsLib.DIR} ahead of the container's own wlroots",
                )
            }
        return plan
    }

    /**
     * Which renderer actually came up, from the desktop's own log. This is the one
     * fact that decides whether virpipe rode wlroots' software EGL device (GPU over
     * the socket, no DRM node) or mesa fell back to llvmpipe (CPU).
     */
    /**
     * Whether the desktop's own user can connect to the VirGL socket, asked by
     * connecting as that user rather than by reading the socket's mode. Connecting to
     * a unix socket needs write permission on the socket file itself, which a
     * directory at 0777 does not give; a client that cannot connect fails much later,
     * inside mesa, with an error that never names the permission.
     */
    private suspend fun virglConnectNote(name: String, user: String, noteIn: String): String {
        val note = runCatching { virglConnectAs(name, user) }.getOrNull()?.note.orEmpty()
        if (note.isBlank()) return noteIn
        return (if (noteIn.isBlank()) "" else noteIn + " ") + note
    }

    /** What the container's own client said: ok, refused, or not asked (null). */
    private data class ConnectAnswer(val ok: Boolean?, val note: String)

    private suspend fun virglConnectAs(name: String, user: String): ConnectAnswer =
        connectAs(name, user, dev.auroxion.distros.data.Graphics.VIRGL_GUEST_SOCKET, "the VirGL socket")

    private suspend fun connectAs(name: String, user: String, guest: String, what: String): ConnectAnswer {
        val shared = dev.auroxion.distros.data.VirglServer.SHARED_HOST_DIR
        val staged = runCatching {
            val f = java.io.File(cacheDir, "distros-connect")
            assets.open("distros-connect").use { input -> f.outputStream().use { input.copyTo(it) } }
            f.setReadable(true, false)
            f.setExecutable(true, false)
            f.absolutePath
        }.getOrNull()
        if (staged == null) {
            Journal.record(
                "connect as '$user' to $what for '$name'",
                1,
                "the connect helper could not be written, so nothing was asked",
            )
            return ConnectAnswer(null, "The connect test did not run: its helper could not be written.")
        }
        // Beside the socket the app already binds into the container, so nothing has
        // to be pushed through a command line.
        Shell.su("cp '$staged' '$shared/distros-connect' && chmod 0755 '$shared/distros-connect'", 15_000)
        val guestDir = dev.auroxion.distros.data.VirglServer.SHARED_GUEST_DIR
        val asUser = if (user.isBlank() || user == "root") "" else "su $user -s /bin/sh -c "
        fun asUserCmd(inner: String): String =
            if (asUser.isBlank()) inner else asUser + "\"" + inner + "\""
        // The copy reads from the guest path of the directory the app binds in: the host
        // path does not exist inside the container. The mode is set for everyone, not
        // 700: 700 leaves the file executable by root alone, which is what made the
        // first version fail with "Permission denied" as the desktop's user. Both are
        // read back before the socket is asked anything.
        val out = Shell.su(
            "${Ds.BIN} --name='$name' run 'cp $guestDir/distros-connect /tmp/.distros-connect; " +
                "chmod 0755 /tmp/.distros-connect; " +
                "ls -l /tmp/.distros-connect 2>&1 | head -n 1; " +
                "echo __X__\$(" + asUserCmd("test -x /tmp/.distros-connect && echo yes || echo no") + "); " +
                asUserCmd("/tmp/.distros-connect $guest") + " 2>&1; " +
                "echo __MODE__\$(ls -l $guest 2>&1 | head -n 1)'",
            25_000,
        ).output
        val executable = out.contains("__X__yes")
        val answer = out.lines().firstOrNull {
            it.startsWith("connect ok") || it.startsWith("connect refused")
        }?.trim().orEmpty()
        val mode = out.lines().firstOrNull { it.startsWith("__MODE__") }
            ?.removePrefix("__MODE__")?.trim().orEmpty()
        val refusedByUser = !executable || answer.isEmpty()
        Journal.record(
            "connect as '$user' to $what for '$name'",
            if (answer.startsWith("connect ok")) 0 else 1,
            when {
                !executable ->
                    "the helper is in the container but not executable by $user, so the connect was not attempted · " +
                        out.take(400)
                answer.isEmpty() -> "the test printed no answer · " + out.take(400)
                else -> answer + (if (mode.isBlank()) "" else " · $guest is $mode") +
                    (if (answer.startsWith("connect ok")) "" else
                        " · the desktop's own client fails here, before any protocol talk")
            },
        )
        // EACCES is the one errno that needs a second answer: a mode that allows it and
        // a connect that is still refused means the label, not the permission bits, and
        // the kernel's own record is the only thing worth reporting then.
        if (answer.contains("errno=13")) {
            val avc = runCatching { Shell.su("dmesg 2>/dev/null | grep -i avc | tail -n 5", 15_000) }
                .getOrNull()?.output?.trim().orEmpty()
            Journal.record(
                "avc after a refused connect for '$name'",
                if (avc.isBlank()) 1 else 0,
                if (avc.isBlank()) "a connect as $user was refused with EACCES and dmesg has no avc line"
                else avc.take(700),
            )
        }
        // The server's own words, read after a client has been and gone. This runs
        // whether or not the client got an answer: a connect alone makes the server
        // accept and initialise its renderer, and its stderr is unbuffered, so
        // anything it said about that is in the file while the process still runs.
        val log = runCatching { dev.auroxion.distros.data.VirglServer.logTail() }.getOrDefault("")
        val alive = runCatching { dev.auroxion.distros.data.VirglServer.state(applicationContext) }
            .getOrNull()?.phase?.name.orEmpty()
        Journal.record(
            "VirGL server after a client for '$name'",
            if (log.isBlank()) 1 else 0,
            (if (log.isBlank()) "it printed nothing" else log.take(700)) +
                " · server state " + alive.ifBlank { "unknown" },
        )
        val note = when {
            refusedByUser -> "The connect test as $user did not run: the helper was not executable there."
            answer.startsWith("connect ok") -> "The socket answered a connect as $user."
            else -> "The socket refused a connect as $user ($answer), so this desktop cannot reach $what."
        }
        return ConnectAnswer(
            ok = when {
                refusedByUser -> null
                answer.startsWith("connect ok") -> true
                else -> false
            },
            note = note,
        )
    }

    private suspend fun journalRenderer(name: String) {
        val log = runCatching { DesktopLauncher.logTail(name, 60) }.getOrDefault("")
        if (log.isBlank()) return
        val hits = log.lines().filter { line ->
            val l = line.lowercase()
            l.contains("virgl") || l.contains("virpipe") || l.contains("llvmpipe") ||
                l.contains("swrast") || l.contains("renderer") || l.contains("egl")
        }.take(6)
        // What the session's own GL client reported, when it was asked. "Most likely
        // llvmpipe" is a guess, and the card is not the place for one: either a client
        // named the renderer or nothing did.
        val measured = DesktopLauncher.lastRendererSaid[name]
        val said = when {
            !measured.isNullOrBlank() -> "a GL client in that session reads: " + measured
            hits.isNotEmpty() -> "the desktop's own log, on renderers: " + hits.joinToString("\n").take(600)
            else -> "nothing in this session named a renderer, so which driver answered is not established"
        }
        if (hits.isEmpty() && measured.isNullOrBlank()) return
        Journal.record("renderer for '$name'", 0, said)
    }

    private suspend fun journalGraphics(
        name: String,
        graphics: dev.auroxion.distros.data.Graphics.Resolution,
        host: dev.auroxion.distros.data.Graphics.Host,
        server: dev.auroxion.distros.data.VirglServer.State?,
    ) {
        val whyNow = if (server?.phase == dev.auroxion.distros.data.VirglServer.Phase.Listening)
            "VirGL is on and the app's own server is listening at " +
                dev.auroxion.distros.data.VirglServer.SOCKET + " (pid " + server.pid.ifBlank { "unknown" } + ")"
        else graphics.why
        Journal.record(
            // What was asked for, and the environment that answer carries. It does not
            // say what the launch draws with: the container is not up yet, so its
            // render node and its VirGL socket are not known. That one line is
            // written after they have been read ("renderer for '<name>': using ..."),
            // so the two can never disagree about the same launch.
            "graphics for '$name': asked ${graphics.asked.label}, resolved to ${graphics.resolved.label}",
            if (graphics.fellBack) 1 else 0,
            whyNow + " · phone: " + host.summary +
                " · socket: " + dev.auroxion.distros.data.VirglServer.SOCKET +
                if (graphics.env.isEmpty()) "" else " · " + graphics.env.joinToString(" ") { "${it.first}=${it.second}" },
        )
    }

    /**
     * The binds this container needs and does not have yet: zygone's folder, always,
     * and the app's own VirGL directory when this launch resolved to VirGL. Passed on
     * the start, which is the one moment a bind can be added; Droidspaces keeps them
     * in the container's settings afterwards.
     */
    private suspend fun bindsFor(name: String, virgl: Boolean): List<String> {
        val binds = mutableListOf<String>()
        // Nodes Droidspaces did not mirror. Its own mirroring covers what its list
        // names; a driver that registers card1 as well is left out, and Mesa's
        // software path on a vgem node needs the primary node too. Only nodes the
        // container does not already have are bound, so this cannot collide with a
        // node Droidspaces did mirror.
        runCatching {
            if (Ds.isRunning(name)) {
                val host = Shell.su("ls /dev/dri 2>/dev/null").output.lines().map { it.trim() }.filter { it.isNotEmpty() }
                val guest = Shell.su("${Ds.BIN} --name='$name' run 'ls /dev/dri 2>/dev/null'", 20_000)
                    .output.lines().map { it.trim() }.toSet()
                val missing = host.filter { it !in guest }
                if (missing.isNotEmpty()) {
                    Journal.record(
                        "DRM nodes for '$name'",
                        1,
                        "the container is missing " + missing.joinToString(", ") + "; binding them for the next start",
                    )
                    missing.forEach { binds += "/dev/dri/$it:/dev/dri/$it" }
                }
            }
        }
        if (!runCatching { Ds.hasZygoneBind(name) }.getOrDefault(true)) binds += "${Zy.GUEST}:/run/zygone"
        if (virgl && !runCatching { Ds.hasBind(name, dev.auroxion.distros.data.VirglServer.SHARED_GUEST_DIR) }.getOrDefault(true)) {
            binds += dev.auroxion.distros.data.VirglServer.SHARED_BIND
        }
        return binds
    }

    /**
     * Makes sure the VirGL directory is bound into the container before the desktop
     * needs it. The target has to exist in the container's own filesystem first, and
     * the only moment the app can create it is while the container is up, so on the
     * first VirGL launch a container that is not yet bound is started, the directory
     * is created, and it is restarted once with the bind. After that the bind is in
     * its settings and this does nothing.
     */
    private suspend fun ensureVirglBind(name: String): String? {
        val guestDir = dev.auroxion.distros.data.VirglServer.SHARED_GUEST_DIR
        val already = runCatching { Ds.hasBind(name, guestDir) }.getOrDefault(false)
        if (already) {
            Journal.record(
                "VirGL directory for '$name'",
                0,
                "already in the container's settings ($guestDir); nothing restarted",
            )
            return null
        }
        if (!runCatching { Ds.isRunning(name) }.getOrDefault(false)) {
            val why = startAndWait(name, binds = emptyList())
            if (why != null) return why
        }
        val made = Shell.su("${Ds.BIN} --name='$name' run 'mkdir -p $guestDir && test -d $guestDir && echo yes || echo no'", 30_000)
            .output.contains("yes")
        if (!made) {
            val line = "the target directory $guestDir could not be created in the container, so the VirGL socket cannot be bound in"
            Journal.record("VirGL directory for '$name'", 1, line)
            return null
        }
        Journal.record(
            "VirGL directory for '$name'",
            0,
            "the container's settings had no $guestDir, so it is restarted once with ${dev.auroxion.distros.data.VirglServer.SHARED_BIND}",
        )
        Ds.stop(name)
        return startAndWait(name, binds = listOf(dev.auroxion.distros.data.VirglServer.SHARED_BIND) + bindsFor(name, virgl = false))
    }

    private suspend fun awaitDesktopReady(name: String, virgl: Boolean = false): String? {
        var waited = 0
        while (waited < 60) {
            if (!runCatching { Ds.isRunning(name) }.getOrDefault(false)) {
                return "the container did not stay up, so no desktop could start in it"
            }
            if (runCatching { Ds.guestSocket(name) }.getOrDefault(false)) {
                // With the container up, one line of evidence about the VirGL socket:
                // what the host has, what the container can see at the path Droidspaces
                // looks at, and what it can see at the path a client uses.
                if (virgl) {
                    runCatching { dev.auroxion.distros.data.VirglServer.bridgeInto(name) }
                    runCatching { dev.auroxion.distros.data.VirglServer.glProbe(name) }
                }
                return null
            }
            delay(1_000)
            waited++
        }
        val up = runCatching { Ds.isRunning(name) }.getOrDefault(false)
        return if (up) {
            "the container is running, but zygone's socket never appeared at /run/zygone/wayland-0 inside it " +
                "within 60 seconds, so a compositor would have nothing to connect to"
        } else {
            "the container did not stay up, so no desktop could start in it"
        }
    }

    private fun notesFor(log: String): String {
        val notes = mutableListOf<String>()
        if (log.contains("VirGL: socket not found", ignoreCase = true)) {
            notes += "VirGL is on in this container but its socket was missing, so the desktop is drawn without the GPU."
        }
        if (log.contains("PulseAudio: socket not found", ignoreCase = true)) {
            notes += "PulseAudio is on in this container but its socket was missing, so the desktop has no sound."
        }
        return if (notes.isEmpty()) "" else "\n\n" + notes.joinToString("\n")
    }

    /**
     * A container that Droidspaces starts and then loses is the thing to catch
     * first: every command after it would fail for that reason alone, and say
     * nothing about the desktop. Twelve seconds is enough for a veth, a NAT rule
     * and an init to fail, and short enough to say so while he is still looking.
     */
    private suspend fun stayedUp(name: String): String? {
        var seconds = 0
        while (seconds < 12) {
            delay(1_000)
            seconds++
            if (!Ds.isRunning(name)) {
                return "$name was started, and was gone ${seconds}s later. Nothing inside it was tried.\n\n" +
                    "Droidspaces' own log:\n" + Ds.logTail(name, 20)
            }
        }
        return null
    }

    /**
     * The sentence, from the rule in ShowNotice and the one fact it does not have:
     * whether the container runs, which is Droidspaces' answer and never a guess.
     */
    private suspend fun noDesktopLine(name: String, why: ShowNotice.Why): String {
        val running = name.isNotBlank() && runCatching { Ds.isRunning(name) }.getOrDefault(false)
        return ShowNotice.noDesktop(name, running, why)
    }

    private suspend fun failed(name: String, reason: String) = failed(name, LaunchStage.Preflight, reason)

    /**
     * Droidspaces' start and restart run a requirements check first, and say only
     * "Missing N required feature(s)". Its own check names them, so a start that
     * dies there is reported with the names rather than the count.
     */
    private suspend fun startFailure(name: String, output: String): String {
        val base = "Droidspaces could not start $name: ${output.take(300)}"
        if (!output.contains("required feature")) return base
        val check = runCatching { Ds.check() }.getOrNull() ?: return base
        val named = check.missing.joinToString(", ") { it.replace('_', ' ') }
        return base + "\n\nDroidspaces' own check names these as missing: " +
            (named.ifBlank { "it did not say which" }) + "."
    }

    private suspend fun failed(name: String, stage: LaunchStage, reason: String) {
        val log = runCatching { Ds.logTail(name, 12) }.getOrDefault("")
        val stillRunning = runCatching { Ds.isRunning(name) }.getOrDefault(false)
        val text = if (stillRunning) "$reason\n\nThe container is still running." else reason
        // The full evidence lives in the journal; the panel gets the short form.
        Journal.record("launch failed for '$name' at ${stage.label}", 1, text.take(4000))
        Registry.launch(
            LaunchState(name, stage, "Stopped", failure = FailurePanel.short(text), finished = true, logTail = log)
        )
        notify(buildNotification(name, FailurePanel.short(reason), showActions = true))
    }

    /**
     * Plasma Mobile, in the order that survives failure: packages first, then
     * KDE's own files, and the screen last.
     *
     * Every step is the container's own answer: its package manager says what is
     * installed and what its repository carries, and a name it does not package is
     * named here rather than failing the run. Nothing is assumed from a distro name
     * or a version.
     */
    private suspend fun installPlasma(name: String) {
        val started = System.currentTimeMillis()
        fun state(stage: String, family: String = "", detail: String = "", running: Boolean = true, failure: String? = null, finished: Boolean = false) =
            Registry.DeskInstall(
                name = name, stage = stage, command = "", family = family, detail = detail,
                running = running, finished = finished, failure = failure,
                elapsedSec = ((System.currentTimeMillis() - started) / 1000).toInt(),
            )
        try {
            Registry.deskInstall(state("Reading the container's own /etc/os-release"))
            notify(buildNotification(name, "Setting up desktop Plasma", showActions = false))
            val ticker = scope.launch {
                while (true) {
                    delay(1_000)
                    val now = Registry.deskInstalls.value[name] ?: return@launch
                    if (!now.running) return@launch
                    Registry.deskInstall(now.copy(elapsedSec = ((System.currentTimeMillis() - started) / 1000).toInt()))
                }
            }
            val report = PlasmaRecipe.setUp(name)
            if (!report.ok) {
                ticker.cancel()
                Registry.deskInstall(state("Desktop Plasma could not be set up", family = report.family,
                    detail = report.log.joinToString("\n"), running = false, finished = true,
                    failure = PlasmaRecipe.describe(report)))
                notify(buildNotification(name, "Desktop Plasma setup did not finish", showActions = true))
                return
            }
            Registry.deskInstall(state("Starting desktop Plasma", family = report.family, detail = report.log.joinToString("\n")))
            val session = PlasmaRecipe.startSession(name)
            ticker.cancel()
            Journal.record("desktop Plasma in '$name'", 0, report.log.joinToString("; ") + " | " + session)
            val started_ok = session.contains("is up:")
            Registry.deskInstall(
                state(
                    if (started_ok) "Desktop Plasma is ready" else "Desktop Plasma is installed, the session did not come up",
                    family = report.family,
                    detail = (report.log + session).joinToString("\n"),
                    running = false, finished = true,
                    failure = if (started_ok) null else session,
                )
            )
            notify(buildNotification(name, if (started_ok) "Desktop Plasma is ready in $name" else "Desktop Plasma is installed, the session did not come up", showActions = true))
        } catch (t: Throwable) {
            Registry.deskInstall(state("Desktop Plasma setup stopped", running = false, finished = true,
                failure = "The setup stopped: ${Reasons.describe(t)}"))
        }
    }

    private suspend fun installKde(name: String) {
        val started = System.currentTimeMillis()
        fun state(stage: String, command: String = "", family: String = "", detail: String = "", running: Boolean = true, failure: String? = null, finished: Boolean = false) =
            Registry.DeskInstall(
                name = name, stage = stage, command = command, family = family, detail = detail,
                running = running, finished = finished, failure = failure,
                elapsedSec = ((System.currentTimeMillis() - started) / 1000).toInt(),
            )
        try {
            Registry.deskInstall(state("Reading the container's own /etc/os-release"))
            notify(buildNotification(name, "Setting up Plasma Mobile", showActions = false))
            val ticker = scope.launch {
                while (true) {
                    delay(1_000)
                    val now = Registry.deskInstalls.value[name] ?: return@launch
                    if (!now.running) return@launch
                    Registry.deskInstall(now.copy(elapsedSec = ((System.currentTimeMillis() - started) / 1000).toInt()))
                }
            }
            val report = KdeRecipe.setUp(name)
            ticker.cancel()

            if (!report.ok) {
                Registry.deskInstall(
                    state(
                        "Plasma Mobile could not be set up",
                        family = report.family,
                        detail = report.log.joinToString("\n"),
                        running = false, finished = true,
                        failure = KdeRecipe.describe(report),
                    )
                )
                notify(buildNotification(name, "Plasma Mobile setup did not finish", showActions = true))
                return
            }

            // The screen, last: the install above is already good, and this step is
            // the only one that can cost Android's UI for a moment.
            Registry.deskInstall(state("Putting the container on the screen", family = report.family, detail = report.log.joinToString("\n")))
            val screen = KdeRecipe.arrangeScreen(name)
            Registry.deskInstall(
                state(
                    if (screen.socket) "Plasma Mobile is set up" else "Plasma Mobile is set up, the screen is not arranged",
                    family = report.family,
                    detail = (report.log + screen.note).joinToString("\n"),
                    running = false, finished = true,
                    failure = if (screen.socket) null else screen.note,
                )
            )
            Journal.record("Plasma Mobile setup in '$name'", 0, report.log.joinToString("; "))
            notify(buildNotification(name, "Plasma Mobile is ready in $name", showActions = true))
        } catch (t: Throwable) {
            Registry.deskInstall(
                state(
                    "Plasma Mobile setup stopped",
                    running = false, finished = true,
                    failure = "The setup stopped: ${Reasons.describe(t)}",
                )
            )
        }
    }

    /**
     * Installing a graphical environment, as its own path.
     *
     * Every step that can refuse does, before anything is changed: an unknown
     * family is said so with no package name invented, and a container with no
     * network is told before the package manager is asked to fail halfway. The
     * command is in the state the whole time, so what is shown is what runs.
     */
    private suspend fun installDesktop(name: String, desktop: String = DesktopInstall.PHOSH) {
        val started = System.currentTimeMillis()
        fun state(stage: String, command: String = "", family: String = "", detail: String = "", running: Boolean = true, failure: String? = null, finished: Boolean = false) =
            Registry.DeskInstall(
                name = name, stage = stage, command = command, family = family, detail = detail,
                running = running, finished = finished, failure = failure,
                elapsedSec = ((System.currentTimeMillis() - started) / 1000).toInt(),
            )

        try {
            Registry.deskInstall(state("Reading the container's own /etc/os-release"))
            val reading = runCatching { DesktopInstall.read(name) }.getOrElse { failure ->
                Registry.deskInstall(state("It could not be read", running = false, finished = true,
                    failure = "The container did not answer with /etc/os-release: ${Reasons.describe(failure)}"))
                return
            }
            val plan = DesktopInstall.plan(reading, desktop)
            if (plan == null) {
                val said = buildString {
                    append("This container says ID=${reading.id.ifBlank { "(nothing)" }}")
                    if (reading.idLike.isNotBlank()) append(" and ID_LIKE=${reading.idLike}")
                    if (reading.pretty.isNotBlank()) append(", \"${reading.pretty}\"")
                    append(".\n\nThis app has a package set for Alpine, Debian, Arch and Fedora only, so it will not ")
                    append("invent a package name for this one. Nothing was installed and nothing was changed.")
                }
                Registry.deskInstall(state("No package set for this family", running = false, finished = true, failure = said))
                return
            }

            Registry.deskInstall(state("Checking the container can reach the network", command = plan.command, family = plan.family))
            val unreachable = runCatching { DesktopInstall.network(name, plan.mirrorHost) }.getOrNull()
            if (unreachable != null) {
                val why = buildString {
                    append("No network in $name: $unreachable.\n\n")
                    append("Installing ${plan.packages.joinToString(" ")} needs it, so nothing was installed. ")
                    append("A container in the host's own network namespace has no internet of its own, which ")
                    append("Droidspaces' log says when it refuses to wire NAT into it.")
                }
                Registry.deskInstall(state("No network", command = plan.command, family = plan.family, running = false, finished = true, failure = why))
                return
            }

            Registry.deskInstall(state("Installing ${plan.packages.joinToString(" ")} with ${plan.manager}", command = plan.command, family = plan.family))
            notify(buildNotification(name, "Installing a desktop with ${plan.manager}", showActions = false))

            // The ticker is what the screen shows: the package manager itself says
            // nothing until it is done.
            val ticker = scope.launch {
                while (true) {
                    delay(1_000)
                    val now = Registry.deskInstalls.value[name] ?: return@launch
                    if (!now.running) return@launch
                    Registry.deskInstall(now.copy(elapsedSec = ((System.currentTimeMillis() - started) / 1000).toInt()))
                }
            }
            val result = runCatching { DesktopInstall.install(name, plan.command) }
            ticker.cancel()
            // Sound before the desktop is started: the same check the KDE recipes
            // make, so a silent session is said out loud here too.
            val audioNote = runCatching { AudioSetup.apply(name) }.getOrNull()?.note().orEmpty()

            val output = result.getOrNull()?.output.orEmpty()
            Journal.record("install a desktop in '$name': ${plan.command}", result.getOrNull()?.code ?: -1, output.take(4000))

            if (result.isFailure || result.getOrNull()?.ok != true) {
                val why = buildString {
                    append("${plan.manager} did not finish the install.\n\n")
                    append("The command was:\n${plan.command}\n\n")
                    append("Its own words, last lines:\n")
                    append(output.lines().takeLast(20).joinToString("\n").ifBlank { "(it printed nothing)" })
                    append("\n\nThe container may now hold part of an install; running this again continues it.")
                }
                Registry.deskInstall(state("The install did not finish", command = plan.command, family = plan.family, running = false, finished = true, failure = why))
                notify(buildNotification(name, "The desktop install did not finish", showActions = true))
                return
            }

            // The account comes with the install, not with the first launch: GNOME and
            // phosh cannot run as root (logind answers NoSuchUser for uid 0), so a
            // container that has just been given a desktop is given a user to run it
            // as, in the same step.
            val account = if (desktop == DesktopInstall.GNOME || desktop == DesktopInstall.PHOSH) {
                runCatching { DesktopLauncher.ensureDesktopUser(name) }.getOrNull()
            } else null

            // Installed. The probe again, because a package that landed is not the
            // same thing as a session this app can start.
            Registry.deskInstall(state("Installed. Looking for the desktop again", command = plan.command, family = plan.family, detail = (output.lines().takeLast(4) + audioNote).joinToString("\n")))
            val found = runCatching { DesktopLauncher.discover(name) }.getOrNull()
            if (found == null || found.command == null) {
                Registry.deskInstall(state("Installed, but no desktop was found", command = plan.command, family = plan.family, running = false, finished = true,
                    failure = "The packages installed, but the probe still finds no session it can start in $name. " +
                        "It looked for " + DesktopLauncher.LOOKED_FOR.joinToString(", ") + "."))
                return
            }
            Registry.deskInstall(state("Installed. Starting ${found.label.ifBlank { found.command }}", command = plan.command, family = plan.family, running = false, finished = true,
                detail = "The probe now finds ${found.command} (${found.foundBy}), so the launch continues into it." +
                    (if (account != null) " The desktop will run as $account: a Wayland session needs a real account, and logind has no session for root." else "")))
            notify(buildNotification(name, "The desktop is installed; starting it", showActions = false))
            // Continue into the desktop: the same launch path, which starts the
            // session the probe just found.
            startService(
                Intent(this@LaunchService, LaunchService::class.java)
                    .setAction(ACTION_START)
                    .putExtra(EXTRA_NAME, name)
                    .putExtra(EXTRA_REPLACE_DESKTOP, dev.auroxion.distros.data.SafePrefs.bool(getSharedPreferences("distros", 0), "replace_desktop", false))
                    .putExtra(EXTRA_ORIGIN, "after installing a desktop in $name")
            )
        } catch (c: kotlinx.coroutines.CancellationException) {
            Registry.deskInstall(state("Stopped", running = false, finished = true, failure = "The install was stopped. What it had installed so far stays in the container."))
            throw c
        }
    }

    private fun notify(notification: Notification) {
        runCatching { NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification) }
    }

    /**
     * What Android thinks of this process right now, in one line.
     *
     * This exists because a launch ended with "the launch service was destroyed"
     * and the log had nothing to say about why: not whether the process still
     * counted as a foreground service, not whether the screen was on, not whether
     * the phone was in Doze or in battery saver. Every one of those is readable, so
     * it is read and written down instead of guessed at afterwards.
     */
    private fun stateLine(): String {
        val info = android.app.ActivityManager.RunningAppProcessInfo()
        runCatching { android.app.ActivityManager.getMyMemoryState(info) }
        val pm = runCatching { getSystemService(android.os.PowerManager::class.java) }.getOrNull()
        val screen = if (pm?.isInteractive == true) "on" else "off"
        return "importance " + importanceName(info.importance) +
            " (last trim level " + trimName(info.lastTrimLevel) + ")" +
            " · screen " + screen +
            " · doze " + (if (pm?.isDeviceIdleMode == true) "yes" else "no") +
            " · power save " + (if (pm?.isPowerSaveMode == true) "yes" else "no")
    }

    private fun importanceName(importance: Int): String = when (importance) {
        android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "foreground"
        android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> "foreground service"
        android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> "visible"
        android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE -> "perceptible"
        android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_TOP_SLEEPING -> "top sleeping"
        android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED -> "cached (no longer treated as a foreground service)"
        android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_EMPTY -> "empty"
        else -> "importance $importance"
    }

    private fun trimName(level: Int): String = when (level) {
        android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> "complete"
        android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE -> "moderate"
        android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> "background"
        android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> "ui hidden"
        android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> "running critical"
        android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> "running low"
        android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> "running moderate"
        else -> "$level"
    }

    /**
     * Holds the CPU awake for the length of a launch.
     *
     * The launch waits on a container over minutes, and a phone whose screen goes
     * off suspends the processor. A wait that is suspended is not a wait that
     * finished, and the app cannot tell the two apart afterwards. Bounded to half an
     * hour, and released in the launch's own finally.
     */
    private fun holdWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = runCatching { getSystemService(android.os.PowerManager::class.java) }.getOrNull() ?: return
        wakeLock = runCatching {
            pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "distros:launch").apply {
                setReferenceCounted(false)
                acquire(30 * 60 * 1000L)
            }
        }.getOrNull()
        Journal.record(
            "the launch service holds the CPU awake",
            0,
            "a partial wake lock for up to 30 minutes, so a launch waiting on the container is not suspended with the screen: " +
                stateLine(),
        )
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    /**
     * Writes down what Android thinks of this process while a launch runs, and only
     * when that changes: one line per change, so the log stays readable and the
     * moment the service stopped counting as a foreground service is still in it.
     */
    private fun watchProcessState(name: String) {
        stateWatch?.cancel()
        stateWatch = scope.launch {
            var last = ""
            while (true) {
                val now = stateLine()
                if (now != last) {
                    Journal.record("the launch service for '$name'", 0, now)
                    last = now
                }
                delay(10_000)
            }
        }
    }

    /**
     * A launch that is no longer watched must not draw conclusions.
     *
     * Returns true when the service has been destroyed under this launch, after
     * writing the one line that says so. The caller stops there: whatever it was
     * about to ask needs a container that answers, and a container whose checks
     * came back empty after the service died is not a container with a missing
     * package or a wrong account.
     */
    private suspend fun unwatched(name: String, what: String): Boolean {
        if (!destroyed) return false
        Journal.record(
            "$what in '$name': unknown",
            0,
            "the launch service was destroyed while this launch was running, so this was not asked and nothing is " +
                "concluded from it. The container's own state is unknown here, not broken.",
        )
        return true
    }

    private fun buildNotification(name: String, line: String, showActions: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val show = PendingIntent.getService(
            this,
            1,
            Intent(this, LaunchService::class.java).setAction(ACTION_SHOW),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopContainer = PendingIntent.getService(
            this,
            3,
            Intent(this, LaunchService::class.java).setAction(ACTION_STOP_CONTAINER).putExtra(EXTRA_NAME, name),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, DistrosApp.CHANNEL_LAUNCH)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            // The name the app shows for that distro, which is the container's own
            // name unless it was edited.
            .setContentTitle(DistroLook.displayName(name))
            .setContentText(line)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(!showActions)
            .apply {
                if (showActions) {
                    addAction(0, "Show desktop", show)
                    addAction(0, "Stop container", stopContainer)
                }
            }
            .build()
    }

    /**
     * A launch whose service is destroyed before it finishes is a launch that did not
     * land, and it must not be left looking like progress. Android can stop this
     * service (memory, a swipe, a crash in another process) while the registry still
     * holds the last stage, which is exactly how a screen ends up saying "Starting..."
     * for a container Droidspaces never brought up.
     */
    /**
     * Android takes the app out of recents. It is one of the ways a launch has lost
     * its service with nothing else to show for it, so it is written down rather
     * than left to be guessed at later. The service itself keeps running.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        Journal.record(
            "the app's task was removed from recents",
            0,
            "the launch service keeps running · " + stateLine(),
        )
        super.onTaskRemoved(rootIntent)
    }

    override fun onTrimMemory(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            Journal.record("Android trimmed this app's memory", 0, trimName(level) + " · " + stateLine())
        }
        super.onTrimMemory(level)
    }

    override fun onLowMemory() {
        Journal.record("Android reported low memory", 0, stateLine())
        super.onLowMemory()
    }

    override fun onDestroy() {
        // From here on, every check this launch would run is reported as unknown
        // rather than as a missing dependency or a wrong account. Set first, before
        // anything below can take time.
        destroyed = true
        Journal.record(
            "the launch service was destroyed",
            0,
            (if (stoppedByUs) "after the launch finished (this service stopped itself)"
            else "by the system or another component, not by this launch") +
                " · " + stateLine() +
                " · a launch is still running in this process: " + (job?.isActive == true),
        )
        // Android ending this service is not the desktop failing. The compositor is
        // started detached and keeps running - his dump has the service destroyed one
        // second after gnome-shell started, and the shell then running for minutes - so
        // a launch that had already started its compositor is recorded as started and
        // no longer watched, not as a failure.
        val running = Registry.launches.value.filterValues { !it.finished && it.failure == null }
        running.forEach { (name, state) ->
            if (state.stage == LaunchStage.Desktop && startedDesktopFor.contains(name)) {
                Registry.launch(
                    state.copy(
                        stage = LaunchStage.Show,
                        detail = "The desktop is running in the container. The app stopped watching when Android " +
                            "ended the launch service, which does not stop it: the compositor was started detached.",
                        failure = null,
                        finished = true,
                        completed = state.completed + LaunchStage.Desktop,
                        note = listOf(
                            state.note,
                            "Android ended the launch service after the compositor was started; the desktop keeps " +
                                "running because it was started detached.",
                        ).filter { it.isNotBlank() }.joinToString("\n\n"),
                    ),
                )
                Journal.record(
                    "launch for '$name': the service was destroyed after the desktop started",
                    0,
                    "recorded as started, not failed: the compositor runs detached",
                )
                return@forEach
            }
            Journal.record(
                "launch for '$name' was stopped before it finished",
                1,
                "the launch service was destroyed at stage ${state.stage.label}: ${state.detail}" +
                    (if (job?.isActive == true)
                        ". The launch itself is still running in this process and will write its own result; nothing " +
                            "it asks after this point is reported as a missing dependency or a wrong account"
                    else ". Nothing is running it any more."),
            )
            Registry.fail(
                name,
                "The launch was stopped before it finished (the service was destroyed at " +
                    "${state.stage.label}). Whatever it had started may still be running: open the container's screen to see its state before starting again.",
            )
        }
        // A launch in flight is not abandoned because Android ended the service. He
        // asked for a desktop, the container's own start is already detached, and the
        // job is the only thing that can still start it - so it runs to the end and
        // writes its own result. Only an idle service is torn down here.
        if (job?.isActive != true) {
            stateWatch?.cancel()
            stateWatch = null
            releaseWakeLock()
            scope.cancel()
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "dev.auroxion.distros.LAUNCH"

        /** Return to the desktop: `zygone show` when a daemon is there, a launch only when none is. */
        /** How long an active unit gets to take zygone's socket before it counts as failed. */
        private const val UNIT_PROOF_MS = 20_000L

        /** How long to wait for zygone's socket before deciding a unit cannot start. */
        private const val SOCKET_WAIT_MS = 12_000L

        const val ACTION_OPEN = "dev.auroxion.distros.OPEN"
        const val ACTION_SHOW = "dev.auroxion.distros.SHOW_DESKTOP"
        const val ACTION_INSTALL_DESKTOP = "dev.auroxion.distros.INSTALL_DESKTOP"
        const val ACTION_INSTALL_KDE = "dev.auroxion.distros.INSTALL_KDE"
        const val ACTION_INSTALL_PLASMA = "dev.auroxion.distros.INSTALL_PLASMA"
        /** Which desktop the install action is for: phosh or gnome. */
        const val EXTRA_DESKTOP_KIND = "desktop_kind"
        const val ACTION_CANCEL_INSTALL = "dev.auroxion.distros.CANCEL_INSTALL"
        const val ACTION_STOP_CONTAINER = "dev.auroxion.distros.STOP_CONTAINER"
        const val EXTRA_NAME = "name"
        const val EXTRA_REPLACE_DESKTOP = "replace_desktop"
        /** Where that answer came from: the setting, or the switch on the screen. */
        const val EXTRA_REPLACE_FROM = "replace_desktop_from"
        private const val NOTIFICATION_ID = 4202

        /** A cold container boots systemd and then a compositor; 90 s is the plan's budget. */
        private const val DESKTOP_TIMEOUT_MS = 90_000L
        private const val POLL_MS = 1_500L

        /**
         * Every way back to a distro goes through here: the shortcut, the library
         * tile, the distro screen's button. It asks zygone to show a desktop that
         * is already there, and only launches when there is no daemon at all.
         */
        fun open(context: Context, name: String, replaceDesktop: Boolean, origin: String = "app") {
            context.startService(
                Intent(context, LaunchService::class.java)
                    .setAction(ACTION_OPEN)
                    .putExtra(EXTRA_NAME, name)
                    .putExtra(EXTRA_REPLACE_DESKTOP, replaceDesktop)
                    .putExtra(EXTRA_ORIGIN, origin)
            )
        }

        /** Install a graphical environment into a container that has none. */
        fun installDesktop(context: Context, name: String, desktop: String = DesktopInstall.PHOSH) {
            context.startService(
                Intent(context, LaunchService::class.java)
                    .setAction(ACTION_INSTALL_DESKTOP)
                    .putExtra(EXTRA_NAME, name)
                    .putExtra(EXTRA_DESKTOP_KIND, desktop)
            )
        }

        /** Desktop Plasma: its own package set, its own unit, its own session. */
        fun installPlasma(context: Context, name: String) {
            context.startService(
                Intent(context, LaunchService::class.java)
                    .setAction(ACTION_INSTALL_PLASMA)
                    .putExtra(EXTRA_NAME, name)
            )
        }

        /** Setting the container up for Plasma Mobile: packages, then KDE's own files. */
        fun installKde(context: Context, name: String) {
            context.startService(
                Intent(context, LaunchService::class.java)
                    .setAction(ACTION_INSTALL_KDE)
                    .putExtra(EXTRA_NAME, name)
            )
        }

        /** Stop an install in progress. What it already installed stays in the container. */
        fun cancelInstall(context: Context, name: String) {
            context.startService(
                Intent(context, LaunchService::class.java)
                    .setAction(ACTION_CANCEL_INSTALL)
                    .putExtra(EXTRA_NAME, name)
            )
        }

        /** The desktop is already up: zygone brings it back instead of a new launch. */
        fun show(context: Context, name: String) {
            context.startService(
                Intent(context, LaunchService::class.java)
                    .setAction(ACTION_SHOW)
                    .putExtra(EXTRA_NAME, name)
            )
        }

        /** Where a launch was asked for, so the journal's first line names both. */
        const val EXTRA_DESKTOP = "desktop_id"
        const val EXTRA_ORIGIN = "origin"

        /** A launch with the desktop he picked, when a container has more than one. */
        fun startWithDesktop(context: Context, name: String, desktopId: String, replaceDesktop: Boolean, origin: String = "app") {
            val intent = Intent(context, LaunchService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_NAME, name)
                putExtra(EXTRA_REPLACE_DESKTOP, replaceDesktop)
                putExtra(EXTRA_DESKTOP, desktopId)
                putExtra(EXTRA_ORIGIN, origin)
            }
            context.startForegroundService(intent)
        }

        fun start(context: Context, name: String, replaceDesktop: Boolean, origin: String = "app", from: String = "the launch request") {
            val intent = Intent(context, LaunchService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_NAME, name)
                putExtra(EXTRA_REPLACE_DESKTOP, replaceDesktop)
                putExtra(EXTRA_ORIGIN, origin)
            }
            context.startForegroundService(intent)
        }
    }
}
