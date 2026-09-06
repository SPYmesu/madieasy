import { el, topBar, scaffold, spinner, emptyState, button, textField } from '../components.js';
import { api, ApiError } from '../api.js';
import { t, currentStrings } from '../i18n.js';
import { back } from '../router.js';
import { appState } from '../main.js';
import { findDaySchedule } from '../dateutil.js';
import { icons } from '../icons.js';

const DAY_INDEXES = [0, 1, 2, 3, 4, 5]; // Mon..Sat

export async function renderCompare() {
    const myGroup = appState.selectedGroup.get();
    const state = {
        groups: [],
        loading: true,
        error: null,
        query: '',
        other: null,           // chosen group object
        mySchedule: null,
        otherSchedule: null,
    };
    const body = el('div');

    async function loadInitial() {
        state.loading = true; render();
        try {
            const [groups, mine] = await Promise.all([
                api.groups(),
                myGroup ? api.schedule(myGroup.id) : Promise.resolve(null),
            ]);
            state.groups = groups;
            state.mySchedule = mine;
        } catch (e) {
            state.error = e instanceof ApiError && e.code === 'madi_unavailable'
                ? t('networkErrorMessage')
                : (e.message || t('loadingError'));
        } finally {
            state.loading = false;
            render();
        }
    }

    async function chooseGroup(g) {
        state.other = g;
        state.query = '';
        state.loading = true;
        render();
        try {
            state.otherSchedule = await api.schedule(g.id);
        } catch (e) {
            state.error = e.message;
        } finally {
            state.loading = false;
            render();
        }
    }

    function clearOther() {
        state.other = null;
        state.otherSchedule = null;
        state.query = '';
        render();
    }

    // Кнопку сброса второй группы объявляем до первого render(): topBar
    // собирает свои actions один раз, при создании экрана, когда вторая
    // группа ещё не выбрана. Раньше из-за этого она не появлялась никогда,
    // и снять выбранную группу было нечем.
    const closeBtn = el('button.icon-btn', {
        onClick: clearOther,
        'aria-label': 'close',
    }, icons.close());
    closeBtn.hidden = true;

    function render() {
        closeBtn.hidden = !state.other;
        body.replaceChildren();
        if (state.loading) {
            body.appendChild(el('div.center-pad', null, spinner()));
            return;
        }
        if (state.error) {
            body.appendChild(emptyState({
                title: t('loadingError'),
                subtitle: state.error,
                action: button({ label: t('retry'), onClick: loadInitial }),
            }));
            return;
        }

        if (!state.other) {
            const search = textField({
                placeholder: t('compareSearchHint'),
                onInput: v => { state.query = v; renderList(); },
            });
            const list = el('div.group-list');
            body.appendChild(search);
            body.appendChild(list);
            const renderList = () => {
                list.replaceChildren();
                const q = state.query.trim().toLowerCase();
                const items = (q ? state.groups.filter(g => g.name.toLowerCase().includes(q)) : state.groups)
                    .filter(g => !myGroup || g.id !== myGroup.id);
                for (const g of items) {
                    list.appendChild(el('div.card.clickable.group-card', { onClick: () => chooseGroup(g) },
                        el('span.group-name', null, g.name)));
                }
            };
            renderList();
            return;
        }

        // Вид сравнения
        const s = currentStrings();
        body.appendChild(el('div.compare-header', null,
            `${myGroup?.name || '—'} ↔ ${state.other.name}`));

        for (const idx of DAY_INDEXES) {
            const myDay = findDaySchedule(state.mySchedule, idx);
            const otherDay = findDaySchedule(state.otherSchedule, idx);
            const myLessons = myDay?.lessons || [];
            const otherLessons = otherDay?.lessons || [];
            const timeSlots = Array.from(new Set([
                ...myLessons.map(l => l.time),
                ...otherLessons.map(l => l.time),
            ])).sort();
            if (timeSlots.length === 0) continue;

            const dayBlock = el('div.compare-day');
            dayBlock.appendChild(el('div.section-title.primary', null, s.daysFull[idx]));
            for (const time of timeSlots) {
                const my = myLessons.find(l => l.time === time);
                const ot = otherLessons.find(l => l.time === time);
                dayBlock.appendChild(el('div.compare-row',
                    null,
                    el('div.compare-time', null, time),
                    el('div.compare-cell', null, my
                        ? el('div', null,
                            el('div.compare-subject', null, my.subject),
                            my.room ? el('div.lesson-teacher', null, my.room) : null,
                        )
                        : el('div.compare-empty', null, '—')),
                    el('div.compare-cell', null, ot
                        ? el('div', null,
                            el('div.compare-subject', null, ot.subject),
                            ot.room ? el('div.lesson-teacher', null, ot.room) : null,
                        )
                        : el('div.compare-empty', null, '—')),
                ));
            }
            body.appendChild(dayBlock);
        }
    }

    loadInitial();

    return scaffold({
        topBar: topBar({
            title: t('compareTitle'),
            onBack: back,
            actions: [closeBtn],
        }),
        children: [body],
    });
}
