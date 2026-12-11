package com.example.labelscanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.net.Uri
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import java.io.ByteArrayOutputStream
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
* v2：保留 v1 的相册识别 + 实时识别，新增三项
* 1) 拍照按钮：CameraX ImageCapture，拍完暂停实时识别，走同一套识别流程
* 2) 字段解析可配置：规则存在本地，设置页可改，解析时读配置不再读死代码
* 3) 对比文本：主界面输入一条，三个勾选（区分大小写 / 忽略空格和横杠 / 仅比对解析字段），
* 每次识别完先出 ✅/❌ 结论条
*
* 识别器只创建一次（onCreate 建，onDestroy close），不要每帧 new。
*/
class MainActivity: AppCompatActivity() {

private lateinit var previewView: PreviewView
private lateinit var tvResult: TextView
private lateinit var tvVerdict: TextView
private lateinit var tvVersion: TextView
private lateinit var btnGallery: Button
private lateinit var btnPhoto: Button
private lateinit var btnCamera: Button
private lateinit var btnSettings: Button
private lateinit var btnHistory: Button
private lateinit var btnDiagLog: Button
private lateinit var btnBaseline: Button
private lateinit var etCompare: EditText
private lateinit var cbCaseSensitive: CheckBox
private lateinit var cbIgnoreSpaceHyphen: CheckBox
private lateinit var cbOnlyParsed: CheckBox

// ---- ML Kit 识别器：建一次，全程复用 ----
private val textRecognizer =
TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
private val barcodeScanner = BarcodeScanning.getClient()

private var cameraProvider: ProcessCameraProvider? = null
private var imageCapture: ImageCapture? = null
private var isScanning = false
private var captureAfterStart = false // 相机还没开时点了拍照：开好后自动拍一张
private var lastAnalyzedMs = 0L
private lateinit var cameraExecutor: ExecutorService
private lateinit var logExecutor: ExecutorService

// ---- 日志去重：实时模式下结论和解析内容都没变就不重复记 ----
private var lastLoggedVerdict: Boolean? = null
private var lastLoggedParsed: String? = null

// ---- 实时防抖 v2.3：结果防抖——连续两次识别到相同解析内容才更新显示 ----
private var pendingLiveParsed: String? = null
// ---- 清晰度日志节流：状态变化一定记，其余最多每秒一行 ----
private var lastSharpLogMs = 0L
private var lastSharpPassed: Boolean? = null

// ---- 对比配置存在本地，重启 App 还在 ----
private val prefs by lazy { getSharedPreferences("label_scanner", MODE_PRIVATE)}
private val compareText: String get() = prefs.getString("compare_text", "")?: ""
private val caseSensitive: Boolean get() = prefs.getBoolean("compare_case", false)
private val ignoreSpaceHyphen: Boolean get() = prefs.getBoolean("compare_ignore", true)
private val onlyParsed: Boolean get() = prefs.getBoolean("compare_only_parsed", false)
private val rotate180: Boolean get() = prefs.getBoolean("rotate_180", false)
private val voiceEnabled: Boolean get() = prefs.getBoolean("voice_enabled", false)
private val sharpnessThreshold: Int get() = prefs.getInt("sharpness_threshold", 100)

// ---- 扫码枪自动清空：回车武装 + 800ms 间隔兜底 ----
private var scanArmed = false
private var lastCompareChangeMs = 0L
private var changeStart = 0
private var changeCount = 0
private var updatingCompare = false

// ---- 语音播报：预录音，包含读“正确”，不包含读“不正确” ----
private var soundPool: SoundPool? = null
private var soundCorrect = 0
private var soundIncorrect = 0
private var soundsLoaded = 0
private var lastSpokenVerdict: Boolean? = null
private var lastAnnouncedTarget: String? = null

// ---- 可拖动分隔线：调预览区和下面区域的大小，位置存本地 ----
private lateinit var dragHandle: View
private val previewMinDp = 200
private val belowMinDp = 150
private val dragHandleDp = 16
private var dragStartY = 0f
private var dragStartHeightPx = 0

// ---- 对比文本框的监听：保存 + 扫码枪自动清空 ----
private val compareWatcher = object : TextWatcher {
override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
changeStart = start
changeCount = count
DiagLog.log(this@MainActivity, "WATCHER", "onTextChanged start=$start before=$before count=$count text=[${s.toString()}]")
}
override fun afterTextChanged(s: Editable?) {
if (updatingCompare) return
val raw = s.toString()
val now = System.currentTimeMillis()
val gap = now - lastCompareChangeMs
// 枪带回车后缀时，进来的会是换行符：
// 条码+换行符一次进文本时，先取出这次新进来的部分再判断是不是新的一枪
if (raw.contains("\n") || raw.contains("\r")) {
val end = minOf(changeStart + changeCount, raw.length)
val newPart = if (changeStart < raw.length) raw.substring(changeStart, end).replace("\n", "").replace("\r", "") else ""
if (newPart.isNotEmpty() && (scanArmed || gap > 800)) {
DiagLog.log(this@MainActivity, "WATCHER", "换行分支-新一枪 newPart=[$newPart] raw=[$raw] gap=$gap armed=$scanArmed start=$changeStart count=$changeCount")
// 新的一枪：只保留这次新进来的条码，旧文本清掉；新物品，语音去重清零
lastSpokenVerdict = null
setCompareTextProgrammatic(newPart)
scanArmed = true
} else {
// 换行符单独进来（只有回车后缀）：去掉它并武装
val cleaned = raw.replace("\n", "").replace("\r", "")
DiagLog.log(this@MainActivity, "WATCHER", "换行分支-仅回车 cleaned=[$cleaned] raw=[$raw] gap=$gap armed=$scanArmed")
scanArmed = true
setCompareTextProgrammatic(cleaned)
}
etCompare.post { etCompare.requestFocus() }
lastCompareChangeMs = now
return
}
// 纯删除（退格）：是手动改字，不是新一枪，解除武装
if (changeCount == 0) {
DiagLog.log(this@MainActivity, "WATCHER", "纯删除 raw=[$raw] gap=$gap armed=$scanArmed")
scanArmed = false
lastCompareChangeMs = now
prefs.edit().putString("compare_text", raw).apply()
return
}
// 新的一枪：已武装，或停了 800ms 以上（同一条码的字符是几毫秒内连续进来的，两次扫描之间一定超过 800ms；不再看 changeCount，枪逐字送数据时每个变化只有 1 个字符）
val isNewScan = raw.isNotEmpty() &&
(scanArmed || gap > 800)
if (isNewScan) {
val end = minOf(changeStart + changeCount, raw.length)
val newPart = if (changeStart < raw.length) raw.substring(changeStart, end) else raw
DiagLog.log(this@MainActivity, "WATCHER", "新一枪 newPart=[$newPart] raw=[$raw] gap=$gap armed=$scanArmed start=$changeStart count=$changeCount")
// 新一枪替换了对比文本，也是新物品，语音去重清零
lastSpokenVerdict = null
scanArmed = false
setCompareTextProgrammatic(newPart)
lastCompareChangeMs = now
return
}
DiagLog.log(this@MainActivity, "WATCHER", "普通保存 raw=[$raw] gap=$gap armed=$scanArmed isNewScan=$isNewScan")
lastCompareChangeMs = now
prefs.edit().putString("compare_text", raw).apply()
}
}

// 代码里改对比文本用这个：直接在原 Editable 里原地改，不调 setText、不换 Editable 对象，
// 扫码枪正在输入时不断开它的输入连接；replace 会再次触发 TextWatcher，靠 updatingCompare 挡住重入调用。
private fun setCompareTextProgrammatic(text: String) {
val editable = etCompare.text
val beforeLen = editable.length
val beforeStart = etCompare.selectionStart
val beforeEnd = etCompare.selectionEnd
if (editable.toString() == text) {
etCompare.setSelection(text.length)
prefs.edit().putString("compare_text", text).apply()
DiagLog.log(this, "SET", "目标=[$text] 内容相同仅移光标 改前长度=$beforeLen 光标=[$beforeStart,$beforeEnd]->[${etCompare.selectionStart},${etCompare.selectionEnd}]")
return
}
updatingCompare = true
editable.replace(0, editable.length, text)
etCompare.setSelection(text.length)
updatingCompare = false
prefs.edit().putString("compare_text", text).apply()
DiagLog.log(this, "SET", "目标=[$text] 改前长度=$beforeLen 改后长度=${editable.length} 光标=[$beforeStart,$beforeEnd]->[${etCompare.selectionStart},${etCompare.selectionEnd}]")
}

// ---- 1. 相册选图 ----
private val pickImageLauncher =
registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
uri?: return@registerForActivityResult
val bitmap = uriToBitmap(uri)?: run {
Toast.makeText(this, "图片读取失败", Toast.LENGTH_SHORT).show()
return@registerForActivityResult
}
tvResult.text = "识别中……"
recognizeBitmap(bitmap, "打开图片")
}

// ---- 2. 相机权限：拍照和实时共用同一个权限请求 ----
private var pendingActionAfterPermission: String? = null // "photo" 或 "live"
private val requestCameraPermissionLauncher =
registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
if (!granted) {
Toast.makeText(this, "没有相机权限，无法拍照或实时识别", Toast.LENGTH_SHORT).show()
return@registerForActivityResult
}
when (pendingActionAfterPermission) {
"photo" -> startCamera(takePhotoAfterStart = true)
else -> startCamera()
}
pendingActionAfterPermission = null
}

override fun onCreate(savedInstanceState: Bundle?) {
super.onCreate(savedInstanceState)
setContentView(R.layout.activity_main)

previewView = findViewById(R.id.previewView)
tvResult = findViewById(R.id.tvResult)
tvVerdict = findViewById(R.id.tvVerdict)
tvVersion = findViewById(R.id.tvVersion)
// 底部显示版本号，方便区分装的是哪个版本
val versionName = try {
if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0)).versionName
} else {
@Suppress("DEPRECATION")
packageManager.getPackageInfo(packageName, 0).versionName
}
} catch (e: Exception) { null } ?: "?"
tvVersion.text = "版本 v$versionName"
btnGallery = findViewById(R.id.btnGallery)
btnPhoto = findViewById(R.id.btnPhoto)
btnCamera = findViewById(R.id.btnCamera)
btnSettings = findViewById(R.id.btnSettings)
btnHistory = findViewById(R.id.btnHistory)
btnDiagLog = findViewById(R.id.btnDiagLog)
btnBaseline = findViewById(R.id.btnBaseline)
etCompare = findViewById(R.id.etCompare)
cbCaseSensitive = findViewById(R.id.cbCaseSensitive)
cbIgnoreSpaceHyphen = findViewById(R.id.cbIgnoreSpaceHyphen)
cbOnlyParsed = findViewById(R.id.cbOnlyParsed)
cameraExecutor = Executors.newSingleThreadExecutor()
logExecutor = Executors.newSingleThreadExecutor()

// 启动时按保留天数清一次过期日志，后台做，不卡界面
logExecutor.execute { LogStore.cleanup(this) }
applyPreviewRotation()
dragHandle = findViewById(R.id.dragHandle)
setupDragHandle()
// 等第一次布局完再按保存的高度调预览，之前先用 XML 里的占位高度
previewView.post { applySavedPreviewHeight() }

// ---- 对比区：恢复上次保存的值，改动即保存 ----
etCompare.setText(compareText)
cbCaseSensitive.isChecked = caseSensitive
cbIgnoreSpaceHyphen.isChecked = ignoreSpaceHyphen
cbOnlyParsed.isChecked = onlyParsed
etCompare.addTextChangedListener(compareWatcher)
// 扫码枪后缀键拦截：回车和 Tab 都吃掉（按下抬起都返回 true），不让它们按默认行为挪焦点；
// 回车或 Tab 都当作扫完一枪记武装，武装后立刻把焦点拉回对比文本框
etCompare.setOnKeyListener { _, keyCode, event ->
if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_TAB) {
if (event.action == KeyEvent.ACTION_DOWN) {
scanArmed = true
DiagLog.log(this, "KEY", "OnKeyListener 回车/Tab按下 keyCode=$keyCode scanArmed=true")
etCompare.post { etCompare.requestFocus() }
}
true
} else false
}
cbCaseSensitive.setOnCheckedChangeListener { _, v ->
prefs.edit().putBoolean("compare_case", v).apply()
}
cbIgnoreSpaceHyphen.setOnCheckedChangeListener { _, v ->
prefs.edit().putBoolean("compare_ignore", v).apply()
}
cbOnlyParsed.setOnCheckedChangeListener { _, v ->
prefs.edit().putBoolean("compare_only_parsed", v).apply()
}
findViewById<Button>(R.id.btnClearCompare).setOnClickListener {
etCompare.text.clear()
tvVerdict.visibility = View.GONE
}

btnGallery.setOnClickListener { pickImageLauncher.launch("image/*")}
btnPhoto.setOnClickListener { onPhotoClicked()}
btnCamera.setOnClickListener {
if (isScanning) stopCamera()
else requestCameraOrRun("live")
}
btnSettings.setOnClickListener {
startActivity(Intent(this, SettingsActivity::class.java))
}
btnHistory.setOnClickListener {
startActivity(Intent(this, HistoryActivity::class.java))
}
btnDiagLog.setOnClickListener {
startActivity(Intent(this, DiagLogActivity::class.java))
}
btnBaseline.setOnClickListener {
startActivity(Intent(this, BaselineActivity::class.java))
}

// 语音播报：预录音，加载是异步的，两个都加载完才能播
soundPool = SoundPool.Builder()
.setMaxStreams(1)
.setAudioAttributes(
AudioAttributes.Builder()
.setUsage(AudioAttributes.USAGE_MEDIA)
.setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
.build()
)
.build()
soundPool?.setOnLoadCompleteListener { _, _, status ->
if (status == 0) soundsLoaded++
}
soundCorrect = soundPool?.load(this, R.raw.voice_correct, 1) ?: 0
soundIncorrect = soundPool?.load(this, R.raw.voice_incorrect, 1) ?: 0
}

// ---- v2.1：字符按键拦截改 post 排队插入——枪的大写字母（Shift+T 这类）走按键事件，比数字的 commitText 先处理会抢跑到最前面；拦下来改 post 排到队尾，等前面的数字先进去了再插，顺序就对了。回车/Tab 放行（走 OnKeyListener 武装），Shift 这类 unicodeChar==0 的键也放行 ----
override fun dispatchKeyEvent(event: KeyEvent): Boolean {
val actionName = when (event.action) {
KeyEvent.ACTION_DOWN -> "DOWN"
KeyEvent.ACTION_UP -> "UP"
else -> "ACT${event.action}"
}
val shiftDown = (event.metaState and KeyEvent.META_SHIFT_ON) != 0 ||
(event.metaState and KeyEvent.META_SHIFT_LEFT_ON) != 0 ||
(event.metaState and KeyEvent.META_SHIFT_RIGHT_ON) != 0
val beforeStart = if (::etCompare.isInitialized) etCompare.selectionStart else -1
val beforeEnd = if (::etCompare.isInitialized) etCompare.selectionEnd else -1
if (event.action == KeyEvent.ACTION_DOWN && event.unicodeChar != 0 && event.keyCode != KeyEvent.KEYCODE_ENTER && event.keyCode != KeyEvent.KEYCODE_TAB) {
val ch = event.unicodeChar.toChar()
DiagLog.log(this, "KEYPOST", "拦截字符=[$ch] keyCode=${event.keyCode} unicodeChar=${event.unicodeChar} eventTime=${event.eventTime} 已拦截改 post 插入")
if (::etCompare.isInitialized) {
etCompare.post {
etCompare.text.append(ch)
etCompare.setSelection(etCompare.text.length)
}
}
DiagLog.log(this, "KEY", "action=$actionName keyCode=${event.keyCode} unicodeChar=${event.unicodeChar} shift=$shiftDown meta=${event.metaState} eventTime=${event.eventTime} selBefore=[$beforeStart,$beforeEnd] selAfter=[$beforeStart,$beforeEnd] handled=true")
return true
}
val handled = super.dispatchKeyEvent(event)
val afterStart = if (::etCompare.isInitialized) etCompare.selectionStart else -1
val afterEnd = if (::etCompare.isInitialized) etCompare.selectionEnd else -1
DiagLog.log(this, "KEY", "action=$actionName keyCode=${event.keyCode} unicodeChar=${event.unicodeChar} shift=$shiftDown meta=${event.metaState} eventTime=${event.eventTime} selBefore=[$beforeStart,$beforeEnd] selAfter=[$afterStart,$afterEnd] handled=$handled")
return handled
}

override fun onResume() {
super.onResume()
// 从设置页回来要立即生效
applyPreviewRotation()
}

private fun requestCameraOrRun(action: String) {
if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
== PackageManager.PERMISSION_GRANTED
) {
if (action == "photo") startCamera(takePhotoAfterStart = true) else startCamera()
} else {
pendingActionAfterPermission = action
requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
}
}

// ================= 拍照模式：ImageCapture =================

private fun onPhotoClicked() {
if (imageCapture == null) {
// 相机还没开：先开相机，开好后自动拍一张
Toast.makeText(this, "正在启动相机……", Toast.LENGTH_SHORT).show()
requestCameraOrRun("photo")
} else {
takePhoto()
}
}

private fun takePhoto() {
val capture = imageCapture?: return
val file = File(cacheDir, "photo_${System.currentTimeMillis()}.jpg")
val output = ImageCapture.OutputFileOptions.Builder(file).build()
tvResult.text = "拍照中……"
capture.takePicture(output, cameraExecutor,
object: ImageCapture.OnImageSavedCallback {
override fun onImageSaved(output: ImageCapture.OutputFileResults) {
// 拍完暂停实时识别，只出拍照这一张的结果
runOnUiThread { stopCamera(); etCompare.requestFocus() }
var bitmap = BitmapFactory.decodeFile(file.absolutePath)
?: run {
runOnUiThread {
Toast.makeText(this@MainActivity, "照片读取失败", Toast.LENGTH_SHORT).show()
}
return
}
// 平板倒装且开了 180°：把照片转正再识别，日志里存的也是正的图
if (rotate180) {
val matrix = Matrix()
matrix.postRotate(180f)
bitmap = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}
runOnUiThread { tvResult.text = "识别中……"}
recognizeBitmap(bitmap, "拍照")
}

override fun onError(exception: ImageCaptureException) {
runOnUiThread {
Toast.makeText(this@MainActivity, "拍照失败：${exception.message}", Toast.LENGTH_SHORT).show()
}
Log.e("LabelScanner", "拍照失败", exception)
}
})
}

// ================= 识别：相册和拍照共用同一套 =================

private fun recognizeBitmap(bitmap: Bitmap, source: String) {
val image = InputImage.fromBitmap(bitmap, 0) // 0 = 图片本身就是正的，不旋转
textRecognizer.process(image)
.addOnSuccessListener { visionText ->
val rules = ConfigStore.load(this)
val parsedMap = ConfigStore.parseMap(visionText.text, rules)
val parsed = parsedMap.entries.joinToString("\n") { "${it.key}: ${it.value}" }
barcodeScanner.process(image)
.addOnSuccessListener { barcodes ->
val codes = barcodes.mapNotNull { it.rawValue}
val sb = StringBuilder()
sb.append("\n").append(parsed).append("\n\n")
sb.append("\n")
sb.append(if (codes.isEmpty()) "未扫到条码" else codes.joinToString("\n"))
sb.append("\n\n\n").append(visionText.text)
showResult(visionText.text, parsed, sb.toString(), true)
maybeLog(source, bitmap, visionText.text, parsedMap, codes)
}
.addOnFailureListener { e ->
showResult(
visionText.text, parsed,
"\n$parsed\n\n\n${visionText.text}",
true
)
maybeLog(source, bitmap, visionText.text, parsedMap, emptyList())
Log.e("LabelScanner", "扫码失败", e)
}
}
.addOnFailureListener { e ->
tvVerdict.visibility = View.GONE
tvResult.text = "文字识别失败：${e.message}"
Log.e("LabelScanner", "OCR 失败", e)
}
}

/** 算对比结论：有对比文本返回 true/false，没填返回 null。 */
private fun verdictFor(fullText: String, parsed: String): Boolean? {
val target = compareText.trim()
if (target.isEmpty()) return null
val haystack = if (onlyParsed) parsed else fullText
return containsCompare(haystack, target)
}

/** 显示结果 + 对比结论。对比文本为空时不显示结论条。 */
private fun showResult(fullText: String, parsed: String, displayText: String, forceSpeak: Boolean = false) {
val target = compareText.trim()
val matched = verdictFor(fullText, parsed)
if (matched == null) {
tvVerdict.visibility = View.GONE
lastSpokenVerdict = null
} else {
tvVerdict.visibility = View.VISIBLE
tvVerdict.text = if (matched) "✅ 包含 $target" else "❌ 不包含 $target"
tvVerdict.setBackgroundColor(
if (matched) 0xFFC8E6C9.toInt() else 0xFFFFCDD2.toInt()
)
speakVerdict(matched, forceSpeak)
}
tvResult.text = displayText
}

/**
 * 记一条日志：只有对比文本非空（即有结论）才记。
 * 实时模式额外去重：结论和解析内容都没变就不记。
 * 写文件在后台线程做，不卡界面。
 */
private fun maybeLog(
source: String, bitmap: Bitmap?, fullText: String,
parsedMap: Map<String, String>, barcodes: List<String>
) {
if (!LogStore.isEnabled(this)) return
val parsed = parsedMap.entries.joinToString("\n") { "${it.key}: ${it.value}" }
val verdict = verdictFor(fullText, parsed) ?: return
if (source == "实时") {
if (verdict == lastLoggedVerdict && parsed == lastLoggedParsed) return
lastLoggedVerdict = verdict
lastLoggedParsed = parsed
}
logNow(source, bitmap, fullText, parsedMap, barcodes, verdict)
}

private fun logNow(
source: String, bitmap: Bitmap?, fullText: String,
parsedMap: Map<String, String>, barcodes: List<String>, verdict: Boolean
) {
val target = compareText.trim()
val verdictText = if (verdict) "包含" else "不包含"
val ctx = this
logExecutor.execute {
LogStore.append(ctx, source, parsedMap, barcodes, target, verdictText, fullText, bitmap)
}
}

private fun containsCompare(haystack: String, target: String): Boolean {
var h = haystack
var t = target
if (ignoreSpaceHyphen) {
h = h.replace(" ", "").replace("-", "")
t = t.replace(" ", "").replace("-", "")
}
if (!caseSensitive) {
h = h.uppercase()
t = t.uppercase()
}
return h.contains(t)
}

private fun uriToBitmap(uri: Uri): Bitmap? {
// 大图先缩到最长边 2048，避免 OOM，也够 OCR 用
val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes()}?: return null
val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true}
BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
var sample = 1
val maxSide = maxOf(opts.outWidth, opts.outHeight)
while (maxSide / sample > 2048) sample *= 2
return BitmapFactory.decodeByteArray(
bytes, 0, bytes.size,
BitmapFactory.Options().apply { inSampleSize = sample}
)
}

/**
 * 相机帧（YUV_420_888）转 Bitmap，给实时日志存图用。
 * 注意：各平面的 rowStride 可能大于宽度，UV 也可能有像素间隔，
 * 所以按行拷、按 stride 取，不能直接把整个 buffer 拼起来。
 */
private fun imageProxyToBitmap(proxy: ImageProxy): Bitmap? {
val image = proxy.image ?: return null
val width = image.width
val height = image.height
val yPlane = image.planes[0]
val uPlane = image.planes[1]
val vPlane = image.planes[2]
val yBuffer = yPlane.buffer
val uBuffer = uPlane.buffer
val vBuffer = vPlane.buffer
val nv21 = ByteArray(width * height * 3 / 2)
// Y 平面：逐行拷，跳过每行末尾的 padding
var pos = 0
for (row in 0 until height) {
yBuffer.position(row * yPlane.rowStride)
yBuffer.get(nv21, pos, width)
pos += width
}
// UV 平面：NV21 要求 V、U 交错，按各自 stride 逐点取
val uvHeight = height / 2
for (row in 0 until uvHeight) {
for (col in 0 until width / 2) {
val vIndex = row * vPlane.rowStride + col * vPlane.pixelStride
val uIndex = row * uPlane.rowStride + col * uPlane.pixelStride
nv21[pos++] = vBuffer.get(vIndex)
nv21[pos++] = uBuffer.get(uIndex)
}
}
val yuvImage = YuvImage(nv21, ImageFormat.NV21, width, height, null)
val out = ByteArrayOutputStream()
if (!yuvImage.compressToJpeg(Rect(0, 0, width, height), 85, out)) return null
val bytes = out.toByteArray()
var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
// 相机帧可能是横着的，按 rotationDegrees 转正再存
val rotation = proxy.imageInfo.rotationDegrees
if (rotation != 0) {
val matrix = Matrix()
matrix.postRotate(rotation.toFloat())
bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
}
return bmp
}

/**
 * v2.3 实时防抖：算一帧的清晰度（拉普拉斯方差，值越大越清晰）。
 * 取 YUV 帧的 Y 平面（灰度），先下采样到宽约 320 再算，只要几毫秒；
 * 算不出来返回 null，调用处按“通过”处理，不挡识别。
 * 注意：用绝对位置读 buffer，不动 position；Y 平面行尾可能有 padding，按 rowStride 取。
 */
private fun computeSharpness(proxy: ImageProxy): Double? {
val image = proxy.image ?: return null
if (image.format != ImageFormat.YUV_420_888) return null
val yPlane = image.planes.getOrNull(0) ?: return null
val width = image.width
val height = image.height
if (width < 3 || height < 3) return null
val rowStride = yPlane.rowStride
val buffer = yPlane.buffer
// 下采样到宽约 320：步长越大算得越快，320 宽足够判断糊不糊
val step = maxOf(1, width / 320)
val cols = width / step
val rows = height / step
if (cols < 3 || rows < 3) return null
// 拉普拉斯：lap = 4*中 - 上 - 下 - 左 - 右（在下采样网格上取邻点）
var sum = 0.0
var sumSq = 0.0
var count = 0
for (r in 1 until rows - 1) {
for (c in 1 until cols - 1) {
val center = (buffer.get(r * step * rowStride + c * step).toInt() and 0xFF).toDouble()
val up = (buffer.get((r - 1) * step * rowStride + c * step).toInt() and 0xFF).toDouble()
val down = (buffer.get((r + 1) * step * rowStride + c * step).toInt() and 0xFF).toDouble()
val left = (buffer.get(r * step * rowStride + (c - 1) * step).toInt() and 0xFF).toDouble()
val right = (buffer.get(r * step * rowStride + (c + 1) * step).toInt() and 0xFF).toDouble()
val lap = 4 * center - up - down - left - right
sum += lap
sumSq += lap * lap
count++
}
}
if (count == 0) return null
val mean = sum / count
val variance = sumSq / count - mean * mean
return if (variance.isFinite()) variance else null
}

/** v2.3：每帧的清晰度记诊断日志（tag SHARP），节流——状态变化一定记，其余最多每秒一行，避免把日志写爆。DiagLog 只在主线程调，这里从分析线程 post 过去。 */
private fun logSharpThrottled(sharpness: Double?, threshold: Int, passed: Boolean) {
val now = System.currentTimeMillis()
val stateChanged = lastSharpPassed != null && lastSharpPassed != passed
if (!stateChanged && now - lastSharpLogMs < 1000) return
lastSharpLogMs = now
lastSharpPassed = passed
val valueText = sharpness?.toInt()?.toString() ?: "?"
val result = if (passed) "通过" else "跳过"
runOnUiThread {
DiagLog.log(this, "SHARP", "清晰度=$valueText 阈值=$threshold $result")
}
}

// ================= 实时相机模式：CameraX + ML Kit =================

private fun startCamera(takePhotoAfterStart: Boolean = false) {
captureAfterStart = takePhotoAfterStart
// v2.3：新一轮实时识别，结果防抖和清晰度日志状态都清零，别拿上一轮的旧内容确认
pendingLiveParsed = null
lastSharpPassed = null
lastSharpLogMs = 0L
val future = ProcessCameraProvider.getInstance(this)
future.addListener({
cameraProvider = future.get()
val preview = Preview.Builder().build().also {
it.setSurfaceProvider(previewView.surfaceProvider)
}
imageCapture = ImageCapture.Builder()
.setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
.build()
// KEEP_ONLY_LATEST：只分析最新一帧，旧帧直接丢，不积压
val analysis = ImageAnalysis.Builder()
.setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
.build()
.also { it.setAnalyzer(cameraExecutor, LabelAnalyzer())}

try {
cameraProvider?.unbindAll()
cameraProvider?.bindToLifecycle(
this, CameraSelector.DEFAULT_BACK_CAMERA,
preview, imageCapture, analysis
)
isScanning = true
btnCamera.text = "停止识别"
etCompare.requestFocus()
tvResult.text = "相机已启动，把标签对准画面……"
if (captureAfterStart) {
captureAfterStart = false
// 等预览稳定一下再拍，避免第一帧还是黑的
previewView.postDelayed({ takePhoto()}, 500)
}
} catch (e: Exception) {
Toast.makeText(this, "相机启动失败：${e.message}", Toast.LENGTH_SHORT).show()
Log.e("LabelScanner", "bind 失败", e)
}
}, ContextCompat.getMainExecutor(this))
}

private fun stopCamera() {
cameraProvider?.unbindAll()
imageCapture = null
isScanning = false
btnCamera.text = "开始实时识别"
// v2.3：停了就清结果防抖，下一轮重新攒两次确认
pendingLiveParsed = null
}

/** 每帧都会调 analyze()，必须：节流 + 处理完一定 close(imageProxy)，否则相机卡死。 */
private inner class LabelAnalyzer: ImageAnalysis.Analyzer {
override fun analyze(imageProxy: ImageProxy) {
if (!isScanning) { imageProxy.close(); return}
// v2.3 挑帧：每帧先算清晰度，糊的直接跳过，不跑 OCR、不更新结果、不清空上一次的好结果；
// 算不出来（拿不到 Y 平面）按通过处理，不挡识别。跳过不更新 lastAnalyzedMs，下一帧继续评估。
val sharpness = try { computeSharpness(imageProxy) } catch (e: Exception) { null }
val threshold = sharpnessThreshold
val sharpPassed = sharpness == null || sharpness >= threshold
logSharpThrottled(sharpness, threshold, sharpPassed)
if (!sharpPassed) { imageProxy.close(); return}
// 700ms 节流：识别一张约 200~400ms，太密会排队、发热、还看不清结果
val now = System.currentTimeMillis()
if (now - lastAnalyzedMs < 700) { imageProxy.close(); return}
lastAnalyzedMs = now

val mediaImage = imageProxy.image?: run { imageProxy.close(); return}
val image = InputImage.fromMediaImage(
mediaImage, imageProxy.imageInfo.rotationDegrees
)
textRecognizer.process(image)
.addOnSuccessListener { visionText ->
if (visionText.text.isNotBlank()) {
val rules = ConfigStore.load(this@MainActivity)
val parsedMap = ConfigStore.parseMap(visionText.text, rules)
val parsed = parsedMap.entries.joinToString("\n") { "${it.key}: ${it.value}" }
// v2.3 结果防抖：连续两次识别到相同解析内容，才更新显示和结论；
// 单次不一样的结果先攒着不覆盖（多等一帧确认，换结果不乱跳）；糊帧被跳过，不会打断攒着的那次。
if (parsed != pendingLiveParsed) {
pendingLiveParsed = parsed
return@addOnSuccessListener
}
runOnUiThread {
showResult(
visionText.text, parsed,
"\n$parsed\n\n\n${visionText.text}"
)
}
// 实时日志：有结论且内容变化才记，顺手把当前帧存下来。
// 注意：转 Bitmap 必须在 imageProxy.close() 之前做，所以在这里同步转。
val verdict = verdictFor(visionText.text, parsed)
if (verdict != null && LogStore.isEnabled(this@MainActivity)) {
if (verdict != lastLoggedVerdict || parsed != lastLoggedParsed) {
val bmp = try { imageProxyToBitmap(imageProxy) } catch (e: Exception) { null }
lastLoggedVerdict = verdict
lastLoggedParsed = parsed
logNow("实时", bmp, visionText.text, parsedMap, emptyList(), verdict)
}
}
}
}
.addOnFailureListener { e -> Log.e("LabelScanner", "实时 OCR 失败", e)}
// 无论成功失败都要 close，否则下一帧进不来
.addOnCompleteListener { imageProxy.close()}
}
}

private fun applyPreviewRotation() {
previewView.rotation = if (rotate180) 180f else 0f
}

// ================= 可拖动分隔线：调预览区和下面区域的大小 =================

private fun setupDragHandle() {
dragHandle.setOnTouchListener { _, event ->
when (event.action) {
MotionEvent.ACTION_DOWN -> {
dragStartY = event.rawY
dragStartHeightPx = previewView.height
true
}
MotionEvent.ACTION_MOVE -> {
setPreviewHeightPx((dragStartHeightPx + (event.rawY - dragStartY)).toInt())
true
}
MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
savePreviewHeightPx(previewView.height)
true
}
else -> false
}
}
}

private fun dpToPx(dp: Int): Int {
return (dp * resources.displayMetrics.density).toInt()
}

private fun applySavedPreviewHeight() {
val savedDp = prefs.getInt("preview_height_dp", -1)
val heightDp = if (savedDp > 0) savedDp else defaultPreviewHeightDp()
setPreviewHeightPx(dpToPx(heightDp))
}

// 首次默认值：屏幕高度的约 45%
private fun defaultPreviewHeightDp(): Int {
val screenHeightDp = resources.displayMetrics.heightPixels / resources.displayMetrics.density
return (screenHeightDp * 0.45f).toInt()
}

// 预览高度范围：最少 200dp；最大不超过屏幕减掉下面区域最少 150dp、拖动条和根布局上下边距
private fun previewHeightRangePx(): IntRange {
val parent = previewView.parent as? View
val availablePx = if (parent != null && parent.height > 0) parent.height
else resources.displayMetrics.heightPixels
val maxPx = availablePx - dpToPx(belowMinDp + dragHandleDp + 24)
val minPx = dpToPx(previewMinDp)
return minPx..maxOf(maxPx, minPx)
}

private fun setPreviewHeightPx(heightPx: Int) {
val clamped = heightPx.coerceIn(previewHeightRangePx())
val lp = previewView.layoutParams
lp.height = clamped
if (lp is LinearLayout.LayoutParams) lp.weight = 0f
previewView.layoutParams = lp
}

private fun savePreviewHeightPx(heightPx: Int) {
val dp = (heightPx / resources.displayMetrics.density).toInt()
prefs.edit().putInt("preview_height_dp", dp).apply()
}

private fun speakVerdict(matched: Boolean, force: Boolean = false) {
if (!voiceEnabled || soundsLoaded < 2) return
val target = compareText.trim()
// 按“对比文本 + 结论”去重：结论变了或换了新条码都播；拍照/相册强制播；实时模式同一件东西不刷屏
if (!force && lastSpokenVerdict == matched && lastAnnouncedTarget == target) return
lastSpokenVerdict = matched
lastAnnouncedTarget = target
val soundId = if (matched) soundCorrect else soundIncorrect
if (soundId != 0) soundPool?.play(soundId, 1f, 1f, 1, 0, 1f)
}

override fun onDestroy() {
super.onDestroy()
textRecognizer.close()
barcodeScanner.close()
cameraExecutor.shutdown()
logExecutor.shutdown()
soundPool?.release()
}
}
