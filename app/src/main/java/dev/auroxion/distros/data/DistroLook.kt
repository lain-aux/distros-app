package dev.auroxion.distros.data

import android.content.SharedPreferences

/**
 * How a distro looks in this app: a display name, a mark, an accent.
 *
 * The container's own name in Droidspaces is its identity and never changes; this
 * is a local preference about what the app shows, keyed by that name. It runs no
 * command and touches nothing in Droidspaces' directory.
 */
object DistroLook {

    /** Bumped on every change, so every surface showing a look recomposes from
     * the same stored value instead of holding its own copy. */
    val revisionFlow = kotlinx.coroutines.flow.MutableStateFlow(0)

    private fun bump() {
        revisionFlow.value = revisionFlow.value + 1
    }

    data class Look(
        val displayName: String? = null,
        /** A key from the shipped marks, or null to follow the distro's own. */
        val mark: String? = null,
        /** Any colour, as ARGB; null follows the theme. */
        val accentArgb: Int? = null,
    ) {
        val isDefault: Boolean get() = displayName == null && mark == null && accentArgb == null
    }

    private var prefs: SharedPreferences? = null

    fun attach(target: SharedPreferences) {
        prefs = target
    }

    /** Reported once per container per process, so a bad value is visible in the
     * journal without flooding it on every refresh. */
    private val reported = mutableSetOf<String>()

    /**
     * The stored look for a container. Never throws: a value of a type nobody
     * expected degrades to the default look and is reported once.
     */
    fun of(container: String): Look {
        val p = prefs ?: return Look()
        val result = runCatching {
            LookCodec.look(
                SafePrefs.raw(p, "look_name_$container"),
                SafePrefs.raw(p, "look_mark_$container"),
                SafePrefs.raw(p, "look_accent_$container"),
            )
        }.getOrElse { failure ->
            if (reported.add(container)) {
                Journal.record(
                    "reading the look for '$container' failed, using the default look",
                    -1,
                    failure.toString(),
                )
            }
            return Look()
        }
        val (stored, migrated) = result
        val look = Look(stored.displayName, stored.mark, stored.accentArgb)
        if (migrated) {
            // Rewrite the key in the shape this build writes, once, so the older
            // value cannot come back to bite on a later read.
            save(container, look, bumpRevision = false)
            if (reported.add(container)) {
                Journal.record("migrated the stored look for '$container' to the current shape", 0, "")
            }
        }
        return look
    }

    fun save(container: String, look: Look, bumpRevision: Boolean = true) {
        prefs?.edit()?.apply {
            if (look.displayName.isNullOrBlank()) remove("look_name_$container")
            else putString("look_name_$container", look.displayName.trim())
            if (look.mark.isNullOrBlank()) remove("look_mark_$container")
            else putString("look_mark_$container", look.mark)
            if (look.accentArgb == null) remove("look_accent_$container")
            else putInt("look_accent_$container", look.accentArgb)
        }?.apply()
        if (bumpRevision) bump()
    }

    fun reset(container: String) {
        prefs?.edit()?.apply {
            remove("look_name_$container")
            remove("look_mark_$container")
            remove("look_accent_$container")
        }?.apply()
        bump()
    }

    /** What to show for a distro: the chosen name, or the container's own. */
    fun displayName(container: String): String =
        of(container).displayName?.takeIf { it.isNotBlank() } ?: container
}
