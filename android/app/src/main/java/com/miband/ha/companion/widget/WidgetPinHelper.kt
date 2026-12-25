package com.miband.ha.companion.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import com.miband.ha.companion.R

/** 桌面小组件快捷添加：供 App 内按钮直接请求桌面添加指定尺寸的小组件。 */
object WidgetPinHelper {

    data class Size(
        val labelRes: Int,
        val descRes: Int,
        val provider: Class<out BaseHaWidgetProvider>,
    )

    val SIZES: List<Size> = listOf(
        Size(R.string.widget_2x1_label, R.string.widget_2x1_desc, HaWidget2x1::class.java),
        Size(R.string.widget_4x1_label, R.string.widget_4x1_desc, HaWidget4x1::class.java),
        Size(R.string.widget_2x2_label, R.string.widget_2x2_desc, HaWidget2x2::class.java),
        Size(R.string.widget_4x2_label, R.string.widget_4x2_desc, HaWidget4x2::class.java),
        Size(R.string.widget_4x4_label, R.string.widget_4x4_desc, HaWidget4x4::class.java),
    )

    /** 返回桌面是否接受了添加请求；不支持时应回退到手动添加指引。 */
    fun pin(context: Context, provider: Class<*>): Boolean =
        runCatching {
            AppWidgetManager.getInstance(context).requestPinAppWidget(
                ComponentName(context, provider),
                null,
                null,
            )
        }.getOrDefault(false)
}
