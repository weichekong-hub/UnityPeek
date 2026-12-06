package dev.unitypeek.core

import dev.unitypeek.core.unity.SerializedFileParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/** APK 内文件的种类 */
enum class ApkEntryKind(val label: String) {
    BUNDLE("AssetBundle"),
    SERIALIZED("序列化资源"),
    UNSUPPORTED("不支持的容器"),
    UNKNOWN("未知格式"),
}

/**
 * APK 内部的一个候选 Unity 文件。
 *
 * 注意：Unity 的地址化(Addressables)打包会把资源存成**无扩展名的哈希文件名**，
 * 例如 assets/bin/Data/00a89e499667b4f61b7d6ad1c249d628。
 * 所以不能靠文件名判断，必须看内容magic。
 */
class ApkEntry(
    val path: String,
    val size: Long,
    val kind: ApkEntryKind,
) {
    val displayName: String get() = path.substringAfterLast('/')

    val parentDir: String
        get() {
            val p = path.substringBeforeLast('/', "")
            return if (p.isEmpty()) "/" else "/$p"
        }

    val readableSize: String
        get() = when {
            size < 0 -> "未知"
            size < 1024 -> "$size B"
            size < 1024 * 1024 -> String.format("%.1f KB", size / 1024.0)
            else -> String.format("%.2f MB", size / (1024.0 * 1024.0))
        }
}

/**
 * 把 APK 当容器来读：顺序遍历 zip，逐条目看头部 magic 判断是不是 Unity 资源。
 */
object ApkContainer {

    private const val BUFFER = 64 * 1024
    private const val HEAD_BYTES = 96

    /** 明显不是资源容器的条目（按后缀跳过，纯优化，不影响正确性） */
    private val IGNORED_EXT = listOf(
        ".so", ".dll", ".dex", ".arsc", ".xml", ".png", ".jpg", ".jpeg", ".webp",
        ".gif", ".ttf", ".otf", ".mp3", ".ogg", ".wav", ".properties", ".version",
        ".txt", ".json", ".bin?",
    )

    fun looksLikeApk(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        if (bytes[0] != 0x50.toByte() || bytes[1] != 0x4B.toByte()) return false

        val buf = ByteArray(BUFFER)
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zin ->
                while (true) {
                    val entry = zin.nextEntry ?: break
                    if (entry.name == "AndroidManifest.xml") return true
                    if (entry.name.startsWith("classes") && entry.name.endsWith(".dex")) return true
                    while (true) { if (zin.read(buf) <= 0) break }
                }
            }
        } catch (e: Exception) {
            return false
        }
        return false
    }

    /** 只看内容判断类型 */
    private fun classify(head: ByteArray): ApkEntryKind? {
        if (head.size < 8) return null
        val magic = String(head, 0, minOf(head.size, 12), Charsets.ISO_8859_1)
        return when {
            magic.startsWith("UnityFS") -> ApkEntryKind.BUNDLE
            magic.startsWith("UnityWeb") || magic.startsWith("UnityRaw") -> ApkEntryKind.UNSUPPORTED
            SerializedFileParser.looksLikeSerializedFileHeader(head) -> ApkEntryKind.SERIALIZED
            else -> null
        }
    }

    /**
     * 扫描 APK 内所有 Unity 资源文件（按内容识别）。
     */
    fun listUnityEntries(
        bytes: ByteArray,
        limit: Int = 2000,
        onProgress: ((String) -> Unit)? = null,
    ): List<ApkEntry> {
        val out = ArrayList<ApkEntry>()
        val buf = ByteArray(BUFFER)
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zin ->
                while (out.size < limit) {
                    val entry = zin.nextEntry ?: break
                    if (entry.isDirectory) {
                        while (true) { if (zin.read(buf) <= 0) break }
                        continue
                    }

                    val lower = entry.name.lowercase()
                    val skipByExt = IGNORED_EXT.any { lower.endsWith(it) }

                    // 读开头一小段用于识别
                    val head = ByteArray(HEAD_BYTES)
                    var filled = 0
                    while (filled < HEAD_BYTES) {
                        val n = zin.read(head, filled, HEAD_BYTES - filled)
                        if (n <= 0) break
                        filled += n
                    }
                    val headBytes = if (filled == HEAD_BYTES) head else head.copyOf(filled)

                    val kind = if (skipByExt) null else classify(headBytes)
                    if (kind != null) {
                        out.add(ApkEntry(entry.name, entry.size, kind))
                        onProgress?.invoke(entry.name)
                    }

                    // 读完剩余，才能进入下一条目
                    while (true) { if (zin.read(buf) <= 0) break }
                }
            }
        } catch (e: Exception) {
            // 部分条目损坏时返回已扫到的结果
        }
        out.sortWith(compareBy({ it.parentDir }, { it.displayName }))
        return out
    }

    /**
     * 单趟遍历 APK，把需要的条目依次交给回调处理。
     *
     * 为什么要单趟：readEntry 每读一个条目都要从 zip 开头重新扫一遍，
     * 一次批量解析上千个碎片文件会退化成 O(n²)，耗时以分钟计。
     */
    fun forEachEntry(
        bytes: ByteArray,
        wanted: Set<String>,
        onEntry: (String, ByteArray) -> Unit,
    ): Int {
        var count = 0
        val buf = ByteArray(BUFFER)
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zin ->
                while (true) {
                    val entry = zin.nextEntry ?: break
                    if (entry.isDirectory || entry.name !in wanted) {
                        while (true) { if (zin.read(buf) <= 0) break }
                        continue
                    }
                    val guess = if (entry.size in 1..(64L * 1024 * 1024)) entry.size.toInt() else 16 * 1024
                    val out = ByteArrayOutputStream(guess)
                    while (true) {
                        val n = zin.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                    count++
                    onEntry(entry.name, out.toByteArray())
                }
            }
        } catch (e: Exception) {
            // 中途出错时返回已处理的条目数，由调用方决定如何提示
        }
        return count
    }

    /** 从 APK 中读出指定条目的完整字节；不存在返回 null */
    fun readEntry(bytes: ByteArray, target: String): ByteArray? {
        val buf = ByteArray(BUFFER)
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zin ->
                while (true) {
                    val entry = zin.nextEntry ?: break
                    if (entry.name == target) {
                        val initial = if (entry.size in 1..(64L * 1024 * 1024)) entry.size.toInt() else 16 * 1024
                        val out = ByteArrayOutputStream(initial)
                        while (true) {
                            val n = zin.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                        }
                        return out.toByteArray()
                    }
                    while (true) { if (zin.read(buf) <= 0) break }
                }
            }
        } catch (e: Exception) {
            return null
        }
        return null
    }
}