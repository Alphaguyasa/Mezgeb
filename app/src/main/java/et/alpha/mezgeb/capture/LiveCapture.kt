package et.alpha.mezgeb.capture

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteOpenHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import et.alpha.mezgeb.data.demo.DemoModeStore
import et.alpha.mezgeb.data.local.MezgebDatabase
import et.alpha.mezgeb.data.local.Migrations
import et.alpha.mezgeb.data.local.seed.DatabaseSeeder
import et.alpha.mezgeb.data.repo.RuleRepository
import et.alpha.mezgeb.data.repo.TransactionRepository
import et.alpha.mezgeb.data.settings.SettingsRepository
import et.alpha.mezgeb.di.ApplicationScope
import et.alpha.mezgeb.util.IdGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton

/** Where the notification listener and the inbox import hand over a message. */
fun interface MessageSink {
    suspend fun capture(message: CapturedMessage): CaptureOutcome
}

/**
 * Sends real messages to the real ledger, also while the demo is on screen.
 *
 * Demo mode points every screen at a second database file and deletes that file when
 * it ends. Capture went through the same database, so a payment that arrived while
 * the shop was showing the demo was recorded in the example shop and deleted with it
 * (ROADMAP R39). Now the real file is opened beside the demo, for capture only: no
 * screen reads it, and nothing from the demo can reach it, because the funnel built
 * here holds no reference to the demo's database.
 *
 * What decides is the file the app's database was **opened** with, not the demo
 * flag. The flag changes a moment before the restart that acts on it, and a message
 * arriving in that moment would otherwise go to the wrong file.
 */
@Singleton
class LiveCapture @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val shown: MezgebDatabase,
    private val coordinator: CaptureCoordinator,
    private val settings: SettingsRepository,
    private val ids: IdGenerator,
    private val clock: Clock,
    private val json: Json,
    @param:ApplicationScope private val scope: CoroutineScope,
    private val openHelpers: SupportSQLiteOpenHelper.Factory,
) : MessageSink {

    private val opening = Mutex()
    private var realLedger: CaptureCoordinator? = null

    override suspend fun capture(message: CapturedMessage): CaptureOutcome =
        if (shown.openHelper.databaseName == DemoModeStore.DEMO_DATABASE) {
            realLedger().capture(message)
        } else {
            // The usual case, and it must be this instance: a second connection to the
            // file the screens are watching would write rows they never hear about.
            coordinator.capture(message)
        }

    /**
     * The funnel over the real file, built when the first message needs it. Once per
     * process: its mutex is what keeps two copies of one payment from both going in.
     *
     * Left open until the process ends, which is how demo mode ends.
     */
    private suspend fun realLedger(): CaptureCoordinator = opening.withLock {
        realLedger ?: buildRealLedger().also { realLedger = it }
    }

    private suspend fun buildRealLedger(): CaptureCoordinator {
        val db = Room.databaseBuilder(context, MezgebDatabase::class.java, MezgebDatabase.NAME)
            .openHelperFactory(openHelpers)
            .addMigrations(*Migrations.ALL)
            .build()
        // The demo may be the first thing a new install ever showed, and then this file
        // has no rules yet and could not read a single message.
        DatabaseSeeder(context, db.categoryDao(), db.parserRuleDao(), clock, json).seed()

        val rules = RuleRepository(db.categoryDao(), db.categoryRuleDao(), db.parserRuleDao())
        return CaptureCoordinator(
            transactions = TransactionRepository(db.transactionDao(), db.rawMessageDao()),
            rules = rules,
            // Its own parser too: the rules this shop taught live in the real file.
            parserProvider = RuleBackedParserProvider(rules, json, scope),
            settings = settings,
            ids = ids,
            clock = clock,
        )
    }
}
