package et.alpha.mezgeb.ui.customers

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Create
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import et.alpha.mezgeb.R
import et.alpha.mezgeb.designsystem.MezgebTheme
import et.alpha.mezgeb.designsystem.component.BackButton
import et.alpha.mezgeb.designsystem.component.EmptyState
import et.alpha.mezgeb.designsystem.component.MezgebScaffold
import et.alpha.mezgeb.domain.credit.CustomerCredit
import et.alpha.mezgeb.domain.credit.ReminderMessage
import et.alpha.mezgeb.domain.credit.StatementText
import et.alpha.mezgeb.domain.model.CreditEntry
import et.alpha.mezgeb.domain.model.CreditKind
import et.alpha.mezgeb.domain.model.CreditStatementLine
import et.alpha.mezgeb.domain.model.Customer
import et.alpha.mezgeb.ui.common.rememberDayLabel
import et.alpha.mezgeb.util.MezgebDates
import et.alpha.mezgeb.util.MoneyFormatter
import java.time.ZoneId

@Composable
fun CustomerDetailRoute(
    onBack: () -> Unit,
    onAddCredit: (String) -> Unit,
    onRecordRepayment: (String) -> Unit,
    onOpenEntry: (customerId: String, entryId: String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CustomerDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val defaultTemplate = stringResource(R.string.credit_reminder_default_template)
    val statementLabels = shareLabels()
    val shareChooserTitle = stringResource(R.string.credit_share_statement)
    val shareReminderTitle = stringResource(R.string.credit_share_reminder)
    val broughtForwardLabel = stringResource(R.string.credit_share_brought_forward)
    val locale = LocalConfiguration.current.locales[0]

    // Archiving takes the customer off this list; there is nothing left to look at.
    LaunchedEffect(state.isArchived) {
        if (state.isArchived) onBack()
    }

    CustomerDetailScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onBack = onBack,
        onAddCredit = { state.credit?.let { onAddCredit(it.customer.id) } },
        onRecordRepayment = { state.credit?.let { onRecordRepayment(it.customer.id) } },
        onOpenEntry = { entryId -> state.credit?.let { onOpenEntry(it.customer.id, entryId) } },
        onSendReminder = {
            val phone = viewModel.customerPhone()
            val message = viewModel.reminderMessage(defaultTemplate)
            if (phone != null && message != null) {
                context.startSafely(ReminderMessage.intent(phone, message))
            }
        },
        onShareReminder = {
            viewModel.reminderMessage(defaultTemplate)?.let { message ->
                context.startSafely(ReminderMessage.shareIntent(message, shareReminderTitle))
            }
        },
        onShareStatement = {
            val zone = ZoneId.systemDefault()
            val text = viewModel.statementText(statementLabels) { at ->
                MezgebDates.formatFullDate(at, zone, locale)
            }
            if (text != null) {
                context.startSafely(StatementText.intent(text, shareChooserTitle))
            }
        },
        onShareMonthStatement = {
            val zone = ZoneId.systemDefault()
            val text = viewModel.monthStatementText(statementLabels, broughtForwardLabel, zone) { at ->
                MezgebDates.formatFullDate(at, zone, locale)
            }
            if (text != null) {
                context.startSafely(StatementText.intent(text, shareChooserTitle))
            }
        },
        modifier = modifier,
    )
}

/** The statement's words in the current language, for [StatementText]. */
@Composable
private fun shareLabels() = StatementText.Labels(
    title = stringResource(R.string.credit_share_title),
    kindGiven = stringResource(R.string.credit_kind_given),
    kindRepayment = stringResource(R.string.credit_kind_repayment),
    kindAdjustment = stringResource(R.string.credit_kind_adjustment),
    line = stringResource(R.string.credit_share_line),
    balanceOwed = stringResource(R.string.credit_share_balance_owed),
    balanceShopOwes = stringResource(R.string.credit_share_balance_shop_owes),
    balanceSettled = stringResource(R.string.credit_share_balance_settled),
    empty = stringResource(R.string.credit_statement_empty_title),
)

@Composable
fun CustomerDetailScreen(
    state: CustomerDetailUiState,
    onEvent: (CustomerDetailEvent) -> Unit,
    onBack: () -> Unit,
    onAddCredit: () -> Unit,
    onRecordRepayment: () -> Unit,
    onSendReminder: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenEntry: (entryId: String) -> Unit = {},
    onShareStatement: () -> Unit = {},
    onShareReminder: () -> Unit = {},
    onShareMonthStatement: () -> Unit = {},
) {
    val spacing = MezgebTheme.spacing
    val credit = state.credit
    val snackbarHostState = remember { SnackbarHostState() }
    val saveFailedText = stringResource(R.string.customers_save_failed)

    // With the editor open the dialog says it itself: a snackbar would sit behind it.
    LaunchedEffect(state.saveFailed, state.editor == null) {
        if (state.saveFailed && state.editor == null) {
            snackbarHostState.showSnackbar(saveFailedText)
            onEvent(CustomerDetailEvent.ErrorShown)
        }
    }

    MezgebScaffold(
        title = credit?.customer?.name ?: stringResource(R.string.destination_customers),
        modifier = modifier,
        snackbarHostState = snackbarHostState,
        navigationIcon = { BackButton(onBack) },
        actions = {
            if (credit != null && state.editor == null) {
                IconButton(onClick = { onEvent(CustomerDetailEvent.StartEdit) }) {
                    Icon(
                        imageVector = Icons.Filled.Create,
                        contentDescription = stringResource(R.string.credit_edit_customer),
                    )
                }
            }
        },
    ) { inner ->
        if (credit == null) {
            if (!state.isLoading) {
                Text(
                    text = stringResource(R.string.credit_customer_not_found),
                    modifier = Modifier.padding(inner).padding(spacing.screenGutter),
                )
            }
            return@MezgebScaffold
        }

        LazyColumn(
            Modifier
                .padding(inner)
                .fillMaxSize(),
        ) {
            item("balance") {
                BalanceHeadline(
                    credit = credit,
                    modifier = Modifier.padding(spacing.screenGutter),
                )
            }

            item("actions") {
                // One above the other, each the full width. Side by side, each had half
                // the line, and at the largest font "Record payment" broke inside the
                // word (ROADMAP R25).
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = spacing.screenGutter),
                    verticalArrangement = Arrangement.spacedBy(spacing.sm),
                ) {
                    Button(
                        onClick = onAddCredit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = spacing.touchTarget),
                    ) {
                        Text(stringResource(R.string.credit_add_sale))
                    }
                    OutlinedButton(
                        onClick = onRecordRepayment,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = spacing.touchTarget),
                    ) {
                        Text(stringResource(R.string.credit_record_repayment))
                    }
                }
            }

            if (state.canRemind) {
                item("remind") {
                    OutlinedButton(
                        onClick = onSendReminder,
                        modifier = Modifier
                            .padding(
                                horizontal = spacing.screenGutter,
                                vertical = spacing.sm,
                            )
                            .heightIn(min = spacing.touchTarget),
                    ) {
                        Text(stringResource(R.string.credit_send_reminder))
                    }
                }
            }

            if (state.canShareReminder) {
                item("share_reminder") {
                    OutlinedButton(
                        onClick = onShareReminder,
                        modifier = Modifier
                            .padding(
                                horizontal = spacing.screenGutter,
                                vertical = spacing.sm,
                            )
                            .heightIn(min = spacing.touchTarget),
                    ) {
                        Text(stringResource(R.string.credit_share_reminder))
                    }
                }
            }

            // For a disputed balance: the dated lines, not just the total (ROADMAP R44).
            if (state.canShareStatement) {
                item("share") {
                    OutlinedButton(
                        onClick = onShareStatement,
                        modifier = Modifier
                            .padding(
                                horizontal = spacing.screenGutter,
                                vertical = spacing.sm,
                            )
                            .heightIn(min = spacing.touchTarget),
                    ) {
                        Text(stringResource(R.string.credit_share_statement))
                    }
                }
                // A year of entries is more than a customer will read; this month is
                // usually what is being asked about.
                item("share_month") {
                    OutlinedButton(
                        onClick = onShareMonthStatement,
                        modifier = Modifier
                            .padding(
                                horizontal = spacing.screenGutter,
                                vertical = spacing.sm,
                            )
                            .heightIn(min = spacing.touchTarget),
                    ) {
                        Text(stringResource(R.string.credit_share_statement_month))
                    }
                }
            }

            if (state.isEmpty) {
                item("empty") {
                    EmptyState(
                        title = stringResource(R.string.credit_statement_empty_title),
                        body = stringResource(R.string.credit_statement_empty_body),
                    )
                }
            } else {
                item("statement_heading") {
                    Text(
                        text = stringResource(R.string.credit_statement_heading),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(
                            start = spacing.screenGutter,
                            end = spacing.screenGutter,
                            top = spacing.lg,
                            bottom = spacing.sm,
                        ),
                    )
                }
                items(state.statement, key = { it.entry.id }) { line ->
                    StatementRow(
                        line = line,
                        onOpen = onOpenEntry,
                        onUnlink = { onEvent(CustomerDetailEvent.UnlinkEntry(it)) },
                    )
                    HorizontalDivider()
                }
            }

            item("archive") {
                TextButton(
                    onClick = { onEvent(CustomerDetailEvent.RequestArchive) },
                    modifier = Modifier
                        .padding(spacing.screenGutter)
                        .heightIn(min = spacing.touchTarget),
                ) {
                    Text(stringResource(R.string.credit_archive))
                }
            }
        }
    }

    if (state.isConfirmingArchive) {
        AlertDialog(
            onDismissRequest = { onEvent(CustomerDetailEvent.DismissArchive) },
            title = { Text(stringResource(R.string.credit_archive_title)) },
            text = { Text(stringResource(R.string.credit_archive_body)) },
            confirmButton = {
                TextButton(onClick = { onEvent(CustomerDetailEvent.ConfirmArchive) }) {
                    Text(stringResource(R.string.credit_archive))
                }
            },
            dismissButton = {
                TextButton(onClick = { onEvent(CustomerDetailEvent.DismissArchive) }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    state.editor?.let { editor ->
        AlertDialog(
            onDismissRequest = { onEvent(CustomerDetailEvent.CancelEdit) },
            title = { Text(stringResource(R.string.credit_edit_customer)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(MezgebTheme.spacing.sm)) {
                    OutlinedTextField(
                        value = editor.name,
                        onValueChange = {
                            onEvent(CustomerDetailEvent.EditorChanged(editor.copy(name = it)))
                        },
                        label = { Text(stringResource(R.string.customers_name)) },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = editor.phone,
                        onValueChange = {
                            onEvent(CustomerDetailEvent.EditorChanged(editor.copy(phone = it)))
                        },
                        label = { Text(stringResource(R.string.customers_phone)) },
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = KeyboardType.Phone,
                        ),
                        singleLine = true,
                    )
                    if (state.saveFailed) {
                        Text(
                            text = saveFailedText,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { onEvent(CustomerDetailEvent.SaveEdit) },
                    enabled = editor.name.isNotBlank(),
                ) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { onEvent(CustomerDetailEvent.CancelEdit) }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun BalanceHeadline(credit: CustomerCredit, modifier: Modifier = Modifier) {
    val spacing = MezgebTheme.spacing
    Card(modifier = modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(spacing.lg),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            Text(
                text = stringResource(
                    if (credit.shopOwesCustomer) {
                        R.string.credit_balance_shop_owes
                    } else {
                        R.string.credit_balance_owes
                    },
                ),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = MoneyFormatter.format(
                    if (credit.shopOwesCustomer) -credit.balanceMinor else credit.balanceMinor,
                ),
                style = MaterialTheme.typography.displaySmall,
                color = if (credit.isOverdue) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            credit.daysOutstanding?.let { days ->
                Text(
                    text = pluralStringResource(R.plurals.customers_days_outstanding, days, days),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (credit.isOverdue) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
    }
}

/**
 * One line of the statement: what happened, and the balance after it.
 *
 * Tapping it opens the line for correction or removal (ROADMAP R42). The click label
 * tells TalkBack what a double tap does, because a statement line does not look like
 * something that can be changed.
 */
@Composable
private fun StatementRow(
    line: CreditStatementLine,
    onOpen: (String) -> Unit,
    onUnlink: (String) -> Unit,
) {
    val spacing = MezgebTheme.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.credit_entry_open_label)) {
                onOpen(line.entry.id)
            }
            .heightIn(min = spacing.touchTarget)
            .padding(horizontal = spacing.screenGutter, vertical = spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(
                    when (line.entry.kind) {
                        CreditKind.CREDIT_GIVEN -> R.string.credit_kind_given
                        CreditKind.REPAYMENT -> R.string.credit_kind_repayment
                        CreditKind.ADJUSTMENT -> R.string.credit_kind_adjustment
                    },
                ),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = rememberDayLabel(line.entry.occurredAt),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            line.entry.note?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (line.entry.linkedTransactionId != null) {
                TextButton(onClick = { onUnlink(line.entry.id) }) {
                    Text(stringResource(R.string.credit_linked_unlink))
                }
            }
        }

        // The signs are for the eye. TalkBack would read "+500.00" as a symbol and a
        // number, so it hears the amount alone (the kind on the left says which way
        // it moved) and the balance as a sentence.
        val unsignedAmount = MoneyFormatter.formatUnsigned(line.entry.amountMinor)
        val spokenAmount = stringResource(
            R.string.amount_content_description,
            unsignedAmount,
            MoneyFormatter.DEFAULT_CURRENCY,
        )
        val balance = line.runningBalanceMinor
        val spokenBalance = when {
            balance > 0 -> stringResource(
                R.string.credit_statement_balance_owes_content_description,
                MoneyFormatter.formatUnsigned(balance),
                MoneyFormatter.DEFAULT_CURRENCY,
            )
            balance < 0 -> stringResource(
                R.string.credit_statement_balance_shop_owes_content_description,
                MoneyFormatter.formatUnsigned(balance),
                MoneyFormatter.DEFAULT_CURRENCY,
            )
            else -> stringResource(R.string.credit_statement_balance_settled_content_description)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = when (line.entry.kind) {
                    CreditKind.REPAYMENT -> "−$unsignedAmount"
                    else -> "+$unsignedAmount"
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.clearAndSetSemantics { contentDescription = spokenAmount },
            )
            Text(
                text = MoneyFormatter.format(balance),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clearAndSetSemantics { contentDescription = spokenBalance },
            )
        }
    }
}

private fun Context.startSafely(intent: Intent) {
    runCatching { startActivity(intent) }
}

@Preview(name = "Customer detail", showBackground = true, heightDp = 800)
@Composable
private fun CustomerDetailPreview() {
    MezgebTheme {
        CustomerDetailScreen(
            state = CustomerDetailUiState(
                isLoading = false,
                credit = CustomerCredit(
                    customer = Customer("1", "Abebe Bekele", "+251911000001", null, 0L),
                    balanceMinor = 45_000,
                    oldestUnpaidAt = 1_782_900_000_000L,
                    daysOutstanding = 41,
                    isOverdue = true,
                ),
                statement = listOf(
                    statementLine("e1", CreditKind.CREDIT_GIVEN, 50_000, 50_000),
                    statementLine("e2", CreditKind.REPAYMENT, 5_000, 45_000),
                ),
            ),
            onEvent = {},
            onBack = {},
            onAddCredit = {},
            onRecordRepayment = {},
            onSendReminder = {},
        )
    }
}

private fun statementLine(
    id: String,
    kind: CreditKind,
    amountMinor: Long,
    runningMinor: Long,
) = CreditStatementLine(
    entry = CreditEntry(
        id = id,
        customerId = "1",
        kind = kind,
        amountMinor = amountMinor,
        occurredAt = 1_782_900_000_000L,
        note = null,
        linkedTransactionId = null,
    ),
    runningBalanceMinor = runningMinor,
)
