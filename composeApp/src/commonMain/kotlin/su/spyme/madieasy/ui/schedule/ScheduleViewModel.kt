package su.spyme.madieasy.ui.schedule

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlin.concurrent.Volatile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.todayIn
import su.spyme.madieasy.analytics.extraOf
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.data.notification.NotificationPlanner
import su.spyme.madieasy.refreshWidget
import su.spyme.madieasy.data.repository.CalendarRepository
import su.spyme.madieasy.data.repository.CurriculumRepository
import su.spyme.madieasy.data.repository.EmptyScheduleException
import su.spyme.madieasy.data.repository.NoteRepository
import su.spyme.madieasy.data.repository.PinRepository
import su.spyme.madieasy.data.repository.ScheduleRepository
import su.spyme.madieasy.data.repository.SettingsRepository
import su.spyme.madieasy.data.repository.TeacherRepository
import su.spyme.madieasy.data.repository.ZaochRepository

private const val RESCHEDULE_DEBOUNCE_MS = 500L

/** Всё, от чего зависит план напоминаний. */
private data class Inputs(
    val schedule: WeekSchedule?,
    val weekType: WeekType,
    val weekCalendar: List<WeekCalendarEntry>,
    val calendar: AcademicCalendar?,
    val settings: NotificationSettings,
    val group: Group?,
)

/**
 * [viewed] – группа, открытая на время из сравнения: экран показывает её вместо выбранной, но без
 * побочных эффектов выбора – напоминаний, автонастройки графика и плана, подсказки о смене курса.
 * Кэш расписания и экзаменов репозиторий и так пишет только для выбранной группы.
 */
@OptIn(FlowPreview::class)
class ScheduleViewModel(
    private val repository: ScheduleRepository,
    private val calendarRepository: CalendarRepository,
    private val settingsRepository: SettingsRepository,
    private val curriculumRepository: CurriculumRepository,
    private val pinRepository: PinRepository,
    private val noteRepository: NoteRepository,
    private val zaochRepository: ZaochRepository,
    private val teacherRepository: TeacherRepository,
    private val viewed: Group? = null,
) : ViewModel() {

    private val _schedule = MutableStateFlow<WeekSchedule?>(null)
    val schedule: StateFlow<WeekSchedule?> = _schedule

    private val _weekType = MutableStateFlow(WeekType.UNKNOWN)
    // День, к неделе которого он относится.
    private var weekTypeDay = madiToday()
    val weekType: StateFlow<WeekType> = _weekType

    private val _selectedGroup = MutableStateFlow<Group?>(null)
    val selectedGroup: StateFlow<Group?> = _selectedGroup

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady

    // Выбранный субъект: очная группа (рендерится из [schedule] прежней
    // логикой) либо заочная группа / преподаватель (пары по датам ниже).
    private val _selectedSubject = MutableStateFlow<ScheduleSubject?>(null)
    val selectedSubject: StateFlow<ScheduleSubject?> = _selectedSubject

    // Заочные пары субъекта (заочная группа или заочный препод) и очная
    // недельная сетка преподавателя. Пусты для очной группы.
    private val _zaochLessons = MutableStateFlow<List<ZaochLesson>>(emptyList())
    val zaochLessons: StateFlow<List<ZaochLesson>> = _zaochLessons
    private val _teacherWeek = MutableStateFlow<TeacherSchedule?>(null)
    val teacherWeek: StateFlow<TeacherSchedule?> = _teacherWeek
    // Очные экзамены преподавателя (по датам, показываются в сессию).
    private val _teacherExams = MutableStateFlow<List<Exam>>(emptyList())
    val teacherExams: StateFlow<List<Exam>> = _teacherExams

    /** Обновление не удалось и показан кэш — от этого момента. null — данные свежие. */
    private val _staleSince = MutableStateFlow<Long?>(null)
    val staleSince: StateFlow<Long?> = _staleSince

    private val _weekCalendar = MutableStateFlow<List<WeekCalendarEntry>>(emptyList())
    val weekCalendar: StateFlow<List<WeekCalendarEntry>> = _weekCalendar

    private val _examState = MutableStateFlow<ExamScheduleState?>(null)
    val examState: StateFlow<ExamScheduleState?> = _examState

    val lessonNotes: StateFlow<List<LessonNote>> = noteRepository.notesFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    /** Владелец заметок — выбранная группа или преподаватель. */
    val noteOwner: String get() = _selectedSubject.value?.noteOwner.orEmpty()

    /** [everyWeek] = false — заметка только на [date]. */
    fun saveNote(subject: String, date: LocalDate, text: String, everyWeek: Boolean, replacing: LessonNote?) {
        val note = LessonNote(
            subject = subject,
            dayOfWeek = date.dayOfWeek.isoDayNumber,
            text = text,
            updatedAt = Clock.System.now().toEpochMilliseconds(),
            owner = noteOwner,
            date = if (everyWeek) "" else date.toString(),
        )
        val screen = _selectedSubject.value
        write(replacing?.owner ?: note.owner) { noteRepository.saveNote(note, replacing, screen) }
    }

    fun deleteNote(note: LessonNote) {
        val screen = _selectedSubject.value
        write(note.owner) { noteRepository.deleteNote(note, screen) }
    }

    /** Свои события всех расписаний; страница берёт события своего владельца через [eventsFor]. */
    val dayEvents: StateFlow<List<DayEvent>> = noteRepository.eventsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    /** Новое событие на [date] или правка [replacing]. */
    fun saveEvent(date: LocalDate, time: String, text: String, room: String, replacing: DayEvent?) {
        val event = DayEvent(
            id = replacing?.id ?: Clock.System.now().toEpochMilliseconds(),
            owner = replacing?.owner ?: noteOwner,
            date = date.toString(),
            time = time,
            text = text.trim(),
            room = room.trim(),
        )
        val screen = _selectedSubject.value
        write(event.owner) { noteRepository.saveEvent(event, screen) }
    }

    fun deleteEvent(event: DayEvent) {
        write(event.owner) { noteRepository.deleteEvent(event) }
    }

    // Заметки, события и пины записаны под id группы. В просмотре открываем их, только если id сверен со
    // свежим списком МАДИ: прежний id мог достаться другой группе, и на экране оказались бы её записи.
    private val _ownerConfirmed = MutableStateFlow(viewed == null)
    val ownerConfirmed: StateFlow<Boolean> = _ownerConfirmed

    // Последняя сверка – по последнему снимку: без замка запоздавшая прежняя легла бы поверх.
    private val ownerMutex = Mutex()

    /** Сверка при смене субъекта, выбора и списка групп, после загрузки и перед записью. */
    private suspend fun confirmOwner() = ownerMutex.withLock {
        val shown = _selectedSubject.value as? ScheduleSubject.FullTimeGroup
        if (viewed == null || shown == null) return@withLock
        val selected = repository.getSelectedGroup()
        val group = selected?.takeIf { it.name == shown.name }
            ?: repository.getCachedGroups()?.firstOrNull { it.name == shown.name }?.takeIf { repository.isChecked(it) }
            ?: Group(shown.id, shown.name)
        // Под этим id выбрана группа с другим именем – записи под ним её, какой бы свежий ни был список.
        // Сверенный id остаётся сверенным, пока список не скажет другого: иначе по одному лишь сроку давности
        // списка запись отклонилась бы, а набранный текст пропал.
        val confirmed = if (selected?.id == group.id) selected.name == group.name
        else repository.isChecked(group) ||
            (_ownerConfirmed.value && group.id == shown.id && group in repository.getCachedGroups().orEmpty())
        if (group.id != shown.id) {
            _ownerConfirmed.value = false
            _selectedSubject.value = ScheduleSubject.FullTimeGroup(group.id, group.name)
            if (_selectedGroup.value != null) _selectedGroup.value = group
        }
        _ownerConfirmed.value = confirmed
    }

    /** В просмотре id сверяем и перед записью: пока диалог был открыт, список групп мог обновиться. */
    private fun write(owner: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            confirmOwner()
            if (viewed == null || (_ownerConfirmed.value && owner == noteOwner)) block()
        }
    }

    val lessonPins: StateFlow<List<LessonPin>> = combine(pinRepository.pinsFlow, _selectedSubject, _ownerConfirmed) { pins, subject, confirmed ->
        if (confirmed) pins.ownedBy(subject?.noteOwner.orEmpty()) else emptyList()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    fun pinLesson(pin: LessonPin) {
        val screen = _selectedSubject.value
        val owner = noteOwner
        write(owner) { pinRepository.pinLesson(pin.copy(owner = owner), screen) }
    }

    fun unpinLesson(weekStartEpochDays: Int, dayOfWeekIso: Int, timeSlot: String) {
        val screen = _selectedSubject.value
        val owner = noteOwner
        write(owner) { pinRepository.unpinLesson(weekStartEpochDays, dayOfWeekIso, timeSlot, owner, screen) }
    }

    private val calendarAttempt = MutableStateFlow(0)

    val academicCalendar: StateFlow<AcademicCalendar?> =
        (if (viewed == null) calendarRepository.cachedCalendarFlow.map { it?.calendar } else viewedCalendar(viewed))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = null
            )

    // Сохранённый график – своей группы, его смену видно сразу. Иначе ищем по имени. Не нашли –
    // «Обновить» ищет снова: без графика в сессию и каникулы показались бы обычные пары.
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun viewedCalendar(group: Group): Flow<AcademicCalendar?> = calendarRepository.cachedCalendarFlow
        // По метке автонастройки, а не по выбору: сразу после смены группы в кэше ещё график прежней.
        .map { saved -> saved?.calendar?.takeIf { settingsRepository.getAutoSetupGroup() == group.name } }
        .distinctUntilChanged()
        .transformLatest { saved ->
            if (saved != null) emit(saved)
            else emitAll(
                calendarAttempt
                    .map { runCatching { calendarRepository.findCalendar(group.name) }.getOrNull() }
                    .transformWhile { emit(it); it == null }
            )
        }

    // Группа просмотра под нынешним id: по нему записаны её заметки и пины, а прежний МАДИ мог отдать другой.
    private fun viewedSubject(group: Group): Flow<ScheduleSubject> = repository.selectedSubjectFlow()
        .map { selected -> (selected as? ScheduleSubject.FullTimeGroup)?.takeIf { it.name == group.name } }
        .distinctUntilChanged()
        .map { own ->
            own ?: ScheduleSubject.FullTimeGroup(
                runCatching { repository.getGroups() }.getOrNull()?.firstOrNull { it.name == group.name }?.id ?: group.id,
                group.name,
            )
        }

    private val _allGroups = MutableStateFlow<List<Group>>(emptyList())

    val yearTransitionPrompt: StateFlow<YearTransitionPrompt?> = combine(
        _selectedGroup,
        academicCalendar,
        _allGroups,
        settingsRepository.yearTransitionSeenFlow
    ) { group, cal, groups, seen ->
        if (viewed != null) return@combine null
        val today = madiToday()
        YearTransitionDetector.detect(
            today = today,
            currentGroup = group,
            calendar = cal,
            allGroups = groups,
            lastSeenYear = seen
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )

    // Загружает данные под выбранный субъект. Очная группа идёт прежним
    // путём (кэш/сеть недельной сетки); заочная группа и преподаватель —
    // сессионные пары по датам (+ очная недельная сетка препода).
    private suspend fun loadSubject(subject: ScheduleSubject?) {
        // Пары прежнего субъекта убираем сразу: при ошибке загрузки они остались бы под новым именем.
        _zaochLessons.value = emptyList()
        _teacherWeek.value = null
        _teacherExams.value = emptyList()
        _staleSince.value = null
        subjectLoadedAt = null
        // Прерванная загрузка прежнего субъекта флаг за собой не сняла.
        _isLoading.value = false
        when (subject) {
            is ScheduleSubject.FullTimeGroup -> {
                // То же имя – та же группа под новым id, её пары на экране верные.
                if (_selectedGroup.value?.name != subject.name) _schedule.value = null
                val group = Group(subject.id, subject.name)
                // Список групп – для подсказки о переходе на следующий курс. На первом запуске он
                // появляется только с выбором группы.
                _allGroups.value = repository.getCachedGroups().orEmpty()
                _selectedGroup.value = group
                loadFromCacheOrFetch(group)
            }
            is ScheduleSubject.ExtramuralGroup -> {
                _selectedGroup.value = null
                _schedule.value = null
                loadZaoch(ZaochRepository.ZAOCH_GROUP_SECTIONS, subject.name)
            }
            is ScheduleSubject.Teacher -> {
                _selectedGroup.value = null
                _schedule.value = null
                loadTeacherSubject(subject)
            }
            null -> {
                _selectedGroup.value = null
                _schedule.value = null
            }
        }
    }

    // Когда загружены пары заочной группы, преподавателя или группы просмотра на экране.
    private var subjectLoadedAt: Long? = null
    // Экзамены группы просмотра: сохранённых у неё нет, при сбое держим показанные.
    private var examsLoadedAt: Long? = null

    private fun subjectLoaded() {
        subjectLoadedAt = Clock.System.now().toEpochMilliseconds()
        _staleSince.value = null
    }

    /** Загруженное раньше остаётся на экране с плашкой, как у очной группы. */
    private fun subjectFailed() {
        if (_zaochLessons.value.isEmpty() && _teacherWeek.value == null && _teacherExams.value.isEmpty()) return
        _staleSince.value = subjectLoadedAt ?: Clock.System.now().toEpochMilliseconds()
    }

    private suspend fun loadZaoch(sections: List<String>, key: String, fresh: Boolean = false) {
        _isLoading.value = true
        _error.value = null
        try {
            _zaochLessons.value = zaochRepository.getLessons(sections, key, fresh)
            subjectLoaded()
        } catch (e: Exception) {
            // Отменённое обновление прежнего субъекта не пишет свою ошибку новому.
            if (e is CancellationException) throw e
            _error.value = e.message
            subjectFailed()
        }
        _isLoading.value = false
    }

    private suspend fun loadTeacherSubject(subject: ScheduleSubject.Teacher, fresh: Boolean = false) {
        // Недельная сетка преподавателя тоже делится на числитель и знаменатель.
        refreshWeekTypeInBackground()
        _isLoading.value = true
        _error.value = null
        // Источники независимы: сбой одного не прячет остальные и не стирает загруженное.
        var failure: Exception? = null
        suspend fun <T> part(load: suspend () -> T): T? = try {
            load()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            failure = e
            null
        }
        subject.extramuralKey?.let { key ->
            part { zaochRepository.getLessons(ZaochRepository.ZAOCH_TEACHER_SECTIONS, key, fresh) }
                ?.let { _zaochLessons.value = it }
        }
        val ftId = subject.fullTimeId
        val ftName = subject.fullTimeName
        if (ftId != null && ftName != null) {
            // Удачный пустой ответ очищает сетку, сбой – оставляет прежнюю.
            part { _teacherWeek.value = teacherRepository.getSchedule(ftId, ftName) }
            val failed = failure
            part { teacherRepository.getExamSchedule(ftId, ftName) }?.let {
                _teacherExams.value = (it as? ExamScheduleState.Ready)?.exams.orEmpty()
            }
            // Без экзаменов расписание не устаревшее, а вот прежние экзамены на экране – да.
            if (_teacherExams.value.isEmpty()) failure = failed
        }
        val error = failure
        if (error == null) subjectLoaded() else {
            _error.value = error.message
            subjectFailed()
        }
        _isLoading.value = false
    }

    /**
     * Пары субъекта на конкретную дату — для заочной группы и препода.
     * Очная группа рендерится из [schedule] прежней логикой экрана.
     * Заочные сессии и очные экзамены преподавателя привязаны к своим
     * датам (показываются всегда); очная недельная сетка препода — только
     * в учебные дни ([isRegular] по календарю), а не в каникулы/практику/сессию.
     */
    fun subjectLessonsForDate(date: LocalDate, weekType: WeekType, isRegular: Boolean): List<Lesson> {
        val out = mutableListOf<Lesson>()
        for (z in _zaochLessons.value) if (z.date == date) {
            val type = if (z.isExam) LessonType.EXAM else LessonType.OTHER
            out += Lesson(z.time, z.subject, type, Frequency.WEEKLY, z.room, z.who)
        }
        for (e in _teacherExams.value) if (e.date == date) {
            val time = e.dateTime.time.toString().take(5)
            out += Lesson(time, e.subject, LessonType.EXAM, Frequency.WEEKLY, e.room, e.teacher)
        }
        if (isRegular) _teacherWeek.value?.let { ts ->
            val target = WEEKDAY_NAMES.getOrNull(date.dayOfWeek.isoDayNumber - 1)
            if (target != null) {
                ts.days.firstOrNull { it.dayOfWeek.lowercase().contains(target) }
                    ?.lessons?.filter { it.frequency.occursIn(weekType) }
                    ?.forEach {
                        out += Lesson(it.time, it.subject, it.type, it.frequency, it.room,
                            it.groups.joinToString(", "))
                    }
            }
        }
        return out.sortedBy { startMinutesOf(it.time) }
    }


    private fun startMinutesOf(time: String): Int {
        val hm = time.substringBefore("-").substringBefore("–").trim().split(":")
        return (hm.getOrNull(0)?.trim()?.toIntOrNull() ?: 0) * 60 +
            (hm.getOrNull(1)?.trim()?.toIntOrNull() ?: 0)
    }

    /** Показывает расписание из кэша, а если кэша нет — идёт в сеть. */
    private suspend fun loadFromCacheOrFetch(group: Group) {
        // Экзамены только этой группы: кэш один на всех, а в _examState могла остаться прежняя.
        val cachedExams = repository.getCachedExamSchedule()?.takeIf { it.isOf(group) }
        _examState.value = cachedExams?.state
        examsLoadedAt = null
        val cached = repository.getCachedSchedule()
        // Пустое расписание за кэш не считаем: обычно оно осталось от
        // мёртвого id группы (МАДИ на такой отдаёт пустую таблицу), и без
        // похода в сеть починить его некому — см. refreshSchedule.
        // Имя то же, а id другой – группа переехала, и пары в кэше прежние: идём в сеть.
        if (cached != null && cached.group == group && cached.schedule.days.isNotEmpty()) {
            _schedule.value = cached.schedule
            _error.value = null
            // Показать уже есть что: заставка сеть не ждёт.
            _isReady.value = true
            // Экзаменов в кэше нет или они записаны под прежним id – из сети.
            if (cachedExams?.groupId != group.id) {
                try {
                    _examState.value = repository.refreshExamSchedule(group)
                    examsLoadedAt = Clock.System.now().toEpochMilliseconds()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    // На экране остались прежние экзамены.
                    if ((cachedExams?.state as? ExamScheduleState.Ready)?.exams?.isNotEmpty() == true) _staleSince.value = cachedExams.cachedAt
                }
            }
            // Тип недели обновляем в фоне — чтобы при переходе с одной
            // недели на другую UI не висел на старом.
            refreshWeekTypeInBackground()
            // Авто-настройку учебного плана и календаря дёргаем при
            // КАЖДОЙ загрузке (а не только при cache-miss при первом
            // запуске). Зеркалит webapp/js/screens/schedule.js
            // loadAll(): если в кэше пустая заглушка от МАДИ — надо
            // попробовать ещё раз. Иначе пользователь так и будет
            // вечно видеть пустые экраны «Учебный план» и «Календарь».
            ensureAutoSetup(group.name)
            return
        }
        // Кэша нет — одна загрузка из сети.
        refreshFromNetwork(group, autoSetupCalendar = true)
    }

    /**
     * Помним, для какой группы уже пробовали авто-настройку в
     * текущем процессе. Иначе тяжёлые походы к МАДИ полетели бы при
     * каждом вызове loadFromCacheOrFetch — а коллектор ScheduleViewModel
     * крутится постоянно из-за cachedExamScheduleFlow и обычных
     * emit'ов DataStore.
     */
    @Volatile private var autoSetupAttemptedForGroup: String? = null
    private var autoSetupJob: Job? = null

    /**
     * Фоновое fire-and-forget обновление авто-определённого учебного
     * плана и календаря — когда в кэше пусто (или лежит заглушка МАДИ).
     * Запускается ОДИН раз на группу за жизнь процесса. Чтобы дёрнуть
     * заново, нужен либо перезапуск приложения, либо явный выбор
     * другой группы в настройках. Каждый шаг логируется отдельным
     * событием аналитики — в дашборде «Использование» по нему видно,
     * реально ли МАДИ нам отдаёт что-то осмысленное.
     */
    private fun ensureAutoSetup(groupName: String) {
        if (viewed != null || autoSetupAttemptedForGroup == groupName) return
        autoSetupAttemptedForGroup = groupName
        // Поздний ответ для прежней группы лёг бы поверх плана и графика новой.
        autoSetupJob?.cancel()
        autoSetupJob = viewModelScope.launch {
            // Кэш, собранный под другую группу, пересобирается целиком,
            // даже когда он заполнен: план и график зависят от курса, а
            // курс меняется вместе с группой — иначе после перехода на
            // следующий курс оба экрана показывают прошлый учебный год.
            val groupChanged = runCatching { settingsRepository.getAutoSetupGroup() }
                .getOrNull() != groupName
            // Прервут посередине – план и график останутся ничьими, и следующий заход соберёт их заново.
            if (groupChanged) runCatching { settingsRepository.setAutoSetupGroup("") }
            runCatching {
                val cachedCal = calendarRepository.getCachedCalendar()
                if (groupChanged || !hasUsefulCalendar(cachedCal?.calendar)) {
                    if (cachedCal != null) runCatching { calendarRepository.clearCache() }
                    val ok = runCatching { calendarRepository.tryAutoSetup(groupName) }.getOrDefault(false)
                    ensureActive()
                    reportAutoSetup("calendar", ok)
                }
            }
            runCatching {
                val cachedCur = curriculumRepository.getCachedCurriculum()
                if (groupChanged || !hasUsefulCurriculum(cachedCur?.curriculum)) {
                    if (cachedCur != null) runCatching { curriculumRepository.clearCache() }
                    val ok = runCatching { curriculumRepository.tryAutoSetup(groupName) }.getOrDefault(false)
                    ensureActive()
                    reportAutoSetup("curriculum", ok)
                }
            }
            runCatching { settingsRepository.setAutoSetupGroup(groupName) }
        }
    }

    private fun reportAutoSetup(target: String, ok: Boolean) {
        runCatching {
            su.spyme.madieasy.di.AppDependencies.analytics.event(
                name = "auto_setup",
                extra = extraOf("source" to target, "outcome" to if (ok) "ok" else "failed"),
            )
        }
    }

    private fun setWeekType(type: WeekType) {
        weekTypeDay = madiToday()
        _weekType.value = type
    }

    /** Наступил день [today]: тип прошлой недели к новой не относится, а приложение могли не закрывать. */
    fun onDay(today: LocalDate) {
        if (today == weekTypeDay) return
        val type = weekTypeForDate(weekTypeDay, today, _weekType.value, _weekCalendar.value)
        weekTypeDay = today
        _weekType.value = type
        refreshWeekTypeInBackground()
    }

    /** Тихо обновляет тип недели и календарь в фоне, чтобы при смене недели UI не показывал старое значение. */
    private fun refreshWeekTypeInBackground() {
        viewModelScope.launch {
            try {
                val newType = repository.refreshWeekType()
                if (newType != WeekType.UNKNOWN) setWeekType(newType)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
            refreshWeekCalendar()
            runCatching { refreshWidget() }
        }
    }

    /** Обновляет календарь недель и берёт тип недели из него: он точнее простого endpoint. */
    private suspend fun refreshWeekCalendar() {
        try {
            val cal = repository.refreshWeekCalendar()
            // Пусто приходит и на страницу техработ: известный календарь она не стирает.
            if (cal.isEmpty()) return
            _weekCalendar.value = cal
            val calType = repository.getWeekTypeFromCalendar(madiToday(), cal)
            if (calType != WeekType.UNKNOWN) setWeekType(calType)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        }
    }

    private var refreshJob: Job? = null
    private val loadMutex = Mutex()

    /** Принудительный поход в сеть — за этим скрывается кнопка «Обновить» на тулбаре. */
    fun refresh() {
        refreshJob?.cancel()
        // До замка: пока первая загрузка держит его, кнопка иначе выглядела бы мёртвой.
        _isLoading.value = true
        calendarAttempt.value++
        refreshJob = viewModelScope.launch {
            // После первой загрузки субъекта, а не параллельно: её поздний ответ иначе
            // лёг бы поверх обновлённых данных. Субъект читаем уже под замком – загрузка
            // только что выбранного могла ещё не выставить _selectedGroup.
            loadMutex.withLock {
                // Заочная группа и преподаватель живут без _selectedGroup – их перезагружаем по типу субъекта.
                val subject = _selectedSubject.value
                val group = _selectedGroup.value
                when {
                    group != null -> {
                        refreshFromNetwork(group, autoSetupCalendar = false)
                        confirmOwner()
                    }
                    subject is ScheduleSubject.ExtramuralGroup ->
                        loadZaoch(ZaochRepository.ZAOCH_GROUP_SECTIONS, subject.name, fresh = true)
                    subject is ScheduleSubject.Teacher -> loadTeacherSubject(subject, fresh = true)
                    else -> _isLoading.value = false
                }
            }
        }
    }

    private suspend fun refreshFromNetwork(group: Group, autoSetupCalendar: Boolean) {
        _isLoading.value = true
        _error.value = null
        try {
            val newType = repository.refreshWeekType()
            // Если сервер вернул UNKNOWN (а у нас уже было нормальное
            // значение), не затираем — лучше показать чуть устаревшее,
            // чем «не знаю».
            if (newType != WeekType.UNKNOWN) setWeekType(newType)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        }

        refreshWeekCalendar()

        // Если оба источника не сработали и у нас по-прежнему UNKNOWN —
        // считаем тип недели «руками» из даты (см. fallbackWeekType).
        if (_weekType.value == WeekType.UNKNOWN) {
            val today = madiToday()
            setWeekType(fallbackWeekType(today))
        }

        var scheduleError: Exception? = null
        try {
            val fresh = repository.refreshSchedule(group)
            // Пустой ответ – заглушка МАДИ. Свою группу от неё бережёт репозиторий, группу просмотра – здесь.
            if (viewed != null && fresh.days.isEmpty() && _schedule.value?.days?.isNotEmpty() == true) throw EmptyScheduleException()
            _schedule.value = fresh
            if (viewed != null) subjectLoaded()
            _staleSince.value = null
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            scheduleError = e
        }

        var examsSince: Long? = null
        try {
            val exams = repository.refreshExamSchedule(group)
            // Своим экзаменам ложное «нет данных» не даёт стереть репозиторий, группе просмотра – здесь.
            if (viewed != null && exams is ExamScheduleState.NoData && _examState.value?.hasUpcoming(madiToday()) == true) throw EmptyScheduleException()
            _examState.value = exams
            examsLoadedAt = Clock.System.now().toEpochMilliseconds()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // Сразу после смены группы в _examState ещё сессия прежней.
            val cached = repository.getCachedExamSchedule()?.takeIf { it.isOf(group) }
            // В просмотре на экране уже кэш или загруженное после него: в общий кэш просмотр не пишет.
            if (viewed == null) _examState.value = cached?.state
            // Прежние экзамены на экране – предупреждаем, даже если сами пары свежие.
            if ((_examState.value as? ExamScheduleState.Ready)?.exams?.isNotEmpty() == true) examsSince = examsLoadedAt.takeIf { viewed != null } ?: cached?.cachedAt
            examsSince?.let { _staleSince.value = it }
        }

        if (scheduleError != null) {
            // Кэш один на всех: после смены группы без сети в нём пары прежней,
            // и экран показал бы их под новым именем, а напоминания ушли бы по ним.
            val cached = repository.getCachedSchedule()?.takeIf { it.isOf(group) }
            val shown = viewed != null && _schedule.value?.days?.isNotEmpty() == true
            if (cached != null && !(shown && subjectLoadedAt != null)) {
                _schedule.value = cached.schedule
                // Экзамены на экране бывают старше пар: плашка – по самому старому, как в webapp.
                _staleSince.value = minOf(cached.cachedAt, examsSince ?: Long.MAX_VALUE)
            } else if (shown) {
                // Группа просмотра не меняется: показанное – её, оставляем с плашкой.
                _staleSince.value = minOf(subjectLoadedAt ?: Clock.System.now().toEpochMilliseconds(), examsSince ?: Long.MAX_VALUE)
            } else {
                _schedule.value = null
                _error.value = scheduleError.message
            }
        }
        _isLoading.value = false

        // Обновляем виджет на главном экране — данные расписания
        // только что поменялись.
        runCatching { refreshWidget() }

        if (autoSetupCalendar) {
            // Дёргаем тот же `ensureAutoSetup`, что и в ветке с кэшем —
            // чтобы понятие «пусто» определялось в одном месте.
            ensureAutoSetup(group.name)
        }
    }

    /**
     * График закончившегося учебного года тоже не годится: автонастройка
     * откатывается на прошлый год, когда свежий у МАДИ ещё пуст, и без этой
     * проверки так и держала бы старый, даже когда новый уже вышел.
     */
    private fun hasUsefulCalendar(c: AcademicCalendar?): Boolean {
        if (c == null || (c.semesters.isEmpty() && c.meta.standard.isEmpty())) return false
        val yearEnd = c.meta.semester1Start?.plus(1, DateTimeUnit.YEAR) ?: return true
        return madiToday() < yearEnd
    }

    private fun hasUsefulCurriculum(c: Curriculum?): Boolean =
        c != null && (c.disciplines.isNotEmpty() || c.meta.standard.isNotEmpty())

    /** Пользователь согласился — переключаемся на группу следующего курса. */
    fun acceptYearTransition(prompt: YearTransitionPrompt.NextCourse) {
        viewModelScope.launch {
            settingsRepository.markYearTransitionSeen(prompt.academicYear)
            // Кэши плана и графика сбрасывает ensureAutoSetup — он видит
            // смену группы по метке auto_setup_group и пересобирает оба
            // одинаково, независимо от того, откуда группу поменяли.
            repository.saveSelectedGroup(prompt.nextGroup)
        }
    }

    /** Помечаем подсказку как просмотренную для текущего учебного года. */
    fun dismissYearTransition(prompt: YearTransitionPrompt) {
        val year = when (prompt) {
            is YearTransitionPrompt.NextCourse -> prompt.academicYear
            is YearTransitionPrompt.Graduation -> prompt.academicYear
        }
        viewModelScope.launch {
            settingsRepository.markYearTransitionSeen(year)
        }
    }

    // В самом конце: корутина бывает доходит до загрузки, не уступив управления, а поля ниже по
    // классу (loadMutex, refreshJob) к этому моменту ещё не созданы.
    init {
        // Перепланируем уведомления, если поменялись настройки или
        // расписание — чтобы пользователю не приходили старые/чужие.
        // Календарь недель и учебный график тоже: по ним считается тип недели
        // каждого дня и пропускаются праздники.
        if (viewed == null) viewModelScope.launch {
            combine(
                settingsRepository.notificationSettingsFlow,
                _schedule,
                combine(_weekType, _weekCalendar, academicCalendar, ::Triple),
                _selectedGroup
            ) { notifSettings, sched, (wt, weekCal, calendar), group ->
                Inputs(sched, wt, weekCal, calendar, notifSettings, group)
            }
                // На старте входы приходят по одному (кэш, тип недели, календарь,
                // сеть), и каждый раз снимались и ставились до сотни будильников —
                // до сотни binder-вызовов на главном потоке. Ждём, пока уляжется,
                // и планируем в фоне.
                .debounce(RESCHEDULE_DEBOUNCE_MS)
                .collect { i ->
                    // Сбой планирования (кривое время пары, отказ AlarmManager) не должен
                    // ронять приложение: исключение из collect в viewModelScope — это краш.
                    withContext(Dispatchers.Default) {
                        runCatching { NotificationPlanner.reschedule(i.schedule, i.weekType, i.weekCalendar, i.calendar, i.settings, i.group) }
                    }
                }
        }

        // Своя группа или список МАДИ сменились, пока просмотр открыт, – id мог перейти к другой группе.
        if (viewed != null) viewModelScope.launch {
            combine(repository.selectedSubjectFlow(), repository.groupsUpdatedAtFlow) { _, _ -> }.collect { confirmOwner() }
        }

        viewModelScope.launch {
            // Достаём из кэша тип недели и календарь.
            setWeekType(repository.getCachedWeekTypeFor(madiToday()))
            _weekCalendar.value = repository.getCachedWeekCalendar().orEmpty()
            // Latest: новый выбор не ждёт, пока догрузится прежний. Так же приходит и новый id той же
            // группы, найденный посреди её загрузки.
            val subjects = if (viewed == null) repository.selectedSubjectFlow() else viewedSubject(viewed)
            subjects.collectLatest { subject ->
                // Обновление прежнего субъекта не должно записать его пары поверх нового.
                if (refreshJob?.isActive == true) {
                    refreshJob?.cancel()
                    _isLoading.value = false
                }
                // Весь переход под замком: «Обновить» посреди него взяло бы прежнюю группу.
                loadMutex.withLock {
                    if (viewed != null) _ownerConfirmed.value = false
                    _selectedSubject.value = subject
                    confirmOwner()
                    // Заметки и пины до привязки к группе достаются той, что выбрана сейчас.
                    if (subject != null && viewed == null) {
                        noteRepository.claimLegacyNotes(subject.noteOwner)
                        pinRepository.claimLegacyPins(subject.noteOwner)
                    }
                    loadSubject(subject)
                    confirmOwner()
                }
                _isReady.value = true
            }
        }
    }
}
