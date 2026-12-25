import { el, topBar, scaffold, spinner, emptyState, button, iconButton } from '../components.js';
import { api, ApiError, errorText } from '../api.js';
import { t, currentStrings, formatDuration } from '../i18n.js';
import { appState } from '../main.js';
import { navigate, parseHash, back } from '../router.js';
import {
    todayLocal, addDays, dayIndex, isSameDate, parseTimeRange,
    currentMinutes, weekTypeForDate, cachedWeekType, findDaySchedule, shouldShowLesson,
    resolveDayStatus, epochDays, startOfWeek, isoDayNumber, fallbackWeekType,
    formatDateDot, dateFromIso, isoDate, dayMonth, hhmm, plusYear,
} from '../dateutil.js';
import { store, CACHE_KEYS, cachedScheduleOf } from '../cache.js';
import { freshOrCachedSchedule, keepsKnownExams } from '../schedule-fresh-or-cached.js';
import { pickNavFrom, pickNavFromForEvent, roomBadge, peBadge, isPeLesson, DEFAULT_NAV_FROM } from '../nav-helpers.js';
import {
    bootNotesPins, notesAtom, pinsAtom, pinsFor, findNote, noteOwner,
    applyPinRotation, isLessonPinned, eventsAtom, eventsFor, eventStartMinutes,
} from '../notes-pins.js';
import { openLessonSheet, openDayEventDialog } from '../lesson-sheet.js';
import {
    detectYearTransition, getSeenYear, markSeenYear,
} from '../year-transition.js';
import { attachPullRefresh } from '../pull-refresh.js';
import { haptic } from '../platform.js';
import { icons } from '../icons.js';
import { AUTO_SETUP_GROUP_KEY, findCalendar, tryAutoSetupCalendar, tryAutoSetupCurriculum } from '../auto-setup.js';
import { syncNotifications } from '../notifications.js';
import { event as analyticsEvent } from '../analytics.js';
import {
    rollcallChats, rollcallHistory, loadRollcallHistory, chatOfSubject, lessonRollcall, rollcallHistoryStale,
} from '../rollcall.js';
import { lessonRollcallRow } from './rollcall.js';
import { winterEnabled, attachSnow, garlandEl } from '../winter.js';
import {
    loadZaochLessons, ZAOCH_GROUP_SECTIONS, ZAOCH_TEACHER_SECTIONS,
    groupFromLink, linkMissed,
} from '../subject.js';

// Группа, под которую собраны кэши календаря и учебного плана. План и
// график зависят от курса, а курс меняется вместе с группой, поэтому
// кэш от другой группы — всегда чужой учебный год, даже заполненный.
// Группа, для которой автонастройку графика и плана уже пробовали в этой
// сессии. Зеркалит `autoSetupAttemptedForGroup` из ScheduleViewModel.
let autoSetupTriedFor = null;
const LONG_PRESS_MS = 450;
const SWIPE_THRESHOLD_PX = 60;
const PAGE_ANIM_MS = 280;
// В RTL соседние дни меняются местами: следующий день слева (см. .day-pager-track).
const isRtl = () => document.documentElement.dir === 'rtl';
// Свайп по полосе недели длиннее этого — соседняя неделя.
const WEEK_SWIPE_PX = 48;


export const renderSchedule = () => renderScheduleOf(null);

/**
 * Расписание группы из сравнения, открытое на время: своей группы не меняет. После перезагрузки
 * страницы стек вкладки вернул бы его снова – тогда показываем своё расписание. Имя и id из адреса
 * принимаем только у групп, открытых из сравнения: по имени записаны личные заметки.
 */
export async function renderGroupView({ id, name }) {
    if (!openedViews.has(viewKey(id, name))) {
        navigate('#/schedule', { replace: true });
        return el('div');
    }
    // Своя группа – с её кэшем и графиком: они есть и без сети.
    const own = appState.selectedSubject.get();
    return renderScheduleOf(own?.kind === 'group' && own.name === name ? own : { kind: 'group', id: Number(id), name, view: true });
}

const openedViews = new Set();
const viewKey = (id, name) => `${id} ${name}`;
export function openGroupView(group) {
    openedViews.add(viewKey(group.id, group.name));
    navigate('#/settings/compare/group?' + new URLSearchParams({ id: group.id, name: group.name }));
}

/** `viewed` – группа временного просмотра из сравнения; у неё в шапке стрелка и подпись. */
async function renderScheduleOf(viewed) {
    // Меняется в тикере после полуночи — экран может висеть открытым сутками.
    let today = todayLocal();
    // Экран снят роутером: запоздавшие ответы loadAll больше ничего не пишут.
    let disposed = false;
    // Открыли из карточки бота — стартуем с её даты, один раз.
    let pivot = new Date(appState.openDate.get() ?? today);
    appState.openDate.set(null);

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

    const subject = viewed ?? appState.viewSubject.get() ?? appState.selectedSubject.get();
    if (!subject) {
        navigate('#/groups');
        return el('div');
    }
    const isGroup = subject.kind === 'group';
    // Чужая группа из ссылки бота рисуется как обычная очная, но без побочных эффектов
    // выбора: кэша расписания и календаря, автонастройки, переезда на новый id, смены года.
    const viewOnly = isGroup && !!subject.view;
    // Владелец заметок, пинов и событий – субъект экрана: выбор другой группы при открытой
    // шторке его не меняет. null – имя группы ещё не проверено, добавлять записи некуда.
    const owner = () => noteOwner(subject);
    const nonGroup = !isGroup;
    // Очная группа рендерится прежней логикой из state.schedule; заочка и
    // преподаватель — через subjectLessonsForDate по датам.
    const selectedGroup = isGroup ? { id: subject.id, name: subject.name, linkName: subject.linkName } : null;
    const subjectTitle = subject.kind === 'teacher' ? subject.displayName : subject.name;
    const subjectDataReady = () => state.zaochLessons.length > 0 || state.teacherWeek != null
        || state.teacherExams.length > 0;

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
        const key = isoDate(date);
        const out = [];
        for (const z of state.zaochLessons) if (z.date === key) {
            out.push({ time: z.time, subject: z.subject, type: z.isExam ? 'EXAM' : 'OTHER',
                frequency: 'WEEKLY', room: z.room, teacher: z.who });
        }
        for (const e of state.teacherExams) {
            const d = new Date(e.dateTime);
            if (isSameDate(d, date)) {
                out.push({ time: hhmm(d), subject: e.subject, type: 'EXAM',
                    frequency: 'WEEKLY', room: e.room || '', teacher: e.teacher || '' });
            }
        }
        if (isRegular && state.teacherWeek) {
            const day = findDaySchedule(state.teacherWeek, dayIndex(date));
            if (day) for (const l of day.lessons) {
                if (shouldShowLesson(l, weekType)) {
                    out.push({ time: l.time, subject: l.subject, type: l.type,
                        frequency: l.frequency, room: l.room, teacher: (l.groups || []).join(', ') });
                }
            }
        }
        return out.sort((a, b) => startMin(a.time) - startMin(b.time));
    }

    // Полоса недели ПН–ВС, в которой стоит открытый день.
    const tabsTrackEl = el('div.date-tabs-track');
    const tabsRowEl   = el('div.date-tabs-row', null, tabsTrackEl);
    // Зимой на плитках сугробы, под ними гирлянда, сверху идёт снег.
    const winter = winterEnabled(appState.settings.get());
    if (winter) tabsRowEl.classList.add('winter');
    let snow = null;
    const snowDayKey = (d) => 'd' + isoDate(d);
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

    // Неделя, на которой стоит полоса: при смене — въезд с нужной стороны.
    let shownMonday = null;

    function renderDateTabs() {
        const s = currentStrings();
        const monday = startOfWeek(pivot);
        const dir = shownMonday == null ? 0 : Math.sign(monday - shownMonday);
        shownMonday = monday;
        const cells = [];
        for (let i = 0; i < 7; i++) {
            const d = addDays(monday, i);
            const selected = isSameDate(d, pivot);
            const cls = ['week-day'];
            if (selected) cls.push('selected');
            if (isSameDate(d, today)) cls.push('today');
            if (i === 6) cls.push('sunday');
            cells.push(el(`button.${cls.join('.')}`, {
                type: 'button',
                'aria-label': `${s.daysFull[i]}, ${dayMonth(d)}`,
                'aria-current': selected ? 'date' : null,
                onClick: () => {
                    if (stripDragged) return;
                    snow?.shake(snowDayKey(d));
                    animateTo(d);
                },
            },
                el('span.week-day-name', null, s.daysShort[i]),
                el('span.week-day-num', null, String(d.getDate())),
                el('span.week-day-dots', null, ...Array.from({ length: Math.min(lessonCount(d), 5) }, () => el('i'))),
            ));
        }
        if (winter) cells.push(garlandEl());
        tabsTrackEl.replaceChildren(...cells);
        if (dir) {
            tabsTrackEl.classList.remove('week-in-next', 'week-in-prev');
            void tabsTrackEl.offsetWidth;
            tabsTrackEl.classList.add((dir > 0) !== isRtl() ? 'week-in-next' : 'week-in-prev');
        }
    }

    // Пары обычного учебного дня — то же, что рисует страница дня.
    function regularDay(date) {
        const pageWeekType = weekTypeForDate(today, date, state.weekType, state.weekCalendar);
        const day = findDaySchedule(state.schedule, dayIndex(date));
        const freqFiltered = day?.lessons?.filter(l => shouldShowLesson(l, pageWeekType)) ?? [];
        const dayIso = isoDayNumber(date);
        const weekStart = epochDays(startOfWeek(date));
        const pins = pinsFor(owner());
        const lessons = applyPinRotation(freqFiltered, pins, weekStart, dayIso);
        const allDay = (day?.allDay || []).filter(a => shouldShowLesson(a, pageWeekType));
        return { freqFiltered, lessons, allDay, pins, weekStart, dayIso };
    }

    /** Зеркало AllDayCard из мобилки: занятие на весь день, без времени и аудитории. */
    function allDayCard(activity) {
        const s = currentStrings();
        const week = ({
            NUMERATOR: s.numerator, NUMERATOR_MONTHLY: s.numerator,
            DENOMINATOR: s.denominator, DENOMINATOR_MONTHLY: s.denominator,
        })[activity.frequency];
        return el('div.allday-card', null,
            el('div.allday-label', null, [t('allDay'), week?.toLowerCase()].filter(Boolean).join(' · ')),
            el('div.allday-title', null, activity.title),
        );
    }

    function examsOn(date) {
        return (state.examState?.exams || []).filter(ex => isSameDate(new Date(ex.dateTime), date));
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
            const date = `${dayMonth(d)}, ${hhmm(d)}`;
            bannerHostEl.appendChild(
                el('div.banner.banner-info.clickable', { onClick: () => loadAll(true) },
                    el('span.banner-text', null, t(state.stale.offline ? 'offlineCachedFrom' : 'madiDownCachedFrom', { date })),
                    el('span.banner-action', null, t('retry')),
                ),
            );
        }
        // График настраивают только на своём экране расписания, не в просмотре из сравнения.
        if (isGroup && !viewOnly && !viewed && !state.academicCalendar) {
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
                // Отметку не ждём: облако медленное, а человек мог уйти на другую вкладку.
                // Новый экран прочитает её уже записанной – ключ идёт через очередь.
                markSeenYear(prompt.year).catch(() => {});
                appState.selectedSubject.set({ kind: 'group', id: prompt.nextGroup.id, name: prompt.nextGroup.name });
                // Экран построен под прежнюю группу – строим заново. Кэши календаря и плана
                // пересоберёт его loadAll: смену группы он видит по метке AUTO_SETUP_GROUP_KEY.
                navigate('#/schedule', { replace: true });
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
        if (viewOnly || viewed) return;
        state.yearTransitionPrompt = detectYearTransition({
            today,
            currentGroup: selectedGroup,
            calendar: state.academicCalendar,
            allGroups: state.allGroups,
            lastSeenYear: state.yearTransitionSeen,
        });
    }

    function statusPage(date, { title, subtitle, colorClass = 'primary' }) {
        return el('div.status-page',
            null,
            el(`div.status-title.${colorClass}`, null, title),
            el('div.status-date', null, dayMonth(date)),
            subtitle ? el('div.status-subtitle', null, subtitle) : null,
        );
    }

    // Свои события дня — зеркало DayEventCard / AddEventButton из ScheduleScreen.kt.
    function dayEventCard(event, date, from) {
        const card = el('div.lesson-card.day-event-card', null,
            el('div.lesson-time-row', null,
                el('span.lesson-time', null, icons.msStickyNote(), event.time),
                el('span.lesson-time-hint'),
                event.room ? roomBadge(event.room, from) : null,
            ),
            el('div.lesson-subject', null, event.text),
        );
        card.addEventListener('click', () => openDayEventDialog({ date, event, owner }));
        return card;
    }

    function addEventButton(date) {
        return el('button.day-event-add', {
            'aria-label': t('dayEventAdd'),
            title: t('dayEventAdd'),
            onClick: () => openDayEventDialog({ date, owner }),
        }, icons.msAdd());
    }

    /** Страница без списка пар: свои события и «+» под ней. */
    function withDayEvents(page, date) {
        const events = eventsFor(owner(), date);
        page.appendChild(el('div.day-events', null,
            ...events.map(e => dayEventCard(e, date, DEFAULT_NAV_FROM)),
            owner() != null && addEventButton(date),
        ));
        return page;
    }

    /**
     * Свои события встают в список пар по времени начала: `before(start)` —
     * перед парой, которая начинается позже них, `finish()` — оставшиеся и «+».
     */
    function dayEventsInList(list, date, lessons) {
        const events = eventsFor(owner(), date);
        let shown = 0;
        const put = e => list.appendChild(
            dayEventCard(e, date, pickNavFromForEvent(eventStartMinutes(e), e.room, lessons)));
        return {
            before(startMin) {
                while (startMin != null && shown < events.length
                    && (eventStartMinutes(events[shown]) ?? Infinity) < startMin) put(events[shown++]);
            },
            finish() {
                events.slice(shown).forEach(put);
                if (owner() != null) list.appendChild(addEventButton(date));
            },
        };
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
                list.appendChild(el('div.lesson-card',
                    null,
                    el('div.lesson-time-row', null,
                        el('span.lesson-time.exam-time', null, hhmm(new Date(exam.dateTime))),
                        exam.room ? roomBadge(exam.room, DEFAULT_NAV_FROM) : null,
                    ),
                    el('div.lesson-subject', null, exam.subject),
                    exam.teacher ? el('div.lesson-teacher', null, exam.teacher) : null,
                    rollcallRow({ time: hhmm(new Date(exam.dateTime)), subject: exam.subject }, date),
                ));
            }
            return list;
        }
        const nextExam = (state.examState?.exams || []).find(ex => new Date(ex.dateTime) > date);
        const wrap = el('div.status-page');
        wrap.appendChild(el('div.status-title.error', null, s.dayStatusExamSession));
        wrap.appendChild(el('div.status-date', null, dayMonth(date)));
        wrap.appendChild(el('div.status-subtitle', null, s.noExamsToday));
        if (nextExam) {
            const d = new Date(nextExam.dateTime);
            wrap.appendChild(el('div.next-exam-card.clickable', {
                onClick: () => animateTo(new Date(d.getFullYear(), d.getMonth(), d.getDate())),
            },
                el('div.next-exam-label', null, s.nextExamLabel),
                el('div.next-exam-subject', null, nextExam.subject),
                el('div.next-exam-when', null,
                    `${dayMonth(d)}, ${hhmm(d)}`),
            ));
        }
        return wrap;
    }

    /** Староста этой группы видит под парой кнопку переклички или её итог. */
    function rollcallRow(lesson, date) {
        const chat = chatOfSubject(rollcallChats.get(), subject);
        const history = chat && rollcallHistory.get()[chat.id];
        // Пока история не пришла, кнопки нет: перекличка могла быть уже проведена.
        const shown = history && lessonRollcall(history, lesson, date, today, currentMinutes());
        return shown ? lessonRollcallRow({ chat, state: shown, lesson, date: isoDate(date) }) : null;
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

        const isCurrent = stateOfLesson === 'CURRENT';
        const card = el(`div.${cardClass}`, null,
            el('div.lesson-time-row', null,
                el('span.lesson-time', null, lesson.time),
                el('span.lesson-time-hint', null, timeHint && !isCurrent ? timeHint : ''),
                lesson.room ? roomBadge(lesson.room, pickNavFrom(previousLesson, lesson))
                    : isPeLesson(lesson.subject) ? peBadge(pickNavFrom(previousLesson, lesson)) : null,
            ),
            el('div.lesson-subject', null, lesson.subject),
            // Тип пары, преподаватель, закрепление и неделя — одной строкой с переносом.
            el('div.lesson-meta-row', null,
                el(`span.lesson-chip lesson-chip-${typeChipColor}`, null, typeChipLabel),
                lesson.teacher ? el('span.lesson-teacher', null, lesson.teacher) : null,
                isPinned ? el('span.lesson-pin-badge', null, s.pinnedBadge) : null,
                freqLabel ? el('span.lesson-freq', null, freqLabel) : null,
            ),
            // Сама заметка, а не точка-намёк: чтобы прочесть «сдать отчёт»,
            // не нужно открывать шторку.
            note ? el('div.lesson-note', null, icons.msStickyNote(), el('span', null, note)) : null,
            // Идущая пара: полоса прогресса и сколько осталось.
            isCurrent ? el('div.lesson-progress', null,
                el('div.lesson-progress-fill', {
                    style: { width: `${Math.min(100, Math.max(0, progress * 100))}%` },
                }),
            ) : null,
            isCurrent && timeHint ? el('div.lesson-left', null, timeHint) : null,
        );
        const rollcall = rollcallRow(lesson, date);
        if (rollcall) card.appendChild(rollcall);

        const openSheet = () => openLessonSheet({
            lesson, date, conflicts, pins: pinsFor(owner()), owner,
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
            return withDayEvents(emptyState({
                title: t('loadingError'),
                subtitle: state.error,
                action: button({ label: t('retry'), onClick: () => loadAll(true) }),
            }), date);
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
            // Ни одной пары вообще — значит, МАДИ ещё не выложил
            // расписание на этот учебный год.
            const notPublished = state.zaochLessons.length === 0 &&
                !state.teacherWeek && !(state.teacherExams?.length);
            const wrap = el('div.status-page');
            wrap.appendChild(el('div.status-date', null, dayMonth(date)));
            wrap.appendChild(el('div.status-subtitle', null, !notPublished ? s.noLessons
                : t(subject.kind === 'teacher' ? 'zaochNotPublishedTeacher' : 'zaochNotPublishedGroup')));
            if (nextDate) {
                wrap.appendChild(el('div.next-exam-card.clickable', {
                    onClick: () => animateTo(nextDate),
                },
                    el('div.next-exam-label', null, s.nextLessonDayLabel),
                    el('div.next-exam-when', null, dayMonth(nextDate)),
                ));
            }
            return withDayEvents(wrap, date);
        }
        return subjectLessonList(date, lessons);
    }

    function subjectLessonList(date, lessons) {
        const s = currentStrings();
        const ownerKey = owner();
        const isToday = isSameDate(date, today);
        const dayMinutesNow = state.currentMinute;
        const dayIso = isoDayNumber(date);
        const firstUpcomingIdx = isToday
            ? lessons.findIndex(l => { const r = parseTimeRange(l.time); return r && dayMinutesNow < r.start; })
            : -1;
        const list = el('div.lesson-list');
        const events = dayEventsInList(list, date, lessons);
        let prevEnd = null;
        lessons.forEach((lesson, index) => {
            const range = parseTimeRange(lesson.time);
            if (range && prevEnd != null && range.start - prevEnd >= 30) {
                list.appendChild(el('div.lesson-gap', null,
                    el('span', null, `${s.lessonGap} ${formatDuration(range.start - prevEnd)}`)));
            }
            events.before(range?.start);
            const note = findNote(ownerKey, lesson.subject, date)?.text || null;
            list.appendChild(renderLessonCard(lesson, date, {
                dayMinutesNow, isLessonToday: isToday, isFirstUpcoming: index === firstUpcomingIdx,
                conflicts: [lesson], isPinned: false, note, previousLesson: lessons[index - 1] || null,
            }));
            if (range) prevEnd = range.end;
        });
        events.finish();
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
            return withDayEvents(emptyState({
                title: t('loadingError'),
                subtitle: state.error,
                action: button({ label: t('retry'), onClick: () => loadAll(true) }),
            }), date);
        }

        const status = resolveDayStatus(date, state.academicCalendar);
        switch (status.kind) {
            case 'Weekend':
                return withDayEvents(statusPage(date, { title: s.daySunday,             subtitle: s.dayOff,           colorClass: 'primary' }), date);
            case 'Holiday':
                return withDayEvents(statusPage(date, { title: s.dayStatusHoliday,      subtitle: status.rangeText,   colorClass: 'error' }), date);
            case 'Vacation':
                return withDayEvents(statusPage(date, { title: s.dayStatusVacation,     subtitle: status.rawTitle,    colorClass: 'secondary-color' }), date);
            case 'Internship':
                return withDayEvents(statusPage(date, { title: s.dayStatusInternship,   subtitle: status.rawTitle,    colorClass: 'tertiary-color' }), date);
            case 'NotInSemester':
                return withDayEvents(statusPage(date, { title: s.dayStatusNotInSemester, subtitle: null,              colorClass: 'muted' }), date);
            case 'ExamSession':
                return withDayEvents(renderExamPageContent(date), date);
        }

        // Обычный день
        const di = dayIndex(date);
        const { freqFiltered, lessons, allDay, pins, weekStart, dayIso } = regularDay(date);

        if (lessons.length === 0) {
            // При полнодневном занятии «Нет занятий» спорило бы с его карточкой.
            const subtitle = allDay.length ? null : s.noLessons;
            const page = statusPage(date, { title: s.daysFull[di], subtitle, colorClass: 'primary' });
            allDay.forEach(a => page.appendChild(allDayCard(a)));
            return withDayEvents(page, date);
        }

        const ownerKey = owner();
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
        allDay.forEach(a => list.appendChild(allDayCard(a)));
        const events = dayEventsInList(list, date, lessons);
        let prevEnd = null;
        lessons.forEach((lesson, index) => {
            const range = parseTimeRange(lesson.time);
            if (range && prevEnd != null && range.start - prevEnd >= 30) {
                list.appendChild(
                    el('div.lesson-gap', null,
                        el('span', null, `${s.lessonGap} ${formatDuration(range.start - prevEnd)}`),
                    ),
                );
            }
            events.before(range?.start);
            const conflicts = freqFiltered.filter(l => l.time === lesson.time);
            const isPinned = isLessonPinned(lesson, conflicts, pins, weekStart, dayIso);
            const note = findNote(ownerKey, lesson.subject, date)?.text || null;
            list.appendChild(renderLessonCard(lesson, date, {
                dayMinutesNow,
                isLessonToday: isToday,
                isFirstUpcoming: index === firstUpcomingIdx,
                conflicts, isPinned, note,
                previousLesson: lessons[index - 1] || null,
            }));
            if (range) prevEnd = range.end;
        });
        events.finish();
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
        pagerTrack.style.transform = (direction > 0) !== isRtl()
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
        // Обновление посреди анимации возвращает слоту соседний день: тогда страницу рисуем заново.
        const target = direction > 0 ? slotNext : slotPrev;
        const newCenterNode = +target._date === +newDate && target.firstChild || renderPageContent(newDate);
        if (direction > 0) {
            // slotNext (где уже отрендерен newDate) становится новым
            // центром, slotCenter (старый pivot) — новым prev'ом.
            const prevDate = addDays(newDate, -1);
            slotCenter.replaceChildren(newCenterNode);
            slotCenter._date = +newDate;
            slotPrev.replaceChildren(oldCenterNode || renderPageContent(prevDate));
            slotPrev._date = +prevDate;
            const nextDate = addDays(newDate, 1);
            slotNext.replaceChildren(renderPageContent(nextDate));
            slotNext._date = +nextDate;
        } else {
            const nextDate = addDays(newDate, 1);
            slotCenter.replaceChildren(newCenterNode);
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
            if (evt?.cancelable) evt.preventDefault();
        };
        const onEnd = (x) => {
            if (startX == null) { return; }
            const dx = x - startX;
            startX = null;
            if (!tracking) return;
            tracking = false;
            if (Math.abs(dx) > SWIPE_THRESHOLD_PX) {
                animateTo(addDays(pivot, (dx < 0) !== isRtl() ? 1 : -1));
            } else {
                pagerTrack.style.transition = `transform ${PAGE_ANIM_MS}ms cubic-bezier(.2,.7,.2,1)`;
                pagerTrack.style.transform = 'translateX(-33.3333%)';
            }
        };

        pagerHost.addEventListener('touchstart', (e) => { const t = e.touches[0]; onStart(t.clientX, t.clientY); }, { passive: true });
        pagerHost.addEventListener('touchmove',  (e) => { const t = e.touches[0]; onMove(t.clientX, t.clientY, e); }, { passive: false });
        pagerHost.addEventListener('touchend',   (e) => onEnd(e.changedTouches[0].clientX));
        pagerHost.addEventListener('touchcancel', () => { startX = null; tracking = false; });
    }

    // Свайп по полосе — соседняя неделя, тот же день недели.
    function attachStripDrag() {
        let startX = null, startY = null;
        let tracking = false;

        tabsRowEl.addEventListener('pointerdown', (e) => {
            if (e.pointerType === 'mouse' && e.button !== 0) return;
            startX = e.clientX; startY = e.clientY;
            tracking = false;
            stripDragged = false;
        });
        tabsRowEl.addEventListener('pointermove', (e) => {
            if (startX == null || tracking) return;
            const dx = e.clientX - startX;
            if (Math.abs(dx) < 8) return;
            if (Math.abs(e.clientY - startY) > Math.abs(dx)) { startX = null; return; }
            tracking = true;
            stripDragged = true;
            tabsRowEl.setPointerCapture(e.pointerId);
        });
        const end = (e) => {
            if (startX == null) return;
            const dx = e.clientX - startX;
            startX = null;
            if (!tracking) return;
            tracking = false;
            if (Math.abs(dx) > WEEK_SWIPE_PX) animateTo(addDays(pivot, (dx < 0) !== isRtl() ? 7 : -7), 'strip');
        };
        tabsRowEl.addEventListener('pointerup', end);
        tabsRowEl.addEventListener('pointercancel', () => { startX = null; tracking = false; });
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
        const week = wt === 'NUMERATOR' ? s.numerator : wt === 'DENOMINATOR' ? s.denominator : '';
        weekTypeTextEl.textContent = [week, viewed ? t('temporaryView') : ''].filter(Boolean).join(' · ');
    }

    function refresh() {
        renderDateTabs();
        renderBanner();
        refillPagerSlots();
        renderWeekType();
        updateHomeBtnVisibility();
    }

    // Когда показанное загружено в этот заход – для плашки «сохранённое от…».
    let loadedAt = 0;
    // Когда получены экзамены группы на экране: они могут быть старше самих пар.
    let examsAt = 0;
    // Плашка, если экзамены обновить не вышло, а прежние остались на экране.
    const KEPT = 'kept';   // сервер ответил, но экзамены остались прежние
    const examsStale = e => e && state.examState?.exams?.length
        ? { since: examsAt || Date.now(), offline: e !== KEPT && !(e instanceof ApiError) } : null;

    // Номер загрузки: опоздавший ответ (или сбой) прежней не затирает свежую.
    let loadSeq = 0;

    // Загрузка данных субъекта (заочка/препод): пары по датам + при
    // наличии очного источника — недельная сетка и экзамены преподавателя.
    async function loadSubjectData() {
        const seq = ++loadSeq;
        state.loading = true;
        state.error = null;
        refillPagerSlots();
        const cached = await store.getJson(CACHE_KEYS.calendar, null);
        state.academicCalendar = cached?.calendar || null;
        try {
            const [weekType, weekCalendar] = await Promise.all([
                api.weekType().catch(() => ({ type: 'UNKNOWN' })),
                api.weekCalendar().catch(() => []),
            ]);
            if (seq !== loadSeq) return;
            // Как у очной группы: сбой не стирает известное, а без типа недели считаем сами –
            // иначе показались бы пары обоих типов сразу.
            if (weekCalendar?.length) state.weekCalendar = weekCalendar;
            const calendarType = weekTypeForDate(today, today, 'UNKNOWN', state.weekCalendar);
            if (calendarType !== 'UNKNOWN') state.weekType = calendarType;
            else if (weekType.type && weekType.type !== 'UNKNOWN') state.weekType = weekType.type;
            if (state.weekType === 'UNKNOWN') state.weekType = fallbackWeekType(today);
            if (subject.kind === 'extramural') {
                const lessons = await loadZaochLessons(api, ZAOCH_GROUP_SECTIONS, subject.name);
                if (seq !== loadSeq) return;
                state.zaochLessons = lessons;
            } else {
                // Источники независимы: сбой одного не прячет остальные. Без экзаменов расписание
                // не устаревшее, а вот прежние экзамены на экране – да.
                let failure = null;
                const part = p => p.catch(e => { failure = e; return undefined; });
                const fullTime = Number.isFinite(subject.fullTimeId) && subject.fullTimeName;
                const [zaoch, week, exams] = await Promise.all([
                    subject.extramuralKey ? part(loadZaochLessons(api, ZAOCH_TEACHER_SECTIONS, subject.extramuralKey)) : [],
                    fullTime ? part(api.teacherSchedule(subject.fullTimeId, subject.fullTimeName)) : null,
                    fullTime ? api.teacherExams(subject.fullTimeId, subject.fullTimeName).catch(e => {
                        if (state.teacherExams.length) failure = e;
                        return null;
                    }) : null,
                ]);
                if (seq !== loadSeq) return;
                if (zaoch) state.zaochLessons = zaoch;
                // Удачный пустой ответ очищает сетку, сбой – оставляет прежнюю.
                if (week !== undefined) state.teacherWeek = week;
                if (exams) state.teacherExams = exams.exams || [];
                if (failure) throw failure;
            }
            state.stale = null;
            loadedAt = Date.now();
        } catch (e) {
            if (seq !== loadSeq) return;
            // Как у очной группы: загруженное остаётся с плашкой, пусто – ошибка с «Повторить».
            state.error = errorText(e);
            if (subjectDataReady()) state.stale = { since: loadedAt || Date.now(), offline: !(e instanceof ApiError) };
        } finally {
            if (seq === loadSeq) {
                state.loading = false;
                refresh();
            }
        }
    }

    // Складываем то, что показываем, чтобы следующий заход начался
    // мгновенно и пережил отсутствие сети. Запись не ждём.
    // Просмотр кэш только читает: своя группа могла смениться, пока он открыт.
    function cacheSchedule() {
        if (!isGroup || viewOnly || viewed || unnamed() || !(state.schedule?.days || []).length) return;
        store.setJson(CACHE_KEYS.schedule, {
            groupId: selectedGroup.id,
            groupName: selectedGroup.name,
            schedule: state.schedule,
            weekType: state.weekType,
            weekCalendar: state.weekCalendar,
            examState: state.examState,
            cachedAt: Date.now(),
            examsAt,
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

    // Показать вместо чужой группы из ссылки свою: выбор не менялся, экран просто строится заново.
    function leaveView() {
        // Уходящий экран живёт ещё на время анимации: просмотр уже сброшен или сменён – не трогаем маршрут.
        if (appState.viewSubject.get() !== subject) return;
        appState.viewSubject.set(null);
        navigate('#/schedule', { replace: true });
    }

    /** Ссылка принесла только id, и справочник его ещё не назвал. */
    const unnamed = () => isGroup && subject.name.startsWith('#');

    /** Имя группы из ссылки по справочнику, чужой – и календарь. */
    function applyLinkName(groups) {
        const found = !disposed && groupFromLink(groups || [], subject.id, subject.linkName);
        if (!found?.name) return;
        if (linkMissed(subject, found)) {
            if (appState.selectedSubject.get() !== subject) return;
            appState.selectedSubject.set({ kind: 'group', id: found.id, name: found.name });
            // Уходящий экран живёт ещё на время анимации: с нового обратно не тянем.
            if (!['/', '/schedule'].includes(parseHash().path)) return;
            appState.openDate.set(new Date(pivot));
            navigate('#/schedule', { replace: true });
            return;
        }
        if (unnamed()) {
            // Свою могла уже назвать проверка при старте (main.js).
            if (!viewOnly && appState.selectedSubject.get() === subject) {
                appState.selectedSubject.set({ kind: 'group', id: subject.id, name: found.name });
            }
            subject.name = selectedGroup.name = found.name;
            titleEl.textContent = found.name;
            // Расписание могло прийти раньше имени – без имени его не сохраняли.
            if (loadedAt && !state.stale) cacheSchedule();
            refresh();
            // Беседа ищется по имени группы, до этого его не было.
            reloadRollcalls();
            autoSetup().catch(() => {});
            findViewCalendar();
        }
    }

    /** Календарь группы просмотра – по её имени: справочник мог не ответить, а прежний id – достаться другой. */
    function findViewCalendar() {
        if (!(viewOnly || viewed) || unnamed() || state.academicCalendar) return;
        findCalendar(subject.name).then(c => {
            if (!c || disposed) return;
            state.academicCalendar = c.calendar;
            refresh();
        }).catch(() => {});
    }

    async function loadAll(force = false) {
        if (nonGroup) return loadSubjectData();
        const seq = ++loadSeq;
        state.loading = true;
        state.error = null;
        refillPagerSlots();

        const [cached, seen, builtFor] = await Promise.all([
            store.getJson(CACHE_KEYS.calendar, null),
            getSeenYear(),
            store.getJson(AUTO_SETUP_GROUP_KEY, null),
        ]);
        // В кэше календарь своей группы; чужой ищется ниже, когда известно её имя. После смены группы
        // там ещё график прежней: свой экран его перестроит, а просмотр только читает.
        const cacheFits = viewed ? cached && (cached.group ?? builtFor) === subject.name : true;
        if (!viewOnly && cacheFits) state.academicCalendar = cached?.calendar || null;
        findViewCalendar();
        state.yearTransitionSeen = seen || null;

        // Расписание из кэша показываем сразу, не дожидаясь сети, и
        // обновляем в фоне — как loadFromCacheOrFetch в мобилке. Пустое
        // расписание за кэш не считаем: обычно оно осталось от мёртвого
        // id группы, и чинит его только поход в сеть.
        // Кэш хранит расписание своей группы – у чужой его нет. Просмотр в кэш не пишет, и то, что
        // он уже показал (loadedAt), не старее.
        const cachedSchedule = viewOnly || (viewed && loadedAt) ? null : await cachedScheduleOf(selectedGroup);
        const hasUsableCache = (cachedSchedule?.schedule?.days || []).length > 0;
        if (hasUsableCache && seq === loadSeq) {
            state.schedule = cachedSchedule.schedule;
            state.weekCalendar = cachedSchedule.weekCalendar || [];
            state.weekType = cachedWeekType(cachedSchedule, today);
            state.examState = cachedSchedule.examState || null;
            examsAt = cachedSchedule.examsAt || cachedSchedule.cachedAt || 0;
            if (viewed) loadedAt = cachedSchedule.cachedAt || 0;
            state.loading = false;
            refresh();
        }

        let groupsError = null;
        // Сбой экзаменов не прячет и не стирает из кэша уже известные – как в мобилке.
        const keptExams = state.examState || cachedSchedule?.examState || null;
        examsAt ||= cachedSchedule?.examsAt || cachedSchedule?.cachedAt || 0;
        let examsError = null;
        try {
            const [schedule, weekType, weekCalendar, examState, allGroups] = await Promise.all([
                api.schedule(selectedGroup),
                api.weekType().catch(() => ({ type: 'UNKNOWN' })),
                api.weekCalendar().catch(() => []),
                api.exams(selectedGroup).catch(e => { examsError = e; return keptExams; }),
                // Имя группы из ссылки – сразу, даже если само расписание не загрузится.
                api.groups().then(groups => { applyLinkName(groups); return groups; })
                    .catch(e => {
                        groupsError = e;
                        if (unnamed()) setTimeout(() => api.groups().then(applyLinkName).catch(() => {}), 5000);
                        return [];
                    }),
            ]);
            // Пока шёл запрос, экран сняли (сменили группу) — не пишем его кэш
            // поверх кэша новой группы и не трогаем её выбор ниже.
            if (disposed) return;
            if (seq !== loadSeq) return force ? undefined : autoSetup();
            // Пусто и без справочника не отличить «нет такой группы» от сбоя МАДИ – это сбой.
            if (viewOnly && groupsError && !(schedule?.days || []).length) throw groupsError;
            // У чужой группы кэша нет, но на экране может быть загруженное в этот заход.
            const picked = freshOrCachedSchedule(schedule, cachedSchedule ?? { schedule: state.schedule, cachedAt: loadedAt });
            state.schedule = picked.schedule;
            // Порядок важен и повторяет ScheduleViewModel.refreshFromNetwork:
            // UNKNOWN от эндпоинта не затирает уже известное (например, из
            // кэша), календарь точнее эндпоинта и перебивает его, и только
            // если оба молчат — считаем сами. Иначе shouldShowLesson при
            // UNKNOWN пропускает и числитель, и знаменатель, и день
            // показывает вдвое больше пар, чем есть.
            const fetchedWeekType = weekType.type || 'UNKNOWN';
            if (fetchedWeekType !== 'UNKNOWN') state.weekType = fetchedWeekType;
            // Сбой календаря не стирает известный – ни с экрана, ни из кэша.
            if (weekCalendar?.length) state.weekCalendar = weekCalendar;
            const calendarWeekType = weekTypeForDate(today, today, 'UNKNOWN', state.weekCalendar);
            if (calendarWeekType !== 'UNKNOWN') state.weekType = calendarWeekType;
            if (state.weekType === 'UNKNOWN') state.weekType = fallbackWeekType(today);
            const keepExams = keepsKnownExams(keptExams, examState, isoDate(today));
            state.examState = keepExams ? keptExams : examState;
            state.allGroups = Array.isArray(allGroups) ? allGroups : [];
            if (!examsError && !keepExams) examsAt = Date.now();
            state.stale = picked.stale || examsStale(examsError || (keepExams && KEPT));
            if (!picked.stale) loadedAt = Date.now();
            // Прежний кэш вместо пустого ответа не перезаписываем: он выглядел бы сегодняшним.
            // Свежие экзамены в нём всё же обновляем.
            if (!picked.stale) cacheSchedule();
            else if (!viewed && cachedSchedule && !examsError && !keepExams) {
                // Поверх сохранённого сейчас: другая вкладка могла записать и пары новее, и другую группу.
                store.updateJson(CACHE_KEYS.schedule, (saved = cachedSchedule) => (saved.groupId === cachedSchedule.groupId
                    && saved.groupName === cachedSchedule.groupName && !keepsKnownExams(saved.examState, examState, isoDate(today))
                    ? { ...saved, examState, examsAt } : saved)).catch(() => {});
            }
            // Id из ссылки, которого нет в справочнике и с пустым расписанием, не показываем –
            // возвращаем свою группу. Справочник не ответил – имя спросим ещё раз.
            if (viewOnly && unnamed() && !groupsError && !(state.schedule?.days || []).length) {
                leaveView();
                return;
            }
        } catch (e) {
            // Сеть отвалилась, но кэш уже нарисован — вместо экрана ошибки
            // оставляем его и подписываем плашкой, от какого он числа.
            // ApiError — сервер ответил, но МАДИ нет; иначе не дошёл запрос.
            if (seq !== loadSeq) {
                // Экраном распоряжается более новая загрузка.
            } else if ((state.schedule?.days || []).length) {
                const since = cachedSchedule?.cachedAt || loadedAt || Date.now();
                state.stale = {
                    since: state.examState?.exams?.length ? Math.min(since, examsAt || since) : since,
                    offline: !(e instanceof ApiError),
                };
            } else {
                state.error = errorText(e);
            }
        } finally {
            // Снятый экран не пишет свой итог поверх итога нового.
            if (seq === loadSeq && !disposed) {
                state.loading = false;
                recomputeYearTransition();
                noteLoad();
                refresh();
            }
        }
        if (disposed) return;

        // МАДИ каждый учебный год заводит группы заново, и id меняются. Расписание сервер нашёл
        // по имени – здесь запоминаем новый id.
        // Выбор мог смениться без перерисовки (опоздавшее облако) – чужой не перебиваем.
        const own = appState.selectedSubject.get();
        if (!viewOnly && own?.kind === 'group' && own.id === selectedGroup.id && own.name === selectedGroup.name) {
            const same = state.allGroups.filter(g => g.name === own.name);
            if (same.length && !same.some(g => g.id === own.id)) {
                selectedGroup.id = same[0].id;
                appState.selectedSubject.set({ kind: 'group', id: same[0].id, name: own.name });
                noteLoad();
            }
        }

        // Кнопка «Обновить» и pull-to-refresh автонастройку не дёргают —
        // как и мобильный refresh(), он передаёт autoSetupCalendar = false.
        if (!force) await autoSetup();
    }

    // Авто-настройка при первом запуске: если кэша календаря/учебного плана ещё нет,
    // пытаемся вывести его из имени группы (та же логика, что у мобильного
    // CalendarRepository.tryAutoSetup). Работает в фоне – когда
    // удаётся, перечитываем из store и перерисовываем, чтобы статусные страницы (каникулы
    // / сессия / практика) начали показываться без участия пользователя.
    //
    // Прошлая версия кэшировала пустой placeholder, когда МАДИ не вернул
    // данных; считаем это тоже "не настроено" и пробуем снова.
    // Один заход на группу за сессию: если МАДИ данных не отдаёт,
    // иначе три запроса уходили бы на каждое открытие расписания
    // (мобилка помнит попытку в autoSetupAttemptedForGroup).
    async function autoSetup() {
        // Группу из ссылки настраиваем, когда узнали её имя (applyLinkName). Просмотр ничего не настраивает.
        if (viewOnly || viewed || unnamed() || autoSetupTriedFor === selectedGroup.name) return;
        const name = selectedGroup.name;
        autoSetupTriedFor = name;
        const isCurrent = () => {
            if (appState.selectedGroup.get()?.name === name) return true;
            // Настройку бросили на полпути: вернутся к группе – начнём заново.
            if (autoSetupTriedFor === name) autoSetupTriedFor = null;
            return false;
        };

        const builtForGroup = await store.getJson(AUTO_SETUP_GROUP_KEY, null);
        if (!isCurrent()) return;
        const groupChanged = builtForGroup !== name;
        // Прервут посередине – план и график останутся ничьими, и следующий заход соберёт их заново.
        if (groupChanged) await store.setJson(AUTO_SETUP_GROUP_KEY, '');
        if (!isCurrent()) return;
        let calendarReady = null;
        if (groupChanged || !hasUsefulCalendar(state.academicCalendar)) {
            if (state.academicCalendar) await store.remove(CACHE_KEYS.calendar);
            state.academicCalendar = null;
            calendarReady = tryAutoSetupCalendar(name, isCurrent).then(async (ok) => {
                if (!isCurrent()) return false;
                reportAutoSetup('calendar', ok);
                if (!ok) return false;
                const fresh = await store.getJson(CACHE_KEYS.calendar, null);
                state.academicCalendar = fresh?.calendar || null;
                recomputeYearTransition();
                refresh();
                return true;
            });
        }
        // Авто-настройка учебного плана идёт параллельно; обратной связи в UI не нужно, потому что
        // экран учебного плана читает из CloudStorage напрямую.
        const cachedCur = await store.getJson(CACHE_KEYS.curriculum, null);
        if (!isCurrent()) return;
        if (groupChanged || !hasUsefulCurriculum(cachedCur?.curriculum)) {
            if (cachedCur) await store.remove(CACHE_KEYS.curriculum);
            tryAutoSetupCurriculum(name, isCurrent)
                .then(ok => { if (isCurrent()) reportAutoSetup('curriculum', ok); });
        }
        if (!isCurrent()) return;
        await store.setJson(AUTO_SETUP_GROUP_KEY, name);
        // После метки: без неё график для бота считается чужим.
        calendarReady?.then(ok => { if (ok) syncNotifications(); });
    }

    // Зеркало reportAutoSetup из ScheduleViewModel: без него в дашборде
    // «сколько групп настраивается само» видно только мобилку.
    function reportAutoSetup(source, ok) {
        analyticsEvent('auto_setup', 'Schedule', { source, outcome: ok ? 'ok' : 'failed' });
    }

    // Зеркало ScheduleViewModel.hasUsefulCalendar: график закончившегося
    // учебного года тоже перезапрашиваем.
    function hasUsefulCalendar(c) {
        if (!c || !((c.semesters && c.semesters.length > 0) || (c.meta?.standard?.length > 0))) return false;
        const start = c.meta?.semester1Start;
        return !start || isoDate(todayLocal()) < plusYear(start);
    }
    function hasUsefulCurriculum(c) {
        return !!c && ((c.disciplines && c.disciplines.length > 0) || (c.meta?.standard?.length > 0));
    }

    weekTypeTextEl = el('span');
    // Числитель/знаменатель — только у очной группы.
    const titleEl = el('div', null, subjectTitle);
    const titleNode = nonGroup
        ? el('div', null, titleEl)
        : el('div', null,
            titleEl,
            el('div.topbar-title-sub', null, weekTypeTextEl),
        );
    const homeBtn = iconButton({
        label: t('today'),
        glyph: icons.home(),
        onClick: () => { if (!isSameDate(pivot, today)) animateTo(new Date(today), 'home'); },
    });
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
    dateInput.addEventListener('pointerdown', () => { dateInput.value = isoDate(pivot); });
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
    function updateHomeBtnVisibility() {
        homeBtn.style.display = isSameDate(pivot, today) ? 'none' : '';
    }
    // Стартовать можно и не с сегодня — с даты из карточки бота.
    updateHomeBtnVisibility();
    const refreshBtn = iconButton({ label: t('refresh'), glyph: icons.refresh(), onClick: () => loadAll(true) });

    const screen = scaffold({
        topBar: topBar({
            title: titleNode,
            onBack: viewed ? back : null,
            actions: [calendarBtn, homeBtn, refreshBtn],
        }),
        children: [tabsRowEl, bannerHostEl, pagerHost],
    });
    screen.classList.add('schedule-screen');

    attachPagerDrag();
    attachStripDrag();

    // Снег держится за плитки дней недели и карточки на всех трёх страницах пейджера.
    if (winter) {
        snow = attachSnow(() => {
            const out = [];
            tabsTrackEl.querySelectorAll('.week-day').forEach((node, i) =>
                out.push({ key: snowDayKey(addDays(shownMonday, i)), el: node, kind: 'day' }));
            for (const slot of [slotPrev, slotCenter, slotNext]) {
                slot.querySelectorAll('.lesson-card').forEach((node, i) =>
                    out.push({ key: `${slot._date}#${i}`, el: node, kind: 'card' }));
            }
            // снег ложится и на нижнее меню, пока открыто расписание
            const bar = document.querySelector('.tab-bar');
            if (bar && document.body.classList.contains('has-tab-bar')) out.push({ key: 'bar', el: bar, kind: 'bar' });
            return out;
        }, () => tabsRowEl.getBoundingClientRect().bottom, () => tabsRowEl.getBoundingClientRect().top);
    }

    // Тикер для живой полоски прогресса пары — раз в 30 секунд
    // перерисовываем текущий слот, если он показывает сегодняшний день.
    const tick = setInterval(() => {
        state.currentMinute = currentMinutes();
        const now = todayLocal();
        if (!isSameDate(now, today)) {
            // Наступили новые сутки: вчерашний день не должен оставаться «сегодня»
            // с подсветкой идущих пар, а с понедельником меняется и тип недели —
            // его берём заново вместе с остальным.
            // Известный тип относится к прошлому дню: на новой неделе он другой, а сеть может не ответить.
            state.weekType = weekTypeForDate(today, now, state.weekType, state.weekCalendar);
            today = now;
            updateHomeBtnVisibility();
            renderDateTabs();
            refillPagerSlots();
            loadAll();
            return;
        }
        if (isSameDate(pivot, today)) {
            slotCenter.replaceChildren(renderPageContent(pivot));
        }
        // Пока перекличка идёт, счётчики под парой меняются; не загрузившуюся историю пробуем снова.
        const chat = chatOfSubject(rollcallChats.get(), subject);
        if (chat && rollcallHistoryStale(chat.id)) reloadRollcalls();
    }, 30_000);

    bootNotesPins().then(() => refillPagerSlots());
    const unsubNotes = notesAtom.subscribe(() => refillPagerSlots());
    const unsubEvents = eventsAtom.subscribe(() => refillPagerSlots());
    // Справочник пришёл проверке при старте, а здешний запрос мог и не дойти.
    const unsubGroups = appState.linkGroups.subscribe(applyLinkName);
    function reloadRollcalls() {
        const chat = chatOfSubject(rollcallChats.get(), subject);
        if (chat) loadRollcallHistory(chat.id).catch(() => {});
    }
    const unsubRollcallChats = rollcallChats.subscribe(reloadRollcalls);
    const unsubRollcalls = rollcallHistory.subscribe(() => refillPagerSlots());
    const unsubPins  = pinsAtom.subscribe(() => { refillPagerSlots(); renderDateTabs(); });

    let detachPullRefresh = null;
    queueMicrotask(() => {
        const scrollEl = screen.querySelector('.screen-body');
        if (scrollEl) detachPullRefresh = attachPullRefresh(scrollEl, () => loadAll(true));
    });

    // Роутер зовёт dispose, когда снимает экран (router.js).
    screen.dispose = () => {
        disposed = true;
        clearInterval(tick);
        unsubNotes(); unsubPins(); unsubEvents(); unsubGroups(); unsubRollcallChats(); unsubRollcalls();
        detachPullRefresh?.();
        snow?.dispose();
    };

    loadAll();
    renderDateTabs();
    renderBanner();
    renderWeekType();
    refillPagerSlots();

    return screen;
}
