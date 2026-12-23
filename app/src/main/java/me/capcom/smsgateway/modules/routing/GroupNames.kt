package me.capcom.smsgateway.modules.routing

/** Group titles match after trimming and ignoring case. ` Family ` and `family` are the same chat. */
object GroupNames {
    fun key(title: String?): String = title?.trim()?.lowercase().orEmpty()

    fun same(rule: String?, title: String?): Boolean {
        val left = key(rule)
        val right = key(title)
        return left.isNotEmpty() && left == right
    }
}
