/**
 * Раздел старосты: `#/rollcall` – беседы, `#/rollcall/{chat}` – настройки,
 * `…/students` – студенты, `…/history` – все переклички, `…/history/{id}` – кто был.
 * Заменяет меню настроек, которое прежний бот показывал кнопками в чате.
 */
import { el, topBar, scaffold, spinner, emptyState, button, openSheet, segmented } from '../components.js';
import { t } from '../i18n.js';
import { back, navigate } from '../router.js';
import { icons } from '../icons.js';
import { event as analyticsEvent } from '../analytics.js';
import { dateFromIso, dayMonth, hhmm, madiNow } from '../dateutil.js';
import {
    rollcallApi, rollcallAvailable, rollcallHistory, loadRollcallChats, loadRollcallHistory, putRollcallChat,
} from '../rollcall.js';
import { switchRow } from './settings.js';

const ANSWERS = ['HERE', 'REASON', 'ABSENT'];
const ERRORS = {
    bad_timer: 'rollcallErrTimer', bad_text: 'rollcallErrText', bad_group: 'rollcallErrGroup',
    groups_unavailable: 'rollcallErrGroups', no_group: 'rollcallErrNoGroup', bad_name: 'rollcallErrName',
    bad_birthdate: 'rollcallErrBirthdate', no_students: 'rollcallErrNoStudents', already_active: 'rollcallErrActive',
    lesson_ahead: 'rollcallErrAhead', no_private: 'rollcallErrPrivate', send_failed: 'rollcallErrSend',
};

/** Что не так – словами: код сервера или общее «не получилось». */
export const rollcallErrorText = (e) => t(ERRORS[e?.code] || 'rollcallErrCommon');

const group = (...rows) => el('div.menu-group', null, ...rows);
const title = (text) => el('h2.menu-section-title', null, text);

function row(label, value, onClick) {
    return el('button.menu-row.rollcall-row', { type: 'button', onClick },
        el('span.menu-row-text', null, el('b', null, label), value ? el('span', null, value) : null),
        el('span.menu-row-chev', null, icons.msChevronRight()));
}

/** Шторка с одним полем. `save` бросил ошибку – она остаётся открытой и показывает причину. */
function editSheet({ label, hint, value = '', multiline = false, inputmode, save }) {
    const input = el(multiline ? 'textarea.note-textarea' : 'input.rollcall-input', {
        ...(multiline ? { rows: 4 } : { type: 'text' }), ...(inputmode ? { inputmode } : {}), 'aria-label': label,
    });
    input.value = value;
    const status = el('div.rollcall-error', { role: 'alert' });
    const submit = el('button.btn.btn-text', {
        onClick: async () => {
            submit.disabled = true;
            try {
                await save(input.value.trim());
                close();
            } catch (e) {
                status.textContent = rollcallErrorText(e);
                submit.disabled = false;
            }
        },
    }, t('noteSave'));
    const close = openSheet(el('div.note-dialog', null,
        el('div.note-dialog-title', null, label),
        hint ? el('div.export-dialog-text', null, hint) : null,
        input, status,
        el('div.note-dialog-actions', null, el('button.btn.btn-text', { onClick: () => close() }, t('colorCancel')), submit),
    ));
    queueMicrotask(() => input.focus());
}

/** Вопрос перед действием, которое увидит вся беседа или которое не отменить. */
export function confirmSheet({ label, text, action, danger = false, run }) {
    const status = el('div.rollcall-error', { role: 'alert' });
    const submit = el(`button.btn.btn-text${danger ? '.action-danger' : ''}`, {
        onClick: async () => {
            submit.disabled = true;
            try {
                await run();
                close();
            } catch (e) {
                status.textContent = rollcallErrorText(e);
                submit.disabled = false;
            }
        },
    }, action);
    const close = openSheet(el('div.note-dialog', null,
        el('div.note-dialog-title', null, label),
        text ? el('div.export-dialog-text', null, text) : null,
        status,
        el('div.note-dialog-actions', null, el('button.btn.btn-text', { onClick: () => close() }, t('colorCancel')), submit),
    ));
}

/** Экран, который сначала показывает крутилку, а данные рисует, когда пришли. */
function loadingScreen(titleText, load) {
    const body = el('div', null, el('div.center-pad', null, spinner()));
    const run = () => load(body).catch(e => body.replaceChildren(emptyState({
        // 401 – подпись старше суток, 403 – больше не админ: повтор не поможет.
        title: t([401, 403].includes(e?.status) ? 'rollcallNoAccess' : 'rollcallLoadFailed'),
        action: [401, 403].includes(e?.status) ? null : button({ label: t('retry'), onClick: run }),
    })));
    run();
    return scaffold({ topBar: topBar({ title: titleText, onBack: back }), children: [body] });
}

async function chatById(id) {
    // Всегда с сервера: настройки мог сменить другой админ или команда в беседе.
    const chat = (await loadRollcallChats()).find(c => c.id === id);
    if (!chat) throw Object.assign(new Error('no chat'), { status: 403 });
    return chat;
}

export async function renderRollcallChats() {
    return loadingScreen(t('rollcallMenu'), async (body) => {
        const chats = rollcallAvailable() ? await loadRollcallChats() : [];
        if (!chats.length) return body.replaceChildren(emptyState({ title: t('rollcallNoChats'), subtitle: t('rollcallNoChatsHint') }));
        body.replaceChildren(
            title(t('rollcallChats')),
            group(...chats.map(c => row(c.title, c.settings.group?.name || t('rollcallGroupUnset'), () => navigate(`#/rollcall/${c.id}`)))),
        );
    });
}

export async function renderRollcallChat(params) {
    const id = Number(params.chat);
    return loadingScreen(t('rollcallMenu'), async (body) => {
        // Живёт дольше перерисовок: ошибка должна пережить возврат тумблера на место.
        const status = el('div.rollcall-error', { role: 'alert' });
        const draw = (chat) => {
            const s = chat.settings;
            const save = async (patch) => {
                const fresh = await rollcallApi.saveSettings(id, patch);
                putRollcallChat(fresh);
                status.textContent = '';
                draw(fresh);
            };
            // Тумблер при ошибке возвращаем на место: экран перерисовываем из прежних настроек.
            const toggle = (key) => (on) => save({ [key]: on }).catch(e => { draw(chat); status.textContent = rollcallErrorText(e); });
            const topics = Object.entries(s.topics);
            body.replaceChildren(
                title(chat.title),
                group(
                    row(t('rollcallHistory'), null, () => navigate(`#/rollcall/${id}/history`)),
                    row(t('rollcallStudents'), null, () => navigate(`#/rollcall/${id}/students`)),
                ),
                title(t('rollcallSettings')),
                status,
                group(
                    row(t('yourGroup'), s.group?.name || t('rollcallGroupUnset'), () => editSheet({
                        label: t('yourGroup'), hint: t('rollcallGroupHint'), value: s.group?.name || '', save: (v) => save({ group: v }),
                    })),
                    row(t('rollcallTimer'), s.timer ? t('rollcallMinutes', { n: s.timer }) : t('rollcallOff'), () => editSheet({
                        label: t('rollcallTimer'), hint: t('rollcallTimerHint'), value: String(s.timer), inputmode: 'numeric',
                        // Не число – пусть откажет сервер: у него и текст ошибки, и пределы.
                        save: (v) => save({ timer: /^\d{1,3}$/.test(v) ? Number(v) : -1 }),
                    })),
                    switchRow(t('rollcallBirthdays'), t('rollcallBirthdaysHint'), s.birthdays, toggle('birthdays')),
                    switchRow(t('rollcallMorning'), t('rollcallMorningHint'), s.morning, toggle('morning')),
                ),
                ...(topics.length ? [
                    title(t('rollcallTopic')),
                    segmented([[0, t('rollcallTopicMain')], ...topics.map(([k, v]) => [Number(k), v])], s.threadId ?? 0,
                        (v) => save({ threadId: v }).catch(e => { status.textContent = rollcallErrorText(e); })),
                ] : []),
                title(t('rollcallTexts')),
                group(
                    row(t('rollcallMessage'), s.message, () => editSheet({
                        label: t('rollcallMessage'), value: s.message, multiline: true, save: (v) => save({ message: v }),
                    })),
                    ...ANSWERS.map(a => {
                        const text = s.buttons[a] || chat.defaultButtons[a];
                        return row(text, null, () => editSheet({
                            label: t('rollcallButton'), hint: t('rollcallButtonHint'), value: text,
                            // Прежний стандартный текст не сохраняем: у прошедшей пары он звучит иначе.
                            save: (v) => save({ buttons: { [a]: v === chat.defaultButtons[a] ? '' : v } }),
                        }));
                    }),
                ),
            );
        };
        draw(await chatById(id));
    });
}

export async function renderRollcallStudents(params) {
    const id = Number(params.chat);
    return loadingScreen(t('rollcallStudents'), async (body) => {
        const draw = (students) => {
            const open = (s, i) => {
                const patch = async (change) => { draw(await rollcallApi.saveStudent(id, s.userId, change)); close(); };
                const birthdate = s.birthdate ? s.birthdate.split('-').reverse().join('.') : '';
                const close = openSheet(el('div.note-dialog', null,
                    el('div.note-dialog-title', null, s.name),
                    group(
                        row(t('rollcallName'), s.name, () => editSheet({ label: t('rollcallName'), value: s.name, save: (v) => patch({ name: v }) })),
                        row(t('rollcallBirthdate'), birthdate || '—', () => editSheet({
                            label: t('rollcallBirthdate'), hint: t('rollcallBirthdateHint'), value: birthdate, save: (v) => patch({ birthdate: v }),
                        })),
                        row(t('rollcallPosition'), String(i + 1), () => editSheet({
                            label: t('rollcallPosition'), value: String(i + 1), inputmode: 'numeric',
                            save: (v) => patch({ position: parseInt(v, 10) || i + 1 }),
                        })),
                    ),
                    el('div.note-dialog-actions', null, el('button.btn.btn-text.action-danger', {
                        onClick: () => confirmSheet({
                            label: s.name, text: t('rollcallDeleteStudent'), action: t('noteDelete'), danger: true,
                            run: async () => { draw(await rollcallApi.deleteStudent(id, s.userId)); close(); },
                        }),
                    }, t('noteDelete'))),
                ));
            };
            body.replaceChildren(
                students.length
                    ? group(...students.map((s, i) => row(`${i + 1}. ${s.name}`, null, () => open(s, i))))
                    : emptyState({ title: t('rollcallNoStudents') }),
                el('div.materials-note', null, t('rollcallAddStudentHint')),
            );
        };
        draw(await rollcallApi.students(id));
    });
}

const counts = (r) => el('span.rollcall-counts', null,
    el('span', null, `✅ ${r.here}`), el('span', null, `❌ ${r.total - r.here}`));

/** «12 октября, 12:35» по Москве. */
function when(iso) {
    const d = madiNow(new Date(iso));
    return `${dayMonth(d, true)}, ${hhmm(d)}`;
}

const lessonText = (l) => `${dayMonth(dateFromIso(l.date), true)}, ${l.time}`;

export async function renderRollcallHistory(params) {
    const id = Number(params.chat);
    return loadingScreen(t('rollcallHistory'), async (body) => {
        const list = await loadRollcallHistory(id);
        body.replaceChildren(
            list.length
                ? group(...list.map(r => el('button.menu-row.rollcall-row', { type: 'button', onClick: () => navigate(`#/rollcall/${id}/history/${r.id}`) },
                    el('span.menu-row-text', null,
                        el('b', null, r.lesson ? r.lesson.subject : t('rollcallOne')),
                        el('span', null, r.lesson ? lessonText(r.lesson) : when(r.startedAt)),
                    ),
                    counts(r))))
                : emptyState({ title: t('rollcallNoHistory') }),
            el('div.materials-note', null, t('rollcallHistoryNote')),
        );
    });
}

/** Кто был на паре – тот же список, что бот присылает старосте в личку. */
export async function renderRollcallDetail(params) {
    const chatId = Number(params.chat);
    const id = Number(params.id);
    return loadingScreen(t('rollcallOne'), async (body) => {
        const draw = async () => {
            const r = await rollcallApi.get(chatId, id);
            const names = (answers) => r.entries.filter(e => answers.includes(e.answer));
            const section = (key, list) => (list.length ? [
                title(`${t(key)}: ${list.length}`),
                group(...list.map(e => el('div.rollcall-person', null, e.name,
                    e.answer === 'REASON' ? el('span', null, t('rollcallReason')) : null))),
            ] : []);
            body.replaceChildren(
                el('div.rollcall-head', null,
                    el('b', null, r.lesson ? r.lesson.subject : t('rollcallOne')),
                    el('span', null, r.lesson ? lessonText(r.lesson) : when(r.startedAt)),
                    counts(r),
                ),
                ...(r.finishedAt ? [] : [el('div.rollcall-actions', null,
                    button({ label: t('refresh'), kind: 'tonal', onClick: () => draw().catch(() => {}) }),
                    button({
                        label: t('rollcallFinish'),
                        onClick: () => confirmSheet({
                            label: t('rollcallFinish'), text: t('rollcallFinishText'), action: t('rollcallFinish'),
                            run: async () => {
                                await rollcallApi.finish(chatId, id);
                                await draw();
                                loadRollcallHistory(chatId).catch(() => {});
                            },
                        }),
                    }),
                )]),
                ...section('rollcallHere', names(['HERE'])),
                ...section('rollcallAway', [...names(['REASON']), ...names(['ABSENT'])]),
                ...section('rollcallSilent', names([null])),
            );
        };
        await draw();
    });
}

/** Кнопка или итог под парой; `changed` – перерисовать расписание после запуска. */
export function lessonRollcallRow({ chat, state, lesson, date }) {
    // Нажатие на саму карточку открывает шторку пары.
    const own = (fn) => (e) => { e.stopPropagation(); fn(); };
    if (state.rollcall) {
        return el('button.rollcall-chip', {
            type: 'button', 'aria-label': t('rollcallOne'),
            onClick: own(() => navigate(`#/rollcall/${chat.id}/history/${state.rollcall.id}`)),
        }, counts(state.rollcall));
    }
    return el('button.rollcall-chip', {
        type: 'button',
        onClick: own(() => confirmSheet({
            label: t('rollcallStart'),
            text: t('rollcallStartText', { chat: chat.title, lesson: `${lesson.subject}, ${dayMonth(dateFromIso(date))}, ${lesson.time}` }),
            action: t('rollcallStart'),
            run: async () => {
                await rollcallApi.start(chat.id, { date, time: lesson.time, subject: lesson.subject });
                analyticsEvent('rollcall_started', 'Schedule');
                await loadRollcallHistory(chat.id).catch(() => rollcallHistory.get());
            },
        })),
    }, t('rollcallStart'));
}
