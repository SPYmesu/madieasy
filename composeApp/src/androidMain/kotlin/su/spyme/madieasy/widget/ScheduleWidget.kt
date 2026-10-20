package su.spyme.madieasy.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import su.spyme.madieasy.MainActivity
import su.spyme.madieasy.analytics.extraOf
import su.spyme.madieasy.data.model.CustomThemeColors
import su.spyme.madieasy.di.AppDependencies

/**
 * Приёмник виджета. Имя класса не менять: по нему лаунчер находит уже
 * поставленные виджеты.
 */
class ScheduleWidget : GlanceAppWidgetReceiver() {

    override val glanceAppWidget: GlanceAppWidget = ScheduleGlanceWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        reportWidgetUpdate("onUpdate", appWidgetIds.size)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_REFRESH) return super.onReceive(context, intent)
        val pending = goAsync()
        scope.launch {
            try {
                reload(context)
                ScheduleGlanceWidget().updateAll(context)
                reportWidgetUpdate("manual", 0)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_REFRESH = "su.spyme.madieasy.WIDGET_REFRESH"

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** Последний снимок; содержимое виджета подписано на него. */
        internal val snapshot = MutableStateFlow<WidgetSnapshot?>(null)

        // requestUpdate дёргается из нескольких мест за один пользова-
        // тельский экшен: refreshWeekTypeInBackground, конец
        // refreshFromNetwork, любой ручной refresh. Виджету хватает
        // одной перерисовки — поэтому схлопываем пачку вызовов в один
        // broadcast через секунду после последнего вызова: последний
        // (например, вторая смена темы подряд) не теряется.
        private var pending: Job? = null

        @Synchronized
        fun requestUpdate(context: Context) {
            pending?.cancel()
            pending = scope.launch {
                delay(1_000)
                context.sendBroadcast(Intent(context, ScheduleWidget::class.java).setAction(ACTION_REFRESH))
            }
        }

        /**
         * Пересобирает снимок и ставит будильник на следующую его запись —
         * момент, когда картинка поменяется (начало/конец пары, полночь).
         * RemoteViews сам себя не перерисовывает, а updatePeriodMillis
         * батчится и плавает в Doze — поэтому точный будильник.
         */
        internal suspend fun reload(context: Context): WidgetSnapshot {
            val s = runCatching { loadWidgetSnapshot() }.getOrElse { snapshot.value ?: throw it }
            snapshot.value = s
            runCatching { armAlarm(context, s.entries.getOrNull(1)?.at ?: nextMidnightMillis()) }
            return s
        }

        private fun reportWidgetUpdate(trigger: String, count: Int) {
            runCatching {
                AppDependencies.analytics.event(
                    name = "widget_updated",
                    extra = extraOf("trigger" to trigger, "outcome" to "ok", "count" to count),
                )
            }
        }

        private fun nextMidnightMillis(): Long {
            val tz = su.spyme.madieasy.data.model.MadiTimeZone
            val tomorrow = Clock.System.now().toLocalDateTime(tz).date.plus(1, DateTimeUnit.DAY)
            return tomorrow.atStartOfDayIn(tz).toEpochMilliseconds() + 60_000
        }

        private fun armAlarm(context: Context, atMillis: Long) {
            // +5 с: будильник на самой границе иногда срабатывает на минуту раньше неё.
            val trigger = atMillis + 5_000
            val pi = PendingIntent.getBroadcast(
                context, 9999, Intent(context, ScheduleWidget::class.java).setAction(ACTION_REFRESH),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarm.canScheduleExactAlarms()
            try {
                if (canExact) alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
                else alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
            } catch (_: SecurityException) {
                alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
            }
        }
    }
}

class ScheduleGlanceWidget : GlanceAppWidget() {

    // Glance сам выбирает самый крупный из размеров, что влезает, и отдаёт
    // его в LocalSize; раскладку по нему выбирает WidgetContent. Высота 90 —
    // одна клетка (у Samsung 100 dp, запас на лаунчеры пониже): пара в фокусе без «Далее».
    override val sizeMode = SizeMode.Responsive(
        setOf(
            DpSize(110.dp, 48.dp), DpSize(250.dp, 48.dp),
            DpSize(110.dp, 90.dp), DpSize(250.dp, 90.dp),
            DpSize(110.dp, 140.dp), DpSize(250.dp, 140.dp),
            DpSize(110.dp, 220.dp), DpSize(250.dp, 220.dp),
        )
    )

    // Своё состояние Glance не нужно: всё лежит в снимке. Без этого Glance
    // заводит DataStore на каждый виджет и падает на «multiple DataStores».
    override val stateDefinition = null

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        ScheduleWidget.reload(context)
        provideContent {
            val s by ScheduleWidget.snapshot.collectAsState()
            s?.let { WidgetContent(it) }
        }
    }
}

/** Цвета палитры приложения; при теме «Системная» день и ночь различаются. */
private class Palette(private val s: WidgetSnapshot) {
    private fun of(role: (CustomThemeColors) -> Long) =
        ColorProvider(day = Color(role(s.light)), night = Color(role(s.dark)))

    val background = of { it.surface }
    val text = of { it.onSurface }
    val muted = of { it.onSurfaceVariant }
    val accent = of { it.primary }
    val room = of { it.secondary }
    val highlight = of { it.primaryContainer }
    val line = of { it.outline }
    val onHighlight = of { it.onPrimaryContainer }
}

@Composable
private fun WidgetContent(s: WidgetSnapshot) {
    val p = Palette(s)
    val e = s.entries.first()
    val size = LocalSize.current
    val compact = size.height < 90.dp
    // Одна клетка: всё в одну строку на поле, плотнее отступы.
    val short = size.height < 140.dp
    val narrow = size.width < 180.dp
    Column(
        modifier = GlanceModifier.fillMaxSize()
            .appWidgetBackground()
            .background(p.background)
            .cornerRadius(20.dp)
            .padding(horizontal = 14.dp, vertical = if (compact) 6.dp else if (short) 8.dp else 12.dp)
            .clickable(actionStartActivity<MainActivity>()),
        verticalAlignment = if (compact) Alignment.CenterVertically else Alignment.Top,
    ) {
        when {
            compact -> OneLine(s, e, p)
            e.message != null -> {
                Header(s, e, p, narrow, short)
                Message(e, p, narrow, short)
            }
            size.height < 200.dp -> {
                Header(s, e, p, narrow, short)
                Spacer(GlanceModifier.height(if (short) 2.dp else 6.dp))
                // Пара в фокусе крупно; если шире квадрата и выше клетки — следующая одной строкой под ней.
                LessonBlock(e.lessons[e.focus], label(s, e, e.focus), p, narrow, short)
                e.lessons.getOrNull(e.focus + 1)?.takeIf { !narrow && !short }?.let {
                    Spacer(GlanceModifier.height(8.dp))
                    LessonLine(it, label(s, e, e.focus + 1), p)
                }
            }
            else -> {
                Header(s, e, p, narrow, short)
                Spacer(GlanceModifier.height(6.dp))
                // Весь день. Список всегда открывается сверху, а прокрутить его
                // к текущей паре Glance не даёт — поэтому сверху текущая и
                // следующие, а прошедшие под разделителем внизу. null — разделитель.
                val past = if (e.day.isEmpty()) e.focus else 0
                val order = (past until e.lessons.size) + (if (past > 0) listOf(null) + (0 until past) else emptyList())
                LazyColumn {
                    items(order) { i ->
                        if (i == null) {
                            PastDivider(s.pastLabel, p)
                        } else {
                            Column(GlanceModifier.fillMaxWidth().padding(bottom = 6.dp)) {
                                DayRow(e.lessons[i], label(s, e, i), past = i < past, focused = i == e.focus, p = p)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** «Сейчас» / «Далее» — только для сегодняшних пар; у завтрашних день в шапке. */
private fun label(s: WidgetSnapshot, e: WidgetEntry, index: Int): String = when {
    e.day.isNotEmpty() -> ""
    index == e.focus -> if (e.ongoing) s.nowLabel else s.nextLabel
    index == e.focus + 1 && e.ongoing -> s.nextLabel
    else -> ""
}

private val transparent = ColorProvider(Color.Transparent)

private fun style(color: ColorProvider, size: TextUnit, bold: Boolean = false) =
    TextStyle(color = color, fontSize = size, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)

@Composable
private fun Header(s: WidgetSnapshot, e: WidgetEntry, p: Palette, narrow: Boolean, short: Boolean) {
    val subtitle = listOf(e.day, e.week).filter { it.isNotEmpty() }.joinToString(" · ")
    // В узком виджете день и неделя уходят второй строкой, иначе съедают имя группы.
    if (narrow && !short) {
        Text(s.group, style = style(p.accent, 13.sp, bold = true), maxLines = 1)
        if (subtitle.isNotEmpty()) Text(subtitle, style = style(p.muted, 11.sp), maxLines = 1)
        return
    }
    // В узком в одну клетку второй строки нет: рядом с группой только день —
    // без него завтрашнюю пару примут за сегодняшнюю.
    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(s.group, GlanceModifier.defaultWeight(), style(p.accent, 13.sp, bold = true), maxLines = 1)
        Text(if (narrow) e.day else subtitle, style = style(p.muted, 11.sp), maxLines = 1)
    }
}

@Composable
private fun Message(e: WidgetEntry, p: Palette, narrow: Boolean, short: Boolean) {
    val lines = if (short) 1 else 3
    Column(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        Text(e.message.orEmpty(), style = style(p.text, if (narrow) 14.sp else 15.sp, bold = true), maxLines = lines)
        e.detail?.takeIf { it.isNotBlank() }?.let {
            Spacer(GlanceModifier.height(2.dp))
            Text(it, style = style(p.muted, 12.sp), maxLines = lines)
        }
    }
}

@Composable
private fun OneLine(s: WidgetSnapshot, e: WidgetEntry, p: Palette) {
    val lesson = e.lessons.getOrNull(e.focus)
    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // «Завтра» / «Пн, 20 октября» — чтобы не принять завтрашнюю пару за сегодняшнюю.
        if (e.day.isNotEmpty() && lesson != null) {
            Text(e.day, style = style(p.muted, 13.sp), maxLines = 1)
            Spacer(GlanceModifier.width(8.dp))
        }
        if (lesson == null) {
            Text(s.group, style = style(p.accent, 13.sp, bold = true), maxLines = 1)
            Spacer(GlanceModifier.width(8.dp))
            Text(
                listOf(e.day, e.message.orEmpty()).filter { it.isNotEmpty() }.joinToString(": "),
                style = style(p.text, 13.sp), maxLines = 1,
            )
        } else {
            Text(lesson.time.substringBefore('–'), style = style(p.accent, 14.sp, bold = true))
            Spacer(GlanceModifier.width(8.dp))
            Text(lesson.room, style = style(p.room, 14.sp, bold = true), maxLines = 1)
            Spacer(GlanceModifier.width(8.dp))
            Text(lesson.subject, GlanceModifier.defaultWeight(), style(p.text, 14.sp), maxLines = 1)
        }
    }
}

@Composable
private fun LessonBlock(lesson: WidgetLesson, label: String, p: Palette, narrow: Boolean, short: Boolean) {
    // В квадрате метка — своей строкой: рядом со временем «Сейчас» рвётся по буквам.
    // В одну клетку лишней строки нет — метка остаётся рядом со временем.
    val labelAbove = narrow && !short
    Column(GlanceModifier.fillMaxWidth()) {
        if (labelAbove && label.isNotEmpty()) Text(label, style = style(p.muted, 11.sp), maxLines = 1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(lesson.time, style = style(p.accent, 13.sp, bold = true), maxLines = 1)
            if (!labelAbove && label.isNotEmpty()) {
                Spacer(GlanceModifier.width(8.dp))
                Text(label, style = style(p.muted, 11.sp), maxLines = 1)
            }
        }
        Text(lesson.subject, style = style(p.text, 14.sp), maxLines = if (short) 1 else if (narrow) 3 else 2)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(lesson.room, style = style(p.room, 13.sp, bold = true), maxLines = 1)
            Spacer(GlanceModifier.width(8.dp))
            Text(lesson.teacher, style = style(p.muted, 12.sp), maxLines = 1)
        }
    }
}

/** Следующая пара в среднем виджете: «11:35 · 373 · История России» одной строкой. */
@Composable
private fun LessonLine(lesson: WidgetLesson, label: String, p: Palette) {
    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (label.isNotEmpty()) {
            Text(label, style = style(p.muted, 11.sp), maxLines = 1)
            Spacer(GlanceModifier.width(8.dp))
        }
        Text(lesson.time.substringBefore('–'), style = style(p.accent, 13.sp, bold = true))
        Spacer(GlanceModifier.width(8.dp))
        Text(lesson.room, style = style(p.room, 13.sp, bold = true), maxLines = 1)
        Spacer(GlanceModifier.width(8.dp))
        Text(lesson.subject, GlanceModifier.defaultWeight(), style(p.text, 13.sp), maxLines = 1)
    }
}

/** Тонкая линия с подписью посередине: под ней прошедшие пары. */
@Composable
private fun PastDivider(text: String, p: Palette) {
    Row(GlanceModifier.fillMaxWidth().padding(top = 2.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(GlanceModifier.defaultWeight().height(1.dp).background(p.line)) {}
        Text(text, GlanceModifier.padding(horizontal = 8.dp), style(p.muted, 11.sp), maxLines = 1)
        Box(GlanceModifier.defaultWeight().height(1.dp).background(p.line)) {}
    }
}

@Composable
private fun DayRow(lesson: WidgetLesson, label: String, past: Boolean, focused: Boolean, p: Palette) {
    val main = if (focused) p.onHighlight else if (past) p.muted else p.text
    val modifier = GlanceModifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)
    // Фон задаётся каждой строке: строки списка переиспользуются, и без
    // явного прозрачного фона подсветка остаётся на чужих строках.
    Row(
        modifier.background(if (focused) p.highlight else transparent).cornerRadius(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(GlanceModifier.width(52.dp)) {
            Text(lesson.time.substringBefore('–'), style = style(if (past) p.muted else p.accent, 13.sp, bold = true))
            Text(lesson.time.substringAfter('–'), style = style(p.muted, 11.sp))
        }
        Column(GlanceModifier.defaultWeight()) {
            Text(lesson.subject, style = style(main, 14.sp, bold = focused), maxLines = 2)
            Row {
                Text(lesson.room, style = style(if (past) p.muted else p.room, 12.sp, bold = true), maxLines = 1)
                Spacer(GlanceModifier.width(8.dp))
                Text(listOf(label, lesson.teacher).filter { it.isNotEmpty() }.joinToString(" · "), style = style(p.muted, 12.sp), maxLines = 1)
            }
        }
    }
}
