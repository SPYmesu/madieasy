import { el, topBar, scaffold, spinner, emptyState, button } from '../components.js';
import { api, ApiError } from '../api.js';
import { t } from '../i18n.js';
import { back } from '../router.js';

const TABS = [
    { id: 17, labelKey: 'zaochSchedule' },
    { id: 18, labelKey: 'zaochExams' },
    { id: 15, labelKey: 'zaochTeachersSchedule' },
    { id: 16, labelKey: 'zaochTeachersExams' },
];

export async function renderZaoch() {
    const state = {
        selectedTab: 17,
        urls: {}, // taskId -> url | null
        loading: false,
        error: null,
    };

    const body = el('div');
    const tabsEl = el('div.zaoch-tabs');

    function renderTabs() {
        tabsEl.replaceChildren();
        for (const tab of TABS) {
            tabsEl.appendChild(el(
                `button.zaoch-tab${state.selectedTab === tab.id ? '.active' : ''}`,
                {
                    onClick: () => {
                        state.selectedTab = tab.id;
                        renderTabs();
                        ensureLoaded();
                        renderBody();
                    },
                },
                t(tab.labelKey),
            ));
        }
    }

    async function ensureLoaded() {
        if (state.urls[state.selectedTab] !== undefined) return;
        state.loading = true;
        state.error = null;
        renderBody();
        try {
            const resp = await api.zaoch(state.selectedTab);
            state.urls[state.selectedTab] = resp?.url || null;
        } catch (e) {
            if (e instanceof ApiError && e.status === 404) {
                state.urls[state.selectedTab] = null;
            } else {
                state.error = e instanceof ApiError && e.code === 'madi_unavailable'
                    ? t('networkErrorMessage')
                    : (e.message || t('loadingError'));
            }
        } finally {
            state.loading = false;
            renderBody();
        }
    }

    function renderBody() {
        body.replaceChildren();
        if (state.loading) {
            body.appendChild(el('div.center-pad', null, spinner()));
            return;
        }
        if (state.error) {
            body.appendChild(emptyState({
                title: t('loadingError'),
                subtitle: state.error,
                action: button({ label: t('retry'), onClick: ensureLoaded }),
            }));
            return;
        }
        const url = state.urls[state.selectedTab];
        if (!url) {
            body.appendChild(emptyState({ subtitle: t('zaochNoData') }));
            return;
        }
        body.appendChild(el('div.zaoch-pane', null,
            el('div.zaoch-message', null, t('zaochGoogleSheets')),
            button({
                label: t('zaochOpenButton'),
                onClick: () => {
                    if (window.Telegram?.WebApp?.openLink) window.Telegram.WebApp.openLink(url);
                    else window.open(url, '_blank');
                },
            }),
        ));
    }

    renderTabs();
    ensureLoaded();

    return scaffold({
        topBar: topBar({ title: t('zaochTitle'), onBack: back }),
        children: [tabsEl, body],
    });
}
