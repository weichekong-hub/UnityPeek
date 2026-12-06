package dev.unitypeek.core.unity

/**
 * Unity 的 TypeTree 节点。
 *
 * metaFlag 的常用位：
 *   0x4000  kAlignBytes —— 该字段读取后需 4 字节对齐
 */
class TypeTreeNode(
    val level: Int,
    val type: String,
    val name: String,
    val byteSize: Int,
    val index: Int,
    val metaFlag: Int,
) {
    val children = ArrayList<TypeTreeNode>()

    /** 该节点之后需要的对齐字节数（1 表示不对齐） */
    val align: Int get() = if ((metaFlag and 0x4000) != 0) 4 else 1

    /**
     * Unity 的数组节点有两类：
     *  - "Array"：children = [ size(int), data(T) ]
     *  - "vector" / "staticvector"：只有 data(T)，长度由 byteSize 给出
     */
    val isArrayType: Boolean
        get() = type == "Array" ||
            type == "vector" ||
            type == "staticvector" ||
            type == "dynamic_array"

    override fun toString(): String = "$type $name"
}

class TypeTree(val nodes: List<TypeTreeNode>) {
    /** 根节点是数组里 level 最小的那个（通常是第一个） */
    val root: TypeTreeNode get() = nodes.firstOrNull { it.level == nodes.minOf { n -> n.level } } ?: nodes.first()

    fun dump(): String {
        val sb = StringBuilder()
        fun visit(n: TypeTreeNode, depth: Int) {
            repeat(depth) { sb.append("  ") }
            sb.append(n.type).append(' ').append(n.name)
            if (n.byteSize > 0) sb.append(" [").append(n.byteSize).append(']')
            if (n.metaFlag != 0) sb.append(" meta=0x").append(n.metaFlag.toString(16))
            sb.append('\n')
            n.children.forEach { visit(it, depth + 1) }
        }
        if (nodes.isNotEmpty()) visit(root, 0)
        return sb.toString()
    }
}

/**
 * TypeTree 读取，严格对齐 Unity/AssetStudio 的实现。
 *
 * 两种格式：
 *  1) Blob 格式（v >= 12 或 v == 10）
 *       nodeCount      i32
 *       stringBufSize  i32
 *       nodes × nodeCount:
 *           version      u16
 *           level        u8
 *           typeFlags    u8
 *           typeStrOffset u32
 *           nameStrOffset u32
 *           byteSize     i32
 *           index        i32
 *           metaFlag     i32
 *           [refTypeHash u64]   （仅 v >= 19）
 *       stringBuffer   bytes[stringBufSize]   ← 注意在节点之后
 *  2) 递归格式（更老的版本）：type/name 直接是 cstring，末尾跟 childrenCount
 */
object TypeTreeReader {

    /** 极简回退表：命中与否只影响显示名称，不影响字节读取 */
    private val FALLBACK_STRINGS = listOf(
        "AABB", "AnimationClip", "AnimationCurve", "Array", "Base", "BitField", "bitset",
        "bool", "char", "ColorRGBA", "Component", "data", "deque", "double", "dynamic_array",
        "first", "float", "Font", "GameObject", "GradientNEW", "GUID", "GUIStyle", "int",
        "list", "long long", "map", "Matrix4x4f", "MonoBehaviour", "MonoScript", "m_Name",
        "Object", "pair", "PPtr<Component>", "PPtr<GameObject>", "PPtr<Material>",
        "PPtr<MonoBehaviour>", "PPtr<MonoScript>", "PPtr<Object>", "PPtr<Texture>",
        "PPtr<Texture2D>", "PPtr<Transform>", "Quaternionf", "Rectf", "RectInt", "second",
        "set", "short", "size", "SInt16", "SInt32", "SInt64", "SInt8", "staticvector",
        "string", "TextAsset", "Texture", "Texture2D", "Transform", "TypelessData",
        "UInt16", "UInt32", "UInt64", "UInt8", "unsigned int", "unsigned long long",
        "vector", "Vector2f", "Vector3f", "Vector4f", "Hash128",
    )

    fun read(r: UReader, formatVersion: Int): TypeTree {
        val nodes = if (formatVersion >= 12 || formatVersion == 10) {
            readBlob(r, formatVersion)
        } else {
            val out = ArrayList<TypeTreeNode>()
            readLegacy(r, formatVersion, 0, out)
            out
        }
        if (nodes.isEmpty()) throw UnityParseException("TypeTree 为空")
        return TypeTree(buildTree(nodes))
    }

    // ---------------- Blob 格式 ----------------

    private class RawNode(
        val version: Int,
        val level: Int,
        val typeFlags: Int,
        val typeOffset: Long,
        val nameOffset: Long,
        val byteSize: Int,
        val index: Int,
        val metaFlag: Int,
    )

    private fun readBlob(r: UReader, formatVersion: Int): List<TypeTreeNode> {
        val nodeCount = r.i32()
        if (nodeCount <= 0 || nodeCount > 500_000) {
            throw UnityParseException("TypeTree 节点数异常: $nodeCount")
        }
        val stringBufferSize = r.i32()
        if (stringBufferSize < 0 || stringBufferSize > 64 * 1024 * 1024) {
            throw UnityParseException("TypeTree 字符串缓冲长度异常: $stringBufferSize")
        }

        val raws = ArrayList<RawNode>(nodeCount)
        for (i in 0 until nodeCount) {
            val nodeVersion = r.u16()
            val level = r.u8()
            val typeFlags = r.u8()
            val typeOffset = r.u32()
            val nameOffset = r.u32()
            val byteSize = r.i32()
            val index = r.i32()
            val metaFlag = r.i32()
            if (formatVersion >= 19) r.u64() // refTypeHash
            raws.add(RawNode(nodeVersion, level, typeFlags, typeOffset, nameOffset, byteSize, index, metaFlag))
        }

        val buffer = if (stringBufferSize > 0) r.readBytes(stringBufferSize) else ByteArray(0)

        return raws.map { raw ->
            TypeTreeNode(
                level = raw.level,
                type = resolveString(raw.typeOffset, buffer),
                name = resolveString(raw.nameOffset, buffer),
                byteSize = raw.byteSize,
                index = raw.index,
                metaFlag = raw.metaFlag,
            )
        }
    }

    // ---------------- 旧递归格式 ----------------

    private fun readLegacy(r: UReader, formatVersion: Int, level: Int, out: MutableList<TypeTreeNode>) {
        if (out.size > 500_000) throw UnityParseException("TypeTree 节点过多")
        val type = r.cstring()
        val name = r.cstring()
        val byteSize = r.i32()
        if (formatVersion == 2) r.i32()               // variableCount
        if (formatVersion != 3) r.i32()               // index
        r.i32()                                        // typeFlags
        r.i32()                                        // version
        val metaFlag = if (formatVersion != 3) r.i32() else 0
        val node = TypeTreeNode(level, type, name, byteSize, 0, metaFlag)
        out.add(node)
        val childrenCount = r.i32()
        if (childrenCount < 0 || childrenCount > 100_000) {
            throw UnityParseException("TypeTree 子节点数异常: $childrenCount")
        }
        repeat(childrenCount) { readLegacy(r, formatVersion, level + 1, out) }
    }

    /** 用 level 把扁平列表还原成树 */
    private fun buildTree(flat: List<TypeTreeNode>): List<TypeTreeNode> {
        val roots = ArrayList<TypeTreeNode>()
        val stack = ArrayList<TypeTreeNode>()

        for (node in flat) {
            val level = node.level.coerceAtLeast(0)
            while (stack.size > level) stack.removeAt(stack.size - 1)
            if (stack.isEmpty()) {
                roots.add(node)
            } else {
                stack.last().children.add(node)
            }
            stack.add(node)
        }
        return roots
    }

    private fun resolveString(value: Long, buffer: ByteArray): String {
        val isOffset = (value and 0x80000000L) == 0L
        if (isOffset) {
            readLocal(buffer, value.toInt())?.let { return it }
            return "offset#$value"
        }
        val idx = (value and 0x7FFFFFFFL).toInt()
        // 没有完整 CommonString 表，用回退表近似
        if (idx in FALLBACK_STRINGS.indices) return FALLBACK_STRINGS[idx]
        return "common#$idx"
    }

    private fun readLocal(buffer: ByteArray, offset: Int): String? {
        if (offset < 0 || offset >= buffer.size) return null
        var end = offset
        while (end < buffer.size && buffer[end] != 0.toByte()) end++
        if (end == offset) return null

        val s = String(buffer, offset, end - offset, Charsets.UTF_8)
        for (ch in s) {
            if (ch < ' ' && ch != '\t') return null
        }
        return s
    }
}