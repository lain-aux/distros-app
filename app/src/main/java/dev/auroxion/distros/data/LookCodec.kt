package dev.auroxion.distros.data

/**
 * Reading and writing a distro's look, in one place.
 *
 * Pure on purpose: the harness exercises the three shapes a stored accent can have
 * (an Int from the picker, a String from the older palette, a foreign type) without
 * a phone or an Android runtime.
 */
object LookCodec {

    // The older build stored a palette role name. Those are mapped once, to a
    // colour of the same intent, so nothing he chose is lost.
    private val LEGACY: Map<String, Int> = mapOf(
        "primary" to 0xFFD0BCFF.toInt(),
        "secondary" to 0xFFCCC2DC.toInt(),
        "tertiary" to 0xFFEFB8C8.toInt(),
        "error" to 0xFFF2B8B5.toInt(),
    )

    data class Accent(val argb: Int?, val migrated: Boolean)

    /** A look as stored, independent of where it came from. */
    data class StoredLook(val displayName: String?, val mark: String?, val accentArgb: Int?)

    /** Any stored shape, to a colour or null. Never throws. */
    fun accent(raw: Any?): Accent = when (raw) {
        null -> Accent(null, false)
        is Int -> if (raw == Int.MIN_VALUE) Accent(null, false) else Accent(raw, false)
        is Long -> Accent(raw.toInt(), true)
        is String -> {
            val t = raw.trim()
            when {
                t.isEmpty() -> Accent(null, false)
                LEGACY.containsKey(t.lowercase()) -> Accent(LEGACY[t.lowercase()], true)
                t.startsWith("#") -> t.drop(1).toIntOrNull(16)?.let {
                    Accent(0xFF000000.toInt() or (it and 0xFFFFFF), true)
                } ?: Accent(null, true)
                else -> t.toIntOrNull(16)?.let { Accent(0xFF000000.toInt() or (it and 0xFFFFFF), true) }
                    ?: Accent(null, true)
            }
        }
        else -> Accent(null, true)
    }

    /** A whole look from raw stored values. */
    fun look(name: Any?, mark: Any?, accentRaw: Any?): Pair<StoredLook, Boolean> {
        val display = (name as? String)?.trim()?.takeIf { it.isNotBlank() }
        val markKey = (mark as? String)?.trim()?.takeIf { it.isNotBlank() }
        val acc = accent(accentRaw)
        val migrated = acc.migrated || (name != null && name !is String) || (mark != null && mark !is String)
        return StoredLook(display, markKey, acc.argb) to migrated
    }
}
