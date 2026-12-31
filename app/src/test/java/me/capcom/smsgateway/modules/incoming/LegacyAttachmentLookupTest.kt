package me.capcom.smsgateway.modules.incoming

import me.capcom.smsgateway.modules.mms.MmsAttachmentStorage
import me.capcom.smsgateway.testing.GatewayRule
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream

/** The unit suite runs this. The instrumented test covers the same alias on a device. */
@RunWith(RobolectricTestRunner::class)
class LegacyAttachmentLookupTest {
    @get:Rule
    val gateway = GatewayRule()

    @Test
    fun `a bare provider id finds an attachment stored under the old mms hash`() {
        val providerId = "987654321"
        val legacyId = "mms:" + providerId.hashCode()
        val content = byteArrayOf(1, 2, 3, 4, 5)
        val storage = gateway.get<MmsAttachmentStorage>()
        val service = gateway.get<IncomingMessagesService>()
        storage.storeFromStream(
            legacyId,
            42L,
            "photo.jpg",
            "image/jpeg",
            ByteArrayInputStream(content),
        )
        try {
            val found = service.findAttachment(providerId, 42L)
            assertNotNull(found)
            assertArrayEquals(content, found!!.file.readBytes())
            assertNull(service.findAttachment(providerId, 43L))
            assertNull(service.findAttachment("111222333", 42L))
            assertNull(service.findAttachment("mms:111222333", 42L))
        } finally {
            storage.remove(legacyId)
        }
    }
}
