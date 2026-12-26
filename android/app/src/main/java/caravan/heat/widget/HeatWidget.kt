package caravan.heat.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.view.View as V
import android.widget.RemoteViews
import caravan.heat.R
import caravan.heat.run.Heat
import caravan.heat.run.Notices
import caravan.heat.run.View
import java.text.DateFormat
import java.util.Date

class HeatWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        manager.updateAppWidget(ids, render(context, Heat.get(context).view.value))

    companion object {
        fun update(context: Context, v: View) {
            val m = AppWidgetManager.getInstance(context) ?: return
            val ids = m.getAppWidgetIds(ComponentName(context, HeatWidget::class.java))
            if (ids.isNotEmpty()) m.updateAppWidget(ids, render(context, v))
        }

        fun render(context: Context, v: View) = RemoteViews(context.packageName, R.layout.widget).apply {
            setTextViewText(R.id.temp, v.temp?.let { "$it°" } ?: "–")
            setTextViewText(R.id.summary, v.summary)
            setTextViewText(R.id.time, if (v.readingAt > 0) "Read at ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(v.readingAt))}" else "Not read yet")
            setViewVisibility(R.id.off, if (v.expectedOn) V.VISIBLE else V.GONE)
            setOnClickPendingIntent(R.id.root, Notices.open(context))
            setOnClickPendingIntent(R.id.off, Notices.off(context))
        }
    }
}
