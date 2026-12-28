package me.capcom.smsgateway.testing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import me.capcom.smsgateway.modules.avatars.AvatarImages
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/** Pictures that are drawn here, so that no photo is in the repository. */
object Pictures {
    fun draw(width: Int, height: Int, draw: Canvas.() -> Unit): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { Canvas(it).draw() }

    fun Canvas.fill(color: Int, left: Int, top: Int, right: Int, bottom: Int) =
        drawRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), Paint().apply { this.color = color })

    fun Bitmap.encode(format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG): ByteArray =
        ByteArrayOutputStream().also { check(compress(format, 95, it)) }.toByteArray()

    /** As it is stored, in one color. */
    fun avatar(color: Int): ByteArray =
        AvatarImages.normalize(draw(200, 200) { drawColor(color) }.encode())!!

    /** WebP and JPEG change colors a little. */
    fun isLike(expected: Int, actual: Int): Boolean =
        listOf(Color::red, Color::green, Color::blue).all { abs(it(expected) - it(actual)) < 40 }
}
