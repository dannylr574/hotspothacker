# HotspotHacker

An Android tethering utility that lets you share your phone's mobile data with
other devices (TVs, laptops, game consoles) and keep the connection working even
when a carrier tries to detect and throttle tethered traffic. It uses **your own
data plan** — it does not attack, intrude on, or borrow anyone else's network.

## How it works

HotspotHacker combines three pieces:

1. **Local HTTP proxy** (`ProxyService` + `CoroutineProxyServer`)
   Runs on the phone (default port `8080`) and forwards requests from connected
   devices out over the phone's mobile connection.

2. **DNS forwarder** (`DnsServer`)
   Resolves DNS queries from connected devices so they don't depend on the
   client's own resolver.

3. **Carrier-bypass VPN** (`CarrierBypassVpnService`)
   A userspace VPN that captures outgoing IP packets and rewrites their TTL to
   `64` (the phone's native value). Many carriers fingerprint tethered traffic by
   the decremented TTL (`63`) of forwarded packets; normalizing it removes that
   signal. TCP/UDP flows are re-originated through a protected socket so they
   appear to come from the phone's own network stack.

## Features

- Automatic hotspot IP detection (with manual override)
- One-tap proxy start/stop with a persistent foreground-service notification
- One-tap carrier-bypass VPN toggle (with the standard Android VPN consent
  prompt)
- QR code + copy/share of the `ip:port` proxy config for quick client setup
- Built-in setup guides for common TVs (Samsung, LG, Sony, Roku, etc.)
- Live activity log and active-connection counter

## Building

Requires the Android SDK (compileSdk 34) and JDK 17.

```bash
# Point the build at your SDK (or set sdk.dir in local.properties)
export ANDROID_HOME=/path/to/Android/Sdk

# Debug APK
./gradlew assembleDebug

# Install on a connected device/emulator
./gradlew installDebug
```

The output APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## Usage

1. Enable your phone's Wi-Fi hotspot and connect a device to it.
2. Open HotspotHacker — it auto-detects the hotspot IP (or enter it manually).
3. (Optional) Toggle **Carrier Bypass (VPN)** and accept the VPN prompt.
4. Tap **Start Proxy**.
5. On the connected device, set the proxy to the shown `ip:port` (scan the QR
   code or follow the TV setup guide).

## Permissions

- `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE` —
  networking and hotspot detection
- `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_CONNECTED_DEVICE` — keep the proxy
  running
- `BIND_VPN_SERVICE` — carrier-bypass VPN
- `POST_NOTIFICATIONS` — foreground-service notification (Android 13+)

## Note

Tethering and how it may be used can be governed by your mobile carrier's terms
of service and by local law. Use this app only with your own device and data
plan, and make sure your usage complies with your carrier agreement.
