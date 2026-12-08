package com.lionel.douyindl

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File

class MainActivity : Activity() {

    interface Sink {
        fun onProgress(line: String)
        fun debug(line: String)
        fun warning(line: String)
        fun error(line: String)
    }

    private lateinit var input: EditText
    private lateinit var button: Button
    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var outDir: File

    private val sink = object : Sink {
        override fun onProgress(line: String) = log(line)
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

        val pad = (16 * resources.displayMetrics.density).toInt()

        input = EditText(this).apply {
            hint = "粘贴抖音分享链接或整段文案"
            textSize = 16f
        }
        button = Button(this).apply {
            text = "下载"
            setOnClickListener { startDownload() }
        }
        logView = TextView(this).apply {
            textSize = 13f
            setTextIsSelectable(true)
        }
        scroll = ScrollView(this).apply { addView(logView) }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(input, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(button, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(scroll, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = pad
            })
        }
        setContentView(root)

        if (!Python.isStarted()) Python.start(AndroidPlatform(this))
        log("就绪。下载完成后视频会自动复制到系统「下载」目录。")
    }

    private fun startDownload() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) {
            Toast.makeText(this, "请先粘贴链接", Toast.LENGTH_SHORT).show()
            return
        }
        button.isEnabled = false
        log("启动下载引擎…（首次运行需要几秒）")
        Thread {
            try {
                Python.getInstance()
                    .getModule("downloader")
                    .callAttr("download", text, sink, outDir.absolutePath)
            } catch (e: Throwable) {
                log("ERROR: ${e.message}")
            }
            runOnUiThread { button.isEnabled = true }
        }.start()
    }

    private fun log(line: String) = runOnUiThread {
        logView.append(line + "\n")
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        if (line.startsWith("SAVED:")) saveToDownloads(File(line.removePrefix("SAVED:")))
    }

    private fun saveToDownloads(file: File) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                    put(MediaStore.Downloads.MIME_TYPE, "video/mp4")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        file.inputStream().use { it.copyTo(out) }
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    contentResolver.update(uri, values, null, null)
                    file.delete()
                    log("已复制到系统「下载」目录")
                } else {
                    log("文件位置: ${file.absolutePath}")
                }
            } else {
                log("文件位置: ${file.absolutePath}")
            }
        } catch (e: Exception) {
            log("WARN: 复制到系统下载失败 (${e.message})，文件保留在 ${file.absolutePath}")
        }
    }
}
