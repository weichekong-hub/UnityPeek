package dev.unitypeek

import android.app.Application
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.unitypeek.core.ApkContainer
import dev.unitypeek.core.ApkEntry
import dev.unitypeek.core.ApkEntryKind
import dev.unitypeek.core.FileAccess
import dev.unitypeek.core.unity.AnalyzeResult
import dev.unitypeek.core.unity.AssetItem
import dev.unitypeek.core.unity.AudioExporter
import dev.unitypeek.core.unity.ClassIds
import dev.unitypeek.core.unity.TextAssetExporter
import dev.unitypeek.core.unity.TextureExporter
import dev.unitypeek.core.unity.UnityAnalyzer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SortMode(val label: String) {
    TYPE("按类型"),
    NAME("按名称"),
    SIZE("按大小"),
}

/** 文本类资源的导出格式 */
enum class TextExportFormat(val label: String, val extension: String) {
    TXT("纯文本 .txt", ".txt"),
    JSON("JSON .json", ".json"),
    XML("XML .xml", ".xml"),
    BYTES("原始字节 .bytes", ".bytes"),
}

data class UiState(
    val loading: Boolean = false,
    val progress: Float = 0f,
    val stage: String = "",
    val fileName: String = "",
    val result: AnalyzeResult? = null,
    val error: String? = null,
    val query: String = "",
    val filterClassId: Int? = null,
    val sortMode: SortMode = SortMode.TYPE,
    val message: String? = null,
    val showLogs: Boolean = false,
    /** 当前输入是 APK 时，内部候选 Unity 文件列表 */
    val apkEntries: List<ApkEntry> = emptyList(),
    /** 正在解析的 APK 内部条目路径（用于显示来源） */
    val apkSourcePath: String? = null,
) {
    val assets: List<AssetItem>
        get() {
            val all = result?.assets ?: emptyList()
            val filtered = all.filter { a ->
                (filterClassId == null || a.classId == filterClassId) &&
                    (query.isBlank() || a.name.contains(query, true) ||
                        a.typeName.contains(query, true) ||
                        a.pathId.toString() == query.trim())
            }
            return when (sortMode) {
                SortMode.TYPE -> filtered.sortedWith(
                    compareBy<AssetItem> { it.typeName }.thenByDescending { it.size }
                )
                SortMode.NAME -> filtered.sortedBy { it.name.lowercase() }
                SortMode.SIZE -> filtered.sortedByDescending { it.size }
            }
        }

    val typeSummary: List<Pair<Int, Int>>
        get() = (result?.assets ?: emptyList())
            .groupingBy { it.classId }
            .eachCount()
            .toList()
            .sortedByDescending { it.second }
}

data class AudioPrepared(
    val result: AudioExporter.ExtractResult?,
    val detail: String,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** 缓存：resS 文件名 → 数据，用于解析贴图外置像素 */
    private var resCache: Map<String, ByteArray> = emptyMap()

    /** 缓存：已解析音频的本地文件路径 */
    private val audioCache = HashMap<String, String>()

    /** 当前 APK 的原始字节（用于从中抽取内部条目） */
    private var apkBytes: ByteArray? = null

    fun pickFile(context: android.content.Context, uri: Uri) {
        val name = FileAccess.displayName(context, uri)
        apkBytes = null
        viewModelScope.launch {
            _state.update {
                it.copy(
                    loading = true, progress = 0f, stage = "读取文件…",
                    error = null, result = null, fileName = name, message = null,
                    apkEntries = emptyList(), apkSourcePath = null
                )
            }
            try {
                val bytes = withContext(Dispatchers.IO) { FileAccess.readAll(context, uri) }

                // 先判断是不是 APK：是则列出内部候选资源，让用户选
                _state.update { it.copy(stage = "检查文件类型…") }
                val isApk = withContext(Dispatchers.Default) { ApkContainer.looksLikeApk(bytes) }
                if (isApk) {
                    _state.update { it.copy(stage = "扫描 APK 内部资源…") }
                    var scanned = 0
                    val entries = withContext(Dispatchers.Default) {
                        ApkContainer.listUnityEntries(bytes) { name ->
                            scanned++
                            if (scanned % 20 == 0) {
                                _state.update { s -> s.copy(stage = "已发现 $scanned 个 Unity 文件…（${name.substringAfterLast('/')}）") }
                            }
                        }
                    }
                    apkBytes = bytes
                    _state.update {
                        it.copy(
                            loading = false, progress = 0f, stage = "",
                            fileName = name,
                            apkEntries = entries,
                            error = if (entries.isEmpty())
                                "这是一个 APK，但里面没有找到可解析的 Unity 资源\n（可能资源已加密或不是 Unity 引擎）"
                            else null,
                        )
                    }
                    return@launch
                }

                _state.update {
                    it.copy(stage = "解析中…（${formatSize(bytes.size.toLong())}）")
                }
                val result = withContext(Dispatchers.Default) {
                    UnityAnalyzer.analyzeBundle(name, bytes) { p, msg ->
                        _state.update { s -> s.copy(progress = p, stage = msg) }
                    }
                }
                // 换包时清空旧的 .resS 缓存，避免串包
                resCache = emptyMap()

                _state.update {
                    it.copy(
                        loading = false, progress = 1f, stage = "完成",
                        result = result,
                        error = if (result.assets.isEmpty()) "解析成功但没有发现可浏览资源" else null,
                    )
                }
            } catch (e: OutOfMemoryError) {
                _state.update {
                    it.copy(loading = false, error = "内存不足：该文件过大，建议在电脑端处理或分卷读取")
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(loading = false, error = "解析失败：${e.message}")
                }
            }
        }
    }

    fun loadResS(context: android.content.Context, uri: Uri) {
        viewModelScope.launch {
            try {
                val name = FileAccess.displayName(context, uri)
                val bytes = withContext(Dispatchers.IO) { FileAccess.readAll(context, uri) }
                // 同时按"完整路径"和"文件名"登记，兼容 bundle 里记录的是哪种形式
                resCache = resCache + (name to bytes) + (name.substringAfterLast('/') to bytes)
                _state.update {
                    it.copy(message = "已载入 $name（${formatSize(bytes.size.toLong())}）")
                }
            } catch (e: Exception) {
                _state.update { it.copy(message = "载入 resS 失败：${e.message}") }
            }
        }
    }

    /** 选中 APK 内部的一个 Unity 文件并解析 */
    fun openApkEntry(name: String) {
        val holder = apkBytes
        if (holder == null) {
            _state.update { it.copy(message = "APK 数据已失效，请重新选择文件") }
            return
        }
        viewModelScope.launch {
            _state.update {
                it.copy(
                    loading = true, progress = 0f, stage = "抽取 $name …",
                    error = null, result = null, message = null,
                    apkSourcePath = name,
                )
            }
            try {
                val entryBytes = withContext(Dispatchers.IO) {
                    ApkContainer.readEntry(holder, name)
                } ?: throw IllegalStateException("无法从 APK 中读出 $name")

                _state.update {
                    it.copy(stage = "解析中…（${formatSize(entryBytes.size.toLong())}）")
                }
                val shortName = name.substringAfterLast('/')
                val result = withContext(Dispatchers.Default) {
                    UnityAnalyzer.analyzeBundle(shortName, entryBytes) { p, msg ->
                        _state.update { s -> s.copy(progress = p, stage = msg) }
                    }
                }
                resCache = emptyMap()

                _state.update {
                    it.copy(
                        loading = false, progress = 1f, stage = "完成",
                        result = result,
                        error = if (result.assets.isEmpty()) "解析成功但没有发现可浏览资源" else null,
                    )
                }
            } catch (e: OutOfMemoryError) {
                _state.update {
                    it.copy(loading = false, error = "内存不足：该资源过大")
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(loading = false, error = "解析失败：${e.message}")
                }
            }
        }
    }

    /**
     * 一次性解析 APK 内所有 Unity 资源文件，合并成一个资源列表。
     *
     * 地址化（Addressables）的包会把资源拆成上千个独立文件，逐个点开不现实；
     * 这里顺序解析并汇总，界面上的类型筛选 / 搜索 / 按类型导出都能直接用在合并结果上。
     */
    fun openAllApkEntries() {
        val holder = apkBytes
        if (holder == null) {
            _state.update { it.copy(message = "APK 数据已失效，请重新选择文件") }
            return
        }
        val targets = _state.value.apkEntries.filter {
            it.kind == ApkEntryKind.BUNDLE || it.kind == ApkEntryKind.SERIALIZED
        }
        if (targets.isEmpty()) {
            _state.update { it.copy(message = "没有可解析的 Unity 资源文件") }
            return
        }
        viewModelScope.launch {
            _state.update { s ->
                s.copy(
                    loading = true, progress = 0f,
                    stage = "准备解析 ${targets.size} 个文件…",
                    error = null, result = null, message = null,
                    apkSourcePath = s.apkSourcePath ?: s.fileName,
                )
            }
            try {
                val assets = ArrayList<AssetItem>()
                val logs = ArrayList<String>()
                val warnings = ArrayList<String>()
                val versions = LinkedHashSet<String>()
                var done = 0
                var failed = 0
                var totalBytes = 0L
                var truncated = false
                val budget = 150L * 1024 * 1024
                val wanted = targets.mapTo(LinkedHashSet()) { it.path }
                val nameByPath = targets.associate { it.path to it.displayName }

                // 单趟遍历 zip：上千个碎片文件也只解压一遍
                ApkContainer.forEachEntry(holder, wanted) { path, bytes ->
                    if (truncated) return@forEachEntry
                    done++
                    val shortName = nameByPath[path] ?: path.substringAfterLast('/')
                    if (done % 5 == 1 || done == targets.size) {
                        _state.update { s ->
                            s.copy(
                                progress = done.toFloat() / targets.size.toFloat(),
                                stage = "解析 $done/${targets.size}：$shortName" +
                                    "（已得 ${assets.size} 个资源）",
                            )
                        }
                    }
                    try {
                        val r = UnityAnalyzer.analyzeBundle(shortName, bytes)
                        assets.addAll(r.assets)
                        logs.addAll(r.logs)
                        warnings.addAll(r.warnings)
                        versions.addAll(r.unityVersions)
                        totalBytes += r.assets.sumOf { a -> a.size.toLong() }
                    } catch (e: Exception) {
                        failed++
                        warnings.add("$shortName：${e.message}")
                    }
                    if (totalBytes > budget) {
                        truncated = true
                        warnings.add("已加载超过 150 MB 资源数据，为保证稳定提前停止；可单独打开剩余文件")
                    }
                }

                if (done < targets.size) {
                    failed += targets.size - done
                }

                resCache = emptyMap()
                val merged = AnalyzeResult(
                    bundles = emptyList(),
                    assets = assets,
                    logs = logs,
                    warnings = warnings,
                    unityVersions = versions.toList(),
                )
                _state.update {
                    it.copy(
                        loading = false, progress = 1f, stage = "完成",
                        result = merged,
                        error = if (assets.isEmpty()) "扫描了 ${targets.size} 个文件，没有解析出资源" else null,
                        message = "合并 ${targets.size} 个文件，共 ${assets.size} 个资源" +
                            if (failed > 0) "（$failed 个失败）" else "",
                    )
                }
            } catch (e: OutOfMemoryError) {
                _state.update {
                    it.copy(loading = false, error = "内存不足：该 APK 资源太多，建议逐个文件解析")
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(loading = false, error = "批量解析失败：${e.message}")
                }
            }
        }
    }

    /** 返回 APK 条目列表，供 UI 返回上一层 */
    fun closeApkEntry() {
        _state.update {
            it.copy(result = null, error = null, apkSourcePath = null, progress = 0f, stage = "")
        }
    }

    fun decodeTexture(asset: AssetItem): TextureExporter.DecodeResult =
        TextureExporter.decode(asset) { key -> resCache[key] ?: resCache[key.substringAfterLast('/')] }
    /** 解析纹理（放在后台线程执行，避免大图卡 UI） */
    suspend fun decodeTextureAsync(asset: AssetItem): TextureExporter.DecodeResult =
        withContext(Dispatchers.Default) {
            TextureExporter.decode(asset) { key ->
                resCache[key] ?: resCache[key.substringAfterLast('/')]
            }
        }

    fun setQuery(q: String) = _state.update { it.copy(query = q) }

    fun setFilter(classId: Int?) = _state.update { it.copy(filterClassId = classId) }

    fun setSort(mode: SortMode) = _state.update { it.copy(sortMode = mode) }

    fun toggleLogs() = _state.update { it.copy(showLogs = !it.showLogs) }

    fun clearMessage() = _state.update { it.copy(message = null) }

    /** 导出单个资源的原始字节 */
    fun exportRaw(context: android.content.Context, asset: AssetItem, onDone: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val name = safeFileName(asset.displayName) + ".bin"
                withContext(Dispatchers.IO) { saveToDownloads(context, name, asset.rawBytes) }
                onDone("已导出 $name")
            } catch (e: Exception) {
                onDone("导出失败：${e.message}")
            }
        }
    }

    /** 导出贴图为 PNG */
    fun exportPng(context: android.content.Context, asset: AssetItem, onDone: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val decoded = decodeTexture(asset)
                val bmp = decoded.bitmap
                if (bmp == null) {
                    onDone("无法解码该纹理格式（${decoded.message}）")
                    return@launch
                }
                val bytes = TextureExporter.toPng(bmp)
                val name = safeFileName(asset.displayName) + ".png"
                withContext(Dispatchers.IO) { saveToDownloads(context, name, bytes) }
                onDone("已导出 $name")
            } catch (e: Exception) {
                onDone("导出失败：${e.message}")
            }
        }
    }

    /** 导出文本内容（按用户选择的格式） */
    fun exportText(
        context: android.content.Context,
        asset: AssetItem,
        format: TextExportFormat,
        onDone: (String) -> Unit,
    ) {
        viewModelScope.launch {
            try {
                val text = TextAssetExporter.read(asset)
                val baseName = safeFileName(asset.displayName)
                val (fileName, data) = when (format) {
                    TextExportFormat.TXT -> baseName + ".txt" to text.content.toByteArray(Charsets.UTF_8)
                    TextExportFormat.JSON -> baseName + ".json" to toJson(text).toByteArray(Charsets.UTF_8)
                    TextExportFormat.XML -> baseName + ".xml" to toXml(text).toByteArray(Charsets.UTF_8)
                    TextExportFormat.BYTES -> baseName + ".bytes" to text.bytes
                }
                withContext(Dispatchers.IO) { saveToDownloads(context, fileName, data) }
                onDone("已导出 $fileName（${format.label}）")
            } catch (e: Exception) {
                onDone("导出失败：${e.message}")
            }
        }
    }

    /** 把文本资源包装成 JSON 文档，便于外部编辑后再回写 */
    private fun toJson(text: TextAssetExporter.TextResult): String {
        return buildString {
            append("{\n")
            append("  \"name\": \"").append(jsonEscape(text.name)).append("\",\n")
            append("  \"size\": ").append(text.bytes.size).append(",\n")
            append("  \"content\": \"").append(jsonEscape(text.content)).append("\"\n")
            append("}\n")
        }
    }

    private fun toXml(text: TextAssetExporter.TextResult): String {
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<textAsset name=\"").append(xmlEscape(text.name)).append("\" size=\"")
                .append(text.bytes.size).append("\">\n")
            append(xmlEscape(text.content))
            append("\n</textAsset>\n")
        }
    }

    private fun jsonEscape(s: String): String {
        val sb = StringBuilder(s.length + 16)
        for (ch in s) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch < ' ') sb.append(String.format("\\u%04x", ch.code)) else sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun xmlEscape(s: String): String {
        val amp = "&" + "amp;"
        val lt = "&" + "lt;"
        val gt = "&" + "gt;"
        return s.replace("&", amp).replace("<", lt).replace(">", gt)
    }

/** 解析音频并写入缓存文件（供内嵌播放用），返回结果与说明文本 */
    fun prepareAudio(context: android.content.Context, asset: AssetItem): AudioPrepared {
        return try {
            val info = AudioExporter.readClip(asset) { key ->
                resCache[key] ?: resCache[key.substringAfterLast('/')]
            }
            val extracted = AudioExporter.extract(info)
            if (extracted.data == null) {
                return AudioPrepared(extracted, extracted.message)
            }
            val dir = java.io.File(context.cacheDir, "audio_preview").apply { mkdirs() }
            val f = java.io.File(dir, "preview_${asset.pathId}.${extracted.extension}")
            f.writeBytes(extracted.data)
            audioCache[asset.key] = f.absolutePath
            AudioPrepared(
                extracted,
                "${extracted.message} · ${formatSize(extracted.data.size.toLong())}"
            )
        } catch (e: Exception) {
            AudioPrepared(null, "解析失败：${e.message}")
        }
    }

    /** 内嵌播放用的本地缓存路径（未解析过则为 null） */
    fun cachedAudioPath(asset: AssetItem): String? = audioCache[asset.key]

    /** 导出音频（自动识别 FSB5 / Ogg / WAV） */
    fun exportAudio(context: android.content.Context, asset: AssetItem, onDone: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val info = withContext(Dispatchers.Default) {
                    AudioExporter.readClip(asset) { key ->
                        resCache[key] ?: resCache[key.substringAfterLast('/')]
                    }
                }
                val extracted = withContext(Dispatchers.Default) { AudioExporter.extract(info) }
                val data = extracted.data
                if (data == null) {
                    onDone("导出失败：${extracted.message}")
                    return@launch
                }
                val base = if (info.name.isBlank()) asset.displayName else info.name
                val name = safeFileName(base) + "." + extracted.extension
                withContext(Dispatchers.IO) { saveToDownloads(context, name, data) }
                onDone("已导出 $name（${extracted.message}）")
            } catch (e: Exception) {
                onDone("导出失败：${e.message}")
            }
        }
    }

    /**
     * 导出全部可解纹理为 PNG（Android 10+ 用 MediaStore，免存储权限）
     */
    fun exportAllTextures(
        context: android.content.Context,
        onProgress: (Int, Int) -> Unit,
        onDone: (String) -> Unit,
    ) {
        viewModelScope.launch {
            val targets = (state.value.result?.assets ?: emptyList())
                .filter { ClassIds.isTexture(it.classId) }
            if (targets.isEmpty()) {
                onDone("没有找到贴图资源")
                return@launch
            }
            var ok = 0
            var fail = 0
            withContext(Dispatchers.IO) {
                targets.forEachIndexed { i, asset ->
                    try {
                        val decoded = decodeTexture(asset)
                        val bmp = decoded.bitmap
                        if (bmp != null) {
                            val bytes = TextureExporter.toPng(bmp)
                            saveToDownloads(
                                context,
                                safeFileName(asset.displayName) + "_${asset.pathId}.png",
                                bytes
                            )
                            ok++
                        } else {
                            fail++
                        }
                    } catch (e: Exception) {
                        fail++
                    }
                    withContext(Dispatchers.Main) { onProgress(i + 1, targets.size) }
                }
            }
            onDone("导出完成：成功 $ok，跳过 $fail")
        }
    }

    /**
     * 按资源类型批量导出。
     *
     * @param classId null 表示全部类型；否则只导出该 ClassID 的资源
     *
     * 每种类型会选最合适的产物格式：
     *   贴图 → PNG（解不出则退回原始字节）
     *   音频 → 原始音频（ogg/wav/mp3）
     *   文本 → .txt
     *   其它（Mesh/Shader/Font/MonoBehaviour…）→ .bytes 原始数据
     */
    fun exportByType(
        context: android.content.Context,
        classId: Int?,
        onProgress: (Int, Int) -> Unit,
        onDone: (String) -> Unit,
    ) {
        viewModelScope.launch {
            val all = state.value.result?.assets ?: emptyList()
            val targets = all.filter { classId == null || it.classId == classId }
            if (targets.isEmpty()) {
                onDone("没有可导出的资源")
                return@launch
            }

            var ok = 0
            var fail = 0
            withContext(Dispatchers.IO) {
                targets.forEachIndexed { i, asset ->
                    try {
                        val label = ClassIds.name(asset.classId)
                        val base = safeFileName(asset.displayName) + "_${asset.pathId}"

                        when {
                            ClassIds.isTexture(asset.classId) -> {
                                val decoded = decodeTexture(asset)
                                val bmp = decoded.bitmap
                                if (bmp != null) {
                                    saveToDownloads(context, "$base.png", TextureExporter.toPng(bmp))
                                    ok++
                                } else {
                                    saveToDownloads(context, "$base.bin", asset.rawBytes)
                                    fail++
                                }
                            }

                            ClassIds.isAudio(asset.classId) -> {
                                val info = AudioExporter.readClip(asset) { key ->
                                    resCache[key] ?: resCache[key.substringAfterLast('/')]
                                }
                                val extracted = AudioExporter.extract(info)
                                val data = extracted.data
                                if (data != null) {
                                    saveToDownloads(
                                        context,
                                        "$base.${extracted.extension}",
                                        data
                                    )
                                    ok++
                                } else {
                                    saveToDownloads(context, "$base.bin", asset.rawBytes)
                                    fail++
                                }
                            }

                            ClassIds.isTextAsset(asset.classId) -> {
                                val text = TextAssetExporter.read(asset)
                                saveToDownloads(
                                    context,
                                    "$base.txt",
                                    text.content.toByteArray(Charsets.UTF_8)
                                )
                                ok++
                            }

                            else -> {
                                // Mesh / Shader / Font / MonoBehaviour / Animator …
                                saveToDownloads(context, "$base($label).bin", asset.rawBytes)
                                ok++
                            }
                        }
                    } catch (e: Exception) {
                        fail++
                    }
                    withContext(Dispatchers.Main) { onProgress(i + 1, targets.size) }
                }
            }
            onDone("导出完成：成功 $ok，跳过 $fail")
        }
    }

    private fun saveToDownloads(context: android.content.Context, name: String, bytes: ByteArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mimeOf(name))
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("无法创建导出文件")
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: throw IllegalStateException("无法写入导出文件")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } else {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!dir.exists()) dir.mkdirs()
            val f = java.io.File(dir, name)
            f.writeBytes(bytes)
        }
    }

    private fun mimeOf(name: String): String = when (name.substringAfterLast('.').lowercase()) {
        "png" -> "image/png"
        "json" -> "application/json"
        "txt" -> "text/plain"
        "xml" -> "text/xml"
        "ogg" -> "audio/ogg"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        else -> "application/octet-stream"
    }

    private fun safeFileName(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        return if (cleaned.isBlank()) "asset" else cleaned.take(120)
    }

    private fun formatSize(size: Long): String = when {
        size < 1024 -> "$size B"
        size < 1024 * 1024 -> String.format("%.1f KB", size / 1024.0)
        else -> String.format("%.2f MB", size / (1024.0 * 1024.0))
    }
}