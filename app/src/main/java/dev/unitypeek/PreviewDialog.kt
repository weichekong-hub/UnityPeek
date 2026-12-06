package dev.unitypeek

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.unitypeek.core.unity.AssetItem
import dev.unitypeek.core.unity.AudioExporter
import dev.unitypeek.core.unity.ClassIds
import dev.unitypeek.core.unity.FieldValue
import dev.unitypeek.core.unity.ObjectReader
import dev.unitypeek.core.unity.TextAssetExporter
import dev.unitypeek.core.unity.TextureExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class PreviewTab(val label: String) {
    PREVIEW("预览"),
    FIELDS("字段"),
    RAW("原始"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreviewDialog(
    asset: AssetItem,
    vm: MainViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var tab by remember { mutableStateOf(PreviewTab.PREVIEW) }
    var message by remember { mutableStateOf<String?>(null) }

    val scope = rememberCoroutineScope()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            // 标题
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            iconForAsset(asset),
                            null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        asset.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Text(
                        "${asset.typeName} · ${asset.readableSize} · #${asset.pathId}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Outlined.Close, "关闭")
                }
            }

            Spacer(Modifier.height(16.dp))

            // Tab
            PrimaryTabRow(selectedTabIndex = tab.ordinal) {
                PreviewTab.entries.forEach { t ->
                    Tab(
                        selected = tab == t,
                        onClick = { tab = t },
                        text = { Text(t.label) },
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            Box(Modifier.fillMaxWidth().heightIn(min = 200.dp, max = 460.dp)) {
                when (tab) {
                    PreviewTab.PREVIEW -> PreviewContent(asset, vm)
                    PreviewTab.FIELDS -> FieldsContent(asset)
                    PreviewTab.RAW -> RawContent(asset)
                }
            }

            Spacer(Modifier.height(16.dp))

            // 操作按钮
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ClassIds.isTexture(asset.classId)) {
                    FilledTonalButton(
                        onClick = {
                            vm.exportPng(context, asset) { message = it }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.Image, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("导出 PNG")
                    }
                }
                if (ClassIds.isTextAsset(asset.classId)) {
                    var textMenu by remember { mutableStateOf(false) }
                    Box(Modifier.weight(1f)) {
                        FilledTonalButton(
                            onClick = { textMenu = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Outlined.Save, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("导出文本", maxLines = 1)
                            Icon(Icons.Outlined.ArrowDropDown, null, Modifier.size(18.dp))
                        }
                        DropdownMenu(
                            expanded = textMenu,
                            onDismissRequest = { textMenu = false },
                        ) {
                            TextExportFormat.values().forEach { fmt ->
                                DropdownMenuItem(
                                    text = { Text(fmt.label) },
                                    onClick = {
                                        textMenu = false
                                        vm.exportText(context, asset, fmt) { message = it }
                                    },
                                )
                            }
                        }
                    }
                }
                if (ClassIds.isAudio(asset.classId)) {
                    FilledTonalButton(
                        onClick = {
                            vm.exportAudio(context, asset) { message = it }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.MusicNote, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("导出音频")
                    }
                }
                OutlinedButton(
                    onClick = {
                        vm.exportRaw(context, asset) { message = it }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.FileDownload, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("导出原始")
                }
            }

            message?.let {
                Spacer(Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }
    }
}

private fun iconForAsset(asset: AssetItem) = when {
    ClassIds.isTexture(asset.classId) -> Icons.Outlined.Image
    ClassIds.isAudio(asset.classId) -> Icons.Outlined.MusicNote
    ClassIds.isTextAsset(asset.classId) -> Icons.Outlined.Description
    ClassIds.isMesh(asset.classId) -> Icons.Outlined.PhotoSizeSelectLarge
    ClassIds.isFont(asset.classId) -> Icons.Outlined.TextFields
    asset.classId == ClassIds.MATERIAL -> Icons.Outlined.Palette
    asset.classId == ClassIds.SHADER -> Icons.Outlined.Code
    else -> Icons.Outlined.InsertDriveFile
}

@Composable
private fun PreviewContent(asset: AssetItem, vm: MainViewModel) {
    when {
        ClassIds.isTexture(asset.classId) -> TexturePreview(asset, vm)
        ClassIds.isTextAsset(asset.classId) -> TextPreview(asset)
        ClassIds.isAudio(asset.classId) -> AudioPreview(asset, vm)
        else -> {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Outlined.Info,
                        null,
                        tint = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(40.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "该类型暂无图形预览\n可查看「字段」标签页了解结构",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun TexturePreview(asset: AssetItem, vm: MainViewModel) {
    var result by remember(asset.key) { mutableStateOf<TextureExporter.DecodeResult?>(null) }

    LaunchedEffect(asset.key) {
        result = vm.decodeTextureAsync(asset)
    }

    val r = result
    if (r == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    Column(Modifier.fillMaxSize()) {
        if (r.bitmap != null) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                Box(Modifier.padding(12.dp), contentAlignment = Alignment.Center) {
                    Image(
                        bitmap = r.bitmap.asImageBitmap(),
                        contentDescription = asset.displayName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        } else {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(
                    r.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        r.meta?.let { meta ->
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InfoChip("${meta.width}×${meta.height}")
                InfoChip(meta.formatName)
                InfoChip("${meta.pixelBytes.size} B")
                if (meta.streamPath.isNotBlank()) InfoChip("外部流")
            }
        }
    }
}

@Composable
private fun AudioPreview(asset: AssetItem, vm: MainViewModel) {
    val context = LocalContext.current
    var info by remember(asset.key) { mutableStateOf<AudioExporter.ExtractResult?>(null) }
    var detail by remember(asset.key) { mutableStateOf("") }
    var playing by remember(asset.key) { mutableStateOf(false) }
    var player by remember(asset.key) { mutableStateOf<android.media.MediaPlayer?>(null) }

    LaunchedEffect(asset.key) {
        val prepared = withContext(Dispatchers.IO) { vm.prepareAudio(context, asset) }
        detail = prepared.detail
        info = prepared.result
    }

    DisposableEffect(asset.key) {
        onDispose {
            runCatching { player?.release() }
            player = null
        }
    }

    Column(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.size(96.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Outlined.MusicNote,
                    null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(44.dp),
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        val r = info
        if (r?.data != null) {
            FilledIconButton(
                onClick = {
                    if (playing) {
                        runCatching { player?.pause() }
                        playing = false
                    } else {
                        val existing = player
                        if (existing != null) {
                            runCatching { existing.start() }
                            playing = true
                        } else {
                            val path = vm.cachedAudioPath(asset)
                            if (path != null) {
                                runCatching {
                                    val mp = android.media.MediaPlayer()
                                    mp.setDataSource(path)
                                    mp.prepare()
                                    mp.setOnCompletionListener { playing = false }
                                    mp.start()
                                    player = mp
                                    playing = true
                                }.onFailure { detail = "播放失败：${it.message}" }
                            }
                        }
                    }
                },
                modifier = Modifier.size(64.dp),
            ) {
                Icon(
                    if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    if (playing) "暂停" else "播放",
                    modifier = Modifier.size(30.dp),
                )
            }
            Spacer(Modifier.height(14.dp))
        }

        Text(
            detail.ifBlank { "正在解析音频…" },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "可通过下方按钮导出为完整音频文件",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline,
        )
    }
}

@Composable
private fun InfoChip(text: String) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            color = MaterialTheme.colorScheme.onTertiaryContainer,
        )
    }
}

@Composable
private fun TextPreview(asset: AssetItem) {
    var text by remember(asset.key) { mutableStateOf<TextAssetExporter.TextResult?>(null) }
    var loading by remember(asset.key) { mutableStateOf(true) }

    LaunchedEffect(asset.key) {
        text = withContext(Dispatchers.Default) {
            runCatching { TextAssetExporter.read(asset) }.getOrNull()
        }
        loading = false
    }

    val current = text

    when {
        loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }

        current == null || current.content.isBlank() -> Box(
            Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "内容为二进制或无法以文本显示（可导出原始数据）",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        else -> Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyColumn(Modifier.padding(14.dp)) {
                item {
                    Text(
                        current.content.take(200_000),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@Composable
private fun FieldsContent(asset: AssetItem) {
    var tree by remember(asset.key) { mutableStateOf<FieldValue?>(null) }
    var loading by remember(asset.key) { mutableStateOf(true) }

    LaunchedEffect(asset.key) {
        val result = withContext(Dispatchers.Default) {
            runCatching {
                val typeTree = asset.typeTree ?: return@runCatching null
                ObjectReader(asset.rawBytes, typeTree, asset.serializedFile).readRoot()
            }.getOrNull()
        }
        tree = result
        loading = false
    }

    when {
        loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }

        tree == null || tree !is FieldValue.Group -> Box(
            Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Outlined.List,
                    null,
                    tint = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.size(40.dp),
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    if (asset.typeTree == null)
                        "该文件未包含 TypeTree\n（Unity 发布包常见，结构被剥离）"
                    else "字段解析失败",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        else -> LazyColumn(Modifier.fillMaxSize()) {
            items(flatten((tree as FieldValue.Group).fields)) { row ->
                FieldRow(row.first, row.second)
            }
        }
    }
}

/** 把字段树摊平成 (缩进层级, 字段) 列表，便于 LazyColumn 渲染 */
private fun flatten(fields: List<FieldValue>, depth: Int = 0): List<Pair<Int, FieldValue>> {
    val out = ArrayList<Pair<Int, FieldValue>>()
    for (f in fields) {
        out.add(depth to f)
        when (f) {
            is FieldValue.Group -> out.addAll(flatten(f.fields, depth + 1))
            is FieldValue.ArrayValue -> {
                if (f.items.size <= 32) {
                    out.addAll(flatten(f.items, depth + 1))
                } else {
                    // 大数组只展示前若干项与标记
                    out.addAll(flatten(f.items.take(8), depth + 1))
                    out.add(depth + 1 to FieldValue.Primitive("…", "", "共 ${f.items.size} 项"))
                }
            }
            else -> {}
        }
    }
    return out
}

@Composable
private fun FieldRow(depth: Int, field: FieldValue) {
    val indent = (depth * 14).dp
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
    ) {
        Spacer(Modifier.width(indent))
        when (field) {
            is FieldValue.Primitive -> {
                Text(
                    field.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontFamily = FontFamily.Monospace,
                )
                Text(" = ", style = MaterialTheme.typography.bodySmall)
                Text(
                    field.value,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            is FieldValue.Group -> {
                Text(
                    "${field.type} ${field.name}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
            is FieldValue.ArrayValue -> {
                Text(
                    "${field.elementType}[] ${field.name}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.tertiary,
                )
                Text(
                    " [${field.items.size}]",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
            is FieldValue.PptrValue -> {
                Text(
                    "${field.name}: PPtr",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.secondary,
                )
                Text(
                    " file=${field.fileId} path=${field.pathId}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is FieldValue.Unknown -> {
                Text(
                    "${field.name}: <${field.type}> ${field.reason}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun RawContent(asset: AssetItem) {
    val dump by remember(asset.key) {
        mutableStateOf(dev.unitypeek.core.unity.formatHexDump(asset.rawBytes))
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(Modifier.padding(14.dp)) {
            item {
                Text(
                    dump,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}