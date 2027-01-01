package et.alpha.mezgeb.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTextTest {

    private fun finds(typed: String, name: String, phone: String? = null) =
        SearchText.matches(typed, name, phone)

    @Test
    fun `a name is found by any part of it, in any case, with a space the keyboard added`() {
        assertTrue(finds("Abe", "Abebe"))
        assertTrue(finds("abebe ", "Abebe"))
        assertTrue(finds("", "Abebe"))
        assertFalse(finds("zzz", "Abebe", "+251900000001"))
    }

    @Test
    fun `percent and underscore are letters, not wildcards`() {
        assertFalse(finds("%", "Abebe", "+251900000001"))
        assertTrue(finds("_", "Shop_2"))
        assertFalse(finds("_", "Abebe"))
    }

    @Test
    fun `an Amharic name is found however its same-sounding letters are typed`() {
        assertTrue(finds("አለሙ", "ዓለሙ"))
        assertTrue(finds("ሃና", "ሐና በቀለ"))
        assertTrue(finds("ሰላም", "ሠላም"))
        assertFalse(finds("ሳራ", "ሻራ"))
    }

    @Test
    fun `a phone is found however it is written`() {
        for (saved in listOf("+251911234567", "0911234567", "0911 23 45 67")) {
            for (typed in listOf("0911", "0911 23 45 67", "+251911234567", "+251 911", "4567")) {
                assertTrue("$typed finds $saved", finds(typed, "Abebe", saved))
            }
            assertFalse(finds("0922", "Abebe", saved))
        }
    }

    @Test
    fun `only a phone number or a piece of one is searched as a phone`() {
        assertEquals("911", SearchText.phoneDigits("0911"))
        assertEquals("251", SearchText.phoneDigits("251"))
        assertNull(SearchText.phoneDigits("CGT0911"))
        assertNull(SearchText.phoneDigits("0"))
        assertNull(SearchText.phoneDigits(" "))
        assertNull(SearchText.phoneDigits(null))
    }
}
