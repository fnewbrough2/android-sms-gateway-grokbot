package me.capcom.smsgateway.modules.gbconfig.sync

/**
 * Which file in the config folder counts. Every app that reads `Documents/GrokBot` should choose
 * the same one, the README describes these rules.
 */
object ConfigFileNames {
    const val ENCRYPTED = "bots.gbconfig.enc"
    const val PLAIN = "bots.gbconfig.json"

    private val BY_PRIORITY: List<(String) -> Boolean> = listOf(
        { it.equals(ENCRYPTED, ignoreCase = true) },
        { it.equals(PLAIN, ignoreCase = true) },
        { it.endsWith(".gbconfig.enc", ignoreCase = true) },
        { it.endsWith(".gbconfig.json", ignoreCase = true) },
    )

    /** Of several files with other names, the newest one wins. */
    fun pick(files: List<FolderFile>): FolderFile? = BY_PRIORITY.firstNotNullOfOrNull { matches ->
        files.filter { matches(it.name) }
            .sortedWith(compareByDescending<FolderFile> { it.modifiedAt }.thenBy { it.name })
            .firstOrNull()
    }
}

data class FolderFile(val id: String, val name: String, val modifiedAt: Long)
