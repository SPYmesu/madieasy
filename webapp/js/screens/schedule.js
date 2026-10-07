import { el, topBar, scaffold, spinner, emptyState, button } from '../components.js';
import { api, ApiError } from '../api.js';
import { t, currentStrings, formatDuration } from '../i18n.js';
import { appState } from '../main.js';
import { navigate } from '../router.js';
import {
    todayLocal, addDays, dayIndex, isSameDate, parseTimeRange,
    currentMinutes, weekTypeForDate, findDaySchedule, shouldShowLesson,
    resolveDayStatus, epochDays, startOfWeek, isoDayNumber, fallbackWeekType,
    formatDateDot, dateFromIso,
} from '../dateutil.js';
import { store } from '../cache.js';
import { pickNavFrom, roomBadge, DEFAULT_NAV_FROM } from '../nav-helpers.js';
import {
    bootNotesPins, notesAtom, pinsAtom, findNote, noteOwner, claimLegacyNotes,
    applyPinRotation, isLessonPinned,
} from '../notes-pins.js';
import { openLessonSheet } from '../lesson-sheet.js';
import {
    detectYearTransition, getSeenYear, markSeenYear,
} from '../year-transition.js';
import { attachPullRefresh } from '../pull-refresh.js';
import { haptic } from '../platform.js';
import { icons } from '../icons.js';
import { tryAutoSetupCalendar, tryAutoSetupCurriculum } from '../auto-setup.js';
import { event as analyticsEvent } from '../analytics.js';
import {
    loadZaochLessons, ZAOCH_GROUP_SECTIONS, ZAOCH_TEACHER_SECTIONS,
} from '../subject.js';

const CALENDAR_CACHE_KEY = 'app.cachedCalendar';
const CURRICULUM_CACHE_KEY = 'app.cachedCurriculum';
// Группа, под которую собраны кэши календаря и учебного плана. План и
// график зависят от курса, а курс меняется вместе с группой, поэтому
// кэш от другой группы — всегда чужой учебный год, даже заполненный.
const AUTO_SETUP_GROUP_KEY = 'app.autoSetupGroup';
// Кэш расписания группы. Лежит в облаке мессенджера, поэтому пишется
// кусками (см. setJson в cache.js): неделя пар не влезает в один ключ.
const SCHEDULE_CACHE_KEY = 'app.cachedSchedule';
// Группа, для которой автонастройку графика и плана уже пробовали в этой
// сессии. Зеркалит `autoSetupAttemptedForGroup` из ScheduleViewModel.
let autoSetupTriedFor = null;
const LONG_PRESS_MS = 450;
const SWIPE_THRESHOLD_PX = 60;
const PAGE_ANIM_MS = 280;
// Сколько дней полосы ждут за каждым краем экрана. Держать в согласии
// с --strip-spare в screens.css.
const STRIP_SPARE = 3;
const STRIP_FLICK_PX_PER_MS = 0.8;


export async function renderSchedule() {
    const today = todayLocal();
    let pivot = new Date(today);

    const state = {
        schedule: null,
        weekType: 'UNKNOWN',
        weekCalendar: [],
        academicCalendar: null,
        examState: null,
        loading: true,
        error: null,
        currentMinute: currentMinutes(),
        allGroups: [],
        yearTransitionSeen: null,
        yearTransitionPrompt: null,
        // Заочка/препод — пары по конкретным датам, не недельная сетка.
        zaochLessons: [],
        teacherWeek: null,
        teacherExams: [],
    };

    const subject = appState.selectedSubject.get();
    if (!subject) {
        navigate('#/groups');
        return el('div');
    }
    const isGroup = subject.kind === 'group';
    const nonGroup = !isGroup;
    // Очная группа рендерится прежней логикой из state.schedule; заочка и
    // преподаватель — через subjectLessonsForDate по датам.
    const selectedGroup = isGroup ? { id: subject.id, name: subject.name } : null;
    const subjectTitle = subject.kind === 'teacher' ? subject.displayName : subject.name;
    const subjectDataReady = () => state.zaochLessons.length > 0 || state.teacherWeek != null;

    const WEEKDAYS_RU = ['понедельник', 'вторник', 'среда', 'четверг', 'пятница', 'суббота'];
    const toDateKey = (d) =>
        `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
    // Берём начало из первой половины строки: у заочных экзаменов время
    // одиночное («16:00»), без диапазона, и parseTimeRange на нём молчит —
    // такой экзамен уезжал в начало дня. Зеркалит startMinutesOf из
    // ScheduleViewModel.
    const startMin = (time) => {
        const hm = String(time || '').split(/[-–—]/)[0].trim().split(':');
        return (parseInt(hm[0], 10) || 0) * 60 + (parseInt(hm[1], 10) || 0);
    };

    // Пары субъекта на дату — зеркало ScheduleViewModel.subjectLessonsForDate.
    // Заочные сессии и очные экзамены препода привязаны к своим датам всегда;
    // очная недельная сетка препода — только в учебные дни (isRegular).
    function subjectLessonsForDate(date, weekType, isRegular) {
        const key = toDateKey(date);
        const out = [];
        for (const z of state.zaochLessons) if (z.date === key) {
            out.push({ time: z.time, subject: z.subject, type: z.isExam ? 'EXAM' : 'OTHER',
                frequency: 'WEEKLY', room: z.room, teacher: z.who });
        }
        for (const e of state.teacherExams) {
            const d = new Date(e.dateTime);
            if (d.getFullYear() === date.getFullYear() && d.getMonth() === date.getMonth()
                && d.getDate() === date.getDate()) {
                const hh = String(d.getHours()).padStart(2, '0');
                const mm = String(d.getMinutes()).padStart(2, '0');
                out.push({ time: `${hh}:${mm}`, subject: e.subject, type: 'EXAM',
                    frequency: 'WEEKLY', room: e.room || '', teacher: e.teacher || '' });
            }
        }
        if (isRegular && state.teacherWeek) {
            const target = WEEKDAYS_RU[isoDayNumber(date) - 1];
            const day = target && (state.teacherWeek.days || [])
                .find(dd => (dd.dayOfWeek || '').toLowerCase().includes(target));
            if (day) for (const l of day.lessons) {
                if (shouldShowLesson(l, weekType)) {
                    out.push({ time: l.time, subject: l.subject, type: l.type,
                        frequency: l.frequency, room: l.room, teacher: (l.groups || []).join(', ') });
                }
            }
        }
        return out.sort((a, b) => startMin(a.time) - startMin(b.time));
    }

    // Полоса дней: видны вчера / выбранный / завтра, ещё по STRIP_SPARE
    // дней с каждой стороны ждут за краем — их видно, пока полосу тянут.
    const tabsTrackEl = el('div.date-tabs-track');
    const tabsRowEl   = el('div.date-tabs-row', null, tabsTrackEl);
    // Полосу только что тянули — клик по вкладке после отпускания не считаем.
    let stripDragged = false;
    const bannerHostEl = el('div');
    const pagerTrack  = el('div.day-pager-track');
    const pagerHost   = el('div.day-pager', null, pagerTrack);
    // Три слота: prev / current / next. Порядок в DOM == слева направо.
    const slotPrev   = el('div.day-page-slot');
    const slotCenter = el('div.day-page-slot');
    const slotNext   = el('div.day-page-slot');
    pagerTrack.appendChild(slotPrev);
    pagerTrack.appendChild(slotCenter);
    pagerTrack.appendChild(slotNext);
    let weekTypeTextEl;

    function renderDateTabs() {
        tabsTrackEl.replaceChildren();
        const s = currentStrings();
        for (let off = -STRIP_SPARE - 1; off <= STRIP_SPARE + 1; off++) {
            const d = addDays(pivot, off);
            const isCenter = off === 0;
            const isToday  = isSameDate(d, today);
            const di = dayIndex(d);
            const isSunday = di === 6;
            const label = isCenter
                ? `${d.getDate()} ${s.monthsGenitive[d.getMonth()]}, ${s.daysFull[di].toLowerCase()}`
                : `${d.getDate()} ${s.monthsShort[d.getMonth()]}, ${s.daysShort[di]}`;
            const cls = ['date-tab'];
            if (isCenter) cls.push('current');
            else if (isToday) cls.push('today');
            if (isSunday && !isCenter) cls.push('sunday');
            const count = lessonCount(d);
            const tab = el(`div.${cls.join('.')}`, {
                onClick: () => { if (!stripDragged) animateTo(d); },
            },
                el('span.date-tab-label', null, label),
                count > 0 ? el('span.date-tab-count', null, String(count)) : null,
            );
            tabsTrackEl.appendChild(tab);
            // При крупном шрифте длинная подпись выбранного дня обрезалась
            // многоточием — тогда показываем короткую, как у соседних.
            if (isCenter) requestAnimationFrame(() => {
                const span = tab.firstChild;
                if (span.scrollWidth > span.clientWidth) {
                    span.textContent = `${d.getDate()} ${s.monthsShort[d.getMonth()]}, ${s.daysShort[di]}`;
                }
            });
        }
        setStripShift(0, false);
    }

    // Сдвиг полосы относительно положения «выбранный день по центру».
    function setStripShift(px, animated) {
        tabsTrackEl.style.transition = animated
            ? `transform ${PAGE_ANIM_MS}ms cubic-bezier(.2,.7,.2,1)` : 'none';
        tabsTrackEl.style.setProperty('--strip-dx', `${px}px`);
    }

    // Шаг полосы: ширина боковой вкладки плюс зазор.
    function stripStep() {
        const side = tabsTrackEl.firstChild;
        return side ? side.getBoundingClientRect().width + 6 : 1;
    }

    // Пары обычного учебного дня — то же, что рисует страница дня.
    function regularDay(date) {
        const pageWeekType = weekTypeForDate(today, date, state.weekType, state.weekCalendar);
        const day = findDaySchedule(state.schedule, dayIndex(date));
        const freqFiltered = day?.lessons?.filter(l => shouldShowLesson(l, pageWeekType)) ?? [];
        const dayIso = isoDayNumber(date);
        const weekStart = epochDays(startOfWeek(date));
        const pins = pinsAtom.get() || [];
        const lessons = applyPinRotation(freqFiltered, pins, weekStart, dayIso);
        return { freqFiltered, lessons, pins, weekStart, dayIso };
    }

    function examsOn(date) {
        return (state.examState?.exams || []).filter(ex => {
            const d = new Date(ex.dateTime);
            return d.getFullYear() === date.getFullYear()
                && d.getMonth() === date.getMonth()
                && d.getDate() === date.getDate();
        });
    }

    // Число пар над вкладкой дня. Считается так же, как страница дня:
    // в выходные, праздники, каникулы и практику пар нет, в сессию —
    // экзамены этого дня.
    function lessonCount(date) {
        const status = resolveDayStatus(date, state.academicCalendar);
        if (nonGroup) {
            const wt = weekTypeForDate(today, date, state.weekType, state.weekCalendar);
            return subjectLessonsForDate(date, wt, status.kind === 'Regular').length;
        }
        if (!state.schedule) return 0;
        if (status.kind === 'Regular') return regularDay(date).lessons.length;
        if (status.kind === 'ExamSession') return examsOn(date).length;
        return 0;
    }

    function renderBanner() {
        bannerHostEl.replaceChildren();
        if (state.yearTransitionPrompt) {
            bannerHostEl.appendChild(renderYearTransitionBanner(state.yearTransitionPrompt));
            return;
        }
        // Обновить не вышло — говорим, почему и насколько старое расписание
        // на экране: молчаливый кэш выглядел как свежий. Зеркало ScheduleScreen.kt.
        if (state.stale) {
            const d = new Date(state.stale.since);
            const s = currentStrings();
            const date = `${d.getDate()} ${s.monthsGenitive[d.getMonth()]}, ${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`;
            bannerHostEl.appendChild(
                el('div.banner.banner-info.clickable', { onClick: () => loadAll(true) },
                    el('span.banner-text', null, t(state.stale.offline ? 'offlineCachedFrom' : 'madiDownCachedFrom', { date })),
                    el('span.banner-action', null, t('retry')),
                ),
            );
        }
        if (isGroup && !state.academicCalendar) {
            bannerHostEl.appendChild(
                el('div.banner.banner-info.clickable', {
                    onClick: () => navigate('#/settings/calendar/setup'),
                },
                    el('span.banner-text', null, t('calendarSetupBanner')),
                    el('span.banner-action', null, t('calendarSetupConfigure')),
                ),
            );
        }
    }

    function renderYearTransitionBanner(prompt) {
        const isNext = prompt.kind === 'NextCourse';
        const title = isNext ? t('yearTransitionTitle') : t('graduationTitle');
        const message = isNext
            ? t('yearTransitionMessage').replace('{old}', prompt.currentGroup.name).replace('{new}', prompt.nextGroup.name)
            : t('graduationMessage').replace('{old}', prompt.currentGroup.name);
        const acceptLabel = isNext ? t('yearTransitionAccept') : t('graduationClose');

        const onAccept = async () => {
            if (isNext) {
                appState.selectedSubject.set({ kind: 'group', id: prompt.nextGroup.id, name: prompt.nextGroup.name });
                await markSeenYear(prompt.year);
                // Кэши календаря и плана пересобирает loadAll: он видит смену
                // группы по метке AUTO_SETUP_GROUP_KEY и чистит оба одинаково,
                // откуда бы группу ни поменяли. Здесь снимаем только показанный
                // календарь, чтобы баннер не остался с прошлым курсом на экране.
                state.academicCalendar = null;
                state.yearTransitionPrompt = null;
                state.yearTransitionSeen = prompt.year;
                refresh();
                loadAll(true);
            } else {
                await markSeenYear(prompt.year);
                state.yearTransitionSeen = prompt.year;
                state.yearTransitionPrompt = null;
                refresh();
            }
        };
        const onDismiss = async () => {
            await markSeenYear(prompt.year);
            state.yearTransitionSeen = prompt.year;
            state.yearTransitionPrompt = null;
            refresh();
        };

        const banner = el('div.banner.banner-info.year-banner');
        banner.appendChild(el('div.banner-title', null, title));
        banner.appendChild(el('div.banner-message', null, message));
        const actions = el('div.banner-actions');
        if (isNext) actions.appendChild(el('button.btn.btn-text.banner-btn', { onClick: onDismiss }, t('yearTransitionDismiss')));
        actions.appendChild(el('button.btn.btn-text.banner-btn.banner-btn-primary', { onClick: onAccept }, acceptLabel));
        banner.appendChild(actions);
        return banner;
    }

    function recomputeYearTransition() {
        state.yearTransitionPrompt = detectYearTransition({
            today,
            currentGroup: selectedGroup,
            calendar: state.academicCalendar,
            allGroups: state.allGroups,
            lastSeenYear: state.yearTransitionSeen,
        });
    }

    function statusPage(date, { title, subtitle, colorClass = 'primary' }) {
        const s = currentStrings();
        return el('div.status-page',
            null,
            el(`div.status-title.${colorClass}`, null, title),
            el('div.status-date', null, `${date.getDate()} ${s.monthsGenitive[date.getMonth()]}`),
            subtitle ? el('div.status-subtitle', null, subtitle) : null,
        );
    }

    function renderExamPageContent(date) {
        const s = currentStrings();
        // ExamScheduleState приходит как { type: 'Ready' | 'NotYet' | 'NoData', … } —
        // разбираем все три ветки, как Compose: иначе в сессию, для которой
        // расписание ещё не выложено, экран говорит «экзаменов нет» и молчит
        // о том, когда оно появится.
        const examType = state.examState?.type || '';
        if (examType.endsWith('NotYet') || state.examState?.availableFrom) {
            return statusPage(date, {
                title: s.dayStatusExamSession,
                subtitle: s.examsAvailableFrom.replace('{date}', formatDateDot(dateFromIso(state.examState.availableFrom))),
                colorClass: 'error',
            });
        }
        if (!state.examState || examType.endsWith('NoData')) {
            return statusPage(date, {
                title: s.dayStatusExamSession,
                subtitle: s.dayStatusExamSessionStub,
                colorClass: 'error',
            });
        }
        const todayExams = examsOn(date);
        if (todayExams.length > 0) {
            const list = el('div.lesson-list');
            list.appendChild(el('div.status-title.error.exam-day-title', null, s.dayStatusExamSession));
            for (const exam of todayExams) {
                const d = new Date(exam.dateTime);
                const hh = String(d.getHours()).padStart(2, '0');
                const mm = String(d.getMinutes()).padStart(2, '0');
                list.appendChild(el('div.lesson-card',
                    null,
                    el('div.lesson-time-row', null,
                        el('span.lesson-time.exam-time', null, `${hh}:${mm}`),
                        exam.room ? roomBadge(exam.room, DEFAULT_NAV_FROM) : null,
                    ),
                    el('div.lesson-subject', null, exam.subject),
                    exam.teacher ? el('div.lesson-teacher', null, exam.teacher) : null,
                ));
            }
            return list;
        }
        const nextExam = (state.examState?.exams || []).find(ex => new Date(ex.dateTime) > date);
        const wrap = el('div.status-page');
        wrap.appendChild(el('div.status-title.error', null, s.dayStatusExamSession));
        wrap.appendChild(el('div.status-date', null, `${date.getDate()} ${s.monthsGenitive[date.getMonth()]}`));
        wrap.appendChild(el('div.status-subtitle', null, s.noExamsToday));
        if (nextExam) {
            const d = new Date(nextExam.dateTime);
            const hh = String(d.getHours()).padStart(2, '0');
            const mm = String(d.getMinutes()).padStart(2, '0');
            wrap.appendChild(el('div.next-exam-card.clickable', {
                onClick: () => animateTo(new Date(d.getFullYear(), d.getMonth(), d.getDate())),
            },
                el('div.next-exam-label', null, s.nextExamLabel),
                el('div.next-exam-subject', null, nextExam.subject),
                el('div.next-exam-when', null,
                    `${d.getDate()} ${s.monthsGenitive[d.getMonth()]}, ${hh}:${mm}`),
            ));
        }
        return wrap;
    }

    function renderLessonCard(lesson, date, opts) {
        const { dayMinutesNow, isLessonToday, isFirstUpcoming, conflicts, isPinned, note, previousLesson } = opts;
        const s = currentStrings();
        const range = parseTimeRange(lesson.time);
        let stateOfLesson = 'UPCOMING';
        let progress = 0;
        if (range && isLessonToday) {
            if (dayMinutesNow > range.end) stateOfLesson = 'PAST';
            else if (dayMinutesNow >= range.start) {
                stateOfLesson = 'CURRENT';
                progress = (dayMinutesNow - range.start) / (range.end - range.start);
            }
        }
        let timeHint = null;
        if (range && isLessonToday) {
            if (stateOfLesson === 'CURRENT') {
                const remaining = range.end - dayMinutesNow;
                if (remaining > 0) timeHint = `${s.timeRemaining} ${formatDuration(remaining)}`;
            } else if (stateOfLesson === 'UPCOMING' && isFirstUpcoming) {
                const until = range.start - dayMinutesNow;
                if (until >= 1 && until <= 720) timeHint = `${s.timeIn} ${formatDuration(until)}`;
            }
        }
        const cardClass = `lesson-card lesson-${stateOfLesson.toLowerCase()}`;
        const typeChipColor = ({
            LECTURE: 'secondary', PRACTICE: 'primary', LAB: 'tertiary', OTHER: 'muted', EXAM: 'error',
        })[lesson.type] || 'muted';
        const typeChipLabel = ({
            LECTURE: s.lecture, PRACTICE: s.practice, LAB: s.lab, OTHER: s.lesson, EXAM: s.examLabel,
        })[lesson.type] || s.lesson;
        const freqLabel = ({
            WEEKLY: '',
            NUMERATOR: s.numerator,
            DENOMINATOR: s.denominator,
            NUMERATOR_MONTHLY: s.numeratorMonthly,
            DENOMINATOR_MONTHLY: s.denominatorMonthly,
            OTHER: '',
        })[lesson.frequency] || '';

        const card = el(`div.${cardClass}`, null,
            el('div.lesson-time-row', null,
                el('span.lesson-time', null, lesson.time),
                timeHint ? el('span.lesson-time-hint', null, timeHint) : null,
                lesson.room ? roomBadge(lesson.room, pickNavFrom(previousLesson, lesson)) : null,
            ),
            isLessonToday && stateOfLesson !== 'UPCOMING'
                ? el('div.lesson-progress', null,
                    el('div.lesson-progress-fill', {
                        style: { width: `${Math.min(100, Math.max(0, progress * 100))}%` },
                    }),
                )
                : null,
            el('div.lesson-subject', null, lesson.subject),
            el('div.lesson-meta-row', null,
                el(`span.lesson-chip lesson-chip-${typeChipColor}`, null, typeChipLabel),
                el('div.lesson-meta-right', null,
                    isPinned ? el('span.lesson-pin-badge', null, s.pinnedBadge) : null,
                    freqLabel ? el('span.lesson-freq', null, freqLabel) : null,
                ),
            ),
            lesson.teacher ? el('div.lesson-teacher', null, lesson.teacher) : null,
            // Сама заметка, а не точка-намёк: чтобы прочесть «сдать отчёт»,
            // не нужно открывать шторку.
            note ? el('div.lesson-note', null, `✎ ${note}`) : null,
        );

        const openSheet = () => openLessonSheet({
            lesson, date, conflicts, pins: pinsAtom.get() || [],
        });
        let longPressedAt = 0;
        attachLongPress(card, () => { longPressedAt = Date.now(); openSheet(); });
        // Шторка открывается и обычным тапом: долгое нажатие никто не находил.
        // После долгого нажатия браузер досылает click — его пропускаем,
        // иначе шторка открылась бы дважды.
        card.addEventListener('click', () => { if (Date.now() - longPressedAt > 700) openSheet(); });
        return card;
    }

    // Страница субъекта (заочка/препод) — пары по датам, зеркало
    // nonGroup-ветки mobile ScheduleScreen. Статусные страницы
    // (каникулы/сессия/выходной) не показываем: заочные сессии идут и по
    // выходным, поэтому кладём их поверх календаря.
    function renderSubjectPage(date) {
        const s = currentStrings();
        if (state.loading && !subjectDataReady()) return el('div.center-pad', null, spinner());
        if (state.error && !subjectDataReady()) {
            return emptyState({
                title: t('loadingError'),
                subtitle: state.error,
                action: button({ label: t('retry'), onClick: () => loadAll(true) }),
            });
        }
        const status = resolveDayStatus(date, state.academicCalendar);
        const pageWeekType = weekTypeForDate(today, date, state.weekType, state.weekCalendar);
        const lessons = subjectLessonsForDate(date, pageWeekType, status.kind === 'Regular');
        if (lessons.length === 0) {
            // Ближайший будущий день с парами — учитываем и недельную сетку
            // препода, и календарь (каникулы/сессия) с числ/знам.
            let nextDate = null;
            let d = addDays(date, 1);
            for (let i = 0; i < 400 && !nextDate; i++) {
                const st = resolveDayStatus(d, state.academicCalendar);
                const wt = weekTypeForDate(today, d, state.weekType, state.weekCalendar);
                if (subjectLessonsForDate(d, wt, st.kind === 'Regular').length > 0) nextDate = d;
                else d = addDays(d, 1);
            }
            const wrap = el('div.status-page');
            wrap.appendChild(el('div.status-date', null, `${date.getDate()} ${s.monthsGenitive[date.getMonth()]}`));
            wrap.appendChild(el('div.status-subtitle', null, s.noLessons));
            if (nextDate) {
                wrap.appendChild(el('div.next-exam-card.clickable', {
                    onClick: () => animateTo(nextDate),
                },
                    el('div.next-exam-label', null, s.nextLessonDayLabel),
                    el('div.next-exam-when', null, `${nextDate.getDate()} ${s.monthsGenitive[nextDate.getMonth()]}`),
                ));
            }
            return wrap;
        }
        return subjectLessonList(date, lessons);
    }

    function subjectLessonList(date, lessons) {
        const s = currentStrings();
        const owner = noteOwner(appState.selectedSubject.get());
        const isToday = isSameDate(date, today);
        const dayMinutesNow = state.currentMinute;
        const dayIso = isoDayNumber(date);
        const firstUpcomingIdx = isToday
            ? lessons.findIndex(l => { const r = parseTimeRange(l.time); return r && dayMinutesNow < r.start; })
            : -1;
        const list = el('div.lesson-list');
        let prevEnd = null;
        lessons.forEach((lesson, index) => {
            const range = parseTimeRange(lesson.time);
            if (range && prevEnd != null && range.start - prevEnd >= 30) {
                list.appendChild(el('div.lesson-gap', null,
                    el('span', null, `${s.lessonGap} ${formatGap(range.start - prevEnd, s)}`)));
            }
            const note = findNote(owner, lesson.subject, date)?.text || null;
            list.appendChild(renderLessonCard(lesson, date, {
                dayMinutesNow, isLessonToday: isToday, isFirstUpcoming: index === firstUpcomingIdx,
                conflicts: [lesson], isPinned: false, note, previousLesson: lessons[index - 1] || null,
            }));
            if (range) prevEnd = range.end;
        });
        return list;
    }

    /** Рендерит содержимое страницы расписания на дату `date`. Возвращает DOM-узел, без побочных эффектов. */
    function renderPageContent(date) {
        const s = currentStrings();
        if (nonGroup) return renderSubjectPage(date);
        if (state.loading && !state.schedule) {
            return el('div.center-pad', null, spinner());
        }
        if (state.error && !state.schedule) {
            return emptyState({
                title: t('loadingError'),
                subtitle: state.error,
                action: button({ label: t('retry'), onClick: () => loadAll(true) }),
            });
        }

        const status = resolveDayStatus(date, state.academicCalendar);
        switch (status.kind) {
            case 'Weekend':
                return statusPage(date, { title: s.daySunday,             subtitle: s.dayOff,           colorClass: 'primary' });
            case 'Holiday':
                return statusPage(date, { title: s.dayStatusHoliday,      subtitle: status.rangeText,   colorClass: 'error' });
            case 'Vacation':
                return statusPage(date, { title: s.dayStatusVacation,     subtitle: status.rawTitle,    colorClass: 'secondary-color' });
            case 'Internship':
                return statusPage(date, { title: s.dayStatusInternship,   subtitle: status.rawTitle,    colorClass: 'tertiary-color' });
            case 'NotInSemester':
                return statusPage(date, { title: s.dayStatusNotInSemester, subtitle: null,              colorClass: 'muted' });
            case 'ExamSession':
                return renderExamPageContent(date);
        }

        // Обычный день
        const di = dayIndex(date);
        const { freqFiltered, lessons, pins, weekStart, dayIso } = regularDay(date);

        if (lessons.length === 0) {
            return statusPage(date, { title: s.daysFull[di], subtitle: s.noLessons, colorClass: 'primary' });
        }

        const owner = noteOwner(appState.selectedSubject.get());
        const isToday = isSameDate(date, today);
        const dayMinutesNow = state.currentMinute;
        // Как в мобилке: подсказку "Через N" получает только первая ещё не начавшаяся пара.
        const firstUpcomingIdx = isToday
            ? lessons.findIndex(l => {
                const r = parseTimeRange(l.time);
                return r && dayMinutesNow < r.start;
            })
            : -1;
        const list = el('div.lesson-list');
        let prevEnd = null;
        lessons.forEach((lesson, index) => {
            const range = parseTimeRange(lesson.time);
            if (range && prevEnd != null && range.start - prevEnd >= 30) {
                list.appendChild(
                    el('div.lesson-gap', null,
                        el('span', null, `${s.lessonGap} ${formatGap(range.start - prevEnd, s)}`),
                    ),
                );
            }
            const conflicts = freqFiltered.filter(l => l.time === lesson.time);
            const isPinned = isLessonPinned(lesson, conflicts, pins, weekStart, dayIso);
            const note = findNote(owner, lesson.subject, date)?.text || null;
            list.appendChild(renderLessonCard(lesson, date, {
                dayMinutesNow,
                isLessonToday: isToday,
                isFirstUpcoming: index === firstUpcomingIdx,
                conflicts, isPinned, note,
                previousLesson: lessons[index - 1] || null,
            }));
            if (range) prevEnd = range.end;
        });
        return list;
    }

    function refillPagerSlots() {
        const prevDate = addDays(pivot, -1);
        const nextDate = addDays(pivot, 1);
        slotPrev.replaceChildren(renderPageContent(prevDate));     slotPrev._date = +prevDate;
        slotCenter.replaceChildren(renderPageContent(pivot));      slotCenter._date = +pivot;
        slotNext.replaceChildren(renderPageContent(nextDate));     slotNext._date = +nextDate;
        // Сбрасываем transform на «центральное положение» без анимации.
        pagerTrack.style.transition = 'none';
        pagerTrack.style.transform = 'translateX(-33.3333%)';
        // Включаем переходы обратно на следующем кадре (drag при необходимости сам ставит transition='none').
        requestAnimationFrame(() => { pagerTrack.style.transition = ''; });
    }

    function animateTo(newDate, source = null) {
        if (isSameDate(newDate, pivot)) return;
        const direction = newDate > pivot ? 1 : -1;
        const delta = Math.round((newDate - pivot) / 86_400_000);
        // Полоса едет вместе со страницей; прыжок дальше запасных дней
        // полоса не догонит — её просто перерисует finalizeSwipe.
        if (Math.abs(delta) <= STRIP_SPARE) setStripShift(-delta * stripStep(), true);
        // Телеметрия: помогает ответить "листают ли пользователи дни свайпом и
        // в какую сторону?". `source` несёт триггер, чтобы прыжки по кнопкам
        // (Home, календарь) не выглядели в дашборде как обычный свайп.
        analyticsEvent('day_swipe', 'Schedule', {
            source: source || (direction > 0 ? 'next' : 'prev'),
        });
        const targetSlot = direction > 0 ? slotNext : slotPrev;
        // Пропускаем перерисовку, если drag-свайпы уже заполнили targetSlot значением newDate.
        if (+targetSlot._date !== +newDate) {
            targetSlot.replaceChildren(renderPageContent(newDate));
            targetSlot._date = +newDate;
        }

        pagerTrack.style.transition = `transform ${PAGE_ANIM_MS}ms cubic-bezier(.2,.7,.2,1)`;
        pagerTrack.style.transform = direction > 0
            ? 'translateX(-66.6666%)'
            : 'translateX(0)';

        // Используем `transitionend`, чтобы работа после свайпа запускалась по завершению на GPU,
        // а не по угаданному setTimeout — убирает заметный "рывок перерисовки",
        // о котором сообщали пользователи, когда таймаут срабатывал посреди кадра.
        let done = false;
        const finish = (e) => {
            // transitionend всплывает — реагируем только когда завершился transform самого pagerTrack
            // (иначе внутренние переходы width у .lesson-progress-fill сработали бы раньше времени).
            if (e && (e.target !== pagerTrack || e.propertyName !== 'transform')) return;
            if (done) return;
            done = true;
            pagerTrack.removeEventListener('transitionend', finish);
            clearTimeout(fallback);
            finalizeSwipe(newDate, direction, delta);
        };
        pagerTrack.addEventListener('transitionend', finish);
        const fallback = setTimeout(finish, PAGE_ANIM_MS + 80);
    }

    /**
     * За один кадр перетасовывает три слота пейджера после свайпа:
     *  - уже отрендеренный таргет-слот переиспользуем как новый центр
     *    (никакого повторного рендера только что показанной страницы);
     *  - рендерим только тот слот, который снова за экраном (новый
     *    «соседний с центром» от противоположной стороны);
     *  - тем же синхронным блоком возвращаем transform на дефолтное
     *    центральное положение.
     * Браузер коммитит DOM и transform в одной отрисовке — мерцания нет.
     * При прыжке больше чем на день старый центр соседом не становится,
     * и соседний слот рисуется заново.
     */
    function finalizeSwipe(newDate, direction, delta) {
        pivot = newDate;
        pagerTrack.style.transition = 'none';
        const oldCenterNode = Math.abs(delta) === 1 ? slotCenter.firstChild : null;
        if (direction > 0) {
            // slotNext (где уже отрендерен newDate) становится новым
            // центром, slotCenter (старый pivot) — новым prev'ом.
            const newCenterNode = slotNext.firstChild;
            const prevDate = addDays(newDate, -1);
            slotCenter.replaceChildren(...(newCenterNode ? [newCenterNode] : []));
            slotCenter._date = +newDate;
            slotPrev.replaceChildren(oldCenterNode || renderPageContent(prevDate));
            slotPrev._date = +prevDate;
            const nextDate = addDays(newDate, 1);
            slotNext.replaceChildren(renderPageContent(nextDate));
            slotNext._date = +nextDate;
        } else {
            const newCenterNode = slotPrev.firstChild;
            const nextDate = addDays(newDate, 1);
            slotCenter.replaceChildren(...(newCenterNode ? [newCenterNode] : []));
            slotCenter._date = +newDate;
            slotNext.replaceChildren(oldCenterNode || renderPageContent(nextDate));
            slotNext._date = +nextDate;
            const prevDate = addDays(newDate, -1);
            slotPrev.replaceChildren(renderPageContent(prevDate));
            slotPrev._date = +prevDate;
        }
        pagerTrack.style.transform = 'translateX(-33.3333%)';
        void pagerTrack.offsetHeight; // принудительный layout — DOM и transform коммитятся в одну отрисовку
        requestAnimationFrame(() => { pagerTrack.style.transition = ''; });
        renderDateTabs();
        renderBanner();
        renderWeekType();
        updateHomeBtnVisibility();
    }

    function attachPagerDrag() {
        let startX = null, startY = null;
        let tracking = false;
        let dragWidth = 0;

        const onStart = (x, y) => {
            startX = x; startY = y;
            tracking = false;
            dragWidth = pagerHost.clientWidth;
        };
        const onMove = (x, y, evt) => {
            if (startX == null) return;
            const dx = x - startX;
            const dy = y - startY;
            if (!tracking) {
                // Включаем трекинг только когда понятно, что движение
                // именно горизонтальное (иначе ловим обычный скролл).
                if (Math.abs(dx) < 10) return;
                if (Math.abs(dy) > Math.abs(dx)) { startX = null; return; }
                tracking = true;
                pagerTrack.style.transition = 'none';
            }
            const pct = -33.3333 + (dx / dragWidth) * 33.3333;
            pagerTrack.style.transform = `translateX(${pct}%)`;
            setStripShift((dx / dragWidth) * stripStep(), false);
            if (evt?.cancelable) evt.preventDefault();
        };
        const onEnd = (x) => {
            if (startX == null) { return; }
            const dx = x - startX;
            startX = null;
            if (!tracking) return;
            tracking = false;
            if (Math.abs(dx) > SWIPE_THRESHOLD_PX) {
                animateTo(addDays(pivot, dx < 0 ? 1 : -1));
            } else {
                pagerTrack.style.transition = `transform ${PAGE_ANIM_MS}ms cubic-bezier(.2,.7,.2,1)`;
                pagerTrack.style.transform = 'translateX(-33.3333%)';
                setStripShift(0, true);
            }
        };

        pagerHost.addEventListener('touchstart', (e) => { const t = e.touches[0]; onStart(t.clientX, t.clientY); }, { passive: true });
        pagerHost.addEventListener('touchmove',  (e) => { const t = e.touches[0]; onMove(t.clientX, t.clientY, e); }, { passive: false });
        pagerHost.addEventListener('touchend',   (e) => onEnd(e.changedTouches[0].clientX));
        pagerHost.addEventListener('touchcancel', () => { startX = null; tracking = false; setStripShift(0, true); });
    }

    // Полосу дней тянут пальцем или мышью. Отпустили — в центр встаёт
    // ближайший день; быстрый флик докидывает ещё пару дней вперёд.
    function attachStripDrag() {
        let startX = null, startY = null, startT = 0, step = 1;
        let tracking = false;

        tabsRowEl.addEventListener('pointerdown', (e) => {
            if (e.pointerType === 'mouse' && e.button !== 0) return;
            startX = e.clientX; startY = e.clientY; startT = performance.now();
            step = stripStep();
            tracking = false;
            stripDragged = false;
        });
        tabsRowEl.addEventListener('pointermove', (e) => {
            if (startX == null) return;
            const dx = e.clientX - startX;
            if (!tracking) {
                if (Math.abs(dx) < 8) return;
                if (Math.abs(e.clientY - startY) > Math.abs(dx)) { startX = null; return; }
                tracking = true;
                stripDragged = true;
                tabsRowEl.setPointerCapture(e.pointerId);
            }
            setStripShift(dx, false);
        });
        const end = (e) => {
            if (startX == null) return;
            const dx = e.clientX - startX;
            const velocity = dx / Math.max(1, performance.now() - startT);
            startX = null;
            if (!tracking) return;
            tracking = false;
            let steps = Math.round(-dx / step);
            if (Math.abs(velocity) > STRIP_FLICK_PX_PER_MS) steps -= Math.sign(velocity) * 2;
            steps = Math.max(-STRIP_SPARE, Math.min(STRIP_SPARE, steps));
            if (steps === 0) setStripShift(0, true);
            else animateTo(addDays(pivot, steps), 'strip');
        };
        tabsRowEl.addEventListener('pointerup', end);
        tabsRowEl.addEventListener('pointercancel', (e) => { if (tracking) setStripShift(0, true); startX = null; tracking = false; });
    }

    function attachLongPress(node, onLongPress) {
        let timer = null;
        let startX = 0, startY = 0;
        const cancel = () => { if (timer) { clearTimeout(timer); timer = null; } };
        const start = (x, y) => {
            startX = x; startY = y;
            cancel();
            timer = setTimeout(() => {
                timer = null;
                haptic('medium');
                onLongPress();
            }, LONG_PRESS_MS);
        };
        const move = (x, y) => {
            if (timer && (Math.abs(x - startX) > 10 || Math.abs(y - startY) > 10)) cancel();
        };
        node.addEventListener('touchstart', (e) => { const t = e.touches[0]; start(t.clientX, t.clientY); }, { passive: true });
        node.addEventListener('touchmove',  (e) => { const t = e.touches[0]; move(t.clientX, t.clientY); }, { passive: true });
        node.addEventListener('touchend',   cancel);
        node.addEventListener('touchcancel', cancel);
        node.addEventListener('mousedown', (e) => start(e.clientX, e.clientY));
        node.addEventListener('mousemove', (e) => move(e.clientX, e.clientY));
        node.addEventListener('mouseup',   cancel);
        node.addEventListener('mouseleave', cancel);
        node.addEventListener('contextmenu', (e) => { if (timer === null) e.preventDefault(); });
    }

    function renderWeekType() {
        if (nonGroup || !weekTypeTextEl) return;
        const s = currentStrings();
        const wt = weekTypeForDate(today, pivot, state.weekType, state.weekCalendar);
        weekTypeTextEl.textContent =
            wt === 'NUMERATOR' ? s.numerator :
            wt === 'DENOMINATOR' ? s.denominator : '';
    }

    function refresh() {
        renderDateTabs();
        renderBanner();
        refillPagerSlots();
        renderWeekType();
        updateHomeBtnVisibility();
    }

    // Загрузка данных субъекта (заочка/препод): пары по датам + при
    // наличии очного источника — недельная сетка и экзамены преподавателя.
    async function loadSubjectData() {
        state.loading = true;
        state.error = null;
        refillPagerSlots();
        const cached = await store.getJson(CALENDAR_CACHE_KEY, null);
        state.academicCalendar = cached?.calendar || null;
        try {
            const [weekType, weekCalendar] = await Promise.all([
                api.weekType().catch(() => ({ type: 'UNKNOWN' })),
                api.weekCalendar().catch(() => []),
            ]);
            state.weekType = weekType.type || 'UNKNOWN';
            state.weekCalendar = Array.isArray(weekCalendar) ? weekCalendar : [];
            if (subject.kind === 'extramural') {
                state.zaochLessons = await loadZaochLessons(api, ZAOCH_GROUP_SECTIONS, subject.name);
            } else {
                state.zaochLessons = subject.extramuralKey
                    ? await loadZaochLessons(api, ZAOCH_TEACHER_SECTIONS, subject.extramuralKey)
                    : [];
                if (Number.isFinite(subject.fullTimeId) && subject.fullTimeName) {
                    const [week, exams] = await Promise.all([
                        api.teacherSchedule(subject.fullTimeId, subject.fullTimeName).catch(() => null),
                        api.teacherExams(subject.fullTimeId, subject.fullTimeName).catch(() => null),
                    ]);
                    state.teacherWeek = week;
                    state.teacherExams = exams?.exams || [];
                }
            }
        } catch (e) {
            state.error = e instanceof ApiError && e.code === 'madi_unavailable'
                ? t('networkErrorMessage')
                : (e.message || t('loadingError'));
        } finally {
            state.loading = false;
            refresh();
        }
    }

    // Складываем то, что показываем, чтобы следующий заход начался
    // мгновенно и пережил отсутствие сети. Запись не ждём.
    function cacheSchedule() {
        if (!isGroup || !(state.schedule?.days || []).length) return;
        store.setJson(SCHEDULE_CACHE_KEY, {
            groupId: selectedGroup.id,
            schedule: state.schedule,
            weekType: state.weekType,
            weekCalendar: state.weekCalendar,
            examState: state.examState,
            cachedAt: Date.now(),
        }).catch(() => {});
    }

    // Итог загрузки кладём в общее состояние — его прикладывает к себе
    // форма «Сообщить об ошибке».
    function noteLoad() {
        appState.lastLoad.set({
            groupId: selectedGroup?.id,
            days: (state.schedule?.days || []).length,
            weekType: state.weekType,
            error: state.error,
        });
    }

    async function loadAll(force = false) {
        if (nonGroup) return loadSubjectData();
        state.loading = true;
        state.error = null;
        refillPagerSlots();

        const [cached, seen] = await Promise.all([
            store.getJson(CALENDAR_CACHE_KEY, null),
            getSeenYear(),
        ]);
        state.academicCalendar = cached?.calendar || null;
        state.yearTransitionSeen = seen || null;

        // Расписание из кэша показываем сразу, не дожидаясь сети, и
        // обновляем в фоне — как loadFromCacheOrFetch в мобилке. Пустое
        // расписание за кэш не считаем: обычно оно осталось от мёртвого
        // id группы, и чинит его только поход в сеть.
        const cachedSchedule = await store.getJson(SCHEDULE_CACHE_KEY, null).catch(() => null);
        const hasUsableCache = !!cachedSchedule
            && cachedSchedule.groupId === selectedGroup.id
            && (cachedSchedule.schedule?.days || []).length > 0;
        if (hasUsableCache) {
            state.schedule = cachedSchedule.schedule;
            state.weekType = cachedSchedule.weekType || 'UNKNOWN';
            state.weekCalendar = cachedSchedule.weekCalendar || [];
            state.examState = cachedSchedule.examState || null;
            state.loading = false;
            refresh();
        }

        try {
            const [schedule, weekType, weekCalendar, examState, allGroups] = await Promise.all([
                api.schedule(selectedGroup.id),
                api.weekType().catch(() => ({ type: 'UNKNOWN' })),
                api.weekCalendar().catch(() => []),
                api.exams(selectedGroup.id).catch(() => null),
                api.groups().catch(() => []),
            ]);
            state.schedule = schedule;
            // Порядок важен и повторяет ScheduleViewModel.refreshFromNetwork:
            // UNKNOWN от эндпоинта не затирает уже известное (например, из
            // кэша), календарь точнее эндпоинта и перебивает его, и только
            // если оба молчат — считаем сами. Иначе shouldShowLesson при
            // UNKNOWN пропускает и числитель, и знаменатель, и день
            // показывает вдвое больше пар, чем есть.
            const fetchedWeekType = weekType.type || 'UNKNOWN';
            if (fetchedWeekType !== 'UNKNOWN') state.weekType = fetchedWeekType;
            state.weekCalendar = Array.isArray(weekCalendar) ? weekCalendar : [];
            const calendarWeekType = weekTypeForDate(today, today, 'UNKNOWN', state.weekCalendar);
            if (calendarWeekType !== 'UNKNOWN') state.weekType = calendarWeekType;
            if (state.weekType === 'UNKNOWN') state.weekType = fallbackWeekType(today);
            state.examState = examState;
            state.allGroups = Array.isArray(allGroups) ? allGroups : [];
            state.stale = null;
            cacheSchedule();
        } catch (e) {
            // Сеть отвалилась, но кэш уже нарисован — вместо экрана ошибки
            // оставляем его и подписываем плашкой, от какого он числа.
            // ApiError — сервер ответил, но МАДИ нет; иначе не дошёл запрос.
            if (hasUsableCache) {
                state.stale = { since: cachedSchedule.cachedAt || Date.now(), offline: !(e instanceof ApiError) };
            } else {
                state.error = e instanceof ApiError && e.code === 'madi_unavailable'
                    ? t('networkErrorMessage')
                    : (e.message || t('loadingError'));
            }
        } finally {
            state.loading = false;
            recomputeYearTransition();
            noteLoad();
            refresh();
        }

        // МАДИ каждый учебный год заводит группы заново: id меняются все
        // разом, а на прошлогодний id отдаёт пустую таблицу, а не ошибку.
        // Сохранённый id мог протухнуть — ищем свою группу по имени в
        // свежем списке, иначе человек видит «нет занятий».
        if (isGroup && !(state.schedule?.days || []).length) {
            const fresh = state.allGroups.find(g => g.name === selectedGroup.name);
            if (fresh && fresh.id !== selectedGroup.id) {
                appState.selectedSubject.set({ kind: 'group', id: fresh.id, name: fresh.name });
                selectedGroup.id = fresh.id;
                state.schedule = await api.schedule(fresh.id).catch(() => state.schedule);
                state.examState = await api.exams(fresh.id).catch(() => null);
                // Кэш перезаписываем под новый id — иначе следующий холодный
                // старт снова начнётся с сети, а старая запись останется мусором.
                cacheSchedule();
                noteLoad();
                refresh();
            }
        }

        // Авто-настройка при первом запуске: если кэша календаря/учебного плана ещё нет,
        // пытаемся вывести его из имени группы (та же логика, что у мобильного
        // CalendarRepository.tryAutoSetup). Работает в фоне — когда
        // удаётся, перечитываем из store и перерисовываем, чтобы статусные страницы (каникулы
        // / сессия / практика) начали показываться без участия пользователя.
        //
        // Прошлая версия кэшировала пустой placeholder, когда МАДИ не вернул
        // данных; считаем это тоже "не настроено" и пробуем снова.
        // Кнопка «Обновить» и pull-to-refresh автонастройку не дёргают —
        // как и мобильный refresh(), он передаёт autoSetupCalendar = false.
        // Один заход на группу за сессию: если МАДИ данных не отдаёт,
        // иначе три запроса уходили бы на каждое открытие расписания
        // (мобилка помнит попытку в autoSetupAttemptedForGroup).
        if (force || autoSetupTriedFor === selectedGroup.name) return;
        autoSetupTriedFor = selectedGroup.name;

        const builtForGroup = await store.getJson(AUTO_SETUP_GROUP_KEY, null);
        const groupChanged = builtForGroup !== selectedGroup.name;
        if (groupChanged || !hasUsefulCalendar(state.academicCalendar)) {
            if (state.academicCalendar) await store.remove(CALENDAR_CACHE_KEY);
            state.academicCalendar = null;
            tryAutoSetupCalendar(selectedGroup.name).then(async (ok) => {
                reportAutoSetup('calendar', ok);
                if (!ok) return;
                const fresh = await store.getJson(CALENDAR_CACHE_KEY, null);
                state.academicCalendar = fresh?.calendar || null;
                recomputeYearTransition();
                refresh();
            });
        }
        // Авто-настройка учебного плана идёт параллельно; обратной связи в UI не нужно, потому что
        // экран учебного плана читает из CloudStorage напрямую.
        const cachedCur = await store.getJson(CURRICULUM_CACHE_KEY, null);
        if (groupChanged || !hasUsefulCurriculum(cachedCur?.curriculum)) {
            if (cachedCur) await store.remove(CURRICULUM_CACHE_KEY);
            tryAutoSetupCurriculum(selectedGroup.name).then(ok => reportAutoSetup('curriculum', ok));
        }
        await store.setJson(AUTO_SETUP_GROUP_KEY, selectedGroup.name);
    }

    // Зеркало reportAutoSetup из ScheduleViewModel: без него в дашборде
    // «сколько групп настраивается само» видно только мобилку.
    function reportAutoSetup(source, ok) {
        analyticsEvent('auto_setup', 'Schedule', { source, outcome: ok ? 'ok' : 'failed' });
    }

    function hasUsefulCalendar(c) {
        return !!c && ((c.semesters && c.semesters.length > 0) || (c.meta?.standard?.length > 0));
    }
    function hasUsefulCurriculum(c) {
        return !!c && ((c.disciplines && c.disciplines.length > 0) || (c.meta?.standard?.length > 0));
    }

    weekTypeTextEl = el('span');
    // Числитель/знаменатель — только у очной группы.
    const titleNode = nonGroup
        ? el('div', null, el('div', null, subjectTitle))
        : el('div', null,
            el('div', null, subjectTitle),
            el('div.topbar-title-sub', null, weekTypeTextEl),
        );
    const homeBtn = el('button.icon-btn', {
        onClick: () => { if (!isSameDate(pivot, today)) animateTo(new Date(today), 'home'); },
        'aria-label': t('today'),
    }, icons.home());
    // Прыжок к произвольной дате через нативный date-picker. Прозрачный
    // <input type="date"> лежит поверх кнопки-иконки: во встроенном браузере
    // Telegram на телефоне пикер открывается только от касания самого поля,
    // showPicker() и программный click() там молча не срабатывают. На
    // компьютере щелчок по полю открывает пикер лишь по значку — там
    // открываем его сами. У поля даты в мобильных браузерах своя
    // минимальная ширина: без обрезки обёрткой оно ложится поверх
    // соседних кнопок и перехватывает их нажатия.
    const dateInput = el('input', {
        type: 'date',
        'aria-label': t('goToDate'),
        style: {
            position: 'absolute', inset: '0', width: '100%', height: '100%',
            minWidth: '0', appearance: 'none', webkitAppearance: 'none',
            padding: '0', margin: '0', border: '0', fontSize: '16px',
            opacity: '0', cursor: 'pointer',
        },
    });
    dateInput.addEventListener('pointerdown', () => { dateInput.value = toInputDate(pivot); });
    dateInput.addEventListener('click', () => {
        try { dateInput.showPicker?.(); } catch {}
    });
    dateInput.addEventListener('change', () => {
        if (!dateInput.value) return;
        const [y, m, d] = dateInput.value.split('-').map(Number);
        animateTo(new Date(y, m - 1, d), 'calendar');
    });
    const calendarBtn = el('div', { style: { position: 'relative', display: 'flex', width: '40px', height: '40px', overflow: 'hidden', flex: '0 0 auto' } },
        el('span.icon-btn', { 'aria-hidden': 'true' }, icons.calendarMonth()),
        dateInput,
    );
    // Как в Compose: кнопка Home видна только когда мы не на сегодняшнем дне.
    homeBtn.style.display = 'none';
    function updateHomeBtnVisibility() {
        homeBtn.style.display = isSameDate(pivot, today) ? 'none' : '';
    }
    const refreshBtn = el('button.icon-btn', {
        onClick: () => loadAll(true),
        'aria-label': t('refresh'),
    }, icons.refresh());
    const settingsBtn = el('button.icon-btn', {
        onClick: () => navigate('#/settings'),
        'aria-label': t('settings'),
    }, icons.settings());

    const screen = scaffold({
        topBar: topBar({
            title: titleNode,
            actions: [calendarBtn, homeBtn, refreshBtn, settingsBtn],
        }),
        children: [tabsRowEl, bannerHostEl, pagerHost],
    });

    attachPagerDrag();
    attachStripDrag();

    // Тикер для живой полоски прогресса пары — раз в 30 секунд
    // перерисовываем текущий слот, если он показывает сегодняшний день.
    const tick = setInterval(() => {
        state.currentMinute = currentMinutes();
        if (isSameDate(pivot, today)) {
            slotCenter.replaceChildren(renderPageContent(pivot));
        }
    }, 30_000);

    // Заметки до привязки к группе достаются той, что выбрана сейчас.
    bootNotesPins()
        .then(() => claimLegacyNotes(noteOwner(appState.selectedSubject.get())))
        .then(() => refillPagerSlots());
    const unsubNotes = notesAtom.subscribe(() => refillPagerSlots());
    const unsubPins  = pinsAtom.subscribe(() => { refillPagerSlots(); renderDateTabs(); });

    let detachPullRefresh = null;
    queueMicrotask(() => {
        const scrollEl = screen.querySelector('.screen-body');
        if (scrollEl) detachPullRefresh = attachPullRefresh(scrollEl, () => loadAll(true));
    });

    screen.addEventListener('DOMNodeRemoved', () => {
        clearInterval(tick);
        unsubNotes(); unsubPins();
        detachPullRefresh?.();
    });

    loadAll();
    renderDateTabs();
    renderBanner();
    renderWeekType();
    refillPagerSlots();

    return screen;
}

/** Дата → строка "YYYY-MM-DD" для value у <input type="date"> (локальная, без UTC-сдвига). */
function toInputDate(date) {
    const y = date.getFullYear();
    const m = String(date.getMonth() + 1).padStart(2, '0');
    const d = String(date.getDate()).padStart(2, '0');
    return `${y}-${m}-${d}`;
}

function formatGap(minutes, s) {
    const h = Math.floor(minutes / 60);
    const m = minutes % 60;
    const pl = (n, one, few, many) => {
        const mod10 = n % 10;
        const mod100 = n % 100;
        if (mod10 === 1 && mod100 !== 11) return one;
        if (mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14)) return few;
        return many;
    };
    const parts = [];
    if (h > 0) parts.push(`${h} ${pl(h, s.hourOne, s.hourFew, s.hourMany)}`);
    if (m > 0 || h === 0) parts.push(`${m} ${pl(m, s.minuteOne, s.minuteFew, s.minuteMany)}`);
    return parts.join(' ');
}
