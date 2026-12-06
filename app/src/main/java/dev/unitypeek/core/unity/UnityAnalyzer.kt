package dev.unitypeek.core.unity

/**
 * 一个"可浏览资源"的统一视图。
 *
 * 界面需要的信息都集中在这里，避免 UI 层直接碰二进制细节。
 */
class AssetItem(
    /** 全局唯一键：文件名 + pathId */
    val key: String,
    val name: String,
    val classId: Int,
    val pathId: Long,
    val size: Int,
    /** 来源 SerializedFile 名称 */
    val sourceFile: String,
    /** 来源 bundle 路径（如果是从 bundle 解出来的） */
    val bundlePath: String,
    /** 类型树（可能为空：关闭了 type tree 的包） */
    val typeTree: TypeTree?,
    /** 对象原始字节 */
    val rawBytes: ByteArray,
    val serializedFile: SerializedFile,
    val objectInfo: ObjectInfo,
) {
    val typeName: String get() = ClassIds.name(classId)

    /** 资源名可能是空（比如没有 m_Name 的类型），用 pathId 兜底 */
    val displayName: String
        get() = if (name.isBlank()) "#$pathId" else name

    val readableSize: String
        get() = when {
            size < 1024 -> "$size B"
            size < 1024 * 1024 -> String.format("%.1f KB", size / 1024.0)
            else -> String.format("%.2f MB", size / (1024.0 * 1024.0))
        }
}

/**
 * 分析结果：一次解析产出的全部内容。
 */
class AnalyzeResult(
    val bundles: List<BundleSummary>,
    val assets: List<AssetItem>,
    val logs: List<String>,
    val warnings: List<String>,
    /** 解析到的 Unity 版本（来自各 SerializedFile 头部） */
    val unityVersions: List<String> = emptyList(),
) {
    val assetCount: Int get() = assets.size

    fun byType(): Map<Int, List<AssetItem>> = assets.groupBy { it.classId }
}

class BundleSummary(
    val fileName: String,
    val signature: String,
    val formatVersion: Int,
    val unityVersion: String,
    val entryCount: Int,
    val fileCount: Int,
)

/**
 * 分析总入口。
 *
 * 处理两种输入：
 *  1) 单个 AssetBundle 文件 → 解 UnityFS → 遍历内部 SerializedFile
 *  2) 直接是 SerializedFile（.assets / level0）→ 直接解析
 */
object UnityAnalyzer {

    fun analyzeBundle(
        fileName: String,
        data: ByteArray,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): AnalyzeResult {
        val logs = ArrayList<String>()
        val warnings = ArrayList<String>()
        val logger: (String) -> Unit = { logs.add(it) }

        onProgress(0.05f, "识别文件格式…")
        UnityFs.unsupportedContainerName(data)?.let { name ->
            throw UnityParseException("该文件是 $name，当前仅支持 UnityFS 容器")
        }

        if (!UnityFs.looksLikeBundle(data)) {
            // 也许是解包后的 SerializedFile
            if (SerializedFileParser.looksLikeSerializedFile(data)) {
                logger("输入已是 SerializedFile，跳过 bundle 解包")
                val result = analyzeSerializedFiles(
                    fileName = fileName,
                    bundlePath = fileName,
                    files = linkedMapOf(fileName to data),
                    logs = logs,
                    warnings = warnings,
                    onProgress = onProgress,
                )
                val summary = BundleSummary(
                    fileName = fileName,
                    signature = "SerializedFile",
                    formatVersion = 0,
                    unityVersion = result.unityVersions.firstOrNull() ?: "未知",
                    entryCount = 1,
                    fileCount = result.assets.size,
                )
                return AnalyzeResult(listOf(summary), result.assets, logs, warnings)
            }
            throw UnityParseException("无法识别的文件格式（既不是 UnityFS 也不是 SerializedFile）")
        }

        onProgress(0.15f, "解析 UnityFS 容器…")
        val bundle = UnityFs.read(data, logger)
        onProgress(0.35f, "解压 block 数据（共 ${bundle.info.blocksCount} 块）…")

        val result = analyzeSerializedFiles(
            fileName = fileName,
            bundlePath = fileName,
            files = bundle.files,
            logs = logs,
            warnings = warnings,
            onProgress = { p, msg -> onProgress(0.35f + p * 0.6f, msg) },
        )

        val summary = BundleSummary(
            fileName = fileName,
            signature = bundle.info.signature,
            formatVersion = bundle.info.formatVersion,
            unityVersion = bundle.info.unityVersion,
            entryCount = bundle.files.size,
            fileCount = result.assets.size,
        )
        onProgress(1f, "完成")
        return AnalyzeResult(listOf(summary), result.assets, logs, warnings, result.unityVersions)
    }

    fun analyzeSerializedFiles(
        fileName: String,
        bundlePath: String,
        files: Map<String, ByteArray>,
        logs: MutableList<String>,
        warnings: MutableList<String>,
        onProgress: (Float, String) -> Unit,
    ): AnalyzeResult {
        val assets = ArrayList<AssetItem>()
        val summaries = ArrayList<BundleSummary>()
        val unityVersions = LinkedHashSet<String>()
        val entries = files.entries.toList()
        var index = 0

        for ((entryPath, entryData) in entries) {
            index++
            val shortName = entryPath.substringAfterLast('/')
            onProgress(
                index.toFloat() / entries.size.toFloat(),
                "解析 $shortName (${index}/${entries.size})"
            )

            if (!SerializedFileParser.looksLikeSerializedFile(entryData)) {
                continue
            }

            val sf = try {
                SerializedFileParser.parse(shortName, entryData) { logs.add("[$shortName] $it") }
            } catch (e: Exception) {
                warnings.add("解析 $shortName 失败：${e.message}")
                continue
            }

            if (!sf.enableTypeTree) {
                warnings.add("$shortName 未包含 TypeTree（通常是发布包剥离），字段结构无法完整还原")
            }
            sf.unityVersion.takeIf { it.isNotBlank() }?.let { unityVersions.add(it) }

            for (obj in sf.objects) {
                val type = sf.typeFor(obj)
                val classId = sf.classIdOf(obj)
                val name = readObjectName(sf, obj, type)
                val bytes = try {
                    sf.objectBytes(obj)
                } catch (e: Exception) {
                    warnings.add("读取对象失败 pathId=${obj.pathId}：${e.message}")
                    continue
                }
                assets.add(
                    AssetItem(
                        key = "$shortName:${obj.pathId}",
                        name = name,
                        classId = classId,
                        pathId = obj.pathId,
                        size = bytes.size,
                        sourceFile = shortName,
                        bundlePath = bundlePath,
                        typeTree = type?.typeTree,
                        rawBytes = bytes,
                        serializedFile = sf,
                        objectInfo = obj,
                    )
                )
            }
        }

        return AnalyzeResult(summaries, assets, logs, warnings, unityVersions.toList())
    }

    /**
     * 尽量读出对象的 m_Name。
     *
     * 绝大多数 Unity 类型的序列化布局都是：
     *   m_GameObject (PPtr = 4 + 8 字节)
     *   m_Name       (string)
     * 所以先按这个最可靠的路径试读，失败再退回 TypeTree 精确跳读。
     */
    private fun readObjectName(sf: SerializedFile, obj: ObjectInfo, type: SerializedType?): String {
        val bytes = try {
            sf.objectBytes(obj)
        } catch (e: Exception) {
            return ""
        }

        // 路径一：按类型特征猜名字（无 TypeTree 时也有效）
        heuristicName(bytes, obj.classId)?.let { if (it.isNotBlank()) return it }

        // 路径二：按 TypeTree 精确跳过前序字段
        val tree = type?.typeTree ?: return ""
        val nameIndex = tree.root.children.indexOfFirst {
            it.name == "m_Name" && it.type == "string"
        }
        if (nameIndex <= 0) return ""

        return try {
            val r = UReader(bytes, 0, bigEndian = false)
            var ok = true
            for (i in 0 until nameIndex) {
                val child = tree.root.children[i]
                if (!skipNode(r, child)) {
                    ok = false
                    break
                }
                if (child.align > 1) r.align(child.align)
            }
            if (!ok) {
                ""
            } else {
                val len = r.i32()
                if (len < 0 || len > 4096) "" else r.stringOfLength(len)
            }
        } catch (e: Exception) {
            ""
        }
    }

    /**
     * 无 TypeTree 时的名字推断。
     *
     *  - GameObject(1)：m_Component(vector) + m_Layer(i32) + m_Name(string)
     *  - 其它类型：绝大多数都是 m_GameObject(PPtr,12) + m_Name(string)
     *  - 都失败时，在前 128 字节里按 4 字节步进扫描可打印字符串
     */
    private fun heuristicName(data: ByteArray, classId: Int): String? {
        if (classId == 1) {
            if (data.size >= 8) {
                val count = readI32(data, 0)
                if (count in 0..512) {
                    val namePos = 4 + count * 12 + 4
                    tryReadStringAt(data, namePos)?.let { if (it.isNotBlank()) return it }
                }
            }
        }

        // 大多数资源类型（Texture2D / Mesh / TextAsset / AudioClip / Shader / Material / Font）
        // 序列化时第一个字段就是 m_Name，直接从偏移 0 读。
        tryReadStringAt(data, 0)?.let { if (it.length >= 2 && it.any { c -> c.isLetter() }) return it }

        // 组件类（Renderer / Collider / Animator…）前面有 m_GameObject(PPtr, 12 字节)
        tryReadStringAt(data, 12)?.let { if (it.isNotBlank()) return it }

        var p = 8
        val limit = minOf(data.size - 5, 160)
        while (p < limit) {
            tryReadStringAt(data, p)?.let { if (it.length >= 2 && it.any { c -> c.isLetter() }) return it }
            p += 4
        }
        return null
    }

    private fun readI32(data: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 4 > data.size) return Int.MIN_VALUE
        return (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16) or
            ((data[offset + 3].toInt() and 0xFF) shl 24)
    }

    /** 在指定偏移尝试读一个 Unity 字符串，非法则返回 null */
    private fun tryReadStringAt(data: ByteArray, offset: Int): String? {
        if (offset + 4 > data.size) return null
        val len = (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16) or
            ((data[offset + 3].toInt() and 0xFF) shl 24)
        if (len < 0 || len > 512 || offset + 4 + len > data.size) return null

        val s = String(data, offset + 4, len, Charsets.UTF_8)
        // 路径/名称里不会出现控制字符
        for (ch in s) {
            if (ch < ' ' || ch == '\u007F') return null
        }
        return s
    }

    /** 依据 TypeTree 跳过一个字段（用于定位后续字段） */
    private fun skipNode(r: UReader, node: TypeTreeNode): Boolean {
        return try {
            when {
                node.children.isEmpty() -> {
                    if (node.type == "string") {
                        val len = r.i32()
                        if (len < 0 || len > 8 * 1024 * 1024) return false
                        r.skip(len)
                        r.align(4)
                    } else if (node.byteSize > 0) {
                        r.skip(node.byteSize)
                    } else return false
                }
                node.isArrayType -> {
                    val count = r.i32()
                    if (count < 0 || count > 2_000_000) return false
                    val dataNode = node.children.lastOrNull() ?: return false
                    repeat(count) { if (!skipNode(r, dataNode)) return false }
                }
                else -> {
                    for (c in node.children) {
                        if (!skipNode(r, c)) return false
                    }
                }
            }
            if (node.align > 1) r.align(node.align)
            true
        } catch (e: Exception) {
            false
        }
    }
}