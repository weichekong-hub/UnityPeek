package dev.unitypeek.core.unity

/**
 * UnityFS / UnityWeb 容器解析。
 *
 * 头部（大端）：
 *   signature        cstr  "UnityFS\0"
 *   version          i32   6 / 7 / 8
 *   unityVersion     cstr
 *   unityRevision    cstr
 *   size             i64
 *   blocksInfoCompressedSize   u32
 *   blocksInfoUncompressedSize u32
 *   flags            u32
 *
 * ArchiveFlags（关键位，来自 Unity 官方 BundleFile 实现）：
 *   0x3F   压缩类型（0=None 1=LZMA 2=LZ4 3=LZ4HC）
 *   0x40   BlocksAndDirectoryInfoCombined（块信息与目录信息合并存储）
 *   0x80   BlocksInfoAtTheEnd（块信息位于文件末尾）
 *   0x100  OldWebPluginCompatibility
 *   0x200  BlockInfoNeedPaddingAtStart（块信息前有 16 字节对齐填充）
 *
 * BlocksInfo 内部布局：
 *   blocksCount i32
 *   blocks: { uncompressedSize u32, compressedSize u32, flags u16 } × N
 *   align(4)
 *   directoryCount i32
 *   nodes: { offset i64, size i64, flags u32, path cstr } × N
 */
object BundleSignatures {
    const val UNITY_FS = "UnityFS"
    const val UNITY_WEB = "UnityWeb"
    const val UNITY_RAW = "UnityRaw"
    const val UNITY_ARCHIVE = "UnityArchive"
}

class BundleFileInfo(
    val signature: String,
    val formatVersion: Int,
    val unityVersion: String,
    val unityRevision: String,
    val blocksCount: Int,
    val directoryCount: Int,
    val flags: Int,
)

class BundleEntry(
    val path: String,
    val flags: Int,
    val offset: Long,
    val size: Long,
)

class BundleReadResult(
    val info: BundleFileInfo,
    val files: LinkedHashMap<String, ByteArray>,
)

object UnityFs {

    private const val COMPRESSION_MASK = 0x3F
    private const val FLAG_COMBINED = 0x40
    private const val FLAG_AT_END = 0x80
    private const val FLAG_PADDING = 0x200

    fun looksLikeBundle(data: ByteArray): Boolean {
        if (data.size < 8) return false
        val head = String(data, 0, minOf(data.size, 12), Charsets.ISO_8859_1)
        return head.startsWith("UnityFS")
    }

    /** 是否是我们能够完整解析的容器（UnityWeb / UnityRaw 布局不同，仅识别不支持） */
    fun isSupportedContainer(data: ByteArray): Boolean {
        if (data.size < 8) return false
        return String(data, 0, minOf(data.size, 8), Charsets.ISO_8859_1).startsWith("UnityFS")
    }

    /** 认出但无法解析的老式容器名，用于给出明确提示 */
    fun unsupportedContainerName(data: ByteArray): String? {
        if (data.size < 8) return null
        val head = String(data, 0, minOf(data.size, 12), Charsets.ISO_8859_1)
        return when {
            head.startsWith("UnityWeb") -> "UnityWeb（Web 平台旧格式）"
            head.startsWith("UnityRaw") -> "UnityRaw（未压缩旧格式）"
            head.startsWith("UnityArchive") -> "UnityArchive"
            else -> null
        }
    }

    fun read(data: ByteArray, onLog: (String) -> Unit = {}): BundleReadResult {
        val r = UReader(data, 0, bigEndian = true)

        val signature = r.cstring()
        val version = r.i32()
        val unityVersion = r.cstring()
        val unityRevision = r.cstring()
        val declaredSize = r.i64()
        val blocksInfoCompressed = r.u32().toInt()
        val blocksInfoUncompressed = r.u32().toInt()
        val flags = r.u32().toInt()

        onLog("UnityFS 签名=$signature 版本=$version Unity=$unityVersion/$unityRevision")
        onLog("声明大小=$declaredSize blocksInfo $blocksInfoCompressed→$blocksInfoUncompressed flags=0x${flags.toString(16)}")

        if (blocksInfoCompressed <= 0 || blocksInfoCompressed > data.size) {
            throw UnityParseException("blocksInfo 长度异常: $blocksInfoCompressed")
        }

        val compression = flags and COMPRESSION_MASK
        val atEnd = (flags and FLAG_AT_END) != 0
        val needPadding = (flags and FLAG_PADDING) != 0

        // v7 起头部末端需要 16 字节对齐
        if (version >= 7) r.align(16)

        val blocksInfoBytes: ByteArray
        // 块数据流起点：
        //  - 末尾模式：块信息在文件尾部，块数据紧跟在头部之后
        //  - 普通模式：块信息紧跟头部，块数据从 blocksInfo 之后开始
        val dataStart: Int
        if (atEnd) {
            val start = data.size - blocksInfoCompressed
            if (start < 0) throw UnityParseException("blocksInfo 位置非法（位于末尾但长度超出文件）")
            blocksInfoBytes = data.copyOfRange(start, data.size)
            dataStart = headerEndOffset(data, version)
            onLog("blocksInfo 位于文件末尾，偏移 $start；块数据从 $dataStart 开始")
        } else {
            if (needPadding && version >= 7) r.align(16)
            blocksInfoBytes = r.readBytes(blocksInfoCompressed)
            dataStart = r.pos
        }

        val blocksInfo = decompressBlock(blocksInfoBytes, compression, blocksInfoUncompressed, "blocksInfo")
        onLog("blocksInfo 解压后 ${blocksInfo.size} 字节")

        // ---- 解析 BlocksInfo ----
        val br = UReader(blocksInfo, 0, bigEndian = true)
        if (version >= 7) br.align(16)

        val blocksCount = br.i32()
        if (blocksCount < 0 || blocksCount > 500_000) {
            throw UnityParseException("块数量异常: $blocksCount")
        }

        class Block(val uncompressedSize: Int, val compressedSize: Int, val flags: Int)
        val blocks = ArrayList<Block>(blocksCount)
        repeat(blocksCount) {
            val u = br.u32().toInt()
            val c = br.u32().toInt()
            val f = br.u16()
            blocks.add(Block(u, c, f))
        }

        br.align(4)

        val dirCount = br.i32()
        if (dirCount < 0 || dirCount > 1_000_000) {
            throw UnityParseException("目录条目数量异常: $dirCount")
        }
        val entries = ArrayList<BundleEntry>(dirCount)
        repeat(dirCount) {
            val offset = br.i64()
            val size = br.i64()
            val entryFlags = br.u32().toInt()
            val path = br.cstring()
            entries.add(BundleEntry(path, entryFlags, offset, size))
        }

        onLog("块 ${blocks.size} 个，目录条目 ${entries.size} 个")

        // ---- 解压所有块，拼成连续数据流 ----
        var cursor = dataStart
        val totalUncompressed = blocks.sumOf {
            if (it.uncompressedSize < 0) 0 else it.uncompressedSize.toLong()
        }
        if (totalUncompressed > Int.MAX_VALUE) {
            throw UnityParseException("解压总长度超出限制: $totalUncompressed")
        }

        val stream = ByteArray(totalUncompressed.toInt())
        var written = 0

        for ((index, block) in blocks.withIndex()) {
            if (block.compressedSize < 0 || cursor + block.compressedSize > data.size) {
                throw UnityParseException(
                    "块 $index 数据越界（压缩 ${block.compressedSize}，剩余 ${data.size - cursor}）"
                )
            }
            val chunk = data.copyOfRange(cursor, cursor + block.compressedSize)
            cursor += block.compressedSize

            // 块自身 flags 优先，否则用头部压缩类型
            val blockMode = if ((block.flags and COMPRESSION_MASK) != 0) {
                block.flags and COMPRESSION_MASK
            } else {
                compression
            }

            val decoded = decompressBlock(chunk, blockMode, block.uncompressedSize, "块$index")
            val copyLen = minOf(decoded.size, block.uncompressedSize, stream.size - written)
            if (copyLen > 0) {
                System.arraycopy(decoded, 0, stream, written, copyLen)
                written += copyLen
            }
        }

        val finalStream = if (written == stream.size) stream else stream.copyOf(written)
        onLog("数据流 ${finalStream.size} 字节（写入 $written）")

        // ---- 按目录切分 ----
        val files = LinkedHashMap<String, ByteArray>()
        for (e in entries) {
            val start = e.offset
            val end = e.offset + e.size
            if (start < 0 || e.size <= 0) {
                continue
            }
            if (start >= finalStream.size || end > finalStream.size) {
                onLog("跳过越界条目: ${e.path} (offset=$start size=${e.size})")
                continue
            }
            files[e.path] = finalStream.copyOfRange(start.toInt(), end.toInt())
        }

        onLog("解包完成：${files.size}/${entries.size} 个文件")

        return BundleReadResult(
            info = BundleFileInfo(
                signature = signature,
                formatVersion = version,
                unityVersion = unityVersion,
                unityRevision = unityRevision,
                blocksCount = blocks.size,
                directoryCount = entries.size,
                flags = flags,
            ),
            files = files,
        )
    }

    /** 计算头部结束位置（末尾模式下块数据紧跟头部） */
    private fun headerEndOffset(data: ByteArray, version: Int): Int {
        val probe = UReader(data, 0, bigEndian = true)
        probe.cstring()   // signature
        probe.i32()       // version
        probe.cstring()   // unityVersion
        probe.cstring()   // unityRevision
        probe.i64()       // size
        probe.u32()       // blocksInfoCompressedSize
        probe.u32()       // blocksInfoUncompressedSize
        probe.u32()       // flags
        if (version >= 7) probe.align(16)
        return probe.pos
    }

    /** mode: 0=None 1=LZMA 2/3=LZ4 */
    private fun decompressBlock(
        src: ByteArray,
        mode: Int,
        expectedSize: Int,
        tag: String,
    ): ByteArray {
        return when (mode) {
            0 -> src
            1 -> Lzma.decompress(src, if (expectedSize > 0) expectedSize else -1)
            2, 3 -> {
                if (expectedSize <= 0) {
                    throw UnityParseException("$tag: LZ4 块缺少解压长度")
                }
                Lz4Block.decompress(src, expectedSize)
            }
            else -> throw UnityParseException("$tag: 未知压缩类型 $mode")
        }
    }
}