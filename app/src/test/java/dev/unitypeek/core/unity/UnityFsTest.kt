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
 */
class UnityFsTest {

    private class Writer {
        val out = ByteArrayOutputStream()

        fun u8(v: Int) = apply { out.write(v and 0xFF) }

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

        fun cstr(s: String) = apply {
            out.write(s.toByteArray(Charsets.UTF_8))
            out.write(0)
        }

        fun raw(b: ByteArray) = apply { out.write(b) }

        /** 对齐到 16 字节边界（UnityFS v7+ 头部与 blocksInfo 都需要） */
        fun pad16() = apply {
            while (out.size() % 16 != 0) out.write(0)
        }

        fun bytes(): ByteArray = out.toByteArray()
    }

    /** 构造一个无压缩的 UnityFS，内含 1 个块与 1 个目录条目 */
    private fun buildBundle(inner: ByteArray, entryName: String): ByteArray {
        val info = Writer()
        info.pad16()                              // v7+：blocksInfo 前 16 字节对齐
        info.u32be(1)                             // blocksCount
        info.u32be(inner.size.toLong())           // uncompressedSize
        info.u32be(inner.size.toLong())           // compressedSize
        info.u16be(0)                             // flags（0 = 用头部压缩类型）
        info.u32be(0)                             // 对齐到 4
        info.u32be(1)                             // dirCount
        info.u64be(0)                             // offset
        info.u64be(inner.size.toLong())           // size
        info.u32be(4)                             // entry flags
        info.cstr(entryName)
        val infoBytes = info.bytes()

        val header = Writer()
        header.cstr("UnityFS")
        header.u32be(7)                           // version 7
        header.cstr("2021.3.1f1")
        header.cstr("2021.3.1f1")
        header.u64be(0)                           // size（本实现不校验）
        header.u32be(infoBytes.size.toLong())     // blocksInfoCompressedSize
        header.u32be(infoBytes.size.toLong())     // blocksInfoUncompressedSize
        header.u32be(0x40)                        // flags：压缩 None + 0x40
        header.pad16()

        return header.bytes() + infoBytes + inner
    }

    /** 构造一个最小的 SerializedFile（v19：1 个类型 + 1 个对象） */
    private fun buildSerializedFile(): ByteArray {
        val buffer = "Base".toByteArray(Charsets.UTF_8) + byteArrayOf(0)
        val objectBytes = byteArrayOf(0x11, 0x22, 0x33, 0x44)

        // 元数据长度与 byteStart 互相依赖：先按占位算出长度，再回填。
        // 因为 byteStart 是 u32 定长字段，占位不影响总长度，所以一次回填即可。
        fun buildMeta(byteStart: Int): ByteArray {
            val w = Writer()
            w.cstr("2021.3.1f1")             // unityVersion
            w.u32be(19)                       // targetPlatform
            w.u8(1)                           // enableTypeTree
            w.u32be(1)                        // typeCount

            // SerializedType
            w.u32be(1)                        // classId = 1 (GameObject)
            w.u8(0)                           // isStripped
            w.u16be(0xFFFF)                   // scriptTypeIndex
            w.raw(ByteArray(16))              // 旧类型哈希

            // TypeTree（单节点）
            w.u32be(1)                        // nodeCount
            w.u32be(buffer.size.toLong())     // stringBufferSize
            w.raw(buffer)
            w.u16be(0)                        // level
            w.u32be(0)                        // typeOffset
            w.u32be(0)                        // nameOffset
            w.u32be(4)                        // byteSize
            w.u32be(0)                        // index
            w.u32be(0)                        // metaFlag

            w.u32be(0)                        // v7+ 大文件 ID 开关
            w.u32be(1)                        // objectCount
            w.u64be(1L)                       // pathId
            w.u32be(byteStart.toLong())       // byteStart
            w.u32be(4L)                       // byteSize
            w.u32be(0L)                       // typeIndex

            w.u32be(0)                        // scriptCount（v11+）
            w.u32be(0)                        // externalCount
            w.cstr("")                        // userInformation
            return w.bytes()
        }

        val metaSize = buildMeta(0).size
        val dataOffset = 20 + metaSize
        val meta = buildMeta(dataOffset)

        val head = Writer()
        head.u32be(meta.size.toLong())                     // metadataSize
        head.u32be((dataOffset + objectBytes.size).toLong()) // fileSize
        head.u32be(19L)                                    // version
        head.u32be(dataOffset.toLong())                    // dataOffset
        head.u8(0)                                         // endianness = 0（小端）
        head.raw(byteArrayOf(0, 0, 0))                     // reserved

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
        body.u32be(3)                              // nodeCount
        body.u32be(buffer.size.toLong())
        body.raw(buffer)
        // 根 level 0
        body.u16be(0); body.u32be(0); body.u32be(0); body.u32be(0); body.u32be(0); body.u32be(0)
        // 子 level 1
        body.u16be(1); body.u32be(0); body.u32be(0); body.u32be(4); body.u32be(1); body.u32be(0)
        // 孙 level 2
        body.u16be(2); body.u32be(0); body.u32be(0); body.u32be(4); body.u32be(2); body.u32be(0)

        val r = UReader(body.bytes(), 0, bigEndian = true)
        val tree = TypeTreeReader.read(r, formatVersion = 19)

        assertEquals(1, tree.nodes.size)
        assertEquals(2, tree.root.children.size)
        assertEquals(1, tree.root.children[1].children.size)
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