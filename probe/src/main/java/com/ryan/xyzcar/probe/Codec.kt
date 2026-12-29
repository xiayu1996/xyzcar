package com.ryan.xyzcar.probe

import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** 文本 → deflate → Base45 → 二维码。Base45 只用二维码「字母数字」模式里的字符，比 Base64 省地方 */
object Codec {
    const val PREFIX = "XP1:"
    private const val ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"

    fun pack(text: String): String {
        val out = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        DeflaterOutputStream(out, deflater).use { it.write(text.toByteArray()) }
        deflater.end()
        return PREFIX + base45(out.toByteArray())
    }

    fun base45(bytes: ByteArray): String = buildString(bytes.size * 3 / 2 + 2) {
        var i = 0
        while (i + 1 < bytes.size) {
            val v = (bytes[i].toInt() and 0xFF shl 8) or (bytes[i + 1].toInt() and 0xFF)
            append(ALPHABET[v % 45]).append(ALPHABET[v / 45 % 45]).append(ALPHABET[v / 2025])
            i += 2
        }
        if (i < bytes.size) {
            val v = bytes[i].toInt() and 0xFF
            append(ALPHABET[v % 45]).append(ALPHABET[v / 45])
        }
    }

    /** 不含白边；内容超出二维码容量时返回 null */
    fun matrix(payload: String): BitMatrix? = try {
        val m = Encoder.encode(payload, ErrorCorrectionLevel.M, mapOf(EncodeHintType.CHARACTER_SET to "ISO-8859-1")).matrix
        BitMatrix(m.width, m.height).also { b ->
            for (y in 0 until m.height) for (x in 0 until m.width) if (m.get(x, y).toInt() == 1) b.set(x, y)
        }
    } catch (_: WriterException) {
        null
    }
}
