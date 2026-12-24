package io.github.mooncam.app

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.InflaterInputStream

/**
 * 增量更新补丁还原（MOONPATCH1 格式，生成侧 make-delta.py）。
 *
 * 差分算法是 bsdiff，补丁三块（control/diff/extra）用 zlib 压缩——
 * Android 标准库有 Inflater 没 bzip2，所以生成时换成 zlib，
 * App 端纯 Kotlin 还原，零新依赖。
 *
 * 流式还原：旧包随机读、diff/extra 顺序解压、输出顺序写，
 * 不把三个 34MB 数组同时压进堆。还原后由调用方验 sha256，
 * 对不上就删掉回落全量下载，绝不拿坏包去安装。
 */
internal object MoonBsPatch {
    private const val MAGIC = "MOONPATCH1"
    private const val HEADER_BYTES = 44 // magic 10 + 保留 2 + 四个 8 字节小端长度

    /** Blocking; call off the main thread. Throws IOException on any malformed patch. */
    fun apply(oldApk: File, patch: File, out: File) {
        // 三块必须各开一条独立文件流、按偏移定位，绝不能共用一条顺序流：
        // diff/extra 在控制步里交错消费，而 InflaterInputStream 会预读缓冲、
        // 且只读够解压所需字节就停，共用顺序流时下一块的起始位置必然错位
        // （2026-12-24 真机实测：补丁下完 extra 块 incorrect header check，
        // 静默回落全量；JVM 同逻辑复现一致）。
        val header = ByteArray(HEADER_BYTES)
        FileInputStream(patch).use { readFully(it, header) }
        run {
            require(String(header, 0, MAGIC.length, Charsets.US_ASCII) == MAGIC) {
                "补丁格式不认识"
            }
            val ctrlLen = littleEndian(header, 12)
            val diffLen = littleEndian(header, 20)
            val extraLen = littleEndian(header, 28)
            val newSize = littleEndian(header, 36)
            require(ctrlLen in 0..patch.length() && diffLen in 0..patch.length() &&
                extraLen in 0..patch.length() && newSize in 1..(512L * 1024 * 1024)) {
                "补丁头不合规"
            }
            require(HEADER_BYTES + ctrlLen + diffLen + extraLen == patch.length()) {
                "补丁长度对不上"
            }
            val ctrl = InflaterInputStream(
                blockStream(patch, HEADER_BYTES.toLong(), ctrlLen)
            ).use { it.readBytes() }
            require(ctrl.size % 24 == 0) { "补丁控制块不合规" }
            val diff = InflaterInputStream(
                blockStream(patch, HEADER_BYTES + ctrlLen, diffLen)
            )
            val extra = InflaterInputStream(
                blockStream(patch, HEADER_BYTES + ctrlLen + diffLen, extraLen)
            )
            try {
            RandomAccessFile(oldApk, "r").use { old ->
                BufferedOutputStream(out.outputStream(), 64 * 1024).use { sink ->
                    var oldPos = 0L
                    var written = 0L
                    var ctrlPos = 0
                    val diffBuf = ByteArray(64 * 1024)
                    val oldBuf = ByteArray(64 * 1024)
                    while (written < newSize) {
                        require(ctrlPos + 24 <= ctrl.size) { "补丁控制块提前结束" }
                        val x = offtin(ctrl, ctrlPos)
                        val y = offtin(ctrl, ctrlPos + 8)
                        val z = offtin(ctrl, ctrlPos + 16)
                        ctrlPos += 24
                        require(x >= 0 && y >= 0 && written + x + y <= newSize) {
                            "补丁控制数据不合规"
                        }
                        // diff 段：新字节 = diff 字节 + 旧包同位置字节（越界按 0）。
                        var left = x
                        var pos = oldPos
                        while (left > 0) {
                            val chunk = minOf(left, diffBuf.size.toLong()).toInt()
                            readFully(diff, diffBuf, chunk)
                            val oldChunk = readOld(old, pos, oldBuf, chunk)
                            for (i in 0 until chunk) {
                                val o = if (i < oldChunk) oldBuf[i].toInt() else 0
                                diffBuf[i] = (diffBuf[i].toInt() + o).toByte()
                            }
                            sink.write(diffBuf, 0, chunk)
                            left -= chunk
                            pos += chunk
                        }
                        oldPos += x
                        written += x
                        // extra 段：原样写入。
                        left = y
                        while (left > 0) {
                            val chunk = minOf(left, diffBuf.size.toLong()).toInt()
                            readFully(extra, diffBuf, chunk)
                            sink.write(diffBuf, 0, chunk)
                            left -= chunk
                        }
                        oldPos += z
                        written += y
                    }
                }
            }
            } finally {
                runCatching { diff.close() }
                runCatching { extra.close() }
            }
            require(out.length() == newSize) { "还原结果大小对不上" }
        }
    }

    /** 打开补丁文件并定位到 [offset]，只放行随后 [len] 字节（独立流，互不串位）。 */
    private fun blockStream(patch: File, offset: Long, len: Long): java.io.InputStream {
        val input = FileInputStream(patch)
        var left = offset
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped > 0) {
                left -= skipped
            } else {
                if (input.read() < 0) {
                    input.close()
                    throw IOException("补丁提前结束")
                }
                left--
            }
        }
        return BoundedInputStream(input, len)
    }

    /** 读旧包 [pos, pos+len) 到 buf，越界部分不读，返回实际读到的字节数。 */
    private fun readOld(old: RandomAccessFile, pos: Long, buf: ByteArray, len: Int): Int {
        if (pos >= old.length() || pos + len <= 0) return 0
        val start = maxOf(pos, 0L)
        val count = minOf(pos + len, old.length()) - start
        if (count <= 0) return 0
        // pos 为负时 buf 前段对应旧包之外的 0，整体后移对齐。
        val offset = (start - pos).toInt()
        for (i in 0 until offset) buf[i] = 0
        old.seek(start)
        var done = 0
        while (done < count) {
            val n = old.read(buf, offset + done, (count - done).toInt())
            if (n < 0) break
            done += n
        }
        return offset + done
    }

    private fun readFully(input: java.io.InputStream, buf: ByteArray, len: Int = buf.size) {
        var done = 0
        while (done < len) {
            val n = input.read(buf, done, len - done)
            if (n < 0) throw IOException("补丁提前结束")
            done += n
        }
    }

    private fun littleEndian(buf: ByteArray, offset: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) v = (v shl 8) or (buf[offset + i].toLong() and 0xFF)
        return v
    }

    /** bsdiff 的 8 字节有符号整数（小端，最高位为符号）。 */
    private fun offtin(buf: ByteArray, offset: Int): Long {
        var v = (buf[offset + 7].toLong() and 0x7F)
        for (i in 6 downTo 0) v = v * 256 + (buf[offset + i].toLong() and 0xFF)
        return if (buf[offset + 7].toInt() and 0x80 != 0) -v else v
    }

    /** 只放行前 [limit] 字节的流，让三块 zlib 数据在同一文件里顺序解压。 */
    private class BoundedInputStream(
        private val inner: java.io.InputStream,
        private var remaining: Long,
    ) : java.io.InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val b = inner.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(buf: ByteArray, offset: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val n = inner.read(buf, offset, minOf(len.toLong(), remaining).toInt())
            if (n > 0) remaining -= n
            return n
        }
    }
}
