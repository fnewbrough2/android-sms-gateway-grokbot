package me.capcom.smsgateway.modules.avatars

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class InitialsDrawableTest {
    @Test
    fun `initials are the first letters of two words`() {
        mapOf(
            "Atlas" to "A", "grok bot" to "GB", "Bot 3" to "B3", "The night watch" to "TN",
            "  juno-two" to "JT", "Émile" to "É", "Mia's bot" to "MB", "атлас" to "А", "小明" to "小",
            "🤖 Atlas" to "A", "👩‍🚀" to "👩‍🚀", "" to "?", "  " to "?", "#1" to "1",
        ).forEach { (name, initials) -> assertEquals(name, initials, InitialsDrawable.initials(name)) }
    }

    @Test
    fun `every color is dark enough for white letters`() {
        InitialsDrawable.COLORS.forEach {
            assertTrue(Integer.toHexString(it), ColorUtils.calculateContrast(Color.WHITE, it) >= 4.5)
        }
    }

    @Test
    fun `the color belongs to the bot and not to its name`() {
        assertEquals(InitialsDrawable("Atlas", "id-1").color, InitialsDrawable("Titan", "id-1").color)
        assertTrue((1..40).map { InitialsDrawable("Atlas", "id-$it").color }.toSet().size > 5)
    }

    @Test
    fun `the car gets a filled square with letters in the middle`() {
        val drawable = InitialsDrawable("Grok Bot", "id")
        val bitmap = drawable.toBitmap()

        assertEquals(128 to 128, bitmap.width to bitmap.height)
        listOf(0 to 0, 127 to 0, 0 to 127, 127 to 127, 64 to 10).forEach { (x, y) ->
            assertEquals(drawable.color, bitmap.getPixel(x, y))
        }
        val letters = (0 until 128 * 128).filter { bitmap.getPixel(it % 128, it / 128) == Color.WHITE }
        assertTrue(letters.size > 200)
        val columns = letters.map { it % 128 }
        val rows = letters.map { it / 128 }
        assertEquals(63.5, (columns.min() + columns.max()) / 2.0, 4.0)
        assertEquals(63.5, (rows.min() + rows.max()) / 2.0, 6.0)
    }
}
