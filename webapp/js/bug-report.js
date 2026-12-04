/**
 * Форма «Сообщить об ошибке». Пользователь описывает проблему и по
 * желанию прикладывает обезличенный снимок состояния приложения —
 * версия, устройство, размер экрана, выбранная группа, что лежит в
 * кэшах и последние ошибки клиента. Всё уходит по каналу аналитики
 * событием `bug_report`, дальше видно в аналитике.
 *
 * В снимок не попадает ничего, что указывает на конкретного человека:
 * ни имени, ни телефона, ни id аккаунта Telegram/VK. Анонимный
 * идентификатор аналитики тот же, что и у остальных событий, — по нему
 * отчёт связывается с ошибками этого же клиента.
 */
import { el, openSheet } from './components.js';
import { t } from './i18n.js';
import { sendBugReport, recentErrors, isShareAnalyticsEnabled } from './analytics.js';
import { store, CACHE_KEYS } from './cache.js';
import { appState } from './main.js';
import { platformName, vkLaunchParams, colorScheme } from './platform.js';
import { icons } from './icons.js';

const MAX_TEXT = 1000;

export function openBugReportDialog(route) {
    const sheet = el('div.bottom-sheet.bug-sheet');
    const close = openSheet(sheet);

    const textarea = el('textarea.bug-field', {
        placeholder: t('bugReportWhatHint'),
        rows: 4,
        maxlength: String(MAX_TEXT),
        'aria-label': t('bugReportWhat'),
    });
    const counter = el('div.bug-count', null, `0 / ${MAX_TEXT}`);

    // Без контакта студент не знает, ответят ли ему.
    const contactInput = el('input.bug-field', {
        type: 'text',
        placeholder: t('bugReportContactPlaceholder'),
        maxlength: '100',
        'aria-label': t('bugReportContactLabel'),
    });

    const attach = el('input', { type: 'checkbox', class: 'analytics-toggle' });
    attach.checked = true;
    const attachRow = el('label.bug-attach', null,
        el('span.menu-row-text', null,
            el('b', null, t('bugReportAttachTitle')),
            el('span', null, t('bugReportAttachDescription')),
        ),
        attach,
    );

    const status = el('div.bug-status');
    const cancelBtn = el('button.btn.btn-text', { type: 'button', onClick: close }, t('colorCancel'));
    const sendBtn = el('button.btn.btn-primary.bug-send', {
        type: 'button',
        onClick: async () => {
            const text = textarea.value.trim();
            if (!text) { textarea.focus(); return; }
            sendBtn.disabled = true;
            status.textContent = '';
            const contact = contactInput.value.trim();
            const diagnostics = attach.checked ? await collectDiagnostics(route) : null;
            const ok = await sendBugReport({ text, screen: route, diagnostics, contact });
            if (!ok) {
                status.textContent = t('bugReportFailed');
                sendBtn.disabled = false;
                return;
            }
            // Отправилось — благодарность вместо формы, закрываем сами.
            sheet.replaceChildren(el('div.bottom-sheet-handle'), el('div.bug-sent', null,
                el('span.bug-sent-ic', null, icons.msCheck()),
                el('b', null, t('bugReportSent')),
                el('span', null, t(contact ? 'bugReportThanksContact' : 'bugReportThanksNoContact')),
            ));
            setTimeout(close, 2500);
        },
    }, icons.msSend(), t('bugReportSend'));
    // Пустое обращение не отправить — кнопка неактивна, а не молчит при нажатии.
    sendBtn.disabled = true;
    textarea.addEventListener('input', () => {
        sendBtn.disabled = !textarea.value.trim();
        counter.textContent = `${textarea.value.length} / ${MAX_TEXT}`;
    });

    sheet.append(
        el('div.bottom-sheet-handle'),
        el('h2.sheet-title', null, t('bugReportMenu')),
        el('p.sheet-sub', null, t('bugReportIntro')),
        el('label.bug-label', null, el('span', null, t('bugReportWhat')), textarea, counter),
        el('label.bug-label', null, el('span', null, t('bugReportContactLabel')), contactInput),
        attachRow,
        status,
        el('div.sheet-actions', null, cancelBtn, sendBtn),
    );
    queueMicrotask(() => textarea.focus());
}

/**
 * Снимок состояния приложения строками `ключ=значение` — так его
 * удобно читать прямо в логах, без разбора JSON.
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
        store.getJson(CACHE_KEYS.calendar, null).catch(() => null),
        store.getJson(CACHE_KEYS.curriculum, null).catch(() => null),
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
