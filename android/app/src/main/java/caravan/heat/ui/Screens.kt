package caravan.heat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import caravan.heat.R
import caravan.heat.ble.Found
import caravan.heat.ble.Radio
import caravan.heat.core.Action
import caravan.heat.core.NUMBERS
import caravan.heat.core.Period
import caravan.heat.core.Schedule
import caravan.heat.core.Settings
import caravan.heat.run.View
import java.text.SimpleDateFormat
import java.time.LocalTime
import java.util.Date
import java.util.Locale

class Notice(val text: String, val button: String?, val action: () -> Unit)

private val Light = lightColorScheme(
    primary = Color(0xFFC4401C), onPrimary = Color.White, background = Color.White, surface = Color.White, onBackground = Color(0xFF1B1F20),
    onSurface = Color(0xFF1B1F20), onSurfaceVariant = Color(0xFF5B6365), surfaceVariant = Color(0xFFF1F3F2), outline = Color(0xFF8B9496),
    outlineVariant = Color(0xFFD5D9D8), secondaryContainer = Color(0xFFFBD9CB), onSecondaryContainer = Color(0xFF4A1808),
    surfaceContainer = Color(0xFFF1F3F2), surfaceContainerHigh = Color(0xFFF1F3F2),
)
private val Dark = darkColorScheme(
    primary = Color(0xFFFF8A5C), onPrimary = Color(0xFF2A0F05), background = Color(0xFF17191A), surface = Color(0xFF17191A), onBackground = Color(0xFFEEF0EE),
    onSurface = Color(0xFFEEF0EE), onSurfaceVariant = Color(0xFFA6AEAE), surfaceVariant = Color(0xFF232728), outline = Color(0xFF7F898A),
    outlineVariant = Color(0xFF3A4041), secondaryContainer = Color(0xFF5A2C1D), onSecondaryContainer = Color(0xFFFFE3D8),
    surfaceContainer = Color(0xFF232728), surfaceContainerHigh = Color(0xFF232728),
)

@Composable
fun HeatTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) =
    MaterialTheme(if (dark) Dark else Light) { Surface(color = MaterialTheme.colorScheme.background, content = content) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Shell(
    v: View, notices: List<Notice>, found: List<Found>?, finding: Boolean,
    act: (Action) -> Unit, change: (Settings) -> String?, find: () -> Unit, start: Int = 0,
) {
    var tab by rememberSaveable { mutableIntStateOf(start) }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
            if (tab == 0) HeatScreen(v, notices, act, { change(v.settings.copy(enabled = it)) }, { tab = 1 })
            else SettingsScreen(v.settings, found, finding, change, find)
        }
        if (!WindowInsets.isImeVisible) NavigationBar {
            listOf("Heat" to R.drawable.ic_flame, "Settings" to R.drawable.ic_sliders).forEachIndexed { i, (name, icon) ->
                NavigationBarItem(tab == i, { tab = i }, { Icon(painterResource(icon), null, Modifier.size(24.dp)) }, label = { Text(name) })
            }
        }
    }
}

private fun clock(at: Long) = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))

@Composable
internal fun Dim(text: String, modifier: Modifier = Modifier) = Text(text, modifier, MaterialTheme.colorScheme.onSurfaceVariant, 14.sp)

@Composable
private fun Head(text: String) = Text(text, Modifier.padding(top = 28.dp, bottom = 6.dp), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)

@Composable
private fun Box2(text: String, button: String?, action: () -> Unit) = Column(
    Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.secondaryContainer).padding(14.dp),
) {
    Text(text, color = MaterialTheme.colorScheme.onSecondaryContainer)
    if (button != null) OutlinedButton(action, Modifier.padding(top = 6.dp)) { Text(button, color = MaterialTheme.colorScheme.onSecondaryContainer) }
}

@Composable
fun HeatScreen(v: View, notices: List<Notice>, act: (Action) -> Unit, enable: (Boolean) -> Unit, setUp: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
        Text(v.temp?.let { "$it°" } ?: "–", Modifier.padding(top = 12.dp), fontSize = 88.sp, lineHeight = 92.sp, fontWeight = FontWeight.Medium, letterSpacing = (-3).sp)
        Text(v.summary, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
        val h = v.heater
        val steps = listOf("off", "checking itself", "lighting", "heating", "cooling down", "on standby", "ventilating")
        Dim(
            listOfNotNull(
                when {
                    !v.settings.hasDevices -> null
                    h == null -> "Heater not reachable"
                    else -> "Heater ${steps.getOrElse(h.step) { "at step ${h.step}" }}" + if (h.volts > 0) ", ${h.volts} V" else ""
                },
                if (v.readingAt > 0) "thermometer read at ${clock(v.readingAt)}" else null,
            ).joinToString("; "),
            Modifier.padding(top = 4.dp),
        )
        for (n in notices) Box2(n.text, n.button, n.action)
        if (!v.settings.hasDevices) {
            Button(setUp, Modifier.padding(top = 16.dp)) { Text("Set up devices") }
            return@Column
        }
        v.lockout?.let { Box2("$it. The heater won't start automatically.", "Clear and allow starts") { act(Action.CLEAR) } }
        Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Automatic heating", fontWeight = FontWeight.SemiBold)
                Dim(
                    Schedule.end(v.settings.schedule, v.now)?.let { "Scheduled until ${clock(it)}" }
                        ?: Schedule.nextStart(v.settings.schedule, v.now)?.let { "Next period ${SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(Date(it))}" }
                        ?: "Nothing scheduled",
                )
            }
            Switch(v.settings.enabled, enable, Modifier.semantics { contentDescription = "Automatic heating" })
        }
        if (v.paused) Button({ act(Action.RESUME) }, Modifier.fillMaxWidth().padding(top = 10.dp)) { Text("Back to automatic") }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), Arrangement.spacedBy(10.dp)) {
            OutlinedButton({ act(Action.ON) }, Modifier.weight(1f).heightIn(48.dp)) { Text("Turn on") }
            OutlinedButton({ act(Action.OFF) }, Modifier.weight(1f).heightIn(48.dp)) { Text("Turn off") }
        }
        Dim("These buttons, or switching the heater by hand, pause automatic heating. While paused, the app won't turn the heater off for you.", Modifier.padding(top = 8.dp))
        Head("History")
        History(v.points, v.settings, v.now)
        Head("Activity")
        if (v.events.isEmpty()) Dim("Nothing yet")
        var all by rememberSaveable { mutableStateOf(false) }
        for (e in v.events.take(if (all) 40 else 6)) Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Dim(SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(e.at)), Modifier.width(104.dp))
            Text(e.text, Modifier.weight(1f), fontSize = 15.sp)
        }
        if (v.events.size > 6) TextButton({ all = !all }) { Text(if (all) "Show less" else "Show more") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(saved: Settings, found: List<Found>?, finding: Boolean, change: (Settings) -> String?, find: () -> Unit) {
    // The switch on the Heat tab is saved on its own, so it isn't part of this draft.
    val base = saved.copy(enabled = false)
    var draft by remember(base) { mutableStateOf(base) }
    var texts by remember(base) { mutableStateOf(NUMBERS.associate { it.key to Settings.show(it.get(base)) }) }
    var message by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf<Pair<Int, Boolean>?>(null) }
    val typed = NUMBERS.fold(draft) { s, n -> texts[n.key]!!.replace(',', '.').toDoubleOrNull()?.let { n.set(s, it) } ?: s }
    val broken = NUMBERS.firstOrNull { n -> texts[n.key]!!.replace(',', '.').toDoubleOrNull().let { it == null || n.whole && it % 1.0 != 0.0 } }
    val dirty = typed != base || broken != null
    val focus = LocalFocusManager.current

    fun period(i: Int, p: Period) { draft = draft.copy(schedule = draft.schedule.toMutableList().also { it[i] = p }) }

    Column(Modifier.fillMaxSize().imePadding()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Head("Schedule")
            Dim("Automatic heating only runs in these periods. Days are the days a period starts.")
            draft.schedule.forEachIndexed { i, p ->
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    OutlinedButton({ picking = i to true }) { Text("${p.start}") }
                    Text("to")
                    OutlinedButton({ picking = i to false }) { Text("${p.end}") }
                    if (p.end <= p.start) Dim("next day")
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), Arrangement.spacedBy(4.dp)) {
                    listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su").forEachIndexed { d, name ->
                        val on = d in p.days
                        Surface(
                            { period(i, p.copy(days = if (on) p.days - d else p.days + d)) }, Modifier.weight(1f).height(44.dp).semantics { selected = on }, shape = RoundedCornerShape(10.dp),
                            color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        ) { Box(contentAlignment = Alignment.Center) { Text(name, fontSize = 14.sp) } }
                    }
                }
                TextButton({ draft = draft.copy(schedule = draft.schedule.filterIndexed { n, _ -> n != i }) }) { Text("Remove period") }
                HorizontalDivider()
            }
            TextButton({ draft = draft.copy(schedule = draft.schedule + Period(LocalTime.of(20, 0), LocalTime.of(7, 0), (0..6).toSet())) }) { Text("Add a period") }
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("After a manual change, go back to automatic at the next scheduled start", Modifier.weight(1f).padding(end = 12.dp))
                Switch(draft.resumeNextWindow, { draft = draft.copy(resumeNextWindow = it) })
            }
            for (group in listOf("Temperature", "Timing", "Heater", "Safety", "Devices")) {
                Head(group)
                if (group == "Devices") {
                    Device("Heater", draft.heaterAddr, found?.filter { Radio.isHeater(it.name) }) { draft = draft.copy(heaterAddr = it) }
                    Device("Thermometer", draft.goveeAddr, found?.filter { Radio.isThermometer(it.name) }) { draft = draft.copy(goveeAddr = it) }
                    OutlinedButton(find, Modifier.padding(vertical = 8.dp), enabled = !finding) { Text(if (finding) "Looking…" else "Find devices nearby") }
                    Dim("Close the Govee and AirHeaterBLE apps first. Each device talks to one app at a time.")
                }
                for (n in NUMBERS.filter { it.group == group }) Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(n.label, Modifier.weight(1f).padding(end = 12.dp))
                    OutlinedTextField(
                        texts[n.key]!!, { texts = texts + (n.key to it) }, Modifier.width(116.dp).semantics { contentDescription = n.label }, singleLine = true, isError = n == broken,
                        suffix = if (n.unit.isEmpty()) null else ({ Text(n.unit) }),
                        keyboardOptions = KeyboardOptions(keyboardType = if (n.whole) KeyboardType.Number else KeyboardType.Decimal),
                    )
                }
            }
        }
        if (dirty) Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 20.dp, vertical = 10.dp)) {
            message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button({
                    message = if (broken != null) "${broken.label}: enter a ${if (broken.whole) "whole " else ""}number" else change(typed.copy(enabled = saved.enabled))
                    if (message == null) focus.clearFocus()     // closes the keyboard, which brings the tabs back
                }) { Text("Save") }
                TextButton({ draft = base; texts = NUMBERS.associate { it.key to Settings.show(it.get(base)) }; message = null; focus.clearFocus() }) { Text("Undo changes") }
            }
        }
    }
    picking?.let { (i, start) ->
        val p = draft.schedule.getOrNull(i) ?: return@let
        val t = if (start) p.start else p.end
        val time = rememberTimePickerState(t.hour, t.minute, true)
        AlertDialog(
            { picking = null },
            { TextButton({ LocalTime.of(time.hour, time.minute).let { period(i, if (start) p.copy(start = it) else p.copy(end = it)) }; picking = null }) { Text("Set") } },
            dismissButton = { TextButton({ picking = null }) { Text("Cancel") } },
            title = { Text(if (start) "Start" else "End") }, text = { TimeInput(time) },
        )
    }
}

@Composable
private fun Device(label: String, address: String, choices: List<Found>?, pick: (String) -> Unit) {
    OutlinedTextField(address, { pick(it.trim().uppercase()) }, Modifier.fillMaxWidth().padding(vertical = 4.dp), label = { Text("$label address") }, singleLine = true)
    if (choices?.isEmpty() == true) Dim("No ${label.lowercase()} found nearby")
    choices?.filter { it.address != address }?.forEach { f -> TextButton({ pick(f.address) }) { Text("Use ${f.name}") } }
}
