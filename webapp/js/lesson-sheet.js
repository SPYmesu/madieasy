/**
 * Нижний шит с деталями пары — открывается долгим тапом по карточке.
 * Зеркалит `LessonBottomSheet` из мобильного ScheduleScreen.kt.
 */
import { el, openSheet } from './components.js';
import { t } from './i18n.js';
import {
    saveNote, deleteNote, findNote, noteOwner, saveEvent, deleteEvent,
    pinLesson, unpinLesson, isLessonPinned, findPin,
} from './notes-pins.js';
import { epochDays, startOfWeek, isoDayNumber, isoDate, dayMonth } from './dateutil.js';
import { appState } from './main.js';
import { navigate } from './router.js';
import { api } from './api.js';
import { findTeacher, loadZaochTeacherKeys, mergeTeachers, stripKafedra, teacherHref } from './subject.js';

/**
 * Владелец записей – функция: экран расписания передаёт свою, она помнит чужую группу
 * после ухода с маршрута и видит новый id своей. Без неё владелец фиксируется при открытии.
 */
function fixedOwner() {
    const owner = noteOwner(appState.viewSubject.get() ?? appState.selectedSubject.get());
    return () => owner;
}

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
 * @param {Function} [opts.owner]     Владелец заметок и пинов, см. fixedOwner
 */
export function openLessonSheet({ lesson, date, conflicts, pins, owner = fixedOwner() }) {
    const dayIso = isoDayNumber(date);
    const weekStart = epochDays(startOfWeek(date));
    const existingPin = findPin(pins, weekStart, dayIso, lesson.time);
    const isPinnedHere = existingPin
        ? isLessonPinned(lesson, conflicts, pins, weekStart, dayIso)
        : false;
    const hasConflicts = conflicts.length > 1;

    const sheet = el('div.bottom-sheet.lesson-sheet');
    const close = openSheet(sheet);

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
                // Тот же объединённый список, что в поиске: у заочной пары
                // имя полное и с кафедрой, в очном списке его нет. Не нашли —
                // поиск остаётся запасным путём.
                const [fullTime, extramural] = await Promise.all([
                    api.teachers().catch(() => []),
                    loadZaochTeacherKeys(api).catch(() => []),
                ]);
                const found = findTeacher(mergeTeachers(fullTime || [], extramural), lesson.teacher);
                navigate(found
                    ? teacherHref(found)
                    : `#/settings/teacher-search?query=${encodeURIComponent(stripKafedra(lesson.teacher))}`);
            },
        }, t('findTeacher')));
    }

    // «Материалы кафедры …» — по кафедрам предмета, у которых есть документы;
    // кнопки появляются по ответу сервера, на своём месте над «Заметкой».
    const materials = el('div');
    sheet.appendChild(materials);
    api.materials.ofSubject(lesson.subject).then(kafedras => {
        for (const { kafedra } of kafedras || []) {
            materials.appendChild(el('button.lesson-sheet-action', {
                onClick: () => {
                    close();
                    navigate(`#/materials?kafedra=${encodeURIComponent(kafedra)}`);
                },
            }, t('materialsOfDepartment', { name: kafedra })));
        }
    }).catch(() => {});

    // Кнопка «Заметка».
    sheet.appendChild(el('button.lesson-sheet-action', {
        onClick: () => {
            close();
            openNoteDialog({ lesson, date, owner });
        },
    }, t('noteButton')));

    // Кнопки «Закрепить» / «Открепить» — показываем только когда есть
    // конфликт (несколько пар на один слот).
    if (hasConflicts) {
        sheet.appendChild(el('div.lesson-sheet-divider'));
        if (existingPin && isPinnedHere) {
            sheet.appendChild(el('button.lesson-sheet-action.action-danger', {
                onClick: async () => {
                    await unpinLesson(existingPin.weekStartEpochDays, dayIso, lesson.time, owner());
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
                        owner: owner(),
                    });
                    close();
                },
            }, t('pinLessonForWeek')));
        }
    }
}

function openNoteDialog({ lesson, date, owner = fixedOwner() }) {
    const existing = findNote(owner(), lesson.subject, date);
    // Новая заметка — на эту дату: чаще пишут «сдать реферат», чем то, что
    // повторяется каждую неделю.
    let everyWeek = !!existing && !existing.date;
    // Пока диалог открыт, группа могла получить новый id, и заметка перешла к нему.
    const stored = () => existing && { ...existing, owner: owner() };
    const dialog = el('div.note-dialog');
    const close = openSheet(dialog);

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
                owner: owner(),
                date: everyWeek ? '' : isoDate(date),
            }, stored());
            close();
        },
    }, t('noteSave'));

    const deleteBtn = existing
        ? el('button.btn.btn-text.action-danger', {
            onClick: async () => {
                await deleteNote(stored());
                close();
            },
        }, t('noteDelete'))
        : el('button.btn.btn-text', { onClick: close }, t('colorCancel'));

    const dateText = dayMonth(date);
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
    queueMicrotask(() => textarea.focus());
}

/**
 * Диалог своего события на день `date` — зеркало `DayEventDialog` из
 * ScheduleScreen.kt. `event` — правимое событие, без него — новое.
 */
export function openDayEventDialog({ date, event = null, owner = fixedOwner() }) {
    const dialog = el('div.note-dialog');
    const close = openSheet(dialog);

    const textarea = el('textarea.note-textarea', { placeholder: t('dayEventHint'), rows: 3 });
    textarea.value = event?.text || '';
    // Часы и минуты двумя списками: <input type="time"> рисует AM/PM по
    // языку браузера, а нам нужны 24 часа при любом языке.
    const [hh, mm] = (event?.time || '12:00').split(':');
    const pad = n => String(n).padStart(2, '0');
    const numberSelect = (count, value) => {
        const select = el('select.day-event-input.day-event-time', null,
            ...Array.from({ length: count }, (_, i) => el('option', { value: pad(i) }, pad(i))));
        select.value = pad(+value || 0);
        return select;
    };
    const hours = numberSelect(24, hh);
    const minutes = numberSelect(60, mm);
    const room = el('input.day-event-input', { type: 'text', placeholder: t('dayEventRoom') });
    room.value = event?.room || '';

    const saveBtn = el('button.btn.btn-text', {
        onClick: async () => {
            const text = textarea.value.trim();
            if (!text) { textarea.focus(); return; }
            await saveEvent({
                id: event?.id ?? Date.now(),
                owner: event?.owner ?? owner(),
                date: isoDate(date),
                time: `${hours.value}:${minutes.value}`,
                text,
                room: room.value.trim(),
            });
            close();
        },
    }, t('noteSave'));
    const secondBtn = event
        ? el('button.btn.btn-text.action-danger', {
            onClick: async () => { await deleteEvent(event); close(); },
        }, t('noteDelete'))
        : el('button.btn.btn-text', { onClick: close }, t('colorCancel'));

    dialog.appendChild(el('div.note-dialog-title', null, t(event ? 'dayEventTitle' : 'dayEventAdd')));
    dialog.appendChild(el('div.day-event-date', null, dayMonth(date)));
    dialog.appendChild(textarea);
    dialog.appendChild(el('div.day-event-label', null, t('dayEventTime'),
        el('span.day-event-time-fields', null, hours, ':', minutes)));
    dialog.appendChild(room);
    dialog.appendChild(el('div.note-dialog-actions', null, secondBtn, saveBtn));
    queueMicrotask(() => textarea.focus());
}
