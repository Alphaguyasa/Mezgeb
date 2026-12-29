package et.alpha.mezgeb.di

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteOpenHelper
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import et.alpha.mezgeb.data.demo.DemoModeStore
import et.alpha.mezgeb.data.local.MezgebDatabase
import et.alpha.mezgeb.data.local.Migrations
import et.alpha.mezgeb.data.local.dao.CategoryDao
import et.alpha.mezgeb.data.local.dao.CategoryRuleDao
import et.alpha.mezgeb.data.local.dao.CreditEntryDao
import et.alpha.mezgeb.data.local.dao.CustomerDao
import et.alpha.mezgeb.data.local.dao.ParserRuleDao
import et.alpha.mezgeb.data.local.dao.RawMessageDao
import et.alpha.mezgeb.data.local.dao.ReconciliationSessionDao
import et.alpha.mezgeb.data.local.dao.TransactionDao
import et.alpha.mezgeb.data.local.vault.LedgerVault
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    /**
     * No `fallbackToDestructiveMigration` anywhere in this builder, deliberately. A
     * missing migration should fail loudly in development rather than quietly wipe a
     * shop's ledger in the field.
     *
     * The file name is asked for once, here, at process start. That is what makes demo
     * mode safe: with the demo flag set, every screen and every DAO injected here is on
     * the demo's file, so nothing the demo does can write to the real ledger. The one
     * thing that still opens the real file is `LiveCapture`, for payments arriving meanwhile.
     */
    @Provides
    @Singleton
    fun provideDatabase(
        @ApplicationContext context: Context,
        demoMode: DemoModeStore,
        openHelpers: SupportSQLiteOpenHelper.Factory,
    ): MezgebDatabase =
        Room.databaseBuilder(context, MezgebDatabase::class.java, demoMode.databaseName())
            .openHelperFactory(openHelpers)
            .addMigrations(*Migrations.ALL)
            .build()

    /** Opens the ledger encrypted. Everything that opens [MezgebDatabase.NAME] must use it. */
    @Provides
    fun provideOpenHelperFactory(vault: LedgerVault): SupportSQLiteOpenHelper.Factory = vault

    @Provides fun provideRawMessageDao(db: MezgebDatabase): RawMessageDao = db.rawMessageDao()

    @Provides fun provideTransactionDao(db: MezgebDatabase): TransactionDao = db.transactionDao()

    @Provides fun provideCustomerDao(db: MezgebDatabase): CustomerDao = db.customerDao()

    @Provides fun provideCreditEntryDao(db: MezgebDatabase): CreditEntryDao = db.creditEntryDao()

    @Provides fun provideCategoryDao(db: MezgebDatabase): CategoryDao = db.categoryDao()

    @Provides
    fun provideCategoryRuleDao(db: MezgebDatabase): CategoryRuleDao = db.categoryRuleDao()

    @Provides fun provideParserRuleDao(db: MezgebDatabase): ParserRuleDao = db.parserRuleDao()

    @Provides
    fun provideReconciliationSessionDao(db: MezgebDatabase): ReconciliationSessionDao =
        db.reconciliationSessionDao()
}
