package com.example.labelscanner

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.view.LayoutInflater
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

/**
 * 字段解析设置页：字段名 / 正则 / 启用开关都能改，可新增、可删除。
 * 保存时逐条校验正则，写错的那条会提示，不保存错误配置。
 * 底部测试框：贴一段识别出来的文字，点测试，马上看按当前规则能解析出什么。
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var llRules: LinearLayout
    private lateinit var etTest: EditText
    private lateinit var tvTestResult: TextView
    private lateinit var cbLogEnabled: CheckBox
    private lateinit var etRetentionDays: EditText
    private lateinit var cbRotate180: CheckBox
    private lateinit var cbVoiceEnabled: CheckBox

    // 语音播报试听/检测用的 TTS（主界面的那台另建，这里只为设置页服务）
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsInitDone = false
    private var chineseAvailable = false
    private var pendingSpeak: String? = null
    private var pendingCheck = false

    // 每行 UI 的引用，保存时从这里取值
    private data class RowViews(
        val etName: EditText, val etPattern: EditText,
        val cbEnabled: CheckBox, val btnDelete: Button
    )
    private val rows = mutableListOf<RowViews>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        llRules = findViewById(R.id.llRules)
        etTest = findViewById(R.id.etTest)
        tvTestResult = findViewById(R.id.tvTestResult)
        cbLogEnabled = findViewById(R.id.cbLogEnabled)
        etRetentionDays = findViewById(R.id.etRetentionDays)

        for (rule in ConfigStore.load(this)) addRow(rule)

        // 日志设置：读上次保存的值
        cbLogEnabled.isChecked = LogStore.isEnabled(this)
        etRetentionDays.setText(LogStore.retentionDays(this).toString())

        // 画面旋转 + 语音播报：读上次保存的值
        cbRotate180 = findViewById(R.id.cbRotate180)
        cbVoiceEnabled = findViewById(R.id.cbVoiceEnabled)
        val prefs = getSharedPreferences("label_scanner", MODE_PRIVATE)
        cbRotate180.isChecked = prefs.getBoolean("rotate_180", false)
        cbVoiceEnabled.isChecked = prefs.getBoolean("voice_enabled", false)
        findViewById<Button>(R.id.btnTestVoiceYes).setOnClickListener { speakTest("包含") }
        findViewById<Button>(R.id.btnTestVoiceNo).setOnClickListener { speakTest("不包含") }
        findViewById<Button>(R.id.btnCheckVoice).setOnClickListener { checkVoice() }

        findViewById<Button>(R.id.btnAdd).setOnClickListener {
            addRow(FieldRule("新字段", """关键词:?\s*(.+)"""))
        }
        findViewById<Button>(R.id.btnSave).setOnClickListener { saveRules() }
        findViewById<Button>(R.id.btnRestore).setOnClickListener {
            rows.clear()
            llRules.removeAllViews()
            for (rule in ConfigStore.defaults()) addRow(rule)
            Toast.makeText(this, "已恢复默认 7 个字段，点保存生效", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.btnTest).setOnClickListener { testRules() }
    }

    private fun addRow(rule: FieldRule) {
        val view = LayoutInflater.from(this)
            .inflate(R.layout.item_field_rule, llRules, false)
        val row = RowViews(
            etName = view.findViewById(R.id.etName),
            etPattern = view.findViewById(R.id.etPattern),
            cbEnabled = view.findViewById(R.id.cbEnabled),
            btnDelete = view.findViewById(R.id.btnDelete)
        )
        row.etName.setText(rule.name)
        row.etPattern.setText(rule.pattern)
        row.cbEnabled.isChecked = rule.enabled
        row.btnDelete.setOnClickListener {
            rows.remove(row)
            llRules.removeView(view)
        }
        rows.add(row)
        llRules.addView(view)
    }

    private fun collectRules(): List<FieldRule>? {
        val list = mutableListOf<FieldRule>()
        for ((index, row) in rows.withIndex()) {
            val name = row.etName.text.toString().trim()
            val pattern = row.etPattern.text.toString().trim()
            if (name.isEmpty() && pattern.isEmpty()) continue // 空行直接跳过
            if (name.isEmpty()) {
                Toast.makeText(this, "第 ${index + 1} 行字段名不能为空", Toast.LENGTH_SHORT).show()
                return null
            }
            if (pattern.isEmpty()) {
                Toast.makeText(this, "第 ${index + 1} 行正则不能为空", Toast.LENGTH_SHORT).show()
                return null
            }
            try {
                Regex(pattern)
            } catch (e: Exception) {
                Toast.makeText(this, "第 ${index + 1} 行正则无效：${e.message}", Toast.LENGTH_LONG).show()
                return null
            }
            list.add(FieldRule(name, pattern, row.cbEnabled.isChecked))
        }
        if (list.isEmpty()) {
            Toast.makeText(this, "至少保留一条规则", Toast.LENGTH_SHORT).show()
            return null
        }
        return list
    }

    private fun saveRules() {
        val rules = collectRules() ?: return
        ConfigStore.save(this, rules)
        // 日志设置和规则一起保存，保存完马上按保留天数清一次
        LogStore.setEnabled(this, cbLogEnabled.isChecked)
        val days = etRetentionDays.text.toString().trim().toIntOrNull() ?: 90
        LogStore.setRetentionDays(this, days.coerceAtLeast(0))
        // 画面旋转 + 语音播报一起保存
        getSharedPreferences("label_scanner", MODE_PRIVATE).edit()
            .putBoolean("rotate_180", cbRotate180.isChecked)
            .putBoolean("voice_enabled", cbVoiceEnabled.isChecked)
            .apply()
        Thread { LogStore.cleanup(this) }.start()
        Toast.makeText(this, "已保存，共 ${rules.size} 条规则", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun testRules() {
        val rules = collectRules() ?: return
        val text = etTest.text.toString()
        if (text.isBlank()) {
            Toast.makeText(this, "先在测试框里贴一段识别文字", Toast.LENGTH_SHORT).show()
            return
        }
        tvTestResult.text = ConfigStore.parse(text, rules)
    }

    // ---- 语音播报：试听和检测用 ----
    // TTS 初始化是异步的，没建就先建，等 onInit 回来再把攒着的事办了。
    private fun ensureTts() {
        if (tts != null) return
        tts = TextToSpeech(this) { status ->
            ttsInitDone = true
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale.SIMPLIFIED_CHINESE)
                    ?: TextToSpeech.LANG_NOT_SUPPORTED
                chineseAvailable = (res == TextToSpeech.LANG_AVAILABLE ||
                    res == TextToSpeech.LANG_COUNTRY_AVAILABLE)
                ttsReady = true
            } else {
                ttsReady = false
            }
            val speak = pendingSpeak
            pendingSpeak = null
            if (speak != null) {
                if (ttsReady && chineseAvailable) {
                    tts?.speak(speak, TextToSpeech.QUEUE_FLUSH, null, "test")
                } else {
                    Toast.makeText(this, "中文语音不可用", Toast.LENGTH_SHORT).show()
                }
            }
            if (pendingCheck) {
                pendingCheck = false
                showVoiceResult()
            }
        }
    }

    // 试听：不用先勾“语音播报”也能试。
    private fun speakTest(text: String) {
        if (ttsReady && chineseAvailable) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "test")
            return
        }
        if (!ttsInitDone) {
            pendingSpeak = text
            ensureTts()
            Toast.makeText(this, "语音初始化中，马上就好", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "中文语音不可用，点“检测语音”查看", Toast.LENGTH_SHORT).show()
    }

    private fun checkVoice() {
        if (!ttsInitDone) {
            pendingCheck = true
            ensureTts()
            Toast.makeText(this, "正在检测语音……", Toast.LENGTH_SHORT).show()
            return
        }
        showVoiceResult()
    }

    private fun showVoiceResult() {
        if (ttsReady && chineseAvailable) {
            AlertDialog.Builder(this)
                .setTitle("语音检测")
                .setMessage("本机中文语音可用，语音播报可以正常读“包含 / 不包含”。")
                .setPositiveButton("知道了", null)
                .show()
        } else {
            AlertDialog.Builder(this)
                .setTitle("语音检测")
                .setMessage("本机没有可用的中文语音，播报会没声音。请去系统设置里安装或下载中文语音数据。")
                .setPositiveButton("打开系统语音设置") { _, _ ->
                    try {
                        startActivity(Intent("android.settings.TTS_SETTINGS"))
                    } catch (e: Exception) {
                        try {
                            startActivity(Intent(Settings.ACTION_SETTINGS))
                        } catch (e2: Exception) {
                            Toast.makeText(this, "打不开系统设置", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                .setNegativeButton("知道了", null)
                .show()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        tts?.shutdown()
    }
}
