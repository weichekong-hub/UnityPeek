package dev.unitypeek.core.unity

/** 生成带偏移与 ASCII 列的十六进制视图，用于「原始」标签页展示。 */
fun formatHexDump(data: ByteArray, maxBytes: Int = 16 * 1024): String {
    val n = minOf(data.size, maxBytes)
    if (n == 0) return "(空)"
    val sb = StringBuilder(n / 16 * 80 + 64)
    var i = 0
    while (i < n) {
        val lineStart = i
        val offset = String.format("%08X  ", lineStart)
        sb.append(offset)

        // 16 字节的 hex
        val lineEnd = minOf(i + 16, n)
        for (j in 0 until 16) {
            val idx = lineStart + j
            if (idx < lineEnd) {
                sb.append(String.format("%02X ", data[idx].toInt() and 0xFF))
            } else {
                sb.append("   ")
            }
            if (j == 7) sb.append(' ')
        }

        sb.append(" |")

        // ASCII 列
        for (j in 0 until 16) {
            val idx = lineStart + j
            if (idx < lineEnd) {
                val c = data[idx].toInt() and 0xFF
                sb.append(if (c in 32..126) c.toChar() else '.')
            }
        }
        sb.append('|')
        sb.append('\n')
        i += 16
    }

    if (data.size > n) {
        sb.append("… 仅显示前 ${n} 字节，共 ${data.size} 字节\n")
    }
    return sb.toString()
}