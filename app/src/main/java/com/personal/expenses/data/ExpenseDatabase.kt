package com.personal.expenses.data

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.personal.expenses.parser.LimitPeriod
import com.personal.expenses.parser.TxType
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "transactions")
data class TransactionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: TxType,
    val amount: Double,
    val merchant: String,
    val categoryName: String,
    val dateMillis: Long,
    val excludeFromDailyLimit: Boolean = false,
    val externalId: String? = null,
    val rawSms: String? = null
)

@Entity(tableName = "category_limits")
data class CategoryLimitEntity(
    @PrimaryKey val categoryName: String,
    val limitAmount: Double,
    val period: LimitPeriod,
    val isEnabled: Boolean = true
)

@Entity(tableName = "budget_settings")
data class BudgetSettingsEntity(
    @PrimaryKey val id: Int = 1,
    val dailyGeneralLimit: Double = 150.0,
    val dailyGeneralEnabled: Boolean = true,
    val warningThresholdPercent: Int = 80,
    val lastSmsScanMillis: Long = 0L
)

@Dao
interface ExpenseDao {
    @Query("SELECT * FROM transactions ORDER BY dateMillis DESC")
    fun observeAllTransactions(): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions WHERE type = :type AND dateMillis BETWEEN :startMillis AND :endMillis")
    suspend fun getTransactionsInRange(
        type: TxType,
        startMillis: Long,
        endMillis: Long
    ): List<TransactionEntity>

    @Query("SELECT COUNT(*) FROM transactions WHERE externalId = :externalId AND externalId IS NOT NULL")
    suspend fun countByExternalId(externalId: String): Int

    @Query("SELECT COUNT(*) FROM transactions WHERE amount = :amount AND merchant = :merchant AND dateMillis = :dateMillis")
    suspend fun countExactDuplicate(amount: Double, merchant: String, dateMillis: Long): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTransaction(tx: TransactionEntity): Long

    @Update
    suspend fun updateTransaction(tx: TransactionEntity)

    @Delete
    suspend fun deleteTransaction(tx: TransactionEntity)

    @Query("SELECT * FROM category_limits")
    fun observeCategoryLimits(): Flow<List<CategoryLimitEntity>>

    @Query("SELECT * FROM category_limits")
    suspend fun getCategoryLimitsOnce(): List<CategoryLimitEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCategoryLimit(limit: CategoryLimitEntity)

    @Query("SELECT * FROM budget_settings WHERE id = 1")
    fun observeSettings(): Flow<BudgetSettingsEntity?>

    @Query("SELECT * FROM budget_settings WHERE id = 1")
    suspend fun getSettingsOnce(): BudgetSettingsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSettings(settings: BudgetSettingsEntity)
}

@Database(
    entities = [TransactionEntity::class, CategoryLimitEntity::class, BudgetSettingsEntity::class],
    version = 2,
    exportSchema = false
)
abstract class ExpenseDatabase : RoomDatabase() {
    abstract fun expenseDao(): ExpenseDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE transactions SET rawSms = NULL")
            }
        }

        @Volatile
        private var INSTANCE: ExpenseDatabase? = null

        fun getInstance(context: Context): ExpenseDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    ExpenseDatabase::class.java,
                    "expenses_local.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
