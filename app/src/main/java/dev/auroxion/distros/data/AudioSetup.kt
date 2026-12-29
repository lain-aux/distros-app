package dev.auroxion.distros.data

/**
 * Sound, set up before the session starts rather than left to a pre-step.
 *
 * From zygone's own SOUND.md: /run/zygone/speaker in the container is a pipe, and
 * what is written into it comes out of the phone. PulseAudio plays into it through
 * one file, /etc/pulse/default.pa.d/zygone.pa, which loads a pipe sink named phone
 * and makes it the default. zygone's desktop units start pulseaudio in an
 * ExecStartPre, but on a real phone that pre-step exited 203/EXEC because
 * pulseaudio was not installed, and the session came up with no sound and nothing
 * said so. So the app installs it, writes the file, starts the daemon itself and
 * reports what it found.
 */
object AudioSetup {

    const val PA_FILE = "/etc/pulse/default.pa.d/zygone.pa"

    /** zygone's own file, from its docs/sound/pulseaudio. */
    private const val ZYGONE_PA = """.ifexists /run/zygone/speaker
load-module module-pipe-sink file=/run/zygone/speaker sink_name=phone format=s16le rate=48000 channels=2
set-default-sink phone
.endif
"""

    data class State(
        val written: Boolean = false,
        val source: String = "",
        val running: Boolean = false,
        val sink: Boolean = false,
        val speaker: Boolean = false,
        val error: String = "",
    ) {
        val ok: Boolean get() = written && running && sink

        /** What the launch note says, in the words the failure needs. */
        fun note(): String = when {
            !speaker && !written ->
                "Audio: no /run/zygone/speaker in the container, so there is nothing to play into; zygone's sound file was written anyway."
            !speaker ->
                "Audio: pulseaudio is configured but /run/zygone/speaker is not in the container, so there is no speaker to play into."
            ok -> "Audio: pulseaudio is running, with zygone's sink (phone) playing into /run/zygone/speaker."
            !written ->
                "Audio: zygone's pulseaudio file could not be written ($source), so the desktop will have no sound."
            !running ->
                "Audio: pulseaudio is not running" +
                    (if (error.isNotBlank()) " ($error)" else "") +
                    ", so the desktop will have no sound."
            else ->
                "Audio: pulseaudio is running but zygone's sink is not there, so nothing reaches the phone's speaker."
        }
    }

    /**
     * Writes the file, starts the daemon and asks three questions: is it running,
     * does it have the phone sink, and is the speaker pipe there at all.
     */
    suspend fun apply(name: String): State {
        val version = runCatching { Zy.capabilities().version }.getOrNull()
        val tags = listOfNotNull(version?.let { "v$it" }, version, "main").distinct()
        var source = "the app's own copy"
        var file = ZYGONE_PA
        for (tag in tags) {
            val f = fetch("https://raw.githubusercontent.com/ravindu644/zygone/$tag/docs/sound/pulseaudio/zygone.pa")
            if (f != null && f.contains("module-pipe-sink")) {
                file = f
                source = "zygone's docs at $tag"
                break
            }
        }
        val script = buildString {
            append("set -u\n")
            append("test -p /run/zygone/speaker && echo speaker=yes || echo speaker=no\n")
            append("mkdir -p /etc/pulse/default.pa.d\n")
            append("printf '%s' ").append(shellQuote(file)).append(" > $PA_FILE\n")
            append("command -v pulseaudio >/dev/null 2>&1 && echo installed=yes || echo installed=no\n")
            // Started by the app, not left to the unit's pre-step: zygone's own units
            // do it this way, and the session then finds a working server.
            append("pulseaudio --daemonize=yes --exit-idle-time=-1 >/tmp/distros-pulse.log 2>&1; echo start-rc=\\$?\n")
            append("sleep 1\n")
            append("ps -A -o comm= 2>/dev/null | grep -qx pulseaudio && echo running=yes || echo running=no\n")
            append("if command -v pactl >/dev/null 2>&1; then pactl list short sinks 2>/dev/null | grep -qw phone && echo sink=yes || echo sink=no; else echo sink=unknown; fi\n")
            append("head -n 3 /tmp/distros-pulse.log 2>/dev/null\n")
        }
        val encoded = android.util.Base64.encodeToString(script.toByteArray(), android.util.Base64.NO_WRAP)
        val r = Shell.su(
            "${Ds.BIN} --name='$name' run 'echo $encoded | base64 -d > /tmp/distros-audio.sh && " +
                "chmod 0755 /tmp/distros-audio.sh && /tmp/distros-audio.sh'",
            90_000,
        )
        val out = r.output
        Journal.record("audio in '$name'", r.code, out.take(1500))
        val speaker = out.contains("speaker=yes")
        val installed = out.contains("installed=yes")
        val running = out.contains("running=yes")
        val sink = out.contains("sink=yes")
        val err = when {
            !installed -> "pulseaudio is not installed in the container"
            !running -> out.lines().dropWhile { !it.startsWith("start-rc=") }.drop(1)
                .firstOrNull { it.isNotBlank() && !it.startsWith("running=") && !it.startsWith("sink=") }.orEmpty().trim()
            else -> ""
        }
        return State(
            written = r.ok && out.contains("start-rc="),
            source = source,
            running = running,
            sink = sink,
            speaker = speaker,
            error = err,
        )
    }

    private fun fetch(url: String): String? = runCatching {
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 5_000
        c.readTimeout = 5_000
        c.requestMethod = "GET"
        try {
            if (c.responseCode != 200) return null
            c.inputStream.bufferedReader().readText().takeIf { it.isNotBlank() }
        } finally {
            c.disconnect()
        }
    }.getOrNull()

    private fun shellQuote(text: String): String = "'" + text.replace("'", "'\\''") + "'"
}
