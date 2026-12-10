package com.example.labelscanner

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 诊断日志查看页（诊断版专用）：显示 filesDir/diag/scan_diag.txt 的全部内容，
 * 可分享 / 刷新 / 清空。顶部加一块后置摄像头防抖检测（只读参数显示，不改相机设置）。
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
        checkStabilization()
        refreshLog()
    }

    /**
     * 后置摄像头防抖检测：只读 CameraCharacteristics，不开相机、不改设置。
     * 视频防抖（EIS）：CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES 里有 ON 就是支持；
     * 光学防抖（OIS）：LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION 里有 ON 就是支持。
     * 结果显示在页面顶部，同时写进诊断日志，方便分享。
     */
    private fun checkStabilization() {
        val tvVideo = findViewById<TextView>(R.id.tvStabVideo)
        val tvOptical = findViewById<TextView>(R.id.tvStabOptical)
        try {
            val cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            var backChars: CameraCharacteristics? = null
            for (id in cameraManager.cameraIdList) {
                val chars = cameraManager.getCameraCharacteristics(id)
                if (chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) {
                    backChars = chars
                    break
                }
            }
            if (backChars == null) {
                tvVideo.text = "视频防抖（EIS）：未找到后置摄像头"
                tvOptical.text = "光学防抖（OIS）：未找到后置摄像头"
                DiagLog.log(this, "STAB", "未找到后置摄像头")
                return
            }
            val videoModes = backChars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
            val opticalModes = backChars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            val videoSupported = videoModes != null &&
                (videoModes.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON) ||
                    videoModes.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION))
            val opticalSupported = opticalModes != null &&
                opticalModes.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)
            val videoText = "视频防抖（EIS）：" + if (videoSupported) "支持" else "不支持"
            val opticalText = "光学防抖（OIS）：" + if (opticalSupported) "支持" else "不支持"
            tvVideo.text = videoText
            tvOptical.text = opticalText
            DiagLog.log(
                this, "STAB",
                "$videoText（modes=${videoModes?.joinToString(",") ?: "null"}）；$opticalText（modes=${opticalModes?.joinToString(",") ?: "null"}）"
            )
        } catch (e: Exception) {
            tvVideo.text = "视频防抖（EIS）：无法读取"
            tvOptical.text = "光学防抖（OIS）：无法读取"
            DiagLog.log(this, "STAB", "读取防抖参数失败：${e.message}")
        }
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
