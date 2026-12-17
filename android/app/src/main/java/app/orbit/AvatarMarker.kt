package app.orbit

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import androidx.compose.ui.graphics.toArgb

/**
 * Round map pin with the member's initials, like the avatars in the list.
 * Spec: 50 dp circle, 13 dp bold white initials, 3 dp white ring,
 * shadow 0 6 14 black 30 %. Your own pin also gets two soft rings in its colour.
 */
object AvatarMarker {
    fun initials(name: String) =
        name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(2).joinToString("") { it.first().uppercase() }.ifEmpty { "?" }

    private const val PIN = 50f
    private val cache = HashMap<String, BitmapDrawable>()

    fun drawable(res: Resources, id: String, name: String, sos: Boolean, paused: Boolean, mine: Boolean = false): BitmapDrawable {
        val color = when {
            sos -> OrbitColors.Sos.toArgb()
            paused -> OrbitColors.Paused.toArgb()
            else -> OrbitColors.forId(id).toArgb()
        }
        val key = "$color|${initials(name)}|$mine|${res.displayMetrics.density}"
        // Pins are redrawn on every map update; reuse the bitmap.
        return cache.getOrPut(key) { draw(res, color, initials(name), mine) }
    }

    private fun draw(res: Resources, color: Int, text: String, mine: Boolean): BitmapDrawable {
        val d = res.displayMetrics.density
        // Room for the shadow (blur 14, offset 6) or for the pulse rings.
        val full = if (mine) 108f else PIN + 2 * 22f
        val size = (full * d).toInt()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = size / 2f
        if (mine) {
            p.color = color; p.alpha = (0.12f * 255).toInt()
            c.drawCircle(r, r, 54f * d, p)
            p.alpha = (0.22f * 255).toInt()
            c.drawCircle(r, r, 39f * d, p)
            p.alpha = 255
        }
        // White ring (3 dp) with the drop shadow.
        p.color = android.graphics.Color.WHITE
        p.setShadowLayer(7f * d, 0f, 6f * d, 0x4D000000)
        c.drawCircle(r, r, PIN / 2 * d, p)
        p.clearShadowLayer()
        p.color = color
        c.drawCircle(r, r, (PIN / 2 - 3f) * d, p)
        p.color = android.graphics.Color.WHITE
        p.textSize = 13 * d
        p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        p.textAlign = Paint.Align.CENTER
        c.drawText(text, r, r - (p.descent() + p.ascent()) / 2, p)
        return BitmapDrawable(res, bmp)
    }
}
