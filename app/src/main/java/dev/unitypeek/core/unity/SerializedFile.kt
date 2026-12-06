package dev.unitypeek.core.unity

/** SerializedFile 内的对象条目 */
class ObjectInfo(
    val pathId: Long,
    /** 绝对文件偏移（已包含 dataOffset） */
    val byteStart: Long,
    val byteSize: Int,
    /** v>=16 是类型表下标；v<16 时该字段存放 classID，需按 classID 反查 */
    val typeIndex: Int,
    val classId: Int,
    val scriptTypeIndex: Int = -1,
    val stripped: Boolean = false,
)

/** SerializedFile 内的类型定义 */
class SerializedType(
    val classId: Int,
    val isStripped: Boolean,
    val scriptTypeIndex: Int,
    val typeTree: TypeTree?,
    val typeDependencies: List<Int> = emptyList(),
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
    val dataOffset: Long,
    /** SerializedFile 的完整原始字节（对象数据从这里按 byteStart 索引） */
    val data: ByteArray,
) {
    private val objectsByPathId: Map<Long, ObjectInfo> = objects.associateBy { it.pathId }

    fun objectByPathId(pathId: Long): ObjectInfo? = objectsByPathId[pathId]

    fun typeFor(obj: ObjectInfo): SerializedType? {
        if (fileVersion >= 16) return types.getOrNull(obj.typeIndex)
        // v<16：typeIndex 里存的是 classID
        return types.firstOrNull { it.classId == obj.typeIndex }
            ?: types.firstOrNull { it.classId == obj.classId }
    }

    fun classIdOf(obj: ObjectInfo): Int {
        if (obj.classId > 0) return obj.classId
        val t = typeFor(obj) ?: return obj.classId
        return t.classId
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

    private class Header(
        val version: Int,
        val bigEndian: Boolean,
        val metadataStart: Int,
        val dataOffset: Long,
    )

    // ---------------- 头部 ----------------

    /**
     * 头部（前 16 字节固定大端）：
     *   metadataSize u32 | fileSize u32 | version u32 | dataOffset u32
     * 之后：
     *   v >= 9  : endian u8 + reserved(3)
     *   else    : endian 字节位于 (fileSize - metadataSize) 处
     *   v >= 22 : 再追加 metadataSize u32 | fileSize i64 | dataOffset i64 | unknown i64
     */
    private fun readHeader(data: ByteArray): Header? {
        if (data.size < 20) return null
        val r = UReader(data, 0, bigEndian = true)

        val metadataSize = r.u32()
        val fileSize = r.u32()
        val version = r.u32().toInt()
        val dataOffset = r.u32()

        if (version < 5 || version > 30) return null
        if (metadataSize <= 0 || metadataSize > data.size) return null
        if (fileSize <= 0 || fileSize > data.size.toLong() + 64) return null
        if (dataOffset < 0 || dataOffset > data.size.toLong() + 64) return null

        var endianByte = 0
        if (version >= 9) {
            if (r.pos + 4 > data.size) return null
            endianByte = r.u8()
            r.skip(3)
        } else {
            val p = (fileSize - metadataSize).toInt()
            if (p < 0 || p >= data.size) return null
            endianByte = data[p].toInt() and 0xFF
        }
        if (endianByte != 0 && endianByte != 1) return null

        var realDataOffset = dataOffset
        if (version >= 22) {
            if (r.pos + 32 > data.size) return null
            r.u32()                    // metadataSize（重复）
            r.u64()                    // fileSize（64 位）
            realDataOffset = r.u64()   // dataOffset（64 位）
            r.u64()                    // unknown
        }

        val header = Header(version, endianByte == 1, r.pos, realDataOffset)
        if (!plausibleUnityVersion(data, header.metadataStart, header.bigEndian)) return null
        return header
    }

    /** 元数据起点应是「短 cstring + 可打印」的 Unity 版本号，如 "2019.4.40f1" */
    private fun plausibleUnityVersion(data: ByteArray, offset: Int, bigEndian: Boolean): Boolean {
        if (offset < 0 || offset + 4 >= data.size) return false
        var end = offset
        while (end < data.size && data[end] != 0.toByte() && end - offset < 32) end++
        if (end == offset || end >= data.size) return false
        val s = String(data, offset, end - offset, Charsets.US_ASCII)
        return s.matches(Regex("""^\d+\.\d+\.\d+.*$"""))
    }

    fun looksLikeSerializedFile(data: ByteArray): Boolean = readHeader(data) != null

    /**
     * 只拿到文件开头一小段（例如从 APK 里读前若干字节）时，用宽松模式判断。
     * 不做 fileSize/dataOffset 与总长度的比较。
     */
    fun looksLikeSerializedFileHeader(head: ByteArray): Boolean {
        if (head.size < 20) return false
        val r = UReader(head, 0, bigEndian = true)
        val metadataSize = r.u32()
        val version = r.u32().toInt()          // 注意：这里第 2 个 u32 是 fileSize，下面重读
        r.seek(0)
        r.u32()                                 // metadataSize
        r.u32()                                 // fileSize
        val realVersion = r.u32().toInt()
        if (realVersion < 5 || realVersion > 30) return false
        if (metadataSize <= 0) return false

        var endianByte = 0
        if (realVersion >= 9) {
            if (r.pos + 4 > head.size) return false
            endianByte = r.u8()
            r.skip(3)
        } else {
            return false
        }
        val bigEndian = endianByte == 1
        if (realVersion >= 22) {
            if (r.pos + 32 > head.size) return false
            r.skip(32)
        }
        return plausibleUnityVersion(head, r.pos, bigEndian)
    }

    // ---------------- 完整解析 ----------------

    fun parse(name: String, data: ByteArray, onLog: (String) -> Unit = {}): SerializedFile {
        val header = readHeader(data)
            ?: throw UnityParseException("SerializedFile 头部非法（版本或长度异常）")

        val version = header.version
        onLog("SerializedFile v$version, endian=${if (header.bigEndian) "BE" else "LE"}, 元数据起点=${header.metadataStart}")

        val r = UReader(data, header.metadataStart, bigEndian = header.bigEndian)

        var unityVersion = ""
        if (version >= 7) unityVersion = r.cstring()

        var targetPlatform = 0
        if (version >= 8) targetPlatform = r.i32()

        var enableTypeTree = true
        if (version >= 13) enableTypeTree = r.bool()

        // ---- 类型表 ----
        val typeCount = r.i32()
        if (typeCount < 0 || typeCount > 200_000) {
            throw UnityParseException("类型数量异常: $typeCount")
        }
        val types = ArrayList<SerializedType>(typeCount)
        repeat(typeCount) { types.add(readSerializedType(r, version, enableTypeTree, false)) }

        // v7..v13 存在「大文件 ID」开关
        var bigIDEnabled = 0
        if (version in 7..13) bigIDEnabled = r.i32()

        // ---- 对象表 ----
        val objectCount = r.i32()
        if (objectCount < 0 || objectCount > 5_000_000) {
            throw UnityParseException("对象数量异常: $objectCount")
        }
        val objects = ArrayList<ObjectInfo>(objectCount)
        repeat(objectCount) {
            objects.add(readObjectInfo(r, version, bigIDEnabled, types, header.dataOffset))
        }

        // ---- 脚本引用（v11+）----
        if (version >= 11) {
            val scriptCount = r.i32()
            if (scriptCount < 0 || scriptCount > 100_000) {
                throw UnityParseException("脚本引用数量异常: $scriptCount")
            }
            repeat(scriptCount) {
                r.i32()
                if (version < 14) r.i32() else { r.align(4); r.i64() }
            }
        }

        // ---- 外部引用 ----
        val externalCount = r.i32()
        if (externalCount < 0 || externalCount > 100_000) {
            throw UnityParseException("外部引用数量异常: $externalCount")
        }
        val externals = ArrayList<FileIdentifier>(externalCount)
        repeat(externalCount) { externals.add(readFileIdentifier(r, version)) }

        // ---- 引用类型（v20+）----
        if (version >= 20) {
            val refCount = r.i32()
            if (refCount < 0 || refCount > 100_000) {
                throw UnityParseException("引用类型数量异常: $refCount")
            }
            repeat(refCount) { readSerializedType(r, version, enableTypeTree, true) }
        }

        val userInformation = if (version >= 5) r.cstring() else ""

        // ---- 剔除明显越界的对象条目，避免后续崩溃 ----
        val valid = objects.filter {
            it.byteStart >= 0 && it.byteSize >= 0 &&
                it.byteStart + it.byteSize <= data.size.toLong()
        }
        if (valid.size != objects.size) {
            onLog("警告：剔除 ${objects.size - valid.size} 个越界对象条目")
        }

        return SerializedFile(
            name = name,
            unityVersion = unityVersion,
            targetPlatform = targetPlatform,
            fileVersion = version,
            enableTypeTree = enableTypeTree,
            types = types,
            objects = valid,
            externals = externals,
            userInformation = userInformation,
            dataOffset = header.dataOffset,
            data = data,
        )
    }

    private fun readSerializedType(
        r: UReader,
        version: Int,
        enableTypeTree: Boolean,
        isRefType: Boolean,
    ): SerializedType {
        val classId = r.i32()

        var isStripped = false
        if (version >= 16) isStripped = r.bool()

        var scriptTypeIndex = -1
        if (version >= 17) scriptTypeIndex = r.i16()

        if (version >= 13) {
            if (isRefType && scriptTypeIndex >= 0) {
                r.skip(16)
            } else if ((version < 16 && classId < 0) || (version >= 16 && classId == 114)) {
                r.skip(16)
            }
            r.skip(16) // 旧类型哈希
        }

        var tree: TypeTree? = null
        if (enableTypeTree) {
            tree = TypeTreeReader.read(r, version)
            if (version >= 21) {
                if (isRefType) {
                    r.cstring()
                    r.cstring()
                    r.cstring()
                } else {
                    val depCount = r.i32()
                    if (depCount < 0 || depCount > 100_000) {
                        throw UnityParseException("类型依赖数量异常: $depCount")
                    }
                    repeat(depCount) { r.i32() }
                }
            }
        }

        return SerializedType(classId, isStripped, scriptTypeIndex, tree)
    }

    private fun readObjectInfo(
        r: UReader,
        version: Int,
        bigIDEnabled: Int,
        types: List<SerializedType>,
        fileDataOffset: Long,
    ): ObjectInfo {
        val pathId: Long = when {
            bigIDEnabled != 0 -> r.i64()
            version < 14 -> r.i32().toLong()
            else -> { r.align(4); r.i64() }
        }

        var byteStart: Long = if (version >= 22) r.i64() else r.u32()
        byteStart += fileDataOffset

        val byteSize = r.u32().toInt()
        val typeId = r.i32()

        val classId: Int
        var scriptTypeIndex = -1
        var stripped = false

        if (version < 16) {
            classId = r.u16()
        } else {
            classId = types.getOrNull(typeId)?.classId ?: -1
        }
        if (version < 11) r.u16()
        if (version in 11..15) scriptTypeIndex = r.i16()
        if (version == 15 || version == 16) stripped = r.u8() != 0

        return ObjectInfo(
            pathId = pathId,
            byteStart = byteStart,
            byteSize = byteSize,
            typeIndex = typeId,
            classId = classId,
            scriptTypeIndex = scriptTypeIndex,
            stripped = stripped,
        )
    }

    private fun readFileIdentifier(r: UReader, version: Int): FileIdentifier {
        if (version >= 6) r.cstring()          // 空串 / 保留
        var guid = ""
        var type = 0
        if (version >= 5) {
            guid = r.readBytes(16).toHexString()
            type = r.i32()
        }
        val path = r.cstring()
        return FileIdentifier(path, guid, type)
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