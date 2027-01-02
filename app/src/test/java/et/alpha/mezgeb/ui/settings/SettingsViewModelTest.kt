package et.alpha.mezgeb.ui.settings

import app.cash.turbine.test
import et.alpha.mezgeb.data.demo.DemoModeController
import et.alpha.mezgeb.data.settings.AppLanguage
import et.alpha.mezgeb.data.settings.LanguagePreference
import et.alpha.mezgeb.data.settings.SettingsRepository
import et.alpha.mezgeb.domain.backup.BackupRepository
import et.alpha.mezgeb.domain.backup.RestoreFailure
import et.alpha.mezgeb.domain.backup.RestoreSummary
import et.alpha.mezgeb.domain.lock.AppLockRepository
import et.alpha.mezgeb.domain.lock.AppLockState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.coroutines.ContinuationInterceptor

/**
 * Settings, with demo mode as the part worth the most attention: it is the only switch
 * in the app that decides which database file a shop's data is read from, and getting
 * it wrong in the wrong direction means writing demo rows into a real ledger.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    private val lockRepository: AppLockRepository = mockk(relaxed = true)
    private val lockState: AppLockState = mockk(relaxed = true)
    private val backups: BackupRepository = mockk(relaxed = true)
    private val demoMode: DemoModeController = mockk(relaxed = true)
    private val languages: LanguagePreference = mockk(relaxed = true)
    private val settings: SettingsRepository = mockk(relaxed = true)
    private val lastBackupAt = MutableStateFlow<Long?>(null)

    private val now = Instant.parse("2026-10-12T09:00:00Z").toEpochMilli()
    private val clock = Clock.fixed(Instant.ofEpochMilli(now), ZoneOffset.UTC)

    /**
     * The dispatcher the ViewModel is given for backup and restore. Unconfined, so the
     * other tests read the outcome straight away; a distinct instance from Main, so a
     * test can tell which one the work ran on (ROADMAP R40).
     */
    private lateinit var io: CoroutineDispatcher

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        io = UnconfinedTestDispatcher()
        every { lockRepository.isLockEnabled() } returns false
        every { lockRepository.isBiometricEnabled() } returns false
        every { lockRepository.timeoutSeconds() } returns 60
        every { demoMode.isEnabled() } returns false
        every { languages.current() } returns AppLanguage.SYSTEM
        every { settings.observeLastBackupAt() } returns lastBackupAt
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() =
        SettingsViewModel(lockRepository, lockState, backups, demoMode, languages, settings, clock, io)

    // --- Initial state -----------------------------------------------------------------

    @Test
    fun `initial state reflects the stored lock and demo settings`() = runTest {
        every { lockRepository.isLockEnabled() } returns true
        every { lockRepository.timeoutSeconds() } returns 300
        every { demoMode.isEnabled() } returns true

        viewModel().state.test {
            val state = awaitItem()
            assertTrue(state.isLockEnabled)
            assertEquals(300, state.lockTimeoutSeconds)
            assertTrue(state.isDemoMode)
            assertFalse(state.restartRequired)
            assertNull(state.dialog)
        }
    }

    // --- Demo mode ---------------------------------------------------------------------

    @Test
    fun `toggling demo on asks first and changes nothing yet`() = runTest {
        val viewModel = viewModel()

        viewModel.state.test {
            awaitItem()
            viewModel.onEvent(SettingsEvent.DemoModeToggled(enabled = true))
            assertEquals(SettingsDialog.EnableDemo, awaitItem().dialog)
        }

        coVerify(exactly = 0) { demoMode.enable() }
        coVerify(exactly = 0) { demoMode.disable() }
    }

    @Test
    fun `toggling demo off asks with the other dialog`() = runTest {
        every { demoMode.isEnabled() } returns true
        val viewModel = viewModel()

        viewModel.state.test {
            awaitItem()
            viewModel.onEvent(SettingsEvent.DemoModeToggled(enabled = false))
            assertEquals(SettingsDialog.DisableDemo, awaitItem().dialog)
        }

        coVerify(exactly = 0) { demoMode.disable() }
    }

    @Test
    fun `dismissing the dialog leaves demo mode alone`() = runTest {
        val viewModel = viewModel()
        viewModel.onEvent(SettingsEvent.DemoModeToggled(enabled = true))
        viewModel.onEvent(SettingsEvent.DialogDismissed)

        viewModel.state.test {
            val state = awaitItem()
            assertNull(state.dialog)
            assertFalse(state.isDemoMode)
            assertFalse(state.restartRequired)
        }
        coVerify(exactly = 0) { demoMode.enable() }
    }

    @Test
    fun `confirming enables the demo and asks for a restart`() = runTest {
        coEvery { demoMode.enable() } answers {
            every { demoMode.isEnabled() } returns true
            Result.success(Unit)
        }

        val viewModel = viewModel()
        viewModel.onEvent(SettingsEvent.DemoModeToggled(enabled = true))
        viewModel.onEvent(SettingsEvent.DemoModeConfirmed)

        viewModel.state.test {
            val state = awaitItem()
            assertTrue(state.isDemoMode)
            assertTrue(state.restartRequired)
            assertFalse(state.isBusy)
            assertNull(state.dialog)
            assertNull(state.message)
        }
        coVerify(exactly = 1) { demoMode.enable() }
    }

    @Test
    fun `confirming from demo mode disables it rather than enabling it again`() = runTest {
        every { demoMode.isEnabled() } returns true
        coEvery { demoMode.disable() } answers {
            every { demoMode.isEnabled() } returns false
        }

        val viewModel = viewModel()
        viewModel.onEvent(SettingsEvent.DemoModeToggled(enabled = false))
        viewModel.onEvent(SettingsEvent.DemoModeConfirmed)

        viewModel.state.test {
            val state = awaitItem()
            assertFalse(state.isDemoMode)
            assertTrue(state.restartRequired)
        }
        coVerify(exactly = 1) { demoMode.disable() }
        coVerify(exactly = 0) { demoMode.enable() }
    }

    /**
     * The failure that matters: seeding threw, so the flag was never flipped. The app
     * must stay on the real ledger and must not restart into a half-built demo.
     */
    @Test
    fun `a failed demo leaves the app on the real ledger and does not restart`() = runTest {
        coEvery { demoMode.enable() } returns Result.failure(IllegalStateException("disk full"))

        val viewModel = viewModel()
        viewModel.onEvent(SettingsEvent.DemoModeToggled(enabled = true))
        viewModel.onEvent(SettingsEvent.DemoModeConfirmed)

        viewModel.state.test {
            val state = awaitItem()
            assertFalse(state.isDemoMode)
            assertFalse(state.restartRequired)
            assertEquals(SettingsMessage.DemoFailed, state.message)
            assertFalse(state.isBusy)
        }
    }

    // --- Restore in demo mode (ROADMAP R39) ----------------------------------------------

    /** The demo database is the one open, and it is deleted when the demo ends. */
    @Test
    fun `a restore in demo mode is refused and nothing is read or written`() = runTest {
        every { demoMode.isEnabled() } returns true
        var opened = 0
        val viewModel = viewModel()

        viewModel.restore("correct horse") { opened++; ByteArrayInputStream(ByteArray(0)) }

        val state = viewModel.state.value
        assertEquals(SettingsMessage.RestoreBlockedInDemo, state.message)
        assertFalse(state.isBusy)
        assertNull(state.dialog)
        assertEquals(0, opened)
        coVerify(exactly = 0) { backups.restore(any(), any()) }
    }

    @Test
    fun `a backup file chosen in demo mode does not open the passphrase dialog`() = runTest {
        every { demoMode.isEnabled() } returns true
        val viewModel = viewModel()

        viewModel.onEvent(SettingsEvent.RestoreFileChosen("content://backup"))

        assertNull(viewModel.state.value.dialog)
        assertEquals(SettingsMessage.RestoreBlockedInDemo, viewModel.state.value.message)
    }

    /** Checked live: demo mode switched on after the screen was built still blocks. */
    @Test
    fun `the demo check reads the controller, not the state captured at start`() = runTest {
        val viewModel = viewModel()
        every { demoMode.isEnabled() } returns true

        viewModel.restore("correct horse") { ByteArrayInputStream(ByteArray(0)) }

        assertEquals(SettingsMessage.RestoreBlockedInDemo, viewModel.state.value.message)
        coVerify(exactly = 0) { backups.restore(any(), any()) }
    }

    /**
     * The control case: outside demo mode the same steps reach the repository. The
     * repository throws so the test does not depend on MockK returning a `Result`,
     * a value class that a relaxed mock answers with a bare `Object`.
     */
    @Test
    fun `outside demo mode a chosen file asks for the passphrase and reaches the repository`() = runTest {
        coEvery { backups.restore(any(), any()) } throws IOException("unreadable")
        val viewModel = viewModel()

        viewModel.onEvent(SettingsEvent.RestoreFileChosen("content://backup"))
        assertEquals(SettingsDialog.RestorePassphrase("content://backup"), viewModel.state.value.dialog)

        viewModel.restore("correct horse") { ByteArrayInputStream(ByteArray(0)) }

        coVerify(exactly = 1) { backups.restore(any(), any()) }
        assertEquals(
            SettingsMessage.RestoreFailed(RestoreFailure.MALFORMED),
            viewModel.state.value.message,
        )
    }

    // --- Language ----------------------------------------------------------------------

    @Test
    fun `the language starts at whatever is stored`() = runTest {
        every { languages.current() } returns AppLanguage.AMHARIC

        viewModel().state.test {
            assertEquals(AppLanguage.AMHARIC, awaitItem().language)
        }
    }

    /**
     * Written through before the state updates, because the caller recreates the
     * Activity on the next line and the new one reads the store, not this state.
     */
    @Test
    fun `choosing a language writes it through immediately`() = runTest {
        val viewModel = viewModel()
        viewModel.onEvent(SettingsEvent.LanguageChosen(AppLanguage.AMHARIC))

        verify(exactly = 1) { languages.set(AppLanguage.AMHARIC) }
        viewModel.state.test {
            assertEquals(AppLanguage.AMHARIC, awaitItem().language)
        }
    }

    // --- Last backup (ROADMAP R23) -------------------------------------------------------

    @Test
    fun `the last backup starts as never and follows the store`() = runTest {
        val viewModel = viewModel()

        viewModel.state.test {
            assertNull(awaitItem().lastBackupAt)
            lastBackupAt.value = now - 1_000
            assertEquals(now - 1_000, awaitItem().lastBackupAt)
        }
    }

    /** Holds a passphrase as the dialog does, then writes as the picker callback does. */
    private fun SettingsViewModel.backUp(
        passphrase: String? = "correct horse",
        onDelete: () -> Unit = {},
        isFileEmpty: () -> Boolean = { true },
        openStream: () -> OutputStream? = { ByteArrayOutputStream() },
    ) {
        if (passphrase != null) holdBackupPassphrase(passphrase)
        writeBackup("content://backup", openStream, isFileEmpty, onDelete)
    }

    @Test
    fun `a backup written in full is stamped with the time`() = runTest {
        val viewModel = viewModel()
        viewModel.backUp()

        coVerify(exactly = 1) { backups.writeBackup(any(), any()) }
        coVerify(exactly = 1) { settings.recordBackup(now) }
        assertEquals(SettingsMessage.BackupWritten("content://backup"), viewModel.state.value.message)
    }

    @Test
    fun `a whole backup stays a success when its date does not fit on the phone`() = runTest {
        coEvery { settings.recordBackup(any()) } throws IOException("disk full")

        val viewModel = viewModel()
        viewModel.backUp()

        assertEquals(SettingsMessage.BackupWritten("content://backup"), viewModel.state.value.message)
        assertFalse(viewModel.state.value.isBusy)
    }

    @Test
    fun `a phone without a file picker says so and forgets the passphrase`() = runTest {
        val viewModel = viewModel()
        viewModel.holdBackupPassphrase("correct horse")

        viewModel.backupPickerMissing()
        assertEquals(SettingsMessage.BackupFailed, viewModel.state.value.message)
        viewModel.backUp(passphrase = null)
        coVerify(exactly = 0) { backups.writeBackup(any(), any()) }

        viewModel.restorePickerMissing()
        assertEquals(
            SettingsMessage.RestoreFailed(RestoreFailure.MALFORMED),
            viewModel.state.value.message,
        )
    }

    @Test
    fun `the held passphrase is the one the backup is written with`() = runTest {
        val seen = mutableListOf<String>()
        coEvery { backups.writeBackup(any(), any()) } answers {
            seen.add(String(firstArg<CharArray>()))
            Unit
        }

        viewModel().backUp(passphrase = "correct horse")

        assertEquals(listOf("correct horse"), seen)
    }

    @Test
    fun `a failed backup is not stamped`() = runTest {
        coEvery { backups.writeBackup(any(), any()) } throws IOException("disk full")

        val viewModel = viewModel()
        viewModel.backUp()

        assertEquals(SettingsMessage.BackupFailed, viewModel.state.value.message)
        coVerify(exactly = 0) { settings.recordBackup(any()) }
    }

    /** ROADMAP R40: 210,000 PBKDF2 rounds and a JSON encode must not run on Main. */
    @Test
    fun `a backup is written on the io dispatcher`() = runTest {
        var ranOn: Any? = null
        coEvery { backups.writeBackup(any(), any()) } coAnswers {
            ranOn = currentCoroutineContext()[ContinuationInterceptor]
            Unit
        }

        viewModel().backUp()

        assertSame(io, ranOn)
    }

    /** ROADMAP R40: a half-written file would look like a backup that is not one. */
    @Test
    fun `a failed backup removes the file it started`() = runTest {
        coEvery { backups.writeBackup(any(), any()) } throws IOException("disk full")
        var deleted = 0

        val viewModel = viewModel()
        viewModel.backUp(onDelete = { deleted++ })

        assertEquals(1, deleted)
        assertEquals(SettingsMessage.BackupFailed, viewModel.state.value.message)
        assertFalse(viewModel.state.value.isBusy)
    }

    /**
     * A file that never opened was never truncated. It may be an older backup the user
     * chose to replace, so it is left as it was.
     */
    @Test
    fun `a backup that cannot open its file leaves the file alone`() = runTest {
        var deleted = 0

        val viewModel = viewModel()
        viewModel.backUp(onDelete = { deleted++ }, openStream = { null })

        assertEquals(0, deleted)
        assertEquals(SettingsMessage.BackupFailed, viewModel.state.value.message)
    }

    @Test
    fun `a backup written in full keeps its file`() = runTest {
        var deleted = 0

        viewModel().backUp(onDelete = { deleted++ })

        assertEquals(0, deleted)
    }

    @Test
    fun `a failed backup whose delete also fails still says it failed`() = runTest {
        coEvery { backups.writeBackup(any(), any()) } throws IOException("disk full")

        val viewModel = viewModel()
        viewModel.backUp(onDelete = { throw SecurityException("no") })

        assertEquals(SettingsMessage.BackupFailed, viewModel.state.value.message)
        assertFalse(viewModel.state.value.isBusy)
    }

    @Test
    fun `a restore makes the next import start over, before the ledger is replaced`() = runTest {
        coEvery { backups.restore(any(), any()) } returns Result.success(RestoreSummary(3, 6))

        viewModel().restore("correct horse") { ByteArrayInputStream(ByteArray(0)) }

        coVerifyOrder {
            settings.restartSmsImport()
            backups.restore(any(), any())
        }
    }

    @Test
    fun `a restore runs on the io dispatcher`() = runTest {
        var ranOn: Any? = null
        coEvery { backups.restore(any(), any()) } coAnswers {
            ranOn = currentCoroutineContext()[ContinuationInterceptor]
            throw IOException("unreadable")
        }

        viewModel().restore("correct horse") { ByteArrayInputStream(ByteArray(0)) }

        assertSame(io, ranOn)
    }

    @Test
    fun `a backup with no file to write to is not stamped`() = runTest {
        viewModel().backUp(openStream = { null })

        coVerify(exactly = 0) { settings.recordBackup(any()) }
    }

    /** A demo backup holds the demo shop. Stamping it would quiet the real reminder. */
    @Test
    fun `a backup taken in demo mode is not stamped`() = runTest {
        every { demoMode.isEnabled() } returns true

        viewModel().backUp()

        coVerify(exactly = 0) { settings.recordBackup(any()) }
    }

    /**
     * ROADMAP R38. After a process death the picker's result arrives in a new
     * ViewModel that never held a passphrase. It must refuse, not write with "".
     */
    @Test
    fun `a file that arrives with no passphrase writes nothing and removes the file`() = runTest {
        var deleted = 0
        var opened = 0
        val viewModel = viewModel()

        viewModel.backUp(
            passphrase = null,
            onDelete = { deleted++ },
            openStream = { opened++; ByteArrayOutputStream() },
        )

        assertEquals(SettingsMessage.BackupPassphraseLost, viewModel.state.value.message)
        assertFalse(viewModel.state.value.isBusy)
        assertEquals(1, deleted)
        assertEquals(0, opened)
        coVerify(exactly = 0) { backups.writeBackup(any(), any()) }
        coVerify(exactly = 0) { settings.recordBackup(any()) }
    }

    @Test
    fun `with no passphrase, an existing file chosen to be replaced is left alone`() = runTest {
        var deleted = 0
        val viewModel = viewModel()

        viewModel.backUp(passphrase = null, onDelete = { deleted++ }, isFileEmpty = { false })

        assertEquals(SettingsMessage.BackupPassphraseLost, viewModel.state.value.message)
        assertEquals(0, deleted)
    }

    @Test
    fun `a passphrase is used once, so a second file gets the refusal`() = runTest {
        var deleted = 0
        val viewModel = viewModel()
        viewModel.backUp()

        viewModel.writeBackup("content://second", { ByteArrayOutputStream() }, { true }, { deleted++ })

        assertEquals(SettingsMessage.BackupPassphraseLost, viewModel.state.value.message)
        assertEquals(1, deleted)
        coVerify(exactly = 1) { backups.writeBackup(any(), any()) }
    }

    @Test
    fun `cancelling the picker drops the held passphrase`() = runTest {
        val viewModel = viewModel()
        viewModel.holdBackupPassphrase("correct horse")
        viewModel.backupFileCancelled()

        viewModel.writeBackup("content://backup", { ByteArrayOutputStream() }, { true }, {})

        assertEquals(SettingsMessage.BackupPassphraseLost, viewModel.state.value.message)
        coVerify(exactly = 0) { backups.writeBackup(any(), any()) }
    }

    @Test
    fun `a passphrase too short to restore is refused before anything is written`() = runTest {
        var deleted = 0
        val viewModel = viewModel()

        viewModel.backUp(passphrase = "short", onDelete = { deleted++ })

        assertEquals(SettingsMessage.BackupPassphraseLost, viewModel.state.value.message)
        assertEquals(1, deleted)
        coVerify(exactly = 0) { backups.writeBackup(any(), any()) }
    }

    @Test
    fun `a delete that throws still ends in the refusal message`() = runTest {
        val viewModel = viewModel()

        viewModel.backUp(passphrase = null, onDelete = { throw SecurityException("no") })

        assertEquals(SettingsMessage.BackupPassphraseLost, viewModel.state.value.message)
    }

    // --- PIN, which shares the same dialog machinery -----------------------------------

    @Test
    fun `a PIN offered without the acknowledgement is rejected`() = runTest {
        val viewModel = viewModel()
        viewModel.onEvent(SettingsEvent.PinEntered("1379", acknowledged = false))

        viewModel.state.test {
            assertEquals(SettingsMessage.PinRejected, awaitItem().message)
        }
    }

    @Test
    fun `an unacceptable PIN is rejected even when acknowledged`() = runTest {
        val viewModel = viewModel()
        viewModel.onEvent(SettingsEvent.PinEntered("1111", acknowledged = true))

        viewModel.state.test {
            assertEquals(SettingsMessage.PinRejected, awaitItem().message)
        }
    }
}
