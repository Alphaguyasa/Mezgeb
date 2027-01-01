package et.alpha.mezgeb.ui

import androidx.annotation.StringRes
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.junit4.createComposeRule
import et.alpha.mezgeb.R
import et.alpha.mezgeb.data.local.transaction
import et.alpha.mezgeb.data.mapper.toDomain
import et.alpha.mezgeb.domain.credit.CustomerCredit
import et.alpha.mezgeb.domain.credit.RepaymentMatch
import et.alpha.mezgeb.domain.model.CreditEntry
import et.alpha.mezgeb.domain.model.CreditKind
import et.alpha.mezgeb.domain.model.CreditStatementLine
import et.alpha.mezgeb.domain.model.Customer
import et.alpha.mezgeb.ui.customers.CreditEntryScreen
import et.alpha.mezgeb.ui.customers.CreditEntryUiState
import et.alpha.mezgeb.ui.customers.CustomerDetailScreen
import et.alpha.mezgeb.ui.customers.CustomerDetailUiState
import et.alpha.mezgeb.ui.customers.CustomersScreen
import et.alpha.mezgeb.ui.customers.CustomersUiState
import et.alpha.mezgeb.ui.customers.visibleMatches
import et.alpha.mezgeb.util.MoneyFormatter
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The customer list and one customer's credit statement. The rules are in
 * [AccessibilityChecks].
 *
 * The add-customer dialog is in [TextFieldDialogAccessibilityTest]. Open on the first
 * composition, it kept Compose under Robolectric from ever going idle, so it needs the
 * dialog-only reading that test uses (ROADMAP R18).
 *
 * Both screens show balances that can go below zero (the shop holding a customer's
 * money), which is where a minus sign reaches TalkBack if nothing stops it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h1600dp")
class CustomersAccessibilityTest {

    @get:Rule
    val compose = createComposeRule()

    private val checks = AccessibilityChecks(compose)
    private val context = checks.context

    @Test
    fun `the customer list names and sizes every control`() {
        showCustomers()

        checks.assertControlsAreNamedAndLargeEnough()
        checks.assertSpoken(context.getString(R.string.customers_add))
        checks.assertSpoken(context.getString(R.string.ledger_search_clear))
    }

    @Test
    fun `a customer the shop owes is not read as minus`() {
        showCustomers()

        checks.assertNoSignedAmountIsSpoken()
        checks.assertSpoken(amount(SHOP_OWES_MINOR))
        checks.assertSpoken(amount(OWES_MINOR))
    }

    @Test
    fun `the statement names and sizes every control`() {
        showStatement()

        checks.assertControlsAreNamedAndLargeEnough()
        checks.assertSpoken(context.getString(R.string.credit_edit_customer))
        checks.assertSpoken(context.getString(R.string.cd_navigate_back))
        // A button is read by its text, not a content description, so this looks among
        // the controls rather than using assertSpoken.
        checks.assertControlNamed(
            compose.onAllNodes(hasClickAction()).fetchSemanticsNodes(),
            context.getString(R.string.credit_share_statement),
        )
    }

    @Test
    fun `an empty statement has nothing to share`() {
        checks.show {
            CustomerDetailScreen(
                state = CustomerDetailUiState(
                    isLoading = false,
                    credit = credit("1", "ABEBE", 0, days = null, overdue = false),
                    statement = emptyList(),
                ),
                onEvent = {},
                onBack = {},
                onAddCredit = {},
                onRecordRepayment = {},
                onSendReminder = {},
            )
        }

        checks.assertControlsAreNamedAndLargeEnough()
        compose.onAllNodesWithText(context.getString(R.string.credit_share_statement))
            .assertCountEquals(0)
    }

    @Test
    fun `the statement reads amounts and balances as words`() {
        showStatement()

        checks.assertNoSignedAmountIsSpoken()
        // Each line's amount, without the sign its kind already explains.
        checks.assertSpoken(amount(50_000))
        checks.assertSpoken(amount(2_000))
        // The balance after each line, owed either way or settled.
        checks.assertSpoken(balance(R.string.credit_statement_balance_owes_content_description, 50_000))
        checks.assertSpoken(
            balance(R.string.credit_statement_balance_shop_owes_content_description, 2_000),
        )
        checks.assertSpoken(
            context.getString(R.string.credit_statement_balance_settled_content_description),
        )
    }

    @Test
    fun `every statement line says that a tap corrects or removes it`() {
        showStatement()

        // TalkBack reads "double tap to correct or remove": a statement line does not
        // look like something that can be changed, so it has to say so (ROADMAP R42).
        val label = context.getString(R.string.credit_entry_open_label)
        val lines = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
            .filter { it.config.getOrNull(SemanticsActions.OnClick)?.label == label }
        assertEquals(4, lines.size)
    }

    @Test
    fun `the correction screen names and sizes every control, remove included`() {
        checks.show {
            CreditEntryScreen(
                state = CreditEntryUiState(
                    isLoading = false,
                    customer = Customer("1", "ABEBE", null, null, 0L),
                    isEditing = true,
                    amountMinor = 50_000,
                    occurredAt = 1_782_900_000_000L,
                    note = "NOTE_01",
                ),
                onEvent = {},
                onBack = {},
            )
        }

        checks.assertControlsAreNamedAndLargeEnough()
        checks.assertSpoken(context.getString(R.string.credit_entry_delete))
    }

    @Test
    fun `a repayment shows a few payments first, and the rest when asked`() {
        val more = context.getString(R.string.credit_match_more)
        checks.show {
            CreditEntryScreen(
                state = CreditEntryUiState(
                    isLoading = false,
                    customer = Customer("1", "ABEBE", null, null, 0L),
                    isRepayment = true,
                    amountMinor = 50_000,
                    occurredAt = 1_782_900_000_000L,
                    matches = List(12) { match("t$it") },
                ),
                onEvent = {},
                onBack = {},
            )
        }

        checks.assertControlsAreNamedAndLargeEnough()
        val payment = MoneyFormatter.format(PAYMENT_MINOR)
        compose.onAllNodesWithText(payment, substring = true).assertCountEquals(5)
        compose.onNodeWithText(more).performSemanticsAction(SemanticsActions.OnClick)
        compose.onAllNodesWithText(payment, substring = true).assertCountEquals(12)
        compose.onAllNodesWithText(more).assertCountEquals(0)
    }

    @Test
    fun `a picked payment stays in sight wherever it ranks`() {
        val matches = List(12) { match("t$it") }

        assertEquals(
            listOf("t0", "t1", "t9"),
            visibleMatches(matches, linkedTransactionId = "t9", limit = 2)
                .map { it.transaction.id },
        )
        assertEquals(2, visibleMatches(matches, linkedTransactionId = "t1", limit = 2).size)
        assertEquals(12, visibleMatches(matches, linkedTransactionId = null, limit = 25).size)
    }

    private fun match(id: String) = RepaymentMatch(
        transaction = transaction(id, amountMinor = PAYMENT_MINOR).toDomain(),
        matchesAmount = false,
        matchesPhone = false,
    )

    private fun showCustomers() {
        checks.show {
            CustomersScreen(
                state = CustomersUiState(
                    isLoading = false,
                    customers = listOf(
                        credit("1", "ABEBE", OWES_MINOR, days = 41, overdue = true),
                        credit("2", "CHALTU", 12_500, days = 6, overdue = false),
                        credit("3", "KEBEDE", -SHOP_OWES_MINOR, days = null, overdue = false),
                    ),
                    totalOutstandingMinor = OWES_MINOR + 12_500,
                    customersInDebt = 2,
                    searchQuery = "e",
                ),
                onEvent = {},
                onOpenCustomer = {},
            )
        }
    }

    private fun showStatement() {
        checks.show {
            CustomerDetailScreen(
                state = CustomerDetailUiState(
                    isLoading = false,
                    credit = credit("1", "ABEBE", OWES_MINOR, days = 41, overdue = true),
                    statement = listOf(
                        line("e1", CreditKind.CREDIT_GIVEN, 50_000, running = 50_000),
                        // Linked to a captured payment, so the line has an unlink button.
                        line("e2", CreditKind.REPAYMENT, 50_000, running = 0, linkedTo = "t1"),
                        line("e3", CreditKind.REPAYMENT, 2_000, running = -2_000),
                        line("e4", CreditKind.CREDIT_GIVEN, 47_000, running = OWES_MINOR),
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

    private fun amount(amountMinor: Long): String = context.getString(
        R.string.amount_content_description,
        MoneyFormatter.formatUnsigned(amountMinor),
        MoneyFormatter.DEFAULT_CURRENCY,
    )

    private fun balance(@StringRes resId: Int, amountMinor: Long): String = context.getString(
        resId,
        MoneyFormatter.formatUnsigned(amountMinor),
        MoneyFormatter.DEFAULT_CURRENCY,
    )

    private fun credit(
        id: String,
        name: String,
        balanceMinor: Long,
        days: Int?,
        overdue: Boolean,
    ) = CustomerCredit(
        // A phone, so the statement shows its reminder button too. Not a real number.
        customer = Customer(id, name, phone = "0900000000", note = null, createdAt = 0L),
        balanceMinor = balanceMinor,
        oldestUnpaidAt = null,
        daysOutstanding = days,
        isOverdue = overdue,
    )

    private fun line(
        id: String,
        kind: CreditKind,
        amountMinor: Long,
        running: Long,
        linkedTo: String? = null,
    ) = CreditStatementLine(
        entry = CreditEntry(
            id = id,
            customerId = "1",
            kind = kind,
            amountMinor = amountMinor,
            occurredAt = 1_782_900_000_000L,
            note = null,
            linkedTransactionId = linkedTo,
        ),
        runningBalanceMinor = running,
    )

    private companion object {
        const val OWES_MINOR = 45_000L
        const val SHOP_OWES_MINOR = 2_000L
        const val PAYMENT_MINOR = 12_345L
    }
}
