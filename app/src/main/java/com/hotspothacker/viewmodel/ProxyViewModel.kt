package com.hotspothacker.viewmodel

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hotspothacker.network.HotspotDetector
import com.hotspothacker.network.NetworkCallbackHandler
import com.hotspothacker.network.NetworkState
import com.hotspothacker.service.ProxyService
import com.hotspothacker.vpn.CarrierBypassVpnService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ProxyUiState(
    val isRunning: Boolean = false,
    val hotspotIp: String = "Detecting...",
    val port: Int = 8080,
    val activeConnections: Int = 0,
    val logs: List<String> = emptyList(),
    val notificationPermissionGranted: Boolean = false,
    val isHotspotEnabled: Boolean = false,
    val networkState: NetworkState? = null,
    val manualIpOverride: Boolean = false,
    val vpnBypassEnabled: Boolean = false,
    val vpnBypassPending: Boolean = false
)

class ProxyViewModel(private val context: Context) : ViewModel() {
    
    private val hotspotDetector = HotspotDetector(context)
    private val networkCallbackHandler = NetworkCallbackHandler(context)
    
    private val _uiState = MutableStateFlow(ProxyUiState())
    val uiState: StateFlow<ProxyUiState> = _uiState.asStateFlow()
    
    init {
        detectHotspot()
        startNetworkMonitoring()
    }
    
    fun toggleProxy() {
        viewModelScope.launch {
            val newState = if (_uiState.value.isRunning) {
                stopProxy()
            } else {
                startProxy()
            }
            _uiState.value = _uiState.value.copy(isRunning = newState)
        }
    }
    
    private fun startProxy(): Boolean {
        val hotspotIp = _uiState.value.hotspotIp
        val port = _uiState.value.port
        
        if (hotspotIp == "Detecting..." || hotspotIp == "Not detected") {
            addLog("Error: Hotspot IP not detected")
            return false
        }
        
        try {
            val intent = Intent(context, ProxyService::class.java).apply {
                action = ProxyService.ACTION_START
                putExtra(ProxyService.EXTRA_BIND_ADDRESS, hotspotIp)
                putExtra(ProxyService.EXTRA_PORT, port)
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            addLog("Proxy service started on $hotspotIp:$port")
            return true
        } catch (e: Exception) {
            addLog("Error starting service: ${e.message}")
            return false
        }
    }
    
    private fun stopProxy(): Boolean {
        try {
            val intent = Intent(context, ProxyService::class.java).apply {
                action = ProxyService.ACTION_STOP
            }
            context.startService(intent)
            addLog("Proxy service stopped")
            return false
        } catch (e: Exception) {
            addLog("Error stopping service: ${e.message}")
            return false
        }
    }
    
    /**
     * Detect hotspot IP and update UI state
     */
    fun detectHotspot() {
        viewModelScope.launch {
            val hotspotInfo = hotspotDetector.detectHotspot()
            // Don't overwrite a manually-entered IP
            if (!_uiState.value.manualIpOverride) {
                _uiState.value = _uiState.value.copy(
                    hotspotIp = hotspotInfo.ipAddress ?: "Not detected",
                    isHotspotEnabled = hotspotInfo.isEnabled
                )
            } else {
                _uiState.value = _uiState.value.copy(
                    isHotspotEnabled = hotspotInfo.isEnabled || _uiState.value.hotspotIp.isNotBlank()
                )
            }
            
            if (hotspotInfo.isEnabled) {
                addLog("Hotspot detected: ${hotspotInfo.ipAddress} on ${hotspotInfo.interfaceName}")
            } else {
                addLog("Hotspot not detected — check network interfaces or enter IP manually")
            }
        }
    }
    
    fun setManualIp(ip: String) {
        val trimmed = ip.trim()
        _uiState.value = _uiState.value.copy(
            hotspotIp = trimmed,
            manualIpOverride = trimmed.isNotBlank(),
            isHotspotEnabled = trimmed.isNotBlank()
        )
    }
    
    fun clearManualIp() {
        _uiState.value = _uiState.value.copy(manualIpOverride = false)
        detectHotspot()
    }
    
    /**
     * Start monitoring network state changes
     */
    private fun startNetworkMonitoring() {
        viewModelScope.launch {
            networkCallbackHandler.startMonitoring().collect { networkState ->
                _uiState.value = _uiState.value.copy(networkState = networkState)
                
                // Update hotspot IP when network state changes
                if (networkState.isHotspotActive) {
                    detectHotspot()
                }
            }
        }
    }
    
    /**
     * Refresh hotspot detection
     */
    fun refreshHotspot() {
        detectHotspot()
    }
    
    fun updateHotspotIp(ip: String) {
        _uiState.value = _uiState.value.copy(hotspotIp = ip)
    }
    
    fun updateActiveConnections(count: Int) {
        _uiState.value = _uiState.value.copy(activeConnections = count)
    }
    
    fun addLog(message: String) {
        val timestamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
            .format(java.util.Date())
        val newLogs = _uiState.value.logs + "[$timestamp] $message"
        _uiState.value = _uiState.value.copy(logs = newLogs.takeLast(50))
    }
    
    fun setNotificationPermissionGranted(granted: Boolean) {
        _uiState.value = _uiState.value.copy(notificationPermissionGranted = granted)
    }

    fun onVpnPermissionGranted() {
        try {
            context.startService(
                Intent(context, CarrierBypassVpnService::class.java).apply {
                    action = CarrierBypassVpnService.ACTION_START
                }
            )
            _uiState.value = _uiState.value.copy(
                vpnBypassEnabled = true,
                vpnBypassPending = false
            )
            addLog("Carrier bypass VPN started — TTL normalised to 64")
        } catch (e: Exception) {
            _uiState.value = _uiState.value.copy(vpnBypassPending = false)
            addLog("Carrier bypass VPN failed to start: ${e.message}")
        }
    }

    fun stopVpnBypass() {
        try {
            context.startService(
                Intent(context, CarrierBypassVpnService::class.java).apply {
                    action = CarrierBypassVpnService.ACTION_STOP
                }
            )
            _uiState.value = _uiState.value.copy(vpnBypassEnabled = false)
            addLog("Carrier bypass VPN stopped")
        } catch (e: Exception) {
            addLog("Error stopping bypass VPN: ${e.message}")
        }
    }

    fun setVpnBypassPending(pending: Boolean) {
        _uiState.value = _uiState.value.copy(vpnBypassPending = pending)
    }
}
