# UnityPeek 构建与使用说明

## 一、环境

| 项目 | 要求 |
|---|---|
| JDK | 17（编译用） |
| Android SDK | compileSdk 34，buildTools 34.x |
| 最低运行版本 | Android 8.0（API 26） |
| Gradle | 8.7（wrapper 已配置） |
| AGP | 8.5.2 |

## 二、构建方式

### 方式 A：Android Studio（推荐）

1. `File → Open`，选择 `unity-unpacker/` 目录
2. 等待 Gradle Sync 完成
3. `Run ▶` 或 `Build → Build Bundle(s)/APK(s) → Build APK(s)`

### 方式 B：命令行

首次需生成 wrapper jar（仓库未内置二进制）：

```bash
cd unity-unpacker

# 若本机已装 Gradle 8.7+
gradle wrapper --gradle-version 8.7

# 构建 debug 包
./gradlew :app:assembleDebug

# 产物
ls app/build/outputs/apk/debug/app-debug.apk
```

> 说明：`gradle/wrapper/gradle-wrapper.jar` 是二进制文件，未随源码提供。
> 用 Android Studio 打开会自动补齐；命令行则先执行上面的 `gradle wrapper`。

### 方式 C：完全不用本地环境（推荐给当前场景）

工程已内置 GitHub Actions 配置（`.github/workflows/build.yml`）。把工程推到 GitHub 后：

1. 打开仓库的 **Actions** 页面
2. 选择 **Build APK** → **Run workflow**
3. 等待约 3-5 分钟
4. 在该次运行的 **Artifacts** 里下载 `UnityPeek-debug-apk`

工作流会自动完成：安装 JDK 17 → 安装 Android SDK 34 → 下载 Gradle 8.7 → 跑解析内核单元测试 → 构建 debug APK → 上传产物。

### 运行单元测试

```bash
./gradlew :app:testDebugUnitTest
```

测试覆盖：LZ4 block 解码、TypeTree 层级还原、UnityFS 解包、SerializedFile 解析、非法数据防御。

## 三、使用流程

1. 打开 App → 点「选择文件」
2. 选择目标 `AssetBundle`：
   - 常见形式：`*.bundle`、`*.ab`、`*.assets`、或无扩展名文件
   - 若是从游戏目录里取出的 `CAB-xxxxxxxx` 文件，也可直接选
3. 解析完成后，顶部会显示签名、Unity 版本、内部文件数量
4. 用搜索框 / 类型 Chip 过滤，点任意资源查看详情

### 详情页三个标签

| 标签 | 内容 |
|---|---|
| 预览 | 贴图显示图像；音频可播放；文本显示内容 |
| 字段 | 按 TypeTree 还原的完整字段树（含 PPtr 目标） |
| 原始 | 十六进制视图（含 ASCII 列） |

### 导出

- **单个贴图**：详情页 →「导出 PNG」
- **单个音频**：详情页 →「导出音频」（自动从 FSB5 抽出 ogg/wav/mp3）
- **文本**：详情页 →「导出文本」
- **任意资源原始字节**：详情页 →「导出原始」
- **全部贴图**：主界面右下角「批量导出贴图」

导出位置：`Download/` 目录（Android 10+ 走 MediaStore，无需权限）。

### 贴图显示不出来？

不少 Bundle 的像素存在**外部** `.resS` 文件里。此时：

1. 在游戏目录里找到同名的 `*.resS`（或 `*.resource`）
2. 主界面点「载入 .resS」选中它
3. 回到资源详情页重新预览

## 四、实现要点（供二次开发）

- **字节序**：UnityFS 头部大端、SerializedFile 头与元数据随文件 endian 字节、对象数据小端。`UReader` 用 `bigEndian` 显式控制，切勿全局固定。
- **块压缩**：UnityFS 按 block 表逐块压缩，必须逐块解压再拼接，不能整体喂 zlib。
- **TypeTree 对齐**：`metaFlag & 0x4000` 表示该字段后需 4 字节对齐，漏掉会让字段整体错位。
- **数组两种形态**：`Array`（前有 size:int，后跟 data）与 `vector`（长度在 byteSize 里）。
- **纹理格式**：`TextureFormat` 的序列化编号与 GraphicsFormat 不同，混用会解出错图。

## 五、已知限制

1. 若 Bundle 剥离了 TypeTree（国内发行包常见），字段树无法还原，贴图改用启发式定位。
2. ETC / ASTC / BC7 / BC6H / Crunch 等块压缩纹理未内置解码器，会提示导出原始数据而非给出错误图像。
3. 仅支持 `UnityFS` 容器；`UnityWeb` / `UnityRaw` 会明确提示不支持。
4. 超大 Bundle 受手机内存限制（App 已开启 largeHeap）。