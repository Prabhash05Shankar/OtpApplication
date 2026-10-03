package com.otpapplication

import android.Manifest
import android.app.role.RoleManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.provider.Telephony
import android.telephony.SubscriptionInfo
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.otpapplication.ui.theme.OtpApplicationTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        SmsHistoryManager.init(this)
        fetchFirebaseToken(this, showToast = false)

        setContent {
            OtpApplicationTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    MainScreen(modifier = Modifier.padding(innerPadding))
                }
            }
        }
    }
}

@Composable
fun MainScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val lifecycleOwner = LocalLifecycleOwner.current

    // State flows from SmsHistoryManager
    val history by SmsHistoryManager.historyFlow.collectAsState()
    val stats by SmsHistoryManager.statsFlow.collectAsState()
    val token by SmsHistoryManager.tokenFlow.collectAsState()
    val selectedSimSubId by SmsHistoryManager.selectedSimFlow.collectAsState()

    // Permissions and System State
    var hasSmsPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
        )
    }

    var hasPhoneStatePermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        )
    }

    var hasNotificationPermission by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        )
    }

    var isBatteryOptimizationIgnored by remember {
        mutableStateOf(isIgnoringBatteryOptimizations(context))
    }

    var isDefaultSms by remember {
        mutableStateOf(isDefaultSmsApp(context))
    }

    var isAppOpsAllowed by remember {
        mutableStateOf(SmsSender.checkSmsAppOp(context))
    }

    var activeSimCards by remember {
        mutableStateOf(SmsSender.getActiveSimCards(context))
    }

    // Refresh state when activity resumes
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasSmsPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
                hasPhoneStatePermission = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
                hasNotificationPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                } else {
                    true
                }
                isBatteryOptimizationIgnored = isIgnoringBatteryOptimizations(context)
                isDefaultSms = isDefaultSmsApp(context)
                isAppOpsAllowed = SmsSender.checkSmsAppOp(context)
                activeSimCards = SmsSender.getActiveSimCards(context)
                SmsHistoryManager.refresh(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Auto-fetch or generate Firebase Token on start if not already valid
    LaunchedEffect(Unit) {
        val currentToken = SmsHistoryManager.getToken(context)
        if (currentToken.isBlank() ||
            currentToken == "No token generated yet" ||
            currentToken.startsWith("Failed") ||
            currentToken.startsWith("Error")
        ) {
            fetchFirebaseToken(context, showToast = false)
        }
    }

    // Permission launcher for SMS, Phone State and Notifications
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        hasSmsPermission = permissions[Manifest.permission.SEND_SMS] ?: hasSmsPermission
        hasPhoneStatePermission = permissions[Manifest.permission.READ_PHONE_STATE] ?: hasPhoneStatePermission
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasNotificationPermission = permissions[Manifest.permission.POST_NOTIFICATIONS] ?: hasNotificationPermission
        }
        activeSimCards = SmsSender.getActiveSimCards(context)
    }

    // Default SMS Role launcher
    val defaultSmsRoleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        isDefaultSms = isDefaultSmsApp(context)
        if (isDefaultSms) {
            Toast.makeText(context, "App set as Default SMS handler! Restrictions removed.", Toast.LENGTH_SHORT).show()
        }
    }

    // UI Dialog states
    var showTestDialog by remember { mutableStateOf(false) }
    var showResetConfirmDialog by remember { mutableStateOf(false) }
    var showClearHistoryConfirmDialog by remember { mutableStateOf(false) }
    var selectedFilter by remember { mutableStateOf("ALL") }

    val filteredHistory = remember(history, selectedFilter) {
        when (selectedFilter) {
            "DELIVERED" -> history.filter { it.status == "DELIVERED" }
            "SENT" -> history.filter { it.status == "SENT" }
            "FAILED" -> history.filter { it.status == "FAILED" }
            else -> history
        }
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Spacer(modifier = Modifier.height(8.dp))
                HeaderSection(isReady = hasSmsPermission)
            }

            // Default SMS App Card (Allows 100% bypass of manufacturer background SMS blocks)
            if (!isDefaultSms) {
                item {
                    DefaultSmsAppCard(
                        onSetDefaultSms = {
                            requestDefaultSmsRole(context) { intent ->
                                defaultSmsRoleLauncher.launch(intent)
                            }
                        }
                    )
                }
            }

            // Permissions Section
            if (!hasSmsPermission || !hasNotificationPermission || !hasPhoneStatePermission || !isBatteryOptimizationIgnored) {
                item {
                    PermissionsCard(
                        hasSmsPermission = hasSmsPermission,
                        hasNotificationPermission = hasNotificationPermission,
                        hasPhoneStatePermission = hasPhoneStatePermission,
                        isBatteryOptimizationIgnored = isBatteryOptimizationIgnored,
                        onRequestPermissions = {
                            val perms = mutableListOf(
                                Manifest.permission.SEND_SMS,
                                Manifest.permission.READ_PHONE_STATE
                            )
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                perms.add(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            permissionLauncher.launch(perms.toTypedArray())
                        },
                        onOpenSettings = {
                            openAppSettings(context)
                        },
                        onRequestBatteryOptimization = {
                            requestIgnoreBatteryOptimizations(context)
                        }
                    )
                }
            }

            // SIM Card Selector (Crucial for Dual-SIM devices)
            if (activeSimCards.isNotEmpty()) {
                item {
                    SimCardSelectorCard(
                        activeSimCards = activeSimCards,
                        selectedSubId = selectedSimSubId,
                        onSelectSim = { subId ->
                            SmsHistoryManager.setSelectedSubscriptionId(context, subId)
                        }
                    )
                }
            }

            // Troubleshooting Guide for SMS dispatch
            item {
                SmsTroubleshootingCard(
                    onOpenOemPermissions = { openOemPermissions(context) }
                )
            }

            // FCM Token Card
            item {
                FirebaseTokenCard(
                    token = token,
                    onGenerateToken = {
                        fetchFirebaseToken(context, showToast = true)
                    }
                )
            }

            // Stats Dashboard
            item {
                StatsDashboardCard(
                    stats = stats,
                    onResetStats = { showResetConfirmDialog = true },
                    onSendTest = { showTestDialog = true }
                )
            }

            // Filter Chips and History Header
            item {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Activity Log (${filteredHistory.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        if (history.isNotEmpty()) {
                            TextButton(onClick = { showClearHistoryConfirmDialog = true }) {
                                Text("Clear Logs", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = selectedFilter == "ALL",
                            onClick = { selectedFilter = "ALL" },
                            label = { Text("All (${history.size})") }
                        )
                        FilterChip(
                            selected = selectedFilter == "DELIVERED",
                            onClick = { selectedFilter = "DELIVERED" },
                            label = { Text("Delivered (${stats.smsDelivered})") }
                        )
                        FilterChip(
                            selected = selectedFilter == "SENT",
                            onClick = { selectedFilter = "SENT" },
                            label = { Text("Sent (${stats.smsSent})") }
                        )
                        FilterChip(
                            selected = selectedFilter == "FAILED",
                            onClick = { selectedFilter = "FAILED" },
                            label = { Text("Failed (${stats.smsFailed})") }
                        )
                    }
                }
            }

            // Activity History List
            if (filteredHistory.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (history.isEmpty()) "No SMS requests received yet.\nSend an FCM notification to begin." else "No records matching this filter.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.outline,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                items(filteredHistory, key = { it.id }) { record ->
                    HistoryItemCard(record = record)
                }
            }

            item {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    // Dialog: Test SMS
    if (showTestDialog) {
        TestSmsDialog(
            activeSimCards = activeSimCards,
            currentSelectedSubId = selectedSimSubId,
            onDismiss = { showTestDialog = false },
            onSend = { appName, phone, otp, simSubId ->
                showTestDialog = false
                val result = SmsSender.processAndSendOtp(context, appName, phone, otp, simSubId)
                when (result) {
                    is SmsSender.SendResult.Success -> {
                        Toast.makeText(context, "SMS dispatched to ${result.formattedPhone}", Toast.LENGTH_SHORT).show()
                    }
                    is SmsSender.SendResult.Failure -> {
                        Toast.makeText(context, "Failed: ${result.error}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        )
    }

    // Dialog: Confirm Reset Stats
    if (showResetConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showResetConfirmDialog = false },
            title = { Text("Reset Counters") },
            text = { Text("Are you sure you want to reset all received and delivered counters to 0?") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        SmsHistoryManager.resetStats(context)
                        showResetConfirmDialog = false
                    }
                ) {
                    Text("Reset")
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirmDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Dialog: Confirm Clear History
    if (showClearHistoryConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearHistoryConfirmDialog = false },
            title = { Text("Clear Activity History") },
            text = { Text("Are you sure you want to delete all activity logs from history?") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        SmsHistoryManager.clearHistory(context)
                        showClearHistoryConfirmDialog = false
                    }
                ) {
                    Text("Clear All")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearHistoryConfirmDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
fun HeaderSection(isReady: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(
                text = "OTP Forwarding Service",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "FCM to SMS Gateway",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline
            )
        }

        Surface(
            color = if (isReady) Color(0xFFE8F5E9) else Color(0xFFFFEBEE),
            shape = RoundedCornerShape(16.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (isReady) Color(0xFF2E7D32) else Color(0xFFC62828))
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isReady) "READY" else "DISABLED",
                    color = if (isReady) Color(0xFF2E7D32) else Color(0xFFC62828),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
fun DefaultSmsAppCard(onSetDefaultSms: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFE8EAF6)),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = "⚡ Reliable SMS Delivery Mode",
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleSmall,
                color = Color(0xFF283593)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "If your phone (e.g. Xiaomi, Vivo, Samsung) blocks background SMS sending, setting this app as your Default SMS App bypasses all manufacturer restrictions and guarantees delivery just like the built-in SMS app.",
                fontSize = 12.sp,
                color = Color(0xFF1A237E),
                lineHeight = 16.sp
            )
            Spacer(modifier = Modifier.height(8.dp))
            Button(
                onClick = onSetDefaultSms,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3949AB))
            ) {
                Text("Set as Default SMS App (Recommended)", fontSize = 12.sp)
            }
        }
    }
}

@Composable
fun SimCardSelectorCard(
    activeSimCards: List<SubscriptionInfo>,
    selectedSubId: Int,
    onSelectSim: (Int) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFEDE7F6)),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = "Active SIM Routing (Dual SIM)",
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleSmall,
                color = Color(0xFF4527A0)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Select which SIM card to dispatch SMS from (ensure selected SIM has active SMS pack):",
                fontSize = 11.sp,
                color = Color.DarkGray
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = selectedSubId == -1,
                    onClick = { onSelectSim(-1) },
                    label = { Text("Auto", fontSize = 11.sp) }
                )
                activeSimCards.forEachIndexed { index, info ->
                    val simLabel = "SIM ${index + 1}: ${info.displayName ?: info.carrierName ?: "Carrier"}"
                    FilterChip(
                        selected = selectedSubId == info.subscriptionId,
                        onClick = { onSelectSim(info.subscriptionId) },
                        label = { Text(simLabel, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }
        }
    }
}

@Composable
fun PermissionsCard(
    hasSmsPermission: Boolean,
    hasNotificationPermission: Boolean,
    hasPhoneStatePermission: Boolean,
    isBatteryOptimizationIgnored: Boolean,
    onRequestPermissions: () -> Unit,
    onOpenSettings: () -> Unit,
    onRequestBatteryOptimization: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF8E1)),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = "Permissions & System Setup",
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleSmall,
                color = Color(0xFFE65100)
            )

            Spacer(modifier = Modifier.height(6.dp))

            PermissionStatusRow(
                label = "SMS Send Permission",
                isGranted = hasSmsPermission,
                requiredReason = "Required to dispatch OTP messages"
            )

            Spacer(modifier = Modifier.height(4.dp))
            PermissionStatusRow(
                label = "SIM & Dual-SIM Detection",
                isGranted = hasPhoneStatePermission,
                requiredReason = "Detects active SIM card on Dual SIM phones"
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Spacer(modifier = Modifier.height(4.dp))
                PermissionStatusRow(
                    label = "Post Notifications",
                    isGranted = hasNotificationPermission,
                    requiredReason = "Required for FCM alerts"
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            PermissionStatusRow(
                label = "Background Battery Unrestricted",
                isGranted = isBatteryOptimizationIgnored,
                requiredReason = "Ensures background SMS processing"
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!hasSmsPermission || !hasNotificationPermission || !hasPhoneStatePermission) {
                    Button(
                        onClick = onRequestPermissions,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE65100))
                    ) {
                        Text("Grant Permissions", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("App Settings", fontSize = 12.sp)
                    }
                } else if (!isBatteryOptimizationIgnored) {
                    Button(
                        onClick = onRequestBatteryOptimization,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE65100))
                    ) {
                        Text("Disable Battery Optimization", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun SmsTroubleshootingCard(onOpenOemPermissions: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFF1F8E9)),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Fixing 'Generic SMS dispatch failure'?",
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = Color(0xFF2E7D32)
                )
                Text(
                    text = if (expanded) "Hide ▲" else "Troubleshoot Guide ▼",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF2E7D32)
                )
            }

            if (expanded) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Why SMS works in SMS app but fails here:\n\n" +
                            "1. Carrier Status Report Rejection: Standard SMS apps disable delivery reports by default. We have now disabled delivery report flags so carrier SMSCs won't reject the message.\n\n" +
                            "2. Dual SIM Routing: The default SMS app might be using SIM 2, while Android gave this app SIM 1. Use the SIM card selector above to choose your active SIM with SMS balance.\n\n" +
                            "3. Xiaomi / MIUI / Vivo / Oppo / Realme: By default, these ROMs block background SMS for third-party apps even if permission is granted.",
                    fontSize = 12.sp,
                    color = Color(0xFF1B5E20),
                    lineHeight = 17.sp
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = onOpenOemPermissions,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
                ) {
                    Text("Open Device Other Permissions (MIUI/Vivo/Oppo)", fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
fun PermissionStatusRow(label: String, isGranted: Boolean, requiredReason: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text(text = requiredReason, fontSize = 11.sp, color = Color.Gray)
        }
        Text(
            text = if (isGranted) "✓ Granted" else "✗ Missing",
            color = if (isGranted) Color(0xFF2E7D32) else Color(0xFFC62828),
            fontWeight = FontWeight.Bold,
            fontSize = 12.sp
        )
    }
}

@Composable
fun FirebaseTokenCard(
    token: String,
    onGenerateToken: () -> Unit
) {
    val context = LocalContext.current
    val isGenerating = token == "Generating token..." || token == "Fetching token..."
    val isNotGenerated = token.isBlank() ||
            token == "No token generated yet" ||
            token.startsWith("Failed") ||
            token.startsWith("Error") ||
            token.startsWith("Token error")

    val isReady = !isGenerating && !isNotGenerated

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isReady) {
                MaterialTheme.colorScheme.surfaceVariant
            } else if (isGenerating) {
                Color(0xFFE3F2FD)
            } else {
                Color(0xFFFFF3E0)
            }
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Firebase Device Token",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )

                Surface(
                    color = if (isReady) Color(0xFFE8F5E9) else if (isGenerating) Color(0xFFE1F5FE) else Color(0xFFFFEBEE),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = if (isReady) "ACTIVE" else if (isGenerating) "GENERATING" else "NOT GENERATED",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        color = if (isReady) Color(0xFF2E7D32) else if (isGenerating) Color(0xFF0277BD) else Color(0xFFC62828),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (isReady) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = token,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            copyToClipboard(context, "Firebase Token", token)
                            Toast.makeText(context, "Token copied to clipboard!", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Copy Token", fontSize = 12.sp)
                    }

                    OutlinedButton(
                        onClick = {
                            shareToken(context, token)
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Share Token", fontSize = 12.sp)
                    }

                    TextButton(onClick = onGenerateToken) {
                        Text("Refresh", fontSize = 12.sp)
                    }
                }
            } else {
                Text(
                    text = if (isGenerating) {
                        "Connecting to Firebase Cloud Messaging to generate your device token. Please ensure your device is connected to the internet."
                    } else if (token.startsWith("Failed") || token.startsWith("Error")) {
                        token
                    } else {
                        "Token has not been generated yet. Tap the button below to generate your FCM registration token immediately."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isGenerating) Color(0xFF0277BD) else if (token.startsWith("Failed") || token.startsWith("Error")) Color(0xFFC62828) else Color(0xFFE65100)
                )

                Spacer(modifier = Modifier.height(10.dp))

                Button(
                    onClick = onGenerateToken,
                    enabled = !isGenerating,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isGenerating) Color.Gray else Color(0xFFE65100)
                    )
                ) {
                    Text(
                        text = if (isGenerating) "Generating Token..." else "Generate Token Now",
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Payload format: { appName: \"App\", phoneNumber: \"+1234567890\", otp: \"123456\" }",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.outline
            )
        }
    }
}

@Composable
fun StatsDashboardCard(
    stats: SmsStats,
    onResetStats: () -> Unit,
    onSendTest: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "SMS Dispatch Metrics",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Row {
                    TextButton(onClick = onSendTest) {
                        Text("Send Test SMS", fontSize = 12.sp)
                    }
                    TextButton(onClick = onResetStats) {
                        Text("Reset", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MetricBox(
                    label = "Requests",
                    value = stats.requestsReceived.toString(),
                    color = Color(0xFF1976D2),
                    modifier = Modifier.weight(1f)
                )
                MetricBox(
                    label = "Delivered",
                    value = stats.smsDelivered.toString(),
                    color = Color(0xFF2E7D32),
                    modifier = Modifier.weight(1f)
                )
                MetricBox(
                    label = "Sent",
                    value = stats.smsSent.toString(),
                    color = Color(0xFFF57C00),
                    modifier = Modifier.weight(1f)
                )
                MetricBox(
                    label = "Failed",
                    value = stats.smsFailed.toString(),
                    color = Color(0xFFC62828),
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
fun MetricBox(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = color.copy(alpha = 0.1f)
    ) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 20.sp,
                color = color
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = color
            )
        }
    }
}

@Composable
fun HistoryItemCard(record: SmsRecord) {
    val context = LocalContext.current
    val dateFormat = remember { SimpleDateFormat("MMM dd, HH:mm:ss", Locale.getDefault()) }

    val (badgeBg, badgeTextColor) = when (record.status) {
        "DELIVERED" -> Color(0xFFE8F5E9) to Color(0xFF2E7D32)
        "SENT" -> Color(0xFFFFF3E0) to Color(0xFFE65100)
        "SENDING" -> Color(0xFFE1F5FE) to Color(0xFF0277BD)
        "FAILED" -> Color(0xFFFFEBEE) to Color(0xFFC62828)
        else -> Color(0xFFEEEEEE) to Color(0xFF616161)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                copyToClipboard(context, "SMS Details", "${record.phoneNumber}: ${record.message}")
                Toast.makeText(context, "Copied details to clipboard", Toast.LENGTH_SHORT).show()
            },
        shape = RoundedCornerShape(10.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = record.phoneNumber,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            text = record.appName,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }

                Surface(
                    color = badgeBg,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = record.status,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        color = badgeTextColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = record.message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )

            if (record.details.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Details: ${record.details}",
                    fontSize = 11.sp,
                    color = if (record.status == "FAILED") Color(0xFFC62828) else Color(0xFF616161)
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = dateFormat.format(Date(record.timestamp)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline
            )
        }
    }
}

@Composable
fun TestSmsDialog(
    activeSimCards: List<SubscriptionInfo>,
    currentSelectedSubId: Int,
    onDismiss: () -> Unit,
    onSend: (appName: String, phone: String, otp: String, simSubId: Int) -> Unit
) {
    var appName by remember { mutableStateOf("My Registration App") }
    var phoneNumber by remember { mutableStateOf("8233985289") }
    var otp by remember { mutableStateOf(Random.nextInt(100000, 999999).toString()) }
    var chosenSubId by remember { mutableStateOf(currentSelectedSubId) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Send Test OTP SMS") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Simulates incoming registration OTP request and sends SMS using the template.",
                    fontSize = 12.sp,
                    color = Color.Gray
                )
                OutlinedTextField(
                    value = appName,
                    onValueChange = { appName = it },
                    label = { Text("App Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = phoneNumber,
                    onValueChange = { phoneNumber = it },
                    label = { Text("Destination Phone Number") },
                    placeholder = { Text("8233985289") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = otp,
                    onValueChange = { otp = it },
                    label = { Text("OTP Code") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (activeSimCards.isNotEmpty()) {
                    Text("Select SIM for Test:", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilterChip(
                            selected = chosenSubId == -1,
                            onClick = { chosenSubId = -1 },
                            label = { Text("Auto", fontSize = 11.sp) }
                        )
                        activeSimCards.forEachIndexed { idx, sim ->
                            FilterChip(
                                selected = chosenSubId == sim.subscriptionId,
                                onClick = { chosenSubId = sim.subscriptionId },
                                label = { Text("SIM ${idx + 1}", fontSize = 11.sp) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSend(appName, phoneNumber, otp, chosenSubId) },
                enabled = phoneNumber.isNotBlank() && otp.isNotBlank()
            ) {
                Text("Send SMS")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

// Helpers
@Suppress("DEPRECATION")
fun fetchFirebaseToken(context: Context, showToast: Boolean = false) {
    try {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }

        SmsHistoryManager.saveToken(context, "Generating token...")

        FirebaseMessaging.getInstance().token
            .addOnCompleteListener { task ->
                if (task.isSuccessful && !task.result.isNullOrBlank()) {
                    val token = task.result
                    Log.d("MainActivity", "Firebase token generated successfully: $token")
                    SmsHistoryManager.saveToken(context, token)
                    if (showToast) {
                        Toast.makeText(context, "Firebase token generated successfully!", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    val ex = task.exception
                    val errorMsg = ex?.localizedMessage ?: ex?.message ?: "Unknown error"
                    Log.e("MainActivity", "Firebase token generation failed: $errorMsg", ex)
                    val displayError = "Failed: $errorMsg (Tap 'Generate Token Now' to retry)"
                    SmsHistoryManager.saveToken(context, displayError)
                    if (showToast) {
                        Toast.makeText(context, "Token generation failed: $errorMsg", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .addOnFailureListener { ex ->
                val errorMsg = ex.localizedMessage ?: ex.message ?: "Network or Google Play Services error"
                Log.e("MainActivity", "Firebase token failure: $errorMsg", ex)
                val displayError = "Error: $errorMsg (Check internet / Google Play Services)"
                SmsHistoryManager.saveToken(context, displayError)
                if (showToast) {
                    Toast.makeText(context, displayError, Toast.LENGTH_LONG).show()
                }
            }
    } catch (e: Exception) {
        val errorMsg = e.localizedMessage ?: e.message ?: "Firebase initialization error"
        Log.e("MainActivity", "Exception during token fetch", e)
        SmsHistoryManager.saveToken(context, "Error: $errorMsg")
        if (showToast) {
            Toast.makeText(context, "Error: $errorMsg", Toast.LENGTH_LONG).show()
        }
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(label, text)
    clipboard.setPrimaryClip(clip)
}

private fun shareToken(context: Context, token: String) {
    val sendIntent = Intent().apply {
        action = Intent.ACTION_SEND
        putExtra(Intent.EXTRA_TEXT, token)
        putExtra(Intent.EXTRA_SUBJECT, "FCM Device Token")
        type = "text/plain"
    }
    val shareIntent = Intent.createChooser(sendIntent, "Share FCM Token via")
    shareIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(shareIntent)
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
    return powerManager.isIgnoringBatteryOptimizations(context.packageName)
}

private fun isDefaultSmsApp(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val roleManager = context.getSystemService(RoleManager::class.java)
        roleManager?.isRoleHeld(RoleManager.ROLE_SMS) == true
    } else {
        Telephony.Sms.getDefaultSmsPackage(context) == context.packageName
    }
}

private fun requestDefaultSmsRole(context: Context, launchActivity: (Intent) -> Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val roleManager = context.getSystemService(RoleManager::class.java)
        if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_SMS)) {
            val intent = roleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)
            launchActivity(intent)
        }
    } else {
        @Suppress("DEPRECATION")
        val intent = Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).apply {
            putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, context.packageName)
        }
        launchActivity(intent)
    }
}

private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}

private fun requestIgnoreBatteryOptimizations(context: Context) {
    try {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (_: Exception) {
        val fallbackIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(fallbackIntent)
    }
}

fun openOemPermissions(context: Context) {
    val manufacturer = Build.MANUFACTURER.lowercase(Locale.ROOT)
    val intents = mutableListOf<Intent>()

    // Xiaomi / MIUI / HyperOS
    if (manufacturer.contains("xiaomi") || manufacturer.contains("redmi") || manufacturer.contains("poco")) {
        intents.add(Intent("miui.intent.action.APP_PERM_EDITOR").apply {
            setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
            putExtra("extra_pkgname", context.packageName)
        })
        intents.add(Intent("miui.intent.action.APP_PERM_EDITOR").apply {
            putExtra("extra_pkgname", context.packageName)
        })
    }

    // Vivo / iQOO
    if (manufacturer.contains("vivo") || manufacturer.contains("iqoo")) {
        intents.add(Intent().apply {
            setClassName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")
        })
        intents.add(Intent().apply {
            setClassName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity")
            putExtra("packagename", context.packageName)
        })
    }

    // Oppo / Realme / OnePlus
    if (manufacturer.contains("oppo") || manufacturer.contains("realme") || manufacturer.contains("oneplus")) {
        intents.add(Intent().apply {
            setClassName("com.coloros.safecenter", "com.coloros.safecenter.permission.PermissionManagerActivity")
        })
    }

    // Standard Android App Details Settings
    intents.add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
    })

    for (intent in intents) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return
        } catch (_: Exception) {
            // continue to next intent
        }
    }
}
