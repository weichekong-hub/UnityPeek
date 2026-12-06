package dev.unitypeek.core.unity

/** SerializedFile 内的对象条目 */
class ObjectInfo(
    val pathId: Long,
    val byteStart: Long,
    val byteSize: Int,
    /** 类型表下标；v<16 的文件没有这个字段，值为 -1 */
    val typeIndex: Int,
    /** v<16 时直接来自对象条目；v16+ 补全为类型表里的 classId */
    val classId: Int,
)

/** SerializedFile 内的类型定义 */
class SerializedType(
    val classId: Int,
    val isStripped: Boolean,
    val scriptTypeIndex: Int,
    val typeTree: TypeTree?,
    val typeDependencies: List<Int>,
)

/** 外部引用（其它 SerializedFile，例如 .assets / sharedassets / CAB-xxx） */
class FileIdentifier(
    val path: String,
    val guid: String,
    val type: Int,
)

class SerializedFile(
    val name: String,
    val unityVersion: String,
    val targetPlatform: Int,
    val fileVersion: Int,
    val enableTypeTree: Boolean,
    val types: List<SerializedType>,
    val objects: List<ObjectInfo>,
    val externals: List<FileIdentifier>,
    val userInformation: String,
    /** SerializedFile 的完整原始字节（对象数据从这里按 byteStart 索引） */
    val data: ByteArray,
) {
    private val objectsByPathId: Map<Long, ObjectInfo> = objects.associateBy { it.pathId }

    fun objectByPathId(pathId: Long): ObjectInfo? = objectsByPathId[pathId]

    fun typeFor(obj: ObjectInfo): SerializedType? {
        if (obj.typeIndex in types.indices) return types[obj.typeIndex]
        // v<16 没有 typeIndex，只能按 classId 匹配
        return types.firstOrNull { it.classId == obj.classId }
    }

    fun classIdOf(obj: ObjectInfo): Int {
        val t = typeFor(obj) ?: return obj.classId
        return if (t.classId > 0) t.classId else obj.classId
    }

    fun objectBytes(obj: ObjectInfo): ByteArray {
        val start = obj.byteStart
        val end = obj.byteStart + obj.byteSize
        if (start < 0 || end > data.size || start > end) {
            throw UnityParseException(
                "对象数据越界: pathId=${obj.pathId} start=$start end=$end size=${data.size}"
            )
        }
        return data.copyOfRange(start.toInt(), end.toInt())
    }

    fun countByClass(): Map<Int, Int> = objects.groupingBy { classIdOf(it) }.eachCount()
}

object SerializedFileParser {

    fun looksLikeSerializedFile(data: ByteArray): Boolean {
        if (data.size < 24) return false
        val r = UReader(data, 0, bigEndian = true)
        val metadataSize = r.u32()
        val version = r.u32()
        return metadataSize in 1..data.size.toLong() && version in 5L..25L
    }

    private class Header(
        val version: Int,
        val bigEndian: Boolean,
        val endOffset: Int,
    )

    fun parse(name: String, data: ByteArray, onLog: (String) -> Unit = {}): SerializedFile {
        val header = readHeader(data)
            ?: throw UnityParseException("SerializedFile 头部非法（版本或长度异常）")

        val version = header.version
        onLog("SerializedFile v$version, endian=${if (header.bigEndian) "BE" else "LE"}, 元数据起点=${header.endOffset}")

        val r = UReader(data, header.endOffset, bigEndian = header.bigEndian)

        val unityVersion = r.cstring()
        val targetPlatform = r.i32()

        var enableTypeTree = true
        if (version >= 13) enableTypeTree = r.bool()

        // ---- 类型表 ----
        val typeCount = r.i32()
        if (typeCount < 0 || typeCount > 200_000) {
            throw UnityParseException("类型数量异常: $typeCount")
        }
        val types = ArrayList<SerializedType>(typeCount)
        repeat(typeCount) {
            types.add(readSerializedType(r, version, enableTypeTree))
        }

        // v7+ 有「大文件 ID」开关
        if (version >= 7) r.i32()

        // ---- 对象表 ----
        val objectCount = r.i32()
        if (objectCount < 0 || objectCount > 5_000_000) {
            throw UnityParseException("对象数量异常: $objectCount")
        }
        val objects = ArrayList<ObjectInfo>(objectCount)
        repeat(objectCount) {
            objects.add(readObjectInfo(r, version, types))
        }

        // ---- 脚本引用（v11+）----
        if (version >= 11) {
            val scriptCount = r.i32()
            if (scriptCount < 0 || scriptCount > 100_000) {
                throw UnityParseException("脚本引用数量异常: $scriptCount")
            }
            repeat(scriptCount) { readFileIdentifier(r, version) }
        }

        // ---- 外部引用 ----
        val externalCount = r.i32()
        if (externalCount < 0 || externalCount > 100_000) {
            throw UnityParseException("外部引用数量异常: $externalCount")
        }
        val externals = ArrayList<FileIdentifier>(externalCount)
        repeat(externalCount) {
            externals.add(readFileIdentifier(r, version))
        }

        val userInformation = if (version >= 5) r.cstring() else ""

        // ---- 剔除明显越界的对象条目，避免后续崩溃 ----
        val validObjects = objects.filter {
            it.byteStart >= 0 && it.byteSize >= 0 &&
                it.byteStart + it.byteSize <= data.size.toLong() &&
                (it.typeIndex in types.indices || types.any { t -> t.classId == it.classId })
        }
        if (validObjects.size != objects.size) {
            onLog("警告：剔除 ${objects.size - validObjects.size} 个越界对象条目")
        }

        return SerializedFile(
            name = name,
            unityVersion = unityVersion,
            targetPlatform = targetPlatform,
            fileVersion = version,
            enableTypeTree = enableTypeTree,
            types = types,
            objects = validObjects,
            externals = externals,
            userInformation = userInformation,
            data = data,
        )
    }

    /**
     * 头部探测。
     *
     * v<22  : metadataSize(u32) fileSize(u32) version(u32) dataOffset(u32)
     *         [endian(u8) reserved(3)]
     * v22+  : metadataSize(u32) fileSize(i64) version(u32) dataOffset(i64)
     *         [endian(u8) reserved(3)] 再跟一组 64 位元数据偏移
     *
     * 两种布局都尝试，用「元数据起点能否解析出合理的 unityVersion」来判定。
     */
    private fun readHeader(data: ByteArray): Header? {
        fun tryLayout(v22: Boolean): Header? {
            val r = UReader(data, 0, bigEndian = true)
            val metadataSize = r.u32()
            val fileSize = if (v22) r.i64() else r.u32()
            val version = r.u32().toInt()
            val dataOffset = if (v22) r.i64() else r.u32()

            if (metadataSize <= 0 || metadataSize > data.size.toLong()) return null
            if (fileSize <= 0 || fileSize > data.size.toLong()) return null
            if (version < 5 || version > 25) return null
            if (dataOffset < 0 || dataOffset > data.size.toLong()) return null

            var bigEndian = false
            if (version >= 9) {
                val endianByte = r.u8()
                if (endianByte != 0 && endianByte != 1) return null
                bigEndian = endianByte == 1
                r.readBytes(3)
            }

            if (version >= 22) {
                // 22+ 的头部尾部还有一组 64 位偏移
                r.u32()
                r.u64()
                r.u64()
            }

            return Header(version, bigEndian, r.pos)
        }

        val candidates = listOfNotNull(tryLayout(v22 = false), tryLayout(v22 = true))
        return candidates.firstOrNull { plausibleUnityVersion(data, it.endOffset, it.bigEndian) }
            ?: candidates.firstOrNull()
    }

    /** 元数据起点应是一个「短 cstring + 可打印」的 Unity 版本号，如 "2019.4.40f1" */
    private fun plausibleUnityVersion(data: ByteArray, offset: Int, bigEndian: Boolean): Boolean {
        if (offset < 0 || offset + 4 >= data.size) return false
        var end = offset
        while (end < data.size && data[end] != 0.toByte() && end - offset < 32) end++
        if (end == offset || end >= data.size) return false
        val s = String(data, offset, end - offset, Charsets.US_ASCII)
        return s.matches(Regex("""^\d{4}\.\d+\.\d+[a-z]?\d*$"""))
    }

    private fun readSerializedType(r: UReader, version: Int, enableTypeTree: Boolean): SerializedType {
        val classId = r.i32()
        val isStripped = if (version >= 16) r.bool() else false
        val scriptTypeIndex = if (version >= 17) r.i16() else -1

        var typeTree: TypeTree? = null
        if (version >= 21) {
            // v21+：两个 16 字节哈希（新的脚本哈希 + 旧哈希）
            r.readBytes(16)
            r.readBytes(16)
        } else if (version >= 16) {
            // v16-20：只有 16 字节旧哈希
            r.readBytes(16)
        }

        if (enableTypeTree) {
            typeTree = TypeTreeReader.read(r, version)
        }

        val deps = ArrayList<Int>()
        if (version >= 21) {
            val depCount = r.i32()
            if (depCount < 0 || depCount > 100_000) {
                throw UnityParseException("类型依赖数量异常: $depCount")
            }
            repeat(depCount) { deps.add(r.i32()) }
        }

        return SerializedType(classId, isStripped, scriptTypeIndex, typeTree, deps)
    }

    private fun readObjectInfo(r: UReader, version: Int, types: List<SerializedType>): ObjectInfo {
        val pathId: Long = if (version >= 14) {
            r.i64()
        } else {
            r.align(4)
            r.i32().toLong()
        }

        val byteStart: Long = if (version >= 22) r.i64() else r.u32()
        val byteSize = r.u32().toInt()

        if (version >= 16) {
            val typeIndex = r.i32()
            val classId = types.getOrNull(typeIndex)?.classId ?: -1
            return ObjectInfo(pathId, byteStart, byteSize, typeIndex, classId)
        } else {
            // v<16：只有 classId，没有类型表下标
            val classId = r.i16()
            return ObjectInfo(pathId, byteStart, byteSize, -1, classId)
        }
    }

    private fun readFileIdentifier(r: UReader, version: Int): FileIdentifier {
        return if (version >= 14) {
            r.cstring() // tempEmpty / 保留
            val guid = r.readBytes(16).toHexString()
            val type = r.i32()
            val path = r.cstring()
            FileIdentifier(path, guid, type)
        } else {
            val path = r.cstring()
            val guid = r.readBytes(16).toHexString()
            val type = r.i32()
            FileIdentifier(path, guid, type)
        }
    }

    private fun ByteArray.toHexString(): String {
        val sb = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    private val HEX = "0123456789abcdef".toCharArray()
}