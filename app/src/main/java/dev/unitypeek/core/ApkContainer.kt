package dev.unitypeek.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/**
 * APK 内部的一个候选 Unity 文件。
 *
 * 一个 APK 里往往有几十上百个 Unity 文件：
 *   assets/bin/Data/<name>.assets        主数据（SerializedFile）
 *   assets/bin/Data/sharedassets*.assets
 *   assets/bin/Data/level0..N
 *   assets 下任意 bundle / ab 文件       AssetBundle
 *   assets/bin/Data/Managed/<name>.dll   （不在此列，不可解析）
 */
class ApkEntry(
    val path: String,
    val size: Long,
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
 * 把 APK 当容器来读。
 *
 * 用 ZipInputStream 顺序遍历（不需要随机访问，也不要把整个 APK 解压到磁盘）。
 * 注意：APK 是 zip，条目可能是 STORED 或 DEFLATED，ZipInputStream 两种都能读。
 */
object ApkContainer {

    /** 可作为 Unity 资源解析的扩展名 */
    private val EXT_HINTS = listOf(
        ".assets", ".bundle", ".ab", ".unity3d",
    )

    /** 无扩展名但有固定命名特征的文件 */
    private val NAME_HINTS = listOf(
        "cab-", "globalgamemanagers", "sharedassets", "level",
    )

    /** 明显不是资源容器的条目 */
    private val IGNORED_EXT = listOf(
        ".so", ".dll", ".txt", ".xml", ".json", ".png", ".jpg", ".webp",
    )

    private const val BUFFER = 64 * 1024

    /**
     * 判断这段字节是不是 APK：
     *  1) zip 魔数 PK\x03\x04
     *  2) 内部存在 AndroidManifest.xml 或 classes*.dex
     */
    fun looksLikeApk(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        if (bytes[0] != 0x50.toByte() || bytes[1] != 0x4B.toByte()) return false

        var manifest = false
        var dex = false
        val buf = ByteArray(BUFFER)
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zin ->
                while (true) {
                    val entry = zin.nextEntry ?: break
                    if (entry.name == "AndroidManifest.xml") manifest = true
                    if (entry.name.startsWith("classes") && entry.name.endsWith(".dex")) dex = true
                    if (manifest) return true

                    // 读空条目内容，才能继续 nextEntry
                    while (true) {
                        if (zin.read(buf) <= 0) break
                    }
                }
            }
        } catch (e: Exception) {
            return false
        }
        return dex
    }

    /** 路径是否像可解析的 Unity 资源容器 */
    fun isUnityPath(path: String): Boolean {
        if (path.endsWith("/")) return false
        val lower = path.lowercase()
        if (!lower.startsWith("assets/")) return false
        if (IGNORED_EXT.any { lower.endsWith(it) }) return false
        if (EXT_HINTS.any { lower.endsWith(it) }) return true

        // 无扩展名的 level0 / CAB-xxxx / globalgamemanagers
        val base = lower.substringAfterLast('/')
        val hasExtension = base.lastIndexOf('.') > 0
        return !hasExtension && NAME_HINTS.any { base.startsWith(it) }
    }

    /**
     * 列出 APK 内所有候选 Unity 文件。
     * @param limit 最多返回多少个，避免超大 APK 把列表撑爆
     */
    fun listUnityEntries(bytes: ByteArray, limit: Int = 500): List<ApkEntry> {
        val out = ArrayList<ApkEntry>()
        val buf = ByteArray(BUFFER)
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zin ->
                while (out.size < limit) {
                    val entry = zin.nextEntry ?: break
                    if (!entry.isDirectory && isUnityPath(entry.name)) {
                        out.add(ApkEntry(entry.name, entry.size))
                    }
                    while (true) {
                        if (zin.read(buf) <= 0) break
                    }
                }
            }
        } catch (e: Exception) {
            // 部分条目损坏时，返回已扫到的部分
        }
        out.sortBy { it.path }
        return out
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
                    while (true) {
                        if (zin.read(buf) <= 0) break
                    }
                }
            }
        } catch (e: Exception) {
            return null
        }
        return null
    }
}