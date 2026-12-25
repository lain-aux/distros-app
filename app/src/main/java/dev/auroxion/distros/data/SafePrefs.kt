package dev.auroxion.distros.data

import android.content.SharedPreferences

/**
 * Preferences, read without trusting their type.
 *
 * The crash that brought this file into being: an accent was written as a String
 * and read with getInt, and Android throws ClassCastException for that, on the
 * main dispatcher, which takes the whole app down. So nothing here uses a typed
 * getter. A value is fetched as it is, then parsed, and a value of a type nobody
 * expected degrades to a default instead of throwing.
 */
object SafePrefs {

    /** The raw stored value, whatever type it has, or null. */
    fun raw(prefs: SharedPreferences?, key: String): Any? =
        runCatching { prefs?.all?.get(key) }.getOrNull()

    fun bool(prefs: SharedPreferences?, key: String, default: Boolean): Boolean =
        when (val v = raw(prefs, key)) {
            is Boolean -> v
            is String -> v.equals("true", ignoreCase = true)
            is Int -> v != 0
            else -> default
        }

    fun string(prefs: SharedPreferences?, key: String): String? =
        when (val v = raw(prefs, key)) {
            is String -> v.takeIf { it.isNotBlank() }
            is Number -> v.toString()
            else -> null
        }

    fun long(prefs: SharedPreferences?, key: String, default: Long = 0L): Long =
        when (val v = raw(prefs, key)) {
            is Long -> v
            is Int -> v.toLong()
            is String -> v.toLongOrNull() ?: default
            else -> default
        }
}

