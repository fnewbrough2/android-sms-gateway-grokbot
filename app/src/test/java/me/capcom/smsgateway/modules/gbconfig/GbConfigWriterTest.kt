package me.capcom.smsgateway.modules.gbconfig

import android.graphics.Color
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import me.capcom.smsgateway.modules.avatars.BotAvatars
import me.capcom.smsgateway.modules.voice.BotVoiceIntros
import me.capcom.smsgateway.modules.filter.FilterRules
import me.capcom.smsgateway.modules.filter.FilterSettings
import me.capcom.smsgateway.modules.routing.RoutingRulesService
import me.capcom.smsgateway.modules.routing.db.RoutingRule
import me.capcom.smsgateway.modules.secrets.SecretStore
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.testing.Pictures
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class GbConfigWriterTest {
    @get:Rule
    val gateway = GatewayRule()

    private val writer by lazy { gateway.get<GbConfigWriter>() }
    private val targets by lazy { gateway.get<WebhookTargetsService>() }
    private val passphrase get() = "correct horse battery staple".toCharArray()

    private fun import(bytes: ByteArray) = gateway.get<ConfigImporter>().run {
        val config = when (val payload = GbConfigReader.read(bytes)) {
            is ConfigPayload.Plain -> payload.config
            is ConfigPayload.Encrypted -> GbConfigReader.readPlain(payload.envelope.decrypt(passphrase))
        }
        apply(plan(config))
    }

    private fun json(bytes: ByteArray) = JsonParser.parseString(String(bytes)).asJsonObject
    private fun JsonObject.bots() = this["bots"].asJsonArray.map { it.asJsonObject }

    @Test
    fun `an export is the shared example that the other tools read`() {
        val example = File(System.getProperty("gbconfig.fixtures")!!, "valid/v1-exported.json").readBytes()
        import(example)

        val exported = writer.writePlain()

        // Rules from one file have the same age, so the phone lists them in any order.
        fun text(bytes: ByteArray) = json(bytes).also { root ->
            listOf(root, root["filters"].asJsonObject).forEach { parent ->
                listOf("routes", "rules").filter(parent::has).forEach { name ->
                    val sorted = parent[name].asJsonArray.sortedBy { it.toString() }
                    parent.add(name, JsonArray().also { sorted.forEach(it::add) })
                }
            }
        }.toString()
        assertEquals(text(example), text(exported))
    }

    @Test
    fun `an import of the own export changes nothing`() {
        gateway.addTarget("/iris")
        val atlas = gateway.addTarget("/atlas") {
            copy(prefixes = listOf("Atlas:", ":"), senders = listOf("Ada"), includeRecent = true, maxBodyBytes = 65536)
        }
        gateway.addTarget("/juno") { copy(prefixes = listOf("atlas", "Juno:")) }
        gateway.get<RoutingRulesService>().run {
            save(newRule(RoutingRule.KIND_GROUP, atlas.id).copy(conversationTitle = "Family"))
        }
        val before = targets.getAll()

        import(writer.writePlain())

        assertEquals(before.map { it.copy(configId = it.id, prefixes = emptyList()) },
            targets.getAll().map { it.copy(prefixes = emptyList()) })
        assertEquals(before.map { it.prefixes.toSet() }, targets.getAll().map { it.prefixes.toSet() })
        assertEquals(atlas.id, gateway.get<RoutingRulesService>().getAll().single().targetBotId)
        assertTrue(before.all { gateway.get<SecretStore>().get(SecretStore.target(it.id)) == GatewayRule.SECRET })
    }

    @Test
    fun `keys are only in an encrypted file`() {
        gateway.addTarget()
        targets.saveImported(listOf(targets.newTarget().copy(name = "No key", url = "https://example.com")), emptyMap())

        val plain = writer.writePlain()
        assertFalse(GatewayRule.SECRET in String(plain))
        assertEquals(listOf("", ""), json(plain).bots().map { it["secret"].asString })

        val file = writer.writeEncrypted(passphrase)
        assertFalse("example.com" in String(file))
        val envelope = (GbConfigReader.read(file) as ConfigPayload.Encrypted).envelope
        assertEquals(
            listOf(GatewayRule.SECRET, ""),
            json(envelope.decrypt(passphrase)).bots().map { it["secret"].asString }
        )
    }

    @Test
    fun `an encrypted export moves everything to a new phone`() {
        gateway.addTarget("/atlas") { copy(prefixes = listOf("Atlas:"), autoReplyEnabled = true) }
        gateway.get<FilterSettings>().rules = FilterRules(blockedSenders = listOf("55501"), dropShortCodes = true)
        val before = targets.getAll()
        val file = writer.writeEncrypted(passphrase)

        before.forEach { targets.delete(it.id) }
        gateway.get<FilterSettings>().rules = FilterRules()
        import(file)

        val after = targets.getAll().single()
        assertEquals(before.single().copy(configId = after.id, createdAt = after.createdAt), after)
        assertEquals(GatewayRule.SECRET, gateway.get<SecretStore>().get(SecretStore.target(after.id)))
        assertEquals(
            FilterRules(blockedSenders = listOf("55501"), dropShortCodes = true), gateway.get<FilterSettings>().rules
        )
    }

    @Test
    fun `every bot gets its own id`() {
        repeat(2) { gateway.addTarget("/$it") { copy(configId = "atlas") } }
        val ids = json(writer.writePlain()).bots().map { it["id"].asString }
        assertEquals(2, ids.toSet().size)
        assertTrue("atlas" in ids)
    }

    @Test
    fun `names with line breaks and routes of deleted bots don't break the file`() {
        gateway.addTarget { copy(name = "Two\nlines") }
        gateway.get<RoutingRulesService>().run {
            saveImported(listOf(newRule(RoutingRule.KIND_CONTACT, "gone").copy(phone = "+15555550100")))
        }
        val config = json(writer.writePlain())
        assertEquals("Two lines", config.bots().single()["name"].asString)
        assertEquals(0, config["routes"].asJsonArray.size())
    }

    @Test
    fun `a config that no phone could import isn't written`() {
        repeat(51) { gateway.addTarget("/$it") }
        assertThrows(GbConfigException::class.java) { writer.writePlain() }
        assertThrows(GbConfigException::class.java) { writer.writeEncrypted(passphrase) }
    }

    @Test
    fun `pictures come back unchanged from both kinds of files`() {
        val avatars = gateway.get<BotAvatars>()
        val atlas = gateway.addTarget("/atlas")
        val juno = gateway.addTarget("/juno")
        val image = Pictures.avatar(Color.RED)
        avatars.set(atlas.id, image)

        listOf(writer.writePlain(), writer.writeEncrypted(passphrase)).forEach { file ->
            targets.delete(atlas.id)
            targets.delete(juno.id)
            import(file)
            assertArrayEquals(image, avatars.getImage(atlas.id))
            assertEquals(setOf(atlas.id), avatars.getAll().keys)
        }
        val bots = json(writer.writePlain()).bots().associateBy { it["id"].asString }
        assertTrue(bots.getValue(atlas.id)["avatar"].asString.startsWith("data:image/webp;base64,"))
        assertFalse("a bot without one looks as before", bots.getValue(juno.id).has("avatar"))
    }

    @Test
    fun `spoken introductions come back unchanged from both kinds of files`() {
        val voices = gateway.get<BotVoiceIntros>()
        val atlas = gateway.addTarget("/atlas")
        val juno = gateway.addTarget("/juno")
        val audio = "OggS".toByteArray(Charsets.ISO_8859_1).copyOf(64)
        voices.set(atlas.id, audio, "audio/ogg")

        listOf(writer.writePlain(), writer.writeEncrypted(passphrase)).forEach { file ->
            voices.set(atlas.id, null, null)
            import(file)
            assertArrayEquals(audio, voices.get(atlas.id)!!.audio)
            assertEquals("audio/ogg", voices.get(atlas.id)!!.mimeType)
            assertNull(voices.get(juno.id))
        }
        val bots = json(writer.writePlain()).bots().associateBy { it["id"].asString }
        assertTrue(bots.getValue(atlas.id)["voiceIntro"].asString.startsWith("data:audio/ogg;base64,"))
        assertFalse(bots.getValue(juno.id).has("voiceIntro"))
    }

    @Test
    fun `50 bots with large pictures fit into one file`() {
        val largest = Pictures.avatar(Color.RED).copyOf(12 * 1024)
        repeat(50) { gateway.get<BotAvatars>().set(gateway.addTarget("/$it").id, largest) }
        val file = writer.writeEncrypted(passphrase)
        assertTrue("${file.size}", file.size in 1_000_000..GbConfigReader.MAX_BYTES)
    }
}
