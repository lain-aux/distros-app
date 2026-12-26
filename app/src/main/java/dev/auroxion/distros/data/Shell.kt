package dev.auroxion.distros.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class ShellResult(val code: Int, val output: String, val timedOut: Boolean = false) {
    val ok: Boolean get() = code == 0
}

/**
 * Every privileged action goes through the phone's own su. Nothing here guesses:
 * a command either answered with exit code 0 or it did not.
 */
object Shell {

    /**
     * Colour codes never reach a person. Droidspaces, zygone and anything inside
     * the container print them whenever they think they are on a terminal, and
     * they end up in a card, a snackbar, a notification or the copied log.
     */
    private val ANSI = Regex("\\x1B\\[[0-9;?]*[ -/]*[@-~]")
    private val ANSI_OSC = Regex("\\x1B\\][^\\x07]*(\\x07|\\x1B\\\\)")
    // A program that lost its escape byte still prints the rest of the sequence:
    // "[1;31m" arrives as plain text and its brackets must go too.
    private val SGR_LEFTOVER = Regex("\\[[0-9;]{1,10}[mK]")

    fun plain(text: String): String = text
        .replace(ANSI, "")
        .replace(ANSI_OSC, "")
        .replace(SGR_LEFTOVER, "")
        .replace("\u001B", "")

    suspend fun su(command: String, timeoutMs: Long = 25_000): ShellResult = withContext(Dispatchers.IO) {
        val raw = runShell(command, timeoutMs)
        val result = raw.copy(output = plain(raw.output))
        Journal.record(command, result.code, result.output)
        result
    }

    /**
     * Runs one command and always comes back.
     *
     * This used to read the child's output with a blocking readText() inside
     * withTimeoutOrNull(). A coroutine timeout cannot interrupt a blocking read, so a
     * command whose child kept the pipe open (a daemon started without a redirect, an
     * su waiting on something) suspended the caller for ever: no timeout, no failure,
     * and a launch that stopped advancing with no line in the journal to say where.
     *
     * So the output is read on its own thread, and the deadline is enforced with
     * Process.waitFor(timeout): when it passes, the process is killed, which closes
     * the pipe, and the answer is a timeout with whatever was printed.
     */
    private suspend fun runShell(command: String, timeoutMs: Long): ShellResult = withContext(Dispatchers.IO) {
        var process: Process? = null
        try {
            val p = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            process = p
            val buffer = StringBuilder()
            val reader = Thread {
                try {
                    p.inputStream.bufferedReader().use { r ->
                        val buf = CharArray(8192)
                        while (true) {
                            val n = r.read(buf)
                            if (n <= 0) break
                            synchronized(buffer) { buffer.append(buf, 0, n) }
                        }
                    }
                } catch (_: Throwable) {
                    // The process was killed: nothing more will be read.
                }
            }
            reader.isDaemon = true
            reader.start()

            val finished = p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { p.destroyForcibly() }
                reader.join(2_000)
                val out = synchronized(buffer) { buffer.toString() }.trim()
                return@withContext ShellResult(
                    -1,
                    (if (out.isBlank()) "" else out + "\n") + "[no answer after ${timeoutMs / 1000}s]",
                    timedOut = true,
                )
            }
            reader.join(2_000)
            val out = synchronized(buffer) { buffer.toString() }.trim()
            ShellResult(p.exitValue(), out)
        } catch (t: Throwable) {
            ShellResult(-1, t.message ?: t::class.java.simpleName)
        } finally {
            runCatching { process?.destroy() }
        }
    }

    suspend fun hasRoot(): Boolean = su("id -u").output.trim() == "0"
}
