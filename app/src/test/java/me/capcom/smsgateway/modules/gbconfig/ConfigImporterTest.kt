package me.capcom.smsgateway.modules.gbconfig

import android.graphics.Bitmap
import android.graphics.Color
import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.data.AppDatabase
import me.capcom.smsgateway.modules.avatars.BotAvatars
import me.capcom.smsgateway.modules.voice.BotVoiceIntros
import me.capcom.smsgateway.modules.filter.FilterRules
import me.capcom.smsgateway.modules.filter.FilterSettings
import me.capcom.smsgateway.modules.filter.MessageFacts
import me.capcom.smsgateway.modules.filter.UnmatchedPolicy
import me.capcom.smsgateway.modules.filter.WebhookFilterRulesService
import me.capcom.smsgateway.modules.filter.db.WebhookFilterRule
import me.capcom.smsgateway.modules.routing.RoutingRulesService
import me.capcom.smsgateway.modules.routing.db.RoutingRule
import me.capcom.smsgateway.modules.secrets.SecretCipher
import me.capcom.smsgateway.modules.secrets.SecretStore
import me.capcom.smsgateway.modules.targets.MessageRouter
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.testing.Pictures
import me.capcom.smsgateway.testing.Pictures.encode
import me.capcom.smsgateway.testing.TestCipher
import mockwebserver3.MockResponse
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
class ConfigImporterTest {
    @get:Rule
    val gateway = GatewayRule()

    private val importer by lazy { gateway.get<ConfigImporter>() }
    private val targets by lazy { gateway.get<WebhookTargetsService>() }
    private val secrets by lazy { gateway.get<SecretStore>() }
    private val filters by lazy { gateway.get<FilterSettings>() }

    private fun plan(bots: String, filters: String? = null, routes: String? = null): ImportPlan {
        val extra = buildString {
            if (filters != null) append(""", "filters": $filters""")
            if (routes != null) append(""", "routes": $routes""")
        }
        val text = """{"version": 1, "bots": [$bots]$extra}"""
        return importer.plan((GbConfigReader.read(text.toByteArray()) as ConfigPayload.Plain).config)
    }

    private fun import(bots: String, filters: String? = null, routes: String? = null) =
        plan(bots, filters, routes).also(importer::apply)

    private fun secret(target: WebhookTarget) = secrets.get(SecretStore.target(target.id))

    private fun named(name: String) = targets.getAll().single { it.name == name }

    private fun route(text: String) = MessageRouter
        .route(WebHookEvent.SmsReceived, MessageFacts("+15550000000", null, text), targets.getAll())
        .map { it.bot.name }

    @Test
    fun `an update keeps the stored secret and everything the file doesn't mention`() {
        val atlas = gateway.addTarget("/old") {
            copy(
                name = "Old name", isDefault = false, prefixes = listOf("Atlas:", "D:"),
                keywords = listOf("urgent"), senders = listOf("+15551234567"),
                events = listOf("sms:received"), maxBodyBytes = 64 * 1024,
            )
        }

        val plan = import(
            """{"id": "atlas", "name": "Atlas", "prefix": "atlas:", "webhookUrl": "https://example.com/new",
               "authMode": "bearer"}"""
        )

        val result = targets.getAll().single()
        assertEquals(
            atlas.copy(
                name = "Atlas", url = "https://example.com/new", authMode = WebhookAuthMode.BEARER,
                prefixes = listOf("atlas:", "D:"), configId = "atlas",
            ),
            result
        )
        assertEquals(GatewayRule.SECRET, secret(result))
        assertEquals(PlannedBot.Key.Stored, plan.bots.single().key)
        assertTrue(plan.bots.single().usesStoredKeyElsewhere)
        assertEquals(0 to 1, plan.newBots to plan.updatedBots)
    }

    @Test
    fun `a bot replies only after the file or the user turned it on`() {
        fun atlas(option: String) =
            """{"id": "atlas", "name": "Atlas", "webhookUrl": "https://example.com/1"$option}"""

        import(atlas(""))
        assertFalse(named("Atlas").autoReplyEnabled)

        import(atlas(""", "autoReplyEnabled": true"""))
        assertTrue(named("Atlas").autoReplyEnabled)

        import(atlas(""))
        assertTrue("a file that doesn't mention it changes nothing", named("Atlas").autoReplyEnabled)
    }

    @Test
    fun `rules of a bot are imported, kept and removed`() {
        fun atlas(options: String) =
            """{"id": "atlas", "name": "Atlas", "webhookUrl": "https://example.com/1"$options}"""

        import(
            atlas(
                """, "prefix": "atlas:", "morePrefixes": ["A:"], "senders": ["Ada", ""], "keywords": ["urgent"],
                "events": ["sms:sent"], "maxBodyBytes": 65536, "includeRecent": true"""
            )
        )
        val atlas = named("Atlas")
        assertEquals(listOf("atlas:", "A:"), atlas.prefixes)
        assertEquals(listOf("Ada") to listOf("urgent"), atlas.senders to atlas.keywords)
        assertEquals(listOf("sms:sent"), atlas.events)
        assertEquals(65536 to true, atlas.maxBodyBytes to atlas.includeRecent)

        import(atlas(""))
        assertEquals(atlas, named("Atlas"))

        import(atlas(""", "morePrefixes": [], "senders": [], "keywords": []"""))
        assertEquals(atlas.copy(prefixes = listOf("atlas:"), senders = emptyList(), keywords = emptyList()), named("Atlas"))
    }

    @Test
    fun `limits of a bot are imported and kept`() {
        fun atlas(option: String) =
            """{"id": "atlas", "name": "Atlas", "webhookUrl": "https://example.com/1"$option}"""

        import(atlas(""))
        assertEquals(0 to 0, named("Atlas").run { maxDeliveriesPerHour to coalesceWindowSeconds })
        import(atlas(""", "maxDeliveriesPerHour": 180, "coalesceWindowSeconds": 10"""))
        import(atlas(""))
        assertEquals(180 to 10, named("Atlas").run { maxDeliveriesPerHour to coalesceWindowSeconds })
        import(atlas(""", "maxDeliveriesPerHour": 0"""))
        assertEquals(0 to 10, named("Atlas").run { maxDeliveriesPerHour to coalesceWindowSeconds })
    }

    @Test
    fun `the id finds a bot again after its name and prefix changed`() {
        import("""{"id": "atlas", "name": "Atlas", "prefix": "atlas:", "webhookUrl": "https://example.com/1", "secret": "whk_1"}""")
        val before = targets.getAll().single()

        import("""{"id": "atlas", "name": "Titan", "prefix": "titan:", "webhookUrl": "https://example.com/2"}""")

        val after = targets.getAll().single()
        assertEquals(before.id, after.id)
        assertEquals("Titan", after.name)
        assertEquals(listOf("titan:"), after.prefixes)
        assertEquals("whk_1", secret(after))
    }

    @Test
    fun `bots can swap their prefixes`() {
        import(
            """{"id": "a", "name": "A", "prefix": "one:", "webhookUrl": "https://example.com/a", "secret": "whk_a"},
               {"id": "b", "name": "B", "prefix": "two:", "webhookUrl": "https://example.com/b", "secret": "whk_b"}"""
        )
        val plan = import(
            """{"id": "a", "prefix": "two:", "webhookUrl": "https://example.com/a"},
               {"id": "b", "prefix": "one:", "webhookUrl": "https://example.com/b"}"""
        )

        assertEquals(0 to 2, plan.newBots to plan.updatedBots)
        assertEquals(listOf("two:"), named("A").prefixes)
        assertEquals("whk_a", secret(named("A")))
        assertEquals("whk_b", secret(named("B")))
    }

    @Test
    fun `a new secret replaces the stored one and is wiped afterwards`() {
        gateway.addTarget("/atlas") { copy(name = "Atlas", prefixes = listOf("atlas:")) }

        val plan = import("""{"id": "atlas", "prefix": "Atlas", "webhookUrl": "https://example.com", "secret": "whk_new"}""")

        assertEquals("whk_new", secret(named("Atlas")))
        assertEquals(PlannedBot.Key.FromFile, plan.bots.single().key)
        assertTrue(plan.bots.single().secret!!.toByteArray().all { it == 0.toByte() })
        val stored = gateway.context.getSharedPreferences(SecretStore.PREFERENCES_FILE, 0).all
        assertFalse(stored.toString().contains("whk_new"))
    }

    @Test
    fun `new bots without a secret are imported and marked`() {
        val plan = import("""{"id": "atlas", "prefix": "atlas:", "webhookUrl": "https://example.com"}""")

        assertEquals(1 to 0, plan.newBots to plan.updatedBots)
        assertEquals(PlannedBot.Key.Missing, plan.bots.single().key)
        val atlas = targets.getAll().single()
        assertEquals("atlas", atlas.id)
        assertEquals("the id is the name when there is none", "atlas", atlas.name)
        assertEquals(WebhookTargetsService.DEFAULT_EVENTS, atlas.events)
        assertTrue(atlas.enabled)
        assertFalse(targets.hasSecret(atlas.id))

        targets.setSecret(atlas.id, "Bearer whk_typed")
        assertEquals("whk_typed", secret(atlas))
    }

    @Test
    fun `the bot from the setup screen isn't added twice`() {
        val setup = gateway.addTarget { copy(name = "Grok Bot", url = "https://example.com/iris") }

        val plan = import("""{"id": "iris", "name": "Iris", "webhookUrl": "https://example.com/iris"}""")

        assertEquals(1, plan.updatedBots)
        assertEquals(setup.copy(name = "Iris", configId = "iris"), targets.getAll().single())
    }

    @Test
    fun `bots that aren't in the file stay and lose only the default`() {
        val old = gateway.addTarget("/old") { copy(name = "Old") }
        assertTrue(old.isDefault)

        val plan = import(
            """{"id": "atlas", "name": "Atlas", "prefix": "atlas:", "webhookUrl": "https://example.com/d"},
               {"id": "hermes", "name": "Hermes", "isDefault": true, "webhookUrl": "https://example.com/h"}"""
        )

        assertEquals("Hermes", plan.defaultBot?.name)
        assertEquals(old.copy(isDefault = false), named("Old"))
        assertEquals(GatewayRule.SECRET, secret(old))
        assertEquals(listOf("Atlas"), route("atlas: hi"))
        assertEquals(listOf("Hermes"), route("atlases: hi"))
        assertEquals(listOf("Hermes"), route("hello"))
        assertEquals("in the order of the file", listOf("Old", "Atlas", "Hermes"), targets.getAll().sortedBy { it.createdAt }.map { it.name })
    }

    @Test
    fun `the plan tells who gets messages without a prefix`() {
        val atlas = """{"id": "atlas", "prefix": "atlas:", "webhookUrl": "https://example.com/d"}"""
        assertNull(plan(atlas).defaultBot)

        gateway.addTarget("/old") { copy(name = "Old") }
        assertEquals("Old", plan(atlas).defaultBot?.name)

        targets.setEnabled(named("Old").id, false)
        assertNull("it is turned off", plan(atlas).defaultBot)
    }

    @Test
    fun `a default that is taken away leaves none`() {
        gateway.addTarget("/a") { copy(name = "A", prefixes = listOf("a:")) }

        val plan = import("""{"id": "a", "prefix": "a:", "isDefault": false, "webhookUrl": "https://example.com/a"}""")

        assertNull(plan.defaultBot)
        assertEquals(emptyList<String>(), route("hello"))
    }

    @Test
    fun `filters are merged`() {
        filters.rules = FilterRules(blockedSenders = listOf("Spam"), allowedSenders = listOf("+15550000001"))

        import("", """{"dropOtp": true}""")
        assertEquals(
            FilterRules(listOf("Spam"), listOf("+15550000001"), dropOneTimeCodes = true), filters.rules
        )
        assertEquals(30, filters.dedupWindowSeconds)

        import("", """{"allowedSenders": [], "dedupWindowSeconds": 60}""")
        assertEquals(FilterRules(listOf("Spam"), dropOneTimeCodes = true), filters.rules)
        assertEquals(60, filters.dedupWindowSeconds)
    }

    @Test
    fun `a plan changes nothing until it is applied`() {
        plan("""{"id": "atlas", "webhookUrl": "https://example.com", "secret": "whk_d"}""", """{"dropOtp": true}""")

        assertEquals(emptyList<WebhookTarget>(), targets.getAll())
        assertFalse(targets.hasSecret("atlas"))
        assertFalse(filters.rules.dropOneTimeCodes)
    }

    @Test
    fun `importing the same file again changes nothing`() {
        val bots = """{"id": "atlas", "name": "Atlas", "prefix": "atlas:", "webhookUrl": "https://example.com/d", "secret": "whk_d"},
            {"prefix": "juno:", "webhookUrl": "https://example.com/l"}"""
        import(bots)
        val before = targets.getAll()

        assertEquals(0 to 2, import(bots).let { it.newBots to it.updatedBots })
        assertEquals(before, targets.getAll())
        assertNotEquals("a bot without an id gets one", "", before.last().id)
    }

    @Test
    fun `when the keystore fails nothing is imported`() {
        gateway.koin.loadModules(listOf(module {
            single<SecretCipher> {
                object : SecretCipher by TestCipher() {
                    override fun encrypt(plaintext: ByteArray, context: ByteArray): ByteArray =
                        if (String(plaintext) == "whk_b") error("Keystore") else TestCipher().encrypt(plaintext, context)
                }
            }
        }))
        val plan = plan(
            """{"id": "a", "webhookUrl": "https://example.com/a", "secret": "whk_a"},
               {"id": "b", "webhookUrl": "https://example.com/b", "secret": "whk_b"}""",
            """{"dropOtp": true}"""
        )

        assertThrows(IllegalStateException::class.java) { importer.apply(plan) }

        assertEquals(emptyList<WebhookTarget>(), targets.getAll())
        assertFalse(targets.hasSecret("a"))
        assertFalse(filters.rules.dropOneTimeCodes)
        assertTrue(plan.bots.all { bot -> bot.secret!!.toByteArray().all { it == 0.toByte() } })
    }

    @Test
    fun `an imported secret signs the next ping`() = runBlocking {
        gateway.server.enqueue(MockResponse(code = 200))
        import(
            """{"id": "atlas", "name": "Atlas", "prefix": "atlas:", "webhookUrl": "${gateway.url("/atlas")}",
               "authMode": "bearer", "secret": "whk_from_file"}"""
        )

        val result = targets.sendTestPing(named("Atlas"))

        assertTrue(result.error, result.isSuccess)
        assertEquals("Bearer whk_from_file", gateway.takeRequest().headers["Authorization"])
        assertNotNull(gateway.get<AppDatabase>().webhookTargetsDao().get("atlas"))
    }

    @Test
    fun `a file without routes leaves the rules on the phone alone`() {
        import("""{"id": "atlas", "name": "Atlas", "prefix": "atlas:", "webhookUrl": "https://example.com/a"}""")
        val routing = gateway.get<RoutingRulesService>()
        routing.save(routing.newRule(RoutingRule.KIND_CONTACT, named("Atlas").id).copy(phone = "+15555550100"))

        import("""{"id": "atlas", "name": "Atlas", "prefix": "atlas:", "webhookUrl": "https://example.com/b"}""")

        val rule = routing.getAll().single()
        assertEquals("+15555550100", rule.phone)
        assertEquals(named("Atlas").id, rule.targetBotId)
        assertNull(importer.plan((GbConfigReader.read(
            """{"version":1,"bots":[{"id":"atlas","prefix":"atlas:","webhookUrl":"https://example.com/b"}]}""".toByteArray()
        ) as ConfigPayload.Plain).config).routes)
    }

    @Test
    fun `routes are added and a later file updates the same contact`() {
        val plan = import(
            """{"id": "atlas", "name": "Atlas", "prefix": "atlas:", "webhookUrl": "https://example.com/a", "isDefault": true},
               {"id": "juno", "name": "Juno", "prefix": "juno:", "webhookUrl": "https://example.com/j"}""",
            routes = """[
                {"type": "contact", "phone": "+15555550100", "label": "Ada", "bot": "atlas"},
                {"type": "group", "title": "Family", "conversationKey": "conv-family", "bot": "juno", "enabled": false}
            ]"""
        )
        assertEquals(2, plan.routes?.size)

        val routing = gateway.get<RoutingRulesService>()
        assertEquals(setOf(RoutingRule.KIND_CONTACT, RoutingRule.KIND_GROUP), routing.getAll().map { it.kind }.toSet())
        assertEquals("Ada", routing.getAll().single { it.kind == RoutingRule.KIND_CONTACT }.label)
        assertFalse(routing.getAll().single { it.kind == RoutingRule.KIND_GROUP }.enabled)

        import(
            """{"id": "atlas", "name": "Atlas", "prefix": "atlas:", "webhookUrl": "https://example.com/a"},
               {"id": "juno", "name": "Juno", "prefix": "juno:", "webhookUrl": "https://example.com/j"}""",
            routes = """[{"type": "contact", "phone": "555-555-0100", "bot": "juno"}]"""
        )
        val contact = routing.getAll().single { it.kind == RoutingRule.KIND_CONTACT }
        assertEquals(named("Juno").id, contact.targetBotId)
        assertEquals("Ada", contact.label)
        assertEquals(2, routing.getAll().size)
        fun routed(text: String, sender: String) = MessageRouter.route(
            WebHookEvent.SmsReceived,
            MessageFacts(sender, text = text),
            targets.getAll(),
            routing.getAll(),
        ).map { it.bot.name }
        assertEquals(listOf("Juno"), routed("hello", "+15555550100"))
        assertEquals(listOf("Atlas"), routed("atlas: hello", "+15555550100"))
    }

    @Test
    fun `a file without filter rules leaves the rules and the policy alone`() {
        filters.unmatchedPolicy = UnmatchedPolicy.DROP_UNMATCHED
        filters.ignoreSelfEcho = true
        val saved = gateway.get<WebhookFilterRulesService>()
        saved.save(saved.newRule(WebhookFilterRule.ACTION_BLOCK, WebhookFilterRule.MATCH_KEYWORD).copy(value = "promo"))

        import("""{"id": "atlas", "name": "Atlas", "prefix": "atlas:", "webhookUrl": "https://example.com/a"}""")

        assertEquals(UnmatchedPolicy.DROP_UNMATCHED, filters.unmatchedPolicy)
        assertTrue(filters.ignoreSelfEcho)
        assertEquals("promo", saved.getAll().single().value)
    }

    @Test
    fun `filter rules are added and a later file updates the same sender`() {
        import(
            """{"id": "atlas", "name": "Atlas", "prefix": "atlas:", "webhookUrl": "https://example.com/a", "isDefault": true}""",
            filters = """{"unmatchedPolicy": "drop_unmatched", "ignoreSelfEcho": true, "rules": [
                {"action": "block", "match": "keyword", "value": "promo", "label": "Ads"},
                {"action": "allow", "match": "sender", "value": "+1-555-555-0102", "label": "Example"}
            ]}"""
        )
        assertEquals(UnmatchedPolicy.DROP_UNMATCHED, filters.unmatchedPolicy)
        assertTrue(filters.ignoreSelfEcho)

        val saved = gateway.get<WebhookFilterRulesService>()
        assertEquals(setOf(WebhookFilterRule.ACTION_BLOCK, WebhookFilterRule.ACTION_ALLOW), saved.getAll().map { it.action }.toSet())
        val targetsNow = targets.getAll()
        fun routed(sender: String, text: String) = MessageRouter.route(
            WebHookEvent.SmsReceived,
            MessageFacts(sender, text = text),
            targetsNow,
            filters = saved.getAll(),
            policy = filters.unmatchedPolicy,
        ).map { it.bot.name }
        assertEquals(emptyList<String>(), routed("+15555550199", "hello"))
        assertEquals(listOf("Atlas"), routed("555-555-0102", "hello"))
        assertEquals(emptyList<String>(), routed("555-555-0102", "promo code"))

        import(
            """{"id": "atlas", "name": "Atlas", "prefix": "atlas:", "webhookUrl": "https://example.com/a", "isDefault": true}""",
            filters = """{"rules": [{"action": "allow", "match": "sender", "value": "555-555-0102", "enabled": false}]}"""
        )
        val allow = saved.getAll().single { it.action == WebhookFilterRule.ACTION_ALLOW }
        assertFalse(allow.enabled)
        assertEquals("Example", allow.label)
        assertEquals(2, saved.getAll().size)
        assertEquals(UnmatchedPolicy.DROP_UNMATCHED, filters.unmatchedPolicy)
        assertEquals(emptyList<String>(), routed("555-555-0102", "hello"))
    }

    private fun atlasWith(avatar: String?) = """{"id": "atlas", "webhookUrl": "https://example.com/1"${
        avatar?.let { """, "avatar": "$it"""" }.orEmpty()
    }}"""

    private fun uri(type: String, image: ByteArray) =
        "data:image/$type;base64," + Base64.getEncoder().encodeToString(image)

    @Test
    fun `a picture is imported, kept, replaced and removed`() {
        val avatars = gateway.get<BotAvatars>()
        val red = Pictures.avatar(Color.RED)
        import(atlasWith(uri("webp", red)))
        assertArrayEquals(red, avatars.getImage("atlas"))

        import(atlasWith(null))
        assertArrayEquals("a file that doesn't mention it changes nothing", red, avatars.getImage("atlas"))

        val photo = Pictures.draw(300, 200) { drawColor(Color.BLUE) }
        import(atlasWith(uri("jpeg", photo.encode(Bitmap.CompressFormat.JPEG))))
        val blue = avatars.getAll().getValue("atlas")
        assertEquals("a larger picture is made smaller", 128 to 128, blue.width to blue.height)
        assertTrue(Pictures.isLike(Color.BLUE, blue.getPixel(64, 64)))

        import(atlasWith(""))
        assertNull(avatars.getImage("atlas"))
    }

    @Test
    fun `a damaged picture stops the import before anything changes`() {
        val png = Pictures.draw(20, 20) { drawColor(Color.RED) }.encode()
        val damaged = uri("png", png.copyOf(12))
        val error = assertThrows(GbConfigException::class.java) {
            import(atlasWith(null).replace("atlas", "juno") + "," + atlasWith(damaged))
        }
        assertEquals("bots[1].avatar is damaged", error.message)
        assertEquals(emptyList<WebhookTarget>(), targets.getAll())
    }

    @Test
    fun `a spoken introduction is imported, kept, replaced and removed`() {
        val voices = gateway.get<BotVoiceIntros>()
        val ogg = "OggS".toByteArray(Charsets.ISO_8859_1).copyOf(32)
        import(atlasWithVoice(clip("ogg", ogg)))
        assertArrayEquals(ogg, voices.get("atlas")!!.audio)
        assertEquals("audio/ogg", voices.get("atlas")!!.mimeType)

        import(atlasWithVoice(null))
        assertArrayEquals("a file that doesn't mention it changes nothing", ogg, voices.get("atlas")!!.audio)

        val mpeg = byteArrayOf(0xFF.toByte(), 0xFB.toByte()).copyOf(32)
        import(atlasWithVoice(clip("mpeg", mpeg)))
        assertArrayEquals(mpeg, voices.get("atlas")!!.audio)
        assertEquals("audio/mpeg", voices.get("atlas")!!.mimeType)

        import(atlasWithVoice(""))
        assertNull(voices.get("atlas"))
    }

    @Test
    fun `a damaged introduction is left out and the bot is still imported`() {
        val voices = gateway.get<BotVoiceIntros>()
        val ogg = "OggS".toByteArray(Charsets.ISO_8859_1).copyOf(32)
        import(atlasWithVoice(clip("ogg", ogg)))

        val damaged = clip("ogg", "RIFF".toByteArray(Charsets.ISO_8859_1).copyOf(32))
        import(
            """{"id": "juno", "name": "Juno", "prefix": "juno:", "webhookUrl": "https://example.com/2", "voiceIntro": "$damaged"}"""
        )
        assertEquals(setOf("atlas", "juno"), targets.getAll().map { it.configId }.toSet())
        assertArrayEquals(ogg, voices.get("atlas")!!.audio)
        assertNull(voices.get("juno"))
        assertEquals("https://example.com/2", named("Juno").url)
    }

    @Test
    fun `spoken introductions don't show up in logs`() {
        val clip = clip("ogg", "OggS".toByteArray(Charsets.ISO_8859_1).copyOf(32))
        val config = GbConfigReader.readPlain("""{"version": 1, "bots": [${atlasWithVoice(clip)}]}""".toByteArray())
        assertFalse(clip.takeLast(20) in config.toString())
        assertTrue(config.toString().length < 1_000)
    }

    private fun atlasWithVoice(voice: String?) = """{"id": "atlas", "name": "Atlas", "webhookUrl": "https://example.com/1"${
        voice?.let { """, "voiceIntro": "$it"""" }.orEmpty()
    }}"""

    private fun clip(type: String, audio: ByteArray) =
        "data:audio/$type;base64," + Base64.getEncoder().encodeToString(audio)

    @Test
    fun `pictures don't show up in logs`() {
        val picture = uri("webp", Pictures.avatar(Color.RED))
        val config = GbConfigReader.readPlain("""{"version": 1, "bots": [${atlasWith(picture)}]}""".toByteArray())
        assertFalse(picture.takeLast(20) in config.toString())
        assertTrue(config.toString().length < 1_000)
    }
}
