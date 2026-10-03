package com.otpapplication

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.SmsManager
import android.util.Log

class SmsStatusReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val recordId = intent.getStringExtra(SmsSender.EXTRA_RECORD_ID) ?: return
        val phoneNumber = intent.getStringExtra(SmsSender.EXTRA_PHONE_NUMBER) ?: ""

        when (intent.action) {
            SmsSender.ACTION_SMS_SENT -> {
                val code = resultCode
                val errorCode = intent.getIntExtra("errorCode", -1)
                val attempt = intent.getIntExtra(SmsSender.EXTRA_ATTEMPT, 1)
                Log.d(TAG, "ACTION_SMS_SENT received for $phoneNumber, attempt=$attempt, resultCode=$code, errorCode=$errorCode")

                if (code == Activity.RESULT_OK) {
                    SmsHistoryManager.markAsSent(context, recordId, "Handed off to cellular network successfully")
                } else {
                    val rawPhone = intent.getStringExtra(SmsSender.EXTRA_RAW_PHONE) ?: ""
                    val appName = intent.getStringExtra(SmsSender.EXTRA_APP_NAME) ?: "Registration Service"
                    val otp = intent.getStringExtra(SmsSender.EXTRA_OTP) ?: ""

                    if (attempt == 1 && rawPhone.isNotBlank()) {
                        Log.w(TAG, "Attempt 1 failed for $phoneNumber. Triggering automatic failover attempt 2 for $rawPhone...")
                        SmsHistoryManager.updateRecordStatus(context, recordId, "SENDING", "Attempt 1 rejected. Retrying via alternate SIM / number routing...")
                        SmsSender.retryWithFailover(context, recordId, appName, rawPhone, otp)
                    } else {
                        val errorReason = describeSentError(code, errorCode)
                        Log.e(TAG, "SMS send failed for $phoneNumber: $errorReason")
                        SmsHistoryManager.markAsFailed(context, recordId, errorReason)
                    }
                }
            }

            SmsSender.ACTION_SMS_DELIVERED -> {
                val code = resultCode
                Log.d(TAG, "ACTION_SMS_DELIVERED received for $phoneNumber, resultCode=$code")
                if (code == Activity.RESULT_OK) {
                    SmsHistoryManager.markAsDelivered(context, recordId, "Confirmed delivered to handset")
                } else {
                    val errorReason = "Carrier delivery receipt failed (code: $code)"
                    Log.w(TAG, "SMS delivery failed for $phoneNumber: $errorReason")
                    SmsHistoryManager.markAsFailed(context, recordId, errorReason)
                }
            }
        }
    }

    private fun describeSentError(resultCode: Int, errorCode: Int): String {
        val baseError = when (resultCode) {
            SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "Generic SMS dispatch failure"
            SmsManager.RESULT_ERROR_NO_SERVICE -> "No cellular service / SIM inactive"
            SmsManager.RESULT_ERROR_NULL_PDU -> "Null PDU error"
            SmsManager.RESULT_ERROR_RADIO_OFF -> "Radio turned off (Airplane mode)"
            else -> "Send failed (code: $resultCode)"
        }

        val radioDetail = when (errorCode) {
            -1 -> ""
            1 -> " (Unassigned / unallocated number)"
            8 -> " (Operator barring)"
            10 -> " (Call / SMS barred by carrier)"
            21 -> " (Short message transfer rejected by carrier)"
            27 -> " (Destination out of service)"
            28 -> " (Unidentified subscriber)"
            30 -> " (Unknown subscriber)"
            38 -> " (Network out of order / No SMS balance or active pack)"
            41 -> " (Temporary network failure)"
            42 -> " (Network congestion)"
            50 -> " (Facility not subscribed)"
            69 -> " (Facility not implemented)"
            else -> " (Modem radio error: $errorCode)"
        }

        val advice = if (resultCode == SmsManager.RESULT_ERROR_GENERIC_FAILURE) {
            " • Troubleshooting: 1) Click 'Set as Default SMS App' in app to bypass manufacturer blocks. 2) Check selected SIM card has active SMS recharge. 3) On Xiaomi/MIUI/Vivo/Realme, enable 'Send SMS in background' in Other Permissions."
        } else ""

        return "$baseError$radioDetail$advice"
    }

    companion object {
        private const val TAG = "SmsStatusReceiver"
    }
}
