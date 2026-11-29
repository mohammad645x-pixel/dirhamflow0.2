package com.personal.expenses.data

import com.personal.expenses.limits.BudgetLimitsConfig
import com.personal.expenses.limits.LimitEvaluator
import com.personal.expenses.limits.LimitStatus
import com.personal.expenses.parser.LimitPeriod
import com.personal.expenses.parser.TxType
import java.util.Calendar

class BudgetRepository(private val dao: ExpenseDao) {

    suspend fun ensureDefaultsInitialized() {
        if (dao.getSettingsOnce() == null) {
            dao.saveSettings(BudgetSettingsEntity())
        }
        if (dao.getCategoryLimitsOnce().isEmpty()) {
            BudgetLimitsConfig.defaultCategoryLimits().forEach { rule ->
                dao.upsertCategoryLimit(
                    CategoryLimitEntity(
                        categoryName = rule.categoryName,
                        limitAmount = rule.limitAmount,
                        period = rule.period,
                        isEnabled = rule.isEnabled
                    )
                )
            }
        }
    }

    suspend fun addManualDeposit(
        amount: Double,
        note: String = "إيداع يدوي",
        dateMillis: Long = System.currentTimeMillis()
    ) {
        if (amount <= 0.0) return
        dao.insertTransaction(
            TransactionEntity(
                type = TxType.INCOME,
                amount = amount,
                merchant = note.ifBlank { "إيداع يدوي" },
                categoryName = "إيداع يدوي",
                dateMillis = dateMillis,
                excludeFromDailyLimit = true
            )
        )
    }

    suspend fun updateDailyGeneralLimit(newLimit: Double, enabled: Boolean) {
        val current = dao.getSettingsOnce() ?: BudgetSettingsEntity()
        dao.saveSettings(
            current.copy(
                dailyGeneralLimit = newLimit.coerceAtLeast(0.0),
                dailyGeneralEnabled = enabled
            )
        )
    }

    suspend fun updateCategoryLimit(
        categoryName: String,
        newLimit: Double,
        period: LimitPeriod,
        enabled: Boolean
    ) {
        dao.upsertCategoryLimit(
            CategoryLimitEntity(
                categoryName = categoryName,
                limitAmount = newLimit.coerceAtLeast(0.0),
                period = period,
                isEnabled = enabled
            )
        )
    }

    suspend fun computeDailyGeneralStatus(nowMillis: Long = System.currentTimeMillis()): LimitStatus {
        val settings = dao.getSettingsOnce() ?: BudgetSettingsEntity()
        val (dayStart, dayEnd) = dayBounds(nowMillis)
        val todayExpenses = dao.getTransactionsInRange(TxType.EXPENSE, dayStart, dayEnd)
            .filter { !it.excludeFromDailyLimit }
            .sumOf { it.amount }

        val effectiveLimit = if (settings.dailyGeneralEnabled) settings.dailyGeneralLimit else 0.0
        return LimitEvaluator.evaluate(
            label = "الحد اليومي العام",
            spent = todayExpenses,
            limit = effectiveLimit,
            warningThresholdPercent = settings.warningThresholdPercent
        )
    }

    suspend fun computeCategoryStatuses(nowMillis: Long = System.currentTimeMillis()): List<LimitStatus> {
        val settings = dao.getSettingsOnce() ?: BudgetSettingsEntity()
        val limits = dao.getCategoryLimitsOnce()
        val (dayStart, dayEnd) = dayBounds(nowMillis)
        val (monthStart, monthEnd) = monthBounds(nowMillis)

        val monthExpenses = dao.getTransactionsInRange(TxType.EXPENSE, monthStart, monthEnd)

        return limits.map { rule ->
            val relevantExpenses = monthExpenses.filter { tx ->
                tx.categoryName == rule.categoryName && when (rule.period) {
                    LimitPeriod.DAILY -> tx.dateMillis in dayStart..dayEnd
                    LimitPeriod.MONTHLY -> true
                }
            }.sumOf { it.amount }

            val effectiveLimit = if (rule.isEnabled) rule.limitAmount else 0.0
            LimitEvaluator.evaluate(
                label = rule.categoryName,
                spent = relevantExpenses,
                limit = effectiveLimit,
                warningThresholdPercent = settings.warningThresholdPercent
            )
        }
    }

    private fun dayBounds(timeMillis: Long): Pair<Long, Long> {
        val cal = Calendar.getInstance().apply {
            this.timeInMillis = timeMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val start = cal.timeInMillis
        cal.add(Calendar.DAY_OF_YEAR, 1)
        cal.add(Calendar.MILLISECOND, -1)
        return start to cal.timeInMillis
    }

    private fun monthBounds(timeMillis: Long): Pair<Long, Long> {
        val cal = Calendar.getInstance().apply {
            this.timeInMillis = timeMillis
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val start = cal.timeInMillis
        cal.add(Calendar.MONTH, 1)
        cal.add(Calendar.MILLISECOND, -1)
        return start to cal.timeInMillis
    }
}
