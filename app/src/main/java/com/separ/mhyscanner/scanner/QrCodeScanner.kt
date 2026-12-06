package com.separ.mhyscanner.scanner

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter

class QrCodeScanner {
    private val reader = QRCodeReader()

    private val fastHints: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.CHARACTER_SET to "UTF-8"
    )

    private val harderHints: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.CHARACTER_SET to "UTF-8",
        DecodeHintType.TRY_HARDER to true
    )

    fun decodeYPlane(yBytes: ByteArray, width: Int, height: Int, tryHarder: Boolean): String? {
        if (yBytes.size < width * height || width <= 0 || height <= 0) return null
        val source = PlanarYUVLuminanceSource(
            yBytes,
            width,
            height,
            0,
            0,
            width,
            height,
            false
        )
        val hints = if (tryHarder) harderHints else fastHints

        // 1. Primary fast HybridBinarizer
        try {
            val res = reader.decode(BinaryBitmap(HybridBinarizer(source)), hints)
            if (!res.text.isNullOrEmpty()) return res.text
        } catch (_: Exception) {
        } finally {
            reader.reset()
        }

        // 2. Fallback GlobalHistogramBinarizer (handles high-contrast overlays well)
        if (tryHarder) {
            try {
                val res = reader.decode(BinaryBitmap(GlobalHistogramBinarizer(source)), hints)
                if (!res.text.isNullOrEmpty()) return res.text
            } catch (_: Exception) {
            } finally {
                reader.reset()
            }
        }
        return null
    }

    companion object {
        fun yPlaneToPreviewBitmap(yBytes: ByteArray, width: Int, height: Int, maxWidth: Int = 480): Bitmap {
            val step = (width / maxWidth).coerceAtLeast(1)
            val outW = (width / step).coerceAtLeast(1)
            val outH = (height / step).coerceAtLeast(1)
            val pixels = IntArray(outW * outH)
            var idx = 0
            for (y in 0 until outH) {
                val srcRow = (y * step) * width
                for (x in 0 until outW) {
                    val luma = yBytes[srcRow + x * step].toInt() and 0xFF
                    pixels[idx++] = (0xFF shl 24) or (luma shl 16) or (luma shl 8) or luma
                }
            }
            return Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
        }

        fun generateQrBitmap(content: String, sizePx: Int = 512): Bitmap {
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
            val pixels = IntArray(sizePx * sizePx)
            for (y in 0 until sizePx) {
                val offset = y * sizePx
                for (x in 0 until sizePx) {
                    pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            return Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888)
        }
    }
}
