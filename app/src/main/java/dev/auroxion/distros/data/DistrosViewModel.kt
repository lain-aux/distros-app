package dev.auroxion.distros.data

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.auroxion.distros.shortcut.Shortcuts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class ContainerUi(
    val name: String,
    val running: Boolean,
    val pid: Int?,
    val os: String?,
    val ip: String?,
    val uptimeSec: Long,
    val ramUsedKb: Long,
    val cpuPermill: Int,
    val rootfsPath: String?,
    val netMode: String?,
    val initPath: String?,
    val bindCount: Int,
    /** A live zygone guest: the daemon runs and something inside this container
     * holds zygone's socket open. Only that makes a desktop exist to show. */
    val guest: Boolean = false,
    /** A desktop process is up in the container, but it is not connected to
     * zygone's socket: a launch that did not get a session. */
    val sessionOnly: Boolean = false,
    /** Whether the guest probe has answered for this container. Until it has, the
     * primary button says it does not know rather than offering a launch. */
    val guestKnown: Boolean = false,
    /** The probe found no session zygone can use in this image, and said so. */
    val desktopMissing: Boolean = false,
    /** What the app shows for it: a display name, a mark, an accent. The
     * container's own name stays the identity. */
    val look: DistroLook.Look = DistroLook.Look(),
) {
    val hasContainer: Boolean get() = rootfsPath != null

    /** The name to show: the chosen display name, or the container's own. */
    val shownName: String get() = look.displayName?.takeIf { it.isNotBlank() } ?: name
}

data class Preflight(
    val checked: Boolean = false,
    val root: Boolean = false,
    val droidspaces: Boolean = false,
    val zygone: Boolean = false,
    val zygoneDaemon: Boolean = false,
    val droidspacesVersion: String? = null,
    val requirementsMet: Boolean = false,
    val missingProbes: List<String> = emptyList(),
    val deviceArch: String = "",
)

data class FeedSource(val name: String, val url: String)

data class Catalog(
    val loading: Boolean = false,
    val entries: List<FeedEntry> = emptyList(),
    val error: String? = null,
)

data class Settings(
    val replaceDesktopByDefault: Boolean = false,
    val openStraightIntoDesktop: Boolean = true,
    /** Which desktop a distro is set up for. Phosh is the one that is built. */
    val desktopChoice: String = Desktops.PHOSH,
    /** Off by default: a launch shows what it is doing, not every stage. */
    val showLaunchDetails: Boolean = false,
    /** Off by default: one launch at a time can run with wlroots' own debug log. */
    val wlrDebug: Boolean = false,
    /** Off by default: the virpipe-on-the-software-device diagnostic launch. */
    val virpipeDiag: Boolean = false,
    /** Off by default: the layout gallery is a developer tool, not a feature. */
    val developerPreviews: Boolean = false,
    /** Which Droidspaces binary the app speaks to. */
    val dsSource: String = DsSource.Mode.Installed.id,
    /** Where the bundled copy lives, under /data/local. */
    val dsDir: String = DsSource.DEFAULT_DIR,
)

data class ZygoneState(
    val installed: Boolean = false,
    val version: String? = null,
    /** The hash of the installed program, so the build on the phone is identifiable. */
    val sha256: String? = null,
    val daemonRunning: Boolean = false,
    val autoUpdate: Boolean = false,
    val lastCheckedAt: Long = 0L,
    val latest: ZygoneManager.Release? = null,
    val busy: Boolean = false,
    val stage: String? = null,
    val message: String? = null,
)

class DistrosViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("distros", 0)

    init {
        // One binary for the whole app, decided before anything runs a command.
        Ds.configure(
            DsSource.pathFor(
                DsSource.of(SafePrefs.string(prefs, "ds_source")),
                SafePrefs.string(prefs, "ds_dir") ?: DsSource.DEFAULT_DIR,
            )
        )
    }

    private val _containers = MutableStateFlow<List<ContainerUi>>(emptyList())
    val containers: StateFlow<List<ContainerUi>> = _containers

    private val _preflight = MutableStateFlow(Preflight())
    val preflight: StateFlow<Preflight> = _preflight

    private val _feeds = MutableStateFlow(loadFeeds())
    val feeds: StateFlow<List<FeedSource>> = _feeds

    private val _catalog = MutableStateFlow(Catalog())
    val catalog: StateFlow<Catalog> = _catalog

    private val _settings = MutableStateFlow(
        Settings(
            replaceDesktopByDefault = SafePrefs.bool(prefs, "replace_desktop", false),
            desktopChoice = SafePrefs.string(prefs, "desktop_choice") ?: Desktops.PHOSH,
            showLaunchDetails = SafePrefs.bool(prefs, "show_launch_details", false),
            wlrDebug = SafePrefs.bool(prefs, "wlr_debug", false),
            virpipeDiag = SafePrefs.bool(prefs, "virpipe_diag", false),
            developerPreviews = SafePrefs.bool(prefs, "developer_previews", false),
            dsSource = SafePrefs.string(prefs, "ds_source") ?: DsSource.Mode.Installed.id,
            dsDir = SafePrefs.string(prefs, "ds_dir") ?: DsSource.DEFAULT_DIR,
            openStraightIntoDesktop = SafePrefs.bool(prefs, "straight_in", true),
        )
    )
    val settings: StateFlow<Settings> = _settings

    /** The graphics card's answer for one distro: what the phone reports, what
     * Droidspaces has on, and what a launch would therefore use. */
    data class GraphicsUi(
        val mode: Graphics.Mode = Graphics.Mode.Auto,
        val host: Graphics.Host = Graphics.Host(),
        val toggles: Graphics.Toggles = Graphics.Toggles(),
        val offers: List<Graphics.Offer> = emptyList(),
        val resolution: Graphics.Resolution? = null,
        val renderer: String? = null,
        val checking: Boolean = false,
        val busy: Boolean = false,
        /** The image starts its own desktop from a zygone unit, so the compositor
         * is not this app's process and nothing here can be put on it. */
        val selfStarted: Boolean = false,
    )

    /** The app's own VirGL server: whether it is up, and where its socket is. */
    /** One value: the server's own phase, and whether a start or stop is running.
     * Every line and both buttons on the card come from it. */
    data class VirglUi(
        val state: VirglServer.State = VirglServer.State(),
        val busy: Boolean = false,
    )

    private val _virgl = MutableStateFlow(VirglUi())
    val virgl: StateFlow<VirglUi> = _virgl

    /** Which Droidspaces binary is selected, and which one is really serving. */
    private val _dsSource = MutableStateFlow(DsSource.State())
    val dsSource: StateFlow<DsSource.State> = _dsSource

    private val _graphics = MutableStateFlow<Map<String, GraphicsUi>>(emptyMap())
    val graphics: StateFlow<Map<String, GraphicsUi>> = _graphics

    // The accounts each container actually has. Null while it is being read, and an
    // error rather than an empty list when it could not be read.
    private val _accounts = MutableStateFlow<Map<String, DesktopAccounts>>(emptyMap())
    val accounts: StateFlow<Map<String, DesktopAccounts>> = _accounts
    private val accountsReading = mutableSetOf<String>()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    private val _zygone = MutableStateFlow(
        ZygoneState(
            autoUpdate = SafePrefs.bool(prefs, "zygone_auto_update", false),
            lastCheckedAt = SafePrefs.long(prefs, "zygone_last_checked"),
        )
    )
    val zygone: StateFlow<ZygoneState> = _zygone

    fun refreshZygone() {
        viewModelScope.launch {
            val installed = Zy.present()
            val found = if (installed) ZygoneManager.installed() else null
            val status = if (installed) Zy.status() else Zy.Status(false, "not installed")
            _zygone.value = _zygone.value.copy(
                installed = installed,
                version = found?.version,
                sha256 = found?.sha256,
                daemonRunning = status.daemonRunning,
            )
        }
    }

    /** virpipe on the software EGL device, for the next launch only. */
    fun setVirpipeDiag(enabled: Boolean) {
        prefs.edit().putBoolean("virpipe_diag", enabled).apply()
        _settings.value = _settings.value.copy(virpipeDiag = enabled)
    }

    /** wlroots' own debug log for the next launch, and only for launches. */
    fun setWlrDebug(enabled: Boolean) {
        prefs.edit().putBoolean("wlr_debug", enabled).apply()
        _settings.value = _settings.value.copy(wlrDebug = enabled)
    }

    /** Updates are off: the app carries its own zygone and never replaces it. */
    fun setZygoneAutoUpdate(enabled: Boolean) {
        prefs.edit().putBoolean("zygone_auto_update", false).apply()
        _zygone.value = _zygone.value.copy(autoUpdate = false)
    }

    /**
     * What is installed, and nothing from the network. zygone is this app's to
     * carry, so "is there a newer one" is not a question it asks: it reports the
     * version and the hash of the file it finds, and a program put there by hand is
     * left alone.
     */
    fun checkZygoneNow() {
        viewModelScope.launch {
            val found = ZygoneManager.installed()
            val now = System.currentTimeMillis()
            prefs.edit().putLong("zygone_last_checked", now).apply()
            _zygone.value = _zygone.value.copy(
                busy = false,
                stage = null,
                lastCheckedAt = now,
                installed = found != null,
                version = found?.version,
                sha256 = found?.sha256,
                message = if (found == null)
                    "No zygone is installed. The app carries one; Install puts it in place."
                else "Installed: zygone ${found.version}, sha256 ${found.sha256.ifBlank { "unknown" }}. The app does not replace it.",
            )
        }
    }

    fun installZygone() = installOrUpdateZygone(force = true)

    private var zygoneEnsureStarted = false

    /**
     * zygone is this app's to install, so the first open does it without sending
     * him to Settings. The progress and any failure surface on the library card,
     * and the launch flow has its own stage for the same work.
     */
    fun ensureZygone() {
        if (zygoneEnsureStarted) return
        zygoneEnsureStarted = true
        viewModelScope.launch {
            if (Zy.present()) {
                refreshZygone()
                return@launch
            }
            if (!Shell.hasRoot()) return@launch
            installOrUpdateZygone(force = true)
        }
    }

    /** Retry a failed install without going back to the feed. */
    fun retryInstall(state: InstallState) {
        if (state.url.isBlank()) return
        Registry.install(
            state.copy(
                stage = InstallStage.Download,
                percent = 0f,
                detail = "Retrying",
                failure = null,
                finished = false,
            )
        )
        dev.auroxion.distros.service.InstallService.start(
            getApplication(),
            state.id,
            state.distro,
            state.url,
            state.sha256,
            state.fileName.orEmpty(),
            state.sizeBytes,
        )
    }

    fun updateZygone() = installOrUpdateZygone(force = false)

    /**
     * Installs the zygone this app carries. No release lookup, no download: the
     * build in the APK is the one that works on this phone, and asking GitHub for
     * the latest would replace it with one that does not.
     */
    private fun installOrUpdateZygone(force: Boolean) {
        if (_zygone.value.busy) return
        viewModelScope.launch {
            _zygone.value = _zygone.value.copy(busy = true, stage = "Installing the zygone this app carries", message = null)
            val result = ZygoneManager.installBundled(getApplication(), getApplication<Application>().cacheDir) { stage ->
                _zygone.value = _zygone.value.copy(stage = stage)
            }
            val now = System.currentTimeMillis()
            prefs.edit().putLong("zygone_last_checked", now).apply()
            val found = ZygoneManager.installed()
            _zygone.value = _zygone.value.copy(
                busy = false,
                stage = null,
                lastCheckedAt = now,
                installed = result.version != null || _zygone.value.installed,
                version = found?.version ?: result.version ?: _zygone.value.version,
                sha256 = found?.sha256 ?: _zygone.value.sha256,
                daemonRunning = if (result.error == null) true else _zygone.value.daemonRunning,
                message = result.error ?: "zygone ${found?.version ?: result.version ?: ""} is installed, sha256 ${found?.sha256 ?: "unknown"}.",
            )
            refresh()
        }
    }

    fun startZygoneDaemon() {
        viewModelScope.launch {
            val r = ZygoneManager.startDaemon()
            val status = Zy.status()
            _zygone.value = _zygone.value.copy(
                daemonRunning = status.daemonRunning,
                message = if (status.daemonRunning) "The daemon is answering." else "The daemon did not start: ${r.output.take(160)}",
            )
        }
    }

    private fun loadFeeds(): List<FeedSource> {
        val stored = SafePrefs.string(prefs, "feeds")
        if (stored.isNullOrBlank()) {
            return listOf(FeedSource(Feeds.OFFICIAL_NAME, Feeds.OFFICIAL_URL))
        }
        return stored.split("\n").mapNotNull { line ->
            val parts = line.split("|", limit = 2)
            if (parts.size == 2 && parts[1].startsWith("https://")) FeedSource(parts[0], parts[1]) else null
        }.ifEmpty { listOf(FeedSource(Feeds.OFFICIAL_NAME, Feeds.OFFICIAL_URL)) }
    }

    private fun saveFeeds(list: List<FeedSource>) {
        prefs.edit().putString("feeds", list.joinToString("\n") { "${it.name}|${it.url}" }).apply()
        _feeds.value = list
    }

    fun addFeed(name: String, url: String) {
        val clean = url.trim()
        if (!clean.startsWith("https://")) return
        val label = name.trim().ifBlank { clean.substringAfter("//").substringBefore("/") }
        if (_feeds.value.any { it.url == clean }) return
        saveFeeds(_feeds.value + FeedSource(label, clean))
    }

    fun removeFeed(url: String) {
        saveFeeds(_feeds.value.filterNot { it.url == url })
    }

    fun setLook(container: String, look: DistroLook.Look) {
        DistroLook.save(container, look)
        _containers.value = _containers.value.map {
            if (it.name == container) it.copy(look = look) else it
        }
        // The pinned shortcut's label and icon follow where the system allows it.
        dev.auroxion.distros.shortcut.Shortcuts.sync(
            getApplication(),
            _containers.value.map { it.name },
            _settings.value.openStraightIntoDesktop,
        )
    }

    fun resetLook(container: String) = setLook(container, DistroLook.Look())

    fun setDeveloperPreviews(value: Boolean) {
        prefs.edit().putBoolean("developer_previews", value).apply()
        _settings.value = _settings.value.copy(developerPreviews = value)
    }

    fun setShowLaunchDetails(value: Boolean) {
        prefs.edit().putBoolean("show_launch_details", value).apply()
        _settings.value = _settings.value.copy(showLaunchDetails = value)
    }

    fun setDesktopChoice(id: String) {
        prefs.edit().putString("desktop_choice", id).apply()
        _settings.value = _settings.value.copy(desktopChoice = id)
    }

    fun setReplaceDesktopDefault(value: Boolean) {
        prefs.edit().putBoolean("replace_desktop", value).apply()
        _settings.value = _settings.value.copy(replaceDesktopByDefault = value)
    }

    /** The per-container desktop command, when the image has no zygone unit. */
    fun desktopCommand(name: String): String? = SafePrefs.string(prefs, "desktop_cmd_" + name)

    fun desktopUser(name: String): String = SafePrefs.string(prefs, "desktop_user_" + name) ?: "root"

    /** "start" (default) starts or restarts the container; "attach" uses it as it is. */
    fun launchMode(name: String): String = SafePrefs.string(prefs, "launch_mode_" + name) ?: "start"

    fun setLaunchMode(name: String, mode: String) {
        prefs.edit().putString("launch_mode_" + name, if (mode == "attach") "attach" else "start").apply()
        Journal.record("launch mode for '$name' set to $mode", 0, "")
    }

    /** What the phone is and what the container has, for the driver choice. */
    data class GpuUi(
        val device: DeviceGpu? = null,
        val container: ContainerGpu? = null,
        val plan: GpuPlan? = null,
        val busy: Boolean = false,
        val result: String? = null,
    )

    private val _gpu = MutableStateFlow<Map<String, GpuUi>>(emptyMap())
    val gpu: StateFlow<Map<String, GpuUi>> = _gpu

    fun loadGpu(name: String) {
        viewModelScope.launch {
            val current = _gpu.value[name] ?: GpuUi()
            _gpu.value = _gpu.value + (name to current.copy(busy = true))
            val device = runCatching { GpuSetup.device() }.getOrNull()
            val container = runCatching { GpuSetup.container(name) }.getOrNull()
            val plan = if (device != null && container != null) GpuSetup.plan(device, container) else null
            _gpu.value = _gpu.value + (name to GpuUi(device, container, plan, busy = false, result = current.result))
        }
    }

    fun installGpu(name: String) {
        viewModelScope.launch {
            val current = _gpu.value[name] ?: GpuUi()
            val plan = current.plan ?: return@launch
            _gpu.value = _gpu.value + (name to current.copy(busy = true, result = null))
            val error = GpuSetup.install(name, plan, getApplication())
            val after = runCatching { GpuSetup.container(name) }.getOrNull()
            val device = _gpu.value[name]?.device
            val fresh = if (device != null && after != null) GpuSetup.plan(device, after) else plan
            _gpu.value = _gpu.value + (name to GpuUi(
                device = device,
                container = after,
                plan = fresh,
                busy = false,
                result = error ?: "Installed and checked: the container now has the PanVK driver.",
            ))
        }
    }

    private val _net = MutableStateFlow<Map<String, NetReport>>(emptyMap())
    val net: StateFlow<Map<String, NetReport>> = _net

    fun loadNet(name: String) {
        viewModelScope.launch {
            val report = runCatching { Net.report(name) }.getOrNull() ?: return@launch
            _net.value = _net.value + (name to report)
        }
    }

    fun useNat(name: String, onDone: (String?) -> Unit) {
        viewModelScope.launch {
            val error = Net.useNat(name)
            loadNet(name)
            onDone(error)
        }
    }

    /**
     * Reads the accounts inside the container, and picks one when nothing is stored
     * yet: the account whose home already holds files, else the lowest uid, never
     * root just because it sorts first. The choice is written down, so what the
     * picker shows is what a launch uses.
     */
    fun loadAccounts(name: String) {
        if (!accountsReading.add(name)) return
        viewModelScope.launch {
            val read = runCatching { DesktopAccountProbe.read(name) }
                .getOrElse { DesktopAccounts(error = it.message ?: "the read failed") }
            accountsReading.remove(name)
            _accounts.value = _accounts.value + (name to read)
            if (SafePrefs.string(prefs, "desktop_user_" + name).isNullOrBlank()) {
                val pick = read.suggested ?: return@launch
                val account = read.accounts.firstOrNull { it.name == pick }
                prefs.edit().putString("desktop_user_" + name, pick).apply()
                Journal.record(
                    "desktop user for '$name' set to $pick",
                    0,
                    account?.let { "uid ${it.uid}, home ${it.home}" + if (it.ownsFiles) ", the account whose home holds files" else "" }
                        ?: "no account list was readable",
                )
            }
        }
    }

    fun setDesktopCommand(name: String, command: String, user: String) {
        prefs.edit()
            .putString("desktop_cmd_" + name, command.trim().ifBlank { null })
            .putString("desktop_user_" + name, user.trim().ifBlank { "root" })
            .apply()
    }

    fun setOpenStraightIntoDesktop(value: Boolean) {
        prefs.edit().putBoolean("straight_in", value).apply()
        _settings.value = _settings.value.copy(openStraightIntoDesktop = value)
        Shortcuts.sync(getApplication(), _containers.value.map { it.name }, value)
    }

    fun refresh() {
        viewModelScope.launch {
            _busy.value = true
            refreshZygone()
            val root = Shell.hasRoot()
            val dsPresent = Ds.present()
            val zyPresent = Zy.present()
            val check = if (dsPresent) Ds.check() else Ds.Check(false, null, false, emptyList(), "")
            val zyStatus = if (zyPresent) Zy.status() else Zy.Status(false, "not installed")

            _preflight.value = Preflight(
                checked = true,
                root = root,
                droidspaces = dsPresent,
                zygone = zyPresent,
                zygoneDaemon = zyStatus.daemonRunning,
                droidspacesVersion = check.version,
                requirementsMet = check.requirementsMet,
                missingProbes = check.missing,
                deviceArch = Feeds.deviceArch(),
            )

            val show = if (dsPresent && root) Ds.show() else null
            val names = show?.running?.map { it.name }.orEmpty()

            // Containers that exist on disk but are not running are read from their configs.
            val installed = if (dsPresent && root) {
                Shell.su("ls -1 ${Ds.WORKSPACE}/Containers 2>/dev/null")
                    .output.lines().map { it.trim() }.filter { it.isNotBlank() }
            } else emptyList()

            val all = (installed + names).distinct()
            val list = all.map { dir ->
                val cfg = if (root && dsPresent) Ds.config(dir) else emptyMap()
                val running = show?.running?.firstOrNull { it.name == dir || it.name == cfg["name"] }
                ContainerUi(
                    name = cfg["name"] ?: dir,
                    running = running != null,
                    pid = running?.pid,
                    os = running?.os,
                    ip = running?.ip,
                    uptimeSec = running?.uptimeSec ?: 0,
                    ramUsedKb = running?.ramUsedKb ?: 0,
                    cpuPermill = running?.cpuPermill ?: 0,
                    rootfsPath = cfg["rootfs_path"],
                    netMode = cfg["net_mode"],
                    initPath = cfg["custom_init"],
                    bindCount = cfg["bind_mounts"]?.split(",")?.count { it.isNotBlank() } ?: 0,
                    desktopMissing = DesktopSupport.isMissing(cfg["name"] ?: dir),
                    look = DistroLook.of(cfg["name"] ?: dir),
                )
            }
            // zygone's own daemon has to be running, and the container itself has to
            // show a process holding /run/zygone/wayland-0 open: the socket existing
            // proves nothing, because the daemon creates it before any guest comes.
            val withGuest = if (zyStatus.daemonRunning) {
                list.map { c ->
                    if (c.running) {
                        val live = runCatching { Ds.guestLive(c.name, true) }.getOrNull()
                        c.copy(
                            guest = live == true,
                            guestKnown = live != null,
                            sessionOnly = live == false && runCatching { Ds.sessionRunning(c.name) }.getOrDefault(false),
                        )
                    } else c.copy(guest = false, guestKnown = true, sessionOnly = false)
                }
            } else list
            _containers.value = withGuest
            // Nothing is running and no launch is in flight: the app's own VirGL
            // server has nothing to serve, so it is not left running as a process.
            val launchInFlight = Registry.launches.value.values.any { !it.finished }
            if (withGuest.none { it.running } && !launchInFlight) {
                runCatching { VirglServer.stopIfRunning() }
            }
            // A shortcut is a launch. A name Droidspaces has no container for gets
            // none, and one left over from before goes: it could only fail.
            Shortcuts.sync(
                getApplication(),
                withGuest.filter { it.hasContainer }.map { it.name },
                _settings.value.openStraightIntoDesktop,
            )
            _busy.value = false
        }
    }

    /**
     * The live half of refresh(): what Droidspaces' own show says is running, and
     * the guest probe for each running container. Configs and shortcuts are not
     * touched, so a screen can call this every few seconds.
     */
    fun refreshState() {
        viewModelScope.launch {
            val current = _containers.value
            if (current.isEmpty()) return@launch
            // One root shell for the tick: Droidspaces' show, zygone's status, and
            // one container entry per running container for its guest.
            val live = runCatching { Ds.live() }.getOrNull() ?: return@launch
            _zygone.value = _zygone.value.copy(daemonRunning = live.zygoneRunning)
            val updated = current.map { c ->
                val r = live.show?.running?.firstOrNull { it.name == c.name }
                val running = r != null
                c.copy(
                    running = running,
                    pid = r?.pid,
                    os = r?.os ?: c.os,
                    ip = r?.ip ?: c.ip,
                    uptimeSec = r?.uptimeSec ?: 0,
                    ramUsedKb = r?.ramUsedKb ?: 0,
                    cpuPermill = r?.cpuPermill ?: 0,
                    guest = running && live.guests[c.name] == true,
                    guestKnown = if (running) live.guests[c.name] != null else true,
                    sessionOnly = running && live.guests[c.name] != true && live.sessions[c.name] == true,
                )
            }
            if (updated != current) _containers.value = updated
        }
    }

    /**
     * Re-reads only the guest flag, for a screen that is open while a desktop may
     * end. Nothing else is touched: the containers, their stats and the shortcuts
     * are left as they are, and the probe is one shell command per running
     * container.
     */
    fun refreshGuests() {
        viewModelScope.launch {
            val current = _containers.value
            if (current.none { it.running }) return@launch
            val live = runCatching { Ds.live() }.getOrNull() ?: return@launch
            _zygone.value = _zygone.value.copy(daemonRunning = live.zygoneRunning)
            val updated = current.map { c ->
                if (!c.running) c
                else c.copy(
                    guest = live.guests[c.name] == true,
                    guestKnown = live.guests[c.name] != null,
                )
            }
            if (updated != current) _containers.value = updated
        }
    }

    fun loadCatalog() {
        viewModelScope.launch {
            _catalog.value = Catalog(loading = true)
            val collected = mutableListOf<FeedEntry>()
            val errors = mutableListOf<String>()
            _feeds.value.forEach { feed ->
                runCatching { Feeds.fetch(feed.url, feed.name) }
                    .onSuccess { collected += it }
                    .onFailure { errors += "${feed.name}: ${Reasons.describe(it)}" }
            }
            val device = Feeds.forDevice(collected)
            _catalog.value = when {
                device.isNotEmpty() -> Catalog(entries = device)
                errors.isNotEmpty() -> Catalog(error = errors.joinToString("\n"))
                else -> Catalog(error = "No builds for this phone (${Feeds.deviceArch()}) in these feeds.")
            }
        }
    }

    /** A launch that would stop a daemon other containers may be using, waiting for
     * an answer. Nothing has started while this is set. */
    data class ZygoneWarning(val name: String, val text: String)

    private val _zygoneWarning = MutableStateFlow<ZygoneWarning?>(null)
    val zygoneWarning: StateFlow<ZygoneWarning?> = _zygoneWarning
    private var pendingLaunch: Triple<String, Boolean, String>? = null

    /**
     * Asks before a launch that would take zygone away from whatever is using it.
     *
     * zygone serves one guest at a time, and a launch stops its daemon and starts a
     * new session. That can close a desktop another container is using right now, so
     * the answer is asked for, with the containers the app can see named, rather than
     * taken.
     */
    fun requestLaunch(name: String, replaceDesktop: Boolean, origin: String = "app") {
        viewModelScope.launch {
            val status = runCatching { Zy.status() }.getOrNull()
            if (status?.daemonRunning != true) {
                launchContainer(name, replaceDesktop, origin)
                return@launch
            }
            val others = _containers.value.filter { it.running && it.name != name }.map { it.name }
            pendingLaunch = Triple(name, replaceDesktop, origin)
            _zygoneWarning.value = ZygoneWarning(
                name = name,
                text = buildString {
                    append("zygone is already running.")
                    if (others.isEmpty()) {
                        append(" No other container is running right now, but a session started from the terminal could still be using it.")
                    } else {
                        append(" These containers are running: ").append(others.joinToString(", ")).append(".")
                        append(" A session another one is using can be closed by this.")
                    }
                    append("\n\nStarting ").append(name)
                    append(" stops that daemon and starts a new session. Android stays up; the desktop that was on screen goes away.")
                },
            )
        }
    }

    fun confirmPendingLaunch() {
        val pending = pendingLaunch ?: return
        pendingLaunch = null
        _zygoneWarning.value = null
        launchContainer(pending.first, pending.second, pending.third)
    }

    fun dismissPendingLaunch() {
        pendingLaunch = null
        _zygoneWarning.value = null
    }

    fun launchContainer(name: String, replaceDesktop: Boolean, origin: String = "app") {
        // Which answer this launch used, so the log says it rather than the reader
        // having to work it out from two places.
        val from = if (replaceDesktop == _settings.value.replaceDesktopByDefault) {
            "from the setting"
        } else {
            "from the switch on the distro screen"
        }
        dev.auroxion.distros.service.LaunchService.start(getApplication(), name, replaceDesktop, origin, from)
    }

    /** He picked one of several desktops a container has; that pick is remembered. */
    fun chooseDesktop(name: String, desktopId: String) {
        val replace = SafePrefs.bool(prefs, "replace_desktop", false)
        dev.auroxion.distros.service.LaunchService.startWithDesktop(
            getApplication(), name, desktopId, replace, "the desktop picker",
        )
    }

    /** Tile, shortcut or the distro's button: show a running desktop, launch only if none runs. */
    fun openDistro(name: String, replaceDesktop: Boolean, origin: String = "app") {
        dev.auroxion.distros.service.LaunchService.open(getApplication(), name, replaceDesktop, origin)
    }

    /** "Show desktop": the container is already running, so zygone is asked to show it. */
    fun showDesktop(name: String) {
        dev.auroxion.distros.service.LaunchService.show(getApplication(), name)
    }

    /** Install a graphical environment into a container that has none. */
    fun installDesktop(name: String, desktop: String = DesktopInstall.PHOSH) {
        dev.auroxion.distros.service.LaunchService.installDesktop(getApplication(), name, desktop)
    }

    /** Plasma Mobile: packages, then KDE's own files, in that order. */
    fun installKde(name: String) {
        dev.auroxion.distros.service.LaunchService.installKde(getApplication(), name)
    }

    /** Desktop Plasma: its own package set, its own unit, its own session. */
    fun installPlasma(name: String) {
        dev.auroxion.distros.service.LaunchService.installPlasma(getApplication(), name)
    }

    /** Pin a distro's shortcut, through the launcher's own confirm dialog. */
    fun pinShortcut(
        name: String,
        context: android.content.Context,
    ): dev.auroxion.distros.shortcut.Shortcuts.PinResult =
        runCatching {
            dev.auroxion.distros.shortcut.Shortcuts.pin(
                context,
                name,
                _settings.value.openStraightIntoDesktop,
            )
        }.getOrElse { failure ->
            val error = failure::class.java.simpleName + ": " + (failure.message ?: "")
            Journal.record("pin shortcut for '$name' threw", -1, error)
            dev.auroxion.distros.shortcut.Shortcuts.PinResult(supported = false, requested = false, error = error)
        }

    fun cancelInstallDesktop(name: String) {
        dev.auroxion.distros.service.LaunchService.cancelInstall(getApplication(), name)
    }

    fun loadDsSource() {
        viewModelScope.launch {
            val mode = DsSource.of(SafePrefs.string(prefs, "ds_source"))
            val dir = SafePrefs.string(prefs, "ds_dir") ?: DsSource.DEFAULT_DIR
            _dsSource.value = runCatching { DsSource.state(getApplication(), mode, dir) }
                .getOrDefault(DsSource.State(mode = mode, dir = dir))
        }
    }

    fun setDsSource(mode: DsSource.Mode) {
        prefs.edit().putString("ds_source", mode.id).apply()
        _settings.value = _settings.value.copy(dsSource = mode.id)
        Ds.configure(DsSource.pathFor(mode, _settings.value.dsDir))
        loadDsSource()
    }

    fun setDsDir(dir: String) {
        val clean = dir.trim().ifBlank { DsSource.DEFAULT_DIR }
        prefs.edit().putString("ds_dir", clean).apply()
        _settings.value = _settings.value.copy(dsDir = clean)
        Ds.configure(DsSource.pathFor(DsSource.of(_settings.value.dsSource), clean))
        loadDsSource()
    }

    /** Puts the bundled copy where the path says, then reads its version back. */
    fun installBundledDs(onDone: (String?) -> Unit) {
        viewModelScope.launch {
            val dir = _settings.value.dsDir
            val error = runCatching { DsSource.installBundled(getApplication(), dir) }
                .getOrElse { it.message ?: "it was not written" }
            loadDsSource()
            onDone(error)
        }
    }

    /**
     * Moves the daemon onto the selected binary. Containers keep running: the
     * daemon serves commands, it does not hold them up.
     */
    fun restartDsDaemon(onDone: (String?) -> Unit) {
        viewModelScope.launch {
            val mode = DsSource.of(_settings.value.dsSource)
            val dir = _settings.value.dsDir
            val error = runCatching { DsSource.ensureServing(getApplication(), mode, dir) }
                .getOrElse { it.message ?: "the daemon did not move" }
            loadDsSource()
            onDone(error)
        }
    }

    fun loadVirgl() {
        viewModelScope.launch {
            val state = runCatching { VirglServer.state(getApplication()) }.getOrDefault(VirglServer.State())
            _virgl.value = _virgl.value.copy(state = state)
        }
    }

    fun startVirgl() {
        viewModelScope.launch {
            _virgl.value = VirglUi(
                state = _virgl.value.state.copy(phase = VirglServer.Phase.Starting),
                busy = true,
            )
            val after = runCatching { VirglServer.ensureRunning(getApplication()) }
                .getOrDefault(VirglServer.State(phase = VirglServer.Phase.Failed))
            _virgl.value = VirglUi(state = after, busy = false)
        }
    }

    fun stopVirgl() {
        viewModelScope.launch {
            _virgl.value = VirglUi(state = _virgl.value.state, busy = true)
            val after = runCatching { VirglServer.stop(getApplication()) }
                .getOrDefault(VirglServer.State(phase = VirglServer.Phase.Failed))
            _virgl.value = VirglUi(state = after, busy = false)
        }
    }

    /** The graphics mode stored for this distro. Auto until he picks another. */
    fun graphicsMode(name: String): Graphics.Mode =
        Graphics.of(SafePrefs.string(prefs, "graphics_" + name))

    /**
     * One-time correction: a build whose Options sheet had no mode rows could still
     * have a stored choice from an earlier one, and the launch then read "asked
     * Software" with nothing on screen able to explain it. The stored value is reset
     * to Auto once, and the journal says so rather than the app quietly changing it.
     */
    private fun resetStaleGraphicsMode(name: String) {
        val key = "graphics_" + name
        if (SafePrefs.bool(prefs, "graphics_reset_done_" + name, false)) return
        val stored = SafePrefs.string(prefs, key)
        prefs.edit().putBoolean("graphics_reset_done_" + name, true).apply()
        if (stored == null) return
        prefs.edit().remove(key).apply()
        Journal.record(
            "graphics mode for '$name' reset to Auto",
            0,
            "it was stored as '$stored' by an earlier build, whose sheet could not show the rows",
        )
    }

    /** Reads the phone and this container's Droidspaces switches, and says what a
     * launch would use. Nothing here is a fixed default: every line comes from the
     * phone or from Droidspaces' own config. */
    fun loadGraphics(name: String) {
        resetStaleGraphicsMode(name)
        viewModelScope.launch {
            val mode = graphicsMode(name)
            val host = runCatching { Graphics.host() }.getOrDefault(Graphics.Host())
            val toggles = Graphics.toggles(runCatching { Ds.config(name) }.getOrDefault(emptyMap()))
            val previous = _graphics.value[name]
            // A container that starts its own desktop from a zygone unit runs the
            // compositor from systemd, not from this app: nothing the app exports
            // reaches it, so the modes are shown as unavailable rather than stored
            // and ignored.
            val selfStarted = runCatching { DesktopLauncher.units(name) }.getOrDefault(emptyList()).isNotEmpty()
            val offers = Graphics.offers(host, toggles).map { offer ->
                if (!selfStarted) offer
                else offer.copy(
                    available = false,
                    reason = "This container starts its own desktop from a zygone unit in the image; the app does not start that process, so it cannot set its graphics",
                )
            }
            val ui = GraphicsUi(
                mode = mode,
                host = host,
                toggles = toggles,
                offers = offers,
                resolution = if (selfStarted) null else Graphics.resolve(mode, host, toggles),
                renderer = previous?.renderer,
                checking = previous?.checking == true,
                selfStarted = selfStarted,
            )
            _graphics.value = _graphics.value + (name to ui)
        }
    }

    /** The mode is stored, and a launch reads it: it is never a switch that does
     * nothing. */
    fun setGraphics(name: String, mode: Graphics.Mode) {
        prefs.edit().putString("graphics_" + name, mode.id).apply()
        loadGraphics(name)
    }

    /** Turns Droidspaces' own VirGL switch on for a stopped container, then says
     * what its config reads back. */
    fun setVirgl(name: String, on: Boolean, onDone: (String?) -> Unit) {
        viewModelScope.launch {
            _graphics.value = _graphics.value + (name to (_graphics.value[name] ?: GraphicsUi()).copy(busy = true))
            val error = Graphics.setVirgl(name, on)
            val current = _graphics.value[name] ?: GraphicsUi()
            _graphics.value = _graphics.value + (name to current.copy(busy = false))
            loadGraphics(name)
            onDone(error)
        }
    }

    /** Asks the container who is drawing, the way zygone's GPU page does. */
    fun checkRenderer(name: String) {
        viewModelScope.launch {
            val current = _graphics.value[name] ?: GraphicsUi()
            _graphics.value = _graphics.value + (name to current.copy(checking = true))
            val answer = runCatching { Graphics.renderer(name) }.getOrElse { it.message ?: "the check failed" }
            val after = _graphics.value[name] ?: GraphicsUi()
            _graphics.value = _graphics.value + (name to after.copy(checking = false, renderer = answer))
        }
    }

    /** The other distro that a launch of this one would stop, if any. */
    fun otherRunning(name: String): String? =
        _containers.value.firstOrNull { it.running && it.name != name }?.shownName

    fun stopContainer(name: String) {
        viewModelScope.launch {
            // The order is the owner's: the desktop first, then zygone, then the
            // container. Stopping the container first leaves a compositor holding a
            // socket nobody reads and zygone still holding the screen, which is the
            // stale state that has cost this session more than once.
            val others = _containers.value.count { it.running && it.name != name }
            val desktop = runCatching { DesktopLauncher.stopExisting(name) }.getOrDefault("")
            Journal.record(
                "stop '$name': the desktop",
                0,
                when {
                    desktop.contains("killed") -> "its process was stopped: $desktop"
                    desktop.contains("none") -> "no desktop process was running in '$name'"
                    desktop.isBlank() -> "its pid could not be read, so nothing was killed"
                    else -> desktop.take(300)
                },
            )
            // zygone is one daemon with one screen. If another container is still
            // running it belongs to that one, and stopping it here would take that
            // one's screen away.
            val zy = runCatching { Zy.status() }.getOrNull()
            when {
                others > 0 -> Journal.record(
                    "stop '$name': zygone left running",
                    0,
                    "$others other container(s) are running and zygone holds the screen they share, so it was not stopped",
                )
                zy != null && !zy.daemonRunning -> Journal.record(
                    "stop '$name': zygone was already not running",
                    0,
                    zy.text.take(300),
                )
                else -> {
                    val r = runCatching { Zy.stop() }.getOrNull()
                    val said = r?.output?.trim().orEmpty()
                    Journal.record(
                        "stop '$name': zygone",
                        if (r?.ok == true) 0 else 1,
                        when {
                            r == null -> "zygone stop could not be run"
                            said.isBlank() -> "zygone stop answered with nothing (exit ${r.code})"
                            else -> said.take(300)
                        },
                    )
                }
            }
            val stopped = Ds.stop(name)
            Journal.record(
                "stop '$name': the container",
                if (stopped.ok) 0 else 1,
                stopped.output.trim().take(300).ifBlank { "droidspaces said nothing (exit ${stopped.code})" },
            )
            refresh()
            // Nothing runs now, so the server has nothing to serve. It is the app's
            // own process; a Termux one is left alone by VirglServer.stop.
            if (_containers.value.none { it.running }) {
                runCatching { VirglServer.stop(getApplication()) }
                loadVirgl()
            }
        }
    }

    /**
     * There is no remove command in the Droidspaces CLI, so this app owns the
     * door as the design says: stop the container, then delete its directory.
     * Everything inside goes, and no copy is kept.
     */
    fun uninstall(name: String, onDone: (String?) -> Unit) {
        viewModelScope.launch {
            val stop = Ds.stop(name)
            val dir = Ds.containerDir(name)
            val log = "${Ds.WORKSPACE}/Logs/${Ds.dirName(name)}"
            val r = Shell.su("rm -rf '$dir' '$log' && echo removed", 60_000)
            if (r.output.contains("removed")) {
                Journal.record("distro removed", 0, "$name: $dir and $log are gone")
                Shortcuts.sync(getApplication(), _containers.value.map { it.name }.filterNot { it == name }, _settings.value.openStraightIntoDesktop)
                refresh()
                // What went and where it lived, from the paths that were acted on.
                onDone("$name is removed. Its container directory $dir and its log $log are gone.")
            } else {
                onDone("Droidspaces did not let go of $name: ${r.output.take(160)}${if (stop.ok) "" else " (stop said: ${stop.output.take(80)})"}")
            }
        }
    }
}
