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
    val root: TypeTreeNode get() = nodes.first()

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
        if (nodes.isNotEmpty()) visit(nodes.first(), 0)
        return sb.toString()
    }
}

/**
 * TypeTree 二进制读取。
 *
 * 布局（v10+）：
 *   nodeCount            i32
 *   stringBufferSize     i32
 *   stringBuffer         bytes[stringBufferSize]
 *   nodes × nodeCount:
 *       level      u16
 *       typeOffset u32   （指向 stringBuffer 的字节偏移）
 *       nameOffset u32
 *       byteSize   i32
 *       index      i32
 *       metaFlag   i32   （仅 v19+）
 *
 * 说明：偏移最高位为 1 时，官方实现表示"引用 Unity 内置公共字符串表（CommonString）"。
 * 由于该表完全内嵌在 Unity 编辑器二进制中、影响面有限，本实现统一优先用本地
 * stringBuffer 解析；若失败再回退到内置表里最常用的基础类型名，保证名字可用。
 */
object TypeTreeReader {

    /**
     * 极简回退表：仅覆盖最常见的基元/容器名。
     * 命中与否只影响「显示名称」，不影响字节读取（读取靠 byteSize 与层级）。
     */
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
        val nodeCount = r.i32()
        if (nodeCount <= 0 || nodeCount > 500_000) {
            throw UnityParseException("TypeTree 节点数异常: $nodeCount")
        }

        val stringBufferSize = r.i32()
        if (stringBufferSize < 0 || stringBufferSize > 64 * 1024 * 1024) {
            throw UnityParseException("TypeTree 字符串缓冲长度异常: $stringBufferSize")
        }
        val stringBuffer = if (stringBufferSize > 0) r.readBytes(stringBufferSize) else ByteArray(0)

        val flat = ArrayList<TypeTreeNode>(nodeCount)
        for (i in 0 until nodeCount) {
            val level = r.u16()
            val typeOffset = r.u32()
            val nameOffset = r.u32()
            val byteSize = r.i32()
            val index = r.i32()
            val metaFlag = if (formatVersion >= 19) r.i32() else 0

            flat.add(
                TypeTreeNode(
                    level = level,
                    type = resolve(typeOffset, stringBuffer),
                    name = resolve(nameOffset, stringBuffer),
                    byteSize = byteSize,
                    index = index,
                    metaFlag = metaFlag,
                )
            )
        }

        if (flat.isEmpty()) throw UnityParseException("TypeTree 为空")
        return TypeTree(buildTree(flat))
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

    private fun resolve(offset: Long, buffer: ByteArray): String {
        val isCommon = (offset and 0x80000000L) != 0L
        val idx = (offset and 0x7FFFFFFFL).toInt()

        // 优先当作本地缓冲偏移（绝大多数 Unity 版本都是这样）
        if (!isCommon) {
            readLocal(buffer, idx)?.let { return it }
        }
        // 公共串表：本实现没有完整表，退化为固定名
        if (isCommon) {
            if (idx in FALLBACK_STRINGS.indices) return FALLBACK_STRINGS[idx]
            readLocal(buffer, idx)?.let { return it }
            return "common#$idx"
        }
        return "offset#$idx"
    }

    /** 从字符串缓冲里读一个以 \0 结尾的字符串 */
    private fun readLocal(buffer: ByteArray, offset: Int): String? {
        if (offset < 0 || offset >= buffer.size) return null
        var end = offset
        while (end < buffer.size && buffer[end] != 0.toByte()) end++
        if (end == offset) return null

        val s = String(buffer, offset, end - offset, Charsets.UTF_8)
        // 合法性检查：出现控制字符说明偏移不对
        for (ch in s) {
            if (ch < ' ' && ch != '\t') return null
        }
        return s
    }
}