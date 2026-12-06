package dev.unitypeek.core.unity

/** 解析出来的字段值，界面直接展示这棵树 */
sealed class FieldValue {
    abstract val name: String

    class Primitive(
        override val name: String,
        val type: String,
        val value: String,
    ) : FieldValue()

    class Group(
        override val name: String,
        val type: String,
        val fields: MutableList<FieldValue> = ArrayList(),
    ) : FieldValue()

    class ArrayValue(
        override val name: String,
        val elementType: String,
        val items: MutableList<FieldValue> = ArrayList(),
    ) : FieldValue()

    class PptrValue(
        override val name: String,
        val fileId: Int,
        val pathId: Long,
        val resolvedClassId: Int?,
    ) : FieldValue()

    class Unknown(
        override val name: String,
        val type: String,
        val reason: String,
    ) : FieldValue()
}

/**
 * 依据 TypeTree 递归读取对象数据。
 *
 * TypeTree 的节点是"扁平 + level"结构，父子关系靠 level 推导，
 * 读取时必须严格按层递归，否则偏移会整体错位。
 */
class ObjectReader(
    private val data: ByteArray,
    private val typeTree: TypeTree,
    private val serializedFile: SerializedFile?,
    private val logger: (String) -> Unit = {},
) {
    /** 最大递归深度与节点上限，防止畸形文件把栈打爆 */
    private val maxDepth = 64
    private var nodeBudget = 200_000

    fun readRoot(): FieldValue {
        val r = UReader(data, 0, bigEndian = false)
        val root = typeTree.root
        return readNode(r, root, 0, data.size)
    }

    private fun readNode(r: UReader, node: TypeTreeNode, depth: Int, limit: Int): FieldValue {
        if (depth > maxDepth) {
            return FieldValue.Unknown(node.name, node.type, "层级过深，已跳过")
        }
        if (nodeBudget-- <= 0) {
            return FieldValue.Unknown(node.name, node.type, "节点过多，已跳过")
        }

        return when {
            node.children.isEmpty() -> readPrimitive(r, node)
            node.isArrayType -> readArray(r, node, depth, limit)
            else -> readGroup(r, node, depth, limit)
        }
    }

    /** 基本类型：按 TypeTree 里给出的字节长度读取 */
    private fun readPrimitive(r: UReader, node: TypeTreeNode): FieldValue {
        val type = node.type
        return try {
            when (type) {
                "bool" -> FieldValue.Primitive(node.name, type, r.bool().toString())
                "UInt8", "SInt8", "char" -> {
                    val v = r.u8()
                    FieldValue.Primitive(node.name, type, v.toString())
                }
                "UInt16", "unsigned short", "SInt16", "short" ->
                    FieldValue.Primitive(node.name, type, r.u16().toString())
                "UInt32", "unsigned int", "SInt32", "int", "Type*" -> {
                    val v = r.u32()
                    FieldValue.Primitive(node.name, type, v.toString())
                }
                "UInt64", "unsigned long long" -> {
                    val v = r.u64()
                    FieldValue.Primitive(node.name, type, java.lang.Long.toUnsignedString(v))
                }
                "SInt64", "long long", "FileSize" ->
                    FieldValue.Primitive(node.name, type, r.i64().toString())
                "float" -> FieldValue.Primitive(node.name, type, formatFloat(r.f32()))
                "double" -> FieldValue.Primitive(node.name, type, r.f64().toString())
                "string" -> {
                    // Unity 字符串是 length + 变长内容 + 对齐
                    val len = r.i32()
                    if (len < 0 || len > 8 * 1024 * 1024) {
                        FieldValue.Unknown(node.name, type, "字符串长度异常: $len")
                    } else {
                        val s = r.stringOfLength(len)
                        r.align(4)
                        FieldValue.Primitive(node.name, type, "\"$s\"")
                    }
                }
                else -> {
                    // 未知叶子类型：按 byteSize 跳过，保证后续字段不错位
                    if (node.byteSize in 1..64) {
                        val b = r.readBytes(node.byteSize)
                        FieldValue.Primitive(node.name, type, b.toHex(32))
                    } else {
                        FieldValue.Unknown(node.name, type, "未知类型，未消费字节")
                    }
                }
            }
        } catch (e: Exception) {
            FieldValue.Unknown(node.name, type, e.message ?: "读取失败")
        }
    }

    private fun readGroup(r: UReader, node: TypeTreeNode, depth: Int, limit: Int): FieldValue {
        val group = FieldValue.Group(node.name, node.type)
        for (child in node.children) {
            if (r.pos > limit) break
            group.fields.add(readChild(r, child, depth + 1, limit))
        }
        return group
    }

    /** PPtr 是特殊结构：由 m_FileID + m_PathID 两个字段组成，这里合并展示。 */
    private fun readChild(r: UReader, node: TypeTreeNode, depth: Int, limit: Int): FieldValue {
        val value = if (isPptr(node)) {
            val fileId = r.i32()
            val pathId = r.i64()
            val classId = resolvePptrClass(fileId, pathId)
            FieldValue.PptrValue(node.name, fileId, pathId, classId)
        } else {
            readNode(r, node, depth, limit)
        }

        // TypeTree 的 kAlignBytes(0x4000)：该字段读完后要做 4 字节对齐，
        // 漏掉这一句会让后续所有字段整体错位。
        if (node.align > 1) r.align(node.align)
        return value
    }

    private fun isPptr(node: TypeTreeNode): Boolean {
        if (!node.type.startsWith("PPtr<")) return false
        // 标准 PPtr 一定有两个子字段
        return node.children.size == 2 &&
            node.children[0].name == "m_FileID" &&
            node.children[1].name == "m_PathID"
    }

    private fun resolvePptrClass(fileId: Int, pathId: Long): Int? {
        if (fileId != 0) return null // 外部引用，暂不跨文件解析
        val sf = serializedFile ?: return null
        val target = sf.objectByPathId(pathId) ?: return null
        return sf.classIdOf(target)
    }

    private fun readArray(r: UReader, node: TypeTreeNode, depth: Int, limit: Int): FieldValue {
        // Unity 的数组节点结构：
        //   "Array"        children = [ "Array"(size, int), "data"(元素类型) ]
        //   "vector"       children = [ "data" ]，长度存在 byteSize 里
        //   "staticvector" 同上
        val dataNode = node.children.firstOrNull { it.name == "data" }
            ?: node.children.lastOrNull()
        val arrayValue = FieldValue.ArrayValue(node.name, dataNode?.type ?: "unknown")
        if (dataNode == null) {
            return FieldValue.Unknown(node.name, node.type, "数组缺少 data 子节点")
        }

        val sizeChild = node.children.firstOrNull {
            it !== dataNode && (it.name == "size" || it.type == "int")
        }

        val count: Int = when {
            sizeChild != null -> {
                // 显式长度字段
                try {
                    r.i32()
                } catch (e: Exception) {
                    return FieldValue.Unknown(node.name, node.type, "读取数组长度失败")
                }
            }
            node.byteSize > 0 && dataNode.byteSize > 0 -> {
                // 固定长度 vector：由 byteSize 推导
                node.byteSize / dataNode.byteSize
            }
            else -> 0
        }

        if (count < 0 || count > 2_000_000) {
            return FieldValue.Unknown(node.name, node.type, "数组长度异常: $count")
        }

        val elementAlign = if (dataNode.align > 1) dataNode.align else 1
        repeat(count) {
            if (nodeBudget-- <= 0) return arrayValue
            if (r.pos > limit) return arrayValue
            if (elementAlign > 1) r.align(elementAlign)
            arrayValue.items.add(readNode(r, dataNode, depth + 1, limit))
            // 元素若带 kAlignBytes，则每个元素后都要对齐
            if (dataNode.align > 1) r.align(dataNode.align)
        }
        return arrayValue
    }

    private fun formatFloat(f: Float): String {
        return if (f == f.toLong().toFloat() && kotlin.math.abs(f) < 1e7) {
            f.toLong().toString()
        } else {
            String.format("%.6f", f).trimEnd('0').trimEnd('.')
        }
    }
}