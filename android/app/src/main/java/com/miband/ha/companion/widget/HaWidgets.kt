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
 * - 按桌面格数排布（1 格 = 1 个按钮）：2×1 显示 2 个、4×1 显示 4 个、2×2 显示 4 个、4×2 显示 8 个、4×4 显示 16 个；
 *   长按拖动边缘改变大小后按钮数会自动增减；单行时仅开关类显示「开 / 关」，隐藏按钮/脚本描述；
 * - 点击后按钮进入「执行中」（蓝色 + “…”，至少 300ms），打开或普通动作成功后短暂显示绿色 ✓，
 *   关闭动作显示中性灰 ✓，避免与「已打开」混淆。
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
        private const val BUSY_MIN_MS = 300L   // 保证按下后的蓝色执行态至少可见 300ms
        private const val DONE_HOLD_MS = 1500L
        private const val PENDING_GUARD_MS = 9500L

        private const val MAX_COLS = 4
        private const val MAX_ROWS = 6
        private const val CELL_DP = 70       // Android 桌面单个格子的标准宽度：minWidth = 格数 * 70 - 30
        private const val CELL_GAP_DP = 30
        private const val ROOT_PAD_DP = 12   // 根布局左右各 6dp
        private const val HEADER_DP = 24     // 标题栏 20dp + 下边距 4dp

        private const val PHASE_IDLE = 0
        private const val PHASE_BUSY = 1
        private const val PHASE_DONE = 2
        private const val PHASE_DONE_OFF = 3

        /** 全部尺寸对应的 Provider 类，刷新时逐个通知 */
        private val PROVIDERS: List<Class<out BaseHaWidgetProvider>> = listOf(
            HaWidget2x1::class.java,
            HaWidget4x1::class.java,
            HaWidget2x2::class.java,
            HaWidget4x2::class.java,
            HaWidget4x4::class.java,
        )

        /** 各尺寸声明的默认格数：1 个桌面格子 = 1 个按钮 */
        private val DEFAULT_GRID: Map<Class<*>, Pair<Int, Int>> = mapOf(
            HaWidget2x1::class.java to (2 to 1),
            HaWidget4x1::class.java to (4 to 1),
            HaWidget2x2::class.java to (2 to 2),
            HaWidget4x2::class.java to (4 to 2),
            HaWidget4x4::class.java to (4 to 4),
        )

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val main = Handler(Looper.getMainLooper())
        private var refreshJob: Job? = null

        /** 各小组件上「执行中」与「执行成功」的按钮序号，允许同时执行多个按钮 */
        private val busyIndex = ConcurrentHashMap<Int, MutableSet<Int>>()
        private val doneIndex = ConcurrentHashMap<Int, MutableSet<Int>>()
        private val doneOffIndex = ConcurrentHashMap<Int, MutableSet<Int>>()

        private fun runningOf(appWidgetId: Int): Set<Int> = busyIndex[appWidgetId] ?: emptySet()
        private fun finishedOf(appWidgetId: Int): Set<Int> = doneIndex[appWidgetId] ?: emptySet()
        private fun finishedOffOf(appWidgetId: Int): Set<Int> = doneOffIndex[appWidgetId] ?: emptySet()

        private fun markBusy(appWidgetId: Int, index: Int) {
            busyIndex.getOrPut(appWidgetId) { ConcurrentHashMap.newKeySet() }.add(index)
            doneIndex[appWidgetId]?.remove(index)
            doneOffIndex[appWidgetId]?.remove(index)
        }

        private fun markDone(appWidgetId: Int, index: Int, off: Boolean = false) {
            busyIndex[appWidgetId]?.remove(index)
            doneIndex.getOrPut(appWidgetId) { ConcurrentHashMap.newKeySet() }.add(index)
            if (off) {
                doneOffIndex.getOrPut(appWidgetId) { ConcurrentHashMap.newKeySet() }.add(index)
            } else {
                doneOffIndex[appWidgetId]?.remove(index)
            }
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

        private fun cellsOf(sizeDp: Int): Int = (sizeDp + CELL_GAP_DP) / CELL_DP

        /** 按桌面格数计算行列：默认 1 格 = 1 个按钮，拖动改变大小时同步增减。 */
        private fun computeGrid(context: Context, cls: Class<*>, appWidgetId: Int): Grid {
            val (defCols, defRows) = DEFAULT_GRID[cls] ?: (2 to 1)
            val minW = defCols * CELL_DP - CELL_GAP_DP
            val minH = defRows * CELL_DP - CELL_GAP_DP
            val opts: Bundle = runCatching {
                AppWidgetManager.getInstance(context).getAppWidgetOptions(appWidgetId)
            }.getOrNull() ?: Bundle()
            val portrait = context.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
            // 桌面框架约定：竖屏用 MIN_*、横屏用 MAX_*；部分桌面会返回偏小的最小可缩放值，低于声明尺寸则回退
            val rawW = dp(
                context,
                opts.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH),
            ).takeIf { it > 0 } ?: minW
            val rawH = dp(
                context,
                opts.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT),
            ).takeIf { it > 0 } ?: minH
            val w = if (rawW >= minW * 0.75f) rawW else minW
            val h = if (rawH >= minH * 0.75f) rawH else minH
            val cols = cellsOf(w).coerceIn(1, MAX_COLS)
            val rows = cellsOf(h).coerceIn(1, MAX_ROWS)
            val showHeader = rows >= 2
            val contentW = (w - ROOT_PAD_DP).coerceAtLeast(1)
            val contentH = (h - if (showHeader) HEADER_DP else 0).coerceAtLeast(1)
            return Grid(cols, rows, showHeader, contentW / cols, contentH / rows)
        }

        private fun isOn(b: BandButton): Boolean? {
            val spec = b.state ?: return null
            val cur = states[spec.entityId] ?: return null
            return cur == spec.onValue.ifBlank { "on" }
        }

        /** 渲染单个小组件（仅使用缓存，不做网络请求）。 */
        private fun render(context: Context, cls: Class<*>, appWidgetId: Int) {
            val app = context.applicationContext
            val grid = computeGrid(context, cls, appWidgetId)
            val buttons = ConfigStore.getWidgetButtons()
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
                val finishedOff = finishedOffOf(appWidgetId)
                // 单行空间有限：开关仍显示「开 / 关」，普通按钮与脚本不显示描述
                val compact = grid.rows == 1
                val labelSp = when {
                    compact -> 10f
                    grid.colWidthDp >= 52 -> 12f
                    else -> 11f
                }
                val stateSp = if (compact) 9f else 10f
                val showDescLine = !compact && grid.rowHeightDp >= 36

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
                            buildItem(app, cls, appWidgetId, index, buttons[index], running, finished, finishedOff, labelSp, stateSp, showDescLine),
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
            finishedOff: Set<Int>,
            labelSp: Float,
            stateSp: Float,
            showDescLine: Boolean,
        ): RemoteViews {
            val item = RemoteViews(app.packageName, R.layout.widget_item)
            val phase = when (index) {
                in running -> PHASE_BUSY
                in finished -> if (index in finishedOff) PHASE_DONE_OFF else PHASE_DONE
                else -> PHASE_IDLE
            }
            val on = isOn(b) == true
            val (bg, inverse) = when (phase) {
                PHASE_BUSY -> R.drawable.bg_widget_btn_busy to true
                PHASE_DONE -> R.drawable.bg_widget_btn_done to true
                PHASE_DONE_OFF -> R.drawable.bg_widget_btn_done_off to true
                else -> (if (on) R.drawable.bg_widget_btn_on else R.drawable.bg_widget_btn_off) to false
            }
            item.setInt(R.id.widgetItem, "setBackgroundResource", bg)

            val done = phase == PHASE_DONE || phase == PHASE_DONE_OFF
            item.setTextViewText(R.id.widgetItemLabel, if (done) "✓ ${b.label}" else b.label)
            item.setTextColor(
                R.id.widgetItemLabel,
                app.getColor(if (inverse) R.color.widget_btn_text_inverse else R.color.widget_btn_text),
            )
            item.setTextViewTextSize(R.id.widgetItemLabel, TypedValue.COMPLEX_UNIT_SP, labelSp)

            // 执行中用「…」提示，替代原先会在按钮中间闪现的横向进度条
            // 单行时开关类始终显示开/关状态，普通按钮/脚本的描述则隐藏
            val showToggleState = b.kind == "toggle" || showDescLine
            val stateVisible = phase == PHASE_BUSY || (phase == PHASE_IDLE && showToggleState)
            item.setViewVisibility(R.id.widgetItemState, if (stateVisible) View.VISIBLE else View.GONE)
            item.setTextViewTextSize(R.id.widgetItemState, TypedValue.COMPLEX_UNIT_SP, stateSp)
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
            val buttons = ConfigStore.getWidgetButtons()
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
            val wasOn = isOn(b)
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
                // 关闭类操作用中性灰 ✓（区别于打开成功的绿色），先等待最短执行态时长
                val turnedOff = ok && b.state != null && wasOn != false
                val busyRemain = BUSY_MIN_MS - (SystemClock.elapsedRealtime() - started)
                if (busyRemain > 0) delay(busyRemain)

                withContext(Dispatchers.Main) {
                    if (ok) {
                        b.state?.let { spec ->
                            // 先乐观翻转，随后再以 HA 实际状态为准
                            states = states + (
                                spec.entityId to if (wasOn == false) spec.onValue.ifBlank { "on" } else spec.offValue.ifBlank { "off" }
                                )
                        }
                        markDone(appWidgetId, index, off = turnedOff)
                        statusText = app.getString(R.string.widget_status_ok)
                    } else {
                        busyIndex[appWidgetId]?.remove(index)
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
                    doneOffIndex[appWidgetId]?.remove(index)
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
            doneOffIndex.remove(id)
        }
    }
}

class HaWidget2x1 : BaseHaWidgetProvider()
class HaWidget4x1 : BaseHaWidgetProvider()
class HaWidget2x2 : BaseHaWidgetProvider()
class HaWidget4x2 : BaseHaWidgetProvider()
class HaWidget4x4 : BaseHaWidgetProvider()
