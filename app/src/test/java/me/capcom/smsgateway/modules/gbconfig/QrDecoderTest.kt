package me.capcom.smsgateway.modules.gbconfig

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

class QrDecoderTest {
    private val decoder = QrDecoder()

    /** A camera frame with the code in it, and with the padding that camera rows have. */
    private class Frame(val width: Int, val height: Int, isDark: (Int, Int) -> Boolean) {
        val rowStride = width + 32
        val luma = ByteArray(rowStride * (height - 1) + width) { index ->
            val x = index % rowStride
            (if (x < width && isDark(x, index / rowStride)) 30 else 220).toByte()
        }
    }

    private fun decode(frame: Frame) = decoder.decode(frame.luma, frame.width, frame.height, frame.rowStride)

    private fun code(text: String, size: Int = 600) = QRCodeWriter()
        .encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"))

    @Test
    fun `an encrypted config from the python tool is read from its picture`() {
        val image: BufferedImage = ImageIO.read(ByteArrayInputStream(SharedFiles.bytes("encrypted-qr.png")))
        val text = decode(Frame(image.width, image.height) { x, y -> image.getRGB(x, y) and 0xFF < 128 })

        val payload = GbConfigReader.read(text!!.toByteArray())
        val plain = (payload as ConfigPayload.Encrypted).envelope.decrypt(SharedFiles.vectors[0].passphrase)
        assertEquals(SharedFiles.vectors[0].plaintext, String(plain))
    }

    @Test
    fun `a plain config is read, also rotated and inverted`() {
        val config = SharedFiles.cases("valid").first().second
        val code = code(config)

        val frames = listOf(
            Frame(1000, 700) { x, y -> x in 200..799 && y in 50..649 && code[x - 200, y - 50] },
            Frame(700, 1000) { x, y -> x in 50..649 && y in 200..799 && code[y - 200, 599 - (x - 50)] },
            Frame(600, 600) { x, y -> !code[x, y] },
        )
        frames.forEach {
            val payload = GbConfigReader.read(decode(it)!!.toByteArray())
            assertTrue(payload is ConfigPayload.Plain)
        }
    }

    @Test
    fun `text outside of ascii survives`() {
        assertEquals("Ødegård 🤖", code("Ødegård 🤖").let { code ->
            decoder.decode(ByteArray(360_000) { if (code[it % 600, it / 600]) 0 else -1 }, 600, 600)
        })
    }

    @Test
    fun `a frame without a code gives nothing and the next one works`() {
        assertNull(decode(Frame(640, 480) { x, y -> (x * 31 + y * 17) % 7 == 0 }))
        val code = code("hello")
        assertEquals("hello", decode(Frame(600, 600) { x, y -> code[x, y] }))
    }
}
