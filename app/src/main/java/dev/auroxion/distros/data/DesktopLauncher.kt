package dev.auroxion.distros.data

import kotlinx.coroutines.delay

/**
 * How a distro's desktop gets started inside the container.
 *
 * zygone never starts a desktop. It provides the socket at /run/zygone/wayland-0
 * and the env file at /run/zygone/env, and its docs ship units for Plasma, Plasma
 * Mobile and XFCE that start the desktop when the socket appears. An image with
 * no such unit (his phosh image has none) has to be started by hand, and this
 * does it the way zygone's own units do it (its docs/desktops folder), starting
 * the compositor itself rather than any script the image ships:
 *
 *   Environment=HOME=/root XDG_RUNTIME_DIR=/run/user/0
 *   Environment=WAYLAND_DISPLAY=/run/zygone/wayland-0
 *   ExecStartPre=/bin/mkdir -p -m 700 /run/user/0
 *   ExecStart=/usr/bin/dbus-run-session /usr/bin/startplasma-wayland
 *
 * A compositor with no XDG_RUNTIME_DIR of its own dies at once, which is why the
 * env file alone is not enough: it carries only WAYLAND_DISPLAY.
 */
object DesktopLauncher {

    data class Plan(
        val command: String?,
        val user: String,
        val foundBy: String,
        val label: String = "",
        /** The compositor's own arguments, composed by the app. */
        val args: String = "",
        /** What this desktop needs in its environment, set by the app: an image's
         * own wrapper used to be what set these, and the app no longer calls one. */
        val env: Map<String, String> = emptyMap(),
        /** Whether this desktop's renderer is wlroots, which is what decides if
         * WLR_RENDERER and WLR_RENDERER_FORCE_SOFTWARE mean anything to it. */
        val wlroots: Boolean = false,
        /** Whether this desktop refuses to run without a GLES2 renderer. ztMETRO does
         * (it asserts on a non-GLES2 renderer), so it is the only one the app forces a
         * renderer for; every other wlroots desktop is left to choose pixman, whose shm
         * swapchain works on a phone with no DRM node. */
        val needsGles2: Boolean = false,
    )

    /** One desktop the app can start by itself: its real binary, its own arguments,
     * and what it needs in its environment. Nothing here is an image's wrapper. */
    private data class Recipe(
        val id: String,
        val path: String,
        val label: String,
        val dbus: Boolean,
        val args: String = "",
        val env: Map<String, String> = emptyMap(),
        val wlroots: Boolean = false,
        val needsGles2: Boolean = false,
    )

    private val RECIPES = listOf(
        // Plasma Mobile and Plasma are Qt: the platform has to be said, because the
        // image's own wrapper is no longer what sets it.
        // KDE's own session script, which is where the phone platform is set:
        // PLASMA_PLATFORM=phone:handset, the mobile shell package, and the
        // envmanager pass that writes the phone kwinrc and look and feel. The two
        // variables below are what KDE's developer docs list for a KDE app started
        // outside the shell, so the session does not start as a bare Qt app.
        Recipe("plasma-mobile", "/usr/bin/startplasmamobile", "Plasma Mobile", true,
            env = mapOf(
                "QT_QPA_PLATFORM" to "wayland",
                "XDG_CURRENT_DESKTOP" to "KDE",
                "KDE_FULL_SESSION" to "1",
            )),
        Recipe("plasma", "/usr/bin/startplasma-wayland", "Plasma", true,
            env = mapOf("QT_QPA_PLATFORM" to "wayland")),
        Recipe("xfce", "/usr/bin/startxfce4", "XFCE", false),
        Recipe("phosh", "/usr/bin/phosh-session", "Phosh", true, wlroots = true),
        // GNOME, started the way GNOME documents a shell in a window, inside the
        // session bus the launcher already provides. The argument is not fixed:
        // GNOME 49 removed --nested and replaced it with --devkit, so the recipe's
        // value here is only what an older build would take. gnomeArgs asks the
        // binary's own --help and the answer it gets is what runs. mutter is not
        // wlroots, so none of the WLR_ variables mean anything to it.
        Recipe("gnome", "/usr/bin/gnome-shell", "GNOME", true,
            args = "--nested --wayland",
            env = mapOf("XDG_CURRENT_DESKTOP" to "GNOME", "XDG_SESSION_TYPE" to "wayland")),
        Recipe("sway", "/usr/bin/sway", "sway", false, wlroots = true),
        Recipe("labwc", "/usr/bin/labwc", "labwc", false, wlroots = true),
        Recipe("cage", "/usr/bin/cage", "cage", false, wlroots = true),
        Recipe("weston", "/usr/bin/weston", "Weston", false),
        // ztOS's ztMETRO shell. Its image installs it in /usr/local/bin, and it is
        // started directly: the image's /usr/local/bin/desktop wrapper is not used.
        // ztMETRO refuses to run nested unless it is told: it says so itself,
        // "in a window on another desktop without ZTMETRO_NESTED=1". Nested is exactly
        // what it is here, a Wayland client of zygone's socket, and the image's own
        // wrapper used to set this.
        Recipe("ztmetro", "/usr/local/bin/ztmetro", "ztMETRO", false,
            env = mapOf("ZTMETRO_NESTED" to "1"), wlroots = true, needsGles2 = true),
    )

    /** One desktop found in a container, ready to start. */
    data class Found(val id: String, val label: String, val plan: Plan)

    /** Where a session binary may live. Images put their own in /usr/local/bin, which
     * is not always on the PATH of a non-login run, so each recipe is looked for in
     * all three rather than at one hardcoded path. */
    private val BIN_DIRS = listOf("/usr/local/bin", "/usr/bin", "/usr/sbin", "/sbin", "/bin")

    /** Scripts an image ships for itself, tried after the desktops above. */
    /**
     * Nothing. A script the image ships is not a desktop the app can start: it sets
     * up its own environment, runs its own compositor and cannot be told which one,
     * so the app starts the desktop itself instead. Kept as an empty list so the
     * "looked for" message still reads as a list of paths and nothing pretends a
     * wrapper is a desktop.
     */
    private val SCRIPTS = emptyList<String>()

    /**
     * What this image's GNOME shell accepts.
     *
     * `--nested` selects mutter's nested backend, which is the only way mutter takes
     * a display from an existing Wayland socket instead of DRM. It is compiled in, so
     * the binary is asked rather than assumed: with it, the shell runs nested; without
     * it, the argument string is empty and the launch note says this image cannot nest.
     */
    suspend fun gnomeArgs(name: String, shellPath: String): String {
        val help = runCatching {
            Shell.su("${Ds.BIN} --name='$name' run '$shellPath --help 2>&1 | head -n 80'", 25_000).output
        }.getOrDefault("")
        Journal.record("gnome-shell --help in '$name'", if (help.isBlank()) 1 else 0, help.take(1200))
        // GNOME 49 removed --nested with the X11 backend and replaced it with the
        // devkit; older builds have --nested and no devkit. Read the binary's own
        // help instead of betting on a version number.
        return when {
            // gjs.guide, GNOME's own extension docs, gives both spellings:
            // 49 and later `gnome-shell --devkit --wayland`, 48 and earlier
            // `gnome-shell --nested --wayland`.
            help.contains("--devkit") -> "--devkit --wayland"
            help.contains("--nested") -> "--nested --wayland"
            else -> ""
        }
    }

    /** What the nested-shell argument is on this image, or "" when it offers none. */
    suspend fun gnomeNestedArgs(name: String, shellPath: String): String = gnomeArgs(name, shellPath)

    /**
     * What the container said about the devkit: the path, that there is none, or
     * that it did not answer at all.
     *
     * "Did not answer" and "not installed" were one answer here (null), and a
     * container that had stopped answering was reported as a missing package. The
     * three are told apart by the check printing NONE itself when it looked and
     * found nothing.
     */
    data class Devkit(val path: String?, val answered: Boolean)

    suspend fun devkit(name: String): Devkit {
        val out = runCatching {
            Shell.su(
                "${Ds.BIN} --name='$name' run 'for p in /usr/libexec/mutter-devkit " +
                    "/usr/lib/mutter-devkit /usr/lib/mutter-devkit/mutter-devkit /usr/bin/mutter-devkit; do " +
                    "[ -f ${'$'}p ] && [ -x ${'$'}p ] && { echo FOUND=${'$'}p; exit 0; }; done; " +
                    "w=${'$'}(command -v mutter-devkit 2>/dev/null); " +
                    "[ -n \"${'$'}w\" ] && { echo FOUND=${'$'}w; exit 0; }; echo NONE'",
                25_000,
            )
        }.getOrNull() ?: return Devkit(null, false)
        val lines = out.output.lines().map { it.trim() }
        val found = lines.firstOrNull { it.startsWith("FOUND=") }?.removePrefix("FOUND=")
        if (!found.isNullOrBlank()) return Devkit(found, true)
        if (out.timedOut) return Devkit(null, false)
        if (lines.any { it == "NONE" }) return Devkit(null, true)
        return Devkit(null, false)
    }

    /**
     * The mutter devkit binary `gnome-shell --devkit` launches, or null.
     *
     * The devkit is a separate binary and its path differs by distribution: Debian
     * and Ubuntu install /usr/libexec/mutter-devkit, Arch installs the file
     * /usr/lib/mutter-devkit itself (not a directory with the binary inside it),
     * which is the path gnome-shell on his phone looked for and did not find.
     */
    suspend fun devkitPath(name: String): String? = devkit(name).path

    /**
     * The package that carries the devkit on this container's distribution.
     *
     * Read from the container's own /etc/os-release, not guessed from its name.
     * Alpine is the odd one: its `mutter` package is the one that carries
     * /usr/libexec/mutter-devkit, so nothing separate is installed there.
     */
    suspend fun devkitPackage(name: String): String? {
        val reading = runCatching { DesktopInstall.read(name) }.getOrNull() ?: return null
        val f = reading.family
        fun has(vararg words: String) = words.any { w -> f.split(' ', '=').any { it == w } }
        return when {
            has("debian", "ubuntu") -> "mutter-dev-bin"
            has("arch") -> "mutter-devkit"
            has("fedora") -> "mutter-devkit"
            has("alpine") -> "mutter (on Alpine the devkit binary is in the mutter package itself)"
            else -> null
        }
    }

    /** The account the last launch ran its desktop as, for the diagnostics. */
    val lastUser = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * What a launch could not ask a person for.
     *
     * The question this answers is whether the devkit ever attached to zygone's
     * socket: the socket's inode from /proc/net/unix against the socket inodes the
     * devkit process holds decides connect-vs-map in one line. Then what zygone
     * advertises, read with wayland-info as the desktop's own account, because a
     * missing xdg_wm_base or a wl_shm with no formats would explain a client that
     * connects and never maps. Then the devkit's own log lines, and whether it is
     * still alive a minute in.
     */
    /**
     * Who zygone is showing, in its own words. NOT CALLED yet.
     *
     * Kept for the check, not shipped as one: on 1 Jan his zygone log had no
     * "refused pid ... is not the one shown" line at all, so a namespace mismatch is a
     * hypothesis and not evidence, and a launch must not be refused on a hypothesis.
     * Use it once a log shows the refusal.
     *
     * zygone admits one PID namespace per visit: src/session/session.c let_in() checks
     * owner_admit() and closes every other guest's client at the socket, which a GTK
     * app reports as "Failed to open display". Its log is the only place that names
     * the owner - "the screen is the guest's of PID namespace N, pid P's" - and a
     * refusal reads "refused pid P: its PID namespace N is not the one shown, M".
     */
    data class ZygoneOwner(val ns: String, val pid: String, val line: String, val refused: String)

    suspend fun zygoneOwner(): ZygoneOwner? {
        val out = runCatching {
            Shell.su(
                "L=" + Zy.LOG + "; " +
                    "o=\$(grep -a \"the screen is the guest's\" \"\$L\" 2>/dev/null | tail -n 1); " +
                    "r=\$(grep -a 'is not the one shown' \"\$L\" 2>/dev/null | tail -n 1); " +
                    "echo \"__O__\$o\"; echo \"__R__\$r\"",
                20_000,
            ).output
        }.getOrDefault("")
        val line = out.lines().firstOrNull { it.startsWith("__O__") }?.removePrefix("__O__")?.trim().orEmpty()
        val refused = out.lines().firstOrNull { it.startsWith("__R__") }?.removePrefix("__R__")?.trim().orEmpty()
        if (line.isBlank()) return null
        val ns = Regex("namespace (\\d+)").find(line)?.groupValues?.get(1).orEmpty()
        val pid = Regex("pid (\\d+)").find(line)?.groupValues?.get(1).orEmpty()
        if (ns.isBlank() || pid.isBlank()) return null
        return ZygoneOwner(ns = ns, pid = pid, line = line, refused = refused)
    }

    /** This container's PID namespace, as the kernel numbers it. */
    suspend fun containerPidNs(name: String): String? {
        val out = runCatching {
            Shell.su("${Ds.BIN} --name='$name' run 'readlink /proc/self/ns/pid 2>/dev/null'", 20_000).output
        }.getOrDefault("")
        return Regex("pid:\\[(\\d+)\\]").find(out)?.groupValues?.get(1)
    }

    /**
     * zygone's display socket, in its own words: what it is, who owns it, its mode.
     *
     * The devkit is zygone's client - that is the process that presents the shell's
     * frames - so a desktop whose account cannot open this socket dies at "Failed to
     * open display" and takes the shell with it. Reported on every launch so the answer
     * is on the card before it is needed, and never inferred from a devkit warning
     * afterwards.
     */
    suspend fun zygoneSocketFacts(name: String): String {
        val out = runCatching {
            Shell.su(
                "${Ds.BIN} --name='$name' run 'S=/run/zygone/wayland-0; " +
                    "if [ -S \"\$S\" ]; then echo \"__F__\$(stat -c %a:%U:%G \"\$S\" 2>/dev/null)\"; " +
                    "else echo __F__missing; fi'",
                20_000,
            ).output
        }.getOrDefault("")
        val facts = out.lines().firstOrNull { it.contains("__F__") }
            ?.substringAfter("__F__")?.trim().orEmpty()
        return when {
            facts.isEmpty() -> "/run/zygone/wayland-0 could not be read"
            facts == "missing" -> "/run/zygone/wayland-0 is not there"
            else -> "/run/zygone/wayland-0 is $facts"
        }
    }

    suspend fun collectDiagnostics(name: String, user: String): String {
        val script = """
S=/run/zygone/wayland-0
U="$user"
echo "== the socket"
ls -l "${'$'}S" 2>&1
INO=${'$'}(grep " ${'$'}S${'$'}" /proc/net/unix 2>/dev/null | awk '{print ${'$'}7}' | head -n1)
echo "socket_inode=${'$'}INO"
echo "== the devkit"
PID=${'$'}(ps -A -o pid=,args= 2>/dev/null | grep mutter-devkit | grep -v grep | awk '{print ${'$'}1}' | head -n1)
echo "devkit_pid=${'$'}PID"
if [ -n "${'$'}PID" ]; then
  if kill -0 "${'$'}PID" 2>/dev/null; then echo "devkit_alive=yes"; else echo "devkit_alive=no"; fi
  HOLD=${'$'}(ls -l /proc/"${'$'}PID"/fd 2>/dev/null | grep -o 'socket:\[[0-9]*\]' | tr -d 'socket:[]' | sort -u | tr '
' ' ')
  echo "devkit_sockets=${'$'}HOLD"
  case " ${'$'}HOLD " in
    *" ${'$'}INO "*) echo "holds_zygone_socket=yes" ;;
    *) echo "holds_zygone_socket=no: the devkit is not connected to zygone's socket" ;;
  esac
else
  echo "devkit_pid=none: no mutter-devkit process in the container"
fi
echo "== what zygone advertises"
if command -v wayland-info >/dev/null 2>&1; then
  UID_=${'$'}(id -u "${'$'}U" 2>/dev/null)
  su -l "${'$'}U" -c "WAYLAND_DISPLAY=${'$'}S XDG_RUNTIME_DIR=/run/user/${'$'}UID_ wayland-info 2>&1 | head -n 90"
else
  echo "wayland-info is not installed in this image, so the interface list was not read"
fi
echo "== devkit log lines"
grep -i 'devkit' /tmp/zygone-desktop.log 2>/dev/null | tail -n 40 || true
echo "== end"
"""
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray())
        val out = runCatching {
            Shell.su("${Ds.BIN} --name='$name' run 'echo $encoded | base64 -d | sh'", 90_000).output
        }.getOrDefault("")
        Journal.record("what the launch could not ask: '$name'", 0, out.take(4000))
        return out
    }

    /**
     * What answered, not what was asked for.
     *
     * The card used to name the renderer from the environment alone, which is a claim
     * about intent: "virpipe" in the env and "llvmpipe" in the log are two different
     * answers, and the second is the software rendering he already rejected. This asks
     * a GL client inside the container, with the session's own environment, for the
     * string Mesa hands it, so "virgl (Mali-G57)" and "llvmpipe (LLVM ...)" are told
     * apart on the card itself.
     */
    suspend fun probeRenderer(name: String, user: String? = null): String? {
        val script = """
[ -r /tmp/zygone-env.sh ] && . /tmp/zygone-env.sh
[ -n "${'$'}WAYLAND_DISPLAY" ] || export WAYLAND_DISPLAY=/run/zygone/wayland-0
export XDG_SESSION_TYPE=wayland
if command -v eglinfo >/dev/null 2>&1; then
  eglinfo -B -p wayland 2>&1 | grep -iE 'renderer|OpenGL version|vendor' | head -n 6
elif command -v glxinfo >/dev/null 2>&1; then
  glxinfo -B 2>&1 | grep -iE 'renderer|OpenGL version|vendor' | head -n 4
else
  echo __NOPROBE__
fi
"""
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray())
        // As the desktop's own account when it is known: this is the client that draws,
        // and a renderer string read as root is not the same answer.
        val arg = if (user.isNullOrBlank() || user == "root") "" else "--user=$user "
        val out = runCatching {
            Shell.su(
                "${Ds.BIN} --name='$name' ${arg}run 'echo $encoded | base64 -d > /tmp/zygone-probe.sh && " +
                    "chmod 644 /tmp/zygone-probe.sh && sh /tmp/zygone-probe.sh 2>&1'",
                45_000,
            ).output
        }.getOrNull() ?: return null
        val lines = out.lines().map { it.trim() }.filter { it.isNotBlank() }
        if (lines.any { it.contains("__NOPROBE__") }) return null
        val said = lines.filter {
            it.contains("renderer", true) || it.contains("OpenGL version", true) || it.contains("vendor", true)
        }.joinToString("; ").ifBlank { lines.take(2).joinToString("; ") }
        if (said.isBlank()) return null
        lastRendererSaid[name] = said
        Journal.record("renderer in '$name'", 0, said)
        return said
    }

    /**
     * Tells mutter to leave the container's vgem render node alone.
     *
     * What his 21:04 log shows, in mutter's own words: "Added device
     * '/dev/dri/renderD128' (vgem) using no mode setting", "Created gbm renderer for
     * '/dev/dri/renderD128'", "GPU /dev/dri/renderD128 selected as primary", "Failed
     * to initialize accelerated iGPU/dGPU framebuffer sharing: Not hardware
     * accelerated". renderD128 in that container is vgem, which has nothing behind
     * it, so mutter builds its only renderer on a device that cannot accelerate and
     * every pixel lands on llvmpipe - whatever GALLIUM_DRIVER says.
     *
     * With no DRM device at all, the devkit's headless mutter takes its surfaceless
     * EGL renderer instead, and that is the path a GL client in the same container
     * has already been measured on: "OpenGL compatibility profile renderer: virgl
     * (Mali-G57)".
     *
     * The way to hide it is mutter's own: `should_ignore_device()` in
     * src/backends/native/meta-backend-native.c returns
     * `meta_is_udev_device_ignore (device)` for the default and headless backends,
     * and that is `meta_has_udev_device_tag (device, "mutter-device-ignore")`. A tag
     * is read from the udev database, so this writes the database entry for the
     * device itself (works with no udev daemon in the container) and the rule file
     * that produces the same tag where the image runs its own udev.
     */
    suspend fun ignoreVgemForMutter(name: String): String? {
        // Where the node actually is, and what it actually is: the container's own
        // /dev/dri. /sys/class/drm is empty inside this container, and the host has no
        // vgem at all (his 23:59 dump: "the host reports no vgem render node · host
        // said: (nothing)" while /dev/dri/renderD128 was there and mutter took it). So
        // the node is stat'ed where it lives, its major:minor comes from stat, and the
        // udev entry is written and read back.
        val script = """
mkdir -p /run/udev/data 2>/dev/null
for d in /dev/dri/renderD*; do
  [ -e "${'$'}d" ] || continue
  st=${'$'}(stat -c '%t:%T %a %u:%g' "${'$'}d" 2>/dev/null)
  [ -n "${'$'}st" ] || { echo "NOSTAT=${'$'}d"; continue; }
  hm=${'$'}{st%%:*}
  rest=${'$'}{st#*:}
  hn=${'$'}{rest%% *}
  maj=${'$'}((0x${'$'}hm))
  min=${'$'}((0x${'$'}hn))
  f=/run/udev/data/c${'$'}maj:${'$'}min
  if [ -f "${'$'}f" ] && grep -qx 'T:mutter-device-ignore' "${'$'}f" 2>/dev/null; then
    echo "ALREADY=${'$'}d STAT=${'$'}st DEV=${'$'}maj:${'$'}min FILE=${'$'}f"
  else
    printf 'T:mutter-device-ignore\n' >> "${'$'}f" 2>/dev/null && echo "TAGGED=${'$'}d STAT=${'$'}st DEV=${'$'}maj:${'$'}min FILE=${'$'}f"
  fi
  echo "READBACK=${'$'}d ${'$'}f ${'$'}(cat "${'$'}f" 2>/dev/null | tr '\n' ' ')"
done
printf 'ACTION=="add|change", SUBSYSTEM=="drm", TAG+="mutter-device-ignore"\n' > /etc/udev/rules.d/61-distros-ignore-vgem.rules 2>/dev/null && echo "RULE=written"
if command -v udevadm >/dev/null 2>&1 && udevadm control --reload-rules >/dev/null 2>&1; then
  udevadm trigger --subsystem-match=drm >/dev/null 2>&1 && echo "UDEVADM=reloaded"
fi
echo "DEV_DRI=${'$'}(ls /dev/dri 2>/dev/null | tr '\n' ' ')"
echo "UDEV_DATA=${'$'}(ls /run/udev/data 2>/dev/null | tr '\n' ' ')"
"""
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray())
        val out = runCatching {
            Shell.su(
                "${Ds.BIN} --name='$name' run 'echo $encoded | base64 -d > /tmp/.distros-vgem.sh && " +
                    "chmod 700 /tmp/.distros-vgem.sh && sh /tmp/.distros-vgem.sh 2>&1'",
                40_000,
            ).output
        }.getOrDefault("")
        val said = out.lines().map { it.trim() }.filter { it.isNotBlank() }
        val tagged = said.filter { it.startsWith("TAGGED=") || it.startsWith("ALREADY=") }
        val readback = said.filter { it.startsWith("READBACK=") }
        val note = if (tagged.isNotEmpty())
            "mutter is told to ignore " + tagged.joinToString(", ") { it.substringAfter("=").substringBefore(" STAT=") } +
                " with the udev tag mutter-device-ignore (" + tagged.joinToString(", ") { it.substringAfter("FILE=") } +
                "), so it has no DRM device and takes its surfaceless renderer"
        else null
        Journal.record(
            "vgem and mutter in '$name'",
            if (tagged.isNotEmpty()) 0 else 1,
            (note ?: "no render node was tagged") +
                " · " + said.joinToString(" · "),
        )
        return note
    }

    /**
     * mutter's own account of the device it took.
     *
     * These are g_message lines from the native backend and the renderer: which
     * renderer it created and for which device ("Created surfaceless renderer for
     * '/dev/dri/card1'"), which GPU it made primary, whether a device was skipped,
     * and the GBM format it chose. They are read from the desktop's log in the
     * container rather than from the card's twenty-line tail, because mutter says
     * them in its first seconds and the tail is long past them by the time the card
     * is written. That way "which device did the compositor use" comes from the
     * compositor, not from the absence of an error.
     */
    suspend fun rendererEvidence(name: String): String? {
        val script = """
grep -aE 'Created .*renderer|selected as primary|Ignoring DRM device|Using GBM format|Failed to initialize accelerated|surfaceless|Added device|EGL platform' /tmp/zygone-desktop.log 2>/dev/null | tail -n 8
"""
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray())
        val out = runCatching {
            Shell.su(
                "${Ds.BIN} --name='$name' run 'echo $encoded | base64 -d > /tmp/zygone-evidence.sh && " +
                    "sh /tmp/zygone-evidence.sh 2>&1'",
                30_000,
            ).output
        }.getOrNull() ?: return null
        val hits = out.lines().map { it.trim() }.filter { it.isNotBlank() }
            .map { raw ->
                val l = raw.removePrefix("** Message: ")
                if (l.length > 15 && l[2] == ':' && l[5] == ':') l.substringAfter(": ") else l
            }
            .distinct()
            .take(6)
        return hits.joinToString("; ").ifBlank { null }
    }

    /** What the last launch actually used for a container, for the card. */
    val lastRenderer = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** What a GL client in the desktop's own environment reported, for the card. */
    val lastRendererSaid = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** Whether the desktop's account could open the container's DRM nodes. */
    val lastDriNote = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * Keys zygone's own env file may carry that this app decides instead.
     *
     * zygone writes /run/zygone/env for the desktops it supports, several of which are
     * X11 or software-rendered. Carrying those keys into a Wayland launch overrode this
     * app's own resolution silently.
     */
    private val ZYGONE_ENV_DROPPED = setOf(
        "GALLIUM_DRIVER",
        "MESA_LOADER_DRIVER_OVERRIDE",
        "VTEST_SOCKET_NAME",
        "LIBGL_ALWAYS_SOFTWARE",
        "GSK_RENDERER",
        "DISPLAY",
        "XAUTHORITY",
    )

    /** The binary a desktop id names, from the recipes: "gnome" -> "gnome-shell". */
    fun recipeBinary(id: String): String? =
        RECIPES.firstOrNull { it.id == id }?.path?.substringAfterLast('/')

    /**
     * The account a graphical session has to run as, created if the image has none.
     *
     * GNOME cannot run as root: gnome-shell asks logind for a session for uid 0 and
     * gets NoSuchUser, its state machine never starts, and the shell comes up with
     * no window at all while zygone waits for a desktop that will never connect.
     * phosh is in front of the same wall. So the session runs as a real account:
     * an existing one if the image has one, else one made here with the Android
     * groups a container needs (aid_inet for sockets, droidspaces-gpu when the
     * image has that group).
     */
    suspend fun ensureDesktopUser(name: String): String? {
        val accounts = runCatching { DesktopAccountProbe.read(name) }.getOrNull()
        val real = accounts?.regular
            ?.filter { it.shell.isNotBlank() && !it.shell.contains("nologin") && !it.shell.endsWith("/false") }
            ?.sortedBy { it.uid }
            .orEmpty()
        val existing = real.firstOrNull { it.ownsFiles } ?: real.firstOrNull()
        if (existing != null) {
            Journal.record("desktop account in '$name'", 0, "using the image's own ${existing.name} (uid ${existing.uid})")
            return existing.name
        }
        val groups = listOf("aid_inet", "aid_net_raw", "droidspaces-gpu").filter { g ->
            Shell.su("${Ds.BIN} --name='$name' run 'getent group $g >/dev/null 2>&1 && echo yes'", 20_000)
                .output.contains("yes")
        }
        val g = if (groups.isEmpty()) "" else "-G " + groups.joinToString(",")
        // useradd on the Debian/Arch/Fedora side, adduser on Alpine and BusyBox. Both
        // are tried rather than one guessed from the container's name.
        val script = "id -u distros >/dev/null 2>&1 || useradd -m -s /bin/bash $g distros 2>&1 || " +
            "adduser -D -s /bin/sh $g distros 2>&1; id -u distros 2>/dev/null; getent passwd distros | cut -d: -f6"
        val out = Shell.su("${Ds.BIN} --name='$name' run '$script'", 60_000).output
        val made = out.lines().any { it.trim().toIntOrNull() != null }
        Journal.record(
            "desktop account in '$name'",
            if (made) 0 else 1,
            if (made) "created distros" + (if (groups.isEmpty()) "" else " in groups " + groups.joinToString(","))
            else "could not create an account: " + out.take(300),
        )
        return if (made) "distros" else null
    }

    /**
     * The one line in the desktop's log that explains a session that started and
     * drew nothing, when there is one.
     *
     * gnome-shell as root logs "Could not get a proxy for user 0 ... User ID 0 is not
     * logged in or lingering" and then "Failed to start state machine", and stays
     * alive: nothing exits, so the launch reports a timeout while the reason sits in
     * the log. This reads it.
     */
    suspend fun diagnosis(name: String): String? {
        val log = runCatching { logTail(name, 200) }.getOrDefault("")
        if (log.isBlank()) return null
        val lines = log.lines()
        val logind = lines.firstOrNull { it.contains("NoSuchUser") || it.contains("is not logged in or lingering") }
        val machine = lines.firstOrNull { it.contains("Failed to start state machine") }
        if (logind == null && machine == null) return null
        val uid = Regex("user ([0-9]+)").find(logind ?: "")?.groupValues?.get(1)
        return "The session started but could not get a logind session" +
            (if (uid != null) " for uid $uid" else "") +
            (if (uid == "0") ", which is root" else "") +
            ", so it never finished coming up and no window reached zygone." +
            (if (logind != null) "\n\nThe shell said: " + logind.trim() else "") +
            (if (machine != null) "\n" + machine.trim() else "") +
            "\n\nA Wayland session needs a real user account; GNOME and phosh do not work as root."
    }

    /**
     * What a desktop's session calls itself.
     *
     * XDG_CURRENT_DESKTOP is what libgnome-desktop, gnome-control-center and half the
     * GNOME stack read before they will run; KDE reads it too. Set from the desktop
     * this launch actually starts, so it cannot disagree with the binary.
     */
    fun sessionIdentity(label: String): List<Pair<String, String>> = when (label) {
        "GNOME" -> listOf(
            "XDG_CURRENT_DESKTOP" to "GNOME",
            "XDG_SESSION_DESKTOP" to "gnome",
            "DESKTOP_SESSION" to "gnome",
        )
        "Phosh" -> listOf(
            "XDG_CURRENT_DESKTOP" to "Phosh",
            "XDG_SESSION_DESKTOP" to "phosh",
            "DESKTOP_SESSION" to "phosh",
        )
        "Plasma Mobile" -> listOf(
            "XDG_CURRENT_DESKTOP" to "KDE",
            "XDG_SESSION_DESKTOP" to "plasma-mobile",
            "DESKTOP_SESSION" to "plasmamobile",
        )
        "Plasma" -> listOf(
            "XDG_CURRENT_DESKTOP" to "KDE",
            "XDG_SESSION_DESKTOP" to "plasma",
            "DESKTOP_SESSION" to "plasma",
        )
        "XFCE" -> listOf(
            "XDG_CURRENT_DESKTOP" to "XFCE",
            "XDG_SESSION_DESKTOP" to "xfce",
            "DESKTOP_SESSION" to "xfce",
        )
        "sway", "labwc", "cage", "Weston" -> listOf(
            "XDG_CURRENT_DESKTOP" to label,
            "XDG_SESSION_DESKTOP" to label.lowercase(),
            "DESKTOP_SESSION" to label.lowercase(),
        )
        else -> emptyList()
    }

    /**
     * Whether this container can give a process a real logind session.
     *
     * gnome-shell needs one: as root it asks logind for uid 0, gets NoSuchUser and
     * never finishes coming up. Running as a user is not enough either, because
     * Droidspaces' --user is an exec, not a login: no PAM, no session. `su -l` is the
     * lightest thing that runs pam_systemd, so what matters is that su is there, that
     * PAM is what it uses, and that logind is up to accept the session.
     */
    suspend fun pamSessionProbe(name: String): PamSession {
        val out = Shell.su(
            "${Ds.BIN} --name='$name' run '" +
                "command -v su 2>/dev/null; " +
                "ls /usr/lib/security/pam_systemd.so /lib/security/pam_systemd.so /usr/lib64/security/pam_systemd.so 2>/dev/null | head -n 1; " +
                "grep -l pam_systemd /etc/pam.d/system-auth /etc/pam.d/su /etc/pam.d/common-session 2>/dev/null | head -n 1; " +
                "command -v loginctl 2>/dev/null; " +
                "systemctl is-active systemd-logind 2>/dev/null'",
            30_000,
        ).output.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val su = out.firstOrNull { it == "su" || it.endsWith("/su") }
        val pamModule = out.firstOrNull { it.endsWith("pam_systemd.so") }
        val pamConf = out.firstOrNull { it.startsWith("/etc/pam.d/") }
        val loginctl = out.firstOrNull { it == "loginctl" || it.endsWith("/loginctl") }
        val logind = out.firstOrNull { it == "active" || it == "inactive" || it == "failed" }
        return PamSession(su, pamModule, pamConf, loginctl, logind)
    }

    data class PamSession(
        val su: String?,
        val pamModule: String?,
        val pamConfig: String?,
        val loginctl: String?,
        val logindState: String?,
    ) {
        /** su plus pam_systemd plus a live logind: a session is what the launch gets. */
        val usable: Boolean get() = su != null && (pamModule != null || pamConfig != null) && logindState == "active"

        val why: String
            get() = when {
                su == null -> "the container has no su, so nothing here can start a PAM session"
                pamModule == null && pamConfig == null -> "su is there, but PAM in this image does not load pam_systemd, so su would not create a logind session"
                logindState != "active" -> "systemd-logind is ${logindState ?: "not answering"} in the container, so a session cannot be registered"
                else -> "su -l creates a logind session here"
            }
    }

    /** How many sessions logind has for this container, asked after a launch. */
    suspend fun sessionCount(name: String): Int? {
        val out = Shell.su(
            "${Ds.BIN} --name='$name' run 'loginctl list-sessions --no-legend 2>/dev/null | wc -l'",
            25_000,
        ).output
        return out.lines().map { it.trim() }.lastOrNull { it.toIntOrNull() != null }?.toIntOrNull()
    }

    suspend fun units(name: String): List<String> =
        Shell.su("${Ds.BIN} --name='$name' run 'ls /etc/systemd/system/zygone-* 2>/dev/null'", 25_000)
            .output.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() && it.contains("zygone-") }

    /**
     * The image's own `desktop` command. The owner starts a distro's GUI with
     * exactly that, typed in the distro's terminal, so when it is there it wins
     * over anything this app would assemble.
     */
    suspend fun desktopCommand(name: String): String? {
        val found = Shell.su(
            "${Ds.BIN} --name='$name' run 'command -v desktop 2>/dev/null; ls /usr/local/bin/desktop /usr/bin/desktop 2>/dev/null'",
            25_000,
        ).output.lines().map { it.trim() }.firstOrNull { it.startsWith("/") }
        return found
    }

    /** Everything the probe looks for, in the order it looks, for the message
     * that says a container has no desktop at all. */
    val LOOKED_FOR: List<String> =
        listOf("/usr/local/bin/phoc", "/usr/bin/phoc") + RECIPES.map { it.path }

    /**
     * Finds the desktop this container actually has, in the order that matters:
     * the image's own `desktop` command first, then the standard session starters
     * in zygone's own preference order, then an image's private script. The user
     * comes from the container's own account list, so it is the same account the
     * picker shows, and root is as valid a choice as any other.
     */
    /**
     * Every desktop this container has, not just the first. One is started as it is;
     * more than one is a question for the person, because starting the wrong one
     * looks like a failure and costs a whole launch.
     */
    suspend fun detect(name: String): List<Found> {
        val user = runCatching { DesktopAccountProbe.read(name).suggested }.getOrNull()
            ?: if (Shell.su("${Ds.BIN} --name='$name' run 'id -u aux >/dev/null 2>&1'", 20_000).ok) "aux" else "root"
        val found = mutableListOf<Found>()

        // Phosh: the compositor itself, with the flags its own session uses. phoc is
        // the desktop here, not a wrapper around it.
        val phoc = Shell.su(
            "${Ds.BIN} --name='$name' run 'test -x /usr/bin/phoc && test -f /usr/share/phosh/phoc.ini && " +
                "command -v start-phosh >/dev/null 2>&1 && echo yes'",
            20_000,
        ).output.contains("yes")
        if (phoc) {
            found += Found(
                "phosh",
                "Phosh",
                Plan(
                    command = "/usr/bin/phoc",
                    user = user,
                    foundBy = "the image's Phosh, phoc with its own ini",
                    label = "Phosh",
                    args = "-S --no-xwayland -C /usr/share/phosh/phoc.ini -E start-phosh",
                    env = mapOf("XDG_CURRENT_DESKTOP" to "Phosh:GNOME"),
                    wlroots = true,
                ),
            )
        }

        for (recipe in RECIPES) {
            if (found.any { it.id == recipe.id }) continue
            val base = recipe.path.substringAfterLast('/')
            val onPath = Shell.su(
                "${Ds.BIN} --name='$name' run 'command -v $base 2>/dev/null'",
                20_000,
            ).output.lines().map { it.trim() }.firstOrNull { it.startsWith("/") }
            var path: String? = onPath
            if (path == null) {
                for (dir in BIN_DIRS) {
                    val candidate = "$dir/$base"
                    if (Shell.su("${Ds.BIN} --name='$name' run 'test -x $candidate'", 20_000).ok) {
                        path = candidate
                        break
                    }
                }
            }
            if (path != null) {
                found += Found(
                    recipe.id,
                    recipe.label,
                    Plan(
                        command = path,
                        user = user,
                        foundBy = "the image's ${recipe.label}, $path",
                        label = recipe.label,
                        // GNOME's nested flag is a build option, not a promise: on a
                        // Debian image gnome-shell answers "Unknown option --nested"
                        // and exits in six seconds. So this binary is asked.
                        args = if (recipe.id == "gnome") gnomeArgs(name, path) else recipe.args,
                        env = recipe.env,
                        wlroots = recipe.wlroots,
                        needsGles2 = recipe.needsGles2,
                    ),
                )
            }
        }
        return found
    }

    suspend fun discover(name: String): Plan {
        // The account the picker would offer: a real account whose home holds files,
        // else the lowest uid, else root. Root is a first-class desktop user here; the
        // only thing that used to refuse it was the image's own `desktop` script, which
        // this app does not call.
        val user = runCatching { DesktopAccountProbe.read(name).suggested }.getOrNull()
            ?: if (Shell.su("${Ds.BIN} --name='$name' run 'id -u aux >/dev/null 2>&1'", 20_000).ok) "aux" else "root"

        // Phosh, started the way the image's own `desktop` script started it: the
        // script's last line is `exec dbus-run-session -- phoc -S --no-xwayland
        // -C /usr/share/phosh/phoc.ini -E start-phosh`. phoc is the compositor, so
        // the app runs phoc itself, with those flags, and composes the environment
        // the script used to set up.
        val phoc = Shell.su(
            "${Ds.BIN} --name='$name' run 'test -x /usr/bin/phoc && test -f /usr/share/phosh/phoc.ini && " +
                "command -v start-phosh >/dev/null 2>&1 && echo yes'",
            20_000,
        ).output.contains("yes")
        if (phoc) {
            return Plan(
                command = "/usr/bin/phoc",
                user = user,
                foundBy = "the image's Phosh, phoc with its own ini",
                label = "Phosh",
                args = "-S --no-xwayland -C /usr/share/phosh/phoc.ini -E start-phosh",
            )
        }
        // PATH first, then the absolute path: a distro that puts its session
        // somewhere other than /usr/bin is still found, and the answer says which
        // way it was found.
        for (recipe in RECIPES) {
            val base = recipe.path.substringAfterLast('/')
            val onPath = Shell.su(
                "${Ds.BIN} --name='$name' run 'command -v $base 2>/dev/null'",
                20_000,
            ).output.lines().map { it.trim() }.firstOrNull { it.startsWith("/") }
            if (onPath != null) {
                return Plan(onPath, user, "the image's ${recipe.label}, on PATH as $onPath", recipe.label)
            }
            for (dir in BIN_DIRS) {
                val path = "$dir/$base"
                if (Shell.su("${Ds.BIN} --name='$name' run 'test -x $path'", 20_000).ok) {
                    return Plan(path, user, "the image's ${recipe.label}, $path", recipe.label)
                }
            }
        }
        for (script in SCRIPTS) {
            val base = script.substringAfterLast('/')
            val onPath = Shell.su(
                "${Ds.BIN} --name='$name' run 'command -v $base 2>/dev/null'",
                20_000,
            ).output.lines().map { it.trim() }.firstOrNull { it.startsWith("/") }
            if (onPath != null) {
                return Plan(onPath, user, "the image's own $onPath, on PATH", "script")
            }
            if (Shell.su("${Ds.BIN} --name='$name' run 'test -x $script'", 20_000).ok) {
                return Plan(script, user, "the image's own $script", "script")
            }
        }
        return Plan(null, user, "nothing found")
    }

    /**
     * The variables zygone publishes for the guest, read out of its own file and
     * exported by the app. The file carries WAYLAND_DISPLAY and whatever else the
     * daemon decided; sourcing it from a script was the old way of getting them.
     */
    suspend fun zygoneEnv(name: String): Map<String, String> {
        val r = Shell.su("${Ds.BIN} --name='$name' run 'cat /run/zygone/env 2>/dev/null'", 20_000)
        if (!r.ok) return emptyMap()
        return r.output.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains("=") }
            .associate { it.substringBefore("=").trim() to it.substringAfter("=").trim().trim('"').trim('\'') }
    }

    /**
     * The image's own `desktop` command, started the way it insists on.
     *
     * From the image itself (ZygOS-DroidSpaces v0.4.0): /usr/local/bin/desktop is
     * a POSIX shell script that refuses to run as root and tells you to use
     * `su aux -c desktop`; it does not set HOME, so HOME must be /home/aux before
     * it is called or gnome-keyring, dconf and xdg-user-dirs break; it sources
     * /run/zygone/env for WAYLAND_DISPLAY and exits 1 without it; it probes
     * XDG_RUNTIME_DIR itself; it needs /dev/shm writable; and it ends with
     * `exec dbus-run-session -- phoc -S --no-xwayland -C /usr/share/phosh/phoc.ini
     * -E start-phosh`, so the process it becomes is phoc, and when it exits the
     * desktop is over.
     *
     * A second copy does not help: it fails on the socket and the Xwayland bind.
     * So one is started, its pid is kept, and the caller watches that.
     */
    /**
     * Ends a desktop left running in the container.
     *
     * A desktop holds the socket it connected to. A launch runs zygone stop and
     * then daemon, which makes a new /data/local/zygone/guest/wayland-0 and
     * unlinks the old one, so a desktop from an earlier session can never connect
     * again: it is an orphan, and waiting for it is waiting for nothing.
     */
    suspend fun stopExisting(name: String): String {
        val out = Shell.su(
            "${Ds.BIN} --name='$name' run 'pid=\$(cat /tmp/zygone-desktop.pid 2>/dev/null); " +
                "if [ -n \"\$pid\" ] && kill -0 \"\$pid\" 2>/dev/null; then " +
                "kill \"\$pid\" 2>/dev/null; sleep 1; kill -9 \"\$pid\" 2>/dev/null; echo killed \$pid; " +
                "else echo none; fi'",
            30_000,
        ).output
        return out.trim()
    }

    /**
     * The uid the desktop really runs as, asked through the same wrapper that
     * started it. A switch that silently fell back to root is the difference
     * between "as aux" and the truth, and the journal has to show the truth.
     */
    /** A uid inside the container, or the fact that the container did not answer. */
    data class Uid(val value: String, val answered: Boolean)

    suspend fun effectiveUid(name: String, user: String): String =
        effectiveUidAnswer(name, user).value

    /**
     * The desktop account's uid, and whether that is an answer at all.
     *
     * An empty string used to mean both "the container said nothing" and "the
     * command printed nothing", and the launch read the second as "the user switch
     * did not take". A torn-down or unresponsive container is not a bad account.
     */
    suspend fun effectiveUidAnswer(name: String, user: String): Uid {
        val arg = if (user == "root" || user.isBlank()) "" else "--user=$user "
        val out = Shell.su("${Ds.BIN} --name='$name' ${arg}run 'id -u'", 20_000)
        val v = out.output.lines().lastOrNull { it.isNotBlank() }?.trim().orEmpty()
        return Uid(v, !out.timedOut && v.isNotEmpty())
    }

    /**
     * What the desktop's own process left behind when it ended: the exit code, the
     * signal if it was one, and when.
     *
     * The starter writes this file, so a compositor that dies without a word still
     * has an answer that is not "dead".
     */
    suspend fun desktopExit(name: String): String? {
        val out = Shell.su(
            "${Ds.BIN} --name='$name' run 'cat /tmp/zygone-desktop.exit 2>/dev/null | tr \"\\n\" \" \"'",
            20_000,
        ).output.trim()
        return out.ifBlank { null }
    }

    /**
     * The socket fds the desktop's own processes hold, with their inodes.
     *
     * This is how the fd in mesa's "lost connection to rendering server on 8" is
     * matched to a real socket: the devkit's fd table, listed while it is alive.
     */
    suspend fun desktopClientSockets(name: String): String? {
        val script = """
for p in ${'$'}(ps -A -o pid=,comm= 2>/dev/null | awk '${'$'}2 == "mutter-devkit" || ${'$'}2 == "gnome-shell" {print ${'$'}1}'); do
  comm=${'$'}(cat /proc/${'$'}p/comm 2>/dev/null)
  fds=${'$'}(ls -l /proc/${'$'}p/fd 2>/dev/null | sed -n 's/.* \([0-9][0-9]*\) -> socket:\[\([0-9][0-9]*\)\].*/fd=/p' | tr '
' ' ')
  echo "pid ${'$'}p (${'$'}comm): ${'$'}fds"
done
"""
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray())
        val out = Shell.su(
            "${Ds.BIN} --name='$name' run 'echo $encoded | base64 -d > /tmp/.distros-fds.sh && sh /tmp/.distros-fds.sh 2>&1'",
            25_000,
        ).output.trim()
        return out.ifBlank { null }
    }

    /** Whether the image's desktop is still the process it became. */
    suspend fun alivePid(name: String): Boolean {
        val out = Shell.su(
            "${Ds.BIN} --name='$name' run 'kill -0 \$(cat /tmp/zygone-desktop.pid 2>/dev/null) 2>/dev/null && echo alive || echo dead'",
            20_000,
        ).output
        return out.contains("alive")
    }

    /** The lines of zygone's env file exactly as zygone wrote them. */
    suspend fun zygoneEnvLines(name: String): List<String> =
        Shell.su("${Ds.BIN} --name='$name' run 'cat /run/zygone/env 2>/dev/null'", 20_000)
            .output.lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }

    /**
     * Everything the desktop owns belongs to the desktop's user.
     *
     * His rule: the desktop runs as the configured user, and root is only for what
     * genuinely needs it. A root-owned file in that user's home or cache is a fault,
     * and it is also a candidate cause of the phosh abort: the failing loader binds
     * ~/.cache/glycin and ~/.cache/fontconfig, and cannot use them if they are not
     * that user's.
     *
     * Returns what was found, so the launch note says whether ownership was ever a
     * problem rather than the app silently repairing it.
     */
    /** The desktop user's home and runtime directory, asked inside the container. */
    suspend fun homeAndRuntime(name: String, user: String): Pair<String, String> {
        val uid = Shell.su("${Ds.BIN} --name='$name' run 'id -u $user 2>/dev/null'", 20_000)
            .output.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && it.all(Char::isDigit) }
        val home = Shell.su("${Ds.BIN} --name='$name' run 'getent passwd $user 2>/dev/null | cut -d: -f6'", 20_000)
            .output.lines().map { it.trim() }.firstOrNull { it.startsWith("/") } ?: "/root"
        return home to "/run/user/${uid ?: "0"}"
    }

    suspend fun ownUserPaths(name: String, user: String, home: String, runtime: String): String {
        // Root and a regular account take the same path through here. Root needs it as
        // much as anyone: /run/user/0 has to exist, be 700 and be root's before a
        // compositor will start, and root's own caches have to be root's.
        val userArg = if (user == "root") "" else "--user=$user "
        // Made by the user, so they are the user's from the start.
        Shell.su(
            "${Ds.BIN} --name='$name' ${userArg}run 'mkdir -p \"$home/.cache/glycin\" \"$home/.cache/fontconfig\" \"$home/.config\" \"$home/.local/share\" 2>/dev/null; true'",
            25_000,
        )
        // Then anything already there that root left behind is handed over, including
        // the runtime dir and this app's own files in /tmp.
        // A file in this user's home that another account owns is a fault for root too
        // (something ran as root in a home it did not own). The scan is skipped only
        // when root is the owner, where every root-owned file is correct.
        val scan = if (user == "root") ""
        else "left=\$(find \"$home\" -maxdepth 3 ! -user $user 2>/dev/null | head -n 5); " +
            "if [ -n \"\$left\" ]; then echo __NOTOWNED__; echo \"\$left\"; fi; "
        val repair = Shell.su(
            "${Ds.BIN} --name='$name' run 'chown -R $user \"$home/.cache\" \"$home/.config\" \"$home/.local\" 2>/dev/null; " +
                "chown $user $runtime 2>/dev/null; chmod 700 $runtime 2>/dev/null; " +
                "chown $user /tmp/zygone-desktop.sh /tmp/zygone-start.sh /tmp/zygone-desktop.log /tmp/zygone-desktop.pid 2>/dev/null; " +
                scan + "true'",
            40_000,
        ).output
        val leftovers = repair.lines().dropWhile { !it.contains("__NOTOWNED__") }.drop(1)
            .map { it.trim() }.filter { it.isNotBlank() }
        Journal.record(
            "desktop paths for '$name' owned by $user",
            0,
            when {
                user == "root" -> "the desktop runs as root, so $home and $runtime are root's"
                leftovers.isEmpty() -> "nothing in $home belonged to another account"
                else -> "handed these back to $user: " + leftovers.joinToString(", ")
            },
        )
        return if (leftovers.isEmpty()) "" else
            "These belonged to another account in $home and are now $user's: " + leftovers.joinToString(", ")
    }

    /** What the loader needs, and what stopped it, for one account. */
    data class LoaderProbe(
        val cacheWritable: Boolean,
        val bwrap: Boolean?,
        val detail: String,
    )

    /**
     * The two candidate causes of the phosh abort, told apart instead of both being
     * patched blindly: can this account write the cache the glycin loader binds
     * (~/.cache/glycin, ~/.cache/fontconfig), and can bwrap make a namespace here as
     * this account. A cache that cannot be written is ownership; a bwrap that cannot
     * unshare is the sandbox itself. Both are asked as the account that will run the
     * desktop, so root and a regular account get the same treatment.
     */
    suspend fun probeLoader(name: String, user: String, home: String): LoaderProbe {
        val userArg = if (user == "root") "" else "--user=$user "
        val out = Shell.su(
            "${Ds.BIN} --name='$name' ${userArg}run 'mkdir -p \"$home/.cache/glycin\" \"$home/.cache/fontconfig\" 2>/dev/null && " +
                "touch \"$home/.cache/glycin/.probe\" 2>/dev/null && echo __CACHEOK__ || echo __CACHEFAIL__; " +
                // By absolute path, not by PATH: under a non-login run the PATH can miss
                // /usr/bin, and "bwrap not installed" was reported for a container where
                // bwrap was there and glycin was running it.
                "B=; for p in /usr/bin/bwrap /bin/bwrap /usr/local/bin/bwrap /usr/sbin/bwrap; do " +
                "[ -x \"\$p\" ] && B=\$p && break; done; " +
                "[ -n \"\$B\" ] || B=\$(command -v bwrap 2>/dev/null); " +
                "if [ -z \"\$B\" ]; then echo __NOBWRAP__; exit 0; fi; echo __BWRAP__\$B; " +
                "\"\$B\" --unshare-all --dev-bind / / true >/tmp/bwrap-probe.log 2>&1; echo \"__RC__\$?\"; " +
                "head -n 3 /tmp/bwrap-probe.log; " +
                "unshare -U true >/tmp/unshare-probe.log 2>&1; echo \"__URC__\$?\"; " +
                "head -n 2 /tmp/unshare-probe.log'",
            40_000,
        ).output
        val cacheOk = out.contains("__CACHEOK__")
        val bwrapPath = out.lines().map { it.trim() }.firstOrNull { it.startsWith("__BWRAP__") }
            ?.removePrefix("__BWRAP__").orEmpty()
        val rc = Regex("__RC__([0-9]+)").find(out)?.groupValues?.get(1)?.toIntOrNull()
        // The plain user-namespace call on its own, so the journal says whether the
        // kernel refuses the namespace or bwrap fails for its own reasons.
        val unshareRc = Regex("__URC__([0-9]+)").find(out)?.groupValues?.get(1)?.toIntOrNull()
        val bwrap = if (out.contains("__NOBWRAP__")) null else rc?.let { it == 0 }
        var why = out.lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("__") }.joinToString(" ").take(240)
        if (unshareRc != null) {
            why = (why + " · unshare -U " + if (unshareRc == 0) "works" else "fails with $unshareRc").take(300)
        }
        if (bwrap == false) {
            // The kernel first, because nothing in the container can change it: without
            // CONFIG_USER_NS there is no user namespace to unshare, and no Droidspaces
            // setting (allow_sandboxing, privileged=full) can supply one.
            val facts = runCatching { Kernel.facts() }.getOrNull()
            if (facts?.userNamespaces == false) {
                why = (why + " — this phone's kernel has no CONFIG_USER_NS: it cannot create a user " +
                    "namespace at all, so bwrap cannot work in any container here. That is a missing " +
                    "kernel feature, not a setting. The image and web sandboxes are off for this " +
                    "desktop because of it. A kernel built with CONFIG_USER_NS, devtmpfs, " +
                    "CONFIG_MACVLAN and IPv6 NAT would remove this and the network limits.").take(600)
                Journal.record(
                    "sandbox unavailable for '$name': the kernel has no CONFIG_USER_NS",
                    1,
                    "GLYCIN_DISABLE_SANDBOX and WEBKIT_DISABLE_SANDBOX_THIS_IS_DANGEROUS are set for this " +
                        "desktop only, and only because of that; nothing inside the container can change it",
                )
                return LoaderProbe(cacheOk, bwrap, why)
            }
            // allow_sandboxing only matters when Droidspaces installs its seccomp
            // filter at all. ds_seccomp_apply_minimal() returns before adding any rule
            // when privileged_mask has DS_PRIV_NOSEC (src/security/seccomp.c), and
            // privileged=full is DS_PRIV_FULL 0xFF, which includes it
            // (src/include/droidspaces.h, src/config/parse.c). So with privileged=full
            // the filter that would EPERM unshare(CLONE_NEWUSER) is never installed,
            // and the setting is inert rather than the cause.
            val cfg = runCatching { Ds.config(name) }.getOrDefault(emptyMap())
            val priv = (cfg["privileged"] ?: "").lowercase()
            val filterInstalled = !(priv.contains("full") || priv.contains("noseccomp"))
            val allowed = cfg["allow_sandboxing"]
            why = when {
                !filterInstalled -> (why + " — privileged=${cfg["privileged"]} includes noseccomp, so " +
                    "Droidspaces installs no seccomp filter here and allow_sandboxing=${allowed ?: "unset"} " +
                    "plays no part in this").take(420)
                allowed == "0" || allowed == "false" -> (why + " — allow_sandboxing=$allowed installs the " +
                    "seccomp filter that returns EPERM for unshare(CLONE_NEWUSER) and clone(CLONE_NEWUSER)").take(420)
                else -> why
            }
        }
        Journal.record(
            "loader probe for '$name' as $user",
            if (cacheOk && bwrap != false) 0 else 1,
            "cache " + (if (cacheOk) "writable" else "NOT writable") + " · bwrap" +
                (if (bwrapPath.isNotBlank()) " at $bwrapPath" else "") + " " +
                when (bwrap) {
                    true -> "works"
                    false -> "cannot unshare (exit $rc) " + why
                    null -> "not installed"
                },
        )
        return LoaderProbe(cacheOk, bwrap, why)
    }

    /**
     * sudo for the desktop's own account.
     *
     * The accounts these images create have no password, so a sudo that asks for one
     * is a sudo that cannot be used: the entry is NOPASSWD, which is what a container
     * account with no password can have anyway. Everything is verified rather than
     * assumed: visudo -c parses the file, and `sudo -n true` is run as the account.
     */
    suspend fun ensureSudo(name: String, user: String): String? {
        if (user == "root") return null

        suspend fun run(script: String, timeoutMs: Long = 60_000): ShellResult =
            Shell.su("${Ds.BIN} --name='$name' run '$script'", timeoutMs)

        /** Writes a script into the container and runs it by name: none of it is
         * interpolated into a host shell string. */
        suspend fun putScript(path: String, body: String): Boolean {
            val encoded = java.util.Base64.getEncoder().encodeToString(body.toByteArray())
            return run("echo $encoded | base64 -d > $path; chmod 700 $path", 40_000).ok
        }

        // sudo is the image's to ship. The app does not install packages: no network,
        // no package manager, nothing changed in a container that lacks it.
        if (!run("command -v sudo >/dev/null 2>&1 && echo yes || echo no", 40_000).output.contains("yes")) {
            // A note in the log, not a problem on the screen: an image without sudo is
            // a fact about the image, the launch carries on, and nothing is changed.
            Journal.record(
                "sudo for '$name' as $user",
                0,
                "this image does not ship sudo, so no sudoers entry was written and nothing was changed",
            )
            return null
        }

        // The account, the groups, and the entry, then the proof: visudo parses the
        // file, and `sudo -n true` runs as the account.
        val sudoers = """
#!/bin/sh
u="$user"
file=/etc/sudoers.d/90-distros-"${'$'}u"
for g in wheel sudo; do
  if getent group "${'$'}g" >/dev/null 2>&1; then
    addgroup "${'$'}u" "${'$'}g" 2>/dev/null || usermod -aG "${'$'}g" "${'$'}u" 2>/dev/null || true
  fi
done
mkdir -p /etc/sudoers.d
printf '%s ALL=(ALL) NOPASSWD: ALL\n' "${'$'}u" > "${'$'}file"
chmod 0440 "${'$'}file"
if visudo -cf "${'$'}file" >/dev/null 2>&1; then echo FILE=yes; else echo FILE=no; fi
if su "${'$'}u" -c 'sudo -n true' >/dev/null 2>&1; then echo RUNS=yes; else echo RUNS=no; fi
"""
        if (!putScript("/tmp/.distros-sudo-sudoers.sh", sudoers)) {
            val line = "the sudoers script could not be written inside the container"
            Journal.record("sudo for '$name' as $user", 1, line)
            return "sudo is not set up: $line."
        }
        val r = run("sh /tmp/.distros-sudo-sudoers.sh", 180_000)
        if (r.timedOut) {
            val line = "the sudoers step did not answer within 180 seconds, so whether sudo works is unknown; the file may or may not be in place"
            Journal.record("sudo for '$name' as $user", 1, line)
            return "sudo: $line."
        }
        if (!r.output.contains("FILE=")) {
            val line = "the sudoers step answered nothing usable" +
                (if (r.output.isBlank()) "" else ": " + r.output.take(200).trim())
            Journal.record("sudo for '$name' as $user", 1, line)
            return "sudo: $line."
        }
        val fileOk = r.output.contains("FILE=yes")
        val runs = r.output.contains("RUNS=yes")
        val line = when {
            fileOk && runs -> "sudo works for $user without a password (NOPASSWD entry, visudo parsed it, sudo -n true ran as $user)."
            !fileOk -> "visudo rejected the sudoers entry for $user, so sudo is not set up."
            else -> "the sudoers entry for $user parses, but sudo -n still fails for $user."
        }
        Journal.record("sudo for '$name' as $user", if (fileOk && runs) 0 else 1, line)
        return line
    }

    /**
     * /dev/udmabuf for the desktop user, the same way the GPU node is handled.
     *
     * wlroots' allocator order (render/allocator/allocator.c) makes udmabuf the
     * allocator for the "no DRM fd" case, which is this phone: gbm and drm-dumb need a
     * DRM node, and the shm allocator needs the renderer to advertise DATA_PTR, which
     * the GLES2 renderer does not. So a wlroots desktop here opens /dev/udmabuf, and
     * the node is root-only by default. It is given to the same group the GPU node
     * uses, not to the world: chmod 0666 would hand every process on the phone access
     * to a device that exports memory as dmabufs.
     */
    suspend fun ensureUdmabufAccess(name: String, user: String, gname: String): String? {
        if (user == "root") return null
        val script = """
n=/dev/udmabuf
[ -e "${'$'}n" ] || { echo __NONODE__; exit 0; }
group="$gname"
[ -n "${'$'}group" ] || group=droidspaces-gpu
chown "root:${'$'}group" "${'$'}n" 2>/dev/null || echo __CHOWNFAIL__
chmod 0660 "${'$'}n" 2>/dev/null || echo __CHMODFAIL__
addgroup "$user" "${'$'}group" 2>/dev/null || usermod -aG "${'$'}group" "$user" 2>/dev/null || true
opened=${'$'}(su "$user" -c 'exec 3<>/dev/udmabuf && echo yes' 2>/dev/null)
perms=${'$'}(ls -l "${'$'}n" 2>/dev/null | awk '{print ${'$'}1, ${'$'}3, ${'$'}4}')
echo "OPEN=${'$'}opened PERMS=${'$'}perms"
"""
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray())
        val out = Shell.su(
            "${Ds.BIN} --name='$name' run 'echo $encoded | base64 -d | sh'",
            40_000,
        ).output
        if (out.contains("__NONODE__")) {
            Journal.record(
                "udmabuf for '$name' as $user",
                0,
                "this container has no /dev/udmabuf, so wlroots' allocator will fail there; nothing was changed",
            )
            return null
        }
        val opened = out.contains("OPEN=yes")
        val perms = Regex("PERMS=([^\\n]*)").find(out)?.groupValues?.get(1)?.trim().orEmpty()
        val line = when {
            opened -> "/dev/udmabuf is openable by $user (group $gname, $perms)."
            else -> "$user still cannot open /dev/udmabuf ($perms); wlroots' allocator will fail at that step."
        }
        Journal.record("udmabuf for '$name' as $user", if (opened) 0 else 1, line)
        return line
    }

    /**
     * Whether the desktop user can open the GPU node, and making it so when it cannot.
     *
     * Droidspaces hands the container /dev/mali0 as crw-rw---- root:droidspaces-gpu
     * (gid 786 on his phone). A desktop running as a regular account is neither root
     * nor in that group, so open() returns EACCES and PanVK prints "failed to open
     * kbase device". The fix is the ordinary Unix one, done inside the container
     * before the desktop starts: make sure a group with that gid exists, put the
     * desktop user in it, and then prove it by opening the node as that user.
     */
    /**
     * Makes the container's DRM nodes openable by the desktop's account.
     *
     * Droidspaces mirrors renderD128 as root:droidspaces-gpu 0660 and leaves the
     * primary nodes as root:root 0600, so a non-root session gets "failed to open
     * /dev/dri/card1: Permission denied" and, on a vgem node, "egl: failed to create
     * dri2 screen": no EGL surface, so a nested compositor has no window to put on
     * zygone's socket.
     *
     * card0 IS EXCLUDED ON PURPOSE. card0 is the phone's real display controller
     * (sprd_drm on this device); handing a container access to it is a way to lose the
     * screen. Only the nodes a container needs to render - card1 and up, and every
     * renderD* - are handed to the group.
     */
    suspend fun ensureDriAccess(name: String, user: String): String? {
        if (user == "root") return null
        val script = """
for n in /dev/dri/card* /dev/dri/renderD*; do
  [ -e "${'$'}n" ] || continue
  case "${'$'}n" in
    /dev/dri/card0) echo "SKIP=${'$'}n"; continue ;;
  esac
  gname=droidspaces-gpu
  getent group "${'$'}gname" >/dev/null 2>&1 || addgroup "${'$'}gname" 2>/dev/null || groupadd "${'$'}gname" 2>/dev/null
  chown root:"${'$'}gname" "${'$'}n" 2>/dev/null
  chmod 0660 "${'$'}n" 2>/dev/null
  addgroup "$user" "${'$'}gname" 2>/dev/null || usermod -aG "${'$'}gname" "$user" 2>/dev/null || true
  opened=${'$'}(su "$user" -c "exec 3<>${'$'}n && echo yes" 2>/dev/null)
  echo "NODE=${'$'}n OPEN=${'$'}opened"
done
"""
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray())
        val out = runCatching {
            Shell.su("${Ds.BIN} --name='$name' run 'echo $encoded | base64 -d | sh'", 40_000).output
        }.getOrDefault("")
        val nodes = out.lines().map { it.trim() }.filter { it.startsWith("NODE=") }
        if (nodes.isEmpty()) {
            Journal.record("DRM access for '$name' as $user", 0, "no DRM nodes to hand over")
            return null
        }
        val bad = nodes.filterNot { it.contains("OPEN=yes") }
        val line = if (bad.isEmpty()) {
            "$user can open " + nodes.joinToString(", ") { it.substringAfter("NODE=").substringBefore(" OPEN=") } +
                " (root:droidspaces-gpu 0660; card0 is left alone, it is the phone's own display controller)"
        } else {
            "$user still cannot open " + bad.joinToString(", ") { it.substringAfter("NODE=").substringBefore(" OPEN=") } +
                ", even after handing them to droidspaces-gpu"
        }
        Journal.record("DRM access for '$name' as $user", if (bad.isEmpty()) 0 else 1, line)
        lastDriNote[name] = line
        return line
    }

    suspend fun ensureGpuAccess(name: String, user: String): String? {
        if (user == "root") return null
        val script = """
n=/dev/mali0
[ -e "${'$'}n" ] || { echo __NONODE__; exit 0; }
gid=${'$'}(stat -c %g "${'$'}n" 2>/dev/null)
[ -n "${'$'}gid" ] || { echo __NOGID__; exit 0; }
gname=${'$'}(getent group "${'$'}gid" 2>/dev/null | cut -d: -f1)
if [ -z "${'$'}gname" ]; then
  gname=droidspaces-gpu
  addgroup -g "${'$'}gid" "${'$'}gname" 2>/dev/null || groupadd -g "${'$'}gid" "${'$'}gname" 2>/dev/null
  gname=${'$'}(getent group "${'$'}gid" 2>/dev/null | cut -d: -f1)
fi
[ -n "${'$'}gname" ] || { echo __NOGROUP__; exit 0; }
addgroup "$user" "${'$'}gname" 2>/dev/null || usermod -aG "${'$'}gname" "$user" 2>/dev/null || true
in=${'$'}(id -nG "$user" 2>/dev/null | tr ' ' '\n' | grep -cx "${'$'}gname")
opened=${'$'}(su "$user" -c 'exec 3<>/dev/mali0 && echo yes' 2>/dev/null)
echo "GID=${'$'}gid GNAME=${'$'}gname INGROUP=${'$'}in OPEN=${'$'}opened"
"""
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray())
        val out = Shell.su(
            "${Ds.BIN} --name='$name' run 'echo $encoded | base64 -d | sh'",
            40_000,
        ).output
        if (out.contains("__NONODE__")) return null
        val gid = Regex("GID=([0-9]+)").find(out)?.groupValues?.get(1).orEmpty()
        val gname = Regex("GNAME=([^ ]*)").find(out)?.groupValues?.get(1).orEmpty()
        val opened = out.contains("OPEN=yes")
        val line = when {
            out.contains("__NOGROUP__") -> "The GPU node's group could not be created, so $user still cannot open /dev/mali0."
            opened -> "$user can open /dev/mali0 (gid $gid, group $gname)."
            else -> "$user still cannot open /dev/mali0 (gid $gid, group $gname); it is not in that group, or the node is not openable."
        }
        Journal.record("GPU access for '$name' as $user", if (opened) 0 else 1, line)
        // The same group, for the node wlroots' allocator needs when there is no DRM
        // node. Its own journal line, and it never changes the GPU answer above.
        runCatching { ensureUdmabufAccess(name, user, gname) }
        return line
    }

    /**
     * The last session's own log, asked whether the sandbox is what killed it.
     *
     * The probe asks whether bwrap can run; this asks what actually happened to a
     * desktop that died. A GTK session that ends with glycin's loader exiting 1 under
     * bwrap is the same fault seen from the other end, and it survives the case where
     * the probe passed: with a namespace hook installed, a bare namespace call
     * succeeds while bwrap's full --unshare-all (proc mount, seccomp, re-exec) still
     * fails.
     */
    suspend fun sandboxEvidence(name: String): String? {
        val log = Shell.su(
            "${Ds.BIN} --name='$name' run 'tail -n 400 /tmp/zygone-desktop.log 2>/dev/null'",
            25_000,
        ).output
        val hit = log.lines().firstOrNull { line ->
            line.contains("Loader process exited early") && line.contains("bwrap")
        } ?: log.lines().firstOrNull { line ->
            line.contains("glycin") && line.contains("bwrap") && line.contains("status '1'")
        }
        return hit?.trim()?.take(200)
    }

    private fun base64(text: String): String =
        android.util.Base64.encodeToString(text.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)

    /**
     * Starts the compositor in the background, with the environment composed here.
     *
     * Nothing of the command travels as a shell string through the host. The
     * launcher is written into the container as a file, base64-encoded so that no
     * `$`, quote or `&` can be expanded on the way in, and then run by name. That
     * is what was wrong before: the host shell expanded `$!`, `$(cat ...)` and the
     * env file's own `export` lines, so the container received
     * "export export WAYLAND_DISPLAY=..." and "echo  > /tmp/zygone-desktop.pid".
     */
    suspend fun start(
        name: String,
        plan: Plan,
        graphics: Graphics.Resolution? = null,
        sandboxWorks: Boolean? = null,
    ): ShellResult {
        val command = plan.command ?: return ShellResult(-1, "no desktop command to run")
        val user = plan.user.ifBlank { "root" }
        lastUser[name] = user

        val uid = Shell.su("${Ds.BIN} --name='$name' run 'id -u $user 2>/dev/null'", 20_000)
            .output.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && it.all(Char::isDigit) }
        val home = Shell.su("${Ds.BIN} --name='$name' run 'getent passwd $user 2>/dev/null | cut -d: -f6'", 20_000)
            .output.lines().map { it.trim() }.firstOrNull { it.startsWith("/") } ?: "/root"
        val runtime = "/run/user/${uid ?: "0"}"
        Shell.su(
            "${Ds.BIN} --name='$name' run 'mkdir -p -m 700 $runtime; chown $user $runtime 2>/dev/null; true'",
            20_000,
        )

        val envLines = runCatching { zygoneEnvLines(name) }.getOrDefault(emptyList())
        val shm = Shell.su("${Ds.BIN} --name='$name' run 'test -w /dev/shm && echo yes || echo no'", 20_000)
            .output.contains("yes")
        if (!shm) Journal.record("desktop start for '$name': /dev/shm is not writable", 1, "some toolkits refuse to start without it")

        // Whether the container has any GPU path at all. GTK4 does not fall back on its
        // own: with no GL driver a GTK4 app aborts ("lost connection to rendering server
        // on 8 read -1 22") instead of drawing on the CPU, which is what made apps fail
        // to launch on a desktop that was otherwise up.
        val renderNodes = Shell.su(
            "${Ds.BIN} --name='$name' run 'ls /dev/dri 2>/dev/null | grep -c \"^renderD\"'",
            20_000,
        ).output.trim().lines().lastOrNull { it.isNotBlank() }?.trim()?.toIntOrNull() ?: 0
        val panvk = Shell.su(
            "${Ds.BIN} --name='$name' run 'test -f /usr/lib/libvulkan_panfrost.so && echo yes || echo no'",
            20_000,
        ).output.contains("yes")
        // Whether the container has any GL library at all. Without one, GTK4 aborts on
        // its GL renderer instead of falling back, which is what stopped apps launching.
        val glLibrary = Shell.su(
            "${Ds.BIN} --name='$name' run 'ls /usr/lib/libGL.so* /usr/lib/libgallium* 2>/dev/null | head -n 1'",
            20_000,
        ).output.trim().isNotEmpty()
        // The two branches are separate on purpose: a VirGL launch gets the server and
        // its environment, and only a launch that is not VirGL gets the software GTK
        // renderer. Mixing them would hand the session virpipe and cairo at once.
        // The node can appear between the desktop stage's probes and this one - on his
        // phone it did, six seconds later - so the decision is taken here, with the
        // answer from this moment, not earlier. A container with a render node does not
        // get virpipe, whatever the container's own enable_virgl says: virpipe is what
        // made the devkit fail to create its window ("egl: failed to create dri2
        // screen"), and the node is the path that works.
        // The nodes have to be openable before anything tries to open them.
        if (plan.label != "XFCE") runCatching { ensureDriAccess(name, user) }
        // A DRM node does not win over VirGL any more: with a node present mutter builds
        // a gbm renderer on it through kms_swrast, which is software, and the driver
        // variables never get a say. VirGL, when a socket is listening, is the
        // accelerated path and is kept; the node is only the fallback.
        val gfx = if (renderNodes > 0 && plan.label != "XFCE" &&
            graphics?.resolved != Graphics.Mode.VirGL
        ) {
            Graphics.forRenderNode(graphics ?: Graphics.resolve(Graphics.Mode.Auto, Graphics.Host(), Graphics.Toggles()))
        } else graphics
        lastRenderer[name] = when {
            gfx?.resolved == Graphics.Mode.VirGL -> "virpipe (GPU through the host's VirGL server)"
            renderNodes > 0 && plan.label != "XFCE" -> "render node, software (kms_swrast; VirGL is not listening)"
            gfx?.resolved == Graphics.Mode.Software -> "CPU (llvmpipe; no VirGL and no render node)"
            else -> gfx?.resolved?.label ?: "none"
        }
        // The DRM nodes are only made openable (ensureDriAccess above). The one thing
        // the app does arrange is the udev tag that tells mutter to ignore the
        // container's vgem render node on a VirGL launch - see ignoreVgemForMutter -
        // because a gbm renderer on vgem is llvmpipe however the driver variables are
        // set. What mutter then does with that is read from its own lines and named on
        // the card.
        val virglLaunch = gfx?.resolved == Graphics.Mode.VirGL
        val softwareGtk = !virglLaunch && !glLibrary

        val hasDbus = Shell.su("${Ds.BIN} --name='$name' run 'test -x /usr/bin/dbus-run-session'", 20_000).ok
        val xwayland = plan.label == "XFCE" &&
            Shell.su("${Ds.BIN} --name='$name' run 'test -x /usr/bin/Xwayland'", 20_000).ok

        // A Wayland session is not just a user, it is a logind session. Droidspaces'
        // --user is an exec, not a login, so nothing registers one and gnome-shell
        // answers "NoSuchUser" for whichever account it runs as. su -l is the
        // lightest path that runs pam_systemd; the probe says whether this image has
        // it before anything depends on it.
        val wantsSession = plan.label == "GNOME" || plan.label == "Phosh"
        // Linger is the piece that decides it: without a lingering user, logind answers
        // NoSuchUser for that uid however the process was started, so su -l alone is
        // not enough. Set before the session, and read back.
        var lingerNote = ""
        if (wantsSession && user != "root") {
            val said = runCatching {
                Shell.su("${Ds.BIN} --name='$name' run 'loginctl enable-linger $user 2>&1'", 30_000).output.trim()
            }.getOrDefault("")
            val state = runCatching {
                Shell.su(
                    "${Ds.BIN} --name='$name' run 'loginctl show-user $user -p Linger 2>/dev/null | cut -d= -f2'",
                    25_000,
                ).output.trim()
            }.getOrDefault("")
            val on = state.contains("yes")
            Journal.record("linger for $user in '$name'", if (on) 0 else 1, "Linger=$state ${said.take(120)}")
            if (!on) {
                lingerNote = "logind does not report linger for $user" +
                    (if (said.isNotBlank()) " (it said: ${said.take(160)})" else "") +
                    ", and a shell for a non-lingering user gets NoSuchUser from logind."
            }
        }
        val pam = if (wantsSession && user != "root") runCatching { pamSessionProbe(name) }.getOrNull() else null
        val pamRun = pam?.usable == true
        if (pam != null) {
            Journal.record(
                "logind session for '$name'",
                if (pamRun) 0 else 1,
                "su=${pam.su ?: "missing"} pam_systemd=${pam.pamModule ?: pam.pamConfig ?: "not loaded"} " +
                    "logind=${pam.logindState ?: "no answer"} -> " + pam.why,
            )
        }

        val envBlock = buildString {
            append("# Written by Distros. The compositor, with the environment this app composed.\n")
            append("export HOME=").append(home).append("\n")
            append("export XDG_RUNTIME_DIR=").append(runtime).append("\n")
            // zygone's own file, line for line: it already carries "export KEY=value".
            // The graphics keys are the exception. They are this launch's decision, and
            // zygone's file is written for its own X11/software path: a
            // LIBGL_ALWAYS_SOFTWARE=1 or GSK_RENDERER=cairo carried in from there reached
            // gnome-shell on a launch the app called VirGL, which is what pinned the
            // shell to the CPU while the card claimed the GPU. They are dropped here and
            // set again below from this launch's own resolution.
            envLines.forEach { raw ->
                val line = raw.removePrefix("export ").trim()
                val key = line.substringBefore("=")
                if (line.contains("=") && key !in ZYGONE_ENV_DROPPED) {
                    append("export ").append(line).append("\n")
                }
            }
            // Again, after the image's own session defaults: the account chosen in the
            // app owns HOME and the runtime dir, not whatever the image baked into its
            // session. Otherwise a root desktop would inherit a regular account's
            // XDG_RUNTIME_DIR and its own caches would be unreachable.
            append("export HOME=").append(home).append("\n")
            append("export XDG_RUNTIME_DIR=").append(runtime).append("\n")
            append("[ -n \"\$WAYLAND_DISPLAY\" ] || export WAYLAND_DISPLAY=/run/zygone/wayland-0\n")
            // The session type, always: it is a Wayland session, and GTK reads it to pick
            // its backend. Empty was being reported as "Unsupported or missing session
            // type ''".
            append("export XDG_SESSION_TYPE=wayland\n")
            if (softwareGtk) {
                // No GL library in the container and this is not a VirGL launch: give GTK
                // the CPU renderer rather than let every GTK4 app abort trying GL.
                append("export GSK_RENDERER=cairo\n")
            }
            // The mode's own variables first, then what this desktop or this launch
            // adds: the more specific one wins, which is what makes a diagnostic able
            // to override the mode without a second mechanism.
            gfx?.env?.forEach { (k, v) -> append("export ").append(k).append("=").append(v).append("\n") }
            plan.env.forEach { (k, v) -> append("export ").append(k).append("=").append(v).append("\n") }
            // Who the session says it is. GNOME's own apps check this before they will
            // run at all ("Running gnome-control-center is only supported under GNOME and
            // Unity, exiting"), and it has to be set here rather than in the recipe,
            // because su -l resets the environment and anything exported outside the
            // session script is gone by the time the shell starts.
            sessionIdentity(plan.label).forEach { (k, v) ->
                append("export ").append(k).append("=").append(v).append("\n")
            }
            // The two sandboxes the image's own launcher turns off when bwrap cannot
            // work, and only then. Both are real security layers: image decoding and
            // web content run with the desktop user's privileges, which for a root
            // desktop means root. They stay off only when this container's own probe
            // failed, and the journal records that it did.
            //   glycin (GTK image loaders): GLYCIN_DISABLE_SANDBOX=i-know-the-risks,
            //   glycin NEWS and glycin-core's RunEnvironment::cached().
            //   WebKitGTK: WEBKIT_DISABLE_SANDBOX_THIS_IS_DANGEROUS=1. WEBKIT_FORCE_SANDBOX
            //   only enables the sandbox; any other value of it is ignored with a
            //   warning (WebKit PR 8591).
            if (sandboxWorks != true) {
                append("export GLYCIN_DISABLE_SANDBOX=i-know-the-risks\n")
                append("export WEBKIT_DISABLE_SANDBOX_THIS_IS_DANGEROUS=1\n")
            }
        }

        val launcher = buildString {
            append("#!/bin/sh\n")
            // The runtime dir has to exist, be the account's and be 0700 before the
            // session starts: "XDG_RUNTIME_DIR is invalid or not set" followed by
            // "Failed to create socket" is what a missing one looks like, and su -l
            // does not make it (pam_systemd only does when it runs).
            if (user != "root") {
                append("mkdir -p ").append(runtime).append(" 2>/dev/null\n")
                append("chown ").append(user).append(" ").append(runtime).append(" 2>/dev/null\n")
                append("chmod 700 ").append(runtime).append(" 2>/dev/null\n")
            }
            // Nothing the container already carries decides this session's renderer:
            // Droidspaces' enable_virgl leaves GALLIUM_DRIVER=virpipe in the container's
            // own environment, and a Wayland desktop that inherits it dies with "lost
            // connection to rendering server". Cleared, then this launch's own choice
            // is set below.
            // GSK_RENDERER goes with them: an image or a drop-in that sets it to cairo
            // pins every GTK4 program, and gnome-shell's own toolkit, to the CPU
            // renderer whatever Mesa does. It is set again below only when this launch
            // really has no GL.
            append("unset GALLIUM_DRIVER MESA_LOADER_DRIVER_OVERRIDE VTEST_SOCKET_NAME LIBGL_ALWAYS_SOFTWARE GSK_RENDERER\n")
            append(envBlock)
            append("cd ").append(home).append(" 2>/dev/null\n")
            if (xwayland) {
                append("nohup /usr/bin/Xwayland :1 -noreset >/tmp/zygone-xwayland.log 2>&1 &\n")
                append("i=0; while [ ! -S /tmp/.X11-unix/X1 ] && [ \$i -lt 100 ]; do sleep 0.1; i=\$((i+1)); done\n")
                append("export DISPLAY=:1\n")
            }
            if (pamRun) {
                // The login shell is what runs PAM, so the whole environment is in the
                // session script: su -l would drop anything exported out here.
                append("exec su -l ").append(user).append(" -c 'sh /tmp/zygone-session.sh'\n")
            } else if (hasDbus) {
                append("exec /usr/bin/dbus-run-session -- /tmp/zygone-session.sh\n")
            } else {
                append("exec ").append(command)
                if (plan.args.isNotBlank()) append(" ").append(plan.args)
                append("\n")
            }
        }

        // The compositor, run inside the session bus. dbus-run-session execs it with
        // our environment, but anything the session then starts through dbus
        // activation gets the bus's environment instead, and phosh starts helpers that
        // way. Handing the whole environment to activation keeps the sandbox switches
        // (and HOME, XDG_RUNTIME_DIR, the graphics variables) on everything the
        // session spawns, not only on the process we exec.
        val session = buildString {
            append("#!/bin/sh\n")
            // The same unset as the launcher, and here it is the one that counts: this
            // script is what `su -l` runs and what execs the compositor, so the launcher's
            // shell (and its unset) is gone by now. Without this line the unset above has
            // never had any effect on the session.
            append("unset GALLIUM_DRIVER MESA_LOADER_DRIVER_OVERRIDE VTEST_SOCKET_NAME LIBGL_ALWAYS_SOFTWARE GSK_RENDERER\n")
            append(envBlock)
            append("if command -v dbus-update-activation-environment >/dev/null 2>&1; then\n")
            append("  dbus-update-activation-environment --all 2>/dev/null\n")
            append("fi\n")
            append("exec ").append(command)
            if (plan.args.isNotBlank()) append(" ").append(plan.args)
            append("\n")
        }
        // The starter is its own file so that no "$!" has to survive the trip.
        // The desktop runs inside a subshell that writes its own exit status when it
        // ends. Without that, a compositor that dies without a word leaves the app
        // knowing only "dead": no code, no signal, no reason. The pid in the pid file
        // is the subshell's, so the alive checks keep working, and a signal arrives
        // as 128+signal, which is written out as a number of its own.
        val starter = "#!/bin/sh\n" +
            "rm -f /tmp/zygone-desktop.exit\n" +
            "( /tmp/zygone-desktop.sh >/tmp/zygone-desktop.log 2>&1; st=\$?; " +
            "{ echo \"code=\$st\"; [ \"\$st\" -gt 128 ] && echo \"signal=\$((st-128))\"; " +
            "echo \"at=\$(date +%s)\"; } > /tmp/zygone-desktop.exit ) &\n" +
            "echo \$! > /tmp/zygone-desktop.pid\n" +
            "sleep 1\n" +
            "cat /tmp/zygone-desktop.pid 2>/dev/null\n" +
            "kill -0 \$(cat /tmp/zygone-desktop.pid 2>/dev/null) 2>/dev/null && echo alive || echo dead\n"

        val write = Shell.su(
            "${Ds.BIN} --name='$name' run sh -c '" +
                "echo ${base64(launcher)} | base64 -d > /tmp/zygone-desktop.sh && " +
                "echo ${base64(starter)} | base64 -d > /tmp/zygone-start.sh && " +
                "echo ${base64(session)} | base64 -d > /tmp/zygone-session.sh && " +
                "echo ${base64(envBlock)} | base64 -d > /tmp/zygone-env.sh && " +
                "chmod 755 /tmp/zygone-desktop.sh /tmp/zygone-start.sh /tmp/zygone-session.sh && " +
                "chown $user /tmp/zygone-desktop.sh /tmp/zygone-start.sh /tmp/zygone-session.sh 2>/dev/null; " +
                "chmod 1777 /tmp 2>/dev/null; " +
                "if [ -r /tmp/zygone-start.sh ]; then echo __WROTE__; fi'",
            30_000,
        )
        if (!write.output.contains("__WROTE__")) {
            return ShellResult(-1, "the launcher could not be written into the container: ${write.output.take(200)}")
        }
        // Readable by the user that will run it, checked as that user rather than
        // assumed: root's 700 was the "Permission denied" on his phone.
        val canRun = Shell.su(
            "${Ds.BIN} --name='$name' ${if (user != "root") "--user=$user " else ""}run 'test -r /tmp/zygone-start.sh && echo yes || echo no'",
            20_000,
        ).output.contains("yes")
        if (!canRun) {
            return ShellResult(-1, "$user cannot read /tmp/zygone-start.sh, so the desktop was not started")
        }

        // With su -l, the starter itself runs as root and su drops into the account:
        // running it as the user first would leave su with no password to answer.
        val userArg = if (user != "root" && !pamRun) "--user=$user " else ""
        val run = Shell.su(
            "${Ds.BIN} --name='$name' ${userArg}run sh /tmp/zygone-start.sh",
            40_000,
        )
        Journal.record(
            "desktop start for '$name'",
            if (run.ok) 0 else 1,
            "sh /tmp/zygone-start.sh as $user: " + run.output.lines().filter { it.isNotBlank() }.joinToString(" | ").take(300),
        )
        return run
    }

    /** The old name, kept so nothing that reads it breaks. */
    suspend fun aliveImage(name: String): Boolean = alivePid(name)

    /**
     * Why the desktop died, in its own words: the fatal line if there is one, and
     * the signal when the log says a child was killed. "No desktop connected" is not
     * a report anybody can act on.
     */
    /** How the desktop ended: its exit code, and the signal if it was killed. */
    suspend fun exitStatus(name: String): String? {
        val out = Shell.su("${Ds.BIN} --name='$name' run 'cat /tmp/zygone-desktop.exit 2>/dev/null'", 20_000)
            .output.trim()
        if (out.isBlank()) return null
        val code = Regex("code=(-?[0-9]+)").find(out)?.groupValues?.get(1)
        val signal = Regex("signal=([0-9]+)").find(out)?.groupValues?.get(1)
        val names = mapOf(
            "4" to "SIGILL", "6" to "SIGABRT", "7" to "SIGBUS", "8" to "SIGFPE",
            "9" to "SIGKILL", "11" to "SIGSEGV", "13" to "SIGPIPE", "15" to "SIGTERM",
        )
        return when {
            signal != null -> "exit status $code, killed by signal $signal" +
                (names[signal]?.let { " ($it)" } ?: "")
            code != null -> "exit status $code"
            else -> out.lines().firstOrNull()
        }
    }

    suspend fun deathReason(name: String): String {
        val log = logTail(name, 200)
        if (log.isBlank()) return "it left no log"
        val lines = log.lines()
        val fatal = lines.firstOrNull {
            it.contains("ERROR", ignoreCase = true) && it.contains("assertion", ignoreCase = true)
        } ?: lines.firstOrNull { it.contains("ERROR", ignoreCase = true) }
            ?: lines.firstOrNull { it.contains("Bail out", ignoreCase = true) }
            ?: lines.firstOrNull { it.contains("WARNING", ignoreCase = true) }
        val signal = lines.firstOrNull { it.contains("killed by signal", ignoreCase = true) }
            ?: lines.firstOrNull { it.contains("Session terminated", ignoreCase = true) }
        return listOfNotNull(fatal?.trim(), signal?.trim()).joinToString("\n").ifBlank {
            lines.lastOrNull { it.isNotBlank() }?.trim().orEmpty()
        }
    }

    /** The last lines of the desktop's own log, for a failure that names what it tried. */
    suspend fun logTail(name: String, lines: Int = 20): String =
        Shell.su("${Ds.BIN} --name='$name' run 'tail -n $lines /tmp/zygone-desktop.log 2>&1'", 25_000).output
}
