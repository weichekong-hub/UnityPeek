package dev.unitypeek.core.unity

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream

/**
 * Texture2D 的字段结构（按 Unity 序列化顺序）：
 *
 *   m_ObjectHideFlags(u32) [v?]
 *   m_GameObject(PPtr)  4 + 8
 *   m_Name(string)
 *   m_ForcedFallbackFormat(i32)   // 2019+
 *   m_DownscaleFallback(bool)     // 2020+
 *   m_IsAlphaChannelOptional(bool)// 2020.2+
 *   m_Width(i32) m_Height(i32)
 *   m_CompleteImageSize(u32)      // 旧版本叫 m_MipMap / m_ImageDataSize 语义不同
 *   m_Mips(i32)
 *   m_IsReadable(bool)
 *   m_ImageDataSize(i32)          // 2017.2+
 *   image data(byte[])
 *   m_StreamData { path(string), offset(u64), size(u32) }
 *
 * 因为版本差异很大，这里优先走 TypeTree；只有无 TypeTree 时才用启发式。
 */
object TextureExporter {

    class TextureInfo(
        val name: String,
        val width: Int,
        val height: Int,
        val format: Int,
        val formatName: String,
        val pixelBytes: ByteArray,
        val mipCount: Int,
        val streamPath: String,
        val streamOffset: Long,
        val streamSize: Long,
        val usedTypeTree: Boolean,
    )

    class DecodeResult(
        val bitmap: Bitmap?,
        val meta: TextureInfo?,
        val message: String,
    )

    fun decode(
        asset: AssetItem,
        streamProvider: ((String) -> ByteArray?)? = null,
    ): DecodeResult {
        val info = try {
            readTexture(asset, streamProvider)
        } catch (e: Exception) {
            return DecodeResult(null, null, "读取纹理信息失败：${e.message ?: e.javaClass.simpleName}")
        }

        if (info.width <= 0 || info.height <= 0) {
            return DecodeResult(null, info, "宽高信息缺失，无法解码")
        }

        if (info.pixelBytes.isEmpty()) {
            val hint = if (info.streamPath.isNotBlank()) {
                "像素位于外部文件 ${info.streamPath.substringAfterLast('/')}，请先「载入 .resS」"
            } else {
                "未找到像素数据"
            }
            return DecodeResult(null, info, hint)
        }

        if (!TextureDecoder.isDecodable(info.format)) {
            return DecodeResult(
                null,
                info,
                "格式 ${info.formatName} 需要专用解码器，可导出原始像素",
            )
        }

        val bitmap = try {
            TextureDecoder.toBitmap(info.format, info.width, info.height, info.pixelBytes)
        } catch (e: Exception) {
            null
        }

        return if (bitmap == null) {
            DecodeResult(null, info, "解码失败（数据长度 ${info.pixelBytes.size} 字节，与尺寸不匹配）")
        } else {
            DecodeResult(bitmap, info, "解码成功：${info.width}×${info.height} ${info.formatName}")
        }
    }

    fun readTexture(
        asset: AssetItem,
        streamProvider: ((String) -> ByteArray?)?,
    ): TextureInfo {
        val tree = asset.typeTree
        return if (tree != null) {
            readWithTypeTree(asset, tree, streamProvider)
        } else {
            readByHeuristic(asset, streamProvider)
        }
    }

    // ---------------- TypeTree 精确读取 ----------------

    private fun readWithTypeTree(
        asset: AssetItem,
        tree: TypeTree,
        streamProvider: ((String) -> ByteArray?)?,
    ): TextureInfo {
        val r = UReader(asset.rawBytes, 0, bigEndian = false)

        var name = ""
        var width = 0
        var height = 0
        var format = 0
        var mipCount = 1
        var pixelStart = -1
        var pixelLen = 0
        var streamPath = ""
        var streamOffset = 0L
        var streamSize = 0L

        fun readString(): String {
            val len = r.i32()
            if (len < 0 || len > 8192 || len > r.remaining()) return ""
            val s = r.stringOfLength(len)
            r.align(4)
            return s
        }

        fun walk(node: TypeTreeNode) {
            when {
                node.children.isEmpty() -> {
                    when (node.name) {
                        "m_Name" -> name = readString()
                        "m_Width" -> width = r.i32()
                        "m_Height" -> height = r.i32()
                        "m_TextureFormat" -> format = r.i32()
                        "m_Mips" -> mipCount = r.i32()
                        "m_MipCount" -> mipCount = r.i32()
                        "path" -> streamPath = readString()
                        "offset" -> streamOffset = r.i64()
                        "size" -> streamSize = r.u32()
                        else -> if (node.byteSize in 1..2048) r.skip(node.byteSize)
                    }
                }

                node.isArrayType -> {
                    if (node.name == "image data") {
                        val count = r.i32()
                        pixelStart = r.pos
                        pixelLen = count.coerceIn(0, r.remaining())
                        r.skip(pixelLen)
                    } else {
                        val dataNode = node.children.firstOrNull { it.name == "data" }
                            ?: node.children.lastOrNull()
                        val count = r.i32()
                        if (dataNode != null && count in 0..1_000_000) {
                            repeat(count) {
                                walk(dataNode)
                                if (dataNode.align > 1) r.align(dataNode.align)
                            }
                        }
                    }
                }

                else -> {
                    for (c in node.children) walk(c)
                }
            }
            // 每个字段结束后按 kAlignBytes 对齐，否则后续字段会整体偏移
            if (node.align > 1) r.align(node.align)
        }

        walk(tree.root)

        var pixels = if (pixelStart >= 0 && pixelLen > 0) {
            asset.rawBytes.copyOfRange(pixelStart, pixelStart + pixelLen)
        } else {
            ByteArray(0)
        }

        // 流式数据（.resS / .resource）
        if (pixels.isEmpty() && streamPath.isNotBlank() && streamSize > 0) {
            val key = streamPath.substringAfterLast('/')
            val stream = streamProvider?.invoke(key) ?: streamProvider?.invoke(streamPath)
            if (stream != null && streamOffset >= 0 &&
                streamOffset + streamSize <= stream.size.toLong()
            ) {
                pixels = stream.copyOfRange(
                    streamOffset.toInt(),
                    (streamOffset + streamSize).toInt()
                )
            }
        }

        // 只取最大 mip 用于预览（后续 mip 是缩小图，不需要）
        val expectedBase = estimateBaseSize(width, height, format)
        if (expectedBase != null && pixels.size > expectedBase) {
            pixels = pixels.copyOf(expectedBase)
        }

        return TextureInfo(
            name = name,
            width = width,
            height = height,
            format = format,
            formatName = TextureDecoder.formatName(format),
            pixelBytes = pixels,
            mipCount = mipCount,
            streamPath = streamPath,
            streamOffset = streamOffset,
            streamSize = streamSize,
            usedTypeTree = true,
        )
    }

    /** 估算基础 mip 所需字节数，用于裁掉后续 mip 数据 */
    private fun estimateBaseSize(width: Int, height: Int, format: Int): Int? {
        if (width <= 0 || height <= 0) return null
        return when (format) {
            TextureFormat.RGBA32, TextureFormat.ARGB32, TextureFormat.BGRA32 ->
                width * height * 4
            TextureFormat.RGB24 -> width * height * 3
            TextureFormat.ALPHA8, TextureFormat.R8 -> width * height
            TextureFormat.RGB565, TextureFormat.RGBA4444, TextureFormat.ARGB4444, TextureFormat.R16 ->
                width * height * 2
            TextureFormat.RGBAHalf -> width * height * 8
            TextureFormat.RGBAFloat -> width * height * 16
            TextureFormat.DXT1, TextureFormat.DXT1Crunched ->
                ((width + 3) / 4) * ((height + 3) / 4) * 8
            TextureFormat.DXT5, TextureFormat.DXT5Crunched ->
                ((width + 3) / 4) * ((height + 3) / 4) * 16
            TextureFormat.ETC_RGB4 ->
                ((width + 3) / 4) * ((height + 3) / 4) * 8
            TextureFormat.ETC2_RGB, TextureFormat.ETC2_RGBA1, TextureFormat.ETC2_RGBA8 ->
                (((width + 3) / 4) * ((height + 3) / 4)) * if (format == TextureFormat.ETC2_RGB) 8 else 16
            TextureFormat.ASTC_RGB_4x4, TextureFormat.ASTC_RGBA_4x4 ->
                ((width + 3) / 4) * ((height + 3) / 4) * 16
            else -> null
        }
    }

    // ---------------- 无 TypeTree 的兜底 ----------------

    /**
     * 没有 TypeTree 时（国内发行包常见剥离），按经典布局尝试定位。
     *
     * 做法：
     *  1) 跳过 m_GameObject + m_Name，得到起点
     *  2) 在起点后的一小段里搜索"看起来合法"的 (width, height) 连续两个 i32
     *  3) 用 m_ImageDataSize 或剩余长度推断像素范围
     */
    private fun readByHeuristic(
        asset: AssetItem,
        streamProvider: ((String) -> ByteArray?)?,
    ): TextureInfo {
        val data = asset.rawBytes
        val r = UReader(data, 0, bigEndian = false)

        // m_GameObject(PPtr) = 12 字节（fileID 4 + pathID 8）
        r.skip(12)
        val nameLen = r.i32()
        val name = if (nameLen in 0..4096 && nameLen <= r.remaining()) {
            r.stringOfLength(nameLen).also { r.align(4) }
        } else ""

        val searchStart = r.pos
        val searchEnd = minOf(data.size - 8, searchStart + 64)

        var width = 0
        var height = 0
        var formatGuess = 0
        var dimPos = -1

        var p = searchStart
        while (p <= searchEnd) {
            val w = readI32(data, p, false)
            val h = readI32(data, p + 4, false)
            if (w in 1..16384 && h in 1..16384) {
                // 再往后若干字节里找一个合法的 TextureFormat
                val fmt = readI32(data, p + 8, false)
                val sizeField = readI32(data, p + 12, false)
                if (fmt in 1..70 && sizeField >= -1) {
                    width = w
                    height = h
                    formatGuess = fmt
                    dimPos = p
                    break
                }
            }
            p += 4
        }

        if (dimPos < 0) {
            return TextureInfo(
                name, 0, 0, 0, "unknown", ByteArray(0), 1, "", 0, 0, false
            )
        }

        // 在 dimPos 之后找 image data：长度为 i32，且其后数据量足够
        var pixels = ByteArray(0)
        var mipCount = 1
        var streamPath = ""
        var streamOffset = 0L
        var streamSize = 0L

        // 记录可能出现的 mips / imageDataSize
        val head = dimPos + 8
        for (offset in listOf(8, 12, 16, 20, 24, 28)) {
            val pos = head + offset
            if (pos + 4 > data.size) break
            val candidate = readI32(data, pos, false)
            if (candidate in 1..(data.size - pos - 4) && candidate >= (width * height / 8)) {
                // 候选长度可能包含后续 mip；先按基础 mip 估算截断
                val base = estimateBaseSize(width, height, formatGuess)
                val take = if (base != null) minOf(candidate, base) else candidate
                pixels = data.copyOfRange(pos + 4, pos + 4 + take)
                break
            }
        }

        // 尝试解析末尾的 streamData（path + offset + size）
        if (pixels.isEmpty()) {
            val tailFrom = maxOf(dimPos + 8, data.size - 512)
            var q = tailFrom
            while (q + 4 < data.size) {
                val len = readI32(data, q, false)
                if (len in 1..260 && q + 4 + len + 12 <= data.size) {
                    val maybePath = String(data, q + 4, len, Charsets.UTF_8)
                    if (maybePath.matches(Regex(""".*\.(resS|resource|assets)$"""))) {
                        streamPath = maybePath
                        streamOffset = readI64(data, q + 4 + len, false)
                        streamSize = readI32(data, q + 4 + len + 8, false).toLong() and 0xFFFFFFFFL
                        break
                    }
                }
                q += 4
            }
            if (streamPath.isNotBlank() && streamSize > 0) {
                val key = streamPath.substringAfterLast('/')
                val stream = streamProvider?.invoke(key) ?: streamProvider?.invoke(streamPath)
                if (stream != null && streamOffset >= 0 &&
                    streamOffset + streamSize <= stream.size.toLong()
                ) {
                    pixels = stream.copyOfRange(
                        streamOffset.toInt(), (streamOffset + streamSize).toInt()
                    )
                }
            }
        }

        return TextureInfo(
            name = name,
            width = width,
            height = height,
            format = formatGuess,
            formatName = TextureDecoder.formatName(formatGuess),
            pixelBytes = pixels,
            mipCount = mipCount,
            streamPath = streamPath,
            streamOffset = streamOffset,
            streamSize = streamSize,
            usedTypeTree = false,
        )
    }

    private fun readI32(data: ByteArray, pos: Int, bigEndian: Boolean): Int {
        if (pos < 0 || pos + 4 > data.size) return Int.MIN_VALUE
        return if (bigEndian) {
            ((data[pos].toInt() and 0xFF) shl 24) or
                ((data[pos + 1].toInt() and 0xFF) shl 16) or
                ((data[pos + 2].toInt() and 0xFF) shl 8) or
                (data[pos + 3].toInt() and 0xFF)
        } else {
            ((data[pos + 3].toInt() and 0xFF) shl 24) or
                ((data[pos + 2].toInt() and 0xFF) shl 16) or
                ((data[pos + 1].toInt() and 0xFF) shl 8) or
                (data[pos].toInt() and 0xFF)
        }
    }

    private fun readI64(data: ByteArray, pos: Int, bigEndian: Boolean): Long {
        if (pos < 0 || pos + 8 > data.size) return -1
        var v = 0L
        if (bigEndian) {
            for (i in 0 until 8) v = (v shl 8) or (data[pos + i].toLong() and 0xFF)
        } else {
            for (i in 7 downTo 0) v = (v shl 8) or (data[pos + i].toLong() and 0xFF)
        }
        return v
    }

    fun toPng(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }
}

/**
 * TextAsset 结构：m_GameObject(PPtr) + m_Name(string) + m_Script(string 或 byte[]) + m_PathName(string)
 */
object TextAssetExporter {

    class TextResult(val name: String, val content: String, val bytes: ByteArray)

    fun read(asset: AssetItem): TextResult {
        val r = UReader(asset.rawBytes, 0, bigEndian = false)
        r.skip(12) // m_GameObject

        val nameLen = r.i32()
        val name = if (nameLen in 0..4096 && nameLen <= r.remaining()) {
            r.stringOfLength(nameLen).also { r.align(4) }
        } else ""

        val len = r.i32()
        if (len < 0 || len > r.remaining()) {
            return TextResult(if (name.isBlank()) asset.displayName else name, "", ByteArray(0))
        }
        val bytes = r.readBytes(len)

        val content = try {
            val s = String(bytes, Charsets.UTF_8)
            val controls = s.count { it.isISOControl() && it != '\n' && it != '\r' && it != '\t' }
            if (controls <= 2) s else ""
        } catch (e: Exception) {
            ""
        }

        return TextResult(if (name.isBlank()) asset.displayName else name, content, bytes)
    }
}