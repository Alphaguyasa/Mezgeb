package et.alpha.mezgeb.data.local.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.UnrecoverableKeyException

/** Telling a Keystore that is busy from a key that is gone. */
class KeystoreAccessTest {

    private var attempts = 0
    private var waited = 0L
    private val failure = UnrecoverableKeyException("Invalid key blob")

    @Test
    fun `a Keystore that is busy for a moment is asked again`() {
        val opened = access(works = false).open { failUntil(attempt = 3) }

        assertEquals("ledger", opened)
        assertEquals(3, attempts)
    }

    @Test
    fun `a Keystore that does nothing at all loses nothing`() {
        val thrown = assertThrows(UnrecoverableKeyException::class.java) {
            access(works = false).open { failUntil(attempt = 100) }
        }

        assertSame(failure, thrown)
    }

    @Test
    fun `a key that a working Keystore cannot use is gone`() {
        val thrown = assertThrows(KeyLostException::class.java) {
            access(works = true).open { failUntil(attempt = 100) }
        }

        assertSame(failure, thrown.cause)
        assertEquals("the first screen waits for this", true, waited < 1_000)
    }

    @Test
    fun `a Keystore that came back while it was being checked keeps the key`() {
        assertEquals("ledger", access(works = true).open { failUntil(attempt = 5) })
    }

    @Test
    fun `a key known to be gone is not asked for again`() {
        assertThrows(KeyLostException::class.java) {
            access(works = true).open { attempts++; throw KeyLostException("no key") }
        }

        assertEquals(1, attempts)
    }

    private fun access(works: Boolean) = KeystoreAccess(keystoreWorks = { works }, pause = { waited += it })

    private fun failUntil(attempt: Int): String {
        attempts++
        if (attempts < attempt) throw failure
        return "ledger"
    }
}
