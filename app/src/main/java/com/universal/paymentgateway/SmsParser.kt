package com.universal.paymentgateway

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import java.util.Locale

data class ParsedPaymentSms(
    val provider: String,
    val trxId: String,
    val amount: Double,
    val rawMessage: String
)

object SmsParser {

    private val trxRegex = Regex(
        """(?:trx\s*id|txn\s*id|trans(?:action)?\s*id)\s*[:#\-]?\s*([A-Za-z0-9]+)""",
        RegexOption.IGNORE_CASE
    )

    private val primaryAmountRegex = Regex(
        """(?:received|cash[\s\-]*in|payment|amount|send\s*money).*?tk\.?\s*([0-9,]+(?:\.[0-9]{1,2})?)""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    private val fallbackAmountRegex = Regex(
        """tk\.?\s*([0-9,]+(?:\.[0-9]{1,2})?)""",
        RegexOption.IGNORE_CASE
    )

    fun parse(sender: String, body: String): ParsedPaymentSms? {
        val trimmedBody = body.trim()
        if (trimmedBody.isEmpty()) return null

        val lowerSender = sender.lowercase(Locale.ROOT)
        val lowerBody = trimmedBody.lowercase(Locale.ROOT)

        val isKnownSender = lowerSender.contains("bkash") ||
            lowerSender.contains("16247") ||
            lowerSender.contains("nagad") ||
            lowerSender.contains("16167") ||
            lowerSender.contains("rocket") ||
            lowerSender.contains("16216") ||
            lowerSender.contains("dbbl")

        val hasTransactionKeywords = (lowerBody.contains("trxid") || lowerBody.contains("txnid")) &&
            lowerBody.contains("tk")

        if (!isKnownSender && !hasTransactionKeywords) {
            return null
        }

        val trxMatch = trxRegex.find(trimmedBody) ?: return null
        val trxId = trxMatch.groupValues[1].trim()
        if (trxId.isBlank()) return null

        val amountMatch = primaryAmountRegex.find(trimmedBody) ?: fallbackAmountRegex.find(trimmedBody)
            ?: return null
        val amountClean = amountMatch.groupValues[1].replace(",", "").trim()
        val amount = amountClean.toDoubleOrNull() ?: return null
        if (amount <= 0.0) return null

        val provider = detectProvider(lowerSender, lowerBody)

        return ParsedPaymentSms(
            provider = provider,
            trxId = trxId,
            amount = amount,
            rawMessage = trimmedBody
        )
    }

    private fun detectProvider(lowerSender: String, lowerBody: String): String {
        return when {
            lowerSender.contains("bkash") || lowerSender.contains("16247") || lowerBody.contains("bkash") -> "bKash"
            lowerSender.contains("nagad") || lowerSender.contains("16167") || lowerBody.contains("nagad") -> "Nagad"
            lowerSender.contains("rocket") || lowerSender.contains("16216") || lowerSender.contains("dbbl") ||
                lowerBody.contains("rocket") || lowerBody.contains("dbbl") -> "Rocket"
            lowerBody.contains("txnid:") && lowerBody.contains("a/c") -> "Rocket"
            lowerBody.contains("txnid:") -> "Nagad"
            else -> "bKash"
        }
    }
}

class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (messages.isEmpty()) return

        // Reassemble multi-part SMS grouped by sender
        val groupedBySender = LinkedHashMap<String, StringBuilder>()
        for (sms in messages) {
            val sender = sms.displayOriginatingAddress ?: sms.originatingAddress ?: "Unknown"
            val builder = groupedBySender.getOrPut(sender) { StringBuilder() }
            builder.append(sms.displayMessageBody ?: "")
        }

        val pendingResult = goAsync()
        var pendingCallbacks = 0

        val parsedList = groupedBySender.mapNotNull { (sender, bodyBuilder) ->
            SmsParser.parse(sender, bodyBuilder.toString())
        }

        if (parsedList.isEmpty()) {
            pendingResult.finish()
            return
        }

        pendingCallbacks = parsedList.size
        val lock = Any()

        for (parsed in parsedList) {
            SupabaseSyncManager.handleIncomingPayment(context, parsed) {
                synchronized(lock) {
                    pendingCallbacks--
                    if (pendingCallbacks <= 0) {
                        pendingResult.finish()
                    }
                }
            }
        }
    }
}
