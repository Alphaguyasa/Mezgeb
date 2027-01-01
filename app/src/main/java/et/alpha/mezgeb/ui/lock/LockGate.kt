package et.alpha.mezgeb.ui.lock

import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder

/**
 * Shows [lock] *instead of* [content] while the app is locked, and [content] again
 * where it was left once it is not.
 *
 * Instead, not on top: a ledger composed behind a lock screen is one that a transition,
 * a resize or a recents thumbnail can still show.
 *
 * Where it was left, because the lock comes down in the middle of things. Choosing a
 * backup file means leaving the app for the system's file picker, and coming back from
 * it locks a shop that asks for the PIN at once. The passphrase dialog for the chosen
 * file was then gone, every time, so that shop could never restore a backup. A half
 * filled credit entry was lost the same way. The screens are kept as for a rotation: in
 * memory, with their ViewModels, and not drawn.
 */
@Composable
fun LockGate(isLocked: Boolean, lock: @Composable () -> Unit, content: @Composable () -> Unit) {
    val kept = rememberSaveableStateHolder()
    if (isLocked) lock() else kept.SaveableStateProvider(CONTENT_KEY, content)
}

private const val CONTENT_KEY = "content"
