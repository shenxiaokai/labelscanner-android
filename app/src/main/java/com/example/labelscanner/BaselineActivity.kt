package com.example.labelscanner

import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * v2.2 基准比对模式（单独界面）：条码对条码，不用 OCR。
 * 先扫一个条码当基准，后面扫的都跟基准比，不一样红条+语音“不正确”提醒。
 * 基准不走主界面对比文本那套自动清除（没有 800ms 间隔判断、没有回车武装），
 * 新扫进来的码不会把基准清掉；要换基准只能点“重设”。
 * 枪输入的 T 抢跑问题和主界面一样处理：dispatchKeyEvent 拦截字符按键，改 post 排队追加。
 */
class BaselineActivity : AppCompatActivity() {

    private lateinit var tvBaseline: TextView
    private lateinit var etScan: EditText
    private lateinit var tvStats: TextView
    private lateinit var tvListHeader: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var lvScans: ListView
    private lateinit var tvVerdict: TextView

    private val prefs by lazy { getSharedPreferences("label_scanner", MODE_PRIVATE) }
    private var baselineText: String = ""
    private val scanRecords = mutableListOf<ScanRecord>()
    private lateinit var adapter: ScanAdapter
    private var listExpanded = true

    private lateinit var logExecutor: ExecutorService
    private val idleHandler = Handler(Looper.getMainLooper())
    private var lastChangeMs = 0L
    private var updatingScan = false

    // 语音：复用主界面同一套预录音和同一个开关（voice_enabled，默认关）
    private var soundPool: SoundPool? = null
    private var soundCorrect = 0
    private var soundIncorrect = 0
    private var soundsLoaded = 0

    private data class ScanRecord(val barcode: String, val matched: Boolean)

    private val idleRunnable = Runnable {
        val text = etScan.text.toString().replace("\n", "").replace("\r", "").trim()
        if (text.isNotEmpty() && System.currentTimeMillis() - lastChangeMs >= 800) {
            completeScan()
        }
    }

    private val scanWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
            if (updatingScan) return
            val raw = s.toString()
            // 枪的回车以后缀换行符进来：去掉换行，立即按一次完整扫描处理
            if (raw.contains("\n") || raw.contains("\r")) {
                idleHandler.removeCallbacks(idleRunnable)
                val cleaned = raw.replace("\n", "").replace("\r", "")
                updatingScan = true
                s?.replace(0, s.length, cleaned)
                updatingScan = false
                lastChangeMs = System.currentTimeMillis()
                completeScan()
                return
            }
            if (raw.isEmpty()) return
            lastChangeMs = System.currentTimeMillis()
            idleHandler.removeCallbacks(idleRunnable)
            idleHandler.postDelayed(idleRunnable, 800)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_baseline)

        tvBaseline = findViewById(R.id.tvBaseline)
        etScan = findViewById(R.id.etScan)
        tvStats = findViewById(R.id.tvScanStats)
        tvListHeader = findViewById(R.id.tvListHeader)
        tvEmpty = findViewById(R.id.tvScanEmpty)
        lvScans = findViewById(R.id.lvScans)
        tvVerdict = findViewById(R.id.tvBaselineVerdict)
        logExecutor = Executors.newSingleThreadExecutor()

        baselineText = prefs.getString("baseline_text", "") ?: ""
        adapter = ScanAdapter()
        lvScans.adapter = adapter
        updateBaselineRow()
        updateStats()
        updateListVisibility()

        etScan.addTextChangedListener(scanWatcher)
        // 回车 = 一次扫描完成；Tab 吃掉不让它挪焦点
        etScan.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN) {
                idleHandler.removeCallbacks(idleRunnable)
                completeScan()
                true
            } else if (keyCode == KeyEvent.KEYCODE_TAB) {
                true
            } else false
        }

        findViewById<Button>(R.id.btnResetBaseline).setOnClickListener { resetBaseline() }
        findViewById<Button>(R.id.btnBack).setOnClickListener { finish() }
        tvListHeader.setOnClickListener {
            listExpanded = !listExpanded
            updateListVisibility()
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

        etScan.post { etScan.requestFocus() }
    }

    override fun onResume() {
        super.onResume()
        etScan.post { etScan.requestFocus() }
    }

    // ---- v2.1 同款修法：字符按键拦截改 post 排队插入——枪的大写字母（Shift+T 这类）走按键事件，
    // 比数字的 commitText 先处理会抢跑到最前面；拦下来改 post 排到队尾，等前面的数字先进去了再插。
    // 回车/Tab 放行（走 OnKeyListener），Shift 这类 unicodeChar==0 的键也放行 ----
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val actionName = when (event.action) {
            KeyEvent.ACTION_DOWN -> "DOWN"
            KeyEvent.ACTION_UP -> "UP"
            else -> "ACT${event.action}"
        }
        val shiftDown = (event.metaState and KeyEvent.META_SHIFT_ON) != 0 ||
            (event.metaState and KeyEvent.META_SHIFT_LEFT_ON) != 0 ||
            (event.metaState and KeyEvent.META_SHIFT_RIGHT_ON) != 0
        val beforeStart = if (::etScan.isInitialized) etScan.selectionStart else -1
        val beforeEnd = if (::etScan.isInitialized) etScan.selectionEnd else -1
        if (event.action == KeyEvent.ACTION_DOWN && event.unicodeChar != 0 &&
            event.keyCode != KeyEvent.KEYCODE_ENTER && event.keyCode != KeyEvent.KEYCODE_TAB
        ) {
            val ch = event.unicodeChar.toChar()
            DiagLog.log(this, "KEYPOST", "基准界面 拦截字符=[$ch] keyCode=${event.keyCode} unicodeChar=${event.unicodeChar} eventTime=${event.eventTime} 已拦截改 post 插入")
            if (::etScan.isInitialized) {
                etScan.post {
                    etScan.text.append(ch)
                    etScan.setSelection(etScan.text.length)
                }
            }
            DiagLog.log(this, "KEY", "基准界面 action=$actionName keyCode=${event.keyCode} unicodeChar=${event.unicodeChar} shift=$shiftDown meta=${event.metaState} eventTime=${event.eventTime} selBefore=[$beforeStart,$beforeEnd] handled=true")
            return true
        }
        val handled = super.dispatchKeyEvent(event)
        val afterStart = if (::etScan.isInitialized) etScan.selectionStart else -1
        val afterEnd = if (::etScan.isInitialized) etScan.selectionEnd else -1
        DiagLog.log(this, "KEY", "基准界面 action=$actionName keyCode=${event.keyCode} unicodeChar=${event.unicodeChar} shift=$shiftDown meta=${event.metaState} eventTime=${event.eventTime} selBefore=[$beforeStart,$beforeEnd] selAfter=[$afterStart,$afterEnd] handled=$handled")
        return handled
    }

    /** 一次完整扫描：回车时调，或 800ms 内没有新字符进来时调。 */
    private fun completeScan() {
        val raw = etScan.text.toString().replace("\n", "").replace("\r", "").trim()
        if (raw.isEmpty()) return
        // 清输入框里的本次扫描内容（不是基准），准备接下一枪
        updatingScan = true
        etScan.text.clear()
        updatingScan = false
        idleHandler.removeCallbacks(idleRunnable)

        if (baselineText.isEmpty()) {
            // 第一次完整扫描：设为基准，存本地，退出再进也还在
            baselineText = raw
            prefs.edit().putString("baseline_text", raw).apply()
            updateBaselineRow()
            updateListVisibility()
            logBaselineMarker("基准已设定", raw)
            DiagLog.log(this, "BASELINE", "设定基准=[$raw]")
        } else {
            val matched = baselineMatch(raw, baselineText)
            scanRecords.add(0, ScanRecord(raw, matched))
            if (scanRecords.size > 200) scanRecords.removeAt(scanRecords.lastIndex)
            adapter.notifyDataSetChanged()
            updateStats()
            updateListVisibility()
            showVerdict(matched)
            speakVerdict(matched)
            logScanRecord(raw, matched)
            DiagLog.log(this, "BASELINE", "比对 扫到=[$raw] 基准=[$baselineText] 结果=${if (matched) "一致" else "不一致"}")
        }
        etScan.post { etScan.requestFocus() }
    }

    /** 比对规则复用主界面那两个设置：区分大小写（默认关）、忽略空格和横杠（默认开）。条码对条码用相等判断，不用包含。 */
    private fun baselineMatch(scanned: String, baseline: String): Boolean {
        val ignoreSpaceHyphen = prefs.getBoolean("compare_ignore", true)
        val caseSensitive = prefs.getBoolean("compare_case", false)
        var s = scanned
        var b = baseline
        if (ignoreSpaceHyphen) {
            s = s.replace(" ", "").replace("-", "")
            b = b.replace(" ", "").replace("-", "")
        }
        if (!caseSensitive) {
            s = s.uppercase()
            b = b.uppercase()
        }
        return s == b
    }

    private fun resetBaseline() {
        if (baselineText.isEmpty()) {
            Toast.makeText(this, "还没有设置基准", Toast.LENGTH_SHORT).show()
            etScan.post { etScan.requestFocus() }
            return
        }
        val old = baselineText
        baselineText = ""
        prefs.edit().remove("baseline_text").apply()
        scanRecords.clear()
        adapter.notifyDataSetChanged()
        tvVerdict.visibility = View.GONE
        updateBaselineRow()
        updateStats()
        updateListVisibility()
        logBaselineMarker("基准已更换", old)
        DiagLog.log(this, "BASELINE", "重设基准 旧基准=[$old]")
        etScan.text.clear()
        etScan.post { etScan.requestFocus() }
    }

    private fun updateBaselineRow() {
        if (baselineText.isEmpty()) {
            tvBaseline.text = "（未设定）"
            tvBaseline.setTextColor(0xFF999999.toInt())
        } else {
            tvBaseline.text = baselineText
            tvBaseline.setTextColor(0xFF222222.toInt())
        }
    }

    private fun updateStats() {
        val total = scanRecords.size
        val mismatch = scanRecords.count { !it.matched }
        tvStats.text = "已扫 $total 个 · $mismatch 个不一致"
        tvListHeader.text = "扫描记录（$total）" + if (listExpanded) " ▾" else " ▸"
    }

    private fun updateListVisibility() {
        if (!listExpanded) {
            lvScans.visibility = View.GONE
            tvEmpty.visibility = View.GONE
            return
        }
        if (scanRecords.isEmpty()) {
            lvScans.visibility = View.GONE
            tvEmpty.visibility = View.VISIBLE
            tvEmpty.text = if (baselineText.isEmpty()) "请扫描第一个条码设为基准" else "请扫描条码进行比对"
        } else {
            tvEmpty.visibility = View.GONE
            lvScans.visibility = View.VISIBLE
        }
    }

    private fun showVerdict(matched: Boolean) {
        tvVerdict.visibility = View.VISIBLE
        tvVerdict.text = if (matched) "一致" else "不一致"
        tvVerdict.setBackgroundColor(
            if (matched) 0xFFC8E6C9.toInt() else 0xFFFFCDD2.toInt()
        )
    }

    /** 每次扫描有结论都播报（跟主界面“每次识别都播”一致），不去重。 */
    private fun speakVerdict(matched: Boolean) {
        val voiceEnabled = prefs.getBoolean("voice_enabled", false)
        if (!voiceEnabled || soundsLoaded < 2) return
        val soundId = if (matched) soundCorrect else soundIncorrect
        if (soundId != 0) soundPool?.play(soundId, 1f, 1f, 1, 0, 1f)
    }

    /** 每次扫描记一条到同一个每日 CSV：时间、基准、扫到的条码、结果，没有图片。 */
    private fun logScanRecord(scanned: String, matched: Boolean) {
        val baselineCopy = baselineText
        val verdict = if (matched) "一致" else "不一致"
        logExecutor.execute {
            LogStore.append(this, "基准比对", emptyMap(), listOf(scanned), baselineCopy, verdict, "", null)
        }
    }

    private fun logBaselineMarker(verdict: String, baselineValue: String) {
        logExecutor.execute {
            LogStore.append(this, "基准比对", emptyMap(), listOf(baselineValue), baselineValue, verdict, "", null)
        }
    }

    private inner class ScanAdapter : BaseAdapter() {
        override fun getCount(): Int = scanRecords.size
        override fun getItem(position: Int): Any = scanRecords[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(this@BaselineActivity)
                .inflate(R.layout.item_baseline_scan, parent, false)
            val record = scanRecords[position]
            val tvBarcode = view.findViewById<TextView>(R.id.tvItemBarcode)
            val tvVerdict = view.findViewById<TextView>(R.id.tvItemVerdict)
            tvBarcode.text = record.barcode
            tvVerdict.text = if (record.matched) "一致" else "不一致"
            if (record.matched) {
                tvVerdict.setTextColor(0xFF2E7D32.toInt())
                view.setBackgroundColor(0x00000000)
            } else {
                tvVerdict.setTextColor(0xFFD32F2F.toInt())
                view.setBackgroundColor(0xFFFDECEA.toInt())
            }
            return view
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        idleHandler.removeCallbacks(idleRunnable)
        logExecutor.shutdown()
        soundPool?.release()
    }
}
