package et.alpha.mezgeb.capture

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import et.alpha.mezgeb.data.local.DatabaseTest
import et.alpha.mezgeb.data.local.rawMessage
import et.alpha.mezgeb.data.local.transaction
import et.alpha.mezgeb.data.repo.TransactionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** One message, two transactions: the pairs a build before R30 could leave behind. */
class SameMessageScanTest : DatabaseTest() {

    @get:Rule val folder = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())

    private val dataStore by lazy {
        PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { File(folder.root, "settings.preferences_pb") },
        )
    }

    private var databaseName = "mezgeb.db"

    private fun scan() = SameMessageScan(
        transactions = TransactionRepository(db.transactionDao(), db.rawMessageDao()),
        dataStore = dataStore,
        databaseName = { databaseName },
    )

    @After
    fun closeStore() = scope.cancel()

    private suspend fun flagOf(id: String) = db.transactionDao().getById(id)?.possibleDuplicateOfId

    @Test
    fun `the later of two rows from one message is flagged and both are kept`() = runTest {
        db.rawMessageDao().insertIgnoringDuplicates(rawMessage("m1"))
        db.rawMessageDao().insertIgnoringDuplicates(rawMessage("m2"))
        // The ids sort the other way round, so only the order of writing can decide.
        db.transactionDao().insert(transaction("z_first", rawMessageId = "m1"))
        db.transactionDao().insert(transaction("a_second", rawMessageId = "m1"))
        db.transactionDao().insert(transaction("alone", rawMessageId = "m2"))
        db.transactionDao().insert(transaction("cash_1"))
        db.transactionDao().insert(transaction("cash_2"))

        assertEquals(1, scan().runIfDue())

        assertEquals("z_first", flagOf("a_second"))
        for (id in listOf("z_first", "alone", "cash_1", "cash_2")) assertNull(id, flagOf(id))
        assertNull(db.transactionDao().getById("a_second")?.touchedAt)
    }

    @Test
    fun `a pair the shop already settled by deleting one is left alone`() = runTest {
        db.rawMessageDao().insertIgnoringDuplicates(rawMessage("m1"))
        db.transactionDao().insert(transaction("first", rawMessageId = "m1", isDeleted = true))
        db.transactionDao().insert(transaction("second", rawMessageId = "m1"))

        assertEquals(0, scan().runIfDue())
        assertNull(flagOf("second"))
    }

    @Test
    fun `a dismissed flag does not come back on the next start`() = runTest {
        db.rawMessageDao().insertIgnoringDuplicates(rawMessage("m1"))
        db.transactionDao().insert(transaction("first", rawMessageId = "m1"))
        db.transactionDao().insert(transaction("second", rawMessageId = "m1"))
        scan().runIfDue()

        db.transactionDao().clearPossibleDuplicate("second")

        assertNull(scan().runIfDue())
        assertNull(flagOf("second"))
    }

    @Test
    fun `a scan of the demo does not count for the shop's own ledger`() = runTest {
        databaseName = "mezgeb-demo.db"
        scan().runIfDue()

        databaseName = "mezgeb.db"

        assertEquals(0, scan().runIfDue())
    }
}
