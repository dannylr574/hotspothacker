package com.hotspothacker.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.net.Inet4Address
import java.net.NetworkInterface

data class NetworkInterfaceInfo(
    val name: String,
    val displayName: String,
    val ipAddress: String?,
    val isUp: Boolean,
    val isLoopback: Boolean,
    val isVirtual: Boolean
)

class NetworkInterfaceHelper(private val context: Context) {
    
    private val wifiManager: WifiManager by lazy {
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    }
    
    private val connectivityManager: ConnectivityManager by lazy {
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }
    
    /**
     * Get all network interfaces on the device
     */
    fun getAllNetworkInterfaces(): List<NetworkInterfaceInfo> {
        val interfaces = mutableListOf<NetworkInterfaceInfo>()
        
        try {
            val allInterfaces = NetworkInterface.getNetworkInterfaces()
            allInterfaces?.toList()?.forEach { networkInterface ->
                val ipAddress = getIpAddress(networkInterface)
                interfaces.add(
                    NetworkInterfaceInfo(
                        name = networkInterface.name,
                        displayName = networkInterface.displayName,
                        ipAddress = ipAddress,
                        isUp = networkInterface.isUp,
                        isLoopback = networkInterface.isLoopback,
                        isVirtual = networkInterface.isVirtual
                    )
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        
        return interfaces
    }
    
    /**
     * Get the IP address for a specific network interface
     */
    private fun getIpAddress(networkInterface: NetworkInterface): String? {
        try {
            val addresses = networkInterface.inetAddresses.toList()
            for (address in addresses) {
                if (!address.isLoopbackAddress && address is Inet4Address) {
                    return address.hostAddress
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return null
    }
    
    /**
     * Get the current WiFi connection IP address
     */
    fun getWifiIpAddress(): String? {
        try {
            val wifiInfo = wifiManager.connectionInfo
            val ipAddress = wifiInfo.ipAddress
            if (ipAddress == 0) return null
            
            return String.format(
                "%d.%d.%d.%d",
                ipAddress and 0xff,
                ipAddress shr 8 and 0xff,
                ipAddress shr 16 and 0xff,
                ipAddress shr 24 and 0xff
            )
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return null
    }
    
    /**
     * Check if WiFi hotspot is enabled
     */
    fun isHotspotEnabled(): Boolean {
        try {
            // Try to get hotspot state using reflection (hidden API)
            val method = wifiManager.javaClass.getDeclaredMethod("isWifiApEnabled")
            method.isAccessible = true
            return method.invoke(wifiManager) as? Boolean ?: false
        } catch (e: Exception) {
            // Fallback: check if we can find a hotspot interface
            val interfaces = getAllNetworkInterfaces()
            return interfaces.any { 
                it.name.contains("ap") || 
                it.name.contains("wlan") && 
                it.ipAddress != null &&
                isHotspotIp(it.ipAddress)
            }
        }
    }
    
    /**
     * Check if an IP address is a typical hotspot IP
     */
    private fun isHotspotIp(ip: String?): Boolean {
        if (ip == null) return false
        return ip.startsWith("192.168.43.") || 
               ip.startsWith("192.168.49.") ||
               ip.startsWith("192.168.137.")
    }
    
    /**
     * Get the hotspot IP address
     */
    fun getHotspotIpAddress(): String? {
        val interfaces = getAllNetworkInterfaces()
        
        // Common hotspot interface names
        val hotspotInterfaces = listOf("ap0", "wlan1", "wlan0")
        
        for (interfaceName in hotspotInterfaces) {
            val interfaceInfo = interfaces.find { it.name == interfaceName }
            if (interfaceInfo != null && interfaceInfo.ipAddress != null) {
                return interfaceInfo.ipAddress
            }
        }
        
        // Fallback: look for hotspot IP ranges
        for (interfaceInfo in interfaces) {
            if (isHotspotIp(interfaceInfo.ipAddress) && !interfaceInfo.isLoopback) {
                return interfaceInfo.ipAddress
            }
        }
        
        return null
    }
    
    /**
     * Monitor network state changes
     */
    fun monitorNetworkState(): Flow<NetworkCapabilities?> = callbackFlow {
        val networkRequest = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        
        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(connectivityManager.getNetworkCapabilities(network))
            }
            
            override fun onLost(network: Network) {
                trySend(null)
            }
            
            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
                trySend(networkCapabilities)
            }
        }
        
        connectivityManager.registerNetworkCallback(networkRequest, networkCallback)
        
        awaitClose {
            connectivityManager.unregisterNetworkCallback(networkCallback)
        }
    }
    
    /**
     * Check if device has internet connectivity
     */
    fun hasInternetConnection(): Boolean {
        val activeNetwork = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(activeNetwork) ?: return false
        
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
               capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}
