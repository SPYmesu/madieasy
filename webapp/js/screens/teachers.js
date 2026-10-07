import { el, topBar, scaffold, spinner, emptyState, button, textField } from '../components.js';
import { api, ApiError } from '../api.js';
import { t, currentStrings } from '../i18n.js';
import { back, navigate } from '../router.js';
import { store } from '../cache.js';
import { attachPullRefresh } from '../pull-refresh.js';
import {
    dateFromIso, formatDateDot, currentWeekType, dayIndexOfName, shouldShowLesson,
    todayLocal, startOfWeek, addDays,
} from '../dateutil.js';
import { icons } from '../icons.js';
import { roomBadge } from '../nav-helpers.js';
import { event as analyticsEvent } from '../analytics.js';
import {
    mergeTeachers, loadZaochTeacherKeys, loadZaochLessons, ZAOCH_TEACHER_SECTIONS,
    teacherHref,
    searchMatches,
} from '../subject.js';

const FAVORITES_KEY = 'app.favoriteTeachers';

// Стабильный ключ избранного: очный id, а у заочного-only препода — его ключ.
function favKey(t) {
    return t.fullTimeId != null ? `id:${t.fullTimeId}` : `ex:${t.extramuralKey}`;
}

// Храним субъект-подобный объект; старую схему {id,name} мигрируем на чтении.
async function getFavorites() {
    const raw = await store.getJson(FAVORITES_KEY, []) || [];
    return raw.map(f => (f.displayName != null || f.fullTimeId != null)
        ? f
        : { displayName: f.name, fullTimeId: f.id, fullTimeName: f.name, extramuralKey: '' });
}
async function isFavorite(teacher) {
    const list = await getFavorites();
    return list.some(f => favKey(f) === favKey(teacher));
}
async function toggleFavorite(teacher) {
    const list = await getFavorites();
    const idx = list.findIndex(f => favKey(f) === favKey(teacher));
    if (idx >= 0) list.splice(idx, 1);
    else list.push(teacher);
    await store.setJson(FAVORITES_KEY, list);
    return idx < 0; // новое состояние: true если добавили
}

export async function renderTeacherSearch(params) {
    const initialQuery = params?.query || '';
    const state = {
        query: initialQuery,
        all: [],       // ScheduleSubject.Teacher-подобные
        favs: [],
        loading: true,
        error: null,
    };

    const listEl = el('div.group-list');

    function renderList() {
        listEl.replaceChildren();
        const q = state.query.trim().toLowerCase();
        const all = q ? state.all.filter(x => searchMatches(x.displayName, q)) : state.all;

        if (!q && state.favs.length > 0) {
            listEl.appendChild(el('div.section-title', null, '★'));
            for (const teacher of state.favs) listEl.appendChild(makeTeacherCard(teacher, true));
        }
        if (state.loading) {
            // Пока список едет, экран был пустым: ни списка, ни признака
            // загрузки. В мобильном поиске на этом месте крутилка.
            listEl.appendChild(el('div.center-pad', null, spinner()));
            return;
        }
        if (state.error && all.length === 0 && !state.loading) {
            // Без этой ветки при упавшем api.teachers() человек видел
            // просто пустой список и не мог даже повторить попытку.
            listEl.appendChild(emptyState({
                title: t('loadingError'),
                subtitle: state.error,
                action: button({ label: t('retry'), onClick: load }),
            }));
            return;
        }
        if (all.length === 0 && !state.loading) {
            listEl.appendChild(emptyState({ subtitle: t('nothingFound') }));
            return;
        }
        for (const teacher of all) listEl.appendChild(makeTeacherCard(teacher, false));
    }

    function makeTeacherCard(teacher, isFav) {
        return el('div.card.clickable.group-card', {
            onClick: () => navigate(teacherHref(teacher)),
        },
            isFav ? el('span.fav-star', null, icons.star()) : null,
            el('span.group-name', null, teacher.displayName),
        );
    }

    async function load() {
        state.loading = true;
        state.error = null;
        renderList();
        try {
            const [fullTime, extramural, favs] = await Promise.all([
                api.teachers(),
                // Заочная статика может быть не выложена — это не повод
                // терять весь очный список, как было с общим Promise.all.
                loadZaochTeacherKeys(api).catch(() => []),
                getFavorites(),
            ]);
            state.all = mergeTeachers(fullTime, extramural);
            state.favs = favs;
        } catch (e) {
            state.error = e instanceof ApiError && e.code === 'madi_unavailable'
                ? t('networkErrorMessage')
                : (e.message || t('loadingError'));
        } finally {
            state.loading = false;
            renderList();
        }
    }

    const search = textField({
        placeholder: t('teacherSearchHint'),
        value: initialQuery,
        onInput: (v) => { state.query = v; renderList(); },
    });

    load();

    return scaffold({
        topBar: topBar({ title: t('teacherSearchTitle'), onBack: back }),
        children: [search, listEl],
    });
}

export async function renderTeacherSchedule(params) {
    const rawId = params?.id;
    const fullTimeId = parseInt(rawId, 10);
    const displayName = params?.name || '';
    const fullTimeName = params?.ftName || '';
    const extramuralKey = params?.exKey || '';
    const hasFullTime = Number.isFinite(fullTimeId) && !!fullTimeName;

    // Субъект для избранного — id только у очных, у заочных-only ключ.
    const subject = {
        displayName,
        fullTimeId: hasFullTime ? fullTimeId : null,
        fullTimeName: hasFullTime ? fullTimeName : null,
        extramuralKey,
    };
    const canFavorite = hasFullTime || !!extramuralKey;

    try { analyticsEvent('teacher_schedule_viewed', 'TeacherSchedule', { teacher: displayName }); } catch {}

    const state = {
        mode: 'schedule', // 'schedule' | 'exams'
        schedule: null,
        zaoch: [],
        exams: null,
        loaded: false,
        loading: true,
        error: null,
        empty: false,
        isFav: canFavorite ? await isFavorite(subject) : false,
        // Без недели в одном списке стояли пары и числителя, и знаменателя,
        // и нельзя было понять, где преподаватель будет завтра.
        currentWeekType: await currentWeekType(),
        weekType: null,
    };
    state.weekType = state.currentWeekType;

    const body = el('div');

    const starBtn = canFavorite ? el('button.icon-btn', {
        onClick: async () => {
            state.isFav = await toggleFavorite(subject);
            starBtn.replaceChildren(state.isFav ? icons.star() : icons.starOutline());
            starBtn.classList.toggle('starred', state.isFav);
        },
        'aria-label': 'favorite',
    }, state.isFav ? icons.star() : icons.starOutline()) : null;
    if (starBtn && state.isFav) starBtn.classList.add('starred');

    const toggleBtn = hasFullTime ? el('button.btn.btn-text.topbar-toggle', {
        onClick: () => {
            state.mode = state.mode === 'schedule' ? 'exams' : 'schedule';
            toggleBtn.textContent = state.mode === 'schedule' ? t('examScheduleTitle') : t('scheduleTitle');
            render();
            ensureExams();
        },
    }, t('examScheduleTitle')) : null;

    async function load() {
        state.loading = true;
        state.error = null;
        render();
        // Источники независимы: падение одного не должно уносить пары
        // другого, поэтому ошибку каждый ловит себе.
        let failure = null;
        const fail = (e) => {
            failure = e instanceof ApiError && e.code === 'madi_unavailable'
                ? t('networkErrorMessage')
                : (e.message || t('loadingError'));
        };
        const tasks = [];
        if (hasFullTime) {
            tasks.push(api.teacherSchedule(fullTimeId, fullTimeName)
                .then(x => state.schedule = x).catch(fail));
        }
        if (extramuralKey) {
            tasks.push(loadZaochLessons(api, ZAOCH_TEACHER_SECTIONS, extramuralKey)
                .then(x => state.zaoch = x).catch(fail));
        }
        await Promise.all(tasks);
        // «Пар нет» — не ошибка загрузки, и подписывать её заголовком
        // «Ошибка загрузки» с кнопкой повтора незачем.
        state.error = failure;
        state.empty = !failure && !state.schedule && state.zaoch.length === 0;
        state.loading = false;
        state.loaded = true;
        render();
    }

    async function ensureExams() {
        if (state.mode !== 'exams' || state.exams || !hasFullTime) return;
        state.loading = true; render();
        try {
            state.exams = await api.teacherExams(fullTimeId, fullTimeName);
        } catch (e) {
            state.error = e instanceof ApiError && e.code === 'madi_unavailable'
                ? t('networkErrorMessage')
                : (e.message || t('loadingError'));
        } finally {
            state.loading = false; render();
        }
    }

    // Пара внутри карточки дня — зеркало mobile TeacherLessonRow.
    function renderLesson(lesson) {
        const s = currentStrings();
        const typeChipColor = ({ LECTURE: 'secondary', PRACTICE: 'primary', LAB: 'tertiary', OTHER: 'muted', EXAM: 'error' })[lesson.type] || 'muted';
        const typeChipLabel = ({ LECTURE: s.lecture, PRACTICE: s.practice, LAB: s.lab, OTHER: s.lesson, EXAM: s.examLabel })[lesson.type] || s.lesson;
        const freqLabel = ({ WEEKLY: '', NUMERATOR: s.numerator, DENOMINATOR: s.denominator, NUMERATOR_MONTHLY: s.numeratorMonthly, DENOMINATOR_MONTHLY: s.denominatorMonthly })[lesson.frequency] || '';
        return el('div.teacher-lesson',
            null,
            el('div.lesson-time-row', null,
                el('span.lesson-time', null, lesson.time),
                lesson.room ? roomBadge(lesson.room) : null,
            ),
            el('div.lesson-subject', null, lesson.subject),
            el('div.teacher-lesson-chips', null,
                el(`span.lesson-chip lesson-chip-${typeChipColor}`, null, typeChipLabel),
                freqLabel ? el('span.lesson-chip lesson-chip-freq', null, freqLabel) : null,
                ...(lesson.groups || []).map(g => el('span.lesson-chip lesson-chip-group', null, g)),
            ),
        );
    }

    function weekTabs() {
        const s = currentStrings();
        return el('div.zaoch-tabs', null,
            ...[['NUMERATOR', s.numerator], ['DENOMINATOR', s.denominator]].map(([type, label]) =>
                el(`div.zaoch-tab${state.weekType === type ? '.active' : ''}`, {
                    onClick: () => { state.weekType = type; render(); },
                }, label)));
    }

    // Заочные пары препода за день — один общий блок, зеркало mobile ZaochDateCard.
    function zaochDateCard(dateKey, lessons) {
        const s = currentStrings();
        const [, m, d] = dateKey.split('-').map(Number);
        const card = el('div.zaoch-day-card');
        card.appendChild(el('div.zaoch-day-title', null, `${d} ${s.monthsGenitive[m - 1]}`));
        const sorted = lessons.slice().sort((a, b) => a.time.localeCompare(b.time));
        sorted.forEach((l, i) => {
            card.appendChild(el('div.zaoch-lesson-row', null,
                el('div.zaoch-lesson-time', null, l.time),
                el('div.zaoch-lesson-body', null,
                    el('div.zaoch-lesson-subject', null, l.subject),
                    l.who ? el('div.zaoch-lesson-meta', null, l.who) : null,
                    l.room ? el('div.zaoch-lesson-meta', null, roomBadge(l.room)) : null,
                    l.isExam ? el('div.zaoch-lesson-exam', null, s.examLabel) : null,
                ),
            ));
            if (i < sorted.length - 1) card.appendChild(el('div.zaoch-lesson-divider'));
        });
        return card;
    }

    function render() {
        body.replaceChildren();
        if (state.loading && !state.loaded) {
            body.appendChild(el('div.center-pad', null, spinner()));
            return;
        }
        if (state.error && !state.schedule && state.zaoch.length === 0) {
            body.appendChild(emptyState({
                title: t('loadingError'),
                subtitle: state.error,
                action: button({ label: t('retry'), onClick: load }),
            }));
            return;
        }
        if (state.empty) {
            body.appendChild(emptyState({ subtitle: t('noLessons') }));
            return;
        }

        if (state.mode === 'exams') {
            const exams = state.exams?.exams || [];
            if (state.loading && !state.exams) {
                body.appendChild(el('div.center-pad', null, spinner()));
                return;
            }
            if (state.exams?.type && state.exams.type.endsWith('NotYet')) {
                body.appendChild(emptyState({
                    title: t('dayStatusExamSession'),
                    subtitle: t('examsAvailableFrom').replace('{date}', formatDateDot(dateFromIso(state.exams.availableFrom))),
                }));
                return;
            }
            if (exams.length === 0) {
                body.appendChild(emptyState({ subtitle: t('dayStatusExamSessionStub') }));
                return;
            }
            const list = el('div.lesson-list');
            for (const exam of exams) {
                const dt = new Date(exam.dateTime);
                const hh = String(dt.getHours()).padStart(2, '0');
                const mm = String(dt.getMinutes()).padStart(2, '0');
                list.appendChild(el('div.lesson-card', null,
                    el('div.lesson-time-row', null,
                        el('span.lesson-time.exam-time', null,
                            `${dt.getDate()} ${currentStrings().monthsGenitive[dt.getMonth()]} ${dt.getFullYear()}, ${hh}:${mm}`),
                        exam.room ? roomBadge(exam.room) : null,
                    ),
                    el('div.lesson-subject', null, exam.subject),
                ));
            }
            body.appendChild(list);
            return;
        }

        // mode === 'schedule': очная недельная сетка + заочные пары по датам.
        const days = state.schedule?.days || [];
        const byDate = {};
        for (const z of state.zaoch) (byDate[z.date] ||= []).push(z);
        const dates = Object.keys(byDate).sort();

        if (days.length === 0 && dates.length === 0) {
            body.appendChild(emptyState({ subtitle: t('noLessons') }));
            return;
        }

        const s = currentStrings();
        if (state.schedule) body.appendChild(weekTabs());
        // Даты — той недели, что выбрана: текущей или следующей.
        const thisMonday = startOfWeek(todayLocal());
        const monday = state.weekType === state.currentWeekType ? thisMonday : addDays(thisMonday, 7);
        const list = el('div.zaoch-schedule');
        for (const day of days) {
            const lessons = day.lessons.filter(l => shouldShowLesson(l, state.weekType));
            if (lessons.length === 0) continue;
            const idx = dayIndexOfName(day.dayOfWeek);
            const date = idx >= 0 ? addDays(monday, idx) : null;
            const card = el('div.zaoch-day-card');
            card.appendChild(el('div.zaoch-day-title', null, date
                ? `${s.daysFull[idx]}, ${date.getDate()} ${s.monthsGenitive[date.getMonth()]}`
                : day.dayOfWeek));
            lessons.forEach((lesson, i) => {
                card.appendChild(renderLesson(lesson));
                if (i < lessons.length - 1) card.appendChild(el('div.zaoch-lesson-divider'));
            });
            list.appendChild(card);
        }
        if (dates.length > 0) {
            list.appendChild(el('div.section-title', null, t('educationExtramural')));
            for (const dk of dates) list.appendChild(zaochDateCard(dk, byDate[dk]));
        }
        body.appendChild(list);
    }

    const screen = scaffold({
        topBar: topBar({
            title: displayName,
            onBack: back,
            actions: [starBtn, toggleBtn].filter(Boolean),
        }),
        children: [body],
    });

    queueMicrotask(() => {
        const scrollEl = screen.querySelector('.screen-body');
        if (scrollEl) attachPullRefresh(scrollEl, async () => {
            if (state.mode === 'schedule') { state.schedule = null; state.zaoch = []; state.loaded = false; await load(); }
            else { state.exams = null; await ensureExams(); }
        });
    });

    load();
    return screen;
}
