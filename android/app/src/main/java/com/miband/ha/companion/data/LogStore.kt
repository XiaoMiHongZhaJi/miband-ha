package com.miband.ha.companion.data

import android.content.Context
import androidx.lifecycle.MutableLiveData
import com.miband.ha.companion.LogEntry
import java.io.File
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale

object LogStore {
    private const val MAX_MEMORY = 600
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())
    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
    private val entries = Collections.synchronizedList(mutableListOf<LogEntry>())
    val live = MutableLiveData<List<LogEntry>>(emptyList())

    @Volatile
    private var appContext: Context? = null
    private var seq = 0L

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun d(tag: String, msg: String) = add("D", tag, msg)
    fun i(tag: String, msg: String) = add("I", tag, msg)
    fun w(tag: String, msg: String) = add("W", tag, msg)
    fun e(tag: String, msg: String, err: Throwable? = null) {
        val detail = if (err == null) msg else "$msg · ${err.javaClass.simpleName}: ${err.message ?: ""}"
        add("E", tag, detail)
    }

    private fun add(level: String, tag: String, message: String) {
        val clean = message.replace('\n', ' ').take(600)
        val entry = LogEntry(
            id = ++seq,
            time = fmt.format(Date()),
            level = level,
            tag = tag,
            message = clean,
        )
        synchronized(entries) {
            entries.add(entry)
            while (entries.size > MAX_MEMORY) entries.removeAt(0)
        }
        live.postValue(entries.toList())
        writeFile(entry)
    }

    private fun writeFile(e: LogEntry) {
        val ctx = appContext ?: return
        try {
            val dir = File(ctx.filesDir, "logs")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "companion-${dayFmt.format(Date())}.log")
            file.appendText("${e.time} [${e.level}] ${e.tag}: ${e.message}\n")
        } catch (_: Exception) {
        }
    }

    fun snapshot(): List<LogEntry> = synchronized(entries) { entries.toList() }

    fun clear() {
        synchronized(entries) { entries.clear() }
        live.postValue(emptyList())
        appContext?.let { ctx ->
            File(ctx.filesDir, "logs").listFiles()?.forEach { runCatching { it.delete() } }
        }
        i("日志", "日志已清空")
    }

    fun exportFile(): File? {
        val ctx = appContext ?: return null
        return try {
            val dir = File(ctx.getExternalFilesDir(null), "exports")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "miband-ha-log-${System.currentTimeMillis()}.log")
            file.writeText(snapshot().joinToString("\n") { "${it.time} [${it.level}] ${it.tag}: ${it.message}" })
            file
        } catch (e: Exception) {
            e("日志", "导出失败", e)
            null
        }
    }
}
