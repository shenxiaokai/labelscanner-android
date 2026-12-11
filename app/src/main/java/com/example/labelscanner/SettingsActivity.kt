package com.example.labelscanner

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged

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
    private lateinit var etSharpnessThreshold: EditText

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

        // 清晰度阈值：读上次保存的值，默认 100；改完即时保存，不用等点保存；
        // 只存能解析出的非负整数，输到一半的空值/非法值忽略（不覆盖上次的值）
        etSharpnessThreshold = findViewById(R.id.etSharpnessThreshold)
        etSharpnessThreshold.setText(prefs.getInt("sharpness_threshold", 100).toString())
        etSharpnessThreshold.doAfterTextChanged { s ->
            val v = s.toString().trim().toIntOrNull() ?: return@doAfterTextChanged
            if (v < 0) return@doAfterTextChanged
            prefs.edit().putInt("sharpness_threshold", v).apply()
        }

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
        // 画面旋转 + 语音播报 + 清晰度阈值一起保存（阈值输入框里改完其实已经即时保存了，这里再存一次防漏）
        val threshold = etSharpnessThreshold.text.toString().trim().toIntOrNull()?.coerceAtLeast(0) ?: 100
        getSharedPreferences("label_scanner", MODE_PRIVATE).edit()
            .putBoolean("rotate_180", cbRotate180.isChecked)
            .putBoolean("voice_enabled", cbVoiceEnabled.isChecked)
            .putInt("sharpness_threshold", threshold)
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
}
