package com.example.labelscanner

import android.content.Context
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 扫描日志：照搬 Windows 版方案。
 * 每天一个 CSV（UTF-8 带 BOM，Excel 直接打开），图片存 logs/images/。
 * 只追加不改写，每条一个流水号，图片存 SHA256 前 16 位。
 * 存在应用私有目录 filesDir/logs/，不需要额外存储权限。
 */
data class LogRecord(
    val seq: Int,
    val time: String,
    val source: String,
    val fields: Map<String, String>,
    val barcodes: String,
    val compareText: String,
    val verdict: String,
    val imageFile: String,
    val imageHash: String,
    val ocrText: String
)

object LogStore {
    private const val PREFS = "label_scanner"
    private const val KEY_ENABLED = "log_enabled"
    private const val KEY_RETENTION = "log_retention_days"

    // 和 Windows 版一致的 7 个字段列，顺序也一致
    val FIELD_NAMES = listOf(
        "EXP Date", "Lot No.", "Qty", "Serial No.", "Cust PN", "Bau No.", "DESC"
    )

    private val HEADER = listOf(
        "序号", "时间", "来源"
    ) + FIELD_NAMES + listOf(
        "条码", "对比文本", "结论", "图片文件", "图片哈希", "OCR原文"
    )

    fun logsDir(context: Context): File =
        File(context.filesDir, "logs").also { it.mkdirs() }

    fun imagesDir(context: Context): File =
        File(logsDir(context), "images").also { it.mkdirs() }

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun retentionDays(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_RETENTION, 90)

    fun setRetentionDays(context: Context, days: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_RETENTION, days).apply()
    }

    private fun today(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun nowTime(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    fun dayCsv(context: Context, date: String): File =
        File(logsDir(context), "$date.csv")

    fun imageFile(context: Context, name: String): File =
        File(imagesDir(context), name)

    /**
     * 追加一条记录。图片先存再算哈希，失败则图片两栏留空，不影响记文字。
     * 同步方法：调用方在后台线程调，不要在主线程调。
     */
    @Synchronized
    fun append(
        context: Context,
        source: String,
        fields: Map<String, String>,
        barcodes: List<String>,
        compareText: String,
        verdict: String,
        ocrText: String,
        bitmap: Bitmap?
    ): Boolean {
        if (!isEnabled(context)) return false
        return try {
            val date = today()
            val csv = dayCsv(context, date)
            val exists = csv.exists()
            var seq = 1
            if (exists) {
                // 按 CSV 行数算序号：OCR 原文里可能带换行，不能直接数文本行，
                // 要用解析器数逻辑行（含表头），和 Windows 版的 csv.reader 一个算法
                try {
                    val rows = parseCsv(
                        csv.readText(Charsets.UTF_8).removePrefix("\uFEFF")
                    )
                    seq = rows.size.coerceAtLeast(1)
                } catch (e: Exception) {
                    seq = 1
                }
            }
            var imgName = ""
            var imgHash = ""
            if (bitmap != null) {
                try {
                    val out = ByteArrayOutputStream()
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                    val bytes = out.toByteArray()
                    imgHash = sha256Hex(bytes).take(16)
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                        .format(Date())
                    imgName = "${stamp}_$seq.jpg"
                    imageFile(context, imgName).writeBytes(bytes)
                } catch (e: Exception) {
                    imgName = ""
                    imgHash = ""
                }
            }
            val row = mutableListOf<String>()
            row.add(seq.toString())
            row.add(nowTime())
            row.add(source)
            for (name in FIELD_NAMES) row.add(fields[name] ?: "")
            row.add(barcodes.joinToString("、"))
            row.add(compareText)
            row.add(verdict)
            row.add(imgName)
            row.add(imgHash)
            row.add(ocrText)
            if (!exists) {
                // UTF-8 BOM，Excel 直接打开不乱码
                csv.writeBytes(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                csv.appendText(HEADER.joinToString(",") { escape(it) } + "\n")
            }
            csv.appendText(row.joinToString(",") { escape(it) } + "\n")
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder()
        for (b in digest) sb.append(String.format("%02x", b.toInt() and 0xFF))
        return sb.toString()
    }

    /** 有日志的日期列表，新的在前。 */
    fun listDates(context: Context): List<String> {
        val dir = logsDir(context)
        val names = dir.listFiles()
            ?.filter { it.name.endsWith(".csv") }
            ?.map { it.name.removeSuffix(".csv") }
            ?: emptyList()
        return names.sortedDescending()
    }

    /** 读某一天的全部记录。CSV 解析支持引号和字段内换行。 */
    fun readDay(context: Context, date: String): List<LogRecord> {
        val csv = dayCsv(context, date)
        if (!csv.exists()) return emptyList()
        return try {
            val text = csv.readText(Charsets.UTF_8).removePrefix("\uFEFF")
            parseCsv(text).drop(1).mapNotNull { cols ->
                if (cols.size < HEADER.size) return@mapNotNull null
                val fieldMap = LinkedHashMap<String, String>()
                for ((i, name) in FIELD_NAMES.withIndex()) {
                    fieldMap[name] = cols.getOrNull(3 + i) ?: ""
                }
                LogRecord(
                    seq = cols[0].toIntOrNull() ?: 0,
                    time = cols[1],
                    source = cols[2],
                    fields = fieldMap,
                    barcodes = cols[10],
                    compareText = cols[11],
                    verdict = cols[12],
                    imageFile = cols[13],
                    imageHash = cols[14],
                    ocrText = cols[15]
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** 按保留天数清理过期 CSV 和图片；0 表示永久保留。 */
    fun cleanup(context: Context) {
        val days = retentionDays(context)
        if (days <= 0) return
        val cutoff = System.currentTimeMillis() - days * 24L * 60 * 60 * 1000
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        logsDir(context).listFiles()
            ?.filter { it.name.endsWith(".csv") }
            ?.forEach { file ->
                val date = file.name.removeSuffix(".csv")
                val t = try { sdf.parse(date)?.time } catch (e: Exception) { null }
                if (t != null && t < cutoff) file.delete()
            }
        val imgSdf = SimpleDateFormat("yyyyMMdd", Locale.US)
        imagesDir(context).listFiles()?.forEach { file ->
            // 文件名格式：yyyyMMdd_HHmmss_序号.jpg
            val prefix = file.name.take(8)
            val t = try { imgSdf.parse(prefix)?.time } catch (e: Exception) { null }
            if (t != null && t < cutoff) file.delete()
        }
    }

    private fun escape(value: String): String {
        if (value.none { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            return value
        }
        return "\"" + value.replace("\"", "\"\"") + "\""
    }

    /** 极简 CSV 解析器：支持双引号转义和字段内换行。 */
    private fun parseCsv(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                inQuotes && c == '"' && i + 1 < text.length && text[i + 1] == '"' -> {
                    cur.append('"')
                    i += 2
                }
                c == '"' -> {
                    inQuotes = !inQuotes
                    i++
                }
                !inQuotes && c == ',' -> {
                    row.add(cur.toString())
                    cur.clear()
                    i++
                }
                !inQuotes && (c == '\n' || c == '\r') -> {
                    if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    row.add(cur.toString())
                    cur.clear()
                    rows.add(row)
                    row = mutableListOf()
                    i++
                }
                else -> {
                    cur.append(c)
                    i++
                }
            }
        }
        if (cur.isNotEmpty() || row.isNotEmpty()) {
            row.add(cur.toString())
            rows.add(row)
        }
        return rows
    }
}
