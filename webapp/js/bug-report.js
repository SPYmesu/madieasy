/**
 * Форма «Сообщить об ошибке». Пользователь описывает проблему и по
 * желанию прикладывает обезличенный снимок состояния приложения —
 * версия, устройство, размер экрана, выбранная группа, что лежит в
 * кэшах и последние ошибки клиента. Всё уходит по каналу аналитики
 * событием `bug_report`, дальше видно в Grafana.
 *
 * В снимок не попадает ничего, что указывает на конкретного человека:
 * ни имени, ни телефона, ни id аккаунта Telegram/VK. Анонимный
 * идентификатор аналитики тот же, что и у остальных событий, — по нему
 * отчёт связывается с ошибками этого же клиента.
 */
import { el } from './components.js';
import { t } from './i18n.js';
import { sendBugReport, recentErrors, isShareAnalyticsEnabled } from './analytics.js';
import { store } from './cache.js';
import { appState } from './main.js';
import { platformName, vkLaunchParams, colorScheme } from './platform.js';

const MAX_TEXT = 1000;

export function openBugReportDialog(route) {
    const scrim = el('div.bottom-sheet-scrim', {
        onClick: (e) => { if (e.target === scrim) close(); },
    });
    const dialog = el('div.note-dialog.bug-report-dialog');
    function close() { scrim.remove(); }

    const textarea = el('textarea.note-textarea', {
        placeholder: t('bugReportHint'),
        rows: 5,
        maxlength: String(MAX_TEXT),
    });

    // Без контакта студент не знает, ответят ли ему.
    const contactInput = el('input.note-textarea.bug-report-contact', {
        type: 'text',
        placeholder: t('bugReportContactHint'),
        maxlength: '100',
    });

    const attach = el('input', { type: 'checkbox', class: 'analytics-toggle' });
    attach.checked = true;
    const attachRow = el('label.analytics-row.bug-report-attach', null,
        el('div.settings-row-text', null,
            el('div.settings-row-title', null, t('bugReportAttachTitle')),
            el('div.settings-row-sub', null, t('bugReportAttachDescription')),
        ),
        attach,
    );

    const status = el('div.settings-row-sub.bug-report-status');
    const cancelBtn = el('button.btn.btn-text', { onClick: close }, t('colorCancel'));
    const sendBtn = el('button.btn.btn-text', {
        onClick: async () => {
            const text = textarea.value.trim();
            if (!text) { textarea.focus(); return; }
            sendBtn.disabled = true;
            const diagnostics = attach.checked ? await collectDiagnostics(route) : null;
            const ok = await sendBugReport({ text, screen: route, diagnostics, contact: contactInput.value.trim() });
            status.textContent = ok ? t('bugReportSent') : t('bugReportFailed');
            if (ok) setTimeout(close, 1500);
            else sendBtn.disabled = false;
        },
    }, t('bugReportSend'));
    // Пустое обращение не отправить — кнопка неактивна, а не молчит при нажатии.
    sendBtn.disabled = true;
    textarea.addEventListener('input', () => { sendBtn.disabled = !textarea.value.trim(); });

    dialog.appendChild(el('div.note-dialog-title', null, t('bugReportMenu')));
    dialog.appendChild(textarea);
    dialog.appendChild(contactInput);
    dialog.appendChild(attachRow);
    dialog.appendChild(status);
    dialog.appendChild(el('div.note-dialog-actions', null, cancelBtn, sendBtn));
    scrim.appendChild(dialog);
    document.body.appendChild(scrim);
    queueMicrotask(() => textarea.focus());
}

/**
 * Снимок состояния приложения строками `ключ=значение` — так его
 * удобно читать прямо в Grafana, без разбора JSON.
 */
export async function collectDiagnostics(route) {
    const lines = [];
    const push = (k, v) => {
        if (v === undefined || v === null || v === '') return;
        lines.push(`${k}=${v}`);
    };

    const settings = appState.settings.get() || {};
    const subject = appState.selectedSubject.get();
    const load = appState.lastLoad.get();
    const tg = window.Telegram?.WebApp;

    push('route', route || location.hash || '#/');
    push('platform', platformName);
    if (tg) {
        push('tg', `${tg.version || '?'} ${tg.platform || '?'}`);
        push('tgViewport', `${Math.round(tg.viewportHeight || 0)}/${Math.round(tg.viewportStableHeight || 0)} expanded=${tg.isExpanded}`);
    }
    if (vkLaunchParams) push('vk', vkLaunchParams.vk_platform || '?');
    push('screen', `${window.screen?.width}x${window.screen?.height}`);
    push('viewport', `${window.innerWidth}x${window.innerHeight}`);
    push('dpr', window.devicePixelRatio);
    push('ua', navigator.userAgent);
    push('lang', `${settings.language || '?'} ${navigator.language || ''}`);
    push('theme', `${settings.themeMode || '?'} ${colorScheme() || ''}`);
    push('customColors', appState.customColors.get() ? 'yes' : 'no');
    push('tz', `${Intl.DateTimeFormat().resolvedOptions().timeZone} ${-new Date().getTimezoneOffset()}`);
    push('online', navigator.onLine);
    push('net', navigator.connection?.effectiveType);
    push('navAvailable', appState.navAvailable.get());
    push('analytics', isShareAnalyticsEnabled());

    if (subject?.kind === 'group') push('subject', `group ${subject.name} (${subject.id})`);
    else if (subject?.kind === 'extramural') push('subject', `extramural ${subject.name}`);
    else if (subject?.kind === 'teacher') push('subject', `teacher ${subject.displayName}`);
    else push('subject', 'none');

    if (load) {
        push('schedule', `group=${load.groupId} days=${load.days} weekType=${load.weekType}`);
        push('scheduleError', load.error);
    }

    const [calendar, curriculum, autoSetupGroup, usage] = await Promise.all([
        store.getJson('app.cachedCalendar', null).catch(() => null),
        store.getJson('app.cachedCurriculum', null).catch(() => null),
        store.getJson('app.autoSetupGroup', null).catch(() => null),
        store.cloudUsage().catch(() => null),
    ]);
    push('calendar', calendar
        ? `year=${calendar.calendar?.meta?.year} course=${calendar.calendar?.meta?.course} semesters=${(calendar.calendar?.semesters || []).length} yearId=${calendar.selection?.yearId}`
        : 'none');
    push('curriculum', curriculum
        ? `year=${curriculum.curriculum?.meta?.year} disciplines=${(curriculum.curriculum?.disciplines || []).length} yearId=${curriculum.selection?.yearId}`
        : 'none');
    push('autoSetupGroup', autoSetupGroup || 'none');
    if (usage) push('cloud', `bytes=${usage.bytes} keys=${usage.keys}`);

    const errors = recentErrors();
    if (errors.length) lines.push('errors:\n' + errors.map(e => '  ' + e).join('\n'));

    return lines.join('\n');
}
