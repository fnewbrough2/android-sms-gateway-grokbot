package me.capcom.smsgateway.modules.avatars

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Turns any picture into the small square that is stored, sent to the car and exported. */
object AvatarImages {
    const val SIZE = 128
    const val MAX_BYTES = 64 * 1024
    private const val QUALITY = 80

    /** A tiny file can claim to be a huge picture. */
    private const val MAX_PIXELS = 4_000_000L

    /**
     * The center of the picture as WebP, without its metadata: a photo says where it was taken.
     *
     * @param open is called more than once
     * @return null when this is no picture that Android can read
     */
    @Throws(IOException::class)
    fun normalize(open: () -> InputStream): ByteArray? {
        val source = read(open) ?: return null
        val square = square(source, orientation(open))
        source.recycle()
        return ByteArrayOutputStream().use { out ->
            @Suppress("DEPRECATION")
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY
            else Bitmap.CompressFormat.WEBP
            val isEncoded = square.compress(format, QUALITY, out)
            square.recycle()
            out.toByteArray().takeIf { isEncoded && it.size <= MAX_BYTES }
        }
    }

    /** A picture from an export stays as it is, so that it doesn't get worse with each import. */
    fun normalize(image: ByteArray): ByteArray? =
        if (isNormalized(image) && decode(image) != null) image else normalize { image.inputStream() }

    fun decode(image: ByteArray): Bitmap? = BitmapFactory.decodeByteArray(image, 0, image.size)

    private fun read(open: () -> InputStream): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
        }
        return open().use { BitmapFactory.decodeStream(it, null, options) }
    }

    /** The largest power of 2 that leaves enough pixels, or a larger one if those are too many. */
    internal fun sampleSize(width: Int, height: Int): Int {
        var size = 1
        while (minOf(width, height) / (size * 2) >= SIZE) size *= 2
        while (width.toLong() / size * (height / size) > MAX_PIXELS) size *= 2
        return size
    }

    private fun orientation(open: () -> InputStream): Matrix {
        val exif = try {
            open().use(::ExifInterface)
        } catch (_: IOException) {
            return Matrix()
        }
        return Matrix().apply {
            if (exif.isFlipped) postScale(-1f, 1f)
            postRotate(exif.rotationDegrees.toFloat())
        }
    }

    private fun square(source: Bitmap, orientation: Matrix): Bitmap {
        val scale = SIZE.toFloat() / minOf(source.width, source.height)
        val matrix = Matrix().apply {
            postTranslate(-source.width / 2f, -source.height / 2f)
            postConcat(orientation)
            postScale(scale, scale)
            postTranslate(SIZE / 2f, SIZE / 2f)
        }
        return Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888).apply {
            // Transparent parts would be black on some screens.
            eraseColor(Color.WHITE)
            Canvas(this).drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
            setHasAlpha(false)
        }
    }

    /** A lossy WebP of the right size with nothing in it but the picture and its colors. */
    private fun isNormalized(image: ByteArray): Boolean {
        if (image.size < 12 || image.size > MAX_BYTES) return false
        val data = ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN)
        fun name() = String(ByteArray(4).also(data::get), Charsets.ISO_8859_1)

        if (name() != "RIFF" || data.getInt() != image.size - 8 || name() != "WEBP") return false
        while (data.remaining() >= 8) {
            if (name() !in PICTURE_CHUNKS) return false
            val size = data.getInt()
            // Chunks have an even length.
            val end = data.position().toLong() + size + (size and 1)
            if (size < 0 || end > image.size) return false
            data.position(end.toInt())
        }
        if (data.hasRemaining()) return false

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(image, 0, image.size, bounds)
        return bounds.outWidth == SIZE && bounds.outHeight == SIZE
    }

    private val PICTURE_CHUNKS = setOf("VP8 ", "VP8X", "ICCP")
}
