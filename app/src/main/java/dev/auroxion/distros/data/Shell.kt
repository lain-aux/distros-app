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

    private suspend fun runShell(command: String, timeoutMs: Long): ShellResult = withContext(Dispatchers.IO) {
        var process: Process? = null
        try {
            val p = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            process = p
            val result = withTimeoutOrNull(timeoutMs) {
                val out = p.inputStream.bufferedReader().readText()
                val code = p.waitFor()
                ShellResult(code, out.trim())
            }
            result ?: ShellResult(-1, "[no answer after ${timeoutMs / 1000}s]", timedOut = true)
        } catch (t: Throwable) {
            ShellResult(-1, t.message ?: t::class.java.simpleName)
        } finally {
            runCatching { process?.destroy() }
        }
    }

    suspend fun hasRoot(): Boolean = su("id -u").output.trim() == "0"
}
