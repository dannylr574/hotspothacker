package com.hotspothacker.util

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.util.Hashtable

object QRCodeGenerator {
    
    /**
     * Generate a QR code bitmap for the given text
     */
    fun generateQRCode(text: String, size: Int = 512): Bitmap? {
        return try {
            val hints = Hashtable<EncodeHintType, Any>().apply {
                put(EncodeHintType.MARGIN, 1)
            }
            
            val writer = QRCodeWriter()
            val bitMatrix = writer.encode(text, BarcodeFormat.QR_CODE, size, size, hints)
            
            val width = bitMatrix.width
            val height = bitMatrix.height
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
            
            for (x in 0 until width) {
                for (y in 0 until height) {
                    bitmap.setPixel(x, y, if (bitMatrix[x, y]) Color.BLACK else Color.WHITE)
                }
            }
            
            bitmap
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
    
    /**
     * Generate proxy configuration text for QR code
     */
    fun generateProxyConfigText(ip: String, port: Int): String {
        return "PROXY:$ip:$port"
    }
    
    /**
     * Generate WiFi connection text (for reference)
     */
    fun generateWiFiConfigText(ssid: String, password: String): String {
        return "WIFI:S:$ssid;T:WPA;P:$password;;"
    }
}
