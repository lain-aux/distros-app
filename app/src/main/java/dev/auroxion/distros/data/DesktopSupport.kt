package dev.auroxion.distros.data

import java.io.File

/**
 * What the probe last found in a container, kept per distro.
 *
 * The library needs a per-distro answer for frame 01's fourth state: an image that
 * is installed and running but carries no session zygone can use. That is not the
 * same fact as "nothing is running right now", and it is not the same as the
 * global zygone state, so it is recorded when the probe answers and read back by
 * the list. It is a record of a probe that ran, never a guess: absent means the
 * probe has not said anything about that distro yet.
 */
object DesktopSupport {

    private var file: File? = null
    private val missing = linkedMapOf<String, String>()

    fun attach(target: File) {
        file = target
        runCatching {
            if (!target.exists()) return
            target.readLines().forEach { line ->
                val name = line.substringBefore('\t').trim()
                val note = line.substringAfter('\t', "").trim()
                if (name.isNotBlank()) missing[name] = note
            }
        }
    }

    /** The probe found no session it can start in this distro. */
    fun markMissing(name: String, note: String) {
        missing[name] = note
        save()
    }

    /** A desktop was shown in it, so whatever was missing is not missing now. */
    fun markPresent(name: String) {
        if (missing.remove(name) != null) save()
    }

    fun note(name: String): String? = missing[name]

    fun isMissing(name: String): Boolean = missing.containsKey(name)

    private fun save() {
        runCatching {
            file?.writeText(missing.entries.joinToString("\n") { "${it.key}\t${it.value}" })
        }
    }
}
