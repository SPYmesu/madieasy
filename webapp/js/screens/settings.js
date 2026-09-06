import { el, topBar, scaffold, card } from '../components.js';
import { t } from '../i18n.js';
import { back, navigate } from '../router.js';
import { appState } from '../main.js';
import { api } from '../api.js';
import { icons } from '../icons.js';
import {
    isShareAnalyticsEnabled, setShareAnalytics, event as analyticsEvent, appVersionLabel,
} from '../analytics.js';
import { openLink } from '../platform.js';
import { openBugReportDialog } from '../bug-report.js';
import { store } from '../cache.js';

const DONATE_URL = 'https://boosty.to/spy_me/donate';

export async function renderSettings() {
    const selectedGroup = appState.selectedGroup.get();

    const sectionTitle = (text) => el('div.section-title', null, text);

    const settingsRow = ({ icon, title, subtitle, onClick }) =>
        el('div.card.clickable.settings-row', { onClick },
            icon ? el('div.settings-row-icon', null, icon) : null,
            el('div.settings-row-text', null,
                el('div.settings-row-title', null, title),
                subtitle ? el('div.settings-row-sub', null, subtitle) : null,
            ),
            el('div.settings-row-chev', null, icons.chevronRight()),
        );

    const onExport = () => {
        const sg = appState.selectedGroup.get();
        if (!sg) return;
        const url = api.scheduleIcsUrl(sg.id, sg.name);
        window.open(url, '_blank');
    };

    return scaffold({
        topBar: topBar({ title: t('settingsTitle'), onBack: back }),
        children: [
            // Новости — перед разделом оформления
            settingsRow({
                icon: icons.newspaper(),
                title: t('newsMenu'),
                onClick: () => navigate('#/news'),
            }),

            // Раздел оформления
            sectionTitle(t('appearanceMenu')),
            settingsRow({
                icon: icons.palette(),
                title: t('appearanceMenu'),
                onClick: () => navigate('#/settings/appearance'),
            }),

            // Раздел группы
            sectionTitle(t('groupSection')),
            settingsRow({
                icon: icons.swapHoriz(),
                title: t('currentGroup'),
                subtitle: selectedGroup ? selectedGroup.name : '—',
                onClick: () => navigate('#/groups'),
            }),

            // Дополнительно
            sectionTitle(t('extraSection')),
            settingsRow({ icon: icons.eventNote(),     title: t('examScheduleMenu'),     onClick: () => navigate('#/settings/exams') }),
            settingsRow({ icon: icons.person(),        title: t('teacherScheduleMenu'),  onClick: () => navigate('#/settings/teacher-search') }),
            settingsRow({ icon: icons.calendarMonth(), title: t('roomSearchMenu'),       onClick: () => navigate('#/settings/room') }),
            settingsRow({ icon: icons.swapHoriz(),     title: t('compareMenu'),          onClick: () => navigate('#/settings/compare') }),
            settingsRow({ icon: icons.eventNote(),     title: t('exportSchedule'),       onClick: onExport }),
            settingsRow({ icon: icons.calendarMonth(), title: t('academicCalendarMenu'), onClick: () => navigate('#/settings/calendar') }),
            settingsRow({ icon: icons.menuBook(),      title: t('curriculumMenu'),       onClick: () => navigate('#/settings/curriculum') }),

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
                onClick: () => openBugReportDialog('Settings'),
            }),
            settingsRow({
                title: t('privacyPolicy'),
                onClick: () => {
                    analyticsEvent('privacy_policy_opened', 'Settings');
                    navigate('#/settings/privacy');
                },
            }),
            settingsRow({
                title: t('supportAuthor'),
                onClick: () => {
                    analyticsEvent('support_author_clicked', 'Settings');
                    openLink(DONATE_URL);
                },
            }),
            el('div.settings-version', null, `${t('appVersion')} ${appVersionLabel()}`),
        ],
    });
}
