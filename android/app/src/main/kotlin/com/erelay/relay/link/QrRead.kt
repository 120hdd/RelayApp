package com.erelay.relay.link

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/** The QR code in one camera frame: [grey] is its brightness, a byte a pixel, whatever follows it ignored. */
object QrRead {
    private val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true)

    fun read(grey: ByteArray, w: Int, h: Int): String? = try {
        val seen = PlanarYUVLuminanceSource(grey, w, h, 0, 0, w, h, false)
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(seen)), hints).text
    } catch (e: Exception) {
        // Nothing found, or half of one: the next frame is a moment away.
        null
    }
}
