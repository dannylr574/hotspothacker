package com.hotspothacker.util

enum class TVType {
    SAMSUNG,
    ROKU,
    OTHER
}

data class TVSetupStep(
    val stepNumber: Int,
    val title: String,
    val description: String,
    val menuPath: String? = null
)

class TVSetupGuide {
    
    companion object {
        fun getSetupSteps(tvType: TVType): List<TVSetupStep> {
            return when (tvType) {
                TVType.SAMSUNG -> getSamsungSteps()
                TVType.ROKU -> getRokuSteps()
                TVType.OTHER -> getGenericSteps()
            }
        }
        
        private fun getSamsungSteps(): List<TVSetupStep> {
            return listOf(
                TVSetupStep(
                    stepNumber = 1,
                    title = "Open Settings",
                    description = "Press the Home button on your remote and select Settings (gear icon)",
                    menuPath = "Home → Settings"
                ),
                TVSetupStep(
                    stepNumber = 2,
                    title = "Go to Network",
                    description = "Select Network from the settings menu",
                    menuPath = "Settings → Network"
                ),
                TVSetupStep(
                    stepNumber = 3,
                    title = "Select Network Status",
                    description = "Choose Network Status to see your connection details",
                    menuPath = "Network → Network Status"
                ),
                TVSetupStep(
                    stepNumber = 4,
                    title = "Open IP Settings",
                    description = "Select IP Settings to configure network manually",
                    menuPath = "Network Status → IP Settings"
                ),
                TVSetupStep(
                    stepNumber = 5,
                    title = "Change DNS Setting",
                    description = "Select DNS Setting and choose 'Enter manually'",
                    menuPath = "IP Settings → DNS Setting → Enter manually"
                ),
                TVSetupStep(
                    stepNumber = 6,
                    title = "Enter Proxy Address",
                    description = "For DNS Server 1, enter your phone's hotspot IP address shown in this app",
                    menuPath = "Enter the IP address from this app"
                ),
                TVSetupStep(
                    stepNumber = 7,
                    title = "Save and Test",
                    description = "Select OK to save settings. Test your connection by opening a streaming app",
                    menuPath = "Select OK → Test connection"
                )
            )
        }
        
        private fun getRokuSteps(): List<TVSetupStep> {
            return listOf(
                TVSetupStep(
                    stepNumber = 1,
                    title = "Enable Hotspot on Phone",
                    description = "Turn on your phone's mobile hotspot and start the proxy in this app. Note the hotspot IP (e.g. 192.168.43.1).",
                    menuPath = "This app → Start Proxy"
                ),
                TVSetupStep(
                    stepNumber = 2,
                    title = "Connect Roku to Hotspot",
                    description = "On your Roku remote press Home, then go to Settings → Network → Set up connection → Wireless. Select your phone's hotspot and enter the password.",
                    menuPath = "Settings → Network → Set up connection → Wireless"
                ),
                TVSetupStep(
                    stepNumber = 3,
                    title = "Open Advanced Network Settings",
                    description = "After connecting, go to Settings → Network → Advanced network settings (or select your connected network and press *).",
                    menuPath = "Settings → Network → Advanced network settings"
                ),
                TVSetupStep(
                    stepNumber = 4,
                    title = "Set Custom DNS (Carrier Bypass)",
                    description = "Select DNS. Change from automatic to manual. Enter your phone's hotspot IP as the DNS server (e.g. 192.168.43.1). This routes all Roku DNS through the app — carrier will see normal phone traffic.",
                    menuPath = "Advanced network settings → DNS → Enter hotspot IP"
                ),
                TVSetupStep(
                    stepNumber = 5,
                    title = "Confirm and Test",
                    description = "Save the settings. Open Netflix, YouTube, or any streaming app to verify connectivity. If DNS change isn't available on your Roku, your internet still works through the hotspot — only the custom DNS step is optional.",
                    menuPath = "Save → open a streaming app"
                )
            )
        }
        
        private fun getGenericSteps(): List<TVSetupStep> {
            return listOf(
                TVSetupStep(
                    stepNumber = 1,
                    title = "Open Network Settings",
                    description = "Go to your TV's Settings menu and find Network or Internet settings",
                    menuPath = "Settings → Network"
                ),
                TVSetupStep(
                    stepNumber = 2,
                    title = "Find Proxy/DNS Settings",
                    description = "Look for Proxy, DNS, or Advanced network settings",
                    menuPath = "Network → Advanced/Proxy"
                ),
                TVSetupStep(
                    stepNumber = 3,
                    title = "Enter Proxy Details",
                    description = "Enter the IP address and port shown in this app",
                    menuPath = "Enter IP:Port from this app"
                ),
                TVSetupStep(
                    stepNumber = 4,
                    title = "Save and Test",
                    description = "Save the settings and test your internet connection",
                    menuPath = "Save → Test"
                )
            )
        }
        
        fun getAlternativeMethods(): List<String> {
            return listOf(
                "Use a travel router configured with proxy settings",
                "Configure proxy at your home router level",
                "Use a VPN app on your TV (if supported)",
                "Connect TV to phone via USB tethering (if supported)",
                "Use a smart DNS service instead of proxy"
            )
        }
        
        fun getTroubleshootingTips(): List<String> {
            return listOf(
                "Make sure your phone's hotspot is ON before configuring the TV",
                "Ensure the TV is connected to your phone's hotspot WiFi",
                "Double-check the IP address matches exactly what's shown in this app",
                "Some TVs don't support proxy settings - check your TV manual",
                "Try restarting both the TV and your phone if connection fails",
                "For Roku TVs, proxy settings may not be available - consider alternative methods"
            )
        }
    }
}
