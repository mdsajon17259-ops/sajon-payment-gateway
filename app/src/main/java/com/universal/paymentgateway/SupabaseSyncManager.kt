package com.universal.paymentgateway

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class SmsLogItem(
    val id: String,
    val counterId: String,
    val provider: String,
    val trxId: String,
    val amount: Double,
    val rawMessage: String,
    val status: String, // "Synced" or "Pending"
    val timestamp: String
)

object SupabaseSyncManager {

    private const val PREFS_NAME = "gateway_prefs"
    private const val KEY_COUNTER_ID = "counter_id"
    private const val KEY_SUPABASE_URL = "supabase_url"
    private const val KEY_SUPABASE_ANON_KEY = "supabase_anon_key"
    private const val KEY_SERVICE_ENABLED = "service_enabled"
    private const val KEY_OFFLINE_QUEUE = "offline_queue_json"
    private const val KEY_SMS_LOGS = "sms_logs_json"
    private const val MAX_LOG_ITEMS = 50

    const val ACTION_GATEWAY_UPDATED = "com.universal.paymentgateway.GATEWAY_UPDATED"

    private val lock = Any()
    private val executor = Executors.newSingleThreadExecutor()

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    fun saveSettings(
        context: Context,
        counterId: String,
        supabaseUrl: String,
        supabaseAnonKey: String
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_COUNTER_ID, counterId.trim())
            .putString(KEY_SUPABASE_URL, supabaseUrl.trim().trimEnd('/'))
            .putString(KEY_SUPABASE_ANON_KEY, supabaseAnonKey.trim())
            .apply()
        notifyUiChanged(context)
    }

    fun getCounterId(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_COUNTER_ID, "Sylhet-01") ?: "Sylhet-01"
    }

    fun getSupabaseUrl(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_SUPABASE_URL, "") ?: ""
    }

    fun getSupabaseAnonKey(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_SUPABASE_ANON_KEY, "") ?: ""
    }

    fun isConfigured(context: Context): Boolean {
        return getCounterId(context).isNotBlank() &&
            getSupabaseUrl(context).startsWith("http") &&
            getSupabaseAnonKey(context).isNotBlank()
    }

    fun setServiceEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SERVICE_ENABLED, enabled)
            .apply()
        notifyUiChanged(context)
    }

    fun isServiceEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SERVICE_ENABLED, false)
    }

    fun getPendingQueueCount(context: Context): Int {
        synchronized(lock) {
            return readJsonArray(context, KEY_OFFLINE_QUEUE).length()
        }
    }

    fun getRecentLogs(context: Context): List<SmsLogItem> {
        synchronized(lock) {
            val arr = readJsonArray(context, KEY_SMS_LOGS)
            val result = ArrayList<SmsLogItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                result.add(
                    SmsLogItem(
                        id = obj.optString("local_id"),
                        counterId = obj.optString("counter_id"),
                        provider = obj.optString("provider"),
                        trxId = obj.optString("trx_id"),
                        amount = obj.optDouble("amount", 0.0),
                        rawMessage = obj.optString("raw_message"),
                        status = obj.optString("sync_status", "Pending"),
                        timestamp = obj.optString("timestamp", "")
                    )
                )
            }
            return result
        }
    }

    fun handleIncomingPayment(
        context: Context,
        parsed: ParsedPaymentSms,
        onComplete: (() -> Unit)? = null
    ) {
        val appContext = context.applicationContext
        val counterId = getCounterId(appContext).ifBlank { "Default-01" }
        val localId = "${parsed.trxId}_${System.currentTimeMillis()}"
        val timestamp = SimpleDateFormat("dd MMM, hh:mm:ss a", Locale.getDefault()).format(Date())

        val payload = JSONObject().apply {
            put("counter_id", counterId)
            put("provider", parsed.provider)
            put("trx_id", parsed.trxId)
            put("amount", parsed.amount)
            put("raw_message", parsed.rawMessage)
            put("status", "unused")
        }

        val queueEntry = JSONObject(payload.toString()).apply {
            put("_local_id", localId)
        }

        val logEntry = JSONObject().apply {
            put("local_id", localId)
            put("counter_id", counterId)
            put("provider", parsed.provider)
            put("trx_id", parsed.trxId)
            put("amount", parsed.amount)
            put("raw_message", parsed.rawMessage)
            put("sync_status", "Pending")
            put("timestamp", timestamp)
        }

        synchronized(lock) {
            prependLog(appContext, logEntry)
            enqueueItem(appContext, queueEntry)
        }

        notifyUiChanged(appContext)
        GatewayService.refreshNotification(appContext)

        executor.execute {
            try {
                syncPendingQueueInternal(appContext)
            } finally {
                onComplete?.invoke()
            }
        }
    }

    fun syncPendingQueueAsync(context: Context, onFinished: ((Int, Int) -> Unit)? = null) {
        val appContext = context.applicationContext
        executor.execute {
            val (syncedCount, remainingCount) = syncPendingQueueInternal(appContext)
            onFinished?.invoke(syncedCount, remainingCount)
        }
    }

    private fun syncPendingQueueInternal(context: Context): Pair<Int, Int> {
        val supabaseUrl = getSupabaseUrl(context)
        val anonKey = getSupabaseAnonKey(context)

        val currentQueue = synchronized(lock) { readJsonArray(context, KEY_OFFLINE_QUEUE) }
        if (currentQueue.length() == 0) {
            return Pair(0, 0)
        }

        if (supabaseUrl.isBlank() || anonKey.isBlank() || !isNetworkAvailable(context)) {
            return Pair(0, currentQueue.length())
        }

        var syncedCount = 0
        val failedItems = JSONArray()

        for (i in 0 until currentQueue.length()) {
            val item = currentQueue.optJSONObject(i) ?: continue
            val localId = item.optString("_local_id")
            val apiPayload = JSONObject().apply {
                put("counter_id", item.optString("counter_id"))
                put("provider", item.optString("provider"))
                put("trx_id", item.optString("trx_id"))
                put("amount", item.optDouble("amount", 0.0))
                put("raw_message", item.optString("raw_message"))
                put("status", item.optString("status", "unused"))
            }

            val success = postToSupabase(supabaseUrl, anonKey, apiPayload)
            if (success) {
                syncedCount++
                synchronized(lock) {
                    updateLogStatus(context, localId, "Synced")
                }
            } else {
                failedItems.put(item)
            }
        }

        synchronized(lock) {
            saveJsonArray(context, KEY_OFFLINE_QUEUE, failedItems)
        }

        notifyUiChanged(context)
        GatewayService.refreshNotification(context)
        return Pair(syncedCount, failedItems.length())
    }

    private fun postToSupabase(
        supabaseUrl: String,
        anonKey: String,
        payload: JSONObject
    ): Boolean {
        return try {
            val endpoint = "${supabaseUrl.trimEnd('/')}/rest/v1/payment_sms"
            val body = payload.toString().toRequestBody(jsonMediaType)
            val request = Request.Builder()
                .url(endpoint)
                .post(body)
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $anonKey")
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", "return=minimal")
                .build()

            client.newCall(request).execute().use { response ->
                response.isSuccessful
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isNetworkAvailable(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun enqueueItem(context: Context, entry: JSONObject) {
        val arr = readJsonArray(context, KEY_OFFLINE_QUEUE)
        arr.put(entry)
        saveJsonArray(context, KEY_OFFLINE_QUEUE, arr)
    }

    private fun prependLog(context: Context, logEntry: JSONObject) {
        val oldArr = readJsonArray(context, KEY_SMS_LOGS)
        val newArr = JSONArray()
        newArr.put(logEntry)
        val limit = minOf(oldArr.length(), MAX_LOG_ITEMS - 1)
        for (i in 0 until limit) {
            newArr.put(oldArr.get(i))
        }
        saveJsonArray(context, KEY_SMS_LOGS, newArr)
    }

    private fun updateLogStatus(context: Context, localId: String, newStatus: String) {
        if (localId.isBlank()) return
        val arr = readJsonArray(context, KEY_SMS_LOGS)
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optString("local_id") == localId) {
                obj.put("sync_status", newStatus)
                break
            }
        }
        saveJsonArray(context, KEY_SMS_LOGS, arr)
    }

    private fun readJsonArray(context: Context, key: String): JSONArray {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(key, "[]") ?: "[]"
        return try {
            JSONArray(raw)
        } catch (_: Exception) {
            JSONArray()
        }
    }

    private fun saveJsonArray(context: Context, key: String, array: JSONArray) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(key, array.toString())
            .apply()
    }

    private fun notifyUiChanged(context: Context) {
        val intent = Intent(ACTION_GATEWAY_UPDATED).apply {
            setPackage(context.packageName)
        }
        context.sendBroadcast(intent)
    }
}
