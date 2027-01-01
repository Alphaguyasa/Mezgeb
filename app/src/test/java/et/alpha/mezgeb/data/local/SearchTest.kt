package et.alpha.mezgeb.data.local

import et.alpha.mezgeb.data.repo.CustomerRepository
import et.alpha.mezgeb.data.repo.TransactionFilter
import et.alpha.mezgeb.data.repo.TransactionRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneOffset

/** The ledger and customer search as a shop types it, through the repositories. */
class SearchTest : DatabaseTest() {

    private val transactions get() = TransactionRepository(db.transactionDao(), db.rawMessageDao())
    private val customers get() = CustomerRepository(db.customerDao(), db.creditEntryDao())

    @Test
    fun `a payment is found by the phone number as people write it`() = runTest {
        db.transactionDao().insertAll(
            listOf(
                transaction("t1", counterpartyName = "Abebe", counterpartyPhone = "+251911234567", amountMinor = 700),
                transaction("t2", counterpartyName = "Chaltu", counterpartyPhone = "+251922000000", amountMinor = 300),
                transaction("t3", counterpartyName = null, counterpartyPhone = null),
            ),
        )

        for (typed in listOf("0911234567", "0911 23 45 67 ", "+251 911", "abebe ")) {
            val filter = TransactionFilter(query = typed)
            assertEquals(typed, listOf("t1"), transactions.listTransactions(filter).map { it.id })
            // The day's subtotal is for the same rows as the list under it.
            val days = transactions.observeDailyTotals(filter, ZoneOffset.UTC).first()
            assertEquals(typed, listOf(700L), days.map { it.inMinor })
        }
    }

    @Test
    fun `customers are found by name or phone, and a blank search lists everyone`() = runTest {
        db.customerDao().insert(customer("c1", name = "ዓለሙ", phone = "+251911234567"))
        db.customerDao().insert(customer("c2", name = "Chaltu", phone = null))

        suspend fun found(typed: String) = customers.searchCustomers(typed).first().map { it.customer.id }

        assertEquals(listOf("c1"), found("አለሙ"))
        assertEquals(listOf("c1"), found("0911"))
        assertEquals(listOf("c2"), found("chaltu "))
        assertEquals(setOf("c1", "c2"), found("").toSet())
    }
}
