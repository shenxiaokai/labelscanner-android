package com.example.labelscanner

import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider

/**
 * 历史记录页：按日期和关键词查日志，点一条看详情（含图片预览），
 * 导出用系统分享把当天的 CSV 发出去（微信 / 邮件 / 保存到文件都行）。
 */
class HistoryActivity : AppCompatActivity() {

    private lateinit var spDate: Spinner
    private lateinit var etKeyword: EditText
    private lateinit var lvRecords: ListView
    private lateinit var tvEmpty: TextView

    private var dates: List<String> = emptyList()
    private var records: List<LogRecord> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_history)

        spDate = findViewById(R.id.spDate)
        etKeyword = findViewById(R.id.etKeyword)
        lvRecords = findViewById(R.id.lvRecords)
        tvEmpty = findViewById(R.id.tvEmpty)

        // 先按保留天数清一次过期日志，再列日期
        Thread { LogStore.cleanup(this) }.start()
        dates = LogStore.listDates(this)
        val dateItems = mutableListOf("全部日期")
        dateItems.addAll(dates)
        spDate.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, dateItems
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

        spDate.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, pos: Int, id: Long) {
                loadRecords()
            }
            override fun onNothingSelected(parent: AdapterView<*>) {}
        }
        findViewById<Button>(R.id.btnSearch).setOnClickListener { loadRecords() }
        findViewById<Button>(R.id.btnExport).setOnClickListener { exportCsv() }
        findViewById<Button>(R.id.btnImageWall).setOnClickListener {
            startActivity(Intent(this, ImageWallActivity::class.java))
        }

        lvRecords.setOnItemClickListener { _, _, pos, _ ->
            if (pos in records.indices) showDetail(records[pos])
        }
        loadRecords()
    }

    private fun loadRecords() {
        val selected = spDate.selectedItem as? String ?: "全部日期"
        val keyword = etKeyword.text.toString().trim()
        val all = mutableListOf<LogRecord>()
        val targetDates = if (selected == "全部日期") dates else listOf(selected)
        for (date in targetDates) all.addAll(LogStore.readDay(this, date))
        // 新的在前
        all.sortByDescending { it.time }
        records = if (keyword.isEmpty()) {
            all
        } else {
            all.filter { r ->
                r.time.contains(keyword) || r.source.contains(keyword) ||
                    r.verdict.contains(keyword) || r.compareText.contains(keyword) ||
                    r.barcodes.contains(keyword) || r.ocrText.contains(keyword) ||
                    r.fields.values.any { it.contains(keyword) }
            }
        }
        val summaries = records.map { r ->
            val time = r.time.substringAfter(" ")
            if (r.source == "基准比对") {
                // 基准记录：没有 OCR 字段和图片，只显示扫到的条码、基准和结果
                "$time 基准比对 ${r.verdict} #${r.seq} 条码 ${r.barcodes} 基准 ${r.compareText}"
            } else {
                val exp = r.fields["EXP Date"] ?: ""
                val serial = r.fields["Serial No."] ?: ""
                val mark = if (r.verdict == "包含") "包含" else "不包含"
                "$time ${r.source} $mark #${r.seq} EXP $exp 序列 $serial 对比 ${r.compareText}"
            }
        }
        lvRecords.adapter = ArrayAdapter(
            this, android.R.layout.simple_list_item_1, summaries
        )
        tvEmpty.visibility = if (records.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showDetail(record: LogRecord) {
        val view = LayoutInflater.from(this)
            .inflate(R.layout.dialog_record_detail, null)
        val ivPhoto = view.findViewById<ImageView>(R.id.ivPhoto)
        val tvDetail = view.findViewById<TextView>(R.id.tvDetail)
        if (record.imageFile.isNotEmpty()) {
            val file = LogStore.imageFile(this, record.imageFile)
            if (file.exists()) {
                val bmp = BitmapFactory.decodeFile(file.absolutePath)
                if (bmp != null) ivPhoto.setImageBitmap(bmp)
            }
        }
        val sb = StringBuilder()
        sb.append("时间：").append(record.time).append("\n")
        sb.append("来源：").append(record.source).append("\n")
        sb.append("结论：").append(record.verdict).append("\n")
        sb.append("对比文本：").append(record.compareText).append("\n")
        for ((name, value) in record.fields) {
            if (value.isNotEmpty()) sb.append(name).append(": ").append(value).append("\n")
        }
        sb.append("条码：").append(record.barcodes.ifEmpty { "无" }).append("\n")
        sb.append("图片：").append(record.imageFile.ifEmpty { "无" })
        if (record.imageHash.isNotEmpty()) {
            sb.append("（哈希 ").append(record.imageHash).append("）")
        }
        if (record.ocrText.isNotEmpty()) {
            sb.append("\n\nOCR 原文：\n").append(record.ocrText)
        }
        tvDetail.text = sb.toString()
        AlertDialog.Builder(this)
            .setTitle("记录 #${record.seq}")
            .setView(view)
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun exportCsv() {
        val selected = spDate.selectedItem as? String ?: "全部日期"
        if (selected == "全部日期") {
            Toast.makeText(this, "导出请先选具体某一天", Toast.LENGTH_SHORT).show()
            return
        }
        val csv = LogStore.dayCsv(this, selected)
        if (!csv.exists()) {
            Toast.makeText(this, "这天没有日志", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = FileProvider.getUriForFile(
            this, "${applicationContext.packageName}.fileprovider", csv
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "LabelScanner 日志 $selected")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "分享 $selected 日志 CSV"))
    }
}
