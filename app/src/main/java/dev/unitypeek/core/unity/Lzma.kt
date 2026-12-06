package dev.unitypeek.core.unity

import org.tukaani.xz.LZMAInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Unity 的 LZMA 压缩块。
 *
 * 注意与 .lzma 文件格式的区别：
 *   .lzma 文件头 = 1 字节 props + 4 字节 dictSize + 8 字节 uncompSize（共 13 字节）
 *   Unity 块头    = 1 字节 props + 4 字节 dictSize（共 5 字节），解压尺寸由块表单独给出
 *
 * 因此不能用带 .lzma 文件头的 LZMAInputStream(in) 重载（它会去读 8 字节尺寸而错位），
 * 而应自行跳过 5 字节头，用「无头原始流」构造：
 *   LZMAInputStream(in, uncompSize, propsByte, dictSize)
 *
 * 若解压长度未知（expectedSize <= 0），传 -1 让解码器依赖流末尾的 EOPM 结束标记。
 */
object Lzma {

    fun decompress(src: ByteArray, expectedSize: Int = -1): ByteArray {
        require(src.size > 5) { "LZMA 数据太短: ${src.size} 字节" }

        val propsByte = src[0]
        var dictSize = 0
        for (i in 0 until 4) {
            dictSize = dictSize or ((src[1 + i].toInt() and 0xFF) shl (8 * i))
        }
        // dictSize 为 0 在部分打包器里表示"未指定"，给个保守下限，避免非法参数
        if (dictSize <= 0) dictSize = 1 shl 20

        val payload = ByteArrayInputStream(src, 5, src.size - 5)
        val uncompSize = if (expectedSize > 0) expectedSize.toLong() else -1L

        val raw = LZMAInputStream(payload, uncompSize, propsByte, dictSize)

        raw.use { ins ->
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