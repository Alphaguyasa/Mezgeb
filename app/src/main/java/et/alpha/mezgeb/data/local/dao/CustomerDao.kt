package et.alpha.mezgeb.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import et.alpha.mezgeb.data.local.entity.CustomerEntity
import kotlinx.coroutines.flow.Flow

/**
 * A customer plus their outstanding balance, computed in SQL.
 *
 * [oldestUnpaidAt] is the timestamp of the earliest credit not yet paid back, used to
 * age the debt on the customers screen. Repayments settle the oldest credit first, as
 * in a paper credit book: someone who paid off January and took bread yesterday owes
 * since yesterday, not since January. It is null when nothing given is unpaid.
 */
data class CustomerWithBalance(
    val id: String,
    val name: String,
    val phone: String?,
    val note: String?,
    val createdAt: Long,
    val isArchived: Boolean,
    val balanceMinor: Long,
    val oldestUnpaidAt: Long?,
)

@Dao
interface CustomerDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(customer: CustomerEntity)

    @Update
    suspend fun update(customer: CustomerEntity)

    @Query("DELETE FROM customers WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM customers WHERE id = :id")
    suspend fun getById(id: String): CustomerEntity?

    @Query("SELECT * FROM customers ORDER BY name ASC")
    fun observeAll(): Flow<List<CustomerEntity>>

    @Query("SELECT * FROM customers ORDER BY name ASC")
    suspend fun getAll(): List<CustomerEntity>

    /**
     * Balance per customer, summed in SQL rather than in Kotlin so the customers
     * screen never has to load every credit entry to render a list.
     *
     * Sign convention follows the entity contract: `amountMinor` is always positive
     * and `kind` carries the sign. CREDIT_GIVEN and ADJUSTMENT increase what the
     * customer owes; REPAYMENT decreases it. A negative result is legal and means the
     * shop owes the customer.
     */
    @Query(
        """
        SELECT c.id AS id,
               c.name AS name,
               c.phone AS phone,
               c.note AS note,
               c.createdAt AS createdAt,
               c.isArchived AS isArchived,
               COALESCE(SUM(
                   CASE e.kind
                       WHEN 'REPAYMENT' THEN -e.amountMinor
                       ELSE e.amountMinor
                   END
               ), 0) AS balanceMinor,
               (
                   SELECT MIN(g.occurredAt) FROM credit_entries g
                   WHERE g.customerId = c.id AND g.kind = 'CREDIT_GIVEN'
                     AND (
                           SELECT SUM(o.amountMinor) FROM credit_entries o
                           WHERE o.customerId = c.id AND o.kind != 'REPAYMENT'
                             AND o.occurredAt <= g.occurredAt
                         ) > (
                           SELECT COALESCE(SUM(r.amountMinor), 0) FROM credit_entries r
                           WHERE r.customerId = c.id AND r.kind = 'REPAYMENT'
                         )
               ) AS oldestUnpaidAt
        FROM customers c
        LEFT JOIN credit_entries e ON e.customerId = c.id
        WHERE c.isArchived = 0
        GROUP BY c.id
        ORDER BY balanceMinor DESC, c.name ASC
        """,
    )
    fun observeAllWithBalance(): Flow<List<CustomerWithBalance>>

    @Query(
        """
        SELECT c.id AS id,
               c.name AS name,
               c.phone AS phone,
               c.note AS note,
               c.createdAt AS createdAt,
               c.isArchived AS isArchived,
               COALESCE(SUM(
                   CASE e.kind
                       WHEN 'REPAYMENT' THEN -e.amountMinor
                       ELSE e.amountMinor
                   END
               ), 0) AS balanceMinor,
               (
                   SELECT MIN(g.occurredAt) FROM credit_entries g
                   WHERE g.customerId = c.id AND g.kind = 'CREDIT_GIVEN'
                     AND (
                           SELECT SUM(o.amountMinor) FROM credit_entries o
                           WHERE o.customerId = c.id AND o.kind != 'REPAYMENT'
                             AND o.occurredAt <= g.occurredAt
                         ) > (
                           SELECT COALESCE(SUM(r.amountMinor), 0) FROM credit_entries r
                           WHERE r.customerId = c.id AND r.kind = 'REPAYMENT'
                         )
               ) AS oldestUnpaidAt
        FROM customers c
        LEFT JOIN credit_entries e ON e.customerId = c.id
        WHERE c.id = :customerId
        GROUP BY c.id
        """,
    )
    fun observeWithBalance(customerId: String): Flow<CustomerWithBalance?>

    /**
     * Customers whose name or phone contains [query], as a literal substring (the same
     * `instr` match as the ledger search, so `%` and `_` are not wildcards). An empty
     * [query] lists everyone.
     */
    @Query(
        """
        SELECT c.id AS id,
               c.name AS name,
               c.phone AS phone,
               c.note AS note,
               c.createdAt AS createdAt,
               c.isArchived AS isArchived,
               COALESCE(SUM(
                   CASE e.kind
                       WHEN 'REPAYMENT' THEN -e.amountMinor
                       ELSE e.amountMinor
                   END
               ), 0) AS balanceMinor,
               (
                   SELECT MIN(g.occurredAt) FROM credit_entries g
                   WHERE g.customerId = c.id AND g.kind = 'CREDIT_GIVEN'
                     AND (
                           SELECT SUM(o.amountMinor) FROM credit_entries o
                           WHERE o.customerId = c.id AND o.kind != 'REPAYMENT'
                             AND o.occurredAt <= g.occurredAt
                         ) > (
                           SELECT COALESCE(SUM(r.amountMinor), 0) FROM credit_entries r
                           WHERE r.customerId = c.id AND r.kind = 'REPAYMENT'
                         )
               ) AS oldestUnpaidAt
        FROM customers c
        LEFT JOIN credit_entries e ON e.customerId = c.id
        WHERE c.isArchived = 0
          AND (instr(lower(c.name), lower(:query)) > 0 OR instr(lower(c.phone), lower(:query)) > 0)
        GROUP BY c.id
        ORDER BY balanceMinor DESC, c.name ASC
        """,
    )
    fun searchWithBalance(query: String): Flow<List<CustomerWithBalance>>

    /**
     * Total outstanding across the customers still on the books.
     *
     * Only positive balances are summed. A customer the shop happens to owe money to
     * is a real thing, but netting them off against what everyone else owes would
     * understate the debt the shop is actually carrying — the number this header
     * exists to state.
     */
    @Query(
        """
        SELECT COALESCE(SUM(balanceMinor), 0) FROM (
            SELECT COALESCE(SUM(
                       CASE e.kind
                           WHEN 'REPAYMENT' THEN -e.amountMinor
                           ELSE e.amountMinor
                       END
                   ), 0) AS balanceMinor
            FROM customers c
            LEFT JOIN credit_entries e ON e.customerId = c.id
            WHERE c.isArchived = 0
            GROUP BY c.id
        )
        WHERE balanceMinor > 0
        """,
    )
    fun observeTotalOutstandingMinor(): Flow<Long>

    /** How many customers currently owe the shop anything at all. */
    @Query(
        """
        SELECT COUNT(*) FROM (
            SELECT COALESCE(SUM(
                       CASE e.kind
                           WHEN 'REPAYMENT' THEN -e.amountMinor
                           ELSE e.amountMinor
                       END
                   ), 0) AS balanceMinor
            FROM customers c
            LEFT JOIN credit_entries e ON e.customerId = c.id
            WHERE c.isArchived = 0
            GROUP BY c.id
        )
        WHERE balanceMinor > 0
        """,
    )
    fun observeCustomersInDebtCount(): Flow<Int>

    @Query("UPDATE customers SET isArchived = :isArchived WHERE id = :id")
    suspend fun setArchived(id: String, isArchived: Boolean)

    @Query("DELETE FROM customers")
    suspend fun deleteAll()
}
