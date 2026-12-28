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

        /**
         * Kept for the screens' label mapping and for builds that still decide it.
         * [decide] no longer produces it: a running container is always a way back
         * to its desktop, and the launch lives on its own in the actions row.
         */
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
        // Running: only the guest probe may say what happens next, and only when it
        // has answered. Never fall back to a launch here.
        !guestKnown -> Decision(Kind.Unknown, enabled = false)
        // Running, guest or not: the control returns to the desktop and runs
        // `zygone show`, which asks and starts nothing. Whether a guest holds the
        // socket says how certain the answer is, not what the button is for: a
        // container that runs and has no desktop left gets zygone's own "no desktop
        // is waiting", turned into a notice that carries the launch. A relaunch from
        // this button is what used to restart a desktop he was already in.
        else -> Decision(Kind.ReturnToDesktop, enabled = true)
    }

    /** Whether that decision shows the desktop rather than starting anything. */
    fun showsDesktop(kind: Kind): Boolean = kind == Kind.ReturnToDesktop
}
