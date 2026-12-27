package me.capcom.smsgateway.modules.auto

/**
 * Decides whether a name can be shown and read aloud in the car.
 *
 * Names are free text: a contact can be saved as its number, an RCS sender chooses their own, and a
 * bot can be called anything. A name that could contain a number, a code, an address or a key is
 * dropped as a whole, because what is left after cutting would still be a guess.
 */
object SafeName {
    private const val MAX_LENGTH = 40

    private val INVISIBLE = Regex("\\p{Cf}+")
    private val SPACE = Regex("[\\s\\p{Z}\\p{Cc}]+")

    /** Four digits, however they are separated, are enough for a PIN. */
    private val DIGITS = Regex("\\p{Nd}(?:[^\\p{L}\\p{Nd}]*\\p{Nd}){3}")
    private val ADDRESS = Regex("://|@|www\\.|[\\p{L}\\p{Nd}-]\\.\\p{L}{2,}", RegexOption.IGNORE_CASE)
    private val KEY = Regex("whk_|\\S{24}", RegexOption.IGNORE_CASE)

    /** @return the name to show, or null when it needs a generic one */
    fun of(name: String?): String? {
        val clean = name.orEmpty().replace(INVISIBLE, "").replace(SPACE, " ").trim()
        if (clean.none(Char::isLetter)) return null
        if (listOf(DIGITS, ADDRESS, KEY).any { it.containsMatchIn(clean) }) return null
        if (clean.length <= MAX_LENGTH) return clean
        // Half of an emoji is not a character.
        val end = if (clean[MAX_LENGTH - 1].isHighSurrogate()) MAX_LENGTH - 1 else MAX_LENGTH
        return clean.take(end).trimEnd() + "…"
    }
}
