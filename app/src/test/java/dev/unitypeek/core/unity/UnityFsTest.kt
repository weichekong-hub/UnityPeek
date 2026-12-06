package dev.unitypeek.core.unity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * 解析内核的单元测试。
 *
 * 全部用代码构造符合 Unity 二进制布局的样例，锁定最容易写错的点：
 * 字段宽度、字节序、对齐、对象偏移的 dataOffset 累加、TypeTree blob 布局。
 */
class UnityFsTest {

    private class Writer {
        val out = ByteArrayOutputStream()

        fun u8(v: Int) = apply { out.write(v and 0xFF) }

        fun u16(v: Int, le: Boolean) = apply {
            if (le) {
                out.write(v and 0xFF); out.write((v ushr 8) and 0xFF)
            } else {
                out.write((v ushr 8) and 0xFF); out.write(v and 0xFF)
            }
        }

        fun u32(v: Number, le: Boolean) = apply {
            val x = v.toLong()
            if (le) {
                out.write((x and 0xFF).toInt())
                out.write(((x ushr 8) and 0xFF).toInt())
                out.write(((x ushr 16) and 0xFF).toInt())
                out.write(((x ushr 24) and 0xFF).toInt())
            } else {
                out.write(((x ushr 24) and 0xFF).toInt())
                out.write(((x ushr 16) and 0xFF).toInt())
                out.write(((x ushr 8) and 0xFF).toInt())
                out.write((x and 0xFF).toInt())
            }
        }

        fun u64(v: Number, le: Boolean) = apply {
            val x = v.toLong()
            if (le) {
                for (i in 0 until 8) out.write(((x ushr (8 * i)) and 0xFF).toInt())
            } else {
                for (i in 7 downTo 0) out.write(((x ushr (8 * i)) and 0xFF).toInt())
            }
        }

        fun cstr(s: String) = apply {
            out.write(s.toByteArray(Charsets.UTF_8))
            out.write(0)
        }

        fun raw(b: ByteArray) = apply { out.write(b) }

        fun pad(n: Int) = apply { while (out.size() % n != 0) out.write(0) }

        fun bytes(): ByteArray = out.toByteArray()
    }

    /** 无压缩 UnityFS：1 个块 + 1 个目录条目（容器头与块表都是大端） */
    private fun buildBundle(inner: ByteArray, entryName: String): ByteArray {
        val info = Writer()
        info.u32(1, false)                 // blocksCount
        info.u32(inner.size, false)        // uncompressedSize
        info.u32(inner.size, false)        // compressedSize
        info.u16(0, false)                 // block flags
        info.pad(4)
        info.u32(1, false)                 // dirCount
        info.u64(0, false)                 // offset
        info.u64(inner.size, false)        // size
        info.u32(4, false)                 // flags
        info.cstr(entryName)
        val infoBytes = info.bytes()

        val header = Writer()
        header.cstr("UnityFS")
        header.u32(7, false)               // version
        header.cstr("2021.3.1f1")
        header.cstr("2021.3.1f1")
        header.u64(0, false)               // size
        header.u32(infoBytes.size, false)
        header.u32(infoBytes.size, false)
        header.u32(0x40, false)
        header.pad(16)

        return header.bytes() + infoBytes + inner
    }

    /**
     * 最小 SerializedFile（v19，小端元数据，1 个类型 + 1 个对象）。
     *
     * 头部：metadataSize | fileSize | version | dataOffset | endian(0=小端) | reserved(3)
     */
    private fun buildSerializedFile(): ByteArray {
        val buffer = "Base".toByteArray(Charsets.UTF_8) + byteArrayOf(0)
        val objectBytes = byteArrayOf(0x11, 0x22, 0x33, 0x44)

        fun buildMeta(byteStart: Int): ByteArray {
            val w = Writer()
            w.cstr("2021.3.1f1")           // unityVersion
            w.u32(19, true)                 // targetPlatform
            w.u8(1)                         // enableTypeTree
            w.u32(1, true)                  // typeCount

            // SerializedType (v19)
            w.u32(1, true)                  // classId = 1 (GameObject)
            w.u8(0)                         // isStripped
            w.u16(0xFFFF, true)             // scriptTypeIndex
            w.raw(ByteArray(16))            // oldTypeHash

            // TypeTree blob：nodeCount, stringBufSize, nodes..., buffer
            w.u32(1, true)                  // nodeCount
            w.u32(buffer.size, true)        // stringBufferSize
            w.u16(0, true)                  // version(u16)
            w.u8(0)                         // level
            w.u8(0)                         // typeFlags
            w.u32(0, true)                  // typeStrOffset
            w.u32(0, true)                  // nameStrOffset
            w.u32(4, true)                  // byteSize
            w.u32(0, true)                  // index
            w.u32(0, true)                  // metaFlag
            w.u64(0, true)                  // refTypeHash (v>=19)
            w.raw(buffer)                   // stringBuffer

            w.u32(1, true)                  // objectCount
            // v>=14 的对象表要求 align(4)：此处的绝对位置已是 112，正好对齐，无需填充
            w.u64(1, true)                  // pathId
            w.u32(byteStart, true)          // byteStart（相对 dataOffset）
            w.u32(4, true)                  // byteSize
            w.u32(0, true)                  // typeID

            w.u32(0, true)                  // scriptCount
            w.u32(0, true)                  // externalCount
            w.cstr("")                      // userInformation
            return w.bytes()
        }

        val headSize = 20
        val metaSize = buildMeta(0).size
        val dataOffset = headSize + metaSize
        val meta = buildMeta(0)   // byteStart 使用相对偏移 0

        val head = Writer()
        head.u32(meta.size, false)                          // metadataSize（头部大端）
        head.u32((dataOffset + objectBytes.size).toLong(), false) // fileSize
        head.u32(19L, false)                                // version
        head.u32(dataOffset.toLong(), false)                // dataOffset
        head.u8(0)                                          // endian = 0（小端）
        head.raw(byteArrayOf(0, 0, 0))                      // reserved

        return head.bytes() + meta + objectBytes
    }

    @Test
    fun `LZ4 block 能解出原始数据`() {
        val literals = "abcd1234".toByteArray(Charsets.US_ASCII)
        val src = ByteArray(1 + literals.size)
        src[0] = (literals.size shl 4).toByte()
        System.arraycopy(literals, 0, src, 1, literals.size)

        val out = Lz4Block.decompress(src, literals.size)
        assertEquals(literals.size, out.size)
        assertTrue(out.contentEquals(literals))
    }

    @Test
    fun `TypeTree 按 level 正确还原父子关系`() {
        val buffer = "Base".toByteArray(Charsets.UTF_8) + byteArrayOf(0)
        val body = Writer()
        body.u32(4, true)                       // nodeCount
        body.u32(buffer.size, true)             // stringBufferSize

        fun node(level: Int, byteSize: Int) {
            body.u16(0, true)                   // version
            body.u8(level)                      // level
            body.u8(0)                          // typeFlags
            body.u32(0, true)                   // typeStrOffset
            body.u32(0, true)                   // nameStrOffset
            body.u32(byteSize, true)            // byteSize
            body.u32(0, true)                   // index
            body.u32(0, true)                   // metaFlag
            body.u64(0, true)                   // refTypeHash
        }
        node(0, 16)
        node(1, 8)
        node(2, 4)
        node(1, 8)
        body.raw(buffer)

        val r = UReader(body.bytes(), 0, bigEndian = false)
        val tree = TypeTreeReader.read(r, formatVersion = 19)

        assertEquals(1, tree.nodes.size)
        assertEquals(2, tree.root.children.size)
        assertEquals(1, tree.root.children[0].children.size)
        assertEquals(0, tree.root.children[1].children.size)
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
        // byteStart 必须是「相对 dataOffset 的偏移 + dataOffset」后的绝对位置
        assertEquals(sf.dataOffset, obj.byteStart)
        assertEquals(sf.data.size.toLong(), obj.byteStart + obj.byteSize)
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