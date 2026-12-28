package me.capcom.smsgateway.modules.avatars

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import me.capcom.smsgateway.testing.Pictures
import me.capcom.smsgateway.testing.Pictures.encode
import me.capcom.smsgateway.testing.Pictures.fill
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random

@RunWith(RobolectricTestRunner::class)
class AvatarImagesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun normalized(image: ByteArray): Pair<ByteArray, Bitmap> {
        val stored = AvatarImages.normalize(image)!!
        val bitmap = AvatarImages.decode(stored)!!
        assertEquals(128 to 128, bitmap.width to bitmap.height)
        assertEquals("RIFF", String(stored, 0, 4))
        assertEquals("WEBP", String(stored, 8, 4))
        return stored to bitmap
    }

    private fun Bitmap.assertColor(expected: Int, x: Int, y: Int) =
        assertTrue("$x,$y is ${Integer.toHexString(getPixel(x, y))}", Pictures.isLike(expected, getPixel(x, y)))

    /** Its left half is red and its right half is blue, with green on the parts that get cut off. */
    private fun landscape(width: Int, height: Int) = Pictures.draw(width, height) {
        drawColor(Color.GREEN)
        val left = (width - height) / 2
        fill(Color.RED, left, 0, width / 2, height)
        fill(Color.BLUE, width / 2, 0, left + height, height)
    }

    @Test
    fun `a large photo becomes a small square of its center`() {
        listOf(Bitmap.CompressFormat.JPEG, Bitmap.CompressFormat.PNG, Bitmap.CompressFormat.WEBP_LOSSY).forEach {
            val (_, bitmap) = normalized(landscape(1600, 900).encode(it))
            listOf(3, 64, 124).forEach { y ->
                bitmap.assertColor(Color.RED, 4, y)
                bitmap.assertColor(Color.BLUE, 123, y)
            }
        }
    }

    @Test
    fun `a picture that is smaller than the square fills it`() {
        val (_, bitmap) = normalized(landscape(40, 20).encode())
        bitmap.assertColor(Color.RED, 20, 64)
        bitmap.assertColor(Color.BLUE, 108, 64)
    }

    @Test
    fun `even a busy picture stays small`() {
        val random = Random(1)
        val busy = Pictures.draw(512, 512) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            repeat(600) {
                paint.color = Color.BLACK or random.nextInt(0x1000000)
                drawCircle(random.nextInt(512).toFloat(), random.nextInt(512).toFloat(), 4f + random.nextInt(40), paint)
            }
        }
        val (stored, _) = normalized(busy.encode())
        assertTrue("${stored.size} bytes", stored.size in 1_000..12_000)
    }

    @Test
    fun `a photo is turned upright and loses its place and camera`() {
        val file = folder.newFile("photo.jpg")
        file.writeBytes(landscape(600, 400).encode(Bitmap.CompressFormat.JPEG))
        ExifInterface(file).run {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            setAttribute(ExifInterface.TAG_MODEL, "Example Camera")
            setLatLong(12.5, 45.25)
            saveAttributes()
        }
        assertTrue("Example Camera" in String(file.readBytes(), Charsets.ISO_8859_1))

        val (stored, bitmap) = normalized(file.readBytes())

        // What was on the left is on top after a quarter turn clockwise.
        bitmap.assertColor(Color.RED, 64, 10)
        bitmap.assertColor(Color.BLUE, 64, 117)
        val text = String(stored, Charsets.ISO_8859_1)
        assertFalse("Example Camera" in text)
        assertFalse("EXIF" in text)
        assertNull(ExifInterface(stored.inputStream()).latLong)
    }

    @Test
    fun `a mirrored photo is mirrored back`() {
        val file = folder.newFile("selfie.jpg")
        file.writeBytes(landscape(300, 200).encode(Bitmap.CompressFormat.JPEG))
        ExifInterface(file).run {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_FLIP_HORIZONTAL.toString())
            saveAttributes()
        }
        val (_, bitmap) = normalized(file.readBytes())
        bitmap.assertColor(Color.BLUE, 10, 64)
        bitmap.assertColor(Color.RED, 117, 64)
    }

    @Test
    fun `transparent parts become white`() {
        val (_, bitmap) = normalized(Pictures.draw(200, 200) { fill(Color.RED, 50, 50, 150, 150) }.encode())
        bitmap.assertColor(Color.WHITE, 5, 5)
        bitmap.assertColor(Color.RED, 64, 64)
        assertFalse(bitmap.hasAlpha())
    }

    @Test
    fun `a stored picture is not compressed again`() {
        val stored = AvatarImages.normalize(landscape(600, 400).encode())!!
        assertArrayEquals(stored, AvatarImages.normalize(stored))
    }

    @Test
    fun `a picture of the right size still loses what is hidden in it`() {
        val stored = AvatarImages.normalize(landscape(600, 400).encode())!!
        val secret = "EXIFtaken at home".toByteArray()
        val chunk = ByteBuffer.allocate(8 + 14).order(ByteOrder.LITTLE_ENDIAN)
            .put(secret, 0, 4).putInt(13).put(secret, 4, 13).put(0).array()
        val tagged = (stored + chunk).also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(4, it.size - 8)
        }
        listOf(tagged, stored + "taken at home".toByteArray()).forEach {
            assertFalse("taken at home" in String(normalized(it).first, Charsets.ISO_8859_1))
        }
    }

    @Test
    fun `what isn't a picture is refused`() {
        listOf(ByteArray(0), "hello".toByteArray(), "RIFF\u0000\u0000\u0000\u0000WEBP".toByteArray(), ByteArray(5_000))
            .forEach { assertNull(AvatarImages.normalize(it)) }
    }

    @Test
    fun `huge pictures are read at a fraction of their size`() {
        assertEquals(1, AvatarImages.sampleSize(128, 128))
        assertEquals(1, AvatarImages.sampleSize(255, 900))
        assertEquals(2, AvatarImages.sampleSize(256, 900))
        assertEquals(16, AvatarImages.sampleSize(4000, 3000))
        listOf(60_000 to 60_000, 65_000 to 130, 1 to 65_000, 50_000_000 to 1).forEach { (width, height) ->
            val size = AvatarImages.sampleSize(width, height)
            assertTrue(width.toLong() / size * (height / size) <= 4_000_000)
        }
    }
}
