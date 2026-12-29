package et.alpha.mezgeb.data.local.vault

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import et.alpha.mezgeb.data.local.MezgebDatabase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * How Room opens the ledger: encrypted, after moving an older plain one across.
 *
 * Room keeps calling the ledger [MezgebDatabase.NAME]. Which file that means is settled
 * here, on the first real read or write and not when the database object is built: that
 * happens on the main thread at start, and copying a ledger does not belong there.
 *
 * Every other name, which today is the demo's example shop, is opened as it always was.
 */
@Singleton
class LedgerVault internal constructor(
    private val context: Context,
    private val plainName: String,
    sealedName: String,
    keyFile: File,
    wrapper: KeyWrapper,
    cipher: LedgerCipher,
) : SupportSQLiteOpenHelper.Factory {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        context = context,
        plainName = MezgebDatabase.NAME,
        sealedName = SEALED_NAME,
        keyFile = File(context.noBackupFilesDir, KEY_FILE),
        wrapper = KeystoreKeyWrapper(KEY_ALIAS),
        cipher = SqlCipherLedger(),
    )

    private val unreadableMark = File(keyFile.path + ".notice")

    private val _unreadable = MutableStateFlow(unreadableMark.exists())

    /**
     * True when the ledger on this phone could not be read and an empty one was started,
     * until the owner has seen it said. On disk, because it is found out by whatever
     * opens the ledger first, which is often a payment and not a person.
     */
    val unreadable: StateFlow<Boolean> = _unreadable.asStateFlow()

    fun acknowledgeUnreadable() {
        unreadableMark.delete()
        _unreadable.value = false
    }

    private val files = LedgerFiles(
        plain = context.getDatabasePath(plainName),
        sealed = context.getDatabasePath(sealedName),
        key = LedgerKey(keyFile, wrapper),
        cipher = cipher,
        now = System::currentTimeMillis,
        onUnreadable = {
            unreadableMark.parentFile?.mkdirs()
            unreadableMark.writeBytes(ByteArray(0))
            _unreadable.value = true
        },
    )

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
        if (configuration.name == plainName) {
            LedgerOpenHelper(configuration)
        } else {
            FrameworkSQLiteOpenHelperFactory().create(configuration)
        }

    private fun openLedger(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        // One at a time: during a demo the screens and the capture each hold a database.
        val ledger = synchronized(files) {
            context.getDatabasePath(plainName).parentFile?.mkdirs()
            files.prepare()
        }
        val located = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(ledger.file.path)
            .callback(configuration.callback)
            .build()
        return when (ledger) {
            is LedgerFile.Plain -> FrameworkSQLiteOpenHelperFactory().create(located)
            is LedgerFile.Sealed ->
                SupportOpenHelperFactory(ledger.key.asPassword().toByteArray(Charsets.US_ASCII)).create(located)
        }
    }

    /** Stands in for the real helper until the ledger is first used. */
    private inner class LedgerOpenHelper(
        private val configuration: SupportSQLiteOpenHelper.Configuration,
    ) : SupportSQLiteOpenHelper {

        private var opened: SupportSQLiteOpenHelper? = null
        private var writeAheadLogging: Boolean? = null

        override val databaseName: String? = configuration.name

        override val writableDatabase: SupportSQLiteDatabase get() = open().writableDatabase

        override val readableDatabase: SupportSQLiteDatabase get() = open().readableDatabase

        @Synchronized
        override fun setWriteAheadLoggingEnabled(enabled: Boolean) {
            writeAheadLogging = enabled
            opened?.setWriteAheadLoggingEnabled(enabled)
        }

        @Synchronized
        override fun close() {
            opened?.close()
        }

        @Synchronized
        private fun open(): SupportSQLiteOpenHelper = opened ?: openLedger(configuration).also { helper ->
            writeAheadLogging?.let(helper::setWriteAheadLoggingEnabled)
            opened = helper
        }
    }

    companion object {
        /** The encrypted ledger. [MezgebDatabase.NAME] is the plain file of older versions. */
        const val SEALED_NAME = "mezgeb-ledger.db"
        private const val KEY_FILE = "ledger.key"
        private const val KEY_ALIAS = "mezgeb_ledger"
    }
}
