# ML Kit 标签识别 Demo — LabelScanner

安卓版标签扫描 App：拍照 / 相册 / 实时识别 AAMI 标签，解析 7 个字段，支持对比结论和日志追溯。

## 下载安装包

直接在右侧 **Releases** 里下载最新版 APK（`LabelScanner-Android`），装到安卓手机或平板上就能用。每次往仓库 push 代码，GitHub Actions 都会自动编译并发布新版 APK。

## 版本记录

- **v1.9（2026-12-04）**：扫码枪自动清空根治——不再依赖回车后缀信号，改成只看时间间隔：两次扫描之间停顿超过 800ms 就判定为新的一枪（同一条码的字符是几毫秒内连续进来的）；语音改成每识别一次都播——按“对比文本 + 结论”去重，换新条码结论相同也播，拍照/相册每次都播，实时模式同一件东西不刷屏；主界面底部显示版本号，方便区分装的是哪个版本。
- **v1.8（2026-12-04）**：扫码枪自动清空修复——条码+回车一次进文本时，换行分支先取出这次新进来的部分再判断，只保留新条码、旧文本清掉；语音只播一次修复——新一枪进对比框就把语音去重清零，下一条结论就算还是同一个“包含/不包含”也照常播（实时模式同一件东西仍不刷屏）；结论条再放大——字号 22sp 改 28sp、上下内边距 14dp 改 22dp。
- **v1.7（2026-12-04）**：扫码枪焦点修复——回车和 Tab 后缀键都拦截吃掉（按下抬起都不放行），扫完立刻把焦点拉回对比文本框，三个勾选框设成键盘走不到，焦点再也不会跳到勾选框上；语音音量修复——播报改走媒体音量通道，两个预录音换成响度归一化版本；结论条放大——字号 16sp 改 22sp、加粗、居中、上下内边距加大。
- **v1.6（2026-12-03）**：语音播报改成预录音，不用系统语音合成、不用装语言包——包含读“正确”，不包含读“不正确”（只在结论变化时播一次）；设置页只留一个“语音播报”开关，试听和检测语音按钮都删了。
- **v1.5（2026-12-03）**：摄像头预览区和下面区域之间加了一条可拖动的分隔线，上下拖就能调两块的大小，位置自动保存，下次打开还是上次调好的样子。
- **v1.4（2026-12-03）**：画面旋转 180° 设置（平板倒装时预览和拍照都转正）；扫码枪自动清空（回车武装 + 800ms 间隔兜底，识别后自动回焦点）；语音播报（出结论时读“包含 / 不包含”，可检测中文语音）；历史记录列表每行显示对比原始文本。
- **v1.3（2026-11-24）**：历史记录页新增“图片墙”入口（缩略图网格、点图看大图 + 记录详情）；主题换成 NoActionBar，去掉顶部蓝色标题栏（安卓 15 全面屏下标题栏会盖住页面顶部）。
- **v1.2（2026-11-24）**：新增日志记录功能（照搬 Windows 版方案）——每次识别出对比结论就记一条：序号、时间、来源（实时/拍照/打开图片）、7 个解析字段、条码、对比文本、结论、图片文件、图片哈希、OCR 原文；每天一个 CSV（UTF-8 带 BOM，Excel 直接打开），图片存 logs/images/，文件名 `日期_时间_序号.jpg`；实时模式只在结论出现时记，且结论和解析内容没变不重复记；设置页可开关日志、设保留天数（默认 90 天，0 = 永久保留），过期自动清理；主界面新增“历史记录”入口，可按日期和关键词搜索、点一条看详情（含图片预览）、导出当天 CSV 分享。日志存在应用私有目录，不需要额外存储权限。
- **v1.1（2026-11-20）**：拍照按钮、解析规则可配置（设置页）、对比功能（一条对比文本 + 区分大小写/忽略空格横杠/仅比对解析字段三个勾选 + 包含/不包含结论条）。
- **v1.0**：相册选图识别 + 实时相机识别，解析 7 个 AAMI 标签字段。

一个 Activity 实现两种用法，针对你前面那张 AAMI 标签（EXP Date / Lot / Qty / Serial / Cust PN / Bau No.）：

- **相册选图识别**：选一张标签照片 → 文字识别（中文）+ 条码识别 → 解析出 7 个字段 + 全文
- **实时相机识别**：点“开始实时识别”，相机对准标签 → 每 700ms 识别一帧，字段实时刷新

全部端侧运行，不用服务器、不用 API Key、不用联网。

## 文件清单（共 6 个文件，复制进新建工程即可）

| 文件 | 作用 |
|---|---|
| `app/build.gradle.kts` | 依赖：CameraX 1.4.0、ML Kit 文字识别 16.0.1、中文 16.0.1、条码 17.3.0 |
| `app/src/main/AndroidManifest.xml` | 只加了 CAMERA 权限 |
| `app/src/main/java/com/example/labelscanner/MainActivity.kt` | 全部逻辑（约 230 行） |
| `app/src/main/res/layout/activity_main.xml` | 预览 + 两个按钮 + 结果区 |
| `app/src/main/res/values/themes.xml` | 主题 |
| `build.gradle.kts` / `settings.gradle.kts` | 工程级配置 |

## 实施步骤（按顺序做，约 30 分钟）

### 第 0 步：准备
- Android Studio（任意近两年版本都行）
- 一台 Android 真机（API 24 / Android 7.0 以上），模拟器没有后置摄像头，实时模式测不了；相册模式可以在模拟器上测
- 电脑能联网：第一次 Sync Gradle 要下载依赖，约 200MB

### 第 1 步：新建工程（3 分钟）
1. Android Studio → New Project → **Empty Views Activity**
2. Name 填 `LabelScanner`，Package name 填 `com.example.labelscanner`
3. Language 选 **Kotlin**，Minimum SDK 选 **API 24**
4. 点 Finish，等首次 Sync 完成（右下角转圈停了再继续）

### 第 2 步：把这 6 个文件覆盖进去（2 分钟）
把本压缩包里的文件按同名路径覆盖到新建工程里，**只覆盖，不新建**：
- `app/build.gradle.kts` → 覆盖工程里的同名文件
- `app/src/main/AndroidManifest.xml` → 覆盖
- `app/src/main/java/com/example/labelscanner/MainActivity.kt` → 覆盖（包名要和第 1 步一致）
- `app/src/main/res/layout/activity_main.xml` → 覆盖
- `app/src/main/res/values/themes.xml` → 新增（新建工程里一般没有这个文件，直接放进去）
- 根目录 `build.gradle.kts` / `settings.gradle.kts` → 覆盖（如果新建工程的 AGP 版本比 8.5.2 新，保留工程自带的这两个文件，只改 app 那个）

### 第 3 步：Sync Gradle（5~10 分钟，第一次）
点顶部大象图标 **Sync Now**，等右下角提示 Sync 完成。
- 常见报错 `Could not resolve com.google.mlkit...`：检查电脑能访问 Google Maven（google() 仓库），换个网络重试
- 常见报错 `minSdk 24`：第 1 步 Minimum SDK 选错了，改回 API 24 再 Sync

### 第 4 步：跑起来，先测相册模式（2 分钟）
1. 真机连电脑，点 Run（▶），App 装到手机上
2. 点 **“相册选图识别”**，选一张前面那种标签照片
3. 预期结果（以你那张为例）：
```

EXP Date: 14D20261028
Lot No.: 1T2567770
Qty: 8400
Serial No.: 27T2868157-04
Cust PN: A0004-C707
Bau No.: PP000119553
DESC: SOT223 SPOT AG SFLA


（扫到的码值，一行一个）


（OCR 原文）
```
4. 如果某个字段显示“未识别”：先看里那行字认没认对——认对了是正则没配上，认错了是拍照角度/反光问题

### 第 5 步：再测实时模式（2 分钟）
1. 点 **“开始实时识别”**，允许相机权限
2. 把标签放在光线好的地方，相机对准，离 20~30cm，别晃
3. 字段会每 700ms 刷新一次；再点一次按钮停止

## 代码里最关键的 5 个点（改代码前先看）

1. **识别器只建一次**：`textRecognizer` / `barcodeScanner` 是 MainActivity 的成员变量，onCreate 建、onDestroy close。不要每帧 new，否则内存涨、越跑越卡。
2. **中文要单独建**：`ChineseTextRecognizerOptions.Builder().build()`，只用 `DEFAULT_OPTIONS` 认不出中文。
3. **图片要转 InputImage**：相册是 `InputImage.fromBitmap(bitmap, 0)`，相机是 `InputImage.fromMediaImage(mediaImage, rotationDegrees)`，第二个参数是旋转角度，写错了文字会横着认不出来。
4. **相机帧必须 close**：`analyze()` 里无论成功失败，最后都要 `imageProxy.close()`，代码里是放在 `addOnCompleteListener` 里的。漏了这句，相机几秒就卡死。
5. **实时要节流**：`700ms` 一帧，`STRATEGY_KEEP_ONLY_LATEST` 只留最新帧。去掉节流会排队、发热、结果闪得看不清。

## 改成你自己的标签格式

只改 `MainActivity.kt` 最下面的 `parseLabel()`，里面 7 条正则，一行一个字段：
```kotlin
"EXP Date" to find("""EXP\s*Date:?\s*([0-9A-Z]+)""")
```
格式：`"显示名" to find("""关键词正则:?\s*(要取的那段)""")`，括号里就是要取的值。换标签就改关键词和括号里的字符集，比如纯数字改成 `(\d+)`。

## 常见问题

| 现象 | 原因 / 办法 |
|---|---|
| 相册能认，实时认不出 | 光线 / 距离 / 手抖；先拿稳 2 秒，让自动对焦完成 |
| 中文认成乱码或漏字 | 确认 `text-recognition-chinese:16.0.1` 已 Sync 成功；换张更清晰的图试 |
| 条码扫不到 | 条码太小或反光；相册模式下把图放大再扫；一维码要横着对准 |
| App 一启动就闪退 | 看 Logcat 搜 `LabelScanner`，多半是包名和 MainActivity 对不上 |
| 模拟器上实时黑屏 | 正常，模拟器没有后置摄像头；用真机测实时，相册模式可以在模拟器测 |
