package com.otpapplication

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class SmsRecord(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: Long = System.currentTimeMillis(),
    val appName: String = "Registration Service",
    val phoneNumber: String,
    val otp: String = "",
    val message: String,
    val status: String, // "RECEIVED", "SENDING", "SENT", "DELIVERED", "FAILED"
    val details: String = ""
)

data class SmsStats(
    val requestsReceived: Int = 0,
    val smsDelivered: Int = 0,
    val smsSent: Int = 0,
    val smsFailed: Int = 0
)

object SmsHistoryManager {
    private const val PREF_NAME = "sms_history_prefs"
    private const val KEY_HISTORY = "sms_history_list"
    private const val KEY_TOKEN = "firebase_token"
    private const val KEY_STAT_RECEIVED = "stat_requests_received"
    private const val KEY_STAT_DELIVERED = "stat_sms_delivered"
    private const val KEY_STAT_SENT = "stat_sms_sent"
    private const val KEY_STAT_FAILED = "stat_sms_failed"
    private const val KEY_SELECTED_SIM = "selected_sim_subscription_id"

    private val _historyFlow = MutableStateFlow<List<SmsRecord>>(emptyList())
    val historyFlow: StateFlow<List<SmsRecord>> = _historyFlow.asStateFlow()

    private val _statsFlow = MutableStateFlow(SmsStats())
    val statsFlow: StateFlow<SmsStats> = _statsFlow.asStateFlow()

    private val _tokenFlow = MutableStateFlow("Fetching token...")
    val tokenFlow: StateFlow<String> = _tokenFlow.asStateFlow()

    private val _selectedSimFlow = MutableStateFlow(-1)
    val selectedSimFlow: StateFlow<Int> = _selectedSimFlow.asStateFlow()

    @Volatile
    private var isInitialized = false

    private fun getPrefs(context: Context): SharedPreferences {
        return context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    }

    fun init(context: Context) {
        if (!isInitialized) {
            synchronized(this) {
                if (!isInitialized) {
                    _tokenFlow.value = getToken(context)
                    _statsFlow.value = getStats(context)
                    _historyFlow.value = getHistory(context)
                    _selectedSimFlow.value = getSelectedSubscriptionId(context)
                    isInitialized = true
                }
            }
        }
    }

    fun refresh(context: Context) {
        _tokenFlow.value = getToken(context)
        _statsFlow.value = getStats(context)
        _historyFlow.value = getHistory(context)
        _selectedSimFlow.value = getSelectedSubscriptionId(context)
    }

    fun saveToken(context: Context, token: String) {
        getPrefs(context).edit().putString(KEY_TOKEN, token).apply()
        _tokenFlow.value = token
    }

    fun getToken(context: Context): String {
        return getPrefs(context).getString(KEY_TOKEN, "No token generated yet") ?: "No token generated yet"
    }

    fun getSelectedSubscriptionId(context: Context): Int {
        return getPrefs(context).getInt(KEY_SELECTED_SIM, -1)
    }

    fun setSelectedSubscriptionId(context: Context, subId: Int) {
        getPrefs(context).edit().putInt(KEY_SELECTED_SIM, subId).apply()
        _selectedSimFlow.value = subId
    }

    @Synchronized
    fun incrementReceived(context: Context) {
        val prefs = getPrefs(context)
        val current = prefs.getInt(KEY_STAT_RECEIVED, 0) + 1
        prefs.edit().putInt(KEY_STAT_RECEIVED, current).apply()
        _statsFlow.value = getStats(context)
    }

    @Synchronized
    fun incrementSent(context: Context) {
        val prefs = getPrefs(context)
        val current = prefs.getInt(KEY_STAT_SENT, 0) + 1
        prefs.edit().putInt(KEY_STAT_SENT, current).apply()
        _statsFlow.value = getStats(context)
    }

    @Synchronized
    fun incrementDelivered(context: Context) {
        val prefs = getPrefs(context)
        val current = prefs.getInt(KEY_STAT_DELIVERED, 0) + 1
        prefs.edit().putInt(KEY_STAT_DELIVERED, current).apply()
        _statsFlow.value = getStats(context)
    }

    @Synchronized
    fun incrementFailed(context: Context) {
        val prefs = getPrefs(context)
        val current = prefs.getInt(KEY_STAT_FAILED, 0) + 1
        prefs.edit().putInt(KEY_STAT_FAILED, current).apply()
        _statsFlow.value = getStats(context)
    }

    fun getStats(context: Context): SmsStats {
        val prefs = getPrefs(context)
        return SmsStats(
            requestsReceived = prefs.getInt(KEY_STAT_RECEIVED, 0),
            smsDelivered = prefs.getInt(KEY_STAT_DELIVERED, 0),
            smsSent = prefs.getInt(KEY_STAT_SENT, 0),
            smsFailed = prefs.getInt(KEY_STAT_FAILED, 0)
        )
    }

    @Synchronized
    fun resetStats(context: Context) {
        getPrefs(context).edit()
            .remove(KEY_STAT_RECEIVED)
            .remove(KEY_STAT_DELIVERED)
            .remove(KEY_STAT_SENT)
            .remove(KEY_STAT_FAILED)
            .apply()
        _statsFlow.value = SmsStats()
    }

    @Synchronized
    fun addRecord(context: Context, record: SmsRecord) {
        val records = getHistory(context).toMutableList()
        records.add(0, record) // Add to top/most recent
        
        // Keep up to 100 recent records
        val limitedRecords = if (records.size > 100) records.take(100) else records
        saveHistoryList(context, limitedRecords)
    }

    @Synchronized
    fun markAsSent(context: Context, recordId: String, details: String) {
        val records = getHistory(context).toMutableList()
        val index = records.indexOfFirst { it.id == recordId }
        if (index != -1) {
            val record = records[index]
            if (record.status != "SENT" && record.status != "DELIVERED") {
                incrementSent(context)
                incrementDelivered(context) // Successfully accepted by cellular carrier
                records[index] = record.copy(status = "DELIVERED", details = details)
                saveHistoryList(context, records)
            }
        }
    }

    @Synchronized
    fun markAsDelivered(context: Context, recordId: String, details: String) {
        val records = getHistory(context).toMutableList()
        val index = records.indexOfFirst { it.id == recordId }
        if (index != -1) {
            val record = records[index]
            if (record.status != "DELIVERED") {
                incrementDelivered(context)
                records[index] = record.copy(status = "DELIVERED", details = details)
                saveHistoryList(context, records)
            }
        }
    }

    @Synchronized
    fun markAsFailed(context: Context, recordId: String, details: String) {
        val records = getHistory(context).toMutableList()
        val index = records.indexOfFirst { it.id == recordId }
        if (index != -1) {
            val record = records[index]
            if (record.status != "FAILED") {
                incrementFailed(context)
                records[index] = record.copy(status = "FAILED", details = details)
                saveHistoryList(context, records)
            }
        }
    }

    @Synchronized
    fun updateRecordStatus(context: Context, recordId: String, newStatus: String, details: String = "") {
        val records = getHistory(context).toMutableList()
        val index = records.indexOfFirst { it.id == recordId }
        if (index != -1) {
            val oldRecord = records[index]
            records[index] = oldRecord.copy(status = newStatus, details = details.ifBlank { oldRecord.details })
            saveHistoryList(context, records)
        }
    }

    @Synchronized
    fun clearHistory(context: Context) {
        getPrefs(context).edit().remove(KEY_HISTORY).apply()
        _historyFlow.value = emptyList()
    }

    @Synchronized
    fun getHistory(context: Context): List<SmsRecord> {
        val jsonString = getPrefs(context).getString(KEY_HISTORY, null) ?: return emptyList()
        val list = mutableListOf<SmsRecord>()
        try {
            val jsonArray = JSONArray(jsonString)
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                list.add(
                    SmsRecord(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                        appName = obj.optString("appName", "Registration Service"),
                        phoneNumber = obj.optString("phoneNumber", ""),
                        otp = obj.optString("otp", ""),
                        message = obj.optString("message", ""),
                        status = obj.optString("status", "UNKNOWN"),
                        details = obj.optString("details", "")
                    )
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return list
    }

    private fun saveHistoryList(context: Context, records: List<SmsRecord>) {
        val jsonArray = JSONArray()
        for (record in records) {
            val jsonObject = JSONObject().apply {
                put("id", record.id)
                put("timestamp", record.timestamp)
                put("appName", record.appName)
                put("phoneNumber", record.phoneNumber)
                put("otp", record.otp)
                put("message", record.message)
                put("status", record.status)
                put("details", record.details)
            }
            jsonArray.put(jsonObject)
        }
        getPrefs(context).edit().putString(KEY_HISTORY, jsonArray.toString()).apply()
        _historyFlow.value = records
    }
}
