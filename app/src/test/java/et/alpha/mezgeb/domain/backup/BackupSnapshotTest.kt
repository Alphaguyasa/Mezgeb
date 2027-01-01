package et.alpha.mezgeb.domain.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import et.alpha.mezgeb.data.local.MezgebDatabase
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

/**
 * A backup is the ledger at one moment.
 *
 * A payment captured between two of its reads left a transaction in the file whose
 * message was not there, and restoring that file failed. Everything a backup reads
 * therefore has to be read inside one transaction, which is what is checked here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupSnapshotTest {

    private val reads = mutableListOf<Pair<String, Boolean>>()
    private lateinit var db: MezgebDatabase

    @After
    fun tearDown() = db.close()

    @Test
    fun `every table is read inside the same transaction`() = runTest {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            MezgebDatabase::class.java,
        )
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .setQueryCallback(
                { sql, _ ->
                    TABLES.firstOrNull { Regex("\\bFROM `?$it`?\\b").containsMatchIn(sql) }
                        ?.let { table -> reads += table to db.inTransaction() }
                },
                { it.run() },
            )
            .build()
        // Opened first, so nothing Room does on opening is counted.
        db.openHelper.writableDatabase
        reads.clear()

        BackupRepository(db, Json).writeBackup("correct horse".toCharArray(), ByteArrayOutputStream())

        assertEquals(TABLES.toSet(), reads.map { it.first }.toSet())
        assertTrue("read outside the transaction: $reads", reads.all { it.second })
    }

    private companion object {
        val TABLES = listOf(
            "raw_messages",
            "transactions",
            "customers",
            "credit_entries",
            "categories",
            "category_rules",
            "parser_rules",
            "reconciliation_sessions",
        )
    }
}
