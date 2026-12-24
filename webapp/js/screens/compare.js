import { el, topBar, scaffold, openSheet, spinner, emptyState, button, textField, iconButton, pillSegments, weekSegmentItems } from '../components.js';
import { api, errorText } from '../api.js';
import { t, currentStrings } from '../i18n.js';
import { isTabRoot } from '../tab-bar.js';
import { back, currentVisit } from '../router.js';
import { appState } from '../main.js';
import { searchMatches } from '../subject.js';
import { cachedScheduleOf } from '../cache.js';
import { findDaySchedule, shouldShowLesson, currentWeekType, startDayPosition, dayIndex, todayLocal } from '../dateutil.js';
import { openGroupView } from './schedule.js';
import { groupCards, loadFavoriteGroups } from '../group-list.js';
import { icons } from '../icons.js';

const DAY_INDEXES = [0, 1, 2, 3, 4, 5]; // Mon..Sat

// Выбор, с которым ушли смотреть расписание группы: «назад» возвращает в то же сравнение.
let kept = null;

export async function renderCompare() {
    const own = appState.selectedGroup.get() || null;
    // Своя группа с тех пор сменилась – сравнение начинаем заново.
    const restored = kept?.own === own?.name ? kept : null;
    kept = null;
    // Обе стороны равноправны: слева по умолчанию своя группа, но если
    // выбран преподаватель или заочка, её просто нет — тогда человек
    // выбирает обе руками, а не смотрит на пустой экран.
    const state = {
        groups: [],
        favorites: new Set(),
        loading: true,
        error: null,
        query: '',
        sides: restored?.sides ?? [
            { group: own, schedule: null },
            { group: null, schedule: null },
        ],
        // Пары числителя и знаменателя в одном слоте раньше не различались,
        // и показывалась первая попавшаяся. Начинаем с текущей недели.
        weekType: restored?.weekType ?? 'UNKNOWN',
        // Куда было прокручено сравнение, когда ушли смотреть группу.
        scrollY: restored?.scrollY ?? null,
    };
    const body = el('div');
    // Окно листается одно на всех: ушли с экрана – запоздавшая загрузка его не прокручивает.
    const visit = currentVisit();
    const onScreen = () => currentVisit() === visit;

    /** Индекс стороны, для которой сейчас выбирают группу, или -1. */
    const pickingSide = () => state.sides.findIndex(s => !s.group);

    // Расписание своей группы лежит в кэше — за ним в сеть не ходим.
    async function scheduleFor(group) {
        const my = appState.selectedGroup.get();
        if (my && my.id === group.id) {
            const cached = await cachedScheduleOf(group);
            if ((cached?.schedule?.days || []).length > 0) return cached.schedule;
        }
        return api.schedule(group);
    }

    function describeError(e) {
        return errorText(e);
    }

    // Крестик и «Повторить» начинают загрузку заново: ответ прежней состояние уже не трогает.
    let loadSeq = 0;
    async function loadInitial() {
        const seq = ++loadSeq;
        state.loading = true; state.error = null; render();
        try {
            state.currentWeekType = await currentWeekType();
            if (!restored) state.weekType = state.currentWeekType;
            const lists = Promise.all([api.groups(), loadFavoriteGroups()])
                .then(([groups, favorites]) => { if (seq === loadSeq) { state.groups = groups; state.favorites = favorites; } });
            if (state.sides.every(s => s.schedule)) {
                // Вернулись к загруженному сравнению: список нужен лишь для смены группы – не ждём его
                // и его сбой не показываем. Пауза – чтобы роутер успел поставить экран: прокрутка ниже.
                lists.catch(() => {});
                await new Promise(ok => setTimeout(ok));
            } else {
                await lists;
            }
            for (const side of state.sides) {
                if (side.group && !side.schedule) side.schedule = await scheduleFor(side.group);
            }
        } catch (e) {
            if (seq === loadSeq) state.error = describeError(e);
        } finally {
            if (seq === loadSeq) {
                state.loading = false;
                render();
            }
        }
    }

    async function chooseGroup(index, group) {
        // Загрузка – у стороны: крестик или новый выбор её отменяет, ответ достанется уже снятой.
        const side = state.sides[index] = { group, schedule: null, loading: true };
        state.query = '';
        state.error = null;
        render();
        try {
            side.schedule = await scheduleFor(group);
        } catch (e) {
            // Группу оставляем выбранной: иначе экран отбрасывает назад и
            // непонятно, что именно не загрузилось.
            if (state.sides[index] === side) state.error = describeError(e);
        } finally {
            side.loading = false;
            // Сторону уже сняли – человек, может быть, печатает в поиске: поле не пересоздаём.
            if (state.sides[index] === side) render();
        }
    }

    function clearSide(index) {
        state.sides[index] = { group: null, schedule: null };
        state.query = '';
        state.error = null;
        // Список не загрузился, пока сравнение обходилось без него.
        if (state.groups.length === 0) loadInitial(); else render();
    }

    /** Нажатие на имя группы: открыть её расписание или выбрать другую. */
    function openSideMenu(index) {
        const { group } = state.sides[index];
        const sheet = el('div.bottom-sheet.lesson-sheet', null,
            el('div.bottom-sheet-handle'),
            el('div.center-sheet-title', null, group.name),
            el('button.lesson-sheet-action', { type: 'button', onClick: () => {
                close();
                kept = { own: own?.name, sides: state.sides, weekType: state.weekType, scrollY: window.scrollY };
                openGroupView(group);
            } }, t('openGroupSchedule')),
            el('button.lesson-sheet-action', { type: 'button', onClick: () => { close(); clearSide(index); } }, t('changeGroup')),
        );
        const close = openSheet(sheet);
    }

    // Кнопку сброса объявляем до первого render(): topBar собирает свои
    // actions один раз, при создании экрана.
    const closeBtn = iconButton({ label: 'close', glyph: icons.close(), onClick: () => clearSide(1) });
    closeBtn.hidden = true;

    function render() {
        closeBtn.hidden = !state.sides[1].group;
        body.replaceChildren();
        if (state.loading || state.sides.some(s => s.loading)) {
            body.appendChild(el('div.center-pad', null, spinner()));
            return;
        }
        if (state.error && state.groups.length === 0 && pickingSide() >= 0) {
            body.appendChild(emptyState({
                title: t('loadingError'),
                subtitle: state.error,
                action: button({ label: t('retry'), onClick: loadInitial }),
            }));
            return;
        }

        const picking = pickingSide();
        if (picking >= 0) {
            // Сравнение могло быть прокручено до сегодня: поиск и избранное остались бы выше экрана.
            if (onScreen()) window.scrollTo(0, 0);
            if (state.error) body.appendChild(el('div.error-banner', null, state.error));
            const search = textField({
                value: state.query,
                placeholder: t('compareSearchHint'),
                onInput: v => { state.query = v; renderList(); },
            });
            const list = el('div.group-list');
            body.appendChild(search);
            body.appendChild(list);
            const taken = state.sides.map(s => s.group?.name).filter(Boolean);
            const renderList = () => {
                list.replaceChildren();
                const q = state.query.trim().toLowerCase();
                const items = (q ? state.groups.filter(g => searchMatches(g.name, q)) : state.groups)
                    .filter(g => !taken.includes(g.name));
                list.append(...groupCards({
                    groups: items, favorites: state.favorites, searching: !!q, onSelect: g => chooseGroup(picking, g),
                }));
            };
            renderList();
            return;
        }

        const s = currentStrings();

        // Вид сравнения: две колонки под закреплённой шапкой с неделей и именами
        // групп своих цветов — иначе непонятно, где чьё расписание.
        const head = el('div.compare-sticky', null, weekTabs(), el('div.compare-row.compare-head',
            null,
            el('div.compare-time'),
            ...state.sides.map((side, i) => el(`button.compare-head-cell.side-${i}`, {
                type: 'button',
                onClick: () => openSideMenu(i),
                'aria-haspopup': 'dialog',
            }, side.group.name)),
        ));
        // Ошибка – в закреплённой шапке: под неё прокрутка до сегодня её спрятала бы.
        if (state.error) head.appendChild(el('div.error-banner', null, state.error));
        body.appendChild(head);

        const shown = []; // [индекс дня, карточка]
        for (const idx of DAY_INDEXES) {
            const days = state.sides.map(side => findDaySchedule(side.schedule, idx));
            const lessons = days.map(d => (d?.lessons || []).filter(l => shouldShowLesson(l, state.weekType)));
            const timeSlots = Array.from(new Set(lessons.flat().map(l => l.time))).sort();
            if (timeSlots.length === 0) continue;

            // Одинаковые пары у обеих групп — одна ячейка «у обеих», различия —
            // в две колонки, пустое место — «нет пары».
            const dayBlock = el('div.compare-day', null, el('h3', null, s.daysFull[idx]));
            for (const time of timeSlots) {
                const slots = lessons.map(list => slotOf(list, time));
                const same = slots[0].length > 0 && slotKey(slots[0]) === slotKey(slots[1]);
                const [from, to] = time.split(/[-–—]/).map(x => x.trim());
                dayBlock.appendChild(el('div.compare-row',
                    null,
                    el('div.compare-time', null, from, to ? el('span', null, to) : null),
                    ...(same
                        ? [compareCell(slots[0], 'same', t('bothGroups'))]
                        : slots.map(slot => slot.length ? compareCell(slot) : el('div.compare-cell.none', null, t('noLesson')))),
                ));
            }
            body.appendChild(dayBlock);
            shown.push([idx, dayBlock]);
        }

        // Текущая неделя открывается на сегодняшнем дне, другая – с начала.
        const start = state.weekType === state.currentWeekType
            ? startDayPosition(shown.map(([idx]) => idx), dayIndex(todayLocal())) : 0;
        const startBlock = shown[start]?.[1];
        if (state.scrollY != null && onScreen()) {
            window.scrollTo(0, state.scrollY);
            state.scrollY = null;
        } else if (startBlock && onScreen()) {
            // Шапка закреплена поверх списка: без отступа она накрыла бы начало дня.
            startBlock.style.scrollMarginTop = `${parseFloat(getComputedStyle(head).top) + head.offsetHeight}px`;
            startBlock.scrollIntoView();
        }
    }

    // Переключатель недели держим одним узлом: подложка переезжает, а не появляется заново.
    let weekTabsEl = null;
    function weekTabs() {
        if (weekTabsEl) return weekTabsEl;
        const s = currentStrings();
        const current = state.currentWeekType;
        const known = current === 'NUMERATOR' || current === 'DENOMINATOR';
        const order = known ? [current, current === 'NUMERATOR' ? 'DENOMINATOR' : 'NUMERATOR'] : ['NUMERATOR', 'DENOMINATOR'];
        weekTabsEl = pillSegments(
            known ? weekSegmentItems(current, s, t) : [[s.numerator], [s.denominator]],
            order.indexOf(state.weekType),
            (i) => { state.weekType = order[i]; render(); },
        );
        return weekTabsEl;
    }

    loadInitial();

    const screen = scaffold({
        topBar: topBar({
            title: t('compareTitle'),
            onBack: isTabRoot() ? null : back,
            actions: [closeBtn],
        }),
        children: [body],
    });
    screen.classList.add('compare-screen');
    return screen;
}

// В одном слоте бывает несколько пар — у подгрупп. Практика и лабораторная
// по одному предмету в одной аудитории здесь одна строка.
function slotOf(list, time) {
    const seen = new Set();
    return list.filter(l => l.time === time && !seen.has(l.subject + '|' + l.room) && seen.add(l.subject + '|' + l.room));
}

const slotKey = (slot) => slot.map(l => l.subject + '|' + l.room).join(';');

function compareCell(slot, kind = '', badge = null) {
    return el(`div.compare-cell${kind ? '.' + kind : ''}`, null,
        el('div.compare-cell-text', null, ...slot.map(lesson => el('div', null,
            el('div.compare-subject', null, lesson.subject),
            lesson.room ? el('small', null, lesson.room) : null,
        ))),
        badge ? el('em', null, badge) : null,
    );
}
