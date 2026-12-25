package dev.auroxion.distros.data

/**
 * What the primary button is, and what it does, from one value.
 *
 * The label and the action used to be decided in two places from two things (the
 * container running, and the guest flag), and they disagreed: a running phosh was
 * offered "Launch a desktop", which ran the whole chain and restarted it. Here the
 * label and the action are the same decision, so they cannot drift apart again.
 *
 * It never guesses. When the guest probe has not answered for this container, the
 * button says so and does nothing, because launching on an unknown is exactly the
 * fault this replaces.
 */
object PrimaryAction {

    enum class Kind(val label: String) {
        Starting("Starting"),
        ReturnToDesktop("Return to desktop"),
        LaunchDesktop("Launch a desktop"),
        Launch("Launch"),
        Unknown("Checking…"),
    }

    data class Decision(val kind: Kind, val enabled: Boolean)

    /**
     * @param present the container exists at all
     * @param running Droidspaces' own answer
     * @param guest a live guest holds zygone's socket
     * @param guestKnown the probe has answered for this container
     * @param starting a launch is in flight
     */
    fun decide(
        present: Boolean,
        running: Boolean,
        guest: Boolean,
        guestKnown: Boolean,
        starting: Boolean,
    ): Decision = when {
        starting -> Decision(Kind.Starting, enabled = false)
        !present -> Decision(Kind.Unknown, enabled = false)
        !running -> Decision(Kind.Launch, enabled = true)
        // Running: only the guest flag may say what happens next, and only when it
        // is known. Never fall back to a launch here.
        !guestKnown -> Decision(Kind.Unknown, enabled = false)
        guest -> Decision(Kind.ReturnToDesktop, enabled = true)
        else -> Decision(Kind.LaunchDesktop, enabled = true)
    }

    /** Whether that decision shows the desktop rather than starting anything. */
    fun showsDesktop(kind: Kind): Boolean = kind == Kind.ReturnToDesktop
}
