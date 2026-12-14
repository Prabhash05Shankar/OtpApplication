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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.text.font.FontFamily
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
        GatewayService.start(this)

        setContent {
            OtpApplicationTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    MainScreen(modifier = Modifier.padding(innerPadding))
                }
            }
        }
    }
}

private data class HistoryCounts(val delivered: Int, val sent: Int, val failed: Int)

@Composable
fun MainScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val lifecycleOwner = LocalLifecycleOwner.current

    // State flows from SmsHistoryManager
    val history by SmsHistoryManager.historyFlow.collectAsState()
    val stats by SmsHistoryManager.statsFlow.collectAsState()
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

    val historyCounts = remember(history) {
        HistoryCounts(
            delivered = history.count { it.status == "DELIVERED" },
            sent = history.count { it.status == "SENT" },
            failed = history.count { it.status == "FAILED" }
        )
    }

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
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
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
                Column(modifier = Modifier.padding(top = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Activity log",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        if (history.isNotEmpty()) {
                            TextButton(onClick = { showClearHistoryConfirmDialog = true }) {
                                Text("Clear", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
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
                            label = { Text("Delivered (${historyCounts.delivered})") }
                        )
                        FilterChip(
                            selected = selectedFilter == "SENT",
                            onClick = { selectedFilter = "SENT" },
                            label = { Text("Sent (${historyCounts.sent})") }
                        )
                        FilterChip(
                            selected = selectedFilter == "FAILED",
                            onClick = { selectedFilter = "FAILED" },
                            label = { Text("Failed (${historyCounts.failed})") }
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
                            text = if (history.isEmpty()) "No requests yet.\nSend a push to this device's token to begin." else "Nothing matches this filter.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                items(filteredHistory, key = { it.id }) { record ->
                    HistoryItemCard(record = record)
                }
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

// ---------------------------------------------------------------------------
// Shared building blocks
// ---------------------------------------------------------------------------

private val StatusGreen = Color(0xFF2E7D32)
private val StatusGreenBg = Color(0xFFE8F5E9)
private val StatusRed = Color(0xFFC62828)
private val StatusRedBg = Color(0xFFFFEBEE)
private val StatusOrange = Color(0xFFE65100)
private val StatusOrangeBg = Color(0xFFFFF3E0)
private val StatusBlue = Color(0xFF0277BD)
private val StatusBlueBg = Color(0xFFE1F5FE)

@Composable
private fun SectionCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    content: @Composable () -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            content()
        }
    }
}

@Composable
private fun SectionTitle(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    color: Color = MaterialTheme.colorScheme.onSurface
) {
    Column(modifier = modifier) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = color
        )
        if (subtitle != null) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StatusPill(text: String, textColor: Color, background: Color, showDot: Boolean = false) {
    Surface(color = background, shape = RoundedCornerShape(50)) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showDot) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(textColor)
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = textColor,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Screen sections
// ---------------------------------------------------------------------------

@Composable
fun HeaderSection(isReady: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "OTP Gateway",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        StatusPill(
            text = if (isReady) "READY" else "DISABLED",
            textColor = if (isReady) StatusGreen else StatusRed,
            background = if (isReady) StatusGreenBg else StatusRedBg,
            showDot = true
        )
    }
}

@Composable
fun DefaultSmsAppCard(onSetDefaultSms: () -> Unit) {
    SectionCard(containerColor = Color(0xFFE8EAF6)) {
        SectionTitle(
            title = "Reliable delivery mode",
            color = Color(0xFF283593)
        )
        Text(
            text = "Some phones (Xiaomi, Vivo, Realme, Samsung) block background SMS from regular apps. " +
                    "Setting this app as the default SMS app removes those restrictions.",
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xFF1A237E)
        )
        Button(
            onClick = onSetDefaultSms,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3949AB))
        ) {
            Text("Set as default SMS app", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun SimCardSelectorCard(
    activeSimCards: List<SubscriptionInfo>,
    selectedSubId: Int,
    onSelectSim: (Int) -> Unit
) {
    SectionCard {
        SectionTitle(
            title = "Sending SIM",
            subtitle = "Choose the SIM that has an active SMS pack."
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = selectedSubId == -1,
                onClick = { onSelectSim(-1) },
                label = { Text("Auto") }
            )
            activeSimCards.forEachIndexed { index, info ->
                val name = (info.displayName ?: info.carrierName)?.toString()?.takeIf { it.isNotBlank() }
                val simLabel = if (name != null && !name.equals("SIM${index + 1}", ignoreCase = true)) {
                    "SIM ${index + 1} · $name"
                } else {
                    "SIM ${index + 1}"
                }
                FilterChip(
                    selected = selectedSubId == info.subscriptionId,
                    onClick = { onSelectSim(info.subscriptionId) },
                    label = { Text(simLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                )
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
    SectionCard(containerColor = Color(0xFFFFF8E1)) {
        SectionTitle(title = "Setup required", color = StatusOrange)

        PermissionStatusRow(
            label = "Send SMS",
            isGranted = hasSmsPermission,
            requiredReason = "Needed to send OTP messages"
        )
        PermissionStatusRow(
            label = "Phone state",
            isGranted = hasPhoneStatePermission,
            requiredReason = "Detects SIM cards on dual-SIM phones"
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PermissionStatusRow(
                label = "Notifications",
                isGranted = hasNotificationPermission,
                requiredReason = "Shows the background service status"
            )
        }
        PermissionStatusRow(
            label = "Unrestricted battery",
            isGranted = isBatteryOptimizationIgnored,
            requiredReason = "Lets the app send SMS in the background"
        )

        if (!hasSmsPermission || !hasNotificationPermission || !hasPhoneStatePermission) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onRequestPermissions,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = StatusOrange)
                ) {
                    Text("Grant", maxLines = 1)
                }
                OutlinedButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("App settings", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        } else if (!isBatteryOptimizationIgnored) {
            Button(
                onClick = onRequestBatteryOptimization,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = StatusOrange)
            ) {
                Text("Allow unrestricted battery", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
fun SmsTroubleshootingCard(onOpenOemPermissions: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }

    SectionCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically
        ) {
            SectionTitle(
                title = "Troubleshooting",
                subtitle = "SMS failing or arriving late?",
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (expanded) "▲" else "▼",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }

        if (expanded) {
            TroubleshootTip(
                number = 1,
                text = "Messages only send when you open the app: turn on Auto launch and allow background activity for this app in the phone settings."
            )
            TroubleshootTip(
                number = 2,
                text = "Dual SIM: the SMS may be going out on a SIM without an SMS pack. Pick the right SIM above."
            )
            TroubleshootTip(
                number = 3,
                text = "Xiaomi, Vivo, Oppo and Realme block background SMS for third-party apps unless it is allowed in their own permission screens."
            )
            Button(
                onClick = onOpenOemPermissions,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Open phone permission settings", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun TroubleshootTip(number: Int, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = number.toString(),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
fun PermissionStatusRow(label: String, isGranted: Boolean, requiredReason: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = requiredReason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        StatusPill(
            text = if (isGranted) "Granted" else "Missing",
            textColor = if (isGranted) StatusGreen else StatusRed,
            background = if (isGranted) StatusGreenBg else StatusRedBg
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
    val isError = token.startsWith("Failed") || token.startsWith("Error") || token.startsWith("Token error")
    val isNotGenerated = token.isBlank() || token == "No token generated yet" || isError
    val isReady = !isGenerating && !isNotGenerated

    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SectionTitle(
                title = "Device token",
                subtitle = "Your server sends pushes to this FCM token.",
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            when {
                isReady -> StatusPill("ACTIVE", StatusGreen, StatusGreenBg)
                isGenerating -> StatusPill("GENERATING", StatusBlue, StatusBlueBg)
                else -> StatusPill("MISSING", StatusRed, StatusRedBg)
            }
        }

        if (isReady) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = token,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(12.dp),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        copyToClipboard(context, "Firebase Token", token)
                        Toast.makeText(context, "Token copied", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) {
                    Text("Copy", maxLines = 1)
                }
                OutlinedButton(
                    onClick = { shareToken(context, token) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) {
                    Text("Share", maxLines = 1)
                }
                OutlinedButton(
                    onClick = onGenerateToken,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) {
                    Text("Refresh", maxLines = 1)
                }
            }
        } else {
            Text(
                text = when {
                    isGenerating -> "Connecting to Firebase. Make sure the phone is online."
                    isError -> token
                    else -> "No token yet. Generate one to start receiving requests."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = when {
                    isGenerating -> StatusBlue
                    isError -> StatusRed
                    else -> StatusOrange
                }
            )
            Button(
                onClick = onGenerateToken,
                enabled = !isGenerating,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (isGenerating) "Generating…" else "Generate token")
            }
        }

        Text(
            text = "Payload: { \"appName\": \"App\", \"phoneNumber\": \"9876543210\", \"otp\": \"123456\" }",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun StatsDashboardCard(
    stats: SmsStats,
    onResetStats: () -> Unit,
    onSendTest: () -> Unit
) {
    SectionCard {
        SectionTitle(title = "Overview")

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MetricBox("Requests", stats.requestsReceived.toString(), Color(0xFF1976D2), Modifier.weight(1f))
            MetricBox("Delivered", stats.smsDelivered.toString(), StatusGreen, Modifier.weight(1f))
            MetricBox("Sent", stats.smsSent.toString(), Color(0xFFF57C00), Modifier.weight(1f))
            MetricBox("Failed", stats.smsFailed.toString(), StatusRed, Modifier.weight(1f))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onSendTest,
                modifier = Modifier.weight(1f)
            ) {
                Text("Send test SMS", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = onResetStats) {
                Text("Reset", color = MaterialTheme.colorScheme.error, maxLines = 1)
            }
        }
    }
}

@Composable
fun MetricBox(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = color.copy(alpha = 0.1f)
    ) {
        Column(
            modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.ExtraBold,
                color = color,
                maxLines = 1
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun HistoryItemCard(record: SmsRecord) {
    val context = LocalContext.current
    val dateFormat = remember { SimpleDateFormat("dd MMM, HH:mm:ss", Locale.getDefault()) }

    val (badgeBg, badgeTextColor) = when (record.status) {
        "DELIVERED" -> StatusGreenBg to StatusGreen
        "SENT" -> StatusOrangeBg to StatusOrange
        "SENDING" -> StatusBlueBg to StatusBlue
        "FAILED" -> StatusRedBg to StatusRed
        else -> Color(0xFFEEEEEE) to Color(0xFF616161)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                copyToClipboard(context, "SMS Details", "${record.phoneNumber}: ${record.message}")
                Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
            },
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = record.phoneNumber,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                StatusPill(record.status, badgeTextColor, badgeBg)
            }

            Text(
                text = record.message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )

            if (record.details.isNotBlank()) {
                Text(
                    text = record.details,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (record.status == "FAILED") StatusRed else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Text(
                        text = record.appName,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = dateFormat.format(Date(record.timestamp)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1
                )
            }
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
        title = { Text("Send test SMS") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Sends a real OTP SMS using the same template as push requests.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = appName,
                    onValueChange = { appName = it },
                    label = { Text("App name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = phoneNumber,
                    onValueChange = { phoneNumber = it },
                    label = { Text("Phone number") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = otp,
                    onValueChange = { otp = it },
                    label = { Text("OTP") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (activeSimCards.isNotEmpty()) {
                    Text(
                        "SIM",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = chosenSubId == -1,
                            onClick = { chosenSubId = -1 },
                            label = { Text("Auto") }
                        )
                        activeSimCards.forEachIndexed { idx, sim ->
                            FilterChip(
                                selected = chosenSubId == sim.subscriptionId,
                                onClick = { chosenSubId = sim.subscriptionId },
                                label = { Text("SIM ${idx + 1}") }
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
                Text("Send")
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
        // Auto-launch / startup manager (ColorOS & Realme UI versions differ)
        intents.add(Intent().apply {
            setClassName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity")
        })
        intents.add(Intent().apply {
            setClassName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")
        })
        intents.add(Intent().apply {
            setClassName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity")
        })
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
