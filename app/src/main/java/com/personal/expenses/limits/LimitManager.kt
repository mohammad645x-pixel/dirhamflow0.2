package com.personal.expenses.limits

import com.personal.expenses.parser.LimitPeriod

data class CategoryLimitRule(
    val categoryName: String,
    val limitAmount: Double,
    val period: LimitPeriod,
    val isEnabled: Boolean = true
)

data class BudgetLimitsConfig(
    val dailyGeneralLimit: Double = 150.0,
    val dailyGeneralEnabled: Boolean = true,
    val warningThresholdPercent: Int = 80,
    val categoryLimits: List<CategoryLimitRule> = defaultCategoryLimits()
) {
    companion object {
        fun defaultCategoryLimits(): List<CategoryLimitRule> = listOf(
            CategoryLimitRule("بقالة ومواد غذائية", 60.0, LimitPeriod.DAILY),
            CategoryLimitRule("مطاعم ومشروبات", 50.0, LimitPeriod.DAILY),
            CategoryLimitRule("الوقود والمواصلات", 700.0, LimitPeriod.MONTHLY),
            CategoryLimitRule("فواتير وخدمات", 800.0, LimitPeriod.MONTHLY),
            CategoryLimitRule("التزامات وتحويلات", 5000.0, LimitPeriod.MONTHLY),
            CategoryLimitRule("تسوق شخصي وصحة", 500.0, LimitPeriod.MONTHLY),
            CategoryLimitRule("أخرى / غير مصنف", 300.0, LimitPeriod.MONTHLY)
        )
    }
}

data class LimitStatus(
    val label: String,
    val spent: Double,
    val limit: Double,
    val remaining: Double,
    val usagePercent: Double,
    val state: LimitState
)

enum class LimitState { NORMAL, WARNING, EXCEEDED }

object LimitEvaluator {

    fun evaluate(
        label: String,
        spent: Double,
        limit: Double,
        warningThresholdPercent: Int
    ): LimitStatus {
        if (limit <= 0.0) {
            return LimitStatus(
                label = label,
                spent = spent,
                limit = limit,
                remaining = 0.0,
                usagePercent = 0.0,
                state = LimitState.NORMAL
            )
        }
        val remaining = limit - spent
        val usagePercent = (spent / limit) * 100.0
        val state = when {
            spent > limit -> LimitState.EXCEEDED
            usagePercent >= warningThresholdPercent -> LimitState.WARNING
            else -> LimitState.NORMAL
        }
        return LimitStatus(
            label = label,
            spent = spent,
            limit = limit,
            remaining = remaining,
            usagePercent = usagePercent,
            state = state
        )
    }
}
