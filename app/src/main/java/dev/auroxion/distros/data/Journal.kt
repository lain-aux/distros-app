package dev.auroxion.distros.data

import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * Everything the app ran through a root shell, and what came back.
 *
 * The distro's own container log says what Droidspaces did; it cannot say what
 * the app asked for or what zygone answered, because those are separate
 * commands. Without this, a launch that stops half way leaves only the part
 * Droidspaces wrote, and the question "did the desktop even start, and what did
 * it say" has no answer in the log. Copy logs carries this.
 */
object Journal {

    data class Entry(val at: String, val command: String, val code: Int, val output: String)

    private const val KEEP = 400
    private const val OUTPUT_LIMIT = 4000
    private val entries = ArrayDeque<Entry>()
    private val stamp = SimpleDateFormat("HH:mm:ss", Locale.US)

    /** Where the journal is kept so a copy taken later, or after the app's process
     * was restarted, still holds the whole launch. */
    private var file: java.io.File? = null

    fun attach(target: java.io.File) {
        file = target
    }

    @Synchronized
    fun record(command: String, code: Int, output: String) {
        val entry = Entry(stamp.format(Date()), command, code, output)
        entries.addLast(entry)
        while (entries.size > KEEP) entries.removeFirst()
        runCatching {
            file?.appendText(
                "${entry.at}  exit ${entry.code}\n  ${entry.command}\n" +
                    entry.output.take(OUTPUT_LIMIT).ifBlank { "  (no output)" } + "\n\n"
            )
        }
    }

    @Synchronized
    fun clear() {
        entries.clear()
        runCatching { file?.writeText("") }
    }

    /**
     * The whole run, oldest first, as text for the clipboard. Read from the file
     * when there is one: the launch that a late copy belongs to may have run in a
     * process that has since gone.
     */
    @Synchronized
    fun text(): String {
        val fromFile = runCatching { file?.takeIf { it.exists() }?.readText() }.getOrNull().orEmpty()
        if (fromFile.isNotBlank()) return fromFile
        return entries.joinToString("\n\n") { entry ->
            "${entry.at}  exit ${entry.code}\n  ${entry.command}\n" +
                entry.output.take(OUTPUT_LIMIT).ifBlank { "  (no output)" }
        }
    }

    @Synchronized
    fun size(): Int = entries.size
}
