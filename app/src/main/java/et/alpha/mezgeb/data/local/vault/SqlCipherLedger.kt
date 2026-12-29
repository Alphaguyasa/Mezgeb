package et.alpha.mezgeb.data.local.vault

import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import androidx.sqlite.db.SupportSQLiteDatabase
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File

/** [LedgerCipher] on SQLCipher: AES-256 per page, with a check value on each. */
internal class SqlCipherLedger : LedgerCipher {

    override fun load() = System.loadLibrary("sqlcipher")

    override fun export(plain: File, sealed: File, key: LedgerSecret): LedgerContents =
        open(plain, password = "").use { db ->
            val contents = contentsOf(db)
            db.rawExecSQL("ATTACH DATABASE ${sealed.path.quoted()} AS vault KEY ${key.asPassword().quoted()}")
            db.rawExecSQL("SELECT sqlcipher_export('vault')")
            // Not part of the export, and without it Room would take the copy for a
            // database that was never created.
            db.rawExecSQL("PRAGMA vault.user_version = ${contents.version}")
            db.rawExecSQL("DETACH DATABASE vault")
            contents
        }

    override fun verify(sealed: File, key: LedgerSecret): LedgerContents =
        open(sealed, key.asPassword()).use { db ->
            // One row per damaged page, so no rows is the good answer.
            check(strings(db, "PRAGMA cipher_integrity_check").isEmpty()) { "a page fails its check value" }
            check(strings(db, "PRAGMA integrity_check") == listOf("ok")) { "the copy is damaged" }
            contentsOf(db)
        }

    override fun opens(sealed: File, key: LedgerSecret): Boolean = try {
        open(sealed, key.asPassword()).use { strings(it, "SELECT COUNT(*) FROM sqlite_master") }
        true
    } catch (e: SQLiteException) {
        if (!e.saysUnreadable()) throw e
        false
    }

    private fun contentsOf(db: SQLiteDatabase): LedgerContents {
        // Android adds `android_metadata` by itself when it opens a file.
        val ours = "name NOT LIKE 'sqlite~_%' ESCAPE '~' AND name <> 'android_metadata'"
        val tables = strings(db, "SELECT name FROM sqlite_master WHERE type = 'table' AND $ours ORDER BY name")
        return LedgerContents(
            version = db.version,
            rows = tables.associateWith { strings(db, "SELECT COUNT(*) FROM \"$it\"").single().toLong() },
            schema = strings(db, "SELECT type || ' ' || name FROM sqlite_master WHERE $ours ORDER BY type, name"),
        )
    }

    private fun strings(db: SupportSQLiteDatabase, sql: String): List<String> =
        db.query(sql).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0).orEmpty()) }
        }

    /** Callers have checked that [file] exists or is about to be written by an export. */
    private fun open(file: File, password: String): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(file.path, password, null, LeaveTheFileAlone, null)

    private fun String.quoted(): String = "'" + replace("'", "''") + "'"

    private fun Throwable.saysUnreadable(): Boolean = generateSequence(this) { it.cause }.any {
        it is SQLiteDatabaseCorruptException || it.message.orEmpty().contains("not a database")
    }

    /**
     * Android's usual answer to a file it cannot read is to delete it. A wrong key looks
     * exactly like that, so here nothing is ever deleted and the caller is told instead.
     */
    private object LeaveTheFileAlone : DatabaseErrorHandler {
        override fun onCorruption(dbObj: SQLiteDatabase, exception: SQLiteException) = Unit
    }
}
