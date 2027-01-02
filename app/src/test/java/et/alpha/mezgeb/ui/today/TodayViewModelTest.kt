package et.alpha.mezgeb.ui.today

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import et.alpha.mezgeb.capture.CaptureHealth
import et.alpha.mezgeb.capture.CaptureHealthMonitor
import et.alpha.mezgeb.capture.notification.CaptureAccess
import et.alpha.mezgeb.capture.vendor.BatteryOptimizationHelper
import et.alpha.mezgeb.data.local.DatabaseTest
import et.alpha.mezgeb.data.local.category
import et.alpha.mezgeb.data.local.rawMessage
import et.alpha.mezgeb.data.local.transaction
import et.alpha.mezgeb.data.repo.CustomerRepository
import et.alpha.mezgeb.data.repo.RuleRepository
import et.alpha.mezgeb.data.repo.TransactionRepository
import et.alpha.mezgeb.data.settings.SettingsHarness
import et.alpha.mezgeb.domain.backup.BackupReminder
import et.alpha.mezgeb.domain.backup.BackupReminderPolicy
import et.alpha.mezgeb.domain.model.Channel
import et.alpha.mezgeb.domain.model.Direction
import et.alpha.mezgeb.domain.model.ParseState
import et.alpha.mezgeb.domain.reconcile.ExpectedSalesProvider
import et.alpha.mezgeb.domain.reconcile.ReconcilePeriodUseCase
import et.alpha.mezgeb.util.LocalDays
import et.alpha.mezgeb.util.MezgebDates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

private const val HOUR_MILLIS = 60 * 60 * 1000L

@OptIn(ExperimentalCoroutinesApi::class)
class TodayViewModelTest : DatabaseTest() {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val zone: ZoneId = ZoneId.systemDefault()

    /** Mid-morning, so "today" has room on both sides of it in local time. */
    private val now = Instant.parse("2026-08-01T09:30:00Z").toEpochMilli()
    private val clock = Clock.fixed(Instant.ofEpochMilli(now), ZoneOffset.UTC)

    /**
     * The local day, set by hand. The real [et.alpha.mezgeb.util.ClockLocalDays] waits
     * for midnight on a timer and is tested on its own in `ClockLocalDaysTest`.
     */
    private val day = MutableStateFlow(MezgebDates.dayBounds(now, zone))

    private val access = FakeCaptureAccess()
    private lateinit var settingsHarness: SettingsHarness
    private lateinit var transactions: TransactionRepository
    private lateinit var rules: RuleRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        settingsHarness = SettingsHarness(tempFolder.root)
        transactions = TransactionRepository(db.transactionDao(), db.rawMessageDao())
        rules = RuleRepository(db.categoryDao(), db.categoryRuleDao(), db.parserRuleDao())
    }

    @After
    fun tearDown() {
        settingsHarness.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `the first state is loading and claims no totals`() = runTest {
        val state = viewModel().state.value

        assertTrue(state.isLoading)
        assertEquals(0L, state.totalInMinor)
    }

    @Test
    fun `an empty ledger is empty, and says capture has never worked`() = runTest {
        viewModel().state.test {
            val state = awaitLoaded()
            assertTrue(state.isEmpty)
            // The distinction the two empty-state messages are built on.
            assertFalse(state.hasEverCaptured)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `today's totals count today and nothing else`() = runTest {
        val today = MezgebDates.dayBounds(now, zone)
        db.transactionDao().insertAll(
            listOf(
                transaction("t1", direction = Direction.IN, amountMinor = 45_000, occurredAt = today.first + 1),
                transaction("t2", direction = Direction.IN, amountMinor = 5_000, occurredAt = today.last - 1),
                transaction("t3", direction = Direction.OUT, amountMinor = 12_000, occurredAt = today.first + 2),
                // Yesterday, and therefore none of today's business.
                transaction("t4", direction = Direction.IN, amountMinor = 99_000, occurredAt = today.first - 1),
            ),
        )

        viewModel().state.test {
            val state = awaitItemWhere { it.totalInMinor > 0 }
            assertEquals(50_000L, state.totalInMinor)
            assertEquals(12_000L, state.totalOutMinor)
            assertEquals(38_000L, state.netMinor)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `an app left open past midnight moves on to the new day`() = runTest {
        val yesterday = MezgebDates.dayBounds(now, zone)
        val today = (yesterday.last + 1)..(yesterday.last + MezgebDates.DAY_MILLIS)
        db.transactionDao().insertAll(
            listOf(
                transaction("t1", direction = Direction.IN, amountMinor = 45_000, occurredAt = yesterday.last - 1),
                transaction("t2", direction = Direction.IN, amountMinor = 7_000, occurredAt = today.first + 1),
            ),
        )

        viewModel().state.test {
            assertEquals(45_000L, awaitItemWhere { it.totalInMinor > 0 }.totalInMinor)

            // Midnight passes with the screen still open: no refresh, no resume.
            day.value = today

            // Yesterday's sale drops out, and the one just after midnight counts.
            assertEquals(7_000L, awaitItemWhere { it.totalInMinor != 45_000L }.totalInMinor)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `the recent list carries category names, not category ids`() = runTest {
        db.categoryDao().insert(category("cat_sales", name = "Sales"))
        db.transactionDao().insert(
            transaction("t1", categoryId = "cat_sales", channel = Channel.TELEBIRR, occurredAt = now),
        )

        viewModel().state.test {
            val state = awaitItemWhere { it.recent.isNotEmpty() }
            assertEquals("Sales", state.recent.single().categoryName)
            assertTrue(state.hasEverCaptured)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `revoked access surfaces as a health state, not as an empty ledger`() = runTest {
        access.granted = false

        viewModel().state.test {
            assertEquals(CaptureHealth.NO_ACCESS, awaitLoaded().captureHealth)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `refresh re-checks access after the user has been to settings`() = runTest {
        access.granted = false
        val viewModel = viewModel()

        viewModel.state.test {
            assertEquals(CaptureHealth.NO_ACCESS, awaitLoaded().captureHealth)

            access.granted = true
            viewModel.onEvent(TodayEvent.Refresh)

            assertEquals(CaptureHealth.HEALTHY, awaitItemWhere { it.captureHealth != CaptureHealth.NO_ACCESS }.captureHealth)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `the queue count is what the review badge shows`() = runTest {
        db.rawMessageDao().insertAllIgnoringDuplicates(
            listOf(
                rawMessage("m1", parseState = ParseState.UNMATCHED),
                rawMessage("m2", parseState = ParseState.UNMATCHED),
            ),
        )

        viewModel().state.test {
            assertEquals(2, awaitItemWhere { it.reviewQueueCount > 0 }.reviewQueueCount)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `the banner's fix action depends on what is wrong`() {
        val viewModel = viewModel()

        // No access is fixed in notification settings; silence is a battery problem,
        // and sending the user to the wrong screen is worse than sending them nowhere.
        assertEquals("test.settings", viewModel.healthFixIntent(CaptureHealth.NO_ACCESS)?.action)
        assertEquals(null, viewModel.healthFixIntent(CaptureHealth.HEALTHY))
    }

    // --- Backup reminder (ROADMAP R23) ---------------------------------------------------

    @Test
    fun `an empty ledger is never asked for a backup`() = runTest {
        settingsHarness.repository.markFirstRun(now - 90 * DAY)

        viewModel().state.test {
            assertNull(awaitLoaded().backupReminder)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a ledger never backed up asks after a month, and says never`() = runTest {
        settingsHarness.repository.markFirstRun(now - 31 * DAY)
        db.transactionDao().insert(transaction("t1", occurredAt = now))

        viewModel().state.test {
            val state = awaitItemWhere { it.recent.isNotEmpty() }
            assertEquals(BackupReminder.NEVER_BACKED_UP, state.backupReminder)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a recent backup asks nothing`() = runTest {
        settingsHarness.repository.markFirstRun(now - 90 * DAY)
        settingsHarness.repository.recordBackup(now - 2 * DAY)
        db.transactionDao().insert(transaction("t1", occurredAt = now))

        viewModel().state.test {
            assertNull(awaitItemWhere { it.recent.isNotEmpty() }.backupReminder)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a backup older than a month is stale`() = runTest {
        settingsHarness.repository.markFirstRun(now - 90 * DAY)
        settingsHarness.repository.recordBackup(now - 45 * DAY)
        db.transactionDao().insert(transaction("t1", occurredAt = now))

        viewModel().state.test {
            val state = awaitItemWhere { it.recent.isNotEmpty() }
            assertEquals(BackupReminder.STALE, state.backupReminder)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `not now hides the reminder and stamps the dismissal`() = runTest {
        settingsHarness.repository.markFirstRun(now - 90 * DAY)
        db.transactionDao().insert(transaction("t1", occurredAt = now))
        val viewModel = viewModel()

        viewModel.state.test {
            assertEquals(
                BackupReminder.NEVER_BACKED_UP,
                awaitItemWhere { it.backupReminder != null }.backupReminder,
            )

            viewModel.onEvent(TodayEvent.BackupReminderDismissed)

            assertNull(awaitItemWhere { it.backupReminder == null }.backupReminder)
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(now, settingsHarness.repository.observeBackupReminderDismissedAt().first())
    }

    @Test
    fun `a dismissal from over a month ago no longer hides it`() = runTest {
        settingsHarness.repository.markFirstRun(now - 90 * DAY)
        settingsHarness.repository.recordBackup(now - 60 * DAY)
        settingsHarness.repository.dismissBackupReminder(now - BackupReminderPolicy.INTERVAL_MILLIS)
        db.transactionDao().insert(transaction("t1", occurredAt = now))

        viewModel().state.test {
            val state = awaitItemWhere { it.recent.isNotEmpty() }
            assertEquals(BackupReminder.STALE, state.backupReminder)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `times written while the clock was ahead do not silence the warnings for good`() = runTest {
        val settings = settingsHarness.repository
        val nextYear = now + 365 * MezgebDates.DAY_MILLIS
        val lastWeek = now - 7 * MezgebDates.DAY_MILLIS
        settings.markFirstRun(lastWeek)
        settings.recordCapture(nextYear)
        settings.recordBackup(nextYear)
        settings.dismissBackupReminder(nextYear)

        viewModel().onEvent(TodayEvent.Refresh)

        assertEquals(now, settings.observeLastCaptureAt().first())
        assertEquals(now, settings.observeLastBackupAt().first())
        assertEquals(now, settings.observeBackupReminderDismissedAt().first())
        // A time that has passed is a fact and stays.
        assertEquals(lastWeek, settings.observeFirstRunAt().first())
    }

    @Test
    fun `a failed background write is shown with its count and time`() = runTest {
        settingsHarness.repository.recordBackgroundFailure(at = now - 60_000)
        settingsHarness.repository.recordBackgroundFailure(at = now - 1_000)

        viewModel().state.test {
            val state = awaitItemWhere { it.backgroundFailures != null }
            assertEquals(2, state.backgroundFailures?.count)
            assertEquals(now - 1_000, state.backgroundFailures?.lastAt)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `OK on the could-not-save notice clears it`() = runTest {
        settingsHarness.repository.recordBackgroundFailure(at = now)
        val viewModel = viewModel()

        viewModel.state.test {
            awaitItemWhere { it.backgroundFailures != null }
            viewModel.onEvent(TodayEvent.BackgroundFailuresDismissed)
            assertNull(awaitItemWhere { !it.isLoading && it.backgroundFailures == null }.backgroundFailures)
            cancelAndIgnoreRemainingEvents()
        }
        assertNull(settingsHarness.repository.observeBackgroundFailures().first())
    }

    private fun viewModel() = TodayViewModel(
        transactions = transactions,
        rules = rules,
        captureHealth = CaptureHealthMonitor(settingsHarness.repository, access, clock),
        access = access,
        battery = BatteryOptimizationHelper(ApplicationProvider.getApplicationContext<Context>()),
        settings = settingsHarness.repository,
        clock = clock,
        days = LocalDays { day },
        reconcile = ReconcilePeriodUseCase(
            transactions = transactions,
            customers = CustomerRepository(db.customerDao(), db.creditEntryDao()),
            expectedSales = object : ExpectedSalesProvider {
                override suspend fun expectedTotalMinor(periodStart: Long, periodEnd: Long): Long? = null
            },
        ),
    )

    @Test
    fun `a clean week shows no missed-money card`() = runTest {
        val today = MezgebDates.dayBounds(now, zone)
        db.transactionDao().insertAll(
            listOf(transaction("t1", amountMinor = 45_000, occurredAt = today.first + 1)),
        )

        viewModel().state.test {
            val state = awaitItemWhere { !it.isLoading && it.recent.isNotEmpty() }
            assertNull(state.missedThisWeek)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a possible double count this week is shown apart from missing money`() = runTest {
        val today = MezgebDates.dayBounds(now, zone)
        // Three days ago is inside the seven-day window; ten days ago is not.
        val threeDaysAgo = today.first - 3 * MezgebDates.DAY_MILLIS + HOUR_MILLIS
        val tenDaysAgo = today.first - 10 * MezgebDates.DAY_MILLIS + HOUR_MILLIS
        db.transactionDao().insertAll(
            listOf(
                transaction("a", amountMinor = 45_000, occurredAt = threeDaysAgo),
                transaction("b", amountMinor = 45_000, occurredAt = threeDaysAgo + 30_000, possibleDuplicateOfId = "a"),
                transaction("old", amountMinor = 9_000, occurredAt = tenDaysAgo),
                transaction("old2", amountMinor = 9_000, occurredAt = tenDaysAgo + 30_000, possibleDuplicateOfId = "old"),
            ),
        )

        viewModel().state.test {
            val missed = awaitItemWhere { !it.isLoading && it.missedThisWeek != null }.missedThisWeek!!
            assertEquals(1, missed.possibleDuplicateCount)
            assertEquals(45_000L, missed.possibleDuplicatesMinor)
            // A double count is money that may be there twice, not money that is missing.
            assertEquals(0L, missed.possiblyMissingMinor)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private suspend fun ReceiveTurbine<TodayUiState>.awaitLoaded(): TodayUiState =
        awaitItemWhere { !it.isLoading }

    private suspend fun ReceiveTurbine<TodayUiState>.awaitItemWhere(
        predicate: (TodayUiState) -> Boolean,
    ): TodayUiState {
        var item = awaitItem()
        while (!predicate(item)) item = awaitItem()
        return item
    }

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
    }

    private class FakeCaptureAccess(var granted: Boolean = true) : CaptureAccess {
        override fun isNotificationAccessGranted(): Boolean = granted
        override fun settingsIntent(): Intent = Intent("test.settings")
        override fun appSettingsIntent(): Intent = Intent("test.app_settings")
        override fun requestRebind() = Unit
    }
}
