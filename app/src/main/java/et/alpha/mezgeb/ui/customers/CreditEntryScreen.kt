package et.alpha.mezgeb.ui.customers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import et.alpha.mezgeb.R
import et.alpha.mezgeb.designsystem.MezgebTheme
import et.alpha.mezgeb.designsystem.component.AmountKeypad
import et.alpha.mezgeb.designsystem.component.BackButton
import et.alpha.mezgeb.designsystem.component.ChannelChip
import et.alpha.mezgeb.designsystem.component.MezgebScaffold
import et.alpha.mezgeb.domain.credit.RepaymentMatch
import et.alpha.mezgeb.ui.common.rememberDayLabel
import et.alpha.mezgeb.util.MezgebDates
import et.alpha.mezgeb.util.MoneyFormatter
import java.time.ZoneId

@Composable
fun CreditEntryRoute(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CreditEntryViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    // Saved, deleted, or the entry being corrected was already removed: in each case
    // the statement behind this screen is the place to look now.
    LaunchedEffect(state.isSaved, state.entryNotFound) {
        if (state.isSaved || state.entryNotFound) onBack()
    }

    CreditEntryScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onBack = onBack,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreditEntryScreen(
    state: CreditEntryUiState,
    onEvent: (CreditEntryEvent) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = MezgebTheme.spacing
    val snackbarHostState = remember { SnackbarHostState() }
    var showDatePicker by remember { mutableStateOf(false) }
    val saveFailedText = stringResource(R.string.credit_save_failed)
    val deleteFailedText = stringResource(R.string.credit_entry_delete_failed)

    LaunchedEffect(state.errorMessage) {
        val text = when (state.errorMessage) {
            CreditEntryUiState.ErrorKind.SAVE_FAILED -> saveFailedText
            CreditEntryUiState.ErrorKind.DELETE_FAILED -> deleteFailedText
            null -> return@LaunchedEffect
        }
        snackbarHostState.showSnackbar(text)
        onEvent(CreditEntryEvent.ErrorShown)
    }

    MezgebScaffold(
        title = stringResource(
            when {
                state.isEditing -> R.string.credit_entry_edit_title
                state.isRepayment -> R.string.credit_record_repayment
                else -> R.string.credit_add_sale
            },
        ),
        modifier = modifier,
        navigationIcon = { BackButton(onBack) },
        actions = {
            if (state.isEditing) {
                IconButton(
                    onClick = { onEvent(CreditEntryEvent.RequestDelete) },
                    enabled = state.canDelete,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = stringResource(R.string.credit_entry_delete),
                    )
                }
            }
        },
        snackbarHostState = snackbarHostState,
    ) { inner ->
        Column(
            modifier = Modifier
                .padding(inner)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(spacing.screenGutter),
            verticalArrangement = Arrangement.spacedBy(spacing.lg),
        ) {
            state.customer?.let { customer ->
                Text(
                    text = customer.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    text = state.amountText + " " + MoneyFormatter.DEFAULT_CURRENCY,
                    style = MaterialTheme.typography.displayMedium,
                    color = if (state.amountMinor > 0) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            AmountKeypad(
                onDigit = { onEvent(CreditEntryEvent.DigitPressed(it)) },
                onDoubleZero = { onEvent(CreditEntryEvent.DoubleZeroPressed) },
                onBackspace = { onEvent(CreditEntryEvent.BackspacePressed) },
            )

            OutlinedButton(
                onClick = { showDatePicker = true },
                modifier = Modifier.heightIn(min = spacing.touchTarget),
            ) {
                Text(rememberDayLabel(state.occurredAt))
            }

            OutlinedTextField(
                value = state.note,
                onValueChange = { onEvent(CreditEntryEvent.NoteChanged(it)) },
                label = { Text(stringResource(R.string.detail_field_note)) },
                modifier = Modifier.fillMaxWidth(),
            )

            // A correction keeps the entry's link as it is (see CreditEntryViewModel), so
            // the list of payments to link is for new repayments only.
            if (state.isRepayment && !state.isEditing) {
                MatchList(
                    matches = state.matches,
                    linkedTransactionId = state.linkedTransactionId,
                    onPick = { onEvent(CreditEntryEvent.TransactionPicked(it)) },
                )
            }

            Button(
                onClick = { onEvent(CreditEntryEvent.Save) },
                enabled = state.canSave,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = spacing.touchTarget),
            ) {
                Text(stringResource(R.string.action_save))
            }
        }
    }

    if (state.isConfirmingDelete) {
        AlertDialog(
            onDismissRequest = { onEvent(CreditEntryEvent.DismissDelete) },
            title = { Text(stringResource(R.string.credit_entry_delete_title)) },
            text = { Text(stringResource(R.string.credit_entry_delete_body)) },
            confirmButton = {
                TextButton(onClick = { onEvent(CreditEntryEvent.ConfirmDelete) }) {
                    Text(stringResource(R.string.credit_entry_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { onEvent(CreditEntryEvent.DismissDelete) }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (showDatePicker) {
        val zone = ZoneId.systemDefault()
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = MezgebDates.toPickerDay(state.occurredAt, zone),
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        pickerState.selectedDateMillis?.let { picked ->
                            onEvent(
                                CreditEntryEvent.DateChanged(
                                    MezgebDates.withPickedDay(state.occurredAt, picked, zone),
                                ),
                            )
                        }
                        showDatePicker = false
                    },
                ) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        ) {
            DatePicker(state = pickerState)
        }
    }
}

/**
 * Captured payments this repayment might be. Suggested, never assumed.
 *
 * Each row states why it is being offered — same amount, same phone — because a
 * ranked list with no stated reason is one people either trust blindly or ignore.
 *
 * Only the best few are shown at first. The save button is below this list, and a shop
 * that takes two hundred payments a week had to scroll past all of them to reach it.
 */
@Composable
private fun MatchList(
    matches: List<RepaymentMatch>,
    linkedTransactionId: String?,
    onPick: (String) -> Unit,
) {
    val spacing = MezgebTheme.spacing
    var limit by rememberSaveable { mutableIntStateOf(MATCHES_AT_FIRST) }
    val visible = visibleMatches(matches, linkedTransactionId, limit)
    Column(verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
        Text(
            text = stringResource(R.string.credit_match_heading),
            style = MaterialTheme.typography.titleSmall,
        )
        if (matches.isEmpty()) {
            Text(
                text = stringResource(R.string.credit_match_none),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }

        visible.forEach { match ->
            val isLinked = match.transaction.id == linkedTransactionId
            Card(
                onClick = { onPick(match.transaction.id) },
                colors = CardDefaults.cardColors(
                    containerColor = if (isLinked) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                ),
                // The whole row is one control, read out with whether it is the one picked.
                modifier = Modifier.fillMaxWidth().semantics { selected = isLinked },
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(spacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                ) {
                    RadioButton(selected = isLinked, onClick = null)
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = MoneyFormatter.format(match.transaction.amountMinor),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = (match.transaction.counterpartyName ?: "") + " · " +
                                rememberDayLabel(match.transaction.occurredAt),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val reason = when {
                            match.matchesAmount && match.matchesPhone ->
                                R.string.credit_match_amount_and_phone
                            match.matchesAmount -> R.string.credit_match_amount
                            match.matchesPhone -> R.string.credit_match_phone
                            else -> null
                        }
                        reason?.let {
                            Text(
                                text = stringResource(it),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    ChannelChip(match.transaction.channel)
                }
            }
        }

        if (visible.size < matches.size) {
            TextButton(
                onClick = { limit += MATCHES_PER_STEP },
                modifier = Modifier.heightIn(min = spacing.touchTarget),
            ) {
                Text(stringResource(R.string.credit_match_more))
            }
        }
    }
}

/**
 * The first [limit] of [matches], and the picked one wherever it ranks: changing the
 * amount after picking moves it down, and a link must never be saved out of sight.
 */
internal fun visibleMatches(
    matches: List<RepaymentMatch>,
    linkedTransactionId: String?,
    limit: Int,
): List<RepaymentMatch> = matches.filterIndexed { index, match ->
    index < limit || match.transaction.id == linkedTransactionId
}

internal const val MATCHES_AT_FIRST = 5
private const val MATCHES_PER_STEP = 20

@Preview(name = "Record repayment", showBackground = true, heightDp = 900)
@Composable
private fun CreditEntryPreview() {
    MezgebTheme {
        CreditEntryScreen(
            state = CreditEntryUiState(
                isLoading = false,
                isRepayment = true,
                amountMinor = 45_000,
                occurredAt = 1_782_983_640_000L,
                customer = et.alpha.mezgeb.domain.model.Customer(
                    id = "1",
                    name = "Abebe Bekele",
                    phone = "+251911000001",
                    note = null,
                    createdAt = 0L,
                ),
            ),
            onEvent = {},
            onBack = {},
        )
    }
}
