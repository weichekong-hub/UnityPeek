package dev.unitypeek.core.unity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * 解析内核的单元测试。
 *
 * 不依赖外部资源文件：全部用代码构造符合 Unity 二进制布局的样例，
 * 锁定「字段宽度、字节序、对齐、压缩块拼接」这些最容易写错的点。
 *
 * 字节序约定（务必分清，写错就会满盘皆错）：
 *   UnityFS 容器头 + blocksInfo 表 = 大端
 *   SerializedFile 头 + 元数据（含 TypeTree） = 随文件 endian 字节，通常小端
 */
class UnityFsTest {

    private class Writer {
        val out = ByteArrayOutputStream()

        fun u8(v: Int) = apply {
            out.write(v and 0xFF)
        }

        // ---------- 大端（UnityFS 容器用） ----------
        fun u16be(v: Int) = apply {
            out.write((v ushr 8) and 0xFF)
            out.write(v and 0xFF)
        }

        fun u32be(v: Number) = apply {
            val x = v.toLong()
            out.write(((x ushr 24) and 0xFF).toInt())
            out.write(((x ushr 16) and 0xFF).toInt())
            out.write(((x ushr 8) and 0xFF).toInt())
            out.write((x and 0xFF).toInt())
        }

        fun u64be(v: Number) = apply {
            val x = v.toLong()
            for (i in 7 downTo 0) out.write(((x ushr (8 * i)) and 0xFF).toInt())
        }

        // ---------- 小端（SerializedFile 元数据用） ----------
        fun u16le(v: Int) = apply {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        fun u32le(v: Number) = apply {
            val x = v.toLong()
            out.write((x and 0xFF).toInt())
            out.write(((x ushr 8) and 0xFF).toInt())
            out.write(((x ushr 16) and 0xFF).toInt())
            out.write(((x ushr 24) and 0xFF).toInt())
        }

        fun u64le(v: Number) = apply {
            val x = v.toLong()
            for (i in 0 until 8) out.write(((x ushr (8 * i)) and 0xFF).toInt())
        }

        fun cstr(s: String) = apply {
            out.write(s.toByteArray(Charsets.UTF_8))
            out.write(0)
        }

        fun raw(b: ByteArray) = apply { out.write(b) }

        /** 补零对齐到 n 字节边界 */
        fun pad(n: Int) = apply {
            while (out.size() % n != 0) out.write(0)
        }

        fun bytes(): ByteArray = out.toByteArray()
    }

    /**
     * 构造一个无压缩的 UnityFS，内含 1 个块与 1 个目录条目。
     *
     * 布局：头部(大端, v7 尾部 16 字节对齐) + blocksInfo(大端) + 块数据
     */
    private fun buildBundle(inner: ByteArray, entryName: String): ByteArray {
        val info = Writer()
        info.u32be(1)                             // blocksCount
        info.u32be(inner.size)                    // uncompressedSize
        info.u32be(inner.size)                    // compressedSize
        info.u16be(0)                             // block flags（0 = 用头部压缩类型）
        info.pad(4)                               // 块表后 4 字节对齐
        info.u32be(1)                             // dirCount
        info.u64be(0)                             // entry.offset
        info.u64be(inner.size)                    // entry.size
        info.u32be(4)                             // entry flags
        info.cstr(entryName)                      // entry.path
        val infoBytes = info.bytes()

        val header = Writer()
        header.cstr("UnityFS")
        header.u32be(7)                           // version 7
        header.cstr("2021.3.1f1")
        header.cstr("2021.3.1f1")
        header.u64be(0)                           // 声明大小（本实现不校验）
        header.u32be(infoBytes.size)              // blocksInfoCompressedSize
        header.u32be(infoBytes.size)              // blocksInfoUncompressedSize
        header.u32be(0x40)                        // flags：压缩 None + BlocksAndDirectoryInfoCombined
        header.pad(16)                            // v7+ 头部结束后 16 字节对齐

        return header.bytes() + infoBytes + inner
    }

    /**
     * 构造一个最小的 SerializedFile（v19：1 个类型 + 1 个对象，小端元数据）。
     *
     * 头部：metadataSize(u32) fileSize(u32) version(u32) dataOffset(u32) endian(u8) reserved(3)
     */
    private fun buildSerializedFile(): ByteArray {
        val buffer = "Base".toByteArray(Charsets.UTF_8) + byteArrayOf(0)
        val objectBytes = byteArrayOf(0x11, 0x22, 0x33, 0x44)

        // byteStart 是定长 u32，先按 0 占位算长度，再回填真实偏移，不影响总长度
        fun buildMeta(byteStart: Int): ByteArray {
            val w = Writer()
            w.cstr("2021.3.1f1")             // unityVersion
            w.u32le(19)                       // targetPlatform
            w.u8(1)                           // enableTypeTree
            w.u32le(1)                        // typeCount

            // SerializedType（v19）
            w.u32le(1)                        // classId = 1 (GameObject)
            w.u8(0)                           // isStripped
            w.u16le(0xFFFF)                   // scriptTypeIndex（-1）
            w.raw(ByteArray(16))              // 旧类型哈希

            // TypeTree（单节点，根节点，无子）
            w.u32le(1)                        // nodeCount
            w.u32le(buffer.size)              // stringBufferSize
            w.raw(buffer)
            w.u16le(0)                        // level
            w.u32le(0)                        // typeOffset
            w.u32le(0)                        // nameOffset
            w.u32le(4)                        // byteSize
            w.u32le(0)                        // index
            w.u32le(0)                        // metaFlag

            w.u32le(0)                        // v7+ 大文件 ID 开关
            w.u32le(1)                        // objectCount
            w.u64le(1L)                       // pathId
            w.u32le(byteStart)                // byteStart
            w.u32le(4)                        // byteSize
            w.u32le(0)                        // typeIndex

            w.u32le(0)                        // scriptCount（v11+）
            w.u32le(0)                        // externalCount
            w.cstr("")                        // userInformation
            return w.bytes()
        }

        val headSize = 20
        val metaSize = buildMeta(0).size
        val dataOffset = headSize + metaSize
        val meta = buildMeta(dataOffset)

        val head = Writer()
        head.u32be(meta.size)                                  // metadataSize（头部本身固定大端）
        head.u32be((dataOffset + objectBytes.size).toLong())    // fileSize
        head.u32be(19L)                                         // version
        head.u32be(dataOffset.toLong())                         // dataOffset
        head.u8(0)                                              // endianness = 0（小端）
        head.raw(byteArrayOf(0, 0, 0))                          // reserved

        return head.bytes() + meta + objectBytes
    }

    @Test
    fun `LZ4 block 能解出原始数据`() {
        val literals = "abcd1234".toByteArray(Charsets.US_ASCII)
        val src = ByteArray(1 + literals.size)
        src[0] = (literals.size shl 4).toByte()   // 高 4 位 = 字面量长度
        System.arraycopy(literals, 0, src, 1, literals.size)

        val out = Lz4Block.decompress(src, literals.size)
        assertEquals(literals.size, out.size)
        assertTrue(out.contentEquals(literals))
    }

    @Test
    fun `TypeTree 按 level 正确还原父子关系`() {
        val buffer = "Base".toByteArray(Charsets.UTF_8) + byteArrayOf(0)
        val body = Writer()
        // 4 个节点：level 0 / 1 / 2 / 1
        // 期望：root 有 2 个子，第 1 个子有 1 个孙，第 2 个子无子孙
        body.u32le(4)                              // nodeCount
        body.u32le(buffer.size)                    // stringBufferSize
        body.raw(buffer)
        fun node(level: Int, byteSize: Int, index: Int) {
            body.u16le(level)
            body.u32le(0)                          // typeOffset
            body.u32le(0)                          // nameOffset
            body.u32le(byteSize)
            body.u32le(index)
            body.u32le(0)                          // metaFlag
        }
        node(0, 16, 0)                             // 根
        node(1, 8, 1)                              // 子 1
        node(2, 4, 2)                              //   孙 1
        node(1, 8, 3)                              // 子 2

        val r = UReader(body.bytes(), 0, bigEndian = false)
        val tree = TypeTreeReader.read(r, formatVersion = 19)

        assertEquals(1, tree.nodes.size)                  // 1 个根
        assertEquals(2, tree.root.children.size)          // 2 个子
        assertEquals(1, tree.root.children[0].children.size) // 子 1 有 1 个孙
        assertEquals(0, tree.root.children[1].children.size) // 子 2 无子孙
        assertEquals("Base", tree.root.type)
    }

    @Test
    fun `Bundle 解包能取出内部文件`() {
        val inner = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val bundle = buildBundle(inner, "CAB-test")

        assertTrue(UnityFs.looksLikeBundle(bundle))

        val result = UnityFs.read(bundle)
        assertEquals("UnityFS", result.info.signature)
        assertEquals(7, result.info.formatVersion)
        assertEquals(1, result.info.directoryCount)
        assertNotNull(result.files["CAB-test"])
        assertTrue(result.files["CAB-test"]!!.contentEquals(inner))
    }

    @Test
    fun `SerializedFile 能解析出对象与类型`() {
        val sf = SerializedFileParser.parse("test", buildSerializedFile())
        assertEquals(19, sf.fileVersion)
        assertTrue(sf.enableTypeTree)
        assertEquals(1, sf.types.size)
        assertEquals(1, sf.objects.size)

        val obj = sf.objects.first()
        assertEquals(1L, obj.pathId)
        assertEquals(4, obj.byteSize)
        assertEquals(1, sf.classIdOf(obj))

        val bytes = sf.objectBytes(obj)
        assertTrue(bytes.contentEquals(byteArrayOf(0x11, 0x22, 0x33, 0x44)))
    }

    @Test
    fun `损坏的数据会被识别为非法而不是崩溃`() {
        val garbage = ByteArray(64) { 0x7F }
        assertTrue(!UnityFs.looksLikeBundle(garbage))
        assertTrue(!SerializedFileParser.looksLikeSerializedFile(garbage))
    }
}