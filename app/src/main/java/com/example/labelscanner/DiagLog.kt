package com.example.labelscanner

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 诊断版专用日志：只记扫码枪输入相关的调试信息，不改任何业务逻辑。
 * 写到应用私有目录 filesDir/diag/scan_diag.txt，内存里留最近 500 行备查。
 * 只在主线程调用；写文件失败静默吞掉，不弹 Toast、不崩。
 */
object DiagLog {
    private const val MAX_LINES = 500
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val memoryLines = java.util.ArrayDeque<String>()

    private fun logFile(context: Context): File {
        val dir = File(context.filesDir, "diag")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "scan_diag.txt")
    }

    fun log(context: Context, tag: String, msg: String) {
        val line = "[${timeFormat.format(Date())}] $tag: $msg"
        if (memoryLines.size >= MAX_LINES) memoryLines.removeFirst()
        memoryLines.addLast(line)
        try {
            logFile(context).appendText(line + "\n")
        } catch (e: Exception) {
            // 诊断日志写失败不影响主流程，静默吞掉
        }
    }

    fun readAll(context: Context): String {
        return try {
            val f = logFile(context)
            if (f.exists()) f.readText() else ""
        } catch (e: Exception) {
            ""
        }
    }

    fun clear(context: Context) {
        memoryLines.clear()
        try {
            val f = logFile(context)
            if (f.exists()) f.writeText("")
        } catch (e: Exception) {
            // 清空失败也不影响主流程
        }
    }
}
