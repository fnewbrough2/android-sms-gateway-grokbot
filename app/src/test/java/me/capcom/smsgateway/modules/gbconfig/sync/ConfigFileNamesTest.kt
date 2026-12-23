package me.capcom.smsgateway.modules.gbconfig.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConfigFileNamesTest {
    /** Later names are newer. */
    private fun pick(vararg names: String): String? =
        ConfigFileNames.pick(names.mapIndexed { i, name -> FolderFile("$i", name, i.toLong()) })?.name

    @Test
    fun `the encrypted standard file comes first, whatever is newer`() {
        assertEquals(
            "bots.gbconfig.enc",
            pick("bots.gbconfig.enc", "bots.gbconfig.json", "a.gbconfig.enc", "a.gbconfig.json")
        )
        assertEquals("bots.gbconfig.enc", pick("a.gbconfig.json", "bots.gbconfig.json", "bots.gbconfig.enc"))
    }

    @Test
    fun `the plain standard file comes before every other name`() {
        assertEquals("bots.gbconfig.json", pick("bots.gbconfig.json", "a.gbconfig.enc", "a.gbconfig.json"))
    }

    @Test
    fun `other names count when there is no standard file`() {
        assertEquals("team.gbconfig.enc", pick("team.gbconfig.enc", "team.gbconfig.json"))
        assertEquals("team.gbconfig.json", pick("notes.txt", "team.gbconfig.json"))
    }

    @Test
    fun `the newest of several other names wins, then the first in the alphabet`() {
        assertEquals("a.gbconfig.enc", pick("c.gbconfig.enc", "b.gbconfig.enc", "a.gbconfig.enc"))

        val same = listOf("b.gbconfig.enc", "a.gbconfig.enc").map { FolderFile(it, it, 7) }
        assertEquals("a.gbconfig.enc", ConfigFileNames.pick(same)?.name)
    }

    @Test
    fun `upper and lower case don't matter`() {
        assertEquals("Bots.GBConfig.ENC", pick("Bots.GBConfig.ENC", "bots.gbconfig.json"))
        assertEquals("Team.GbConfig.Json", pick("Team.GbConfig.Json"))
    }

    @Test
    fun `other files are ignored`() {
        assertNull(pick())
        assertNull(pick("bots.json", "gbconfig.enc", "bots.gbconfig", "bots.gbconfig.enc.part", "bots.gbconfig (1).enc"))
    }
}
