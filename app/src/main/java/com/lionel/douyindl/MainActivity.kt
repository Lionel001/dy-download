package com.lionel.douyindl

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONObject
import java.io.File
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : Activity() {

    interface Sink {
        fun onProgress(line: String)
        fun onResolved(json: String)
        fun debug(line: String)
        fun warning(line: String)
        fun error(line: String)
    }

    private lateinit var input: EditText
    private lateinit var btnResolve: Button
    private lateinit var btnDownload: Button
    private lateinit var coverView: ImageView
    private lateinit var titleView: TextView
    private lateinit var metaView: TextView
    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var outDir: File

    private val sink = object : Sink {
        override fun onProgress(line: String) = log(line)
        override fun onResolved(json: String) = showPreview(json)
        override fun debug(line: String) {
            if (line.isNotBlank()) log(line)
        }
        override fun warning(line: String) = log("WARN: $line")
        override fun error(line: String) = log("ERROR: $line")
    }

    @SuppressLint("SetTextI18n")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        outDir = getExternalFilesDir(null) ?: filesDir

        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()

        input = EditText(this).apply {
            hint = "粘贴抖音分享链接或整段文案"
            minLines = 3
            maxLines = 5
            gravity = Gravity.TOP
            textSize = 15f
        }

        btnResolve = Button(this).apply {
            text = "解析预览"
            setOnClickListener { startResolve() }
        }
        btnDownload = Button(this).apply {
            text = "下载到相册"
            setOnClickListener { startDownload() }
        }

        coverView = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams((96 * d).toInt(), (128 * d).toInt())
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        titleView = TextView(this).apply { textSize = 15f }
        metaView = TextView(this).apply { textSize = 13f }
        val preview = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(coverView)
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((10 * d).toInt(), 0, 0, 0)
                addView(titleView)
                addView(metaView)
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        preview.visibility = ViewGroup.GONE

        logView = TextView(this).apply { textSize = 12f; setTextIsSelectable(true) }
        scroll = ScrollView(this).apply { addView(logView) }

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(btnResolve, LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(btnDownload, LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = (10 * d).toInt() })
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            fitsSystemWindows = true
            if (Build.VERSION.SDK_INT >= 30) {
                setOnApplyWindowInsetsListener { v, insets ->
                    val bars = insets.getInsets(WindowInsets.Type.systemBars())
                    v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                    insets
                }
            }
            addView(input, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(buttons, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (10 * d).toInt() })
            addView(preview, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (12 * d).toInt() })
            addView(scroll, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = (12 * d).toInt() })
        }
        setContentView(root)

        if (!Python.isStarted()) Python.start(AndroidPlatform(this))
        log("就绪。粘贴分享文案后先「解析预览」，再「下载到相册」。")
    }

    private fun startResolve() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) {
            Toast.makeText(this, "请先粘贴链接", Toast.LENGTH_SHORT).show()
            return
        }
        btnResolve.isEnabled = false
        log("解析中…")
        thread {
            try {
                Python.getInstance().getModule("downloader").callAttr("resolve", text, sink)
            } catch (e: Throwable) {
                log("ERROR: ${e.message}")
            }
            runOnUiThread { btnResolve.isEnabled = true }
        }
    }

    private fun startDownload() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) {
            Toast.makeText(this, "请先粘贴链接", Toast.LENGTH_SHORT).show()
            return
        }
        btnDownload.isEnabled = false
        log("启动下载引擎…")
        thread {
            try {
                Python.getInstance().getModule("downloader").callAttr("download", text, sink, outDir.absolutePath)
            } catch (e: Throwable) {
                log("ERROR: ${e.message}")
            }
            runOnUiThread { btnDownload.isEnabled = true }
        }
    }

    private fun showPreview(json: String) = runOnUiThread {
        try {
            val obj = JSONObject(json)
            titleView.text = obj.optString("title", "")
            val parts = mutableListOf<String>()
            obj.optString("uploader", "").takeIf { it.isNotEmpty() }?.let { parts.add(it) }
            obj.optDouble("duration", 0.0).takeIf { it > 0 }?.let {
                parts.add(String.format("%02d:%02d", (it / 60).toInt(), (it % 60).toInt()))
            }
            obj.optLong("size", 0L).takeIf { it > 0 }?.let {
                parts.add(String.format("%.1f MB", it / 1048576.0))
            }
            metaView.text = parts.joinToString("  ·  ")
            val cover = obj.optString("thumbnail", "")
            if (cover.isNotEmpty()) {
                thread {
                    try {
                        val bmp: Bitmap = BitmapFactory.decodeStream(URL(cover).openStream())
                        runOnUiThread {
                            coverView.setImageBitmap(bmp)
                            coverView.parent?.requestLayout()
                        }
                    } catch (_: Exception) {
                    }
                }
            }
            (coverView.parent?.parent as? ViewGroup)?.visibility = ViewGroup.VISIBLE
        } catch (e: Exception) {
            log("WARN: 预览解析失败 (${e.message})")
        }
    }

    private fun log(line: String) = runOnUiThread {
        logView.append(line + "\n")
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        if (line.startsWith("SAVED:")) saveToGallery(File(line.removePrefix("SAVED:")))
    }

    private fun saveToGallery(file: File) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/DouyinDL")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        file.inputStream().use { it.copyTo(out) }
                    }
                    values.clear()
                    values.put(MediaStore.Video.Media.IS_PENDING, 0)
                    contentResolver.update(uri, values, null, null)
                    file.delete()
                    log("已保存到相册（Movies/DouyinDL）")
                } else {
                    log("文件位置: ${file.absolutePath}")
                }
            } else {
                log("文件位置: ${file.absolutePath}")
            }
        } catch (e: Exception) {
            log("WARN: 保存到相册失败 (${e.message})，文件保留在 ${file.absolutePath}")
        }
    }
}
