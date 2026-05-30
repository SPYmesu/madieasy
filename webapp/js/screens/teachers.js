import { el, topBar, scaffold, spinner, emptyState, button, textField } from '../components.js';
import { api, ApiError } from '../api.js';
import { t, currentStrings } from '../i18n.js';
import { back, navigate } from '../router.js';
import { store } from '../cache.js';
import { attachPullRefresh } from '../pull-refresh.js';
import { icons } from '../icons.js';
import { event as analyticsEvent } from '../analytics.js';

const FAVORITES_KEY = 'app.favoriteTeachers';

async function getFavorites() {
    return await store.getJson(FAVORITES_KEY, []) || [];
}
async function isFavorite(id) {
    const list = await getFavorites();
    return list.some(t => t.id === id);
}
async function toggleFavorite(teacher) {
    const list = await getFavorites();
    const idx = list.findIndex(t => t.id === teacher.id);
    if (idx >= 0) list.splice(idx, 1);
    else list.push(teacher);
    await store.setJson(FAVORITES_KEY, list);
    return idx < 0; // new state: true if added
}

export async function renderTeacherSearch(params) {
    const initialQuery = params?.query || '';
    const state = {
        query: initialQuery,
        all: [],
        favs: [],
        loading: true,
        error: null,
    };

    const listEl = el('div.group-list');

    function renderList() {
        listEl.innerHTML = '';
        const q = state.query.trim().toLowerCase();
        const all = q ? state.all.filter(tc => tc.name.toLowerCase().includes(q)) : state.all;

        if (!q && state.favs.length > 0) {
            listEl.appendChild(el('div.section-title', null, '★ ' + t('teacherScheduleMenu')));
            for (const teacher of state.favs) {
                listEl.appendChild(makeTeacherCard(teacher, true));
            }
        }
        if (all.length === 0 && !state.loading) {
            listEl.appendChild(emptyState({ subtitle: t('noLessons') }));
            return;
        }
        for (const teacher of all) {
            listEl.appendChild(makeTeacherCard(teacher, false));
        }
    }

    function makeTeacherCard(teacher, isFav) {
        return el('div.card.clickable.group-card', {
            onClick: () => {
                navigate(`#/settings/teacher/${teacher.id}?name=${encodeURIComponent(teacher.name)}`);
            },
        },
            isFav ? el('span.fav-star', null, icons.star()) : null,
            el('span.group-name', null, teacher.name),
        );
    }

    async function load() {
        state.loading = true;
        state.error = null;
        renderList();
        try {
            const [all, favs] = await Promise.all([api.teachers(), getFavorites()]);
            state.all = all;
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
    const id = parseInt(params?.id, 10);
    const name = params?.name || '';
    if (Number.isFinite(id)) {
        try { analyticsEvent('teacher_schedule_viewed', 'TeacherSchedule', { teacherId: id, teacherName: name }); } catch {}
    }
    const state = {
        mode: 'schedule', // 'schedule' | 'exams'
        schedule: null,
        exams: null,
        loading: true,
        error: null,
        isFav: await isFavorite(id),
    };

    const body = el('div');
    const starBtn = el('button.icon-btn', {
        onClick: async () => {
            state.isFav = await toggleFavorite({ id, name });
            starBtn.innerHTML = '';
            starBtn.appendChild(state.isFav ? icons.star() : icons.starOutline());
            starBtn.classList.toggle('starred', state.isFav);
        },
        'aria-label': 'favorite',
    }, state.isFav ? icons.star() : icons.starOutline());
    if (state.isFav) starBtn.classList.add('starred');

    const toggleBtn = el('button.btn.btn-text.topbar-toggle', {
        onClick: () => {
            state.mode = state.mode === 'schedule' ? 'exams' : 'schedule';
            toggleBtn.textContent = state.mode === 'schedule' ? t('examScheduleTitle') : t('scheduleTitle');
            render();
            ensureLoaded();
        },
    }, t('examScheduleTitle'));

    async function ensureLoaded() {
        try {
            if (state.mode === 'schedule' && !state.schedule) {
                state.loading = true; render();
                state.schedule = await api.teacherSchedule(id, name);
            } else if (state.mode === 'exams' && !state.exams) {
                state.loading = true; render();
                state.exams = await api.teacherExams(id, name);
            }
        } catch (e) {
            state.error = e instanceof ApiError && e.code === 'madi_unavailable'
                ? t('networkErrorMessage')
                : (e.message || t('loadingError'));
        } finally {
            state.loading = false;
            render();
        }
    }

    function renderLesson(lesson) {
        const s = currentStrings();
        const typeChipColor = ({ LECTURE: 'secondary', PRACTICE: 'primary', LAB: 'tertiary', OTHER: 'muted' })[lesson.type] || 'muted';
        const typeChipLabel = ({ LECTURE: s.lecture, PRACTICE: s.practice, LAB: s.lab, OTHER: s.lesson })[lesson.type] || s.lesson;
        const freqLabel = ({ WEEKLY: '', NUMERATOR: s.numerator, DENOMINATOR: s.denominator, NUMERATOR_MONTHLY: s.numeratorMonthly, DENOMINATOR_MONTHLY: s.denominatorMonthly })[lesson.frequency] || '';
        return el('div.lesson-card',
            null,
            el('div.lesson-time-row',
                null,
                el('span.lesson-time', null, lesson.time),
                lesson.room ? el('span.lesson-room', null, lesson.room) : null,
            ),
            el('div.lesson-subject', null, lesson.subject),
            el('div.lesson-meta-row',
                null,
                el(`span.lesson-chip lesson-chip-${typeChipColor}`, null, typeChipLabel),
                freqLabel ? el('span.lesson-freq', null, freqLabel) : null,
            ),
            lesson.groups && lesson.groups.length > 0
                ? el('div.lesson-teacher', null, `${t('groupColumn')}: ${lesson.groups.join(', ')}`)
                : null,
        );
    }

    function render() {
        body.innerHTML = '';
        if (state.loading) {
            body.appendChild(el('div.center-pad', null, spinner()));
            return;
        }
        if (state.error) {
            body.appendChild(emptyState({
                title: t('loadingError'),
                subtitle: state.error,
                action: button({ label: t('retry'), onClick: ensureLoaded }),
            }));
            return;
        }

        if (state.mode === 'exams') {
            const exams = state.exams?.exams || [];
            if (state.exams && state.exams.type && state.exams.type.endsWith('NotYet')) {
                body.appendChild(emptyState({
                    title: t('dayStatusExamSession'),
                    subtitle: t('examsAvailableFrom').replace('{date}', state.exams.availableFrom),
                }));
                return;
            }
            if (exams.length === 0) {
                body.appendChild(emptyState({ subtitle: t('dayStatusExamSessionStub') }));
                return;
            }
            const list = el('div.lesson-list');
            for (const exam of exams) {
                const d = new Date(exam.dateTime);
                const hh = String(d.getHours()).padStart(2, '0');
                const mm = String(d.getMinutes()).padStart(2, '0');
                list.appendChild(el('div.lesson-card',
                    null,
                    el('div.lesson-time-row', null,
                        el('span.lesson-time.exam-time', null, `${d.getDate()}.${d.getMonth() + 1} ${hh}:${mm}`),
                        exam.room ? el('span.lesson-room', null, exam.room) : null,
                    ),
                    el('div.lesson-subject', null, exam.subject),
                ));
            }
            body.appendChild(list);
            return;
        }

        // mode === 'schedule'
        const days = state.schedule?.days || [];
        if (days.length === 0) {
            body.appendChild(emptyState({ subtitle: t('noLessons') }));
            return;
        }
        const list = el('div.teacher-day-list');
        const s = currentStrings();
        for (const day of days) {
            list.appendChild(el('div.section-title', null, day.dayOfWeek));
            const dayBlock = el('div.lesson-list');
            for (const lesson of day.lessons) {
                dayBlock.appendChild(renderLesson(lesson));
            }
            list.appendChild(dayBlock);
        }
        body.appendChild(list);
    }

    const screen = scaffold({
        topBar: topBar({
            title: name,
            onBack: back,
            actions: [toggleBtn, starBtn],
        }),
        children: [body],
    });

    queueMicrotask(() => {
        const scrollEl = screen.querySelector('.screen-body');
        if (scrollEl) attachPullRefresh(scrollEl, async () => {
            // Форсируем повторную загрузку, очищая тот кэш, что сейчас на экране.
            if (state.mode === 'schedule') state.schedule = null;
            else state.exams = null;
            await ensureLoaded();
        });
    });

    ensureLoaded();
    return screen;
}
