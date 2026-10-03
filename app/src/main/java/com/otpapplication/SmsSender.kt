package com.otpapplication

import android.Manifest
import android.app.AppOpsManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.UUID

object SmsSender {
    const val ACTION_SMS_SENT = "com.otpapplication.SMS_SENT"
    const val ACTION_SMS_DELIVERED = "com.otpapplication.SMS_DELIVERED"
    const val EXTRA_RECORD_ID = "extra_record_id"
    const val EXTRA_PHONE_NUMBER = "extra_phone_number"
    const val EXTRA_RAW_PHONE = "extra_raw_phone"
    const val EXTRA_APP_NAME = "extra_app_name"
    const val EXTRA_OTP = "extra_otp"
    const val EXTRA_ATTEMPT = "extra_attempt"
    private const val TAG = "SmsSender"

    sealed class SendResult {
        data class Success(val recordId: String, val formattedPhone: String) : SendResult()
        data class Failure(val error: String) : SendResult()
    }

    /**
     * Builds standard registration OTP template message (concise to fit within a single 160-char SMS).
     */
    fun buildRegistrationOtpMessage(appName: String, otp: String): String {
        val cleanAppName = appName.trim().ifBlank { "Registration Service" }
        return "$cleanAppName: Your OTP for registration is $otp. Valid for 10 mins. Do not share this code."
    }

    /**
     * Cleans and normalizes phone number:
     * - Strips non-digit formatting characters.
     * - 10-digit Indian numbers starting with 6-9 are prefixed with +91 for standard routing.
     * - Preserves leading '+' for international E.164 formats.
     */
    fun cleanAndFormatPhoneNumber(phone: String, defaultCountryCode: String = "+91"): String {
        val trimmed = phone.trim()
        val digits = trimmed.replace("[^0-9]".toRegex(), "")

        if (trimmed.startsWith("+")) {
            return "+$digits"
        }

        if (digits.length == 10 && digits.matches("^[6-9][0-9]{9}$".toRegex())) {
            val prefix = if (defaultCountryCode.startsWith("+")) defaultCountryCode else "+$defaultCountryCode"
            return "$prefix$digits"
        }

        if (digits.length == 11 && digits.startsWith("0") && digits.substring(1).matches("^[6-9][0-9]{9}$".toRegex())) {
            val prefix = if (defaultCountryCode.startsWith("+")) defaultCountryCode else "+$defaultCountryCode"
            return "$prefix${digits.substring(1)}"
        }

        if (digits.length == 12 && digits.startsWith("91")) {
            return "+$digits"
        }

        return if (digits.isNotBlank()) "+$digits" else ""
    }

    /**
     * Extracts raw 10-digit Indian mobile number without + or country code.
     */
    fun getRawDigitsPhoneNumber(phone: String): String {
        val digits = phone.trim().replace("[^0-9]".toRegex(), "")
        if (digits.length == 12 && digits.startsWith("91")) {
            return digits.substring(2)
        }
        if (digits.length == 11 && digits.startsWith("0")) {
            return digits.substring(1)
        }
        return digits
    }

    /**
     * Checks if the device's AppOps table allows OP_SEND_SMS (important for Xiaomi/MIUI, Vivo, Samsung).
     */
    fun checkSmsAppOp(context: Context): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return true
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_SEND_SMS, android.os.Process.myUid(), context.packageName)
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(AppOpsManager.OPSTR_SEND_SMS, android.os.Process.myUid(), context.packageName)
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            true
        }
    }

    /**
     * Returns the list of active SIM subscriptions.
     */
    fun getActiveSimCards(context: Context): List<SubscriptionInfo> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }
        return try {
            val subManager = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
            subManager?.activeSubscriptionInfoList ?: emptyList()
        } catch (e: Exception) {
            Log.w(TAG, "Error getting active SIM list: ${e.message}")
            emptyList()
        }
    }

    /**
     * Obtains the appropriate SmsManager instance for the target SIM subscription.
     */
    fun getSmsManager(context: Context, explicitSubId: Int = -1): SmsManager {
        val targetSubId = if (explicitSubId != -1) {
            explicitSubId
        } else {
            SmsHistoryManager.getSelectedSubscriptionId(context)
        }

        if (targetSubId != -1 && targetSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
            Log.d(TAG, "Creating SmsManager for explicit subscription ID: $targetSubId")
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java).createForSubscriptionId(targetSubId)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getSmsManagerForSubscriptionId(targetSubId)
            }
        }

        Log.d(TAG, "Using platform default SmsManager.getDefault()")
        @Suppress("DEPRECATION")
        return SmsManager.getDefault()
    }

    /**
     * Validates and dispatches OTP SMS.
     */
    fun processAndSendOtp(
        context: Context,
        appName: String,
        phoneNumber: String,
        otp: String,
        explicitSubId: Int = -1
    ): SendResult {
        val recordId = UUID.randomUUID().toString()
        val cleanAppName = appName.trim().ifBlank { "Registration Service" }
        val formattedPhone = cleanAndFormatPhoneNumber(phoneNumber)
        val cleanOtp = otp.trim()

        Log.d(TAG, "Processing OTP: App='$cleanAppName', RawPhone='$phoneNumber', FormattedPhone='$formattedPhone', OTP='$cleanOtp'")

        // 1. Record incoming request in stats
        SmsHistoryManager.incrementReceived(context)

        // 2. Validate phone number
        if (formattedPhone.length < 6) {
            val errMsg = "Invalid destination phone number: '$phoneNumber'"
            Log.e(TAG, errMsg)
            SmsHistoryManager.incrementFailed(context)
            SmsHistoryManager.addRecord(
                context,
                SmsRecord(
                    id = recordId,
                    appName = cleanAppName,
                    phoneNumber = phoneNumber.ifBlank { "Unknown" },
                    otp = cleanOtp,
                    message = "Failed: Invalid phone number",
                    status = "FAILED",
                    details = errMsg
                )
            )
            return SendResult.Failure(errMsg)
        }

        // 3. Validate OTP
        if (cleanOtp.isBlank()) {
            val errMsg = "Missing or empty OTP in request"
            Log.e(TAG, errMsg)
            SmsHistoryManager.incrementFailed(context)
            SmsHistoryManager.addRecord(
                context,
                SmsRecord(
                    id = recordId,
                    appName = cleanAppName,
                    phoneNumber = formattedPhone,
                    otp = "",
                    message = "Failed: Missing OTP",
                    status = "FAILED",
                    details = errMsg
                )
            )
            return SendResult.Failure(errMsg)
        }

        val message = buildRegistrationOtpMessage(cleanAppName, cleanOtp)

        // 4. Check SEND_SMS Permission
        val hasSmsPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasSmsPermission) {
            val errMsg = "SEND_SMS permission is not granted on this device. Open App Settings to grant SMS permission."
            Log.e(TAG, errMsg)
            SmsHistoryManager.incrementFailed(context)
            SmsHistoryManager.addRecord(
                context,
                SmsRecord(
                    id = recordId,
                    appName = cleanAppName,
                    phoneNumber = formattedPhone,
                    otp = cleanOtp,
                    message = message,
                    status = "FAILED",
                    details = errMsg
                )
            )
            return SendResult.Failure(errMsg)
        }

        // 5. Add record with initial SENDING state
        SmsHistoryManager.addRecord(
            context,
            SmsRecord(
                id = recordId,
                appName = cleanAppName,
                phoneNumber = formattedPhone,
                otp = cleanOtp,
                message = message,
                status = "SENDING",
                details = "Submitting to cellular network for $formattedPhone..."
            )
        )

        val success = dispatchSmsInternal(
            context = context,
            recordId = recordId,
            appName = cleanAppName,
            targetPhone = formattedPhone,
            rawPhone = phoneNumber,
            otp = cleanOtp,
            subId = explicitSubId,
            attempt = 1
        )

        return if (success) {
            SendResult.Success(recordId, formattedPhone)
        } else {
            SendResult.Failure("Failed to dispatch SMS through radio layer")
        }
    }

    fun dispatchSmsInternal(
        context: Context,
        recordId: String,
        appName: String,
        targetPhone: String,
        rawPhone: String,
        otp: String,
        subId: Int,
        attempt: Int
    ): Boolean {
        return try {
            val message = buildRegistrationOtpMessage(appName, otp)
            val pendingIntentFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }

            val sentIntent = PendingIntent.getBroadcast(
                context,
                recordId.hashCode() + attempt,
                Intent(ACTION_SMS_SENT).apply {
                    setPackage(context.packageName)
                    putExtra(EXTRA_RECORD_ID, recordId)
                    putExtra(EXTRA_PHONE_NUMBER, targetPhone)
                    putExtra(EXTRA_RAW_PHONE, rawPhone)
                    putExtra(EXTRA_APP_NAME, appName)
                    putExtra(EXTRA_OTP, otp)
                    putExtra(EXTRA_ATTEMPT, attempt)
                },
                pendingIntentFlags
            )

            val smsManager = getSmsManager(context, subId)
            val parts = smsManager.divideMessage(message)

            // Pass null for deliveryIntent by default to avoid carrier TP-SRR rejection
            if (parts.size > 1) {
                val sentIntents = ArrayList<PendingIntent>(parts.size)
                for (i in parts.indices) {
                    sentIntents.add(sentIntent)
                }
                smsManager.sendMultipartTextMessage(targetPhone, null, parts, sentIntents, null)
            } else {
                smsManager.sendTextMessage(targetPhone, null, message, sentIntent, null)
            }

            Log.d(TAG, "dispatchSmsInternal (Attempt $attempt) successful for $targetPhone (subId: $subId)")
            true
        } catch (e: Exception) {
            val errMsg = "Failed to dispatch SMS: ${e.localizedMessage ?: e.message}"
            Log.e(TAG, errMsg, e)
            SmsHistoryManager.markAsFailed(context, recordId, errMsg)
            false
        }
    }

    /**
     * Automatic failover retry if attempt 1 fails:
     * - Tries alternate phone number formatting (raw 10 digits vs +91 format).
     * - Tries alternate SIM card if Dual SIM is present.
     * - Uses platform default SmsManager.
     */
    fun retryWithFailover(
        context: Context,
        recordId: String,
        appName: String,
        rawPhone: String,
        otp: String
    ) {
        val rawDigits = getRawDigitsPhoneNumber(rawPhone)
        val activeSims = getActiveSimCards(context)
        val currentSelectedSubId = SmsHistoryManager.getSelectedSubscriptionId(context)

        // Find alternate SIM if dual SIM
        val altSubId = if (activeSims.size > 1) {
            val otherSim = activeSims.firstOrNull { it.subscriptionId != currentSelectedSubId }
            otherSim?.subscriptionId ?: -1
        } else {
            -1
        }

        // Alternate phone formatting: if raw digits, try raw digits; if international, try raw digits
        val alternateTargetPhone = if (rawDigits.length == 10) rawDigits else "+91$rawDigits"

        Log.d(TAG, "Failover attempt 2 executing: targetPhone='$alternateTargetPhone', subId=$altSubId")
        dispatchSmsInternal(
            context = context,
            recordId = recordId,
            appName = appName,
            targetPhone = alternateTargetPhone,
            rawPhone = rawPhone,
            otp = otp,
            subId = altSubId,
            attempt = 2
        )
    }
}
