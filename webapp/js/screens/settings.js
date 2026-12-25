import { el, topBar, scaffold, openSheet } from '../components.js';
import { t, currentStrings } from '../i18n.js';
import { back, navigate } from '../router.js';
import { appState } from '../main.js';
import { api } from '../api.js';
import { icons } from '../icons.js';
import { loadTheme } from '../theme.js';
import {
    isShareAnalyticsEnabled, setShareAnalytics, event as analyticsEvent, appVersionName,
} from '../analytics.js';
import { openLink, requestBotWriteAccess } from '../platform.js';
import { notificationsAvailable, loadNotificationSettings, saveNotificationSettings } from '../notifications.js';
import { openBugReportDialog } from '../bug-report.js';
import { isTabRoot, centerInfo, openCenterActionSheet } from '../tab-bar.js';
import { rollcallChats, loadRollcallChats } from '../rollcall.js';
import { subjectDisplayName } from '../subject.js';
import { store, CACHE_KEYS, cachedScheduleOf } from '../cache.js';
import { dateFromIso, formatDateDot, exportEnd, periodText, dayMonth, madiNow } from '../dateutil.js';

const DONATE_URL = 'https://boosty.to/spy_me/donate';

const THEME_MODE_KEYS = { SYSTEM: 'themeSystem', LIGHT: 'themeLight', DARK: 'themeDark', CUSTOM: 'themeCustom' };

/** Пункт меню: значок в плашке, название, подпись. `tint` — плашка цвета акцента. */
function menuRow({ icon, title, subtitle, onClick, tint = false, chevron = true, accent = false }) {
    return el('button.menu-row', { type: 'button', onClick },
        el(`span.menu-row-ic${tint ? '.tint' : ''}`, null, icon),
        el('span.menu-row-text', null,
            el(`b${accent ? '.accent' : ''}`, null, title),
            subtitle ? el('span', null, subtitle) : null,
        ),
        chevron ? el('span.menu-row-chev', null, icons.msChevronRight()) : null,
    );
}

const menuGroup = (...rows) => el('div.menu-group', null, ...rows);
const menuTitle = (text) => el('h2.menu-section-title', null, text);

/**
 * «Меню»: карточка группы и пункты группами — «Учёба», «Приложение»,
 * «Уведомления», «О приложении». Зеркало SettingsScreen.kt.
 */
export async function renderSettings() {
    // Перед выгрузкой объясняем, что попадёт в календарь: без этого файл
    // открывался молча, и было непонятно, на какой срок и с какими неделями.
    const onExport = () => {
        const sg = appState.selectedGroup.get();
        if (!sg) return;
        const calendar = cachedCalendar?.calendar || null;
        const end = exportEnd(madiNow(), calendar);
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
                        openLink(api.scheduleIcsUrl(sg, calendar ? cachedCalendar.selection : null));
                    },
                }, t('icsExportConfirm')),
            ),
        ));
    };

    const [cachedCalendar, cachedCurriculum, cachedSchedule, theme] = await Promise.all([
        store.getJson(CACHE_KEYS.calendar, null).catch(() => null),
        store.getJson(CACHE_KEYS.curriculum, null).catch(() => null),
        cachedScheduleOf(appState.selectedGroup.get()),
        loadTheme(),
    ]);
    // Состояние сессии, графика и плана видно сразу под пунктом — без захода внутрь.
    const examSubtitle = examMenuSubtitle(cachedSchedule?.examState);
    // Вместо «Настроен» — что идёт сейчас: студент ничего не настраивал,
    // а «сейчас занятия, до 29 декабря» ему полезно.
    const calendarSubtitle = cachedCalendar
        ? (periodText(cachedCalendar.calendar, madiNow()) || t('academicCalendarConfigured'))
        : t('academicCalendarNotConfigured');
    const curriculumSubtitle = cachedCurriculum
        ? (cachedCurriculum.curriculum?.meta?.courseSemester || t('academicCalendarConfigured'))
        : t('curriculumNotConfigured');
    const center = centerInfo();

    // Только старостам: список бесед мог прийти и после открытия меню, а права – смениться.
    loadRollcallChats().catch(() => {});
    const rollcallBox = el('div');
    const unsubRollcall = rollcallChats.subscribe(chats => rollcallBox.replaceChildren(...(chats.length ? [
        menuTitle(t('rollcallSection')),
        menuGroup(menuRow({
            icon: icons.msGroups(), tint: true, title: t('rollcallMenu'), subtitle: t('rollcallMenuHint'),
            onClick: () => navigate(chats.length === 1 ? `#/rollcall/${chats[0].id}` : '#/rollcall'),
        })),
    ] : [])));

    const screen = scaffold({
        topBar: topBar({ title: t('settingsTitle'), onBack: isTabRoot() ? null : back }),
        children: [
            el('button.menu-group-card', { type: 'button', onClick: () => navigate('#/groups') },
                el('span.menu-group-card-text', null,
                    el('b', null, subjectDisplayName(appState.selectedSubject.get()) || '—'),
                    el('span', null, t('yourGroup')),
                ),
                el('span.menu-group-card-act', null, t('changeShort'), icons.msChevronRight()),
            ),

            menuTitle(t('menuStudy')),
            menuGroup(
                menuRow({ icon: icons.msPersonSearch(), tint: true, title: t('teacherScheduleMenu'), onClick: () => navigate('#/settings/teacher-search') }),
                menuRow({ icon: icons.msMeetingRoom(), tint: true, title: t('roomSearchMenu'), onClick: () => navigate('#/settings/room') }),
                menuRow({ icon: icons.msEventNote(), tint: true, title: t('examScheduleMenu'), subtitle: examSubtitle, onClick: () => navigate('#/settings/exams') }),
                menuRow({ icon: icons.msCompareArrows(), tint: true, title: t('compareMenu'), onClick: () => navigate('#/settings/compare') }),
                menuRow({ icon: icons.msCalendarAddOn(), tint: true, title: t('exportSchedule'), onClick: onExport }),
                menuRow({ icon: icons.msDateRange(), tint: true, title: t('academicCalendarMenu'), subtitle: calendarSubtitle, onClick: () => navigate('#/settings/calendar') }),
                menuRow({ icon: icons.msMenuBook(), tint: true, title: t('curriculumMenu'), subtitle: curriculumSubtitle, onClick: () => navigate('#/settings/curriculum') }),
                menuRow({ icon: icons.msDescription(), tint: true, title: t('materialsMenu'), onClick: () => navigate('#/materials') }),
                menuRow({ icon: icons.msQuiz(), tint: true, title: t('kbMenu'), onClick: () => navigate('#/kb') }),
            ),

            rollcallBox,

            menuTitle(t('menuApp')),
            menuGroup(
                menuRow({ icon: icons[center.icon](), title: t('centerActionTitle'), subtitle: t(center.title), onClick: openCenterActionSheet }),
                menuRow({ icon: icons.msPalette(), title: t('appearanceMenu'), subtitle: themeLabel(theme?.presets || []), onClick: () => navigate('#/settings/appearance') }),
                menuRow({ icon: icons.msNewspaper(), title: t('newsMenu'), onClick: () => navigate('#/news') }),
                menuRow({ icon: icons.msLeaderboard(), title: t('ratingsMenu'), onClick: () => navigate('#/ratings') }),
            ),

            // Уведомления присылает бот: только в Telegram и для очной группы.
            ...(notificationsAvailable() ? [menuTitle(t('notificationsSection')), notificationsSection()] : []),

            menuTitle(t('aboutSection')),
            menuGroup(
                menuRow({ icon: icons.msBugReport(), title: t('bugReportMenu'), chevron: false, onClick: () => openBugReportDialog('Settings') }),
                menuRow({
                    icon: icons.msShield(), title: t('privacyPolicy'), chevron: false,
                    onClick: () => {
                        analyticsEvent('privacy_policy_opened', 'Settings');
                        navigate('#/settings/privacy');
                    },
                }),
                switchRow(t('shareAnalyticsTitle'), t('shareAnalyticsDescription'), isShareAnalyticsEnabled(),
                    (on) => setShareAnalytics(on)),
                menuRow({
                    icon: icons.msFavorite(), title: t('supportAuthor'), chevron: false, accent: true,
                    onClick: () => {
                        analyticsEvent('support_author_clicked', 'Settings');
                        openLink(DONATE_URL);
                    },
                }),
            ),
            // Номер сборки студенту ничего не говорит; он уходит в форму обращения.
            el('div.settings-version', null, `MadiEasy ${appVersionName()}`),
        ],
    });
    screen.dispose = unsubRollcall;
    return screen;
}

/** Строка с тумблером: подпись слева, переключатель справа. */
export function switchRow(title, subtitle, checked, onChange) {
    const toggle = el('input', { type: 'checkbox', class: 'analytics-toggle', onChange: (e) => onChange(e.target.checked) });
    toggle.checked = checked;
    return el('label.menu-switch-row', null,
        el('span.menu-row-text', null, el('b', null, title), subtitle ? el('span', null, subtitle) : null),
        toggle,
    );
}

/** Подпись под «Оформлением»: режим или имя готовой темы (она хранится как «Своя»). */
function themeLabel(presets) {
    const { themeMode } = appState.settings.get();
    if (themeMode !== 'CUSTOM') return t(THEME_MODE_KEYS[themeMode] || 'themeDark');
    const colors = appState.customColors.get();
    const preset = colors && presets.find(p => Object.keys(p.colors).every(k => p.colors[k] === colors[k]));
    return (preset && currentStrings()?.themePresetNames?.[preset.family]) || t('themeCustom');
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
    const now = madiNow();
    now.setHours(0, 0, 0, 0);
    const next = (examState.exams || []).find(ex => new Date(ex.dateTime) >= now);
    if (!next) return null;
    const d = new Date(next.dateTime);
    return t('examsNextShort').replace('{date}', dayMonth(d));
}
