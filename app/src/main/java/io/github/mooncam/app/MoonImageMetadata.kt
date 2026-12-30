package io.github.mooncam.app

import java.io.ByteArrayOutputStream

/**
 * 无损剥离图片元数据段：JPEG 去掉 APP1（EXIF/XMP，含 GPS）、APP12、APP13
 * （Photoshop IRB）和 COM 注释段；PNG 去掉 eXIf 与文本块。像素数据逐字节
 * 保留，不重编码、不降画质。格式不认识或结构损坏时原样返回，绝不弄坏图。
 * 分享相册上传与官方成片落盘前都过一遍，保证定位信息不外泄。
 */
internal object MoonImageMetadata {

    fun isJpeg(bytes: ByteArray): Boolean =
        bytes.size > 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()

    fun isPng(bytes: ByteArray): Boolean =
        bytes.size > 8 && bytes.copyOfRange(0, 8).contentEquals(
            byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))

    /** 剥离后是否仍含元数据段（结构损坏时 strip 原样返回，调用方据此改走重编码/报错）。 */
    fun containsMetadata(bytes: ByteArray): Boolean = when {
        isJpeg(bytes) -> {
            var found = false
            var i = 2
            while (!found && i + 4 <= bytes.size && bytes[i] == 0xFF.toByte()) {
                val marker = bytes[i + 1].toInt() and 0xFF
                if (marker == 0xDA || marker == 0xD9) break
                if (marker == 0x01 || marker in 0xD0..0xD8) { i += 2; continue }
                val length = ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
                if (length < 2 || i + 2 + length > bytes.size) break
                if (marker == 0xE1 || marker == 0xEC || marker == 0xED || marker == 0xFE) found = true
                i += 2 + length
            }
            found
        }
        isPng(bytes) -> {
            var found = false
            var i = 8
            while (!found && i + 12 <= bytes.size) {
                val length = ((bytes[i].toInt() and 0xFF) shl 24) or
                    ((bytes[i + 1].toInt() and 0xFF) shl 16) or
                    ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
                if (length < 0 || i + 12 + length > bytes.size) break
                val type = String(bytes, i + 4, 4, Charsets.US_ASCII)
                if (type in setOf("eXIf", "tEXt", "iTXt", "zTXt")) found = true
                i += 12 + length
                if (type == "IEND") break
            }
            found
        }
        else -> false
    }

    fun strip(bytes: ByteArray): ByteArray = when {
        isJpeg(bytes) -> stripJpeg(bytes)
        isPng(bytes) -> stripPng(bytes)
        else -> bytes
    }

    private fun stripJpeg(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(bytes.size)
        out.write(bytes, 0, 2) // SOI
        var i = 2
        while (i + 4 <= bytes.size) {
            if (bytes[i] != 0xFF.toByte()) return bytes // 结构异常，不动原图
            var marker = bytes[i + 1].toInt() and 0xFF
            // 跳过填充的 0xFF
            var j = i + 1
            while (marker == 0xFF && j + 1 < bytes.size) {
                j++
                marker = bytes[j].toInt() and 0xFF
            }
            if (marker == 0xDA) { // SOS：其后是扫描数据，整段原样保留
                out.write(bytes, i, bytes.size - i)
                return out.toByteArray()
            }
            if (marker == 0xD9 || marker == 0x01 || marker in 0xD0..0xD8) {
                // 无长度字段的独立标记
                out.write(bytes, i, j - i + 1)
                i = j + 1
                continue
            }
            if (j + 3 > bytes.size) return bytes
            val length = ((bytes[j + 1].toInt() and 0xFF) shl 8) or (bytes[j + 2].toInt() and 0xFF)
            if (length < 2 || j + 1 + length > bytes.size) return bytes
            val drop = marker == 0xE1 || marker == 0xEC || marker == 0xED || marker == 0xFE
            if (!drop) out.write(bytes, i, j - i + 1 + length)
            i = j + 1 + length
        }
        return bytes // 没找到 SOS，结构不完整，不动原图
    }

    private fun stripPng(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(bytes.size)
        out.write(bytes, 0, 8)
        var i = 8
        var sawIend = false
        while (i + 12 <= bytes.size) {
            val length = ((bytes[i].toInt() and 0xFF) shl 24) or
                ((bytes[i + 1].toInt() and 0xFF) shl 16) or
                ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
            if (length < 0 || i + 12 + length > bytes.size) return bytes
            val type = String(bytes, i + 4, 4, Charsets.US_ASCII)
            if (type !in setOf("eXIf", "tEXt", "iTXt", "zTXt")) {
                out.write(bytes, i, 12 + length)
            }
            i += 12 + length
            if (type == "IEND") { sawIend = true; break }
        }
        if (!sawIend) return bytes
        if (i < bytes.size) out.write(bytes, i, bytes.size - i)
        return out.toByteArray()
    }
}
