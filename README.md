# OTP Application

An Android app that turns a phone into an **OTP SMS gateway**. Your backend sends a Firebase Cloud Messaging (FCM) push to the phone, and the app sends the OTP to the user as a normal SMS from the phone's own SIM.

```
Your server ──FCM push──▶ Android phone (this app) ──SMS──▶ User's phone
```

## Features

- Sends an OTP SMS for every FCM push it receives, including when the app is in the background or closed.
- A foreground service ("OTP gateway is running") keeps the app from being frozen by Realme, Oppo, Xiaomi, Vivo and similar phones, and restarts after a reboot.
- Dual-SIM support: choose SIM 1, SIM 2 or Auto.
- If the first send fails, it retries automatically with a different number format and the other SIM.
- Tracks sent, delivered and failed messages, with an activity log of recent messages.
- Lets you send a test SMS from inside the app.
- Can be set as the default SMS app to get around manufacturer limits on background SMS.

## Requirements

- Android 7.0 (API 24) or newer, with a SIM card that can send SMS
- A Firebase project with Cloud Messaging turned on
- Android Studio (recent version) with JDK 11+

## Setup

1. Clone the repo:
   ```bash
   git clone https://github.com/Prabhash05Shankar/OtpApplication.git
   ```
2. In the Firebase console, add an Android app with package name `com.otpapplication`. Download its `google-services.json` and replace `app/google-services.json` with it.
3. Open the project in Android Studio and run it on a real phone. SMS sending doesn't work on emulators.
4. In the app, grant the **SMS**, **Phone** and **Notifications** permissions, and allow **unrestricted battery**.
5. On Realme, Oppo, Xiaomi or Vivo phones, also go to **Settings → Apps → OTP Application** and:
   - turn on **Auto launch** (Autostart)
   - allow background activity

   Without this, pushes may only be handled when you open the app.
6. Get the device's FCM token from Logcat (tag `MainActivity`, "Firebase token generated successfully"), and store it on your server.

## Sending an OTP from your server

Send a **data-only** message with **high priority** to the device token. Don't include a `notification` block. If you do, Android only shows a notification and the app never sees the message while it's in the background.

```json
{
  "message": {
    "token": "<device FCM token>",
    "android": { "priority": "high" },
    "data": {
      "appName": "MyApp",
      "phoneNumber": "9876543210",
      "otp": "123456"
    }
  }
}
```

The fields are:

| Field         | Required | Also accepted as                                                  |
|---------------|----------|-------------------------------------------------------------------|
| `phoneNumber` | yes      | `phone_number`, `phone`, `mobile`, `mobile_number`, `number`, `recipient` |
| `otp`         | yes      | `code`, `otp_code`, `pin`, `verification_code`                    |
| `appName`     | no       | `app_name`, `app`, `application_name`                             |

A 10-digit Indian mobile number is sent as `+91XXXXXXXXXX`. Numbers that start with `+` are sent as they are.

The user receives:

```
MyApp: Your OTP for registration is 123456. Valid for 10 mins. Do not share this code.
```

### Example: Firebase Admin SDK (Node.js)

```js
await admin.messaging().send({
  token: deviceToken,
  android: { priority: "high" },
  data: { appName: "MyApp", phoneNumber: "9876543210", otp: "123456" },
});
```

## Project structure

```
app/src/main/java/com/otpapplication/
├── MainActivity.kt                # Main screen and permission setup
├── MyFirebaseMessagingService.kt  # Receives FCM pushes and reads the OTP request
├── SmsSender.kt                   # Formats numbers, picks the SIM, sends the SMS, retries
├── SmsStatusReceiver.kt           # Records sent and delivered status
├── SmsHistoryManager.kt           # Stores the history, stats, token and SIM choice
├── GatewayService.kt              # Foreground service that keeps the app running in the background
├── BootReceiver.kt                # Restarts the service after reboot or app update
└── SmsDeliverReceiver.kt, MmsReceiver.kt, HeadlessSmsSendService.kt,
    ComposeSmsActivity.kt          # Needed so the app can be the default SMS app
```

## Troubleshooting

| Problem | What to do |
|---|---|
| Pushes are only handled after opening the app | Send data-only pushes with high priority. Turn on Auto launch and background activity. Check that the "OTP gateway is running" notification is showing. Don't force-stop the app. |
| SMS shows **Failed** | Pick the SIM that has an SMS pack. On Xiaomi, Vivo and Oppo phones, allow SMS in the phone's own permission screen, or set the app as the default SMS app. |
| Nothing happens at all | Run `adb logcat -s MyFirebaseMsgService SmsSender`. If `FCM message received` never appears, the push isn't reaching the phone: check the token and the payload format. |
