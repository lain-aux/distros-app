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

    /**
     * A command longer than this is a payload, not a command: a file pushed into a
     * container travels as one long argument. Keeping it whole put megabytes of base64
     * in memory and in the journal file, which is a real cost on a phone that is
     * running a container at the same time, and no one can read it anyway.
     */
    private const val COMMAND_LIMIT = 2000

    /** The most text the log sheet is ever handed. */
    private const val TEXT_LIMIT = 120_000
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
        val shown = if (command.length <= COMMAND_LIMIT) command
        else command.take(COMMAND_LIMIT) + " … (" + command.length + " characters, cut here)"
        val entry = Entry(stamp.format(Date()), shown, code, output)
        entries.addLast(entry)
        while (entries.size > KEEP) entries.removeFirst()
        // Also to logcat: a launch that stops has to be readable from a logcat
        // capture, which is all he can send when the app itself is not cooperating.
        runCatching { android.util.Log.i("Distros", "${entry.at} exit ${entry.code} ${entry.command.take(160)}") }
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
        val whole = runCatching { file?.takeIf { it.exists() }?.readText() }.getOrNull().orEmpty()
            .ifBlank {
                entries.joinToString("\n\n") { entry ->
                    "${entry.at}  exit ${entry.code}\n  ${entry.command}\n" +
                        entry.output.take(OUTPUT_LIMIT).ifBlank { "  (no output)" }
                }
            }
        // A log sheet draws this text, and a text layout over megabytes is what took
        // the process down once: every pass allocates for the whole string, and a
        // journal that had grown without bound made that a multi-megabyte allocation
        // per frame. The last part is what matters when something goes wrong, so the
        // cut keeps the end and says how much is not shown.
        if (whole.length <= TEXT_LIMIT) return whole
        return "(${whole.length - TEXT_LIMIT} characters cut from the start)\n\n" + whole.takeLast(TEXT_LIMIT)
    }

    @Synchronized
    fun size(): Int = entries.size
}
