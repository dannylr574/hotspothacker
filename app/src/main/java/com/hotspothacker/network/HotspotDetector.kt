package com.hotspothacker.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.InetAddress

data class HotspotInfo(
    val isEnabled: Boolean,
    val ipAddress: String?,
    val interfaceName: String?,
    val subnetMask: String?,
    val connectedClients: Int = 0
)

class HotspotDetector(private val context: Context) {
    
    private val networkHelper = NetworkInterfaceHelper(context)
    
    private val _hotspotInfo = MutableStateFlow<HotspotInfo>(HotspotInfo(
        isEnabled = false,
        ipAddress = null,
        interfaceName = null,
        subnetMask = null
    ))
    val hotspotInfo: Flow<HotspotInfo> = _hotspotInfo.asStateFlow()
    
    private val wifiManager: WifiManager by lazy {
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    }
    
    private val connectivityManager: ConnectivityManager by lazy {
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }
    
    // Common hotspot IP ranges
    private val hotspotIpRanges = listOf(
        "192.168.43.",  // Android hotspot default
        "192.168.49.",  // Some Android devices
        "192.168.137.", // Windows mobile hotspot
        "192.168.44.",  // Some devices
        "10.0.0.",      // Some devices
        "172.20.10."    // iOS hotspot
    )
    
    // Common hotspot interface names
    private val hotspotInterfaceNames = listOf(
        "ap0",      // Most common for Android hotspot
        "wlan1",    // Secondary WiFi interface
        "wlan0",    // Primary WiFi (sometimes used for hotspot)
        "swlan0",   // Some Samsung devices
        "softap0"   // Some devices
    )
    
    /**
     * Detect hotspot status and information.
     * IP detection is performed independently of the enabled check
     * because the hidden API for isEnabled is blocked on modern Android.
     */
    fun detectHotspot(): HotspotInfo {
        val ipAddress = findHotspotIpAddress()
        val interfaceName = if (ipAddress != null) findHotspotInterface() else null
        val subnetMask = ipAddress?.let { deriveSubnetMask(it) }
        // Consider hotspot enabled if we found an IP OR the system API says so
        val isEnabled = ipAddress != null || isHotspotEnabled()
        
        val info = HotspotInfo(
            isEnabled = isEnabled,
            ipAddress = ipAddress,
            interfaceName = interfaceName,
            subnetMask = subnetMask
        )
        
        _hotspotInfo.value = info
        return info
    }
    
    /**
     * Check if hotspot is enabled using multiple methods
     */
    private fun isHotspotEnabled(): Boolean {
        // Method 1: Try reflection for hidden API
        try {
            val method = wifiManager.javaClass.getDeclaredMethod("isWifiApEnabled")
            method.isAccessible = true
            val result = method.invoke(wifiManager) as? Boolean
            if (result == true) return true
        } catch (e: Exception) {
            // Reflection failed, try other methods
        }
        
        // Method 2: Check for hotspot IP addresses
        val interfaces = networkHelper.getAllNetworkInterfaces()
        val hasHotspotIp = interfaces.any { interfaceInfo ->
            isHotspotIpAddress(interfaceInfo.ipAddress) && !interfaceInfo.isLoopback
        }
        if (hasHotspotIp) return true
        
        // Method 3: Check for hotspot interface names
        val hasHotspotInterface = interfaces.any { interfaceInfo ->
            hotspotInterfaceNames.contains(interfaceInfo.name) && interfaceInfo.isUp
        }
        if (hasHotspotInterface) return true
        
        // Method 4: Check network capabilities
        val activeNetwork = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(activeNetwork) ?: return false
        
        // Hotspot typically doesn't have internet capability on the local interface
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_WIFI_P2P)
    }
    
    /**
     * Find the hotspot IP address by scanning all network interfaces.
     * Does NOT require isHotspotEnabled() to return true first.
     */
    private fun findHotspotIpAddress(): String? {
        val interfaces = networkHelper.getAllNetworkInterfaces()
        
        // Priority 1: known hotspot interface names that are UP with an IP
        for (name in hotspotInterfaceNames) {
            val info = interfaces.find { it.name == name && it.isUp && it.ipAddress != null }
            if (info != null) return info.ipAddress
        }
        
        // Priority 2: any UP, non-loopback interface whose IP is in a hotspot range
        for (info in interfaces) {
            if (!info.isLoopback && info.isUp && isHotspotIpAddress(info.ipAddress)) {
                return info.ipAddress
            }
        }
        
        // Priority 3: any UP, non-loopback, non-virtual interface whose IP ends in .1
        // (the hotspot gateway is always x.x.x.1)
        for (info in interfaces) {
            if (!info.isLoopback && !info.isVirtual && info.isUp && info.ipAddress != null) {
                if (info.ipAddress!!.endsWith(".1")) {
                    return info.ipAddress
                }
            }
        }
        
        // Priority 4: any UP, non-loopback interface with a private IP
        for (info in interfaces) {
            val ip = info.ipAddress ?: continue
            if (!info.isLoopback && info.isUp &&
                (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172."))
            ) {
                return ip
            }
        }
        
        return null
    }
    
    /**
     * Find the hotspot interface name
     */
    private fun findHotspotInterface(): String? {
        val interfaces = networkHelper.getAllNetworkInterfaces()
        
        // Try to find by IP first
        val hotspotIp = findHotspotIpAddress()
        if (hotspotIp != null) {
            val interfaceInfo = interfaces.find { it.ipAddress == hotspotIp }
            if (interfaceInfo != null) return interfaceInfo.name
        }
        
        // Try to find by known interface names
        for (interfaceName in hotspotInterfaceNames) {
            val interfaceInfo = interfaces.find { it.name == interfaceName }
            if (interfaceInfo != null && interfaceInfo.isUp) return interfaceName
        }
        
        return null
    }
    
    /**
     * Check if an IP address matches hotspot ranges
     */
    private fun isHotspotIpAddress(ip: String?): Boolean {
        if (ip == null) return false
        return hotspotIpRanges.any { ip.startsWith(it) }
    }
    
    /**
     * Derive subnet mask from IP address
     */
    private fun deriveSubnetMask(ip: String): String {
        return when {
            ip.startsWith("192.168.") -> "255.255.255.0"
            ip.startsWith("10.") -> "255.255.255.0"
            ip.startsWith("172.16.") -> "255.255.0.0"
            else -> "255.255.255.0"
        }
    }
    
    /**
     * Get the current hotspot info
     */
    fun getCurrentHotspotInfo(): HotspotInfo {
        return _hotspotInfo.value
    }
    
    /**
     * Refresh hotspot detection
     */
    fun refresh() {
        detectHotspot()
    }
    
    /**
     * Check if a given IP is likely a connected client
     */
    fun isClientIp(ip: String): Boolean {
        val hotspotInfo = _hotspotInfo.value
        if (!hotspotInfo.isEnabled || hotspotInfo.ipAddress == null) return false
        
        val hotspotIp = hotspotInfo.ipAddress!!
        val prefix = hotspotIp.substringBeforeLast(".")
        
        return ip.startsWith("$prefix.") && ip != hotspotIp
    }
    
    /**
     * Get the expected client IP range
     */
    fun getClientIpRange(): String? {
        val hotspotInfo = _hotspotInfo.value
        if (!hotspotInfo.isEnabled || hotspotInfo.ipAddress == null) return null
        
        val hotspotIp = hotspotInfo.ipAddress!!
        val prefix = hotspotIp.substringBeforeLast(".")
        
        return "$prefix.2 - $prefix.254"
    }
}
