import { el, topBar, scaffold, spinner, emptyState, textField } from '../components.js';
import { isTabRoot } from '../tab-bar.js';
import { api } from '../api.js';
import { t, currentStrings } from '../i18n.js';
import { back, navigate } from '../router.js';
import { appState } from '../main.js';
import { store, CACHE_KEYS } from '../cache.js';
import { firstRoomToken, whenRoutable } from '../nav-helpers.js';
import { dayIndexOfName, parseTimeRange } from '../dateutil.js';

/** Кабинеты из строки расписания: «403л, 405л» → [403л, 405л]. */
const splitRooms = (raw) => String(raw || '').split(/[,;]/).map(r => r.trim()).filter(Boolean);

/** Зеркало normalizeRoom: регистр, пробелы, точки и «ё» не важны. */
export const normalizeRoom = (s) => s.toLowerCase().replace(/ё/g, 'е').replace(/[\s.\-]/g, '');

const naturalCompare = (a, b) => a.localeCompare(b, 'ru', { numeric: true, sensitivity: 'base' });

/**
 * Зеркало buildRoomOccupancy для своей группы: одинаковые пары в одном слоте
 * (практика и лабораторная по предмету) — одна строка.
 */
function buildRoomOccupancy(schedule, groupName) {
    const byRoom = new Map();
    for (const day of schedule?.days || []) {
        const dayIdx = dayIndexOfName(day.dayOfWeek);
        if (dayIdx < 0) continue;
        for (const lesson of day.lessons || []) {
            for (const room of splitRooms(lesson.room)) {
                if (!byRoom.has(room)) byRoom.set(room, new Map());
                const key = [dayIdx, lesson.time, lesson.subject, lesson.frequency].join('|');
                const slots = byRoom.get(room);
                if (!slots.has(key)) slots.set(key, {
                    day: dayIdx, time: lesson.time, subject: lesson.subject,
                    type: lesson.type, frequency: lesson.frequency, groups: [groupName],
                });
            }
        }
    }
    const start = (time) => parseTimeRange(time)?.start ?? 0;
    return [...byRoom].map(([room, slots]) => ({
        room,
        slots: [...slots.values()].sort((a, b) => a.day - b.day || start(a.time) - start(b.time)),
    })).sort((a, b) => naturalCompare(a.room, b.room));
}

/** Зеркало searchRooms: точное совпадение, потом начало, потом подстрока. */
function searchRooms(rooms, query) {
    const needle = normalizeRoom(query);
    if (!needle) return rooms;
    const rank = (r) => { const h = normalizeRoom(r.room); return h === needle ? 0 : h.startsWith(needle) ? 1 : h.includes(needle) ? 2 : -1; };
    return rooms.map(r => [r, rank(r)]).filter(([, k]) => k >= 0).sort((a, b) => a[1] - b[1]).map(([r]) => r);
}

function weekMark(frequency) {
    const s = currentStrings();
    return ({ NUMERATOR: s.numerator, DENOMINATOR: s.denominator,
        NUMERATOR_MONTHLY: s.numeratorMonthly, DENOMINATOR_MONTHLY: s.denominatorMonthly })[frequency] || '';
}

/** Строка занятости кабинета: день, время, пара, неделя и группы. Её же рисует карточка кабинета. */
export function roomSlotRow(slot, { now = false } = {}) {
    // В какие недели и чья пара (неделя первой — список групп длинный
    // и обрезается): без этого две пары в одном слоте выглядели как накладка.
    const meta = [weekMark(slot.frequency), (slot.groups || []).join(', ')].filter(Boolean).join(' · ');
    return el('div.room-slot', now ? { class: 'is-now' } : null,
        el('span.room-day', null, currentStrings().daysShort[slot.day]),
        el('span.room-time', null, slot.time),
        el('div.room-slot-body', null,
            el('div.room-subject', null, slot.subject),
            meta ? el('div.room-slot-meta', null, meta) : null,
        ),
    );
}

/**
 * Поиск аудитории. Кабинеты своей группы видны сразу и без сети; по запросу
 * к ним добавляется занятость по всему МАДИ с сервера. Свои — первыми.
 * Зеркало RoomSearchViewModel.kt.
 */
export async function renderRoomSearch() {
    const selectedGroup = appState.selectedGroup.get();
    const state = {
        query: '',
        own: [],
        rooms: [],
        loading: !!selectedGroup,
    };

    const body = el('div');
    const listEl = el('div');
    let searchTimer = 0;
    let searchSeq = 0;

    async function load() {
        if (selectedGroup) {
            try {
                // Расписание своей группы — из кэша, в сеть только без него:
                // иначе каждый заход — лишний запрос к МАДИ и пустой экран офлайн.
                const cached = await store.getJson(CACHE_KEYS.schedule, null).catch(() => null);
                const schedule = (cached && cached.groupId === selectedGroup.id
                    && (cached.schedule?.days || []).length > 0)
                    ? cached.schedule
                    : await api.schedule(selectedGroup.id);
                state.own = buildRoomOccupancy(schedule, selectedGroup.name);
            } catch {
                // Без своего расписания поиск по всему МАДИ всё равно работает.
            }
        }
        state.loading = false;
        render();
    }

    function onQuery(value) {
        state.query = value;
        const q = value.trim();
        state.rooms = searchRooms(state.own, q);
        renderList();
        clearTimeout(searchTimer);
        // Номер растёт и на пустом поле: ответ на прежний запрос, пришедший
        // после очистки, иначе показал бы кабинеты по стёртому тексту.
        const seq = ++searchSeq;
        if (!q) return;
        searchTimer = setTimeout(async () => {
            // null — сервер не ответил или ещё собирает данные: остаются свои кабинеты.
            const all = await api.rooms.search(q).catch(() => null);
            if (!Array.isArray(all) || seq !== searchSeq) return;
            const ownRooms = new Set(state.own.map(r => r.room));
            // sort устойчивая: внутри своих и чужих остаётся порядок сервера.
            state.rooms = all.slice().sort((a, b) => (ownRooms.has(a.room) ? 0 : 1) - (ownRooms.has(b.room) ? 0 : 1));
            renderList();
        }, 300);
    }

    function render() {
        body.replaceChildren();
        if (state.loading) {
            body.appendChild(el('div.center-pad', null, spinner()));
            return;
        }
        state.rooms = state.own;
        body.appendChild(textField({ placeholder: t('roomSearchHint'), onInput: onQuery }));
        body.appendChild(listEl);
        renderList();
    }

    function renderList() {
        listEl.replaceChildren();
        // Без своей группы (преподаватель, заочка) до запроса показывать
        // нечего — подсказываем, что искать можно по всему МАДИ.
        if (state.own.length === 0 && !state.query.trim()) {
            listEl.appendChild(emptyState({ subtitle: t('roomSearchHint') }));
            return;
        }
        if (state.rooms.length === 0) {
            listEl.appendChild(emptyState({ subtitle: t('nothingFound') }));
            return;
        }
        for (const { room, slots } of state.rooms) {
            const header = el('div.room-card-header', null, el('div.room-card-title', null, room));
            const block = el('div.card.room-card', null, header);
            // Кнопку «как пройти» показываем только когда навигация доступна
            // (рантайм-гейт) и кабинет есть на схемах.
            const to = appState.navAvailable.get() ? firstRoomToken(room) : null;
            if (to) whenRoutable(to, () => header.appendChild(el('button.btn.btn-secondary.room-card-route', {
                onClick: () => navigate(`#/nav?to=${encodeURIComponent(room)}&src=rooms`),
            }, t('navBuild'))));
            for (const slot of slots) block.appendChild(roomSlotRow(slot));
            listEl.appendChild(block);
        }
    }

    load();

    return scaffold({
        topBar: topBar({ title: t('roomSearchTitle'), onBack: isTabRoot() ? null : back }),
        children: [body],
    });
}
