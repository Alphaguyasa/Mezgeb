package et.alpha.mezgeb.capture

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import et.alpha.mezgeb.data.demo.DemoModeStore
import et.alpha.mezgeb.data.repo.TransactionRepository
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Finds payments an older build counted twice, and flags them for the shop to settle.
 *
 * Builds before R30 could record one message as two transactions. Capture has refused
 * that since, but a ledger that already holds such a pair still counts it twice. The
 * later row gets the same "may be counted twice" flag a lookalike gets, so it shows up
 * where the shop already reviews those. Nothing is deleted and no total changes: which
 * of the two carries the right category or note is the owner's call.
 *
 * Once per database file, because nothing can add a pair any more. Running it again
 * would also bring back a flag the owner had looked at and dismissed.
 */
@Singleton
class SameMessageScan internal constructor(
    private val transactions: TransactionRepository,
    private val dataStore: DataStore<Preferences>,
    private val databaseName: () -> String,
) {

    @Inject
    constructor(
        transactions: TransactionRepository,
        dataStore: DataStore<Preferences>,
        demoMode: DemoModeStore,
    ) : this(transactions, dataStore, demoMode::databaseName)

    /** @return how many rows were flagged, or null when this file was scanned before. */
    suspend fun runIfDue(): Int? {
        val done = booleanPreferencesKey(KEY_PREFIX + databaseName())
        if (dataStore.data.first()[done] == true) return null

        val flagged = transactions.flagSameMessageTwice()
        // Only after the scan finished, so one cut short by a failure runs again.
        dataStore.edit { it[done] = true }
        return flagged
    }

    private companion object {
        const val KEY_PREFIX = "same_message_scan_"
    }
}
