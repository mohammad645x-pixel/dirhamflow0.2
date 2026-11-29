package com.personal.expenses.sms

import android.content.Context
import android.provider.Telephony
import com.personal.expenses.data.TransactionEntity
import com.personal.expenses.parser.ParsedTransaction
import com.personal.expenses.parser.SmsExpenseParser

class SmsReader(private val context: Context) {

    fun readNewExpenseTransactions(sinceMillis: Long): List<TransactionEntity> {
        val results = mutableListOf<TransactionEntity>()
        val resolver = context.contentResolver

        val selection = "${Telephony.Sms.DATE} > ?"
        val selectionArgs = arrayOf(sinceMillis.toString())
        val sortOrder = "${Telephony.Sms.DATE} ASC"

        resolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms._ID, Telephony.Sms.BODY, Telephony.Sms.DATE),
            selection,
            selectionArgs,
            sortOrder
        )?.use { cursor ->
            val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
            val dateIdx = cursor.getColumnIndex(Telephony.Sms.DATE)

            while (cursor.moveToNext()) {
                val body = if (bodyIdx >= 0) cursor.getString(bodyIdx) else null
                val dateMillis = if (dateIdx >= 0) cursor.getLong(dateIdx) else System.currentTimeMillis()
                if (body.isNullOrBlank()) continue

                val parsed: ParsedTransaction? = SmsExpenseParser.parseExpenseSms(body, dateMillis)
                if (parsed != null) {
                    val autoExclude = parsed.categoryName == "التزامات وتحويلات" && parsed.amount >= 1000.0
                    results.add(
                        TransactionEntity(
                            type = parsed.type,
                            amount = parsed.amount,
                            merchant = parsed.merchant,
                            categoryName = parsed.categoryName,
                            dateMillis = parsed.dateMillis,
                            excludeFromDailyLimit = autoExclude,
                            externalId = parsed.externalId,
                            rawSms = null
                        )
                    )
                }
            }
        }

        return results
    }
}
