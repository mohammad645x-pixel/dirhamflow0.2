package com.personal.expenses.parser

enum class TxType { EXPENSE, INCOME }
enum class LimitPeriod { DAILY, MONTHLY }

data class ParsedTransaction(
    val type: TxType,
    val amount: Double,
    val merchant: String,
    val dateMillis: Long,
    val categoryName: String,
    val externalId: String?,
    val rawBody: String
)

object SmsExpenseParser {

    private val categoryKeywords: Map<String, List<String>> = mapOf(
        "بقالة ومواد غذائية" to listOf("baqala", "grocery", "supermarket", "minimart", "market", "بقالة", "تموين"),
        "مطاعم ومشروبات" to listOf("cafe", "coffee", "restaurant", "bakery", "kitchen", "مطعم", "كافيه", "قهوة"),
        "الوقود والمواصلات" to listOf("adnoc", "enoc", "eppco", "emarat", "fuel", "parking", "salik", "darb", "وقود", "بترول", "مواقف"),
        "فواتير وخدمات" to listOf("etisalat", "du", "taqa", "dewa", "fewa", "bill", "فواتير", "اتصالات", "كهرباء", "ماء"),
        "التزامات وتحويلات" to listOf("تم خصم", "transfer", "loan", "installment", "تحويل", "قسط"),
        "تسوق شخصي وصحة" to listOf("pharmacy", "clinic", "hospital", "mall", "صيدلية", "عيادة", "مستشفى")
    )

    fun parseExpenseSms(body: String, fallbackTimeMillis: Long): ParsedTransaction? {
        val text = body.trim()
        val lower = text.lowercase()

        val isDeposit = text.contains("إيداع") || lower.contains("deposit") || lower.contains("credited") || text.contains("تم إضافة")
        val isOtp = lower.contains("otp") || lower.contains("one time password") || text.contains("رمز التحقق")
        val isDeclined = listOf("declined", "insufficient", "failed", "not completed", "unsuccessful", "reversed", "cancelled", "canceled", "مرفوض", "فشل").any { lower.contains(it) || text.contains(it) }
        val isBalanceOnly = (text.contains("الرصيد هو") || lower.startsWith("balance")) &&
            !lower.contains("purchase") && !text.contains("تم خصم")
        if (isOtp || isBalanceOnly || isDeclined) return null

        val txId = Regex("""Transaction ID:\s*([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
            .find(text)?.groupValues?.get(1)

        if (isDeposit) {
            val match = Regex("""(?:AED|د\.إ)\s*([0-9]+(?:\.[0-9]+)?)|(?:إيداع|تم إضافة)(?:\s*مبلغ)?\s*([0-9]+(?:\.[0-9]+)?)|([0-9]+(?:\.[0-9]+)?)\s*(?:AED|د\.إ)""", RegexOption.IGNORE_CASE).find(text)
            val amount = match?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }?.toDoubleOrNull() ?: return null
            return ParsedTransaction(
                type = TxType.INCOME, amount = amount, merchant = "إيداع / دخل",
                dateMillis = fallbackTimeMillis, categoryName = "دخل وإيداعات",
                externalId = txId, rawBody = text
            )
        }

        if (lower.contains("purchase of aed") || lower.contains("was successfully completed")) {
            val amount = Regex("""purchase of AED\s*([0-9]+(?:\.[0-9]+)?)|AED\s*([0-9]+(?:\.[0-9]+)?)""", RegexOption.IGNORE_CASE)
                .find(text)?.let { m -> (m.groupValues[1].ifEmpty { m.groupValues[2] }).toDoubleOrNull() }
                ?: return null

            val merchant = Regex("""\bat\s+(.+?)\s+using\b""", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.get(1)?.trim()
                ?: "عملية شراء"

            return ParsedTransaction(
                type = TxType.EXPENSE,
                amount = amount,
                merchant = merchant,
                dateMillis = fallbackTimeMillis,
                categoryName = detectCategory(merchant, lower),
                externalId = txId,
                rawBody = text
            )
        }

        if (text.contains("تم خصم")) {
            val amount = Regex("""تم خصم\s+([0-9]+(?:\.[0-9]+)?)\s*AED""", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
            val account = Regex("""حسابك\s+([A-Za-z0-9*]+)""").find(text)?.groupValues?.get(1) ?: "الحساب"

            return ParsedTransaction(
                type = TxType.EXPENSE,
                amount = amount,
                merchant = "خصم من $account",
                dateMillis = fallbackTimeMillis,
                categoryName = detectCategory("تم خصم $account", lower),
                externalId = txId,
                rawBody = text
            )
        }

        return null
    }

    private fun detectCategory(merchant: String, fullLowerText: String): String {
        val target = "${merchant.lowercase()} $fullLowerText"
        for ((category, keywords) in categoryKeywords) {
            if (keywords.any { kw -> target.contains(kw.lowercase()) }) {
                return category
            }
        }
        return "أخرى / غير مصنف"
    }
}
