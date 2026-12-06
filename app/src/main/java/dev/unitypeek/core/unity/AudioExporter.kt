package dev.unitypeek.core.unity

/**
 * AudioClip 的导出。
 *
 * Unity 里 AudioClip 的音频数据有两条路径：
 *  1) m_Resource（旧版本）：内联或流式，字段为 m_Offset / m_Size
 *  2) m_StreamData（2017.2+）：{ path, offset, size }，实际数据在 .resS 中
 *
 * m_SourceAudio 一般是 FSB（FMOD Sound Bank）封装，需要再剥一层才能得到
 * 真正的 mp3/ogg/wav/vorbis。这里做 FSB5 抽取，常见于移动端。
 */
object AudioExporter {

    class AudioInfo(
        val name: String,
        val sourceBytes: ByteArray,
        val streamPath: String,
        val streamOffset: Long,
        val streamSize: Long,
        val usedTypeTree: Boolean,
    )

    class ExtractResult(
        val data: ByteArray?,
        val extension: String,
        val message: String,
    )

    fun readClip(
        asset: AssetItem,
        streamProvider: ((String) -> ByteArray?)?,
    ): AudioInfo {
        val tree = asset.typeTree
        if (tree != null) {
            return readWithTypeTree(asset, tree, streamProvider)
        }
        return readHeuristic(asset, streamProvider)
    }

    private fun readWithTypeTree(
        asset: AssetItem,
        tree: TypeTree,
        streamProvider: ((String) -> ByteArray?)?,
    ): AudioInfo {
        val r = UReader(asset.rawBytes, 0, bigEndian = false)

        var name = ""
        var sourceBytes = ByteArray(0)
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
                        "path" -> streamPath = readString()
                        "offset" -> streamOffset = r.i64()
                        "size" -> streamSize = r.u32()
                        else -> if (node.byteSize in 1..65536) r.skip(node.byteSize)
                    }
                }

                node.isArrayType -> {
                    val count = r.i32()
                    if (node.name == "m_SourceAudio" || node.name == "m_Resource" ||
                        node.name == "m_AudioData"
                    ) {
                        val take = count.coerceIn(0, r.remaining())
                        sourceBytes = r.readBytes(take)
                    } else {
                        val dataNode = node.children.firstOrNull { it.name == "data" }
                            ?: node.children.lastOrNull()
                        if (dataNode != null && count in 0..1_000_000) {
                            repeat(count) {
                                walk(dataNode)
                                if (dataNode.align > 1) r.align(dataNode.align)
                            }
                        }
                    }
                }

                else -> node.children.forEach { walk(it) }
            }
            if (node.align > 1) r.align(node.align)
        }

        walk(tree.root)

        // 从外部流补齐数据
        if (sourceBytes.isEmpty() && streamPath.isNotBlank() && streamSize > 0) {
            val key = streamPath.substringAfterLast('/')
            val stream = streamProvider?.invoke(key) ?: streamProvider?.invoke(streamPath)
            if (stream != null && streamOffset >= 0 &&
                streamOffset + streamSize <= stream.size.toLong()
            ) {
                sourceBytes = stream.copyOfRange(
                    streamOffset.toInt(), (streamOffset + streamSize).toInt()
                )
            }
        }

        return AudioInfo(
            name = name,
            sourceBytes = sourceBytes,
            streamPath = streamPath,
            streamOffset = streamOffset,
            streamSize = streamSize,
            usedTypeTree = true,
        )
    }

    /**
     * 无 TypeTree 时的兜底：AudioClip 里最可靠的特征是
     * FSB5 头（"FSB5"）或 OggS / RIFF 魔数，直接扫描找。
     */
    private fun readHeuristic(
        asset: AssetItem,
        streamProvider: ((String) -> ByteArray?)?,
    ): AudioInfo {
        val data = asset.rawBytes
        val name = asset.displayName

        // 内联扫描
        scanMagic(data)?.let {
            return AudioInfo(name, data.copyOfRange(it, data.size), "", 0, 0, false)
        }

        // 末尾的 streamData 描述
        var streamPath = ""
        var streamOffset = 0L
        var streamSize = 0L
        var q = maxOf(0, data.size - 512)
        while (q + 4 < data.size) {
            val len = readI32(data, q)
            if (len in 1..260 && q + 4 + len + 12 <= data.size) {
                val candidate = String(data, q + 4, len, Charsets.UTF_8)
                if (candidate.matches(Regex(""".*\.(resS|resource|assets)$"""))) {
                    streamPath = candidate
                    streamOffset = readI64(data, q + 4 + len)
                    streamSize = readI32(data, q + 4 + len + 8).toLong() and 0xFFFFFFFFL
                    break
                }
            }
            q += 4
        }

        var bytes = ByteArray(0)
        if (streamPath.isNotBlank() && streamSize > 0) {
            val key = streamPath.substringAfterLast('/')
            val stream = streamProvider?.invoke(key) ?: streamProvider?.invoke(streamPath)
            if (stream != null && streamOffset >= 0 &&
                streamOffset + streamSize <= stream.size.toLong()
            ) {
                bytes = stream.copyOfRange(
                    streamOffset.toInt(), (streamOffset + streamSize).toInt()
                )
            }
        }

        return AudioInfo(name, bytes, streamPath, streamOffset, streamSize, false)
    }

    /** 在字节流里寻找音频魔数，返回起始下标 */
    private fun scanMagic(data: ByteArray): Int? {
        val magics = listOf(
            "FSB5".toByteArray(Charsets.ISO_8859_1),
            "OggS".toByteArray(Charsets.ISO_8859_1),
            "RIFF".toByteArray(Charsets.ISO_8859_1),
            "ID3".toByteArray(Charsets.ISO_8859_1),
        )
        val limit = minOf(data.size, 4096)
        for (i in 0 until maxOf(0, limit - 4)) {
            for (m in magics) {
                var match = true
                for (j in m.indices) {
                    if (data[i + j] != m[j]) {
                        match = false
                        break
                    }
                }
                if (match) return i
            }
        }
        return null
    }

    /**
     * 把 FSB5 包里的音频子资源剥出来。
     * FSB5 常见采样格式：MPEG(2) / Vorbis(6) / FADPCM / PCM。
     */
    fun extract(info: AudioInfo): ExtractResult {
        val bytes = info.sourceBytes
        if (bytes.isEmpty()) {
            return ExtractResult(null, "", "没有音频数据（可能位于外部 .resS，需先载入）")
        }

        val magic = scanMagic(bytes) ?: return ExtractResult(
            null, "", "未识别的音频格式（原始数据可导出）"
        )
        val body = bytes.copyOfRange(magic, bytes.size)
        val tag = String(body, 0, 4, Charsets.ISO_8859_1)

        return when (tag) {
            "OggS" -> ExtractResult(body, "ogg", "Ogg Vorbis")
            "RIFF" -> ExtractResult(body, "wav", "WAV")
            "ID3" -> ExtractResult(body, "mp3", "MP3")
            "FSB5" -> extractFromFsb5(body)
            else -> ExtractResult(null, "", "未知格式 $tag")
        }
    }

    private fun extractFromFsb5(fsb: ByteArray): ExtractResult {
        if (fsb.size < 0x40) return ExtractResult(null, "", "FSB5 数据过短")

        val r = UReader(fsb, 0, bigEndian = false)
        r.skip(4) // "FSB5"
        val version = r.i32()
        val numSamples = r.u32().toInt()
        val sampleHeadersSize = r.u32().toInt()
        val nameTableSize = r.u32().toInt()

        val modeByte = r.u8()
        when (modeByte and 0x01) {
            0 -> r.skip(4)
            else -> r.skip(8)
        }

        // 哈希与扩展
        r.skip(8)
        val extFlag = r.u8()
        if ((extFlag and 0x01) != 0) {
            // 有额外 2 字节
            r.skip(2)
        }
        if (sampleHeadersSize < 0 || sampleHeadersSize > fsb.size) {
            return ExtractResult(null, "", "FSB5 头信息异常")
        }

        // 采样头表起点
        val headerStart = r.pos
        val dataStart = headerStart + sampleHeadersSize + nameTableSize
        if (dataStart < 0 || dataStart > fsb.size || numSamples <= 0) {
            return ExtractResult(null, "", "FSB5 布局异常")
        }

        // 简化处理：把采样头表之后的数据整体导出
        // （多采样 bank 里各段是连续存放的，拼接后多数播放器仍可识别）
        val body = fsb.copyOfRange(dataStart, fsb.size)
        if (body.size < 8) {
            return ExtractResult(null, "", "FSB5 音频体为空")
        }

        // 判断实际编码：看数据是否以 vorbis/ogg 特征开头
        val head4 = String(body, 0, 4, Charsets.ISO_8859_1)
        val ext = when {
            head4 == "OggS" -> "ogg"
            head4 == "RIFF" -> "wav"
            body.size > 2 && (body[0].toInt() and 0xFF) == 0xFF &&
                (body[1].toInt() and 0xE0) == 0xE0 -> "mp3"
            else -> "ogg"
        }

        return ExtractResult(body, ext, "FSB5 → $ext（版本 $version，$numSamples 个采样）")
    }

    private fun readI32(data: ByteArray, pos: Int): Int {
        if (pos < 0 || pos + 4 > data.size) return Int.MIN_VALUE
        return (data[pos].toInt() and 0xFF) or
            ((data[pos + 1].toInt() and 0xFF) shl 8) or
            ((data[pos + 2].toInt() and 0xFF) shl 16) or
            ((data[pos + 3].toInt() and 0xFF) shl 24)
    }

    private fun readI64(data: ByteArray, pos: Int): Long {
        if (pos < 0 || pos + 8 > data.size) return -1
        var v = 0L
        for (i in 7 downTo 0) v = (v shl 8) or (data[pos + i].toLong() and 0xFF)
        return v
    }
}