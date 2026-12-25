package dev.auroxion.distros.data

import java.io.File

/**
 * Where the current zygone session starts in zygone's own log.
 *
 * zygone's daemon appends to one log for its whole life, so the file holds lines
 * from earlier launches too, including "showing the guest" for a desktop that
 * ended long ago. A copied log that carries those lines says something happened
 * in this launch that did not.
 *
 * The app records the log's size at the point this launch's own session begins,
 * and everything it shows or copies from zygone's log starts there. If the daemon
 * was restarted during the launch it truncates the log, so the size can come out
 * smaller than the baseline; the reader then takes the whole file, which after a
 * truncation is exactly this session.
 */
object SessionLog {

    private var file: File? = null
    private var name: String = ""
    private var start: Long = 0L

    fun attach(target: File) {
        file = target
        runCatching {
            if (!target.exists()) return
            val lines = target.readLines()
            name = lines.getOrNull(0).orEmpty()
            start = lines.getOrNull(1)?.trim()?.toLongOrNull() ?: 0L
        }
    }

    /** Called once per launch, after zygone's daemon stage, before anything is shown. */
    fun begin(container: String, baselineBytes: Long) {
        name = container
        start = baselineBytes
        runCatching { file?.writeText("$container\n$baselineBytes\n") }
    }

    fun baseline(): Long = start

    fun container(): String = name
}
