import { el, topBar, scaffold, spinner, emptyState, button, textField } from '../components.js';
import { api, ApiError } from '../api.js';
import { t } from '../i18n.js';
import { appState } from '../main.js';
import { navigate, back } from '../router.js';
import { event as analyticsEvent } from '../analytics.js';

export async function renderGroupSelection() {
    // Кнопку «назад» показываем, только когда экран открыт для СМЕНЫ
    // группы (из настроек или расписания) — тогда группа уже выбрана и
    // есть куда вернуться. На онбординге (корневой экран, группа ещё не
    // выбрана) возвращаться некуда, кнопки нет. В мобилке роль «назад»
    // играет системная кнопка/свайп; в вебе и VK её нужно рисовать в
    // topBar самим.
    const showBack = appState.selectedGroup.get() != null;

    const state = {
        query: '',
        all: [],
        loading: true,
        error: null,
    };

    const listEl = el('div.group-list');
    const errorBox = el('div');
    const loader = el('div.center-pad', null, spinner());

    function rerenderList() {
        const q = state.query.trim().toLowerCase();
        const filtered = q ? state.all.filter(g => g.name.toLowerCase().includes(q)) : state.all;
        listEl.replaceChildren();
        if (filtered.length === 0 && !state.loading) {
            listEl.appendChild(emptyState({ subtitle: t('noLessons') }));
            return;
        }
        for (const g of filtered) {
            listEl.appendChild(
                el('div.card.clickable.group-card', {
                    onClick: async () => {
                        try { analyticsEvent('group_selected', 'GroupSelection', { groupId: g.id, groupName: g.name }); } catch {}
                        appState.selectedGroup.set({ id: g.id, name: g.name });
                        navigate('#/schedule');
                    },
                }, el('span.group-name', null, g.name)),
            );
        }
    }

    function rerenderShell() {
        errorBox.replaceChildren();
        if (state.loading) {
            loader.style.display = '';
            listEl.style.display = 'none';
        } else if (state.error) {
            loader.style.display = 'none';
            listEl.style.display = 'none';
            errorBox.appendChild(
                emptyState({
                    title: t('loadingError'),
                    subtitle: state.error,
                    action: button({ label: t('retry'), onClick: load }),
                }),
            );
        } else {
            loader.style.display = 'none';
            listEl.style.display = '';
            rerenderList();
        }
    }

    async function load() {
        state.loading = true;
        state.error = null;
        rerenderShell();
        try {
            state.all = await api.groups();
        } catch (e) {
            state.error = e instanceof ApiError && e.code === 'madi_unavailable'
                ? t('networkErrorMessage')
                : (e.message || t('loadingError'));
        } finally {
            state.loading = false;
            rerenderShell();
        }
    }

    const search = textField({
        placeholder: t('searchGroupHint'),
        onInput: (v) => {
            state.query = v;
            if (!state.loading && !state.error) rerenderList();
        },
    });

    load();

    return scaffold({
        topBar: topBar({ title: t('groupSelectionTitle'), onBack: showBack ? back : undefined }),
        children: [search, loader, errorBox, listEl],
    });
}
