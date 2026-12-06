package dev.unitypeek

import android.app.Application
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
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

    fun pickFile(context: android.content.Context, uri: Uri) {
        val name = FileAccess.displayName(context, uri)
        viewModelScope.launch {
            _state.update {
                it.copy(
                    loading = true, progress = 0f, stage = "读取文件…",
                    error = null, result = null, fileName = name, message = null
                )
            }
            try {
                val bytes = withContext(Dispatchers.IO) { FileAccess.readAll(context, uri) }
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

    /** 导出文本内容 */
    fun exportText(context: android.content.Context, asset: AssetItem, onDone: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val text = TextAssetExporter.read(asset)
                val ext = guessTextExt(text.content, asset.displayName)
                val name = safeFileName(asset.displayName) + ext
                withContext(Dispatchers.IO) { saveToDownloads(context, name, text.bytes) }
                onDone("已导出 $name")
            } catch (e: Exception) {
                onDone("导出失败：${e.message}")
            }
        }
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

    private fun guessTextExt(content: String, fallbackName: String): String {
        val trimmed = content.trimStart()
        return when {
            trimmed.startsWith("{") || trimmed.startsWith("[") -> ".json"
            trimmed.startsWith("<") -> ".xml"
            fallbackName.contains("shader", true) -> ".shader"
            else -> ".txt"
        }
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