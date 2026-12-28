package me.capcom.smsgateway.modules.avatars

import android.graphics.Bitmap
import android.graphics.Color
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.data.AppDatabase
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.testing.Pictures
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BotAvatarsTest {
    @get:Rule
    val gateway = GatewayRule()

    private val avatars by lazy { gateway.get<BotAvatars>() }
    private val targets by lazy { gateway.get<WebhookTargetsService>() }

    @Test
    fun `a picture is decoded once, until it is replaced or removed`() {
        val atlas = gateway.addTarget("/atlas")
        gateway.addTarget("/juno")
        assertEquals(emptyMap<String, Bitmap>(), avatars.getAll())

        avatars.set(atlas.id, Pictures.avatar(Color.RED))
        val red = avatars.getAll().getValue(atlas.id)
        assertEquals(setOf(atlas.id), avatars.getAll().keys)
        assertTrue(Pictures.isLike(Color.RED, red.getPixel(64, 64)))
        assertSame(red, avatars.getAll().getValue(atlas.id))
        assertSame(red, runBlocking { avatars.observe().first() }.getValue(atlas.id))

        avatars.set(atlas.id, Pictures.avatar(Color.BLUE))
        val blue = avatars.getAll().getValue(atlas.id)
        assertNotSame(red, blue)
        assertTrue(Pictures.isLike(Color.BLUE, blue.getPixel(64, 64)))

        avatars.set(atlas.id, null)
        assertEquals(emptyMap<String, Bitmap>(), avatars.getAll())
        assertNull(avatars.getImage(atlas.id))
    }

    @Test
    fun `saving a bot keeps its picture and deleting it takes the picture along`() {
        val atlas = gateway.addTarget("/atlas")
        val juno = gateway.addTarget("/juno")
        val image = Pictures.avatar(Color.RED)
        avatars.set(atlas.id, image)
        avatars.set(juno.id, image)

        targets.save(atlas.copy(name = "Titan"), null)
        targets.setEnabled(atlas.id, false)
        targets.setDefault(juno.id)
        assertArrayEquals(image, avatars.getImage(atlas.id))

        targets.delete(atlas.id)
        assertEquals(setOf(juno.id), avatars.getAll().keys)
        assertEquals(listOf(juno.id), gateway.get<AppDatabase>().botAvatarsDao().getVersions().map { it.botId })
    }

    @Test
    fun `a damaged picture is treated as none`() {
        val atlas = gateway.addTarget()
        avatars.set(atlas.id, byteArrayOf(1, 2, 3))
        assertEquals(emptyMap<String, Bitmap>(), avatars.getAll())
    }

    @Test
    fun `more pictures than the cache holds still work`() {
        val bots = (0 until 80).map { gateway.addTarget("/$it") }
        bots.forEachIndexed { index, bot -> avatars.set(bot.id, Pictures.avatar(Color.rgb(index * 3, 0, 0))) }
        repeat(2) { assertEquals(bots.map { it.id }.toSet(), avatars.getAll().keys) }
    }

    @Test
    fun `initials are drawn once per letters and color`() {
        assertSame(avatars.initials("Atlas", "id"), avatars.initials("Atlas", "id"))
        assertNotSame(avatars.initials("Atlas", "id"), avatars.initials("Juno", "id"))
    }
}
