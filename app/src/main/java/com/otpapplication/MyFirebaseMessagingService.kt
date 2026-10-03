package com.otpapplication

import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONObject
import java.util.Locale

class MyFirebaseMessagingService : FirebaseMessagingService() {

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "Firebase registration token refreshed: $token")
        SmsHistoryManager.saveToken(this, token)
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        Log.d(TAG, "FCM message received from: ${remoteMessage.from}")

        val data = remoteMessage.data
        val notification = remoteMessage.notification

        Log.d(TAG, "FCM data payload: $data")
        Log.d(TAG, "FCM notification: title='${notification?.title}', body='${notification?.body}'")

        val extracted = extractOtpRequest(data, notification?.body)
        if (extracted != null) {
            Log.d(TAG, "Extracted OTP request: App='${extracted.appName}', Phone='${extracted.phoneNumber}', OTP='${extracted.otp}'")
            SmsSender.processAndSendOtp(
                context = this,
                appName = extracted.appName,
                phoneNumber = extracted.phoneNumber,
                otp = extracted.otp
            )
        } else {
            Log.e(TAG, "Unable to extract required OTP parameters from FCM payload")
            SmsHistoryManager.incrementReceived(this)
            SmsHistoryManager.incrementFailed(this)
            SmsHistoryManager.addRecord(
                context = this,
                record = SmsRecord(
                    appName = data["appName"] ?: data["app_name"] ?: "Unknown Service",
                    phoneNumber = data["phoneNumber"] ?: data["phone_number"] ?: data["phone"] ?: "Missing Number",
                    otp = data["otp"] ?: data["code"] ?: "",
                    message = "Failed: Missing phone number or OTP in message payload",
                    status = "FAILED",
                    details = "Payload must provide 'phoneNumber' and 'otp'. Received data: $data"
                )
            )
        }
    }

    data class ExtractedOtpRequest(
        val appName: String,
        val phoneNumber: String,
        val otp: String
    )

    private fun extractOtpRequest(data: Map<String, String>, notificationBody: String?): ExtractedOtpRequest? {
        val lowerData = data.mapKeys { it.key.lowercase(Locale.ROOT).trim() }

        var appName = lowerData["appname"]
            ?: lowerData["app_name"]
            ?: lowerData["applicationname"]
            ?: lowerData["application_name"]
            ?: lowerData["app"]

        var phoneNumber = lowerData["phonenumber"]
            ?: lowerData["phone_number"]
            ?: lowerData["phone"]
            ?: lowerData["mobile"]
            ?: lowerData["mobilenumber"]
            ?: lowerData["mobile_number"]
            ?: lowerData["number"]
            ?: lowerData["recipient"]

        var otp = lowerData["otp"]
            ?: lowerData["code"]
            ?: lowerData["otpcode"]
            ?: lowerData["otp_code"]
            ?: lowerData["pin"]
            ?: lowerData["verificationcode"]
            ?: lowerData["verification_code"]

        // If phone or otp is missing in key-value data, check if raw JSON was sent in message/body/data/notificationBody
        if (phoneNumber.isNullOrBlank() || otp.isNullOrBlank()) {
            val potentialJsonStrings = listOfNotNull(
                data["message"],
                data["body"],
                data["data"],
                data["payload"],
                notificationBody
            )
            for (raw in potentialJsonStrings) {
                val trimmed = raw.trim()
                if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                    try {
                        val json = JSONObject(trimmed)
                        if (appName.isNullOrBlank()) {
                            appName = json.optString("appName", json.optString("app_name", json.optString("app", "")))
                        }
                        if (phoneNumber.isNullOrBlank()) {
                            phoneNumber = json.optString("phoneNumber", json.optString("phone_number", json.optString("phone", json.optString("mobile", ""))))
                        }
                        if (otp.isNullOrBlank()) {
                            otp = json.optString("otp", json.optString("code", json.optString("pin", "")))
                        }
                        if (!phoneNumber.isNullOrBlank() && !otp.isNullOrBlank()) {
                            break
                        }
                    } catch (_: Exception) {
                        // ignore JSON parse exceptions
                    }
                }
            }
        }

        if (phoneNumber.isNullOrBlank() || otp.isNullOrBlank()) {
            return null
        }

        return ExtractedOtpRequest(
            appName = if (!appName.isNullOrBlank()) appName else "Registration Service",
            phoneNumber = phoneNumber,
            otp = otp
        )
    }

    companion object {
        private const val TAG = "MyFirebaseMsgService"
    }
}
