import { el, topBar, scaffold, spinner, emptyState, button, textField } from '../components.js';
import { api, ApiError } from '../api.js';
import { t, currentStrings } from '../i18n.js';
import { back } from '../router.js';
import { appState } from '../main.js';
import { store } from '../cache.js';
import { findDaySchedule, shouldShowLesson, weekTypeForDate, fallbackWeekType } from '../dateutil.js';
import { icons } from '../icons.js';

const DAY_INDEXES = [0, 1, 2, 3, 4, 5]; // Mon..Sat
const SCHEDULE_CACHE_KEY = 'app.cachedSchedule';

export async function renderCompare() {
    // Обе стороны равноправны: слева по умолчанию своя группа, но если
    // выбран преподаватель или заочка, её просто нет — тогда человек
    // выбирает обе руками, а не смотрит на пустой экран.
    const state = {
        groups: [],
        loading: true,
        error: null,
        query: '',
        sides: [
            { group: appState.selectedGroup.get() || null, schedule: null },
            { group: null, schedule: null },
        ],
        // Пары числителя и знаменателя в одном слоте раньше не различались,
        // и показывалась первая попавшаяся. Начинаем с текущей недели.
        weekType: 'UNKNOWN',
    };
    const body = el('div');

    /** Индекс стороны, для которой сейчас выбирают группу, или -1. */
    const pickingSide = () => state.sides.findIndex(s => !s.group);

    // Расписание своей группы лежит в кэше — за ним в сеть не ходим.
    async function scheduleFor(group) {
        const my = appState.selectedGroup.get();
        if (my && my.id === group.id) {
            const cached = await store.getJson(SCHEDULE_CACHE_KEY, null).catch(() => null);
            if (cached && cached.groupId === group.id && (cached.schedule?.days || []).length > 0) {
                return cached.schedule;
            }
        }
        return api.schedule(group.id);
    }

    function describeError(e) {
        return e instanceof ApiError && e.code === 'madi_unavailable'
            ? t('networkErrorMessage')
            : (e.message || t('loadingError'));
    }

    // Тип недели берём из кэша экрана расписания, сдвинув от дня записи
    // к сегодняшнему; кэша нет (преподаватель, заочка) — считаем от 1 сентября.
    async function currentWeekType() {
        const cached = await store.getJson(SCHEDULE_CACHE_KEY, null).catch(() => null);
        const today = new Date();
        const wt = cached
            ? weekTypeForDate(new Date(cached.cachedAt || Date.now()), today, cached.weekType || 'UNKNOWN', cached.weekCalendar)
            : 'UNKNOWN';
        return wt === 'UNKNOWN' ? fallbackWeekType(today) : wt;
    }

    async function loadInitial() {
        state.loading = true; state.error = null; render();
        try {
            state.weekType = await currentWeekType();
            state.groups = await api.groups();
            const mine = state.sides[0].group;
            if (mine) state.sides[0].schedule = await scheduleFor(mine);
        } catch (e) {
            state.error = describeError(e);
        } finally {
            state.loading = false;
            render();
        }
    }

    async function chooseGroup(index, group) {
        state.sides[index] = { group, schedule: null };
        state.query = '';
        state.loading = true;
        state.error = null;
        render();
        try {
            state.sides[index].schedule = await scheduleFor(group);
        } catch (e) {
            // Группу оставляем выбранной: иначе экран отбрасывает назад и
            // непонятно, что именно не загрузилось.
            state.error = describeError(e);
        } finally {
            state.loading = false;
            render();
        }
    }

    function clearSide(index) {
        state.sides[index] = { group: null, schedule: null };
        state.query = '';
        state.error = null;
        render();
    }

    // Кнопку сброса объявляем до первого render(): topBar собирает свои
    // actions один раз, при создании экрана.
    const closeBtn = el('button.icon-btn', {
        onClick: () => clearSide(1),
        'aria-label': 'close',
    }, icons.close());
    closeBtn.hidden = true;

    function render() {
        closeBtn.hidden = !state.sides[1].group;
        body.replaceChildren();
        if (state.loading) {
            body.appendChild(el('div.center-pad', null, spinner()));
            return;
        }
        if (state.error && state.groups.length === 0) {
            body.appendChild(emptyState({
                title: t('loadingError'),
                subtitle: state.error,
                action: button({ label: t('retry'), onClick: loadInitial }),
            }));
            return;
        }

        const picking = pickingSide();
        if (picking >= 0) {
            if (state.error) body.appendChild(el('div.error-banner', null, state.error));
            const search = textField({
                placeholder: t('compareSearchHint'),
                onInput: v => { state.query = v; renderList(); },
            });
            const list = el('div.group-list');
            body.appendChild(search);
            body.appendChild(list);
            const taken = state.sides.map(s => s.group?.id).filter(id => id != null);
            const renderList = () => {
                list.replaceChildren();
                const q = state.query.trim().toLowerCase();
                const items = (q ? state.groups.filter(g => g.name.toLowerCase().includes(q)) : state.groups)
                    .filter(g => !taken.includes(g.id));
                for (const g of items) {
                    list.appendChild(el('div.card.clickable.group-card', { onClick: () => chooseGroup(picking, g) },
                        el('span.group-name', null, g.name)));
                }
            };
            renderList();
            return;
        }

        const s = currentStrings();
        body.appendChild(el('div.zaoch-tabs', null,
            ...[['NUMERATOR', s.numerator], ['DENOMINATOR', s.denominator]].map(([type, label]) =>
                el(`div.zaoch-tab${state.weekType === type ? '.active' : ''}`, {
                    onClick: () => { state.weekType = type; render(); },
                }, label)),
        ));

        // Вид сравнения: две колонки под закреплённой шапкой с именами
        // групп — иначе непонятно, где чьё расписание.
        body.appendChild(el('div.compare-row.compare-head',
            null,
            el('div.compare-time'),
            ...state.sides.map((side, i) => el('div.compare-cell.compare-head-cell', {
                onClick: () => clearSide(i),
                role: 'button',
                title: t('changeGroup'),
            }, side.group.name)),
        ));
        if (state.error) body.appendChild(el('div.error-banner', null, state.error));

        for (const idx of DAY_INDEXES) {
            const days = state.sides.map(side => findDaySchedule(side.schedule, idx));
            const lessons = days.map(d => (d?.lessons || []).filter(l => shouldShowLesson(l, state.weekType)));
            const timeSlots = Array.from(new Set(lessons.flat().map(l => l.time))).sort();
            if (timeSlots.length === 0) continue;

            const dayBlock = el('div.compare-day');
            dayBlock.appendChild(el('div.section-title.primary', null, s.daysFull[idx]));
            for (const time of timeSlots) {
                dayBlock.appendChild(el('div.compare-row',
                    null,
                    el('div.compare-time', null, time),
                    ...lessons.map(list => {
                        // В одном слоте бывает несколько пар — у подгрупп. Практика и
                        // лабораторная по одному предмету в одной аудитории здесь одна строка.
                        const seen = new Set();
                        const slot = list.filter(l => l.time === time && !seen.has(l.subject + '|' + l.room)
                            && seen.add(l.subject + '|' + l.room));
                        return el('div.compare-cell', null, ...(slot.length
                            ? slot.map(lesson => el('div', null,
                                el('div.compare-subject', null, lesson.subject),
                                lesson.room ? el('div.lesson-teacher', null, lesson.room) : null,
                            ))
                            : [el('div.compare-empty', null, '—')]));
                    }),
                ));
            }
            body.appendChild(dayBlock);
        }
    }

    loadInitial();

    return scaffold({
        topBar: topBar({
            title: t('compareTitle'),
            onBack: back,
            actions: [closeBtn],
        }),
        children: [body],
    });
}
