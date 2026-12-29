package et.alpha.mezgeb.data.local.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * Moving a shop's ledger into an encrypted file, with everything going wrong on the way.
 *
 * Real files and a pretend cipher: what is tested is the order of things on the disk.
 * The real cipher runs in `LedgerVaultDeviceTest`, on an emulator.
 */
class LedgerFilesTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val plain by lazy { File(folder.root, "mezgeb.db") }
    private val sealed by lazy { File(folder.root, "mezgeb-ledger.db") }
    private val keyFile by lazy { File(folder.root, "ledger.key") }

    private val wrapper = FakeWrapper()
    private val cipher = FakeCipher()
    private var saidUnreadable = 0

    /** What the shop wrote down. The first line stands for the schema version. */
    private val ledger = "6\nAbebe owes 500\nCBE 450.00"

    @Before
    fun setUp() {
        plain.writeText(ledger)
        File(plain.path + "-wal").writeText("rows not yet in the main file")
    }

    @Test
    fun `an old ledger moves into the encrypted file and the plain one goes`() {
        val opened = start() as LedgerFile.Sealed

        assertEquals(ledger, cipher.read(opened.file, opened.key))
        assertPlainGone()
        assertEquals(0, saidUnreadable)
    }

    @Test
    fun `the next start opens the same ledger with the same key`() {
        val first = start() as LedgerFile.Sealed
        cipher.exports = 0

        assertEquals(first, start())
        assertEquals("a moved ledger was moved again", 0, cipher.exports)
    }

    @Test
    fun `a new install starts encrypted`() {
        plain.delete()
        File(plain.path + "-wal").delete()

        val opened = start()

        assertTrue(opened is LedgerFile.Sealed)
        assertEquals(sealed, opened.file)
        assertEquals(0, cipher.exports)
    }

    @Test
    fun `power lost after any step loses nothing`() {
        for (step in LedgerFiles.Step.entries) {
            reset()

            runCatching { start(cutOffAfter = step) }.exceptionOrNull()
                .let { assertTrue("$step was never reached", it is PowerLost) }
            // Whatever state the phone was left in, one complete ledger is on the disk.
            assertTrue("$step left no ledger", plain.isFile || sealed.isFile)

            val opened = start() as LedgerFile.Sealed
            assertEquals("$step lost something", ledger, cipher.read(opened.file, opened.key))
            assertPlainGone()
            assertEquals("$step was called unreadable", 0, saidUnreadable)
        }
    }

    @Test
    fun `power lost while the copy is half written`() {
        cipher.onExport = { copy -> copy.writeText("half a"); throw PowerLost() }
        runCatching { start() }
        assertTrue(plain.isFile)

        cipher.onExport = null
        val opened = start() as LedgerFile.Sealed
        assertEquals(ledger, cipher.read(opened.file, opened.key))
    }

    @Test
    fun `a copy that failed leaves the plain ledger, and the next start tries again`() {
        cipher.onExport = { throw IOException("no space left") }

        assertEquals(LedgerFile.Plain(plain), start())
        assertEquals(ledger, plain.readText())
        assertFalse(sealed.exists())
        assertFalse(File(sealed.path + ".tmp").exists())

        cipher.onExport = null
        assertTrue(start() is LedgerFile.Sealed)
        assertPlainGone()
    }

    @Test
    fun `a copy with a row missing is never swapped in`() {
        cipher.dropsLastRow = true

        assertEquals(LedgerFile.Plain(plain), start())
        assertEquals(ledger, plain.readText())
        assertFalse(sealed.exists())
    }

    @Test
    fun `a phone that cannot store a key keeps the plain ledger`() {
        wrapper.failure = IllegalStateException("the Keystore does not answer")

        assertEquals(LedgerFile.Plain(plain), start())
        assertEquals(ledger, plain.readText())
    }

    @Test
    fun `a phone SQLCipher has no code for keeps the plain ledger`() {
        cipher.loadFailure = UnsatisfiedLinkError("no sqlcipher")

        assertEquals(LedgerFile.Plain(plain), start())
        assertEquals(ledger, plain.readText())
    }

    @Test
    fun `a lost key sets the ledger aside, whole, and says so`() {
        start()
        val bytes = sealed.readBytes()
        File(sealed.path + "-wal").writeText("last rows")
        wrapper.failure = KeyLostException("gone")
        wrapper.failsOnce = true

        val opened = start() as LedgerFile.Sealed

        assertEquals(1, saidUnreadable)
        assertFalse("the new ledger must start empty", opened.file.exists())
        assertTrue(bytes.contentEquals(File(sealed.path + ".unreadable-1000").readBytes()))
        assertEquals("last rows", File(sealed.path + "-wal.unreadable-1000").readText())
        // A log left behind would be replayed into the next ledger.
        assertFalse(File(sealed.path + "-wal").exists())
    }

    @Test
    fun `a Keystore that only fails for now changes nothing`() {
        start()
        val bytes = sealed.readBytes()
        wrapper.failure = IllegalStateException("busy")

        assertTrue(runCatching { start() }.isFailure)
        assertTrue(bytes.contentEquals(sealed.readBytes()))
        assertEquals(0, saidUnreadable)

        wrapper.failure = null
        assertTrue(start() is LedgerFile.Sealed)
    }

    @Test
    fun `a key lost before the plain file was deleted falls back to that file`() {
        runCatching { start(cutOffAfter = LedgerFiles.Step.SWAPPED) }
        wrapper.failure = KeyLostException("gone")
        wrapper.failsOnce = true

        val opened = start() as LedgerFile.Sealed

        assertEquals(ledger, cipher.read(opened.file, opened.key))
        assertPlainGone()
    }

    @Test
    fun `rows left in the log of a deleted plain ledger go too`() {
        start()
        val log = File(plain.path + "-wal").apply { writeText("Abebe owes 500") }

        start()

        assertFalse(log.exists())
    }

    @Test
    fun `the key never shows up in text`() {
        val secret = LedgerSecret.random()

        assertEquals("LedgerSecret", "$secret")
        assertTrue(Regex("x'[0-9a-f]{64}'").matches(secret.asPassword()))
    }

    // --- One start of the app ----------------------------------------------------------

    private fun start(cutOffAfter: LedgerFiles.Step? = null): LedgerFile = LedgerFiles(
        plain = plain,
        sealed = sealed,
        key = LedgerKey(keyFile, wrapper),
        cipher = cipher,
        now = { 1_000L },
        onUnreadable = { saidUnreadable++ },
        atStep = { if (it == cutOffAfter) throw PowerLost() },
    ).prepare()

    private fun reset() {
        folder.root.listFiles().orEmpty().forEach { it.delete() }
        saidUnreadable = 0
        setUp()
    }

    private fun assertPlainGone() {
        val left = folder.root.listFiles().orEmpty().map { it.name }.filter { it.startsWith("mezgeb.db") }
        assertEquals("the plain ledger is still readable", emptyList<String>(), left)
    }

    /** Not an Exception, so nothing on the way can catch it and tidy up. */
    private class PowerLost : Error()

    private class FakeWrapper : KeyWrapper {
        var failure: Exception? = null
        var failsOnce = false

        override fun wrap(plain: ByteArray) = flipped(plain)

        override fun unwrap(wrapped: ByteArray): ByteArray {
            failure?.let {
                if (failsOnce) failure = null
                throw it
            }
            return flipped(wrapped)
        }

        private fun flipped(bytes: ByteArray) =
            ByteArray(bytes.size) { (bytes[it].toInt() xor 0x5A).toByte() }
    }

    /** "Encrypts" by writing the key on the first line, so a wrong key can be told. */
    private class FakeCipher : LedgerCipher {
        var exports = 0
        var onExport: ((File) -> Unit)? = null
        var dropsLastRow = false
        var loadFailure: Error? = null

        override fun load() {
            loadFailure?.let { throw it }
        }

        override fun export(plain: File, sealed: File, key: LedgerSecret): LedgerContents {
            exports++
            onExport?.invoke(sealed)
            val text = plain.readText()
            val copied = if (dropsLastRow) text.substringBeforeLast("\n") else text
            sealed.writeText(key.asPassword() + "\n" + copied)
            return contents(text)
        }

        override fun verify(sealed: File, key: LedgerSecret) = contents(read(sealed, key))

        override fun opens(sealed: File, key: LedgerSecret) =
            sealed.readText().startsWith(key.asPassword())

        fun read(sealed: File, key: LedgerSecret): String {
            check(opens(sealed, key)) { "wrong key" }
            return sealed.readText().substringAfter("\n")
        }

        private fun contents(text: String) = LedgerContents(
            version = text.lines().first().toInt(),
            rows = mapOf("ledger" to text.lines().size - 1L),
            schema = listOf("table ledger"),
        )
    }
}
