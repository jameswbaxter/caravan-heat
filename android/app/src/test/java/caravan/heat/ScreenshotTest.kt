package caravan.heat

import android.view.View as AndroidView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import caravan.heat.core.HeaterStatus
import caravan.heat.core.Settings
import caravan.heat.run.Event
import caravan.heat.run.Point
import caravan.heat.run.View
import caravan.heat.ui.HeatTheme
import caravan.heat.ui.History
import caravan.heat.ui.Window
import caravan.heat.ui.Notice
import caravan.heat.ui.Shell
import org.junit.Rule
import org.junit.Test

/** Renders the real screens with simulated data: scripts/update-doc-images.sh. */
class ScreenshotTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6.copy(softButtons = false), maxPercentDifference = 100.0)

    private val night: View by lazy {
        val r = Rig().until("2026-12-27T01:40")
        val on = r.switches
        View(
            r.now, r.core.settings, r.core.temp(r.now), r.core.reading, r.now - 40_000, HeaterStatus(true, 3, 1, 1, 12.8, 0), true, r.core.summary(r.now),
            points = r.temps.map { (t, c) -> Point(t, c, on.lastOrNull { it.first <= t }?.second ?: false) },
            events = r.log.reversed().mapIndexed { i, s -> Event(r.now - i * 25 * 60_000L, s) },
        )
    }

    private fun shot(dark: Boolean, v: View, tab: Int, notices: List<Notice> = emptyList()) =
        paparazzi.snapshot { Frame(dark) { Shell(v, notices, null, false, {}, { null }, {}, tab) } }

    @Composable private fun Frame(dark: Boolean, c: @Composable () -> Unit) = HeatTheme(dark, c)

    @Test fun heating() = shot(false, night, 0)
    /** Three days of history: a whole night, then one evening zoomed in. Not used in the docs. */
    private fun history(w: Window) {
        val r = Rig("2026-12-26T12:00", 15.0).apply { sleeps = true }.until("2026-12-29T09:00")
        val on = r.switches
        val points = r.awake.map { t -> Point(t, r.temps.first { it.first == t }.second, on.lastOrNull { it.first <= t }?.second ?: false) }
        paparazzi.snapshot { Frame(false) { Column(Modifier.padding(20.dp)) { History(points, r.core.settings, r.now, w) } } }
    }

    @Test fun historyDays() = history(Window(3 * 86_400_000L))
    @Test fun historyZoomed() = history(Window(5 * 3_600_000L, ts("2026-12-28T01:00")))

    @Test fun dark() = shot(true, night.copy(paused = true, summary = "Paused after a manual change", lockout = "Battery fell to 10.1 V while lighting"), 0)
    @Test fun settings() = shot(false, night, 1)
    /** The widget on a home screen, while heating. */
    @Test fun widget() {
        val d = paparazzi.context.resources.displayMetrics.density
        fun px(dp: Int) = (dp * d).toInt()
        val w = paparazzi.inflate<AndroidView>(R.layout.widget)
        w.findViewById<TextView>(R.id.temp).text = "${night.temp}°"
        w.findViewById<TextView>(R.id.summary).text = night.summary
        w.findViewById<TextView>(R.id.time).text = "Read at 01:39"
        w.findViewById<AndroidView>(R.id.off).visibility = AndroidView.VISIBLE
        w.layoutParams = LinearLayout.LayoutParams(px(376), px(84))
        val home = LinearLayout(paparazzi.context).apply { setPadding(px(18), px(24), px(18), px(24)); setBackgroundColor(0xFF3A2A24.toInt()); addView(w) }
        home.layoutParams = android.view.ViewGroup.LayoutParams(px(412), px(132))
        paparazzi.snapshot(home)
    }

    @Test fun first() = shot(false, View(settings = Settings(), summary = "Choose your heater and thermometer"), 0,
        listOf(Notice("Android may stop this app overnight. Allow it to run without battery limits.", "Allow") {}))
}
