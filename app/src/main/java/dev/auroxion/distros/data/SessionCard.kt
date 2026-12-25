package dev.auroxion.distros.data

/**
 * Which container the library's hero card stands for.
 *
 * The card is the active zygone session and nothing else: a container that is
 * running AND has a live guest. zygone serves one guest at a time, so there is at
 * most one, and with none there is no card at all.
 *
 * Pure, so the rule can be exercised without a phone: it reads the two flags and
 * nothing else. It never looks at a log line, which is why an old "showing the
 * guest" left in the daemon's log cannot bring a card back.
 */
object SessionCard {

    data class Candidate(val name: String, val running: Boolean, val guest: Boolean)

    /** The name the card may stand for, or null when there is no session. */
    fun active(candidates: List<Candidate>): String? =
        candidates.firstOrNull { it.running && it.guest }?.name

    /** Everything the list below the card holds: all containers except the session. */
    fun listed(candidates: List<Candidate>): List<String> {
        val session = active(candidates) ?: return candidates.map { it.name }
        return candidates.filterNot { it.name == session }.map { it.name }
    }
}
