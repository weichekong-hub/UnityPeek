package dev.unitypeek.core.unity

import org.tukaani.xz.LZMAInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Unity 的 LZMA 压缩块。
 *
 * 与 .lzma 文件格式一致：数据前 5 字节是属性头
 *   1 字节 props + 4 字节字典大小（小端）
 * 因此直接把整段数据交给 LZMAInputStream 即可（它自带属性头解析）。
 *
 * 若解压长度未知，用 `-1` 让 xz 自行读到流结束。
 */
object Lzma {

    fun decompress(src: ByteArray, expectedSize: Int = -1): ByteArray {
        require(src.size > 5) { "LZMA 数据太短: ${src.size} 字节" }

        val payload = ByteArrayInputStream(src)
        val stream = LZMAInputStream(payload, expectedSize.toLong())

        stream.use { ins ->
            val out = ByteArrayOutputStream(
                if (expectedSize in 1..(1 shl 28)) expectedSize else 64 * 1024
            )
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = try {
                    ins.read(buf)
                } catch (e: Exception) {
                    // 末尾数据截断时尽量返回已解出的部分
                    break
                }
                if (n <= 0) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }
}