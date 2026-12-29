package dev.auroxion.distros.data

import android.util.Base64

/**
 * What Plasma Mobile needs on disk that its packages do not install.
 *
 * All three files come from KDE's own plasma-phone-settings repository, which the
 * Plasma Mobile packaging page names as the recommended set for a distribution
 * shipping the shell: locking the screen as soon as the session is entered, the
 * maliit keyboard tuning, and the udev rule the flashlight plugin needs. A
 * distribution image normally installs them; a bare container does not, and a
 * session without them comes up unlocked with an untuned keyboard.
 *
 * The script is written into the container and run by name, never handed to a
 * shell as a string: it has its own quoting, and a path built from an empty HOME
 * would turn into "//".
 */
object KdeSetup {

    /** KDE's own recommended config, from plasma-phone-settings. */
    private const val KSCREENLOCKERRC = """
[Daemon]
LockOnStart=true
"""

    private const val MALIIT_DEVICE_JSON = """
{
 "defaultGridUnitPx": 8,
 "keyMargins": 0.25,
 "fontSize": 2.5,
 "fontBold": false,
 "annotationFontSize": 10,
 "annotationTopMargin": 0.35,
 "annotationRightMargin": 0.65,
 "magnifierHorizontalPadding": 1.8,
 "magnifierVerticalPadding": 1,
 "actionKeyPadding": 2,
 "symbolShiftKeyFontSize": 2,
 "smallFontSize": 1.5,
 "popoverCellPadding": 2.2,
 "popoverTopMargin": 10,
 "popoverEdgeMargin": 2.2,
 "popoverSquat": 3,
 "top_margin": 1,
 "bottom_margin": 0,
 "row_margin": 0,
 "rowMarginLandscape": 4,
 "rowMarginPortrait": 7,
 "emailLayoutUrlKeyPadding": 1.5,
 "wordRibbonHeight": 4,
 "wordRibbonFontSize": 14,
 "keyboardHeightPortrait": 0.30,
 "keyboardHeightLandscape": 0.39,
 "flickMargin": 1.5,
 "flickBorderWidth": 0.1
}
"""

    private const val FLASHLIGHT_RULE = """
# Allow everyone to set brightness of flashlight (required by the Plasma Mobile flashlight plugin)
SUBSYSTEMS=="leds", KERNEL=="*:flash|*:torch", RUN+="/bin/chmod 666 %S%p/brightness"
"""

    /** The file the whole setup writes last, so its presence is the receipt. */
    const val STAMP = "/etc/xdg/.distros-kde-setup"

    /**
     * The container-side script.
     *
     * A file is written only where its directory exists: a container with no maliit
     * installed gets no maliit config rather than a directory made up for it, and
     * the same for udev. `device` is the Plasma Mobile device preset name; left
     * empty, KDE picks its default, which is what a container needs unless we ship
     * a preset of our own.
     */
    fun script(device: String = ""): String {
        val deviceLine = if (device.isBlank()) "" else "[Device]\ndevice=$device\n"
        return """
set -u
mkdir -p /etc/xdg
printf '%s\n' '[Daemon]' 'LockOnStart=true' > /etc/xdg/kscreenlockerrc
{
  printf '%s\n' '[InitialStart]' 'wizardRun=true'
  printf '%s\n' '[General]' 'lookAndFeelPackage=org.kde.breeze.mobile'
  ${if (deviceLine.isBlank()) ":" else "printf '%s\\n' '[Device]' 'device=" + device + "'"}
} > /etc/xdg/plasmamobilerc
if [ -d /usr/share/maliit/keyboard2/devices ]; then
  cat > /usr/share/maliit/keyboard2/devices/plasmamobile.json <<'JSON'
$MALIIT_DEVICE_JSON
JSON
fi
if [ -d /usr/lib/udev/rules.d ]; then
  cat > /usr/lib/udev/rules.d/99-flashlight.rules <<'RULE'
$FLASHLIGHT_RULE
RULE
fi
touch $STAMP
ls -l /etc/xdg/kscreenlockerrc /etc/xdg/plasmamobilerc $STAMP
"""
    }

    /** Whether the container already carries the setup, read from its own stamp. */
    suspend fun applied(name: String): Boolean =
        Shell.su("${Ds.BIN} --name='$name' run 'test -f $STAMP && echo yes || echo no'", 20_000)
            .output.contains("yes")

    /**
     * Writes the files inside the container.
     *
     * Base64 through a file, run by name: the script has its own quotes, here-docs
     * and dollars, and handing it to `sh -c` from the host is how a path or a quote
     * gets eaten on the way in.
     */
    suspend fun apply(name: String, device: String = ""): ShellResult {
        val encoded = Base64.encodeToString(script(device).toByteArray(), Base64.NO_WRAP)
        val r = Shell.su(
            "${Ds.BIN} --name='$name' run 'echo $encoded | base64 -d > /tmp/distros-kde-setup.sh && " +
                "chmod 0755 /tmp/distros-kde-setup.sh && /tmp/distros-kde-setup.sh'",
            60_000,
        )
        Journal.record("KDE setup in '$name'", r.code, r.output.take(1200))
        return r
    }
}
