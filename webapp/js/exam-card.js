/**
 * Карточка экзамена в списках сессии и сводка над ними — зеркало ExamCard
 * и SessionSummary из приложения. Дата — плиткой слева, под предметом
 * «через N дней»; кабинет ведёт в навигатор.
 */
import { el } from './components.js';
import { t, currentStrings } from './i18n.js';
import { hhmm, todayLocal, epochDays, dayMonth, dateFromIso } from './dateutil.js';
import { roomBadge } from './nav-helpers.js';
import { icons } from './icons.js';

/** «сегодня», «завтра», «через N дн.» до даты; прошедшая — null. */
export function untilText(date) {
    const days = epochDays(date) - epochDays(todayLocal());
    if (days < 0) return null;
    if (days === 0) return t('today');
    if (days === 1) return t('tomorrow');
    return t('inDays', { n: days });
}

export function examCard(exam, { showTeacher = true, from = null } = {}) {
    const s = currentStrings();
    const dt = new Date(exam.dateTime);
    const soon = untilText(dt);
    return el('div.exam-card', null,
        el('div.exam-date', null,
            el('b', null, String(dt.getDate())),
            el('span', null, s.monthsShort[dt.getMonth()]),
            el('small', null, s.daysShort[(dt.getDay() + 6) % 7].toLowerCase()),
        ),
        el('div.exam-body', null,
            el('div.lesson-time-row', null,
                el('span.lesson-time', null, hhmm(dt)),
                exam.room ? roomBadge(exam.room, from) : null,
            ),
            el('div.lesson-subject', null, exam.subject),
            (showTeacher && exam.teacher) || soon ? el('div.exam-meta', null,
                showTeacher && exam.teacher ? el('span', null, exam.teacher) : null,
                soon ? el('span.exam-soon', null, soon) : null,
            ) : null,
        ),
    );
}

/** Сводка над списком: сроки сессии и сколько экзаменов. */
export function sessionSummary(title, subtitle) {
    return el('div.session-summary', null,
        el('span.session-summary-ic', null, icons.msEventNote()),
        el('span.menu-row-text', null, el('b', null, title), subtitle ? el('span', null, subtitle) : null),
    );
}

/**
 * Пересдачи из графиков МАДИ (повторная аттестация) — блок под сессией.
 * Пустой список – блока нет, null (график не загрузился) – заметка «недоступны».
 * Зеркало RetakesBlock в приложении.
 */
export function retakesBlock(retakes, { showTeacher = true } = {}) {
    if (retakes && !retakes.length) return null;
    return el('div.exam-list', null,
        el('h2.menu-section-title', null, t('retakesTitle')),
        retakes ? null : el('div.session-summary', null,
            el('span.session-summary-ic', null, icons.msEventNote()),
            el('span.menu-row-text', null, el('b', null, t('retakesUnavailable'))),
        ),
        ...(retakes || []).map(r => el('div.session-summary', null,
            el('span.session-summary-ic', null, icons.msEventNote()),
            el('span.menu-row-text', null,
                el('b', null, r.discipline),
                el('span', null, [r.dates.map(d => dayMonth(dateFromIso(d))).join(', '), r.time,
                    showTeacher ? r.teacher : (r.groups || []).join(', ')].filter(Boolean).join(' · ')),
            ),
            r.room ? roomBadge(r.room) : null,
        )),
    );
}

/** «30 декабря – 23 января» из ISO-дат. */
export function rangeText(startIso, endIso) {
    return `${dayMonth(dateFromIso(startIso))} – ${dayMonth(dateFromIso(endIso))}`;
}
