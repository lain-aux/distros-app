package dev.auroxion.distros.shortcut

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import dev.auroxion.distros.R
import dev.auroxion.distros.data.Journal

/**
 * One dynamic shortcut per distro, pointing at the trampoline so a shortcut
 * never opens this app's UI. A second shortcut offers Stop.
 */
object Shortcuts {

    private const val PREFIX = "distro:"

    /**
     * The shortcut's icon: the distro's mark, drawn on the accent he chose, at the
     * size a launcher asks for. It is built from the same stored look every screen
     * reads, so the shortcut and the app cannot show different things.
     */
    /**
     * The shortcut's icon, always composed here rather than handed off to a
     * resource: the tile in the distro's accent, and the distro's own mark drawn
     * on it in white, filling it with a sane inset.
     *
     * The three faults this replaces: a stored mark key that no longer matched any
     * drawable (Arch came out as a blank circle), the app's own launcher icon
     * standing in for a missing mark (a white circle with a tiny glyph), and a tint
     * applied to a wrapper while the unwrapped drawable was drawn. So: the key is
     * resolved through every shape it has been stored in, a miss is drawn as the
     * initials on the accent (never an empty tile), and the glyph is drawn from the
     * drawable that was actually tinted.
     */
    /**
     * The shortcut's icon: the distro's first two letters on its accent, and
     * nothing else.
     *
     * His call, and it removes a whole class of fault: no mark lookup, no drawable
     * resolution, no adaptive-vs-resource difference between entries. Every entry is
     * the same tile with two letters on it, which is also what the distros without a
     * mark were already showing.
     */
    fun iconFor(context: Context, name: String): IconCompat {
        val look = dev.auroxion.distros.data.DistroLook.of(name)
        val shown = look.displayName?.takeIf { it.isNotBlank() } ?: name
        val accent = look.accentArgb ?: DEFAULT_TILE

        val size = 108
        val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val tile = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        tile.color = accent
        val radius = size * 0.22f
        canvas.drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), radius, radius, tile)
        drawInitials(canvas, size, shown, accent)

        return if (android.os.Build.VERSION.SDK_INT >= 26) {
            IconCompat.createWithAdaptiveBitmap(bitmap)
        } else {
            IconCompat.createWithBitmap(bitmap)
        }
    }

    /** The letters' colour, chosen for contrast with the tile. */
    private fun glyphColour(accent: Int): Int {
        val luma = (0.299 * android.graphics.Color.red(accent) +
            0.587 * android.graphics.Color.green(accent) +
            0.114 * android.graphics.Color.blue(accent)) / 255.0
        return if (luma > 0.6) android.graphics.Color.rgb(20, 18, 24) else android.graphics.Color.WHITE
    }

    private fun drawInitials(canvas: android.graphics.Canvas, size: Int, shown: String, accent: Int) {
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = glyphColour(accent)
            textSize = size * 0.42f
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
        val text = shown.trim().take(2).uppercase().ifBlank { "?" }
        val metrics = paint.fontMetrics
        val y = size / 2f - (metrics.ascent + metrics.descent) / 2f
        canvas.drawText(text, size / 2f, y, paint)
    }

    /** The tile colour when he has chosen no accent. */
    private val DEFAULT_TILE = 0xFF4A4458.toInt()

    /** The shortcut for one distro, exactly as the launcher holds it. */
    fun info(context: Context, name: String, openStraightIntoDesktop: Boolean): ShortcutInfoCompat {
        val look = dev.auroxion.distros.data.DistroLook.of(name)
        val shown = look.displayName?.takeIf { it.isNotBlank() } ?: name
        return ShortcutInfoCompat.Builder(context, PREFIX + name)
            .setShortLabel(shown.take(14))
            .setLongLabel(shown)
            .setIcon(iconFor(context, name))
            // A pin request is only accepted for a shortcut whose intent can be
            // launched from a launcher: an explicit component, ACTION_MAIN and the
            // launcher category. A custom action here is refused by the platform.
            .setIntent(
                Intent(Intent.ACTION_MAIN)
                    .setComponent(android.content.ComponentName(context, StartingActivity::class.java))
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .putExtra(StartingActivity.EXTRA_NAME, name)
                    .putExtra(StartingActivity.EXTRA_STRAIGHT_IN, openStraightIntoDesktop)
            )
            .build()
    }

    /** What the pin request did, so the message can say both facts. */
    data class PinResult(val supported: Boolean, val requested: Boolean, val error: String? = null)

    /**
     * Ask Android to pin this distro's shortcut.
     *
     * The support check is ShortcutManagerCompat's own, with the application
     * context, and it is reported rather than obeyed: on a launcher that says no
     * but accepts, refusing on the check alone is how the app told someone with
     * Pixel Launcher that his launcher could not do it. So the request is always
     * attempted, and what came back is what the message and the journal say.
     *
     * The dynamic shortcut is pushed first: a pin request for an id that is not
     * yet in the dynamic list is the usual way this fails silently.
     */
    fun pin(context: Context, name: String, openStraightIntoDesktop: Boolean): PinResult {
        val supported = runCatching {
            ShortcutManagerCompat.isRequestPinShortcutSupported(context)
        }.getOrDefault(false)

        val shortcuts = context.getSystemService(android.content.pm.ShortcutManager::class.java)
        val maxCount = runCatching {
            shortcuts?.getMaxShortcutCountPerActivity() ?: -1
        }.getOrDefault(-1)
        val alreadyDynamic = runCatching {
            ShortcutManagerCompat.getDynamicShortcuts(context).any { it.id == PREFIX + name }
        }.getOrDefault(false)

        val info = info(context, name, openStraightIntoDesktop)

        // Make sure the id exists in the dynamic list before it is asked for, and
        // make room for it if the launcher's list is full, since a push into a full
        // list returns false and the pin then has nothing to pin.
        if (!alreadyDynamic) {
            val pushed = runCatching { ShortcutManagerCompat.pushDynamicShortcut(context, info) }
                .getOrDefault(false)
            if (!pushed) {
                val max = runCatching { ShortcutManagerCompat.getMaxShortcutCountPerActivity(context) }
                    .getOrDefault(4).let { if (it <= 0) 4 else it }
                val current = runCatching { ShortcutManagerCompat.getDynamicShortcuts(context) }
                    .getOrDefault(emptyList())
                    .filterNot { it.id == PREFIX + name }
                    .take((max - 1).coerceAtLeast(1))
                runCatching {
                    ShortcutManagerCompat.setDynamicShortcuts(context, current + info)
                }
            }
        }

        val callback = runCatching {
            android.app.PendingIntent.getBroadcast(
                context,
                0,
                Intent(context, PinResultReceiver::class.java)
                    .setAction(PinResultReceiver.ACTION_PIN_RESULT)
                    .putExtra(PinResultReceiver.EXTRA_NAME, name),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
            )
        }.getOrNull()

        // Both paths, and which one was used, because the compat layer can refuse
        // where the platform does not.
        // Not folded into a boolean: the platform throws IllegalStateException when
        // there is no foreground activity, and a caught exception reported as
        // "false" is how a cause gets hidden.
        var error: String? = null
        val compat = runCatching {
            ShortcutManagerCompat.requestPinShortcut(context, info, callback?.intentSender)
        }.onFailure { failure ->
            error = failure::class.java.simpleName + ": " + (failure.message ?: "")
        }.getOrDefault(false)
        val platform = runCatching {
            val platformInfo = info.toShortcutInfo() ?: return@runCatching false
            if (callback != null) {
                shortcuts?.requestPinShortcut(platformInfo, callback.intentSender) ?: false
            } else {
                shortcuts?.requestPinShortcut(platformInfo, null) ?: false
            }
        }.getOrDefault(false)

        val intent = info.intent
        Journal.record(
            "pin shortcut for '$name': " +
                "supported=$supported, maxPerActivity=$maxCount, alreadyDynamic=$alreadyDynamic, " +
                "intent=${intent?.component?.flattenToShortString()} action=${intent?.action}, " +
                "icon=${if (info.icon != null) "set" else "missing"}, " +
                "compat.requestPinShortcut=$compat, platform.requestPinShortcut=$platform" +
                (error?.let { ", error=$it" } ?: ""),
            0,
            "",
        )
        return PinResult(supported, compat || platform, error)
    }

    fun sync(context: Context, names: List<String>, openStraightIntoDesktop: Boolean) {
        // Every entry is built by info(), which reads the stored look: the label is
        // the display name and the icon is the chosen mark on the chosen accent.
        //
        // A launcher allows only so many dynamic shortcuts (four or five on a
        // phone), and setDynamicShortcuts throws when given more. That is not a
        // condition to crash on: the list is capped and the cap is written down.
        val max = runCatching { ShortcutManagerCompat.getMaxShortcutCountPerActivity(context) }
            .getOrDefault(4)
            .let { if (it <= 0) 4 else it }
        Journal.record(
            "shortcut sync asked for: " + names.joinToString(", ") + " (cap $max)",
            0,
            "",
        )
        val kept = names.take(max)
        val dropped = names.drop(max)

        val wanted = kept.mapIndexedNotNull { index, name ->
            val full = runCatching {
                ShortcutInfoCompat.Builder(info(context, name, openStraightIntoDesktop))
                    .setRank(index)
                    .build()
            }.onFailure { failure ->
                Journal.record(
                    "building the shortcut for '$name' failed",
                    -1,
                    failure::class.java.simpleName + ": " + (failure.message ?: ""),
                )
            }.getOrNull()
            if (full != null) return@mapIndexedNotNull full

            // Second attempt: the same entry built here, without the look path.
            val plain = runCatching {
                ShortcutInfoCompat.Builder(context, PREFIX + name)
                    .setShortLabel(dev.auroxion.distros.data.DistroLook.displayName(name).take(14))
                    .setLongLabel(dev.auroxion.distros.data.DistroLook.displayName(name))
                    .setIcon(iconFor(context, name))
                    .setIntent(
                        Intent(Intent.ACTION_MAIN)
                            .setComponent(android.content.ComponentName(context, StartingActivity::class.java))
                            .addCategory(Intent.CATEGORY_LAUNCHER)
                            .putExtra(StartingActivity.EXTRA_NAME, name)
                    )
                    .setRank(index)
                    .build()
            }.onFailure { failure ->
                Journal.record(
                    "the plain shortcut for '$name' failed too",
                    -1,
                    failure::class.java.simpleName + ": " + (failure.message ?: ""),
                )
            }.getOrNull()
            if (plain != null) return@mapIndexedNotNull plain

            // Third attempt: the least a launcher can hold, so the distro is at
            // least in the menu rather than silently gone.
            runCatching {
                ShortcutInfoCompat.Builder(context, PREFIX + name)
                    .setShortLabel(name.take(14))
                    .setLongLabel(name)
                    .setIcon(IconCompat.createWithResource(context, R.drawable.ic_launcher_foreground))
                    .setIntent(
                        Intent(Intent.ACTION_MAIN)
                            .setComponent(android.content.ComponentName(context, dev.auroxion.distros.MainActivity::class.java))
                            .addCategory(Intent.CATEGORY_LAUNCHER)
                    )
                    .setRank(index)
                    .build()
            }.onFailure { failure ->
                Journal.record(
                    "the minimal shortcut for '$name' failed; it will be missing from the menu",
                    -1,
                    failure::class.java.simpleName + ": " + (failure.message ?: ""),
                )
            }.getOrNull()
        }
        val existing = runCatching { ShortcutManagerCompat.getDynamicShortcuts(context) }
            .getOrDefault(emptyList())
        val keep = wanted.map { it.id }.toSet()
        val stale = existing.filter { it.id !in keep }.map { it.id }

        val result = runCatching {
            // The launcher caches a shortcut's icon by its id. Publishing the same id
            // with a new bitmap is not always enough for it to redraw, so the list is
            // cleared first and then published: the ids are new to the launcher's
            // cache and the composed icons are what it draws.
            ShortcutManagerCompat.removeAllDynamicShortcuts(context)
            ShortcutManagerCompat.setDynamicShortcuts(context, wanted)
            if (stale.isNotEmpty()) ShortcutManagerCompat.removeLongLivedShortcuts(context, stale)
        }
        result.onFailure { failure ->
            Journal.record(
                "publishing the dynamic shortcuts failed",
                -1,
                failure::class.java.simpleName + ": " + (failure.message ?: ""),
            )
        }
        val held = runCatching { ShortcutManagerCompat.getDynamicShortcuts(context) }
            .getOrDefault(emptyList())
            .map { it.id }
        Journal.record(
            "shortcuts held after sync: " + held.joinToString(", "),
            if (held.size == wanted.size) 0 else -1,
            "",
        )
        Journal.record(
            "shortcuts synced: ${wanted.size} published, cap $max" +
                if (dropped.isEmpty()) "" else ", ${dropped.size} not shown (over the launcher's cap): ${dropped.joinToString(", ")}",
            if (result.isSuccess) 0 else -1,
            "",
        )
    }
}
