package me.capcom.smsgateway.modules.avatars

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import androidx.core.graphics.drawable.toBitmap
import java.text.BreakIterator

/**
 * The picture of a bot that has none: its initials on a color of its own. It fills a square, and
 * the view cuts the circle out of it.
 *
 * @param seed decides the color, so it has to stay the same when the bot gets a new name
 */
class InitialsDrawable(name: String, seed: String) : Drawable() {
    val initials: String = initials(name)
    val color: Int = COLORS[Math.floorMod(seed.hashCode(), COLORS.size)]

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    override fun draw(canvas: Canvas) {
        val background = Paint().apply { color = this@InitialsDrawable.color }
        canvas.drawRect(bounds, background)
        paint.textSize = minOf(bounds.width(), bounds.height()) * TEXT_SIZE
        val baseline = bounds.exactCenterY() - (paint.ascent() + paint.descent()) / 2
        canvas.drawText(initials, bounds.exactCenterX(), baseline, paint)
    }

    fun toBitmap(): Bitmap = toBitmap(AvatarImages.SIZE, AvatarImages.SIZE)

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE

    companion object {
        private const val TEXT_SIZE = 0.42f
        private val WORD = Regex("[\\p{L}\\p{Nd}][\\p{L}\\p{M}\\p{Nd}'’]*")

        /** Dark enough for white letters in both themes. */
        internal val COLORS = listOf(
            0xFFC62828, 0xFFAD1457, 0xFF6A1B9A, 0xFF4527A0, 0xFF283593, 0xFF1565C0,
            0xFF00695C, 0xFF2E7D32, 0xFF9E3D00, 0xFF4E342E, 0xFF37474F, 0xFF006978,
        ).map { it.toInt() }

        /** `Grok Bot` is GB and `Atlas` is A. A name without letters shows its first character. */
        internal fun initials(name: String): String {
            val words = WORD.findAll(name).take(2).map { it.value }.toList()
            if (words.isEmpty()) return firstCharacter(name.trim())
            return words.joinToString("") { String(Character.toChars(Character.toTitleCase(it.codePointAt(0)))) }
        }

        /** An emoji can consist of several code points. */
        private fun firstCharacter(text: String): String {
            if (text.isEmpty()) return "?"
            val end = BreakIterator.getCharacterInstance().apply { setText(text) }.next()
            return text.substring(0, end)
        }
    }
}
