package com.hotspothacker

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hotspothacker.ui.theme.HotspotHackerTheme
import com.hotspothacker.util.QRCodeGenerator
import com.hotspothacker.util.TVSetupGuide
import com.hotspothacker.util.TVType
import com.hotspothacker.viewmodel.ProxyViewModel
import com.hotspothacker.viewmodel.ProxyViewModelFactory

class MainActivity : ComponentActivity() {
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        setContent {
            HotspotHackerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    ProxyScreen(context = this@MainActivity)
                }
            }
        }
    }
}

@Composable
fun ProxyScreen(context: android.content.Context) {
    val viewModel: ProxyViewModel = viewModel(
        factory = ProxyViewModelFactory(context)
    )
    
    val uiState by viewModel.uiState.collectAsState()
    var showTVSetup by remember { mutableStateOf(false) }
    var selectedTVType by remember { mutableStateOf(TVType.SAMSUNG) }

    // VPN consent flow: VpnService.prepare() may return an Intent that must be
    // confirmed by the user. RESULT_OK means consent was granted.
    val vpnConsentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.onVpnPermissionGranted()
        } else {
            viewModel.setVpnBypassPending(false)
        }
    }

    // Runtime notification permission (Android 13+) so the foreground proxy
    // service notification is shown.
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.setNotificationPermissionGranted(granted)
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            viewModel.setNotificationPermissionGranted(granted)
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            viewModel.setNotificationPermissionGranted(true)
        }
    }

    val onToggleVpnBypass: () -> Unit = {
        if (uiState.vpnBypassEnabled) {
            viewModel.stopVpnBypass()
        } else {
            val consentIntent = VpnService.prepare(context)
            if (consentIntent != null) {
                viewModel.setVpnBypassPending(true)
                vpnConsentLauncher.launch(consentIntent)
            } else {
                viewModel.onVpnPermissionGranted()
            }
        }
    }

    ProxyContent(
        isRunning = uiState.isRunning,
        hotspotIp = uiState.hotspotIp,
        port = uiState.port,
        activeConnections = uiState.activeConnections,
        logs = uiState.logs,
        isHotspotEnabled = uiState.isHotspotEnabled,
        manualIpOverride = uiState.manualIpOverride,
        vpnBypassEnabled = uiState.vpnBypassEnabled,
        vpnBypassPending = uiState.vpnBypassPending,
        onToggleProxy = { viewModel.toggleProxy() },
        onToggleVpnBypass = onToggleVpnBypass,
        onRefreshHotspot = { viewModel.refreshHotspot() },
        onShowTVSetup = { showTVSetup = true },
        onSetManualIp = { viewModel.setManualIp(it) },
        onClearManualIp = { viewModel.clearManualIp() },
        context = context
    )
    
    if (showTVSetup) {
        TVSetupDialog(
            selectedTVType = selectedTVType,
            onTVTypeSelected = { selectedTVType = it },
            onDismiss = { showTVSetup = false },
            hotspotIp = uiState.hotspotIp,
            port = uiState.port
        )
    }
}

@Composable
fun ProxyContent(
    isRunning: Boolean,
    hotspotIp: String,
    port: Int,
    activeConnections: Int,
    logs: List<String>,
    isHotspotEnabled: Boolean,
    manualIpOverride: Boolean,
    vpnBypassEnabled: Boolean,
    vpnBypassPending: Boolean,
    onToggleProxy: () -> Unit,
    onToggleVpnBypass: () -> Unit,
    onRefreshHotspot: () -> Unit,
    onShowTVSetup: () -> Unit,
    onSetManualIp: (String) -> Unit,
    onClearManualIp: () -> Unit,
    context: Context
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        // Title
        Text(
            text = "HotspotHacker",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        
        // Status Card
        StatusCard(
            isRunning = isRunning,
            hotspotIp = hotspotIp,
            port = port,
            activeConnections = activeConnections,
            isHotspotEnabled = isHotspotEnabled,
            manualIpOverride = manualIpOverride,
            onSetManualIp = onSetManualIp,
            onClearManualIp = onClearManualIp
        )
        
        // QR Code Section
        QRCodeSection(
            hotspotIp = hotspotIp,
            port = port,
            context = context
        )
        
        // TV Setup Button
        Button(
            onClick = onShowTVSetup,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.secondary
            )
        ) {
            Icon(
                imageVector = Icons.Default.Tv,
                contentDescription = "TV Setup",
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text("TV Setup Guide")
        }
        
        // Toggle Button
        ToggleButton(
            isRunning = isRunning,
            isHotspotEnabled = isHotspotEnabled,
            onToggle = onToggleProxy
        )

        // Carrier Bypass VPN
        VpnBypassCard(
            enabled = vpnBypassEnabled,
            pending = vpnBypassPending,
            onToggle = onToggleVpnBypass
        )
        
        // Refresh Hotspot Button
        OutlinedButton(
            onClick = onRefreshHotspot,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = "Refresh",
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text("Refresh Hotspot Detection")
        }
        
        // Logs Section
        LogsSection(logs = logs)
    }
}

@Composable
fun StatusCard(
    isRunning: Boolean,
    hotspotIp: String,
    port: Int,
    activeConnections: Int,
    isHotspotEnabled: Boolean,
    manualIpOverride: Boolean,
    onSetManualIp: (String) -> Unit,
    onClearManualIp: () -> Unit
) {
    var editingIp by remember { mutableStateOf(false) }
    var ipFieldValue by remember(hotspotIp) { mutableStateOf(hotspotIp) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isRunning)
                MaterialTheme.colorScheme.primaryContainer
            else
                MaterialTheme.colorScheme.surfaceVariant
        ),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Status Indicator
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .background(
                            color = if (isRunning) Color.Green else Color.Gray,
                            shape = RoundedCornerShape(6.dp)
                        )
                )
                Text(
                    text = if (isRunning) "Proxy Running" else "Proxy Stopped",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }

            // Hotspot IP — editable
            Text(
                text = "Hotspot IP",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (editingIp) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = ipFieldValue,
                        onValueChange = { ipFieldValue = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        placeholder = { Text("e.g. 192.168.43.1") },
                        label = { Text("IP Address") }
                    )
                    IconButton(onClick = {
                        onSetManualIp(ipFieldValue)
                        editingIp = false
                    }) {
                        Icon(Icons.Default.Check, contentDescription = "Confirm")
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = hotspotIp,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (isHotspotEnabled) FontWeight.Bold else FontWeight.Normal,
                        color = if (isHotspotEnabled)
                            MaterialTheme.colorScheme.primary
                        else
                            MaterialTheme.colorScheme.error
                    )
                    Row {
                        if (manualIpOverride) {
                            IconButton(onClick = { onClearManualIp() }) {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = "Auto-detect",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        IconButton(onClick = {
                            ipFieldValue = hotspotIp
                            editingIp = true
                        }) {
                            Icon(
                                Icons.Default.Edit,
                                contentDescription = "Edit IP",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
                if (!isHotspotEnabled) {
                    Text(
                        text = "Hotspot not detected — tap ✏ to enter IP manually",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                } else if (manualIpOverride) {
                    Text(
                        text = "Manual IP set — tap 🔄 to auto-detect again",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }

            // Port
            InfoRow(
                label = "Port",
                value = port.toString()
            )

            // Active Connections
            InfoRow(
                label = "Active Connections",
                value = activeConnections.toString(),
                isHighlighted = activeConnections > 0
            )
        }
    }
}

@Composable
fun InfoRow(
    label: String,
    value: String,
    isHighlighted: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (isHighlighted) FontWeight.Bold else FontWeight.Normal,
            color = if (isHighlighted) 
                MaterialTheme.colorScheme.primary 
            else 
                MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
fun ToggleButton(
    isRunning: Boolean,
    isHotspotEnabled: Boolean,
    onToggle: () -> Unit
) {
    val isEnabled = isHotspotEnabled
    
    Button(
        onClick = onToggle,
        enabled = isEnabled,
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (isRunning) 
                MaterialTheme.colorScheme.error 
            else 
                MaterialTheme.colorScheme.primary
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Icon(
            imageVector = Icons.Default.PowerSettingsNew,
            contentDescription = if (isRunning) "Stop" else "Start",
            modifier = Modifier.size(28.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = if (isRunning) "Stop Proxy" else "Start Proxy",
            style = MaterialTheme.typography.titleLarge,
            fontSize = 20.sp
        )
    }
    
    if (!isEnabled) {
        Text(
            text = "Enable hotspot first",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
fun VpnBypassCard(
    enabled: Boolean,
    pending: Boolean,
    onToggle: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (enabled)
                MaterialTheme.colorScheme.primaryContainer
            else
                MaterialTheme.colorScheme.surfaceVariant
        ),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Security,
                        contentDescription = "Carrier Bypass",
                        modifier = Modifier.size(24.dp),
                        tint = if (enabled)
                            MaterialTheme.colorScheme.primary
                        else
                            MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Carrier Bypass (VPN)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (pending) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                } else {
                    Switch(
                        checked = enabled,
                        onCheckedChange = { onToggle() }
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Normalizes packet TTL to hide tethered traffic from the carrier. " +
                    "Requires VPN permission.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun LogsSection(logs: List<String>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            Text(
                text = "Activity Log",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = 12.dp)
            )
            
            if (logs.isEmpty()) {
                Text(
                    text = "No activity yet",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp)
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(200.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    logs.forEach { log ->
                        Text(
                            text = log,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun QRCodeSection(
    hotspotIp: String,
    port: Int,
    context: Context
) {
    val qrCodeBitmap = remember(hotspotIp, port) {
        QRCodeGenerator.generateQRCode(
            QRCodeGenerator.generateProxyConfigText(hotspotIp, port),
            256
        )
    }
    
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Proxy Settings",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            
            if (qrCodeBitmap != null) {
                Image(
                    bitmap = qrCodeBitmap.asImageBitmap(),
                    contentDescription = "QR Code",
                    modifier = Modifier.size(200.dp)
                )
            }
            
            Text(
                text = "$hotspotIp:$port",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = ClipData.newPlainText("Proxy Settings", "$hotspotIp:$port")
                        clipboard.setPrimaryClip(clip)
                    }
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Copy",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Copy")
                }
                
                OutlinedButton(
                    onClick = {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, "Proxy Settings: $hotspotIp:$port")
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "Share Proxy Settings"))
                    }
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = "Share",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Share")
                }
            }
        }
    }
}

@Composable
fun TVSetupDialog(
    selectedTVType: TVType,
    onTVTypeSelected: (TVType) -> Unit,
    onDismiss: () -> Unit,
    hotspotIp: String,
    port: Int
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("TV Setup Guide")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // TV Type Selection
                Text(
                    text = "Select your TV type:",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = selectedTVType == TVType.SAMSUNG,
                        onClick = { onTVTypeSelected(TVType.SAMSUNG) },
                        label = { Text("Samsung") },
                        leadingIcon = if (selectedTVType == TVType.SAMSUNG) {
                            { Icon(Icons.Default.Check, contentDescription = null) }
                        } else null
                    )
                    
                    FilterChip(
                        selected = selectedTVType == TVType.ROKU,
                        onClick = { onTVTypeSelected(TVType.ROKU) },
                        label = { Text("Roku/ONN") },
                        leadingIcon = if (selectedTVType == TVType.ROKU) {
                            { Icon(Icons.Default.Check, contentDescription = null) }
                        } else null
                    )
                    
                    FilterChip(
                        selected = selectedTVType == TVType.OTHER,
                        onClick = { onTVTypeSelected(TVType.OTHER) },
                        label = { Text("Other") },
                        leadingIcon = if (selectedTVType == TVType.OTHER) {
                            { Icon(Icons.Default.Check, contentDescription = null) }
                        } else null
                    )
                }
                
                Divider()
                
                // Setup Steps
                Text(
                    text = "Setup Steps:",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                
                TVSetupGuide.getSetupSteps(selectedTVType).forEach { step ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(24.dp)
                                        .background(
                                            MaterialTheme.colorScheme.primary,
                                            RoundedCornerShape(12.dp)
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = step.stepNumber.toString(),
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp
                                    )
                                }
                                Text(
                                    text = step.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            
                            Text(
                                text = step.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            
                            step.menuPath?.let { path ->
                                Text(
                                    text = path,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
                
                // Alternative Methods for Roku
                if (selectedTVType == TVType.ROKU) {
                    Divider()
                    Text(
                        text = "Alternative Methods:",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error
                    )
                    
                    TVSetupGuide.getAlternativeMethods().forEach { method ->
                        Text(
                            text = "• $method",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                
                Divider()
                
                // Troubleshooting
                Text(
                    text = "Troubleshooting Tips:",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                
                TVSetupGuide.getTroubleshootingTips().forEach { tip ->
                    Text(
                        text = "• $tip",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}
