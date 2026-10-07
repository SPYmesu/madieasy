import { el, topBar, scaffold, card } from '../components.js';
import { t, currentStrings } from '../i18n.js';
import { back, navigate } from '../router.js';
import { appState } from '../main.js';
import { api } from '../api.js';
import { icons } from '../icons.js';
import {
    isShareAnalyticsEnabled, setShareAnalytics, event as analyticsEvent, appVersionName,
} from '../analytics.js';
import { openLink } from '../platform.js';
import { openBugReportDialog } from '../bug-report.js';
import { store } from '../cache.js';
import { dateFromIso, formatDateDot, exportEnd, periodText } from '../dateutil.js';

const DONATE_URL = 'https://boosty.to/spy_me/donate';

export async function renderSettings() {
    const selectedGroup = appState.selectedGroup.get();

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
        const endText = `${end.getDate()} ${currentStrings().monthsGenitive[end.getMonth()]}`;
        const scrim = el('div.bottom-sheet-scrim', {
            onClick: (e) => { if (e.target === scrim) scrim.remove(); },
        });
        scrim.appendChild(el('div.note-dialog', null,
            el('div.note-dialog-title', null, t('exportSchedule')),
            el('div.export-dialog-text', null,
                t(calendar ? 'icsExportBody' : 'icsExportNoCalendar', { date: endText })),
            el('div.note-dialog-actions', null,
                el('button.btn.btn-text', { onClick: () => scrim.remove() }, t('colorCancel')),
                el('button.btn.btn-text', {
                    onClick: () => {
                        scrim.remove();
                        // Через openLink, а не window.open: во встроенном браузере
                        // Telegram всплывающее окно блокируется молча.
                        openLink(api.scheduleIcsUrl(sg.id, sg.name, calendar ? cachedCalendar.selection : null));
                    },
                }, t('icsExportConfirm')),
            ),
        ));
        document.body.appendChild(scrim);
    };

    // Подписи «настроено / не настроено» под графиком и учебным планом —
    // как в мобильных настройках.
    const [cachedCalendar, cachedCurriculum, cachedSchedule] = await Promise.all([
        store.getJson('app.cachedCalendar', null).catch(() => null),
        store.getJson('app.cachedCurriculum', null).catch(() => null),
        store.getJson('app.cachedSchedule', null).catch(() => null),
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
        topBar: topBar({ title: t('settingsTitle'), onBack: back }),
        children: [
            // Новости — перед разделом оформления
            settingsRow({
                icon: icons.newspaper(),
                title: t('newsMenu'),
                onClick: () => navigate('#/news'),
            }),

            // Раздел оформления. Заголовка секции нет — он дублировал бы
            // строку под собой, в мобильных настройках его тоже нет.
            settingsRow({
                icon: icons.palette(),
                title: t('appearanceMenu'),
                onClick: () => navigate('#/settings/appearance'),
            }),

            // Раздел группы
            sectionTitle(t('groupSection')),
            // Группа: подпись сверху, имя крупно, значок смены справа.
            el('div.card.clickable.settings-row', { onClick: () => navigate('#/groups') },
                el('div.settings-row-text', null,
                    el('div.settings-row-sub', null, t('currentGroup')),
                    el('div.settings-group-name', null, selectedGroup ? selectedGroup.name : '—'),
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
    return t('examsNextShort').replace('{date}', `${d.getDate()} ${currentStrings().monthsGenitive[d.getMonth()]}`);
}
