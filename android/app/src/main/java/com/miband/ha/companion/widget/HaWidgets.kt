package com.miband.ha.companion.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import android.util.TypedValue
import com.miband.ha.companion.BandButton
import com.miband.ha.companion.R
import com.miband.ha.companion.data.ConfigStore
import com.miband.ha.companion.data.LogStore
import com.miband.ha.companion.ha.EntityCatalog
import com.miband.ha.companion.ha.HaApi
import com.miband.ha.companion.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 桌面小组件：显示「手环按钮」清单中靠前的若干按钮，点击后由手机直接向 HA 发送服务调用。
 *
 * - 提供 2×1 / 4×1 / 2×2 / 4×2 / 4×4 五个 Provider（见文件末尾的子类），共用本类的全部逻辑；
 * - 行列数按小组件的**实际尺寸**计算，一行固定最多 4 个按钮，长按拖动边缘改变大小后显示的按钮数会自动增减；
 * - 点击后按钮进入「执行中」（蓝色 + “…”），成功后短暂显示 ✓，再恢复默认样式；
 *   开关类按钮按 HA 实时状态显示开 / 关。
 *
 * 注意：桌面框架按「组件名」管理小组件，每种尺寸必须是一个独立的子类，否则其余尺寸的实例查不到。
 */
abstract class BaseHaWidgetProvider : AppWidgetProvider() {

    private data class Grid(
        val cols: Int,
        val rows: Int,
        val showHeader: Boolean,
        val colWidthDp: Int,
        val rowHeightDp: Int,
    )

    companion object {
        private const val ACTION_RUN = "com.miband.ha.action.WIDGET_RUN"
        private const val ACTION_REFRESH = "com.miband.ha.action.WIDGET_REFRESH"
        private const val EXTRA_INDEX = "button_index"
        private const val DONE_HOLD_MS = 1500L
        private const val PENDING_GUARD_MS = 9500L

        private const val MAX_COLS = 4
        private const val MAX_ROWS = 6
        private const val MIN_COL_DP = 24    // 最小宽度（110dp）下也能排下 4 列
        private const val MIN_ROW_DP = 34
        private const val ROOT_PAD_DP = 12   // 根布局左右各 6dp
        private const val HEADER_DP = 24     // 标题栏 20dp + 下边距 4dp

        private const val PHASE_IDLE = 0
        private const val PHASE_BUSY = 1
        private const val PHASE_DONE = 2

        /** 全部尺寸对应的 Provider 类，刷新时逐个通知 */
        private val PROVIDERS: List<Class<out BaseHaWidgetProvider>> = listOf(
            HaWidget2x1::class.java,
            HaWidget4x1::class.java,
            HaWidget2x2::class.java,
            HaWidget4x2::class.java,
            HaWidget4x4::class.java,
        )

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val main = Handler(Looper.getMainLooper())
        private var refreshJob: Job? = null

        /** 各小组件上「执行中」与「执行成功」的按钮序号，允许同时执行多个按钮 */
        private val busyIndex = ConcurrentHashMap<Int, MutableSet<Int>>()
        private val doneIndex = ConcurrentHashMap<Int, MutableSet<Int>>()

        private fun runningOf(appWidgetId: Int): Set<Int> = busyIndex[appWidgetId] ?: emptySet()
        private fun finishedOf(appWidgetId: Int): Set<Int> = doneIndex[appWidgetId] ?: emptySet()

        private fun markBusy(appWidgetId: Int, index: Int) {
            busyIndex.getOrPut(appWidgetId) { ConcurrentHashMap.newKeySet() }.add(index)
            doneIndex[appWidgetId]?.remove(index)
        }

        private fun markDone(appWidgetId: Int, index: Int) {
            busyIndex[appWidgetId]?.remove(index)
            doneIndex.getOrPut(appWidgetId) { ConcurrentHashMap.newKeySet() }.add(index)
        }

        /** 顶部状态行文字，与手环端的顶部提示对应 */
        @Volatile
        private var statusText: String = ""

        /** 实体状态缓存：entityId -> state */
        @Volatile
        private var states: Map<String, String> = emptyMap()

        /** 保证广播的 PendingResult 只被结束一次。 */
        private class FinishOnce(private val inner: BroadcastReceiver.PendingResult) {
            private val closed = AtomicBoolean(false)
            fun finish() {
                if (closed.compareAndSet(false, true)) inner.finish()
            }
        }

        /** 按钮清单或 HA 配置变化后刷新全部小组件。 */
        fun requestUpdateAll(context: Context) {
            val app = context.applicationContext
            val mgr = AppWidgetManager.getInstance(app)
            for (cls in PROVIDERS) {
                val ids = mgr.getAppWidgetIds(ComponentName(app, cls))
                if (ids.isEmpty()) continue
                val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                app.sendBroadcast(intent.setComponent(ComponentName(app, cls)))
            }
        }

        private fun widgetIds(context: Context, cls: Class<*>): IntArray =
            AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, cls))

        private fun dp(context: Context, px: Int): Int =
            (px / context.resources.displayMetrics.density).toInt()

        /** 按小组件的实际宽高计算行列数。 */
        private fun computeGrid(context: Context, appWidgetId: Int): Grid {
            val opts: Bundle = runCatching {
                AppWidgetManager.getInstance(context).getAppWidgetOptions(appWidgetId)
            }.getOrNull() ?: Bundle()
            val portrait = context.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
            // 桌面框架约定：竖屏用 MIN_*、横屏用 MAX_*；混用会把单行小组件误判成多行
            val w = dp(
                context,
                opts.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH),
            ).takeIf { it > 0 } ?: 250
            val h = dp(
                context,
                opts.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT),
            ).takeIf { it > 0 } ?: 40
            val contentW = (w - ROOT_PAD_DP).coerceAtLeast(1)
            val contentH = (h - ROOT_PAD_DP).coerceAtLeast(1)
            val cols = (contentW / MIN_COL_DP).coerceIn(1, MAX_COLS)
            val showHeader = contentH - HEADER_DP >= 2 * MIN_ROW_DP
            val availH = (contentH - if (showHeader) HEADER_DP else 0).coerceAtLeast(MIN_ROW_DP)
            val rows = (availH / MIN_ROW_DP).coerceIn(1, MAX_ROWS)
            return Grid(cols, rows, showHeader, contentW / cols, availH / rows)
        }

        private fun isOn(b: BandButton): Boolean? {
            val spec = b.state ?: return null
            val cur = states[spec.entityId] ?: return null
            return cur == spec.onValue.ifBlank { "on" }
        }

        /** 渲染单个小组件（仅使用缓存，不做网络请求）。 */
        private fun render(context: Context, cls: Class<*>, appWidgetId: Int) {
            val app = context.applicationContext
            val grid = computeGrid(context, appWidgetId)
            val buttons = ConfigStore.getButtons()
            val cfg = ConfigStore.getHaConfig()
            val rv = RemoteViews(app.packageName, R.layout.widget)

            rv.setViewVisibility(R.id.widgetHeader, if (grid.showHeader) View.VISIBLE else View.GONE)
            rv.setTextViewText(R.id.widgetStatus, statusText)

            val openApp = PendingIntent.getActivity(
                app, appWidgetId * 1000 + 999,
                Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val refresh = PendingIntent.getBroadcast(
                app, appWidgetId * 1000 + 998,
                Intent(app, cls).setAction(ACTION_REFRESH),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            rv.setOnClickPendingIntent(R.id.widgetTitle, openApp)
            rv.setOnClickPendingIntent(R.id.widgetRefresh, refresh)

            val emptyMsg = when {
                !cfg.isReady -> app.getString(R.string.widget_empty_no_ha)
                buttons.isEmpty() -> app.getString(R.string.widget_empty_no_buttons)
                else -> null
            }
            if (emptyMsg != null) {
                rv.setViewVisibility(R.id.widgetRows, View.GONE)
                rv.setViewVisibility(R.id.widgetEmpty, View.VISIBLE)
                rv.setTextViewText(R.id.widgetEmptyText, emptyMsg)
                rv.setOnClickPendingIntent(R.id.widgetEmpty, openApp)
            } else {
                rv.setViewVisibility(R.id.widgetRows, View.VISIBLE)
                rv.setViewVisibility(R.id.widgetEmpty, View.GONE)
                rv.removeAllViews(R.id.widgetRows)

                val shown = minOf(grid.cols * grid.rows, buttons.size)
                val running = runningOf(appWidgetId)
                val finished = finishedOf(appWidgetId)
                val labelSp = when {
                    grid.colWidthDp >= 52 -> 12f
                    grid.colWidthDp >= 36 -> 11f
                    else -> 10f
                }
                val showStateLine = grid.rowHeightDp >= 36

                var index = 0
                while (index < shown) {
                    val row = RemoteViews(app.packageName, R.layout.widget_row)
                    for (col in 0 until grid.cols) {
                        if (index >= shown) {
                            // 末行不足时用透明占位，避免按钮被拉伸
                            val blank = RemoteViews(app.packageName, R.layout.widget_item)
                            blank.setViewVisibility(R.id.widgetItem, View.INVISIBLE)
                            row.addView(R.id.widgetRow, blank)
                            continue
                        }
                        row.addView(
                            R.id.widgetRow,
                            buildItem(app, cls, appWidgetId, index, buttons[index], running, finished, labelSp, showStateLine),
                        )
                        index++
                    }
                    rv.addView(R.id.widgetRows, row)
                }
            }

            AppWidgetManager.getInstance(app).updateAppWidget(appWidgetId, rv)
        }

        private fun buildItem(
            app: Context,
            cls: Class<*>,
            appWidgetId: Int,
            index: Int,
            b: BandButton,
            running: Set<Int>,
            finished: Set<Int>,
            labelSp: Float,
            showStateLine: Boolean,
        ): RemoteViews {
            val item = RemoteViews(app.packageName, R.layout.widget_item)
            val phase = when (index) {
                in running -> PHASE_BUSY
                in finished -> PHASE_DONE
                else -> PHASE_IDLE
            }
            val on = isOn(b) == true
            val (bg, inverse) = when (phase) {
                PHASE_BUSY -> R.drawable.bg_widget_btn_busy to true
                PHASE_DONE -> R.drawable.bg_widget_btn_done to true
                else -> (if (on) R.drawable.bg_widget_btn_on else R.drawable.bg_widget_btn_off) to false
            }
            item.setInt(R.id.widgetItem, "setBackgroundResource", bg)

            item.setTextViewText(R.id.widgetItemLabel, if (phase == PHASE_DONE) "✓ ${b.label}" else b.label)
            item.setTextColor(
                R.id.widgetItemLabel,
                app.getColor(if (inverse) R.color.widget_btn_text_inverse else R.color.widget_btn_text),
            )
            item.setTextViewTextSize(R.id.widgetItemLabel, TypedValue.COMPLEX_UNIT_SP, labelSp)

            // 执行中用「…」提示，替代原先会在按钮中间闪现的横向进度条
            val stateVisible = phase == PHASE_BUSY || (phase == PHASE_IDLE && showStateLine)
            item.setViewVisibility(R.id.widgetItemState, if (stateVisible) View.VISIBLE else View.GONE)
            if (stateVisible) {
                val text = when (phase) {
                    PHASE_BUSY -> "…"
                    else -> if (b.kind == "toggle") {
                        when (isOn(b)) {
                            true -> "开"
                            false -> "关"
                            null -> "…"
                        }
                    } else {
                        EntityCatalog.domainLabel(b.call.domain)
                    }
                }
                item.setTextViewText(R.id.widgetItemState, text)
                item.setTextColor(
                    R.id.widgetItemState,
                    app.getColor(if (phase == PHASE_BUSY) R.color.widget_btn_text_inverse else R.color.widget_btn_state),
                )
            }

            val intent = Intent(app, cls)
                .setAction(ACTION_RUN)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                .putExtra(EXTRA_INDEX, index)
            val pi = PendingIntent.getBroadcast(
                app, appWidgetId * 1000 + index, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            item.setOnClickPendingIntent(R.id.widgetItem, pi)
            return item
        }

        /** 重绘桌面上的全部小组件（所有尺寸）。 */
        private fun renderAll(context: Context) {
            val app = context.applicationContext
            for (cls in PROVIDERS) {
                for (id in widgetIds(app, cls)) render(app, cls, id)
            }
        }

        /** 拉取一次 HA 实体状态并重绘全部小组件。 */
        private fun refreshStates(context: Context) {
            val app = context.applicationContext
            val cfg = ConfigStore.getHaConfig()
            if (!cfg.isReady) return
            if (refreshJob?.isActive == true) return
            refreshJob = scope.launch {
                val fetched = runCatching { HaApi.fetchStates(cfg) }.getOrDefault(emptyList())
                states = fetched.associate { it.entityId to it.state }
                withContext(Dispatchers.Main) { renderAll(app) }
            }
        }

        private fun toast(context: Context, msg: String, long: Boolean = false) {
            main.post {
                runCatching {
                    Toast.makeText(
                        context.applicationContext, msg,
                        if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }

        private fun runButton(context: Context, cls: Class<*>, intent: Intent, raw: BroadcastReceiver.PendingResult?) {
            val app = context.applicationContext
            if (raw == null) return
            val pending = FinishOnce(raw)
            val started = SystemClock.elapsedRealtime()
            main.postDelayed({ pending.finish() }, PENDING_GUARD_MS)

            val appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)
            val index = intent.getIntExtra(EXTRA_INDEX, -1)
            val buttons = ConfigStore.getButtons()
            val b = buttons.getOrNull(index)
            val cfg = ConfigStore.getHaConfig()
            if (b == null || !cfg.isReady) {
                toast(app, app.getString(R.string.widget_unconfigured))
                pending.finish()
                return
            }
            // 同一按钮执行中时忽略重复点击
            if (index in runningOf(appWidgetId)) {
                pending.finish()
                return
            }
            markBusy(appWidgetId, index)
            val running = app.getString(R.string.widget_toast_running, b.label)
            statusText = running
            render(app, cls, appWidgetId)
            toast(app, running)
            LogStore.i("小组件", "点击按钮「${b.label}」→ ${b.call.domain}.${b.call.service}")

            scope.launch {
                val body = JSONObject().apply { for ((k, v) in b.call.serviceData) put(k, v) }.toString()
                val path = "/api/services/${b.call.domain}/${b.call.service}"
                val r = runCatching { HaApi.request(cfg.baseUrl, cfg.token, path, "POST", body) }
                    .getOrElse { HaApi.ApiResult(false, 0, "", it.message ?: "请求异常") }
                val ok = r.ok && r.status in 200..299
                val reason = r.error.ifBlank { "HTTP ${r.status}" }

                withContext(Dispatchers.Main) {
                    if (ok) markDone(appWidgetId, index) else busyIndex[appWidgetId]?.remove(index)
                    if (ok) {
                        b.state?.let { spec ->
                            // 先乐观翻转，随后再以 HA 实际状态为准
                            states = states + (
                                spec.entityId to if (isOn(b) == false) spec.onValue.ifBlank { "on" } else spec.offValue.ifBlank { "off" }
                                )
                        }
                        statusText = app.getString(R.string.widget_status_ok)
                    } else {
                        statusText = app.getString(R.string.widget_status_fail, reason)
                    }
                    renderAll(app)
                }
                if (ok) {
                    toast(app, app.getString(R.string.widget_toast_ok, b.label))
                    LogStore.i("小组件", "「${b.label}」执行成功")
                } else {
                    toast(app, app.getString(R.string.widget_toast_fail, reason), long = true)
                    LogStore.w("小组件", "「${b.label}」执行失败：$reason")
                }

                // 短暂保留成功样式后恢复默认，再拉取一次真实状态
                val hold = DONE_HOLD_MS - (SystemClock.elapsedRealtime() - started)
                if (ok && hold > 0) delay(hold)
                withContext(Dispatchers.Main) {
                    doneIndex[appWidgetId]?.remove(index)
                    if (runningOf(appWidgetId).isEmpty()) statusText = ""
                    renderAll(app)
                }
                pending.finish()
                if (ok) refreshStates(app)
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val cls = javaClass
        when (intent.action) {
            ACTION_RUN -> runButton(context, cls, intent, goAsync())
            AppWidgetManager.ACTION_APPWIDGET_UPDATE, ACTION_REFRESH -> {
                val raw = goAsync()
                if (raw == null) {
                    super.onReceive(context, intent)
                    return
                }
                val pending = FinishOnce(raw)
                main.postDelayed({ pending.finish() }, PENDING_GUARD_MS)
                if (intent.action == ACTION_REFRESH) {
                    onUpdate(context, AppWidgetManager.getInstance(context), widgetIds(context, cls))
                } else {
                    super.onReceive(context, intent)
                }
                // 等状态刷新结束再放行，避免进程在请求完成前被回收
                scope.launch {
                    refreshJob?.join()
                    pending.finish()
                }
            }
            else -> super.onReceive(context, intent)
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) render(context, javaClass, id)
        refreshStates(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        // 尺寸变化后按新的实际大小重新计算行列数
        render(context, javaClass, appWidgetId)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            busyIndex.remove(id)
            doneIndex.remove(id)
        }
    }
}

class HaWidget2x1 : BaseHaWidgetProvider()
class HaWidget4x1 : BaseHaWidgetProvider()
class HaWidget2x2 : BaseHaWidgetProvider()
class HaWidget4x2 : BaseHaWidgetProvider()
class HaWidget4x4 : BaseHaWidgetProvider()
