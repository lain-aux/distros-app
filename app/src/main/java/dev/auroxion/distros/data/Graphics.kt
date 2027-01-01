package dev.auroxion.distros.data

/**
 * Which GPU the desktop draws with.
 *
 * The set of modes is Droidspaces' own, from its documentation, "Three ways to
 * render on Android" (Documentation/Graphics-and-Audio.md):
 *
 *   llvmpipe  every device, the CPU draws. Fine for a desktop and 2D programs.
 *   VirGL     Mali, PowerVR and other non-Qualcomm GPUs. The VirGL server
 *             Droidspaces starts in Termux draws on the phone's GPU. Needs
 *             "Configure VirGL 3D Acceleration" on; Droidspaces then sets
 *             GALLIUM_DRIVER=virpipe in the container.
 *   Turnip    Qualcomm Adreno only. Needs "GPU Access" on and a Mesa with Turnip
 *             in the image, plus MESA_LOADER_DRIVER_OVERRIDE=kgsl.
 *
 * Nothing here is invented: each mode is one of those three, and what it needs is
 * the switch Droidspaces' own documentation names for it.
 *
 * The app starts the compositor itself, so a mode is applied to the real launch as
 * environment on that process, not stored and forgotten. Auto reads what the phone
 * reports (its GPU nodes and properties) and what Droidspaces has enabled for this
 * container, and says which mode it resolved to and why.
 */
object Graphics {

    enum class Mode(val id: String, val label: String) {
        Auto("auto", "Auto"),
        Software("llvmpipe", "Software"),
        VirGL("virgl", "VirGL"),
        Turnip("turnip", "Turnip"),
    }

    /**
     * The Termux half of VirGL, from Droidspaces' own constants: the server is
     * `virgl_test_server_android` in Termux's prefix, it listens on
     * `<termux>/tmp/.virgl_test`, and Droidspaces bridges that socket into the
     * container as `/tmp/.virgl_test` with GALLIUM_DRIVER=virpipe.
     */
    data class Virgl(
        val binary: Boolean = false,
        val running: Boolean = false,
        val socket: Boolean = false,
    ) {
        /** Both halves of the Termux side are in place. */
        val installed: Boolean get() = binary

        /** What to do about it, in Termux's own words, or null when it is there. */
        val installHint: String?
            get() = if (binary) null else
                "Termux does not have the VirGL server: " + VIRGL_BIN + " is not there. " +
                    "In Termux run `pkg install x11-repo` then `pkg install virglrenderer-android`, " +
                    "or run Droidspaces' setup script, which installs both."
    }

    /** What the phone itself reports about its graphics. */
    data class Host(
        val gpuNodes: List<String> = emptyList(),
        val soc: String? = null,
        val board: String? = null,
        val egl: String? = null,
        val vulkan: String? = null,
        /** The Termux side of VirGL: the server, whether it runs, its socket. */
        val virgl: Virgl = Virgl(),
        /** False when the whole question could not be asked (no root, no shell). */
        val asked: Boolean = false,
    ) {
        /** Droidspaces' own families: Qualcomm Adreno, ARM Mali, PowerVR. */
        val family: String
            get() = when {
                gpuNodes.any { it.startsWith("kgsl") } -> "Adreno"
                gpuNodes.any { it.startsWith("mali") } -> "Mali"
                gpuNodes.any { it.startsWith("pvr") } -> "PowerVR"
                else -> ""
            }

        val summary: String
            get() = buildString {
                if (family.isNotBlank()) append("$family GPU (${gpuNodes.joinToString(", ")})")
                else append("no GPU device node the app can see")
                listOfNotNull(board, soc, egl, vulkan).firstOrNull()?.let { append(" · $it") }
            }
    }

    /** The container's own Droidspaces switches, as the app reads them. */
    data class Toggles(
        val virgl: Boolean = false,
        val gpuMode: Boolean = false,
        val x11: Boolean = false,
    )

    /** One mode, whether it can be honoured here, and why not when it cannot. */
    data class Offer(val mode: Mode, val available: Boolean, val reason: String)

    /** What a launch will really use, and the environment that carries it. */
    data class Resolution(
        val asked: Mode,
        val resolved: Mode,
        val env: List<Pair<String, String>>,
        val why: String,
        val fellBack: Boolean = false,
        /** A VirGL launch has to set Droidspaces' own enable_virgl for the container. */
        val needsDroidspacesVirgl: Boolean = false,
    ) {
        val line: String
            get() = buildString {
                append("${resolved.label}: ")
                append(why)
                if (fellBack) append(". ${asked.label} was asked for and could not be honoured, so this launch draws in software")
            }
    }

    /** Droidspaces' own paths, from src/include/android/android.h. */
    const val VIRGL_BIN = "/data/data/com.termux/files/usr/bin/virgl_test_server_android"
    /**
     * Where the app's own VirGL server listens. It used to be Termux's path, which
     * made every note about "nothing listening" name a directory this app does not
     * use and the phone may not have.
     */
    val VIRGL_HOST_SOCKET: String = VirglServer.SOCKET
    /**
     * Where the socket is once the host directory is mounted into the container.
     *
     * The app listens on /data/local/tmp/distros-virgl/.virgl_test and binds that
     * directory to /var/lib/distros-virgl, so inside the container the socket is this
     * path. Droidspaces' own VirGL bridge looks under the Termux prefix instead,
     * which is not where anything of ours listens; the desktop and the diagnostic
     * both use this constant so there is one answer.
     */
    const val VIRGL_GUEST_SOCKET_SHARED = "/var/lib/distros-virgl/.virgl_test"
    const val VIRGL_GUEST_SOCKET = VIRGL_GUEST_SOCKET_SHARED

    fun of(value: String?): Mode = Mode.entries.firstOrNull { it.id == value } ?: Mode.Auto

    /**
     * What this phone reports. One root shell, one answer: the GPU nodes the
     * drivers expose (zygone's GPU page reads them the same way), the properties
     * Android publishes about its own graphics, and whether Termux carries VirGL.
     */
    suspend fun host(): Host {
        val script = "ls /dev 2>/dev/null | grep -E '^(kgsl-3d0|mali[0-9]*|pvrsrvkm)\$'; " +
            "echo __SOC__\$(getprop ro.soc.model 2>/dev/null); " +
            "echo __BOARD__\$(getprop ro.board.platform 2>/dev/null); " +
            "echo __EGL__\$(getprop ro.hardware.egl 2>/dev/null); " +
            "echo __VULKAN__\$(getprop ro.hardware.vulkan 2>/dev/null); " +
            // The Termux half of VirGL, by the paths Droidspaces itself uses.
            "if [ -x $VIRGL_BIN ]; then echo __VBIN__yes; else echo __VBIN__no; fi; " +
            "if pgrep -f virgl_test_server_android >/dev/null 2>&1 || " +
            "ps -A 2>/dev/null | grep -q virgl_test_server_android; then echo __VRUN__yes; else echo __VRUN__no; fi; " +
            "if [ -S $VIRGL_HOST_SOCKET ]; then echo __VSOCK__yes; else echo __VSOCK__no; fi"
        val r = Shell.su(script, 20_000)
        if (!r.ok && r.output.isBlank()) return Host()
        val nodes = mutableListOf<String>()
        var soc: String? = null
        var board: String? = null
        var egl: String? = null
        var vulkan: String? = null
        var vbin = false
        var vrun = false
        var vsock = false
        r.output.lines().forEach { raw ->
            val line = raw.trim()
            when {
                line.startsWith("__SOC__") -> soc = line.removePrefix("__SOC__").ifBlank { null }
                line.startsWith("__BOARD__") -> board = line.removePrefix("__BOARD__").ifBlank { null }
                line.startsWith("__EGL__") -> egl = line.removePrefix("__EGL__").ifBlank { null }
                line.startsWith("__VULKAN__") -> vulkan = line.removePrefix("__VULKAN__").ifBlank { null }
                line.startsWith("__VBIN__") -> vbin = line.removePrefix("__VBIN__").startsWith("yes")
                line.startsWith("__VRUN__") -> vrun = line.removePrefix("__VRUN__").startsWith("yes")
                line.startsWith("__VSOCK__") -> vsock = line.removePrefix("__VSOCK__").startsWith("yes")
                line.isNotBlank() -> nodes += line
            }
        }
        return Host(
            gpuNodes = nodes,
            soc = soc,
            board = board,
            egl = egl,
            vulkan = vulkan,
            virgl = Virgl(binary = vbin, running = vrun, socket = vsock),
            asked = true,
        )
    }

    fun toggles(config: Map<String, String>): Toggles = Toggles(
        virgl = truthy(config["enable_virgl"]),
        gpuMode = truthy(config["enable_gpu_mode"]) || truthy(config["enable_hardware_access"]),
        x11 = truthy(config["enable_x11"]),
    )

    private fun truthy(v: String?): Boolean =
        v != null && (v.equals("true", true) || v == "1" || v.equals("yes", true) || v.equals("on", true))

    /**
     * The four rows the screen offers. A mode that cannot be honoured on this phone
     * is listed as unavailable with the reason rather than hidden, so the set never
     * looks like a menu of things that silently do nothing.
     */
    fun offers(host: Host, t: Toggles): List<Offer> = listOf(
        Offer(
            Mode.Auto,
            available = true,
            reason = if (host.asked) "Picked from what this phone reports and what Droidspaces has on"
            else "This phone's graphics could not be read; software is the only safe answer",
        ),
        Offer(
            Mode.Software,
            available = true,
            reason = "The CPU draws. Every device, no switch needed, slow for 3D",
        ),
        Offer(
            Mode.VirGL,
            available = virglAvailable(host, t) == null,
            reason = virglAvailable(host, t) ?: if (host.virgl.socket)
                "The phone's GPU draws through the VirGL server, whose socket is listening at $VIRGL_HOST_SOCKET"
            else
                "VirGL is selected, but nothing is listening at $VIRGL_HOST_SOCKET yet: the app starts the server before the container, and the launch note says whether the socket appeared. Until it does, the desktop draws on the CPU.",
        ),
        Offer(
            Mode.Turnip,
            available = turnipAvailable(host, t) == null,
            reason = turnipAvailable(host, t) ?: "The Adreno itself, driven from inside the container",
        ),
    ).filterNot { it.mode == Mode.Turnip && hidden(host) }

    /**
     * Whether a mode is left out of the list entirely rather than shown as
     * unavailable. Turnip is Qualcomm's driver: on a phone that reports a Mali or a
     * PowerVR it is not a choice at all, so it is not a row; the card says in one
     * line why it is absent. When the phone could not be read, it stays visible as
     * unavailable, because then the app does not know.
     */
    private fun hidden(host: Host): Boolean =
        host.asked && host.family.isNotBlank() && host.family != "Adreno"

    /** Why a mode is not in the list, or null when every mode is. */
    fun notListedNote(host: Host): String? =
        if (hidden(host)) "Turnip is not in this list: it is Mesa's driver for Qualcomm Adreno, and this phone's GPU is ${host.family}."
        else null

    /**
     * null when VirGL can be honoured here, otherwise the reason it cannot.
     *
     * Only the Termux half can block it: Droidspaces' own `enable_virgl` is one
     * key in the container's config, and the app turns it on itself when a launch
     * needs it, so its being off is not a reason to refuse the mode.
     */
    private fun virglAvailable(host: Host, t: Toggles): String? = when {
        host.family == "Adreno" ->
            "Droidspaces offers VirGL on Mali, PowerVR and other non-Qualcomm GPUs; this phone's GPU is an Adreno, where Turnip is the path"
        // Nothing else blocks it: the server is shipped inside the app, so whether
        // Termux has one makes no difference to whether this can work.
        else -> null
    }

    /** null when Turnip can be honoured here, otherwise the reason it cannot. */
    private fun turnipAvailable(host: Host, t: Toggles): String? = when {
        host.asked && host.family != "Adreno" && host.family.isNotBlank() ->
            "Turnip is Mesa's driver for Qualcomm Adreno; this phone's GPU is ${host.family}"
        host.asked && host.family.isBlank() ->
            "No Adreno was found on this phone, so there is no Turnip to use"
        !t.gpuMode ->
            "Droidspaces has GPU Access off for this container, so the GPU nodes are not inside it. Turnip needs them"
        else -> null
    }

    /**
     * The mode a launch will use. Auto picks the fastest path this phone and this
     * container can actually take; an explicit mode is honoured when it can be, and
     * when it cannot the launch falls back to software and says so rather than
     * quietly doing nothing.
     */
    /**
     * Which VirGL socket a Wayland desktop's Mesa is pointed at, if any.
     *
     * Order matters and it is not ours to invent. Droidspaces' own bridge serves
     * /tmp/.virgl_test inside the container, which is also Mesa's default path, and
     * that is what phosh has been rendering through all along. The app's own server
     * listens behind the bind mount at /var/lib/distros-virgl/.virgl_test. Pointing
     * every desktop at the second one, as this app started doing, moved the driver
     * away from the socket that was actually serving and killed the renderer.
     *
     * So: the bridge's path if it is a socket, else the app's own, else nothing - and
     * nothing means llvmpipe, said out loud, because virpipe with no socket is a
     * compositor that dies with "lost connection to rendering server".
     */
    /**
     * What a Wayland desktop gets when the container has a DRM render node.
     *
     * With a node present the compositor can build a gbm renderer on it, and Mesa's
     * software path then wants the PRIMARY node as well (the dump: "failed to open
     * /dev/dri/card1: Permission denied" then "egl: failed to create dri2 screen").
     * Forcing virpipe here is wrong: it sends the driver to a server the compositor
     * cannot use and leaves the node unused. So no driver override at all, and the
     * software flag makes Mesa fall back to kms_swrast on the node.
     */
    fun forRenderNode(r: Resolution): Resolution = Resolution(
        asked = r.asked,
        resolved = Mode.Software,
        env = listOf(
            "LIBGL_ALWAYS_SOFTWARE" to "1",
            "GSK_RENDERER" to "cairo",
        ),
        why = "the DRM render node in this container (kms_swrast through it, GSK_RENDERER=cairo). " +
            "No driver override and no VirGL: with a node present the compositor builds its own renderer, " +
            "and virpipe would point the driver at a server it cannot use",
        fellBack = r.resolved != Mode.Software,
    )

    /**
     * The one place a launch's renderer is decided.
     *
     * Two functions used to decide it, one after the other: the launch resolved a
     * mode ("asked VirGL, using VirGL") and then, once the container was up, the
     * render-node test replaced it ("renderer for 'arch': Software ... No driver
     * override and no VirGL"). The card printed both, in the same launch, and they
     * contradicted each other: one of them was lying to him.
     *
     * The rule is one rule. A launch that resolved VirGL and can see a VirGL socket
     * in the container gets VirGL, render node or not: the node being present is a
     * fact about the container, not a reason to throw away the mode that was asked
     * for and that a client in that same container has been able to use. Only a
     * launch that is not going to VirGL falls to the render node, and only when the
     * container has one.
     */
    fun forContainer(r: Resolution, hasRenderNode: Boolean, virglSocket: String?): Resolution {
        if (r.resolved == Mode.VirGL && virglSocket != null) {
            val w = forWayland(r, virglSocket)
            // One entry per variable: the mode's own VTEST_SOCKET_NAME and the socket
            // this launch found are the same key, and printing it twice on the card
            // reads like two settings.
            val seen = LinkedHashMap<String, String>()
            w.env.forEach { (k, v) -> seen[k] = v }
            return w.copy(
                env = seen.map { (k, v) -> k to v },
                why = w.why + (if (hasRenderNode)
                    ". The container also has a DRM render node; this launch does not use it, because VirGL was " +
                        "resolved and its server is listening"
                else ""),
            )
        }
        if (hasRenderNode) return forRenderNode(r)
        return forWayland(r, virglSocket)
    }

    /** The compositor's own words when it could not use the rendering server. */
    fun looksLikeRenderFailure(log: String): Boolean =
        log.contains("lost connection to rendering server", ignoreCase = true) ||
            log.contains("Failed to create surfaceless", ignoreCase = true) ||
            log.contains("failed to create renderer", ignoreCase = true) ||
            log.contains("no GPU", ignoreCase = true)

    fun forWayland(r: Resolution, virglSocket: String?): Resolution {
        if (virglSocket != null) {
            return Resolution(
                asked = r.asked,
                resolved = Mode.VirGL,
                // The mode's own variables, and the socket this launch found. Those
                // include LIBGL_ALWAYS_SOFTWARE=1, which is not a contradiction - see
                // env(Mode.VirGL): it is the first half of virgl_test_server's own
                // documented client invocation, and without it Mesa never reaches
                // GALLIUM_DRIVER at all. The desktop that ran on 1 Jan at 10:44 had
                // exactly this pair set.
                env = env(Mode.VirGL) + ("VTEST_SOCKET_NAME" to virglSocket),
                why = "virpipe over the VirGL socket at $virglSocket, the phone's GPU served from the host",
                fellBack = r.resolved != Mode.VirGL,
                needsDroidspacesVirgl = false,
            )
        }
        return Resolution(
            asked = r.asked,
            resolved = Mode.Software,
            env = env(Mode.Software),
            why = "the CPU: no VirGL socket is listening at /tmp/.virgl_test or " + VIRGL_GUEST_SOCKET_SHARED +
                " in this container, and virpipe without a socket is a compositor that dies with " +
                "\"lost connection to rendering server\". Software rendering is slow - every pixel is " +
                "drawn on the processor",
            fellBack = r.resolved != Mode.Software,
        )
    }

    fun resolve(asked: Mode, host: Host, t: Toggles): Resolution {
        val chosen = if (asked == Mode.Auto) auto(host, t) else asked
        val offer = offers(host, t).firstOrNull { it.mode == chosen }
        val effective = if (offer?.available == true) chosen else Mode.Software
        val why = if (asked == Mode.Auto) autoWhy(effective, host, t)
        else offer?.reason ?: notListedNote(host) ?: "not available here"
        return Resolution(
            asked = asked,
            resolved = effective,
            env = env(effective),
            why = why,
            fellBack = effective != chosen,
            needsDroidspacesVirgl = effective == Mode.VirGL && !t.virgl,
        )
    }

    private fun auto(host: Host, t: Toggles): Mode = when {
        // Turnip is Adreno only. It is never picked on anything else.
        host.family == "Adreno" && t.gpuMode -> Mode.Turnip
        // On a Mali or PowerVR the GPU path is VirGL, and it is picked whenever
        // Termux can serve it: Droidspaces' own switch is the app's to set.
        // On a Mali or PowerVR the GPU path is VirGL, and the app carries the
        // server, so this is available on any phone with one of those GPUs.
        host.family == "Mali" || host.family == "PowerVR" -> Mode.VirGL
        else -> Mode.Software
    }

    private fun autoWhy(mode: Mode, host: Host, t: Toggles): String = when (mode) {
        Mode.Turnip -> "this phone has an Adreno and Droidspaces' GPU Access is on"
        Mode.VirGL -> "this phone has a ${host.family} GPU, and the VirGL server ships inside the app" +
            (if (!t.virgl) ", so Droidspaces' VirGL is turned on for this container at launch" else ", and Droidspaces' VirGL is already on")
        Mode.Software -> when {
            host.family == "Adreno" -> "this phone has an Adreno, but Droidspaces' GPU Access is off, so nothing can drive it"
            host.family == "Mali" || host.family == "PowerVR" ->
                "this phone has a ${host.family} GPU, but the app's own VirGL server is missing from this install, so the CPU draws"
            else -> "no GPU this app can reach was reported, so the CPU draws"
        }
        Mode.Auto -> "auto"
    }

    /**
     * Whether a Termux-started server is present. It is no longer needed, but a
     * phone that already has one is worth naming rather than starting a second.
     */
    fun termuxLine(host: Host): String = when {
        !host.asked -> "Termux was not checked: this phone's graphics could not be read"
        !host.virgl.binary -> host.virgl.installHint ?: "Termux has no VirGL server"
        host.virgl.running && host.virgl.socket ->
            "A VirGL server is listening at $VIRGL_HOST_SOCKET"
        host.virgl.running ->
            "A VirGL server process exists, but nothing is listening at $VIRGL_HOST_SOCKET, so it is not serving"
        else ->
            "Termux: virgl_test_server_android is installed. Droidspaces starts it when a container with VirGL starts"
    }

    /** The Droidspaces half, in one line. */
    fun droidspacesLine(t: Toggles): String =
        if (t.virgl) "Droidspaces: VirGL is on for this container, so it starts the server and bridges the socket in as $VIRGL_GUEST_SOCKET"
        else "Droidspaces: VirGL is off for this container. The app turns it on for you when a launch needs it, and reads the config back"

    /** The environment that makes the mode real on the compositor's process. */
    fun env(mode: Mode): List<Pair<String, String>> = when (mode) {
        // Droidspaces' VirGL toggle sets exactly this in the container.
        // Both, because they steer different layers: GALLIUM_DRIVER picks the gallium
        // driver, and MESA_LOADER_DRIVER_OVERRIDE is what EGL's driver selection reads,
        // which is the one wlroots uses. Without the second, wlroots quietly falls back
        // to pixman and the compositor asserts on a non-GLES2 renderer.
        // The driver variables only. wlroots' own renderer selection is not set here:
        // it belongs to the software mode, and only for desktops that use wlroots.
        // VTEST_SOCKET_NAME is the one that names the socket. Without it virpipe
        // looks at Mesa's default, /tmp/.virgl_test, while the bridge puts the
        // socket at the bind mount, and the compositor falls back with nothing
        // said. Zygone's own script sets the same variable for its X11 path.
        // GALLIUM_DRIVER selects the vtest client driver, VTEST_SOCKET_NAME names the
        // socket, and LIBGL_ALWAYS_SOFTWARE=1 is part of the documented pair - not a
        // request for the CPU.
        //
        // virgl_test_server's own manpage, verbatim: "With the server running, the
        // clients can connect to it by running it with specific environment variables
        // set to make mesa pick the virgl driver for rendering: LIBGL_ALWAYS_SOFTWARE=1
        // GALLIUM_DRIVER=virpipe <client software>". The flag is what sends Mesa down
        // the software-screen path, which is the only path where GALLIUM_DRIVER is then
        // honoured; without it Mesa looks for a real driver on whatever DRM node is
        // present, finds none, and the compositor draws in software. Removing it "because
        // it says software" is the mistake this comment exists to stop: it was removed
        // once, and the desktop went back to software rendering with no other change.
        //
        // MESA_LOADER_DRIVER_OVERRIDE is not here: it names a DRI driver library, and
        // there is no "virpipe" driver - the vtest driver is virtio_gpu, and
        // GALLIUM_DRIVER picks virpipe inside it.
        Mode.VirGL -> listOf(
            "GALLIUM_DRIVER" to "virpipe",
            "VTEST_SOCKET_NAME" to VIRGL_GUEST_SOCKET,
            "LIBGL_ALWAYS_SOFTWARE" to "1",
        )
        // Droidspaces' own Turnip steps name these two.
        Mode.Turnip -> listOf(
            "MESA_LOADER_DRIVER_OVERRIDE" to "kgsl",
            "TU_DEBUG" to "noconform",
        )
        // Both, so a Mesa that ignores one still lands on the CPU.
        Mode.Software -> listOf(
            "GALLIUM_DRIVER" to "llvmpipe",
            "LIBGL_ALWAYS_SOFTWARE" to "1",
        )
        Mode.Auto -> emptyList()
    }

    /**
     * Who is drawing inside the container, asked the way zygone's GPU page asks it.
     * This is the only proof that a mode took effect, so it is a button rather than
     * a claim.
     */
    suspend fun renderer(name: String): String {
        val r = Shell.su(
            "${Ds.BIN} --name='$name' run 'eglinfo -B -p wayland 2>/dev/null | grep -i renderer; " +
                "glxinfo -B 2>/dev/null | grep -i renderer; " +
                "command -v eglinfo >/dev/null 2>&1 || command -v glxinfo >/dev/null 2>&1 || echo __NONE__'",
            30_000,
        )
        val out = r.output.lines().map { it.trim() }.filter { it.isNotBlank() }
        if (out.any { it.contains("__NONE__") }) {
            return "Nothing to ask with: neither eglinfo nor glxinfo is installed in this container"
        }
        return out.joinToString("\n").ifBlank {
            "No renderer line came back. The desktop may not be running, or its GL client cannot reach a driver"
        }
    }

    /**
     * Turns Droidspaces' own VirGL switch on or off for a stopped container.
     *
     * It is Droidspaces' setting, so the app changes the documented key and reads it
     * back; nothing here pretends to start the VirGL server itself. Returns null on
     * success, or what went wrong.
     */
    suspend fun setVirgl(name: String, on: Boolean, requireStopped: Boolean = true): String? {
        if (requireStopped && Ds.isRunning(name)) {
            return "Stop the container first: Droidspaces reads this setting when it starts"
        }
        val path = Ds.configPath(name)
        val value = if (on) "true" else "false"
        val file = Shell.su("cat '$path' 2>/dev/null")
        if (!file.ok) return "Droidspaces' config for $name could not be read at $path"
        val lines = file.output.lines().toMutableList()
        val index = lines.indexOfFirst { it.trim().startsWith("enable_virgl=") }
        if (index >= 0) lines[index] = "enable_virgl=$value" else lines += "enable_virgl=$value"
        val tmp = "/data/local/tmp/distros-container.config"
        val write = Shell.su(
            "printf '%s\\n' ${lines.joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" }} > '$tmp' && " +
                "cp '$tmp' '$path' && rm -f '$tmp' && echo written",
            30_000,
        )
        if (!write.output.contains("written")) return "The config was not written: ${write.output.take(160)}"
        // Read back: the answer is Droidspaces' own file, not the intent.
        val back = toggles(Ds.config(name))
        Journal.record(
            "VirGL set to $value for '$name' in ${Ds.configPath(name)}",
            if (back.virgl == on) 0 else 1,
            "Droidspaces' config now reads enable_virgl=${back.virgl}",
        )
        return if (back.virgl == on) null else "The file was written but reads back as ${back.virgl}"
    }
}
