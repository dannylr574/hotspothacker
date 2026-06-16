package com.hotspothacker.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class NetworkState(
    val isConnected: Boolean,
    val isWifiConnected: Boolean,
    val isHotspotActive: Boolean,
    val hasInternet: Boolean,
    val networkType: NetworkType = NetworkType.NONE
)

enum class NetworkType {
    NONE,
    WIFI,
    CELLULAR,
    ETHERNET,
    VPN,
    HOTSPOT
}

class NetworkCallbackHandler(private val context: Context) {
    
    private val connectivityManager: ConnectivityManager by lazy {
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }
    
    private val hotspotDetector = HotspotDetector(context)
    
    private val _networkState = MutableStateFlow(NetworkState(
        isConnected = false,
        isWifiConnected = false,
        isHotspotActive = false,
        hasInternet = false,
        networkType = NetworkType.NONE
    ))
    val networkState: Flow<NetworkState> = _networkState.asStateFlow()
    
    private var isMonitoring = false
    
    /**
     * Start monitoring network state changes
     */
    fun startMonitoring(): Flow<NetworkState> = callbackFlow {
        isMonitoring = true
        
        // Initial state
        updateNetworkState()
        trySend(_networkState.value)
        
        val networkRequest = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        
        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                updateNetworkState()
                trySend(_networkState.value)
            }
            
            override fun onLost(network: Network) {
                updateNetworkState()
                trySend(_networkState.value)
            }
            
            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
                updateNetworkState()
                trySend(_networkState.value)
            }
            
            override fun onLinkPropertiesChanged(
                network: Network,
                linkProperties: LinkProperties
            ) {
                updateNetworkState()
                trySend(_networkState.value)
            }
        }
        
        try {
            connectivityManager.registerNetworkCallback(networkRequest, networkCallback)
        } catch (e: Exception) {
            e.printStackTrace()
        }
        
        awaitClose {
            isMonitoring = false
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback)
            } catch (e: Exception) {
                // Callback might not be registered
            }
        }
    }
    
    /**
     * Update network state based on current conditions
     */
    private fun updateNetworkState() {
        val activeNetwork = connectivityManager.activeNetwork
        val capabilities = activeNetwork?.let { connectivityManager.getNetworkCapabilities(it) }
        
        val isConnected = activeNetwork != null
        val isWifiConnected = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val isCellular = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val isEthernet = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
        val isVpn = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val hasInternet = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                         capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        
        // Check hotspot status
        val hotspotInfo = hotspotDetector.detectHotspot()
        val isHotspotActive = hotspotInfo.isEnabled
        
        // Determine network type
        val networkType = when {
            isHotspotActive -> NetworkType.HOTSPOT
            isVpn -> NetworkType.VPN
            isWifiConnected -> NetworkType.WIFI
            isCellular -> NetworkType.CELLULAR
            isEthernet -> NetworkType.ETHERNET
            else -> NetworkType.NONE
        }
        
        _networkState.value = NetworkState(
            isConnected = isConnected,
            isWifiConnected = isWifiConnected,
            isHotspotActive = isHotspotActive,
            hasInternet = hasInternet,
            networkType = networkType
        )
    }
    
    /**
     * Get current network state without starting monitoring
     */
    fun getCurrentNetworkState(): NetworkState {
        updateNetworkState()
        return _networkState.value
    }
    
    /**
     * Stop monitoring network state
     */
    fun stopMonitoring() {
        isMonitoring = false
    }
    
    /**
     * Check if currently monitoring
     */
    fun isMonitoring(): Boolean {
        return isMonitoring
    }
    
    /**
     * Get detailed network capabilities
     */
    fun getNetworkCapabilities(): NetworkCapabilities? {
        val activeNetwork = connectivityManager.activeNetwork ?: return null
        return connectivityManager.getNetworkCapabilities(activeNetwork)
    }
    
    /**
     * Check if device is connected to WiFi
     */
    fun isWifiConnected(): Boolean {
        return _networkState.value.isWifiConnected
    }
    
    /**
     * Check if hotspot is active
     */
    fun isHotspotActive(): Boolean {
        return _networkState.value.isHotspotActive
    }
    
    /**
     * Check if device has internet
     */
    fun hasInternet(): Boolean {
        return _networkState.value.hasInternet
    }
    
    /**
     * Get current network type
     */
    fun getNetworkType(): NetworkType {
        return _networkState.value.networkType
    }
}
