package dev.unitypeek

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.unitypeek.core.unity.AssetItem
import dev.unitypeek.core.unity.ClassIds

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: MainViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }

    var previewTarget by remember { mutableStateOf<AssetItem?>(null) }
    var bulkMessage by remember { mutableStateOf<String?>(null) }
    var showExportPicker by remember { mutableStateOf(false) }

    val pickBundle = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) vm.pickFile(context, uri)
    }

    val pickRes = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) vm.loadResS(context, uri)
    }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            vm.clearMessage()
        }
    }

    LaunchedEffect(bulkMessage) {
        bulkMessage?.let {
            snackbar.showSnackbar(it)
            bulkMessage = null
        }
    }

    // 按类型导出：类型选择对话框
    if (showExportPicker) {
        ExportTypeDialog(
            state = state,
            onDismiss = { showExportPicker = false },
            onPick = { classId ->
                showExportPicker = false
                vm.exportByType(
                    context,
                    classId,
                    onProgress = { _, _ -> },
                    onDone = { msg -> bulkMessage = msg },
                )
            },
        )
    }

    // 预览对话框
    previewTarget?.let { asset ->
        PreviewDialog(
            asset = asset,
            vm = vm,
            onDismiss = { previewTarget = null },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopArea(
                state = state,
                onPick = { pickBundle.launch(arrayOf("*/*")) },
                onToggleLogs = vm::toggleLogs,
                onBack = { vm.closeApkEntry() },
            )
        },
        floatingActionButton = {
            if (state.result != null) {
                ExtendedFloatingActionButton(
                    onClick = { showExportPicker = true },
                    icon = { Icon(Icons.Filled.FileDownload, null) },
                    text = { Text("按类型导出") },
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
        ) {
            when {
                state.loading -> LoadingPane(state)
                state.apkEntries.isNotEmpty() && state.result == null && state.error == null ->
                    ApkEntryListPane(
                        state = state,
                        onOpen = { vm.openApkEntry(it) },
                        onOpenAll = { vm.openAllApkEntries() },
                        onPick = { pickBundle.launch(arrayOf("*/*")) },
                    )
                state.error != null -> ErrorPane(
                    message = state.error!!,
                    onRetry = { pickBundle.launch(arrayOf("*/*")) },
                )
                state.result == null -> EmptyPane(onPick = { pickBundle.launch(arrayOf("*/*")) })
                else -> AssetListPane(
                    state = state,
                    vm = vm,
                    onPreview = { previewTarget = it },
                    onPickRes = { pickRes.launch(arrayOf("*/*")) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TopArea(
    state: UiState,
    onPick: () -> Unit,
    onToggleLogs: () -> Unit,
    onBack: () -> Unit,
) {
    LargeTopAppBar(
        title = {
            Column {
                Text(
                    "UnityPeek",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                AnimatedVisibility(visible = state.fileName.isNotBlank()) {
                    Text(
                        text = state.apkSourcePath ?: state.fileName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        navigationIcon = {
            if (state.apkSourcePath != null) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回 APK 文件列表")
                }
            }
        },
        actions = {
            if (state.result != null) {
                IconButton(onClick = onToggleLogs) {
                    Icon(Icons.Outlined.BugReport, contentDescription = "解析日志")
                }
            }
            IconButton(onClick = onPick) {
                Icon(Icons.Outlined.FolderOpen, contentDescription = "打开文件")
            }
        },
        colors = TopAppBarDefaults.largeTopAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
        ),
    )
}

@Composable
private fun LoadingPane(state: UiState) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val animated by animateFloatAsState(state.progress, label = "progress")
        LinearProgressIndicator(
            progress = { animated },
            modifier = Modifier.fillMaxWidth().height(8.dp),
            strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
        )
        Spacer(Modifier.height(20.dp))
        Text(
            state.stage.ifBlank { "正在解析…" },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "${(animated * 100).toInt()}%",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun ErrorPane(message: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.errorContainer,
            modifier = Modifier.size(72.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Outlined.ErrorOutline,
                    null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(36.dp),
                )
            }
        }
        Spacer(Modifier.height(24.dp))
        Text("无法解析", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        FilledTonalButton(onClick = onRetry) {
            Icon(Icons.Outlined.Refresh, null)
            Spacer(Modifier.width(8.dp))
            Text("重新选择文件")
        }
    }
}

@Composable
private fun EmptyPane(onPick: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(88.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Outlined.Inventory2,
                    null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(40.dp),
                )
            }
        }
        Spacer(Modifier.height(24.dp))
        Text("解包 Unity 资源", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text(
            "选择一个 AssetBundle（.bundle / .ab / 无扩展名）、SerializedFile（.assets），\n或者直接选一个 APK —— 会自动列出里面的 Unity 资源。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(28.dp))
        Button(onClick = onPick, shape = RoundedCornerShape(20.dp)) {
            Icon(Icons.Outlined.Add, null)
            Spacer(Modifier.width(8.dp))
            Text("选择文件")
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "支持 UnityFS / UnityWeb / APK，自动处理 LZ4 与 LZMA 压缩块",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline,
        )
    }
}

@Composable
private fun AssetListPane(
    state: UiState,
    vm: MainViewModel,
    onPreview: (AssetItem) -> Unit,
    onPickRes: () -> Unit,
) {
    val assets = state.assets
    Column(Modifier.fillMaxSize()) {
        // 搜索框
        OutlinedTextField(
            value = state.query,
            onValueChange = vm::setQuery,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            placeholder = { Text("搜索名称、类型或 PathID") },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            trailingIcon = {
                if (state.query.isNotEmpty()) {
                    IconButton(onClick = { vm.setQuery("") }) {
                        Icon(Icons.Outlined.Clear, null)
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
        )

        Spacer(Modifier.height(8.dp))

        // 类型筛选 chips
        TypeFilterRow(state = state, vm = vm)

        // 统计信息
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val summary = state.result?.bundles?.firstOrNull()
            Column(Modifier.weight(1f)) {
                val total = state.result?.assetCount ?: 0
                Text(
                    if (assets.size == total) "共 $total 个资源"
                    else "筛选出 ${assets.size} / $total 个资源",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (summary != null) {
                    Text(
                        "${summary.signature} · Unity ${summary.unityVersion} · ${summary.entryCount} 个内部文件",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            AssistChip(
                onClick = onPickRes,
                label = { Text("载入 .resS", style = MaterialTheme.typography.labelSmall) },
                leadingIcon = {
                    Icon(Icons.Outlined.AttachFile, null, Modifier.size(16.dp))
                },
            )
        }

        if (state.showLogs) {
            LogPane(state)
        }

        LazyColumn(
            // Column 内必须用 weight 约束高度，否则 LazyColumn 拿到无界高度会测量失败
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(assets, key = { it.key }) { asset ->
                AssetRow(asset = asset, onClick = { onPreview(asset) })
            }
        }
    }
}

@Composable
private fun ExportTypeDialog(
    state: UiState,
    onDismiss: () -> Unit,
    onPick: (Int?) -> Unit,
) {
    val total = state.result?.assetCount ?: 0
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择要导出的资源类型") },
        text = {
            Column(
                Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                ExportTypeRow(
                    label = "全部类型",
                    count = total,
                    icon = Icons.Outlined.Inventory2,
                    onClick = { onPick(null) },
                )
                state.typeSummary.forEach { entry ->
                    val classId = entry.first
                    val count = entry.second
                    ExportTypeRow(
                        label = ClassIds.name(classId),
                        count = count,
                        icon = iconForClass(classId),
                        onClick = { onPick(classId) },
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "贴图导出 PNG，音频导出原格式，文本导出 .txt，其余类型导出原始 .bin",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun ExportTypeRow(
    label: String,
    count: Int,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = androidx.compose.ui.graphics.Color.Transparent,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Text(
                "$count",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ApkEntryListPane(
    state: UiState,
    onOpen: (String) -> Unit,
    onOpenAll: () -> Unit,
    onPick: () -> Unit,
) {
    val entries = state.apkEntries
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "APK 内发现 ${entries.size} 个 Unity 资源文件",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "点「全部解析」一次性汇总，或选单个文件",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AssistChip(
                onClick = onOpenAll,
                label = { Text("全部解析", style = MaterialTheme.typography.labelSmall) },
                leadingIcon = { Icon(Icons.Outlined.PlayArrow, null, Modifier.size(16.dp)) },
            )
            Spacer(Modifier.width(8.dp))
            AssistChip(
                onClick = onPick,
                label = { Text("换文件", style = MaterialTheme.typography.labelSmall) },
                leadingIcon = { Icon(Icons.Outlined.FolderOpen, null, Modifier.size(16.dp)) },
            )
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(entries, key = { it.path }) { entry ->
                Surface(
                    onClick = { onOpen(entry.path) },
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.Inventory2,
                            null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                entry.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${entry.kind.label} · ${entry.parentDir}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            entry.readableSize,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TypeFilterRow(state: UiState, vm: MainViewModel) {
    val summary = state.typeSummary
    if (summary.isEmpty()) return

    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        item {
            FilterChip(
                selected = state.filterClassId == null,
                onClick = { vm.setFilter(null) },
                label = { Text("全部") },
            )
        }
        items(summary.take(20), key = { it.first }) { entry ->
            val classId = entry.first
            val count = entry.second
            FilterChip(
                selected = state.filterClassId == classId,
                onClick = {
                    vm.setFilter(if (state.filterClassId == classId) null else classId)
                },
                label = { Text("${ClassIds.name(classId)} $count") },
                leadingIcon = {
                    Icon(iconForClass(classId), null, Modifier.size(18.dp))
                },
            )
        }
    }
}

private fun iconForClass(classId: Int) = when {
    ClassIds.isTexture(classId) -> Icons.Outlined.Image
    ClassIds.isAudio(classId) -> Icons.Outlined.MusicNote
    ClassIds.isTextAsset(classId) -> Icons.Outlined.Description
    ClassIds.isMesh(classId) -> Icons.Outlined.PhotoSizeSelectLarge
    ClassIds.isFont(classId) -> Icons.Outlined.TextFields
    classId == ClassIds.MATERIAL -> Icons.Outlined.Palette
    classId == ClassIds.SHADER -> Icons.Outlined.Code
    classId == 1 -> Icons.Outlined.Widgets
    classId == 4 -> Icons.Outlined.OpenWith
    else -> Icons.Outlined.InsertDriveFile
}

@Composable
private fun AssetRow(asset: AssetItem, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.size(44.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        iconForClass(asset.classId),
                        null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    asset.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "${asset.typeName} · ${asset.readableSize}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                "#${asset.pathId}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.outline,
            )
        }
    }
}

@Composable
private fun LogPane(state: UiState) {
    val logs = state.result?.logs ?: emptyList()
    val warns = state.result?.warnings ?: emptyList()
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .heightIn(max = 180.dp),
    ) {
        LazyColumn(Modifier.padding(12.dp)) {
            items(warns) { w ->
                Text(
                    "⚠ $w",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            items(logs) { l ->
                Text(
                    l,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}