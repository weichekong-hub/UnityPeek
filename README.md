# UnityPeek

一个 Material 3 风格的 Android 端 Unity 资源解包 / 浏览工具。

不依赖任何第三方解包库，全部解析逻辑在 `dev.unitypeek.core.unity` 内自行实现。

## 功能

- **容器解析**：`UnityFS`（含 LZ4 / LZMA / 无压缩），或直接读取已是 `SerializedFile` 的 `.assets`
- **结构还原**：读取 `SerializedFile` 的类型表、对象表、外部引用，并按 TypeTree 把对象字节还原成字段树
- **资源浏览**：按类型分组、按名称/PathID 搜索、按类型筛选
- **贴图**：RGBA32 / BGRA32 / ARGB32 / RGB24 / ALPHA8 / R8 / RGB565 / RGBA4444 / DXT1 / DXT5 软件解码预览，导出 PNG；支持外置 `.resS` 像素
- **音频**：AudioClip 抽取，识别 FSB5 / Ogg / WAV / MP3，可内嵌播放并导出
- **文本**：TextAsset 预览与导出
- **批量**：一键把所有可解贴图导出到 `Download/`

## 目录结构

```
app/src/main/java/dev/unitypeek/
├── MainActivity.kt          入口
├── MainScreen.kt            主界面（列表 / 筛选 / 加载 / 错误态）
├── PreviewDialog.kt         资源预览（贴图 / 音频 / 文本 / 字段树 / 原始字节）
├── MainViewModel.kt         状态管理与导出
├── core/
│   ├── FileAccess.kt        SAF 文件读取
│   └── unity/
│       ├── UReader.kt            二进制游标（显式字节序）
│       ├── UnityFs.kt            UnityFS 容器 + block 表
│       ├── Lz4Block.kt           LZ4 block 解码
│       ├── Lzma.kt               LZMA 解码
│       ├── SerializedFile.kt     头部 / 类型表 / 对象表
│       ├── TypeTree.kt           TypeTree 与字符串缓冲
│       ├── ObjectReader.kt       按 TypeTree 读字段树
│       ├── UnityAnalyzer.kt      分析总入口
│       ├── TextureDecoder.kt     纹理格式与软件解码
│       ├── TextureExporter.kt    纹理 / 文本解析
│       ├── AudioExporter.kt      音频抽取
│       ├── ClassIds.kt           ClassID 名称表
│       └── HexDump.kt            十六进制视图
└── ui/UiTheme.kt            MD3 主题（Android 12+ 动态取色）
```

## 构建

需要 JDK 17 与 Android SDK 34：

```bash
./gradlew :app:assembleDebug
```

生成的 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。

## 已知限制

- 若 Bundle 在构建时**剥离了 TypeTree**（国内发行包常见），字段结构无法完整还原，此时贴图改用启发式定位，能预览但不保证所有版本都准确。
- ETC / ASTC / BC7 等块压缩纹理需要专用解码器，当前返回「需导出原始数据」而不是错误图像。
- 像素位于外部 `.resS` 的贴图需要手动「载入 .resS」后再预览。
- 超大 Bundle（>1 GB）受手机内存限制，建议在桌面端处理。
- 仅支持 `UnityFS` 容器；`UnityWeb` / `UnityRaw` 会明确提示不支持。

## 更多

构建步骤、使用流程与实现要点见 [BUILD.md](BUILD.md)。

## 许可

仅供学习与自有资源处理使用。
