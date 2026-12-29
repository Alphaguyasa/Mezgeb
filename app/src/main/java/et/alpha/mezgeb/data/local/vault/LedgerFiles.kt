package et.alpha.mezgeb.data.local.vault

import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/** What a ledger file holds, as far as two copies of it can be compared. */
data class LedgerContents(
    val version: Int,
    val rows: Map<String, Long>,
    val schema: List<String>,
)

/** The encryption itself, apart from the decisions about files in [LedgerFiles]. */
interface LedgerCipher {

    /** Loads whatever the encryption needs. May throw, including a [LinkageError]. */
    fun load()

    /** Writes an encrypted copy of [plain] to [sealed] and says what [plain] held. */
    fun export(plain: File, sealed: File, key: LedgerSecret): LedgerContents

    /** Checks every page of [sealed] and says what it holds. Throws when it is damaged. */
    fun verify(sealed: File, key: LedgerSecret): LedgerContents

    /**
     * Whether [sealed] can be read with [key]. False only when it cannot be, now or
     * later; a disk that is full or busy throws instead.
     */
    fun opens(sealed: File, key: LedgerSecret): Boolean
}

/** The file Room should open. */
sealed interface LedgerFile {
    val file: File

    data class Sealed(override val file: File, val key: LedgerSecret) : LedgerFile

    /** Not encrypted yet. The next start tries again. */
    data class Plain(override val file: File) : LedgerFile
}

/**
 * Decides which file the ledger is in, and moves an old one into an encrypted file.
 *
 * Until this version the ledger was an ordinary SQLite file. Encrypting it means
 * writing a second file and deleting the first, and a phone can lose power between any
 * two lines of that. The order is what makes it safe:
 *
 *  1. the key is stored, and read back;
 *  2. an encrypted copy is written under a temporary name;
 *  3. the copy is opened again and compared: every page, every table's row count, the
 *     schema and its version;
 *  4. the copy is renamed into place, which either happens or does not;
 *  5. only then is the old file deleted.
 *
 * Cut off before 4, the old file is untouched and still the ledger, and the next start
 * begins again. Cut off after it, the encrypted file is the ledger and the next start
 * finishes the deletion. At no point is there no complete ledger on the disk.
 *
 * Anything that fails before 4 leaves the shop on the old file. An app that cannot
 * encrypt is worse than one that can; an app that will not open is worse than both.
 */
internal class LedgerFiles(
    private val plain: File,
    private val sealed: File,
    private val key: LedgerKey,
    private val cipher: LedgerCipher,
    private val now: () -> Long,
    /** The encrypted ledger can never be read again and is being moved aside. */
    private val onUnreadable: () -> Unit,
    /** Called after each step, so a test can stop the process there. */
    private val atStep: (Step) -> Unit = {},
) {

    enum class Step { KEY_STORED, EXPORTED, VERIFIED, SWAPPED, PLAIN_DELETED }

    private val temp = File(sealed.path + ".tmp")

    /** Must run before anything opens either file, and by one caller at a time. */
    fun prepare(): LedgerFile {
        if (sealed.isFile) {
            openSealed()?.let { return it }
            // Said first: a process that stops in between says it twice, not never.
            onUnreadable()
            setAside()
        }
        return try {
            seal()
        } catch (_: Exception) {
            keepPlain()
        } catch (_: LinkageError) {
            // No SQLCipher for this phone's processor.
            keepPlain()
        }
    }

    /** The encrypted ledger, or null when it can never be read again. */
    private fun openSealed(): LedgerFile.Sealed? {
        cipher.load()
        val secret = try {
            key.read()
        } catch (_: KeyLostException) {
            null
        } ?: return null
        if (!cipher.opens(sealed, secret)) return null
        // Left over when an earlier start was cut off after the swap.
        deletePlain()
        return LedgerFile.Sealed(sealed, secret)
    }

    private fun seal(): LedgerFile {
        cipher.load()
        temp.deleteWithSidecars()

        val secret = usableKey()
        atStep(Step.KEY_STORED)

        if (!plain.isFile) {
            // A new install, or one whose ledger was just moved aside.
            deletePlain()
            sealed.sidecars().forEach { it.delete() }
            return LedgerFile.Sealed(sealed, secret)
        }

        val before = cipher.export(plain, temp, secret)
        atStep(Step.EXPORTED)
        check(cipher.verify(temp, secret) == before) { "the encrypted copy differs" }
        temp.syncToDisk()
        atStep(Step.VERIFIED)

        // A stray write-ahead log would be replayed into the new file.
        sealed.sidecars().forEach { it.delete() }
        check(temp.renameTo(sealed)) { "the encrypted copy could not be moved into place" }
        syncDirectory(sealed.parentFile)
        atStep(Step.SWAPPED)

        deletePlain()
        atStep(Step.PLAIN_DELETED)
        return LedgerFile.Sealed(sealed, secret)
    }

    private fun keepPlain(): LedgerFile {
        temp.deleteWithSidecars()
        return LedgerFile.Plain(plain)
    }

    /** No encrypted ledger exists here, so a key that is gone has nothing left to open. */
    private fun usableKey(): LedgerSecret {
        val stored = try {
            key.read()
        } catch (_: KeyLostException) {
            null
        }
        return stored ?: key.create()
    }

    /** Never throws: what stays behind is deleted at the next start. */
    private fun deletePlain() = plain.deleteWithSidecars()

    /**
     * Moves an unreadable ledger out of the way without deleting any of it. The log
     * goes first: left beside the next ledger, it would be taken for that one's.
     */
    private fun setAside() {
        val suffix = ".unreadable-${now()}"
        (sealed.sidecars() + sealed).filter { it.exists() }.forEach { file ->
            check(file.renameTo(File(file.path + suffix))) { "the unreadable ledger could not be moved" }
        }
    }

    private fun File.deleteWithSidecars() {
        delete()
        sidecars().forEach { it.delete() }
    }

    /** What SQLite keeps beside a database. They hold rows, so they count as the ledger. */
    private fun File.sidecars(): List<File> = listOf("-wal", "-shm", "-journal").map { File(path + it) }

    private fun File.syncToDisk() = RandomAccessFile(this, "rw").use { it.fd.sync() }
}

/** Makes a rename survive a power cut. Best effort: not every file system allows it. */
internal fun syncDirectory(directory: File?) {
    if (directory == null) return
    runCatching {
        FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }
}
