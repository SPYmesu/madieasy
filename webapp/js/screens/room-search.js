import { el, topBar, scaffold, spinner, emptyState, textField } from '../components.js';
import { api, ApiError } from '../api.js';
import { t, currentStrings } from '../i18n.js';
import { back } from '../router.js';
import { appState } from '../main.js';

export async function renderRoomSearch() {
    const selectedGroup = appState.selectedGroup.get();
    const state = {
        query: '',
        rooms: {},     // room -> slots[]
        loading: !!selectedGroup,
        error: null,
    };

    const body = el('div');
    const listEl = el('div');

    async function load() {
        if (!selectedGroup) { render(); return; }
        try {
            const schedule = await api.schedule(selectedGroup.id);
            const map = {};
            for (const day of schedule.days || []) {
                for (const lesson of day.lessons || []) {
                    if (!lesson.room) continue;
                    for (const room of lesson.room.split(/[,;]/).map(r => r.trim()).filter(Boolean)) {
                        if (!map[room]) map[room] = [];
                        map[room].push({
                            dayOfWeek: day.dayOfWeek,
                            time: lesson.time,
                            subject: lesson.subject,
                            teacher: lesson.teacher,
                        });
                    }
                }
            }
            state.rooms = map;
        } catch (e) {
            state.error = e instanceof ApiError && e.code === 'madi_unavailable'
                ? t('networkErrorMessage')
                : (e.message || t('loadingError'));
        } finally {
            state.loading = false;
            render();
        }
    }

    function render() {
        body.innerHTML = '';
        if (state.loading) {
            body.appendChild(el('div.center-pad', null, spinner()));
            return;
        }
        if (state.error || !selectedGroup) {
            body.appendChild(emptyState({
                title: state.error ? t('loadingError') : t('changeGroup'),
                subtitle: state.error || '',
            }));
            return;
        }
        body.appendChild(textField({
            placeholder: t('roomSearchHint'),
            onInput: v => { state.query = v; renderList(); },
        }));
        body.appendChild(listEl);
        renderList();
    }

    function renderList() {
        listEl.innerHTML = '';
        const q = state.query.trim().toLowerCase();
        const keys = Object.keys(state.rooms);
        const filtered = (q ? keys.filter(k => k.toLowerCase().includes(q)) : keys).sort();
        if (filtered.length === 0) {
            listEl.appendChild(emptyState({ subtitle: t('noLessons') }));
            return;
        }
        for (const room of filtered) {
            const slots = state.rooms[room];
            const block = el('div.card.room-card', null,
                el('div.room-card-title', null, room),
            );
            for (const slot of slots) {
                block.appendChild(el('div.room-slot', null,
                    el('span.room-day', null, slot.dayOfWeek.slice(0, 3)),
                    el('span.room-time', null, slot.time),
                    el('span.room-subject', null, slot.subject),
                ));
            }
            listEl.appendChild(block);
        }
    }

    load();

    return scaffold({
        topBar: topBar({ title: t('roomSearchTitle'), onBack: back }),
        children: [body],
    });
}
