import { el, topBar, scaffold, openSheet } from '../components.js';
import { t } from '../i18n.js';
import { back, navigate } from '../router.js';
import { appState } from '../main.js';
import { api } from '../api.js';
import { icons } from '../icons.js';
import {
    isShareAnalyticsEnabled, setShareAnalytics, event as analyticsEvent, appVersionName,
} from '../analytics.js';
import { openLink, requestBotWriteAccess } from '../platform.js';
import { notificationsAvailable, loadNotificationSettings, saveNotificationSettings } from '../notifications.js';
import { openBugReportDialog } from '../bug-report.js';
import { isTabRoot, centerInfo, openCenterActionSheet } from '../tab-bar.js';
import { subjectDisplayName } from '../subject.js';
import { store, CACHE_KEYS } from '../cache.js';
import { dateFromIso, formatDateDot, exportEnd, periodText, dayMonth } from '../dateutil.js';

const DONATE_URL = 'https://boosty.to/spy_me/donate';

export async function renderSettings() {
    // Вид — как в мобильном меню: синие заголовки секций, пункты с иконкой
    // полужирные, в «О приложении» без шевронов.
    const sectionTitle = (text) => el('div.section-title.settings-section-title', null, text);

    const settingsRow = ({ icon, title, subtitle, onClick, chevron = true, accent = false }) =>
        el('div.card.clickable.settings-row', { onClick },
            icon ? el('div.settings-row-icon', null, icon) : null,
            el('div.settings-row-text', null,
                el(`div.settings-row-title${accent ? '.accent' : ''}`, null, title),
                subtitle ? el('div.settings-row-sub', null, subtitle) : null,
            ),
            chevron ? el('div.settings-row-chev', null, icons.chevronRight()) : null,
        );

    // Перед выгрузкой объясняем, что попадёт в календарь: без этого файл
    // открывался молча, и было непонятно, на какой срок и с какими неделями.
    const onExport = () => {
        const sg = appState.selectedGroup.get();
        if (!sg) return;
        const calendar = cachedCalendar?.calendar || null;
        const end = exportEnd(new Date(), calendar);
        const endText = dayMonth(end);
        const close = openSheet(el('div.note-dialog', null,
            el('div.note-dialog-title', null, t('exportSchedule')),
            el('div.export-dialog-text', null,
                t(calendar ? 'icsExportBody' : 'icsExportNoCalendar', { date: endText })),
            el('div.note-dialog-actions', null,
                el('button.btn.btn-text', { onClick: () => close() }, t('colorCancel')),
                el('button.btn.btn-text', {
                    onClick: () => {
                        close();
                        // Через openLink, а не window.open: во встроенном браузере
                        // Telegram всплывающее окно блокируется молча.
                        openLink(api.scheduleIcsUrl(sg.id, sg.name, calendar ? cachedCalendar.selection : null));
                    },
                }, t('icsExportConfirm')),
            ),
        ));
    };

    // Подписи «настроено / не настроено» под графиком и учебным планом —
    // как в мобильных настройках.
    const [cachedCalendar, cachedCurriculum, cachedSchedule] = await Promise.all([
        store.getJson(CACHE_KEYS.calendar, null).catch(() => null),
        store.getJson(CACHE_KEYS.curriculum, null).catch(() => null),
        store.getJson(CACHE_KEYS.schedule, null).catch(() => null),
    ]);
    // Состояние сессии видно сразу под пунктом — без захода внутрь, как в
    // мобильных настройках.
    const examSubtitle = examMenuSubtitle(cachedSchedule?.examState);
    // Вместо «Настроен» — что идёт сейчас и какой план выбран: студент
    // ничего не настраивал, а «сейчас занятия, до 29 декабря» ему полезно.
    const calendarSubtitle = cachedCalendar
        ? (periodText(cachedCalendar.calendar, new Date()) || t('academicCalendarConfigured'))
        : t('academicCalendarNotConfigured');
    const curriculumSubtitle = cachedCurriculum
        ? (cachedCurriculum.curriculum?.meta?.courseSemester || t('academicCalendarConfigured'))
        : t('curriculumNotConfigured');

    return scaffold({
        topBar: topBar({ title: t('settingsTitle'), onBack: isTabRoot() ? null : back }),
        children: [
            // Новости — перед разделом оформления
            settingsRow({
                icon: icons.newspaper(),
                title: t('newsMenu'),
                onClick: () => navigate('#/news'),
            }),
            settingsRow({
                icon: icons.leaderboard(),
                title: t('ratingsMenu'),
                onClick: () => navigate('#/ratings'),
            }),

            // Раздел оформления. Заголовка секции нет — он дублировал бы
            // строку под собой, в мобильных настройках его тоже нет.
            settingsRow({
                icon: icons.palette(),
                title: t('appearanceMenu'),
                onClick: () => navigate('#/settings/appearance'),
            }),
            settingsRow({
                icon: icons[centerInfo().icon](),
                title: t('centerActionTitle'),
                subtitle: t(centerInfo().title),
                onClick: openCenterActionSheet,
            }),

            // Уведомления — как в мобилке, но присылает их бот: только в
            // Telegram и для очной группы.
            ...(notificationsAvailable() ? [sectionTitle(t('notificationsSection')), notificationsSection()] : []),

            // Раздел группы
            sectionTitle(t('groupSection')),
            // Группа: подпись сверху, имя крупно, значок смены справа.
            el('div.card.clickable.settings-row', { onClick: () => navigate('#/groups') },
                el('div.settings-row-text', null,
                    el('div.settings-row-sub', null, t('currentGroup')),
                    el('div.settings-group-name', null, subjectDisplayName(appState.selectedSubject.get()) || '—'),
                ),
                el('div.settings-row-icon', { 'aria-label': t('changeGroup') }, icons.swapHoriz()),
            ),

            // Дополнительно
            sectionTitle(t('extraSection')),
            settingsRow({ icon: icons.eventNote(),     title: t('examScheduleMenu'),     subtitle: examSubtitle, onClick: () => navigate('#/settings/exams') }),
            settingsRow({ icon: icons.person(),        title: t('teacherScheduleMenu'),  onClick: () => navigate('#/settings/teacher-search') }),
            settingsRow({ icon: icons.place(),         title: t('roomSearchMenu'),       onClick: () => navigate('#/settings/room') }),
            settingsRow({ icon: icons.swapHoriz(),     title: t('compareMenu'),          onClick: () => navigate('#/settings/compare') }),
            settingsRow({ icon: icons.dateRange(),     title: t('exportSchedule'),       onClick: onExport }),
            settingsRow({ icon: icons.calendarMonth(), title: t('academicCalendarMenu'), subtitle: calendarSubtitle,   onClick: () => navigate('#/settings/calendar') }),
            settingsRow({ icon: icons.menuBook(),      title: t('curriculumMenu'),       subtitle: curriculumSubtitle, onClick: () => navigate('#/settings/curriculum') }),

            // Конфиденциальность
            sectionTitle(t('privacySection')),
            (() => {
                const checkbox = el('input', {
                    type: 'checkbox',
                    checked: isShareAnalyticsEnabled() ? 'checked' : null,
                    onChange: (e) => {
                        setShareAnalytics(e.target.checked);
                    },
                    class: 'analytics-toggle',
                });
                checkbox.checked = isShareAnalyticsEnabled();
                const row = el('label.card.analytics-row', null,
                    el('div.settings-row-text', null,
                        el('div.settings-row-title', null, t('shareAnalyticsTitle')),
                        el('div.settings-row-sub', null, t('shareAnalyticsDescription')),
                    ),
                    checkbox,
                );
                return row;
            })(),

            // О приложении
            sectionTitle(t('aboutSection')),
            settingsRow({
                title: t('bugReportMenu'),
                chevron: false,
                onClick: () => openBugReportDialog('Settings'),
            }),
            settingsRow({
                title: t('privacyPolicy'),
                chevron: false,
                onClick: () => {
                    analyticsEvent('privacy_policy_opened', 'Settings');
                    navigate('#/settings/privacy');
                },
            }),
            settingsRow({
                title: t('supportAuthor'),
                chevron: false,
                accent: true,
                onClick: () => {
                    analyticsEvent('support_author_clicked', 'Settings');
                    openLink(DONATE_URL);
                },
            }),
            // Номер сборки студенту ничего не говорит; он уходит в форму обращения.
            el('div.settings-version', null, `${t('appVersion')} ${appVersionName()}`),
        ],
    });
}

/**
 * Две карточки как в мобильных настройках: «Первая пара дня» (до 240 минут)
 * и «Пара после окна» (до 90). Настройки грузятся с сервера, каждое
 * изменение сразу сохраняется.
 */
function notificationsSection() {
    const box = el('div.notif-section', null, el('div.settings-row-sub', null, t('notifBotHint')));
    const status = el('div.settings-row-sub.notif-status');
    let settings = null;

    const save = async (next) => {
        const prev = settings;
        settings = next;
        render();
        try {
            await saveNotificationSettings(settings);
            status.textContent = '';
        } catch {
            settings = prev;
            render();
            status.textContent = t('notifSaveFailed');
        }
    };

    const card = (label, enabledKey, minutesKey, max) => {
        const toggle = el('input', {
            type: 'checkbox',
            class: 'analytics-toggle',
            onChange: async (e) => {
                const on = e.target.checked;
                // Без разрешения бот не сможет написать тому, кто открыл
                // мини-приложение по прямой ссылке.
                if (on && !(await requestBotWriteAccess())) {
                    e.target.checked = false;
                    status.textContent = t('notifWriteDenied');
                    return;
                }
                save({ ...settings, [enabledKey]: on });
            },
        });
        toggle.checked = settings[enabledKey];
        const minutes = el('input.notif-minutes', {
            type: 'number', min: '1', max: String(max), inputmode: 'numeric', value: String(settings[minutesKey]),
            onChange: (e) => {
                const v = parseInt(e.target.value, 10);
                if (Number.isFinite(v) && v >= 1 && v <= max) save({ ...settings, [minutesKey]: v });
                else e.target.value = String(settings[minutesKey]);
            },
        });
        return el('div.card.notif-card', null,
            el('label.analytics-row.notif-row', null,
                el('div.settings-row-text', null, el('div.settings-row-title', null, label)),
                toggle,
            ),
            settings[enabledKey]
                ? el('div.notif-minutes-row', null,
                    el('span.settings-row-sub', null, t('notifMinutesBefore')),
                    minutes,
                    el('span.settings-row-sub', null, `(1–${max})`))
                : null,
        );
    };

    const cards = el('div.notif-cards');
    const render = () => cards.replaceChildren(
        card(t('notifFirstLesson'), 'firstLessonEnabled', 'firstLessonMinutes', 240),
        card(t('notifAfterGap'), 'afterGapEnabled', 'afterGapMinutes', 90),
    );
    box.append(cards, status);

    loadNotificationSettings()
        .then(s => { settings = s; render(); })
        .catch(() => { status.textContent = t('notifSaveFailed'); });
    return box;
}

function examMenuSubtitle(examState) {
    if (!examState) return null;
    const type = examState.type || '';
    if (type.endsWith('NotYet') || examState.availableFrom) {
        return t('examsAvailableFromShort').replace('{date}', formatDateDot(dateFromIso(examState.availableFrom)));
    }
    if (type.endsWith('NoData')) return t('examsNotPublishedShort');
    const now = new Date();
    now.setHours(0, 0, 0, 0);
    const next = (examState.exams || []).find(ex => new Date(ex.dateTime) >= now);
    if (!next) return null;
    const d = new Date(next.dateTime);
    return t('examsNextShort').replace('{date}', dayMonth(d));
}
