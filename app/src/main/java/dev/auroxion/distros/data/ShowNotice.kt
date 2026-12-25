package dev.auroxion.distros.data

/**
 * What to say when there is no desktop to bring back.
 *
 * Pure on purpose: no shell, no state, no Android. The rule is the thing that was
 * wrong on the phone (a running distro was told to start), so it is written where
 * it can be read and exercised on its own.
 *
 * The two facts it takes are the two the app can actually see: whether the
 * container runs (Droidspaces' own answer) and what zygone said about a guest.
 */
object ShowNotice {

    /** Why there was no desktop. The first three are zygone's own answers; the
     * last is zygone's older shape, which prints nothing at all. */
    enum class Why { ZygoneStopped, NoGuest, NoWindow, Silent }

    /** What `zygone show`'s answer means. The answer is the command's own line,
     * never a line remembered from an earlier session in its log. */
    fun why(answer: String): Why = when {
        answer.contains("no window yet", ignoreCase = true) -> Why.NoWindow
        else -> Why.NoGuest
    }

    /**
     * One sentence for "there is nothing to bring back".
     *
     * A distro that is running is never told to start: only one that is not
     * running gets that sentence, because the card beside it says it runs.
     */
    fun noDesktop(name: String, running: Boolean, why: Why): String {
        val who = name.ifBlank { "The distro" }
        return when {
            !running -> "$who is not running, so there is nothing to bring back."
            why == Why.ZygoneStopped ->
                "$who is running, but zygone is not, so there is no desktop to bring back."
            why == Why.NoWindow ->
                "$who is running and a guest is connected, but it has not drawn a window yet."
            why == Why.Silent ->
                "$who is running, but zygone did not bring a desktop back: it printed nothing, " +
                    "and its own log shows nothing shown."
            else ->
                "$who is running, but nothing in it is connected to zygone yet, " +
                    "so there is no desktop to bring back."
        }
    }
}
