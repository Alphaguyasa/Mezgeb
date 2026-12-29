package et.alpha.mezgeb.capture

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import et.alpha.mezgeb.data.demo.DemoModeController
import et.alpha.mezgeb.data.demo.DemoModeStore
import et.alpha.mezgeb.data.local.MezgebDatabase
import et.alpha.mezgeb.data.local.Migrations
import et.alpha.mezgeb.data.local.T0
import et.alpha.mezgeb.data.repo.RuleRepository
import et.alpha.mezgeb.data.repo.TransactionFilter
import et.alpha.mezgeb.data.repo.TransactionRepository
import et.alpha.mezgeb.data.settings.SettingsHarness
import et.alpha.mezgeb.domain.model.CaptureSource
import et.alpha.mezgeb.domain.model.ParseState
import et.alpha.mezgeb.domain.model.Transaction
import et.alpha.mezgeb.parser.MessageParser
import et.alpha.mezgeb.util.IdGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger

/**
 * A payment that arrives while the demo is on screen.
 *
 * Real files, like `DemoModeControllerTest` and for the same reason: which file a row
 * lands in is the whole question. A plain Application for its reason too, so that the
 * app's own start-up work does not race the test for `mezgeb.db`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LiveCaptureTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val clock = Clock.fixed(Instant.ofEpochMilli(T0), ZoneOffset.UTC)
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = DemoModeStore(context)
    private lateinit var settings: SettingsHarness

    /** The database the app opened at start, the way `DatabaseModule` opens it. */
    private var shown: MezgebDatabase? = null

    @Before
    fun setUp() {
        settings = SettingsHarness(tempFolder.root)
    }

    @After
    fun tearDown() {
        scope.cancel()
        settings.close()
        shown?.close()
        store.setEnabled(false)
        context.deleteDatabase(DemoModeStore.DEMO_DATABASE)
        context.deleteDatabase(MezgebDatabase.NAME)
    }

    @Test
    fun `a payment during the demo is in the shop's own ledger afterwards`() = runTest {
        val demo = DemoModeController(context, store, clock)
        assertTrue(demo.enable().isSuccess)
        val capture = startApp()
        val demoRows = ledger(requireNotNull(shown)).size

        val outcome = capture.capture(payment())

        assertTrue("was $outcome", outcome is CaptureOutcome.Recorded)
        assertEquals("the example shop must not change", demoRows, ledger(requireNotNull(shown)).size)
        demo.disable()
        assertEquals(listOf(45_000L), openReal(::ledger).map { it.amountMinor })
    }

    @Test
    fun `both copies of one payment during the demo are recorded once`() = runTest {
        DemoModeController(context, store, clock).enable()
        val capture = startApp()

        capture.capture(payment())
        val second = capture.capture(payment(source = CaptureSource.SMS_IMPORT))

        assertEquals(CaptureOutcome.Duplicate(DedupTier.CONTENT_HASH), second)
        assertEquals(1, openReal(::ledger).size)
    }

    // Ending the demo clears the flag first and restarts after. A message in between
    // is still handled by a process whose screens are on the demo's file.
    @Test
    fun `a payment between switching the demo off and the restart is kept`() = runTest {
        DemoModeController(context, store, clock).enable()
        val capture = startApp()
        store.setEnabled(false)

        capture.capture(payment())

        assertEquals(1, openReal(::ledger).size)
    }

    @Test
    fun `without a demo the app's own database is used`() = runTest {
        val capture = startApp()

        capture.capture(payment())

        // Through the same connection the screens watch, not a second one.
        assertEquals(1, rawMessages(requireNotNull(shown)))
    }

    private fun startApp(): LiveCapture {
        val db = open(store.databaseName()).also { shown = it }
        val coordinator = CaptureCoordinator(
            transactions = TransactionRepository(db.transactionDao(), db.rawMessageDao()),
            rules = RuleRepository(db.categoryDao(), db.categoryRuleDao(), db.parserRuleDao()),
            // Knows no rules, so anything it is given waits for review.
            parserProvider = object : ParserProvider {
                override suspend fun current() = MessageParser(emptyList())
            },
            settings = settings.repository,
            ids = ids,
            clock = clock,
        )
        return LiveCapture(
            context, db, coordinator, settings.repository, ids, clock, json, scope,
            // SQLCipher is native code for phones; the emulator tests cover it.
            FrameworkSQLiteOpenHelperFactory(),
        )
    }

    private val ids = object : IdGenerator {
        private val next = AtomicInteger()
        override fun newId(): String = "id_${next.incrementAndGet()}"
    }

    private fun payment(source: CaptureSource = CaptureSource.NOTIFICATION) = CapturedMessage(
        sender = "CBE",
        body = "Dear Abebe your Account 1****1234 has been credited with ETB 450.00. " +
            "Your Current Balance is ETB 1,200.00.",
        receivedAt = T0,
        source = source,
    )

    private suspend fun ledger(db: MezgebDatabase): List<Transaction> =
        TransactionRepository(db.transactionDao(), db.rawMessageDao()).listTransactions(TransactionFilter())

    private suspend fun rawMessages(db: MezgebDatabase): Int =
        TransactionRepository(db.transactionDao(), db.rawMessageDao())
            .getByParseState(ParseState.UNMATCHED).size

    private suspend fun <T> openReal(block: suspend (MezgebDatabase) -> T): T {
        val db = open(MezgebDatabase.NAME)
        return try {
            block(db)
        } finally {
            db.close()
        }
    }

    private fun open(name: String): MezgebDatabase =
        Room.databaseBuilder(context, MezgebDatabase::class.java, name)
            .addMigrations(*Migrations.ALL)
            .build()
}
