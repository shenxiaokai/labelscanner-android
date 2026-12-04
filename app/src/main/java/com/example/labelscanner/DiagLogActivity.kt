package com.example.labelscanner

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 诊断日志查看页（诊断版专用）：显示 filesDir/diag/scan_diag.txt 的全部内容，
 * 可分享 / 刷新 / 清空。
 */
class DiagLogActivity : AppCompatActivity() {
    private lateinit var tvLog: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_diag_log)
        tvLog = findViewById(R.id.tvDiagLog)
        findViewById<Button>(R.id.btnDiagShare).setOnClickListener { shareLog() }
        findViewById<Button>(R.id.btnDiagRefresh).setOnClickListener { refreshLog() }
        findViewById<Button>(R.id.btnDiagClear).setOnClickListener {
            DiagLog.clear(this)
            refreshLog()
        }
        refreshLog()
    }

    private fun refreshLog() {
        tvLog.text = DiagLog.readAll(this)
    }

    private fun shareLog() {
        val text = DiagLog.readAll(this)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "LabelScanner 诊断日志")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(intent, "分享诊断日志"))
    }
}
