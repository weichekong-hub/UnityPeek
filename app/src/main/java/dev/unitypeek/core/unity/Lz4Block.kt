package dev.unitypeek.core.unity

/**
 * LZ4 block 解码器（**不是** LZ4 frame）。
 *
 * 为什么不能直接用现有库：Unity 的 UnityFS 把每个 block 单独用 LZ4 block 格式压缩，
 * 没有 frame 头（magic/checksum），所以 LZ4FrameInputStream 之类完全不可用。
 *
 * block 格式：
 *   循环 {
 *     token: 高 4 位 = 字面量长度, 低 4 位 = 匹配长度 - 4
 *     若高 4 位 == 15，继续读字节累加（遇到 <255 结束）
 *     字面量字节 × literalLen
 *     若已到末尾 → 结束
 *     offset: 2 字节小端
 *     matchLen 同理扩展（低 4 位 == 15 时继续累加）
 *     从 out[当前位置 - offset] 复制 matchLen + 4 字节
 *   }
 */
object Lz4Block {

    fun decompress(src: ByteArray, dstSize: Int): ByteArray =
        decompress(src, 0, src.size, dstSize)

    fun decompress(src: ByteArray, srcOffset: Int, srcLength: Int, dstSize: Int): ByteArray {
        require(dstSize >= 0) { "目标长度非法: $dstSize" }
        if (dstSize == 0) return ByteArray(0)

        val dst = ByteArray(dstSize)
        val srcEnd = minOf(srcOffset + srcLength, src.size)
        var si = srcOffset
        var di = 0

        while (si < srcEnd) {
            val token = src[si].toInt() and 0xFF
            si++

            // ---- 字面量 ----
            var literalLen = token ushr 4
            if (literalLen == 15) {
                while (si < srcEnd) {
                    val b = src[si].toInt() and 0xFF
                    si++
                    literalLen += b
                    if (b != 255) break
                }
            }

            if (literalLen > 0) {
                // 超出边界时截断（某些打包器的最后一个 block 会略超）
                val available = srcEnd - si
                val take = minOf(literalLen, available, dstSize - di)
                if (take > 0) {
                    System.arraycopy(src, si, dst, di, take)
                    di += take
                }
                si += literalLen
                if (di >= dstSize) break
            }

            // 字面量后若已无数据，说明这是最后一个 block
            if (si + 2 > srcEnd) break

            // ---- 匹配偏移 ----
            val offset = (src[si].toInt() and 0xFF) or ((src[si + 1].toInt() and 0xFF) shl 8)
            si += 2
            if (offset <= 0 || offset > di) break // 数据损坏，安全退出

            // ---- 匹配长度 ----
            var matchLen = token and 0x0F
            if (matchLen == 15) {
                while (si < srcEnd) {
                    val b = src[si].toInt() and 0xFF
                    si++
                    matchLen += b
                    if (b != 255) break
                }
            }
            matchLen += 4 // MINMATCH

            var srcPos = di - offset
            var remaining = matchLen
            while (remaining > 0 && di < dstSize) {
                dst[di] = dst[srcPos]
                di++
                srcPos++
                remaining--
            }
            if (di >= dstSize) break
        }

        return if (di == dstSize) dst else dst.copyOf(di)
    }
}