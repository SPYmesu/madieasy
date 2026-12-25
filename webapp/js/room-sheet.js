/**
 * Карточка кабинета с плана этажа: идёт ли сейчас пара, занятость на
 * неделю (как в «Поиске аудитории») и кафедры, которые в нём сидят, —
 * с контактами и сотрудниками. Сотрудник, которого знает расписание
 * преподавателей, открывается в нём.
 */
import { el, openSheet, spinner } from './components.js';
import { t } from './i18n.js';
import { api } from './api.js';
import { navigate } from './router.js';
import { icons } from './icons.js';
import { openLink } from './platform.js';
import { todayLocal, dayIndex, currentMinutes, parseTimeRange, shouldShowLesson, currentWeekType } from './dateutil.js';
import { roomSlotRow, normalizeRoom } from './screens/room-search.js';
import { findTeacher, loadAllTeachers, normalizeTeacherKey, stripKafedra, teacherHref } from './subject.js';

/**
 * @param {object} opts
 * @param {string} opts.id    id узла кабинета (`room-501-lab`)
 * @param {string} opts.name  имя кабинета для заголовка
 * @param {string} opts.meta  корпус и этаж
 * @param {Function} opts.onFrom «Отсюда»
 * @param {Function} opts.onTo   «Сюда»
 */
export function openRoomSheet({ id, name, meta, onFrom, onTo }) {
    const sheet = el('div.bottom-sheet.room-sheet');
    const close = openSheet(sheet);
    const act = (fn) => () => { close(); fn(); };

    const status = el('div.room-sheet-status');
    status.hidden = true;
    const departments = el('div');
    const occupants = el('div');
    const lessons = el('div.room-sheet-lessons', null, el('div.center-pad', null, spinner()));
    sheet.append(
        el('div.bottom-sheet-handle'),
        el('div.lesson-sheet-subject', null, name),
        el('div.lesson-sheet-meta', null, meta),
        el('div.room-sheet-acts', null,
            el('button.btn.btn-tonal', { type: 'button', onClick: act(onFrom) }, t('navFromHere')),
            el('button.btn.btn-primary', { type: 'button', onClick: act(onTo) }, t('navToHere')),
        ),
        status,
        occupants,
        departments,
        el('h3.room-sheet-section', null, t('navRoomLessons')),
        lessons,
    );

    api.navigation.room(id).then(info => {
        // Все, кто сидит в кабинете: подсказка на плане показывает двоих и «ещё N».
        const here = info.room?.occupants || [];
        if (here.length) {
            const people = el('div.room-sheet-people');
            linkTeachers(here.map(o => ({ name: o.name, role: [o.role, o.unit].filter(Boolean).join(' · ') })), people, close);
            occupants.replaceChildren(el('h3.room-sheet-section', null, t('navDepartmentStaff')), people);
        }
        departments.replaceChildren(...(info.departments || []).map(d => departmentBlock(d, close)));
        return occupancy(info.names?.length ? info.names : [info.room.canonicalName]);
    }).then(async slots => {
        if (!slots.length) {
            lessons.replaceChildren(el('div.room-sheet-empty', null, t('navRoomNoLessons')));
        }
        const weekType = await currentWeekType();
        const today = dayIndex(todayLocal());
        const now = currentMinutes();
        const current = slots.find(s => {
            const range = parseTimeRange(s.time);
            return s.day === today && range && range.start <= now && now < range.end && shouldShowLesson(s, weekType);
        });
        // Без пар «свободен» ничего не говорит: кабинет может быть вовсе не учебным.
        if (slots.length) {
            status.hidden = false;
            status.classList.toggle('is-busy', !!current);
            status.textContent = current ? `${t('navRoomNow', { subject: current.subject })} · ${current.time}` : t('navRoomFree');
        }
        if (slots.length) lessons.replaceChildren(...slots.map(s => roomSlotRow(s, { now: s === current })));
    }).catch(() => {
        lessons.replaceChildren(el('div.room-sheet-empty', null, t('navRoomScheduleUnavailable')));
    });
}

/**
 * Занятость кабинета по всему МАДИ. Расписание пишет кабинет по-своему
 * («акт.з.»), поэтому спрашиваем по каждому его имени; поиск по подстроке —
 * берём только точные совпадения.
 */
async function occupancy(names) {
    const keys = [...new Set(names.map(normalizeRoom))];
    const answers = await Promise.all(keys.map(key => api.rooms.search(key)));
    if (answers.some(a => !Array.isArray(a))) throw new Error('rooms_not_ready');
    const rooms = answers.flat().filter(r => keys.includes(normalizeRoom(r.room)));
    const start = (time) => parseTimeRange(time)?.start ?? 0;
    return [...new Map(rooms.flatMap(r => r.slots).map(s => [`${s.day}|${s.time}|${s.subject}|${s.frequency}`, s])).values()]
        .sort((a, b) => a.day - b.day || start(a.time) - start(b.time));
}

function departmentBlock(d, close) {
    const contacts = [
        ...(d.phones || []).map(p => el('a.room-sheet-contact', { href: `tel:${p.replace(/[^\d+]/g, '')}` }, icons.msCall(), p)),
        ...(d.emails || []).map(m => el('a.room-sheet-contact', { href: `mailto:${m}` }, icons.msMail(), m)),
        d.url ? el('button.room-sheet-contact', { type: 'button', onClick: () => openLink(d.url) }, icons.msOpenInNew(), t('navDepartmentSite')) : null,
    ];
    const people = el('div.room-sheet-people');
    if (d.people?.length) linkTeachers(d.people, people, close);
    return el('section.room-sheet-dept', null,
        el('h3', null, d.title),
        d.institute ? el('small', null, d.institute) : null,
        d.about ? el('p', null, d.about) : null,
        el('div.room-sheet-contacts', null, ...contacts),
        d.people?.length
            ? el('details', null, el('summary', null, `${t('navDepartmentStaff')} · ${d.people.length}`), people)
            : null,
    );
}

let teachersRequest = null;

/** Список преподавателей тот же, что у «Найти преподавателя» на карточке пары. */
function loadTeachers() {
    teachersRequest ??= loadAllTeachers(api).catch(() => { teachersRequest = null; return []; });
    return teachersRequest;
}

/** Сотрудник, которого знает расписание преподавателей, — ссылка на его расписание. */
function linkTeachers(people, host, close) {
    const row = (p, href) => {
        const body = [el('b', null, p.name), p.role ? el('span', null, p.role) : null];
        return href
            ? el('button.room-sheet-person.is-link', { type: 'button', onClick: () => { close(); navigate(href); } },
                el('span', null, ...body), icons.msChevronRight())
            : el('div.room-sheet-person', null, el('span', null, ...body));
    };
    // Однофамильцев по имени не различить – ведём в поиск по фамилии, где видны все: полное имя
    // поиск с инициалами («Аббасов Э.М.») не сопоставит. Нет в справочнике – строка без перехода.
    const hrefOf = (all, name) => {
        const found = findTeacher(all, name);
        if (found) return teacherHref(found);
        const key = normalizeTeacherKey(name);
        return all.some(t => normalizeTeacherKey(t.displayName) === key)
            ? `#/settings/teacher-search?query=${encodeURIComponent(stripKafedra(name).split(/\s+/)[0])}`
            : null;
    };
    host.replaceChildren(...people.map(p => row(p, null)));
    loadTeachers().then(all => {
        host.replaceChildren(...people.map(p => row(p, hrefOf(all, p.name))));
    });
}
