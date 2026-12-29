package et.alpha.mezgeb.data.local.vault

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import et.alpha.mezgeb.data.demo.DemoData
import et.alpha.mezgeb.data.local.MezgebDatabase
import et.alpha.mezgeb.data.local.Migrations
import et.alpha.mezgeb.data.local.seed.DatabaseSeeder
import et.alpha.mezgeb.domain.backup.BackupRepository
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyStore

/**
 * The encrypted ledger with the real SQLCipher and the real Android Keystore.
 *
 * Under names of its own, so it never meets the ledger of the app it runs inside.
 */
@RunWith(AndroidJUnit4::class)
class LedgerVaultDeviceTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val plain: File = context.getDatabasePath(PLAIN)
    private val sealed: File = context.getDatabasePath(SEALED)
    private val keyFile = File(context.noBackupFilesDir, "device-test.key")

    @Before
    fun setUp() = clean()

    @After
    fun tearDown() = clean()

    @Test
    fun aFilledOldLedgerMovesAcrossRowForRow() = runBlocking {
        val before = openPlain().use { fill(it); contentsOf(it) }
        assertTrue("the old ledger should have been readable", plain.readBytes().startsWithSqlite())

        val after = openVault().use { contentsOf(it) }

        assertEquals(before, after)
        assertEquals("the plain ledger is still there", emptyList<String>(), filesNamed(PLAIN))
        assertUnreadableWithoutKey()

        // And again, as every start after the first one does.
        assertEquals(before, openVault().use { contentsOf(it) })
    }

    @Test
    fun aLedgerFromTheVersionBeforeIsUpgradedAfterTheMove() = runBlocking {
        val before = openPlain().use { fill(it); contentsOf(it) }
        // Version 5 is version 6 without this one column.
        SQLiteDatabase.openDatabase(plain.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("ALTER TABLE transactions DROP COLUMN possibleDuplicateOfId")
            db.version = 5
        }

        val after = openVault().use { contentsOf(it) }

        assertEquals(before.map { it.size }, after.map { it.size })
        assertEquals(emptyList<String>(), filesNamed(PLAIN))
    }

    @Test
    fun aNewInstallIsEncryptedFromTheFirstRow() = runBlocking {
        val written = openVault().use { fill(it); contentsOf(it) }

        assertFalse(plain.exists())
        assertUnreadableWithoutKey()
        assertEquals(written, openVault().use { contentsOf(it) })
    }

    @Test
    fun aBackupWrittenFromTheEncryptedLedgerRestoresIntoIt() = runBlocking {
        val file = ByteArrayOutputStream()
        val before = openVault().use { db ->
            fill(db)
            BackupRepository(db, json).writeBackup("ምትኬ 1234".toCharArray(), file)
            contentsOf(db)
        }
        clean()

        openVault().use { db ->
            val restored = BackupRepository(db, json)
                .restore(ByteArrayInputStream(file.toByteArray()), "ምትኬ 1234".toCharArray())
            assertTrue(restored.isSuccess)
            assertEquals(before, contentsOf(db))
        }
    }

    @Test
    fun aLostKeyKeepsTheOldFileAndStartsAnEmptyLedger() = runBlocking {
        openVault().use { fill(it) }
        val bytes = sealed.readBytes()
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS)

        val vault = vault()
        openVault(vault).use { assertEquals(0, it.transactionDao().getAllIncludingDeleted().size) }

        assertTrue(vault.unreadable.value)
        val aside = plainDirectory().single { it.name.startsWith("$SEALED.unreadable-") }
        assertTrue("the unreadable ledger was changed", bytes.contentEquals(aside.readBytes()))

        // Said until it is read, also after a restart; then not again.
        assertTrue(vault().unreadable.value)
        vault().acknowledgeUnreadable()
        assertFalse(vault().unreadable.value)
    }

    @Test
    fun aWrongKeyIsToldApartAndDeletesNothing() {
        val key = LedgerSecret.random()
        val cipher = SqlCipherLedger().apply { load() }
        runBlocking { openPlain().use { fill(it) } }
        val exported = cipher.export(plain, sealed, key)
        val bytes = sealed.readBytes()

        assertEquals(exported, cipher.verify(sealed, key))
        assertTrue(cipher.opens(sealed, key))
        assertFalse(cipher.opens(sealed, LedgerSecret.random()))
        assertTrue("a wrong key changed the file", bytes.contentEquals(sealed.readBytes()))
    }

    @Test
    fun aDamagedCopyDoesNotPass() {
        val key = LedgerSecret.random()
        val cipher = SqlCipherLedger().apply { load() }
        runBlocking { openPlain().use { fill(it) } }
        cipher.export(plain, sealed, key)
        val bytes = sealed.readBytes()
        val middle = bytes.size / 2
        bytes[middle] = (bytes[middle] + 1).toByte()
        sealed.writeBytes(bytes)

        assertTrue(runCatching { cipher.verify(sealed, key) }.isFailure)
    }

    // --- Helpers -----------------------------------------------------------------------

    private val json = Json { ignoreUnknownKeys = true }

    private fun vault() = LedgerVault(
        context = context,
        plainName = PLAIN,
        sealedName = SEALED,
        keyFile = keyFile,
        wrapper = KeystoreKeyWrapper(ALIAS),
        cipher = SqlCipherLedger(),
    )

    private fun openVault(factory: SupportSQLiteOpenHelper.Factory = vault()): MezgebDatabase =
        Room.databaseBuilder(context, MezgebDatabase::class.java, PLAIN)
            .openHelperFactory(factory)
            .addMigrations(*Migrations.ALL)
            .build()

    /** The ledger as every version before this one opened it. */
    private fun openPlain(): MezgebDatabase =
        Room.databaseBuilder(context, MezgebDatabase::class.java, PLAIN)
            .addMigrations(*Migrations.ALL)
            .build()

    private inline fun <T> MezgebDatabase.use(block: (MezgebDatabase) -> T): T =
        try {
            block(this)
        } finally {
            close()
        }

    /** Ninety days of the example shop, written the way `DemoModeController` does. */
    private suspend fun fill(db: MezgebDatabase) {
        val shop = DemoData.build(NOW)
        db.withTransaction {
            db.categoryDao().insertIgnoringExisting(DatabaseSeeder.SYSTEM_CATEGORIES)
            db.rawMessageDao().insertAllIgnoringDuplicates(shop.rawMessages)
            db.transactionDao().insertAll(shop.transactions)
            shop.customers.forEach { db.customerDao().insert(it) }
            db.creditEntryDao().insertAll(shop.creditEntries)
            shop.sessions.forEach { db.reconciliationSessionDao().insert(it) }
        }
    }

    /** Every row of every table, not the counts. */
    private suspend fun contentsOf(db: MezgebDatabase): List<Set<Any>> = listOf(
        db.rawMessageDao().getAll().toSet(),
        db.transactionDao().getAllIncludingDeleted().toSet(),
        db.customerDao().getAll().toSet(),
        db.creditEntryDao().getAll().toSet(),
        db.categoryDao().getAll().toSet(),
        db.categoryRuleDao().getAll().toSet(),
        db.parserRuleDao().getAll().toSet(),
        db.reconciliationSessionDao().getAll().toSet(),
    )

    private fun assertUnreadableWithoutKey() {
        val name = DemoData.build(NOW).customers.first().name
        val files = plainDirectory().filter { it.name.startsWith(SEALED) }
        assertTrue("no encrypted ledger", files.any { it.name == SEALED })
        for (file in files) {
            val bytes = file.readBytes()
            assertFalse("${file.name} is a plain SQLite file", bytes.startsWithSqlite())
            assertFalse("${file.name} names a customer", String(bytes, Charsets.ISO_8859_1).contains(name))
        }
    }

    private fun ByteArray.startsWithSqlite() =
        String(copyOf(15), Charsets.ISO_8859_1) == "SQLite format 3"

    private fun plainDirectory(): List<File> = plain.parentFile?.listFiles().orEmpty().toList()

    private fun filesNamed(prefix: String) = plainDirectory().map { it.name }.filter { it.startsWith(prefix) }

    private fun clean() {
        plainDirectory().filter { it.name.startsWith("device-test") }.forEach { it.delete() }
        context.noBackupFilesDir.listFiles().orEmpty()
            .filter { it.name.startsWith("device-test") }.forEach { it.delete() }
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS)
    }

    private companion object {
        const val PLAIN = "device-test.db"
        const val SEALED = "device-test-ledger.db"
        const val ALIAS = "mezgeb_device_test"
        const val NOW = 1_782_950_400_000L
    }
}
