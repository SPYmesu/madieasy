/**
 * Нижний шит с деталями пары — открывается долгим тапом по карточке.
 * Зеркалит `LessonBottomSheet` из мобильного ScheduleScreen.kt.
 */
import { el } from './components.js';
import { t, currentStrings } from './i18n.js';
import {
    saveNote, deleteNote, findNote, noteOwner,
    pinLesson, unpinLesson, isLessonPinned,
} from './notes-pins.js';
import { epochDays, startOfWeek, isoDayNumber, isoDate } from './dateutil.js';
import { appState } from './main.js';
import { navigate } from './router.js';
import { api } from './api.js';
import { teacherHref } from './subject.js';

/**
 * Открывает нижний шит для пары `lesson` на дате `date`. В `conflicts`
 * приходит список пар, делящих тот же временной слот (нужно для
 * ротации пинов).
 *
 * @param {object} opts
 * @param {object} opts.lesson        DTO пары из API
 * @param {Date}   opts.date          День календаря, к которому относится пара
 * @param {Array}  opts.conflicts     Все пары на том же временном слоте, включая `lesson`
 * @param {Array}  opts.pins          Текущий список пинов
 */
export function openLessonSheet({ lesson, date, conflicts, pins }) {
    const dayIso = isoDayNumber(date);
    const weekStart = epochDays(startOfWeek(date));
    const existingPin = pins.find(p => p.dayOfWeekIso === dayIso && p.timeSlot === lesson.time);
    const isPinnedHere = existingPin
        ? isLessonPinned(lesson, conflicts, pins, weekStart, dayIso)
        : false;
    const hasConflicts = conflicts.length > 1;

    const scrim = el('div.bottom-sheet-scrim', {
        onClick: (e) => { if (e.target === scrim) close(); },
    });
    const sheet = el('div.bottom-sheet.lesson-sheet');
    function close() { scrim.remove(); }

    sheet.appendChild(el('div.bottom-sheet-handle'));
    sheet.appendChild(el('div.lesson-sheet-subject', null, lesson.subject));

    const metaParts = [lesson.time];
    if (lesson.room) metaParts.push(lesson.room);
    if (lesson.teacher) metaParts.push(lesson.teacher);
    sheet.appendChild(el('div.lesson-sheet-meta', null, metaParts.join(' · ')));

    // Кнопка «Найти преподавателя».
    if (lesson.teacher) {
        sheet.appendChild(el('button.lesson-sheet-action', {
            onClick: async () => {
                close();
                // Точное совпадение ФИО открываем сразу, как в мобилке;
                // поиск остаётся запасным путём.
                const clean = lesson.teacher.trim().replace(/\s+/g, ' ');
                const found = await api.teachers()
                    .then(list => (list || []).find(x => x.name === clean))
                    .catch(() => null);
                navigate(found
                    ? teacherHref({ displayName: found.name, fullTimeId: found.id, fullTimeName: found.name })
                    : `#/settings/teacher-search?query=${encodeURIComponent(lesson.teacher)}`);
            },
        }, t('findTeacher')));
    }

    // Кнопка «Заметка».
    sheet.appendChild(el('button.lesson-sheet-action', {
        onClick: () => {
            close();
            openNoteDialog({ lesson, date });
        },
    }, t('noteButton')));

    // Кнопки «Закрепить» / «Открепить» — показываем только когда есть
    // конфликт (несколько пар на один слот).
    if (hasConflicts) {
        sheet.appendChild(el('div.lesson-sheet-divider'));
        if (existingPin && isPinnedHere) {
            sheet.appendChild(el('button.lesson-sheet-action.action-danger', {
                onClick: async () => {
                    await unpinLesson(existingPin.weekStartEpochDays, dayIso, lesson.time);
                    close();
                },
            }, t('unpinLesson')));
        } else {
            sheet.appendChild(el('button.lesson-sheet-action', {
                onClick: async () => {
                    await pinLesson({
                        weekStartEpochDays: weekStart,
                        dayOfWeekIso: dayIso,
                        timeSlot: lesson.time,
                        pinnedSubject: lesson.subject,
                    });
                    close();
                },
            }, t('pinLessonForWeek')));
        }
    }

    scrim.appendChild(sheet);
    document.body.appendChild(scrim);
}

function openNoteDialog({ lesson, date }) {
    const owner = noteOwner(appState.selectedSubject.get());
    const existing = findNote(owner, lesson.subject, date);
    // Новая заметка — на эту дату: чаще пишут «сдать реферат», чем то, что
    // повторяется каждую неделю.
    let everyWeek = !!existing && !existing.date;
    const scrim = el('div.bottom-sheet-scrim', {
        onClick: (e) => { if (e.target === scrim) close(); },
    });
    const dialog = el('div.note-dialog');
    function close() { scrim.remove(); }

    const title = el('div.note-dialog-title', null, lesson.subject);
    const textarea = el('textarea.note-textarea', {
        placeholder: t('noteHint'),
        rows: 5,
    });
    textarea.value = existing?.text || '';

    const saveBtn = el('button.btn.btn-text', {
        onClick: async () => {
            const txt = textarea.value.trim();
            if (!txt) { close(); return; }
            await saveNote({
                subject: lesson.subject,
                dayOfWeek: isoDayNumber(date),
                text: txt,
                updatedAt: Date.now(),
                owner,
                date: everyWeek ? '' : isoDate(date),
            }, existing);
            close();
        },
    }, t('noteSave'));

    const deleteBtn = existing
        ? el('button.btn.btn-text.action-danger', {
            onClick: async () => {
                await deleteNote(existing);
                close();
            },
        }, t('noteDelete'))
        : el('button.btn.btn-text', { onClick: close }, t('colorCancel'));

    const dateText = `${date.getDate()} ${currentStrings().monthsGenitive[date.getMonth()]}`;
    const repeatTabs = el('div.zaoch-tabs.note-repeat-tabs');
    const renderRepeat = () => repeatTabs.replaceChildren(
        ...[[false, t('noteOnce', { date: dateText })], [true, t('noteEveryWeek')]].map(([weekly, label]) =>
            el(`div.zaoch-tab${everyWeek === weekly ? '.active' : ''}`, {
                onClick: () => { everyWeek = weekly; renderRepeat(); },
            }, label)));
    renderRepeat();

    dialog.appendChild(title);
    dialog.appendChild(textarea);
    dialog.appendChild(repeatTabs);
    dialog.appendChild(el('div.note-dialog-actions', null, deleteBtn, saveBtn));
    scrim.appendChild(dialog);
    document.body.appendChild(scrim);
    queueMicrotask(() => textarea.focus());
}
