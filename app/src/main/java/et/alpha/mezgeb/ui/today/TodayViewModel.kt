package et.alpha.mezgeb.ui.today

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import et.alpha.mezgeb.capture.CaptureHealth
import et.alpha.mezgeb.capture.CaptureHealthMonitor
import et.alpha.mezgeb.capture.notification.CaptureAccess
import et.alpha.mezgeb.capture.vendor.BatteryOptimizationHelper
import et.alpha.mezgeb.data.repo.RuleRepository
import et.alpha.mezgeb.data.repo.TransactionRepository
import et.alpha.mezgeb.data.settings.BackgroundFailures
import et.alpha.mezgeb.data.settings.SettingsRepository
import et.alpha.mezgeb.domain.backup.BackupReminder
import et.alpha.mezgeb.domain.backup.BackupReminderPolicy
import et.alpha.mezgeb.domain.model.Direction
import et.alpha.mezgeb.domain.reconcile.MissedMoney
import et.alpha.mezgeb.domain.reconcile.ReconcilePeriodUseCase
import et.alpha.mezgeb.ui.common.TransactionUiModel
import et.alpha.mezgeb.ui.common.toUiModel
import et.alpha.mezgeb.util.LocalDays
import et.alpha.mezgeb.util.MezgebDates
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import javax.inject.Inject

/**
 * What the owner sees when she opens the app.
 *
 * @param isEmpty distinguishes "nothing has happened today" from "nothing has ever
 *   happened", because the two need different words: one is a quiet morning, the
 *   other means capture may never have worked.
 */
data class TodayUiState(
    val isLoading: Boolean = true,
    val totalInMinor: Long = 0L,
    val totalOutMinor: Long = 0L,
    val captureHealth: CaptureHealth = CaptureHealth.HEALTHY,
    val reviewQueueCount: Int = 0,
    val recent: List<TransactionUiModel> = emptyList(),
    val hasEverCaptured: Boolean = false,
    /** Null when no backup reminder is due, or the owner said "not now" recently. */
    val backupReminder: BackupReminder? = null,
    /** Background work that failed since the owner last said "OK" (ROADMAP R48). */
    val backgroundFailures: BackgroundFailures? = null,
    /**
     * The last seven days' "money you may have missed" (ROADMAP M-next). Null when
     * there is nothing to show, so a clean week shows no card at all.
     */
    val missedThisWeek: MissedMoney? = null,
    val errorMessage: ErrorKind? = null,
) {
    val netMinor: Long get() = totalInMinor - totalOutMinor
    val isEmpty: Boolean get() = recent.isEmpty()

    enum class ErrorKind { LOAD_FAILED }
}

sealed interface TodayEvent {
    /** Re-checks notification access and rolls the day over if it has changed. */
    data object Refresh : TodayEvent

    /** "Not now" on the backup reminder. It comes back after another interval. */
    data object BackupReminderDismissed : TodayEvent

    /** "OK" on the could-not-save notice. A later failure brings it back. */
    data object BackgroundFailuresDismissed : TodayEvent
}

@HiltViewModel
class TodayViewModel @Inject constructor(
    private val transactions: TransactionRepository,
    rules: RuleRepository,
    private val captureHealth: CaptureHealthMonitor,
    private val access: CaptureAccess,
    private val battery: BatteryOptimizationHelper,
    private val settings: SettingsRepository,
    private val clock: Clock,
    private val days: LocalDays,
    private val reconcile: ReconcilePeriodUseCase,
) : ViewModel() {

    private val refreshes = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<TodayUiState> = refreshes
        // The day's bounds come from LocalDays, which moves on at local midnight, and
        // the ticker restarts on every refresh. A shop that keeps the app open past
        // midnight would otherwise still be totalling yesterday until it left and came
        // back; the restart catches a clock the owner changed by hand.
        .flatMapLatest { days.observe() }
        .flatMapLatest { bounds -> todayFlow(rules, bounds) }
        .catch { emit(TodayUiState(isLoading = false, errorMessage = TodayUiState.ErrorKind.LOAD_FAILED)) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = TodayUiState(),
        )

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun todayFlow(rules: RuleRepository, bounds: LongRange) = run {
        val totals = combine(
            transactions.observeSum(Direction.IN, bounds.first, bounds.last),
            transactions.observeSum(Direction.OUT, bounds.first, bounds.last),
        ) { inMinor, outMinor -> inMinor to outMinor }

        val recent = combine(
            transactions.observeRecent(RECENT_LIMIT),
            rules.observeCategories(),
        ) { list, categories ->
            val namesById = categories.associate { it.id to it.name }
            list.map { it.toUiModel(categoryName = namesById[it.categoryId]) }
        }

        // The same arithmetic as the reconcile screen, over the last seven days up to
        // the end of today. It is worked out again whenever the latest rows or the
        // review queue change, which is when its answer can change; the refresh on
        // every return to the screen covers the rest (a dismissed duplicate, say).
        val missed = combine(
            transactions.observeRecent(RECENT_LIMIT),
            transactions.observeUnmatchedCount(),
        ) { _, _ -> }
            .mapLatest {
                val weekStart = bounds.first - (WEEK_DAYS - 1) * MezgebDates.DAY_MILLIS
                val week = reconcile(weekStart, bounds.last, openedAt = clock.millis())
                MissedMoney.from(week.explanations).takeUnless { it.isEmpty }
            }

        val stamps = combine(
            settings.observeLastBackupAt(),
            settings.observeFirstRunAt(),
            settings.observeBackupReminderDismissedAt(),
            settings.observeBackgroundFailures(),
            missed,
        ) { lastBackupAt, firstRunAt, dismissedAt, failures, missedThisWeek ->
            Stamps(lastBackupAt, firstRunAt, dismissedAt, failures, missedThisWeek)
        }

        combine(
            totals,
            recent,
            transactions.observeUnmatchedCount(),
            captureHealth.observe(),
            stamps,
        ) { (inMinor, outMinor), rows, unmatched, health, stamps ->
            TodayUiState(
                isLoading = false,
                totalInMinor = inMinor,
                totalOutMinor = outMinor,
                captureHealth = health,
                reviewQueueCount = unmatched,
                recent = rows,
                // Anything at all in the ledger, today or not, means capture has worked
                // at least once. An empty Today then means a quiet day, not a dead app.
                hasEverCaptured = rows.isNotEmpty(),
                // The same "anything in the ledger" test: an empty ledger has nothing
                // to lose, so it is not asked to back anything up.
                backupReminder = BackupReminderPolicy.reminderFor(
                    now = clock.millis(),
                    lastBackupAt = stamps.lastBackupAt,
                    firstRunAt = stamps.firstRunAt,
                    dismissedAt = stamps.dismissedAt,
                    hasTransactions = rows.isNotEmpty(),
                ),
                backgroundFailures = stamps.backgroundFailures,
                missedThisWeek = stamps.missedThisWeek,
            )
        }
    }

    fun onEvent(event: TodayEvent) {
        when (event) {
            TodayEvent.Refresh -> {
                captureHealth.refresh()
                refreshes.update { it + 1 }
                viewModelScope.launch {
                    // Refused by a full phone, it is tried again on the next return.
                    runCatching { settings.pullBackFutureTimes(clock.millis()) }
                }
            }

            TodayEvent.BackupReminderDismissed -> viewModelScope.launch {
                // Refused by a full phone, the reminder stays; see below.
                runCatching { settings.dismissBackupReminder(clock.millis()) }
            }

            TodayEvent.BackgroundFailuresDismissed -> viewModelScope.launch {
                // The same full disk that caused the notice can refuse this write. The
                // notice then simply stays, which is the honest outcome.
                runCatching { settings.clearBackgroundFailures() }
            }
        }
    }

    /** The fix for the banner the user is looking at, not a generic settings screen. */
    fun healthFixIntent(health: CaptureHealth): Intent? = when (health) {
        CaptureHealth.NO_ACCESS -> access.settingsIntent()
        CaptureHealth.SILENT_TOO_LONG -> battery.settingsIntent()
        CaptureHealth.HEALTHY -> null
    }

    private data class Stamps(
        val lastBackupAt: Long?,
        val firstRunAt: Long?,
        val dismissedAt: Long?,
        val backgroundFailures: BackgroundFailures?,
        val missedThisWeek: MissedMoney?,
    )

    private companion object {
        const val RECENT_LIMIT = 10
        const val WEEK_DAYS = 7
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
