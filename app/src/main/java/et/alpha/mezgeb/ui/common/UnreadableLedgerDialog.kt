package et.alpha.mezgeb.ui.common

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import et.alpha.mezgeb.R

/**
 * Says that the ledger could not be opened and an empty one was started.
 *
 * Closed only by its button. An empty ledger with no explanation reads as "the app lost
 * my records", and the one thing that helps, restoring a backup, has to be said.
 */
@Composable
fun UnreadableLedgerDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.ledger_unreadable_title)) },
        text = { Text(stringResource(R.string.ledger_unreadable_body)) },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.ledger_unreadable_dismiss)) }
        },
    )
}
