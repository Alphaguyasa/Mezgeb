package et.alpha.mezgeb.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import et.alpha.mezgeb.data.demo.DemoModeController
import et.alpha.mezgeb.data.settings.AppLanguage
import et.alpha.mezgeb.data.settings.LanguagePreference
import et.alpha.mezgeb.data.settings.SettingsRepository
import et.alpha.mezgeb.di.IoDispatcher
import et.alpha.mezgeb.domain.backup.BackupCrypto
import et.alpha.mezgeb.domain.backup.BackupRepository
import et.alpha.mezgeb.domain.backup.RestoreException
import et.alpha.mezgeb.domain.backup.RestoreFailure
import et.alpha.mezgeb.domain.lock.AppLockRepository
import et.alpha.mezgeb.domain.lock.AppLockState
import et.alpha.mezgeb.domain.lock.PinCredential
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.time.Clock
import java.io.IOException
import javax.inject.Inject

/** Which dialog, if any, is in front of the settings list. */
sealed interface SettingsDialog {
    data object SetPin : SettingsDialog
    data object RemovePin : SettingsDialog
    data object BackupPassphrase : SettingsDialog
    data class RestorePassphrase(val uri: String) : SettingsDialog
    data object EnableDemo : SettingsDialog
    data object DisableDemo : SettingsDialog
}

data class SettingsUiState(
    val isLockEnabled: Boolean = false,
    val isBiometricEnabled: Boolean = false,
    val lockTimeoutSeconds: Int = 60,
    val isDemoMode: Boolean = false,
    val language: AppLanguage = AppLanguage.SYSTEM,
    /** What the shop calls itself, for the header of an exported summary. */
    val shopName: String = "",
    /** When a backup was last written in full. Null means never. */
    val lastBackupAt: Long? = null,
    /**
     * Set once the database file the app should open has changed. The route restarts
     * the process; the flag lives in state rather than in a one-shot channel so that a
     * restart interrupted by a configuration change still happens.
     */
    val restartRequired: Boolean = false,
    val dialog: SettingsDialog? = null,
    val isBusy: Boolean = false,
    val message: SettingsMessage? = null,
)

/** Something to tell the user once, then forget. */
sealed interface SettingsMessage {
    data object PinSet : SettingsMessage
    data object PinRemoved : SettingsMessage
    data object PinRejected : SettingsMessage
    data class BackupWritten(val uri: String) : SettingsMessage
    data class Restored(val rows: Int) : SettingsMessage
    data class RestoreFailed(val reason: RestoreFailure) : SettingsMessage
    data object BackupFailed : SettingsMessage

    /**
     * The file came back from the picker but the passphrase was gone, because the
     * process was killed while the picker was open. Nothing was written.
     */
    data object BackupPassphraseLost : SettingsMessage
    data object DemoFailed : SettingsMessage

    /** The shop name could not be stored: the phone has no room left. */
    data object ShopNameNotSaved : SettingsMessage

    /**
     * A restore was asked for while demo mode is on. It would land in the demo file,
     * which is deleted when demo mode is turned off (ROADMAP R39).
     */
    data object RestoreBlockedInDemo : SettingsMessage
}

sealed interface SettingsEvent {
    data object LockRequested : SettingsEvent
    data object UnlockRequested : SettingsEvent
    data class PinEntered(val pin: String, val acknowledged: Boolean) : SettingsEvent
    data object RemovePinConfirmed : SettingsEvent
    data class BiometricToggled(val enabled: Boolean) : SettingsEvent
    data class TimeoutChosen(val seconds: Int) : SettingsEvent

    data object BackupRequested : SettingsEvent
    data class RestoreFileChosen(val uri: String) : SettingsEvent
    data object DialogDismissed : SettingsEvent
    data object MessageShown : SettingsEvent

    data class DemoModeToggled(val enabled: Boolean) : SettingsEvent
    data object DemoModeConfirmed : SettingsEvent

    data class LanguageChosen(val language: AppLanguage) : SettingsEvent
    data class ShopNameChanged(val name: String) : SettingsEvent
}

/**
 * Language, the shop name, security, backup and demo mode.
 *
 * The backup passphrase is never stored — not in DataStore, not in
 * `EncryptedSharedPreferences`, not in UI state, not in `SavedStateHandle`. A
 * passphrase kept next to the file it protects is decoration. It is held in memory
 * here, and only for as long as the file picker is open: the ViewModel outlives a
 * rotation, which a Compose `remember` did not (ROADMAP R38). A process death loses
 * it, on purpose, and [writeBackup] then refuses rather than guessing.
 *
 * Backup and restore run on [io], never on the main thread. A backup derives its key
 * with 210,000 PBKDF2 rounds, encodes the whole ledger as JSON and writes it through a
 * content provider; on a cheap phone that is long enough for "app not responding"
 * (ROADMAP R40). `BackupRepository` does not switch dispatcher itself, so it is done
 * here, where the stream is opened.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val lockRepository: AppLockRepository,
    private val lockState: AppLockState,
    private val backups: BackupRepository,
    private val demoMode: DemoModeController,
    private val languages: LanguagePreference,
    private val settings: SettingsRepository,
    private val clock: Clock,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {

    private val _state = MutableStateFlow(
        SettingsUiState(
            isLockEnabled = lockRepository.isLockEnabled(),
            isBiometricEnabled = lockRepository.isBiometricEnabled(),
            lockTimeoutSeconds = lockRepository.timeoutSeconds(),
            isDemoMode = demoMode.isEnabled(),
            language = languages.current(),
        ),
    )
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    /** The backup passphrase while the file picker is open. See the class comment. */
    private var heldPassphrase: CharArray? = null

    init {
        // Read once rather than collected: the only writer is this screen, and a flow
        // that echoed back what the user just typed would fight the text field.
        viewModelScope.launch {
            val stored = settings.shopName().orEmpty()
            if (stored.isNotEmpty()) _state.update { it.copy(shopName = stored) }
        }
        // Collected, unlike the shop name: nothing on this screen types into it, and
        // the line under Backup should change the moment a backup is written.
        viewModelScope.launch {
            settings.observeLastBackupAt().collect { at ->
                _state.update { it.copy(lastBackupAt = at) }
            }
        }
    }

    fun onEvent(event: SettingsEvent) {
        when (event) {
            SettingsEvent.LockRequested -> _state.update { it.copy(dialog = SettingsDialog.SetPin) }
            SettingsEvent.UnlockRequested ->
                _state.update { it.copy(dialog = SettingsDialog.RemovePin) }

            is SettingsEvent.PinEntered -> setPin(event)
            SettingsEvent.RemovePinConfirmed -> removePin()

            is SettingsEvent.BiometricToggled -> viewModelScope.launch {
                lockRepository.setBiometricEnabled(event.enabled)
                _state.update { it.copy(isBiometricEnabled = event.enabled) }
            }

            is SettingsEvent.TimeoutChosen -> viewModelScope.launch {
                lockRepository.setTimeoutSeconds(event.seconds)
                _state.update { it.copy(lockTimeoutSeconds = event.seconds) }
            }

            SettingsEvent.BackupRequested ->
                _state.update { it.copy(dialog = SettingsDialog.BackupPassphrase) }

            is SettingsEvent.RestoreFileChosen -> _state.update {
                if (demoMode.isEnabled()) {
                    it.copy(dialog = null, message = SettingsMessage.RestoreBlockedInDemo)
                } else {
                    it.copy(dialog = SettingsDialog.RestorePassphrase(event.uri))
                }
            }

            SettingsEvent.DialogDismissed -> _state.update { it.copy(dialog = null) }
            SettingsEvent.MessageShown -> _state.update { it.copy(message = null) }

            is SettingsEvent.DemoModeToggled -> _state.update {
                it.copy(
                    dialog = if (event.enabled) {
                        SettingsDialog.EnableDemo
                    } else {
                        SettingsDialog.DisableDemo
                    },
                )
            }

            SettingsEvent.DemoModeConfirmed -> switchDemoMode()

            // Written synchronously, not in a coroutine: the caller recreates the
            // Activity immediately afterwards and has to read back what was just set.
            is SettingsEvent.LanguageChosen -> {
                languages.set(event.language)
                _state.update { it.copy(language = event.language) }
            }

            // Echoed to the field immediately and persisted behind it. A name that
            // lagged a keystroke behind what was typed would be unusable.
            is SettingsEvent.ShopNameChanged -> {
                _state.update { it.copy(shopName = event.name) }
                viewModelScope.launch {
                    try {
                        settings.setShopName(event.name)
                    } catch (e: IOException) {
                        _state.update { it.copy(message = SettingsMessage.ShopNameNotSaved) }
                    }
                }
            }
        }
    }

    /**
     * The real ledger is not copied, exported or restored here. Enabling demo mode
     * points the app at a different file; disabling points it back. Whichever way it
     * goes, the process restarts, because the database is a singleton chosen at startup.
     */
    private fun switchDemoMode() {
        val turningOn = !demoMode.isEnabled()
        _state.update { it.copy(isBusy = true, dialog = null) }

        viewModelScope.launch {
            val result = if (turningOn) demoMode.enable() else runCatching { demoMode.disable() }
            _state.update {
                it.copy(
                    isBusy = false,
                    isDemoMode = demoMode.isEnabled(),
                    restartRequired = result.isSuccess,
                    message = if (result.isSuccess) null else SettingsMessage.DemoFailed,
                )
            }
        }
    }

    /**
     * @param acknowledged the user has read that a lost PIN means lost data. Enforced
     *   here as well as in the dialog, so the rule survives a redesign of the dialog.
     */
    private fun setPin(event: SettingsEvent.PinEntered) {
        if (!event.acknowledged || !PinCredential.isAcceptable(event.pin)) {
            _state.update { it.copy(message = SettingsMessage.PinRejected) }
            return
        }

        viewModelScope.launch {
            val saved = lockRepository.setPin(event.pin)
            if (saved) lockState.onLockEnabled()
            _state.update {
                it.copy(
                    dialog = null,
                    isLockEnabled = saved,
                    message = if (saved) SettingsMessage.PinSet else SettingsMessage.PinRejected,
                )
            }
        }
    }

    private fun removePin() {
        viewModelScope.launch {
            lockRepository.clearPin()
            lockState.onLockDisabled()
            _state.update {
                it.copy(
                    dialog = null,
                    isLockEnabled = false,
                    isBiometricEnabled = false,
                    message = SettingsMessage.PinRemoved,
                )
            }
        }
    }

    /** Called when the passphrase dialog is confirmed, just before the picker opens. */
    fun holdBackupPassphrase(passphrase: String) {
        clearHeldPassphrase()
        heldPassphrase = passphrase.toCharArray()
        _state.update { it.copy(dialog = null) }
    }

    /** The picker was closed without choosing a file. */
    fun backupFileCancelled() = clearHeldPassphrase()

    /** The phone has nothing to choose a place for the file with. */
    fun backupPickerMissing() {
        clearHeldPassphrase()
        _state.update { it.copy(message = SettingsMessage.BackupFailed) }
    }

    /** The phone has nothing to choose the backup with. */
    fun restorePickerMissing() =
        _state.update { it.copy(message = SettingsMessage.RestoreFailed(RestoreFailure.MALFORMED)) }

    /**
     * Writes the backup to the file the picker returned, with the passphrase held by
     * [holdBackupPassphrase].
     *
     * @param isFileEmpty whether the picked file is known to hold nothing. Without a
     *   passphrase only such a file is removed: some pickers let the user choose an
     *   existing file to replace, and that may be their last good backup.
     * @param deleteFile removes the file the picker just created. Used when there is no
     *   passphrase to write it with, and when a write that had opened the file fails:
     *   an empty or half-written file left behind would look like a backup that is not
     *   one (ROADMAP R40). A file that could not be opened is left alone, because some
     *   pickers let the user choose an existing file to replace, and that file is still
     *   whole until it is opened for writing.
     */
    fun writeBackup(
        uri: String,
        openStream: () -> OutputStream?,
        isFileEmpty: () -> Boolean,
        deleteFile: () -> Unit,
    ) {
        val passphrase = heldPassphrase
        heldPassphrase = null

        if (passphrase == null || passphrase.size < BackupCrypto.MIN_PASSPHRASE_LENGTH) {
            passphrase?.fill(Char.MIN_VALUE)
            runCatching { if (isFileEmpty()) deleteFile() }
            _state.update {
                it.copy(isBusy = false, dialog = null, message = SettingsMessage.BackupPassphraseLost)
            }
            return
        }

        _state.update { it.copy(isBusy = true, dialog = null) }
        viewModelScope.launch {
            val result = try {
                withContext(io) {
                    var opened = false
                    runCatching {
                        val stream = openStream() ?: error("no output stream")
                        opened = true
                        stream.use { backups.writeBackup(passphrase, it) }
                    }.onFailure { if (opened) runCatching(deleteFile) }
                }
            } finally {
                passphrase.fill(Char.MIN_VALUE)
            }
            // Only a whole file counts, and only a file of the real ledger: a backup
            // taken in demo mode holds the demo shop, and stamping it would quiet the
            // reminder for a ledger that was never saved (ROADMAP R23).
            if (result.isSuccess && !demoMode.isEnabled()) {
                try {
                    settings.recordBackup(clock.millis())
                } catch (_: IOException) {
                    // The backup is whole, often on a card or a drive with room to spare.
                    // Only the date of it did not fit on this phone: the reminder comes
                    // back too early, which is better than closing the app here.
                }
            }
            _state.update {
                it.copy(
                    isBusy = false,
                    message = if (result.isSuccess) {
                        SettingsMessage.BackupWritten(uri)
                    } else {
                        SettingsMessage.BackupFailed
                    },
                )
            }
        }
    }

    private fun clearHeldPassphrase() {
        heldPassphrase?.fill(Char.MIN_VALUE)
        heldPassphrase = null
    }

    override fun onCleared() = clearHeldPassphrase()

    /**
     * Restore replaces everything. The confirmation lives in the dialog; by the time
     * this runs the user has said yes twice — once to the file, once to the wipe.
     */
    fun restore(passphrase: String, openStream: () -> InputStream?) {
        // The button is disabled in demo mode and the file is refused when it comes
        // back, but this is the line that matters: the demo database is the one open
        // now, and a restore into it would be deleted with the demo. Checked live, not
        // from state, so a stale screen cannot get past it.
        if (demoMode.isEnabled()) {
            _state.update { it.copy(dialog = null, message = SettingsMessage.RestoreBlockedInDemo) }
            return
        }
        _state.update { it.copy(isBusy = true, dialog = null) }
        viewModelScope.launch {
            val result = withContext(io) {
                runCatching {
                    val stream = openStream() ?: error("no input stream")
                    // First, so that being killed in between costs a slow import and not
                    // payments. A phone too full for this small file goes on regardless.
                    try {
                        settings.restartSmsImport()
                    } catch (_: IOException) {
                        // The import then goes on from where it was, as before.
                    }
                    stream.use { backups.restore(it, passphrase.toCharArray()) }
                }.getOrElse { Result.failure(it) }
            }

            _state.update { current ->
                current.copy(
                    isBusy = false,
                    message = result.fold(
                        onSuccess = { SettingsMessage.Restored(it.rowsRestored) },
                        onFailure = { error ->
                            SettingsMessage.RestoreFailed(
                                (error as? RestoreException)?.reason ?: RestoreFailure.MALFORMED,
                            )
                        },
                    ),
                )
            }
        }
    }
}
