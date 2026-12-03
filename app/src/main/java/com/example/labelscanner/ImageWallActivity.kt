package com.example.labelscanner

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.File

/**
 * 图片墙：把日志图片（logs/images/ 下的 .jpg）按文件名倒序排成三列网格。
 * 点一张弹详情框：大图 + 对应日志记录的信息。
 * 文件名格式：yyyyMMdd_HHmmss_序号.jpg
 */
class ImageWallActivity : AppCompatActivity() {

    private lateinit var gridView: GridView
    private lateinit var tvEmpty: TextView
    private var images: List<File> = emptyList()

    // 缩略图缓存：最多 8MB，按 Bitmap 占用的字节数算
    private val thumbCache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_image_wall)

        gridView = findViewById(R.id.gridImages)
        tvEmpty = findViewById(R.id.tvEmpty)

        images = LogStore.imagesDir(this).listFiles()
            ?.filter { it.isFile && it.name.endsWith(".jpg", ignoreCase = true) }
            ?.sortedByDescending { it.name }
            ?: emptyList()

        gridView.adapter = ImageAdapter()
        gridView.setOnItemClickListener { _, _, pos, _ ->
            if (pos in images.indices) showDetail(images[pos])
        }
        tvEmpty.visibility = if (images.isEmpty()) View.VISIBLE else View.GONE
    }

    /** 缩略图：采样解码到最长边约 360px，避免原图直接进内存 OOM。 */
    private fun decodeThumb(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxSide / sample > 360) sample *= 2
        return BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
    }

    private inner class ImageAdapter : BaseAdapter() {
        override fun getCount(): Int = images.size
        override fun getItem(position: Int): Any = images[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val imageView = (convertView as? ImageView) ?: ImageView(this@ImageWallActivity).apply {
                layoutParams = AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 360
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
                setPadding(4, 4, 4, 4)
            }
            val file = images[position]
            val cached = thumbCache.get(file.absolutePath)
            if (cached != null) {
                imageView.setImageBitmap(cached)
            } else {
                val bmp = decodeThumb(file)
                if (bmp != null) {
                    thumbCache.put(file.absolutePath, bmp)
                    imageView.setImageBitmap(bmp)
                } else {
                    imageView.setImageBitmap(null)
                }
            }
            return imageView
        }
    }

    /** 点一张缩略图：弹详情框，大图在上，记录信息在下。点空白处或返回关闭。 */
    private fun showDetail(file: File) {
        val view = layoutInflater.inflate(R.layout.dialog_image_detail, null)
        val ivPhoto = view.findViewById<ImageView>(R.id.ivPhoto)
        val tvInfo = view.findViewById<TextView>(R.id.tvInfo)
        val bmp = BitmapFactory.decodeFile(file.absolutePath)
        if (bmp != null) ivPhoto.setImageBitmap(bmp)
        tvInfo.text = buildInfoText(file)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(file.name)
            .setView(view)
            .setPositiveButton("关闭", null)
            .show()
    }

    /**
     * 从文件名取日期（前 8 位 yyyyMMdd）和序号，
     * 用 LogStore.readDay 找序号相同的记录；找不到只显示时间和文件名。
     */
    private fun buildInfoText(file: File): String {
        val name = file.name
        val datePart = name.take(8)
        val date = if (datePart.length == 8 && datePart.all { it.isDigit() }) {
            datePart.substring(0, 4) + "-" + datePart.substring(4, 6) + "-" + datePart.substring(6, 8)
        } else ""
        val seq = name.substringBeforeLast(".").substringAfterLast("_", "").toIntOrNull()
        if (date.isNotEmpty() && seq != null) {
            val record = LogStore.readDay(this, date).find { it.seq == seq }
            if (record != null) {
                val sb = StringBuilder()
                sb.append("时间：").append(record.time).append("\n")
                sb.append("来源：").append(record.source).append("\n")
                sb.append("结论：").append(record.verdict)
                    .append(" (对比文本：").append(record.compareText).append(")\n")
                for ((fieldName, value) in record.fields) {
                    sb.append(fieldName).append(": ").append(value).append("\n")
                }
                sb.append("条码：").append(record.barcodes.ifEmpty { "无" }).append("\n")
                sb.append("图片：").append(record.imageFile)
                return sb.toString()
            }
        }
        // 没找到对应记录：只显示时间和文件名
        val timePart = name.drop(9).take(6)
        val sb = StringBuilder()
        if (date.isNotEmpty()) {
            sb.append("日期：").append(date)
            if (timePart.length == 6 && timePart.all { it.isDigit() }) {
                sb.append(" ")
                    .append(timePart.substring(0, 2)).append(":")
                    .append(timePart.substring(2, 4)).append(":")
                    .append(timePart.substring(4, 6))
            }
            sb.append("\n")
        }
        sb.append("文件名：").append(name)
        return sb.toString()
    }
}
