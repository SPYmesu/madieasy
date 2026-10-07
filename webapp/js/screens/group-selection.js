import { el, topBar, scaffold, spinner, emptyState, button, textField } from '../components.js';
import { api, ApiError } from '../api.js';
import { t } from '../i18n.js';
import { appState } from '../main.js';
import { navigate, back } from '../router.js';
import { event as analyticsEvent } from '../analytics.js';
import {
    mergeGroupChoices, mergeTeachers,
    loadZaochGroupKeys, loadZaochTeacherKeys,
    searchMatches,
} from '../subject.js';

// Экран выбора субъекта расписания — зеркало mobile GroupSelectionScreen.
// Роль СТУДЕНТ: единый список групп (очные + заочные). Роль ПРЕПОДАВАТЕЛЬ:
// единый список преподавателей (очные из API + заочные из скрапера,
// сматченные по ФИО с полным именем).
export async function renderGroupSelection() {
    // Кнопку «назад» показываем только при смене субъекта (из настроек/
    // расписания) — на онбординге возвращаться некуда.
    const showBack = appState.selectedSubject.get() != null;

    const state = {
        role: 'student', // 'student' | 'teacher'
        query: '',
        groups: [],       // GroupChoice[] { name, fullTimeId, isExtramural }
        teachers: [],     // { displayName, fullTimeId, fullTimeName, extramuralKey }
        teachersLoaded: false,
        loading: true,
        error: null,
    };

    const listEl = el('div.group-list');
    const errorBox = el('div');
    const loader = el('div.center-pad', null, spinner());

    const isTeacher = () => state.role === 'teacher';

    function rerenderList() {
        const q = state.query.trim().toLowerCase();
        listEl.replaceChildren();
        if (isTeacher()) {
            const items = q
                ? state.teachers.filter(x => searchMatches(x.displayName, q))
                : state.teachers;
            if (items.length === 0 && !state.loading) {
                listEl.appendChild(emptyState({ subtitle: t('nothingFound') }));
                return;
            }
            for (const teacher of items) listEl.appendChild(teacherCard(teacher));
        } else {
            const items = q
                ? state.groups.filter(g => searchMatches(g.name, q))
                : state.groups;
            if (items.length === 0 && !state.loading) {
                listEl.appendChild(emptyState({ subtitle: t('nothingFound') }));
                return;
            }
            for (const g of items) listEl.appendChild(groupCard(g));
        }
    }

    function groupCard(g) {
        return el('div.card.clickable.group-card', {
            onClick: () => {
                try { analyticsEvent('group_selected', 'GroupSelection', { groupName: g.name, extramural: g.isExtramural }); } catch {}
                appState.selectedSubject.set(g.isExtramural
                    ? { kind: 'extramural', name: g.name }
                    : { kind: 'group', id: g.fullTimeId, name: g.name });
                navigate('#/schedule', { replace: true });
            },
        },
            el('div.group-card-col', null,
                el('span.group-name', null, g.name),
                g.isExtramural ? el('span.group-sub', null, t('educationExtramural')) : null,
            ),
        );
    }

    function teacherCard(teacher) {
        return el('div.card.clickable.group-card', {
            onClick: () => {
                try { analyticsEvent('teacher_selected', 'GroupSelection', { teacher: teacher.displayName }); } catch {}
                appState.selectedSubject.set({
                    kind: 'teacher',
                    displayName: teacher.displayName,
                    fullTimeId: teacher.fullTimeId,
                    fullTimeName: teacher.fullTimeName,
                    extramuralKey: teacher.extramuralKey,
                });
                navigate('#/schedule', { replace: true });
            },
        }, el('span.group-name', null, teacher.displayName));
    }

    function rerenderShell() {
        errorBox.replaceChildren();
        if (state.loading) {
            loader.style.display = '';
            listEl.style.display = 'none';
        } else if (state.error) {
            loader.style.display = 'none';
            listEl.style.display = 'none';
            errorBox.appendChild(emptyState({
                title: t('loadingError'),
                subtitle: state.error,
                action: button({ label: t('retry'), onClick: load }),
            }));
        } else {
            loader.style.display = 'none';
            listEl.style.display = '';
            rerenderList();
        }
    }

    async function loadGroups() {
        state.loading = true;
        state.error = null;
        rerenderShell();
        try {
            const [fullTime, extramural] = await Promise.all([
                api.groups(),
                loadZaochGroupKeys(api),
            ]);
            state.groups = mergeGroupChoices(fullTime, extramural);
        } catch (e) {
            state.error = e instanceof ApiError && e.code === 'madi_unavailable'
                ? t('networkErrorMessage')
                : (e.message || t('loadingError'));
        } finally {
            state.loading = false;
            rerenderShell();
        }
    }

    async function loadTeachers() {
        state.loading = true;
        state.error = null;
        rerenderShell();
        try {
            const [fullTime, extramural] = await Promise.all([
                api.teachers(),
                // Заочная статика может быть не выложена — терять из-за
                // этого весь очный список не за что.
                loadZaochTeacherKeys(api).catch(() => []),
            ]);
            state.teachers = mergeTeachers(fullTime, extramural);
            state.teachersLoaded = true;
        } catch (e) {
            state.error = e instanceof ApiError && e.code === 'madi_unavailable'
                ? t('networkErrorMessage')
                : (e.message || t('loadingError'));
        } finally {
            state.loading = false;
            rerenderShell();
        }
    }

    const load = () => (isTeacher() ? loadTeachers() : loadGroups());

    const search = textField({
        placeholder: t('searchGroupHint'),
        onInput: (v) => {
            state.query = v;
            if (!state.loading && !state.error) rerenderList();
        },
    });

    // Сегмент роли: студент выбирает группу, преподаватель — себя.
    const roleTabs = el('div.zaoch-tabs');
    function renderRoleTabs() {
        roleTabs.replaceChildren(
            el(`div.zaoch-tab${!isTeacher() ? '.active' : ''}`, {
                onClick: () => switchRole('student'),
            }, t('roleStudent')),
            el(`div.zaoch-tab${isTeacher() ? '.active' : ''}`, {
                onClick: () => switchRole('teacher'),
            }, t('roleTeacher')),
        );
    }

    function switchRole(role) {
        if (role === state.role) return;
        state.role = role;
        state.query = '';
        search.value = '';
        search.placeholder = isTeacher() ? t('searchTeacherHint') : t('searchGroupHint');
        const title = screen.querySelector('.topbar-title');
        if (title) title.textContent = selectionTitle();
        renderRoleTabs();
        // Преподавателей грузим лениво при первом переключении.
        if (isTeacher() && !state.teachersLoaded) load();
        else rerenderShell();
    }

    // Преподаватель выбирает себя, а не группу — заголовок под роль.
    const selectionTitle = () => isTeacher() ? t('teacherSelectionTitle') : t('groupSelectionTitle');

    renderRoleTabs();
    load();

    const screen = scaffold({
        topBar: topBar({ title: selectionTitle(), onBack: showBack ? back : undefined }),
        children: [roleTabs, search, loader, errorBox, listEl],
    });
    return screen;
}
