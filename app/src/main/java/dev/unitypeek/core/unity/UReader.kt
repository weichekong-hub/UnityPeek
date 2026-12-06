package dev.unitypeek.core.unity

/**
 * 带字节序与对齐控制的二进制游标。
 *
 * Unity 的不同结构使用了不同字节序，这一点非常容易被忽略：
 *  - UnityFS（Bundle）头部：大端
 *  - SerializedFile 头部与元数据：大端
 *  - 对象数据（Object 的 body）：小端
 *  - UnityWeb：大端
 * 所以这里必须显式指定 endian，而不是全局固定。
 */
class UReader(
    val data: ByteArray,
    var pos: Int = 0,
    var bigEndian: Boolean = true,
    val base: Int = 0,
) {
    val size: Int get() = data.size

    fun remaining(): Int = data.size - pos

    fun seek(p: Int) {
        require(p in 0..data.size) { "seek 越界: $p (size=${data.size})" }
        pos = p
    }

    fun skip(n: Int) {
        require(n >= 0) { "skip 长度非法: $n" }
        seek(pos + n)
    }

    /** Unity 的对齐规则：读取位置向上对齐到 align。 */
    fun align(align: Int) {
        val rem = (pos - base) % align
        if (rem != 0) pos += align - rem
    }

    fun readBytes(n: Int): ByteArray {
        require(n >= 0) { "长度非法: $n" }
        require(pos + n <= data.size) { "读取越界: 需要 $n，剩余 ${data.size - pos}" }
        val out = data.copyOfRange(pos, pos + n)
        pos += n
        return out
    }

    fun u8(): Int {
        require(pos < data.size) { "读取越界(1)" }
        return data[pos++].toInt() and 0xFF
    }

    fun i8(): Int {
        require(pos < data.size) { "读取越界(1)" }
        return data[pos++].toInt()
    }

    fun u16(): Int = readInt(2)

    fun i16(): Int = readInt(2).toShort().toInt()

    fun u32(): Long = readInt(4).toLong() and 0xFFFFFFFFL

    fun i32(): Int = readInt(4)

    fun u64(): Long = readLong(8)

    fun i64(): Long = readLong(8)

    private fun readInt(bytes: Int): Int {
        if (pos + bytes > data.size) {
            throw UnityParseException("读取越界: 需要 $bytes 字节，剩余 ${data.size - pos}")
        }
        var v = 0L
        if (bigEndian) {
            for (i in 0 until bytes) v = (v shl 8) or (data[pos + i].toLong() and 0xFF)
        } else {
            for (i in bytes - 1 downTo 0) v = (v shl 8) or (data[pos + i].toLong() and 0xFF)
        }
        pos += bytes
        return v.toInt()
    }

    fun readLong(bytes: Int): Long {
        if (pos + bytes > data.size) {
            throw UnityParseException("读取越界: 需要 $bytes 字节，剩余 ${data.size - pos}")
        }
        var v = 0L
        if (bigEndian) {
            for (i in 0 until bytes) v = (v shl 8) or (data[pos + i].toLong() and 0xFF)
        } else {
            for (i in bytes - 1 downTo 0) v = (v shl 8) or (data[pos + i].toLong() and 0xFF)
        }
        pos += bytes
        return v
    }

    fun f32(): Float = Float.fromBits(readInt(4))

    fun f64(): Double = Double.fromBits(readLong(8))

    /** Unity 的 bool 是单字节，但有 1/2/4 字节对齐的变体，统一按 1 字节处理。 */
    fun bool(): Boolean = u8() != 0

    fun cstring(): String {
        val start = pos
        while (pos < data.size && data[pos] != 0.toByte()) pos++
        val s = String(data, start, pos - start, Charsets.UTF_8)
        if (pos < data.size) pos++ // 跳过结尾的 \0
        return s
    }

    fun stringOfLength(n: Int): String {
        val b = readBytes(n)
        return String(b, Charsets.UTF_8)
    }
}

class UnityParseException(message: String) : Exception(message)

fun ByteArray.toHex(maxBytes: Int = 64): String {
    val n = minOf(size, maxBytes)
    val sb = StringBuilder()
    for (i in 0 until n) {
        sb.append(String.format("%02X ", this[i].toInt() and 0xFF))
        if ((i + 1) % 16 == 0 && i + 1 < n) sb.append('\n')
    }
    if (size > maxBytes) sb.append("… (+${size - maxBytes})")
    return sb.toString().trim()
}
