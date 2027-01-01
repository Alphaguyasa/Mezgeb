package et.alpha.mezgeb.util

/**
 * What a shop types into a search box, against what is stored.
 *
 * Both differ in ways nobody thinks of as a difference: a keyboard adds a space after a
 * suggested word, a number is saved as `+251911234567` and looked up as `0911 23 45 67`,
 * and a name is saved as ዓለሙ and looked up as አለሙ.
 */
object SearchText {

    private const val COUNTRY_CODE = "251"
    private const val PHONE_PUNCTUATION = " +-()"

    /** The typed text ready to compare, or null when nothing was typed. */
    fun query(typed: String?): String? = typed?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * The part of a phone number that is the same however it is written: the digits
     * without the leading `0` or `251`. Null when [text] is not a phone number or a
     * piece of one, so a name or a reference is never searched as a phone.
     */
    fun phoneDigits(text: String?): String? {
        if (text.isNullOrBlank() || text.any { it !in '0'..'9' && it !in PHONE_PUNCTUATION }) return null
        val digits = text.filter { it in '0'..'9' }
        val national = when {
            digits.startsWith("0") -> digits.drop(1)
            digits.length > COUNTRY_CODE.length -> digits.removePrefix(COUNTRY_CODE)
            else -> digits
        }
        return national.takeIf { it.isNotEmpty() }
    }

    /** True when [typed] is part of the customer's name or phone. Blank matches everyone. */
    fun matches(typed: String, name: String, phone: String?): Boolean {
        val query = query(typed) ?: return true
        if (sameSound(name).contains(sameSound(query), ignoreCase = true)) return true
        if (phone == null) return false
        val digits = phoneDigits(query)
        return phone.contains(query, ignoreCase = true) ||
            (digits != null && phoneDigits(phone)?.contains(digits) == true)
    }

    /**
     * [text] with each Amharic letter that has a twin of the same sound written one way
     * (ሀ ሐ ኀ ሃ, ሰ ሠ, አ ዐ ኣ, ጸ ፀ). For comparing only, never for showing.
     */
    fun sameSound(text: String): String = buildString(text.length) {
        for (c in text) {
            val folded = when (c) {
                in '\u1210'..'\u1217' -> c - 0x10 // ሐ to ሀ
                in '\u1280'..'\u1287' -> c - 0x80 // ኀ to ሀ
                in '\u1220'..'\u1227' -> c + 0x10 // ሠ to ሰ
                in '\u12D0'..'\u12D6' -> c - 0x30 // ዐ to አ
                in '\u1340'..'\u1346' -> c - 0x08 // ፀ to ጸ
                else -> c
            }
            append(
                when (folded) {
                    'ሃ' -> 'ሀ'
                    'ኣ' -> 'አ'
                    else -> folded
                },
            )
        }
    }
}
