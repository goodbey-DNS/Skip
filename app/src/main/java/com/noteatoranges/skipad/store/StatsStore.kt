package com.noteatoranges.skipad.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 保活事件日志环（SharedPreferences，50 条）。
 * 0.3.0 起跳过统计/排行/最近记录迁往 StatsDb（SQLite），这里只存保活流水。
 */
object StatsStore {

    private const val PREFS = "skipad_stats"
    private const val KEY_LOG = "log"
    private const val LOG_LIMIT = 50

    /**
     * 时间格式化器。
     *
     * 用 `DateTimeFormatter` 而不是 `SimpleDateFormat`：后者不是线程安全的，而 [logEvent]
     * 的调用点同时来自主线程（服务连接）与 Io 线程（快照、统计入库），共用一份
     * `SimpleDateFormat` 会出现错乱时间戳，极端情况下抛 ArrayIndexOutOfBoundsException。
     * DateTimeFormatter 不可变，可以安全共享。
     */
    private val timeFmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MM-dd HH:mm:ss", Locale.CHINA)

    /**
     * 记一条保活流水。
     *
     * **必须串行**：这里是「读 JSON 数组 → 插头部 → 写回」的复合操作，两条线程交错
     * 会把刚写进去的那行覆盖掉（写放大成丢行）。
     */
    @Synchronized
    fun logEvent(context: Context, message: String) {
        pushLog(prefs(context), LocalDateTime.now().format(timeFmt) + " " + message)
    }

    fun recentLog(context: Context): List<String> {
        val arr = JSONArray(prefs(context).getString(KEY_LOG, "[]"))
        return List(arr.length()) { arr.optString(it) }
    }

    fun clear(context: Context) {
        prefs(context).edit { clear() }
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 新行插头部，超 [LOG_LIMIT] 截断 */
    private fun pushLog(prefs: SharedPreferences, line: String) {
        val old = JSONArray(prefs.getString(KEY_LOG, "[]"))
        val fresh = JSONArray()
        fresh.put(line)
        for (i in 0 until old.length()) {
            if (fresh.length() >= LOG_LIMIT) break
            fresh.put(old.optString(i))
        }
        prefs.edit { putString(KEY_LOG, fresh.toString()) }
    }
}
