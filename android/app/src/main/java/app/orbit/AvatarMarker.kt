package app.orbit

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import androidx.compose.ui.graphics.toArgb

/** Round map pin with the member's initials, like the avatars in the list. */
object AvatarMarker {
    fun initials(name: String) =
        name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(2).joinToString("") { it.first().uppercase() }.ifEmpty { "?" }

    fun drawable(res: Resources, id: String, name: String, sos: Boolean, paused: Boolean): BitmapDrawable {
        val d = res.displayMetrics.density
        val size = (48 * d).toInt()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = size / 2f
        p.color = android.graphics.Color.WHITE
        p.setShadowLayer(4 * d, 0f, 1.5f * d, 0x40000000)
        c.drawCircle(r, r, r - 4 * d, p)
        p.clearShadowLayer()
        p.color = when {
            sos -> OrbitColors.Sos.toArgb()
            paused -> OrbitColors.Paused.toArgb()
            else -> OrbitColors.forId(id).toArgb()
        }
        c.drawCircle(r, r, r - 7 * d, p)
        p.color = android.graphics.Color.WHITE
        p.textSize = 15 * d
        p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        p.textAlign = Paint.Align.CENTER
        c.drawText(initials(name), r, r - (p.descent() + p.ascent()) / 2, p)
        return BitmapDrawable(res, bmp)
    }
}
