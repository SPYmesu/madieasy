import { el, topBar, scaffold, spinner, emptyState, button } from '../components.js';
import { api, ApiError } from '../api.js';
import { t, currentStrings } from '../i18n.js';
import { back, navigate } from '../router.js';
import { appState } from '../main.js';
import { attachPullRefresh } from '../pull-refresh.js';
import { dateFromIso, formatDateDot } from '../dateutil.js';
import { icons } from '../icons.js';
import { firstRoomToken, DEFAULT_NAV_FROM } from '../nav-helpers.js';
import { store } from '../cache.js';

// Кэш расписания, который пишет экран расписания: сессия лежит там же,
// в поле examState.
const SCHEDULE_CACHE_KEY = 'app.cachedSchedule';

export async function renderExamSchedule() {
    const selectedGroup = appState.selectedGroup.get();
    const body = el('div');
    let loading = true;
    let error = null;
    let state = null;

    async function load() {
        if (!selectedGroup) {
            render();
            return;
        }
        loading = true;
        error = null;
        render();
        // Сессию показываем из кэша, а сеть догоняет — как в мобилке, где
        // экран подписан на кэш и без него экзамены офлайн не открыть.
        if (!state) {
            const cached = await store.getJson(SCHEDULE_CACHE_KEY, null).catch(() => null);
            if (cached && cached.groupId === selectedGroup.id && cached.examState) {
                state = cached.examState;
                loading = false;
                render();
            }
        }
        try {
            state = await api.exams(selectedGroup.id);
        } catch (e) {
            // Ошибку показываем, только когда показать больше нечего.
            if (!state) {
                error = e instanceof ApiError && e.code === 'madi_unavailable'
                    ? t('networkErrorMessage')
                    : (e.message || t('loadingError'));
            }
        } finally {
            loading = false;
            render();
        }
    }

    // Дата, с которой появится расписание, — в том же формате, что в
    // мобильном экране: dd.MM.yyyy. И разбираем «YYYY-MM-DD» локально:
    // new Date(iso) для строки без времени даёт UTC-полночь.
    function formatDate(iso) {
        return formatDateDot(dateFromIso(iso));
    }
    // В январскую сессию год существенен, поэтому он в строке есть.
    function formatDateTime(iso) {
        const s = currentStrings();
        const d = new Date(iso);
        const hh = String(d.getHours()).padStart(2, '0');
        const mm = String(d.getMinutes()).padStart(2, '0');
        return `${d.getDate()} ${s.monthsGenitive[d.getMonth()]} ${d.getFullYear()}, ${hh}:${mm}`;
    }

    function render() {
        refreshBtn.disabled = loading;
        body.replaceChildren();
        if (!selectedGroup) {
            body.appendChild(emptyState({ subtitle: t('changeGroup') }));
            return;
        }
        if (loading) {
            body.appendChild(el('div.center-pad', null, spinner()));
            return;
        }
        if (error) {
            body.appendChild(emptyState({
                title: t('loadingError'),
                subtitle: error,
                action: button({ label: t('retry'), onClick: load }),
            }));
            return;
        }
        if (!state) return;

        // ExamScheduleState приходит из kotlinx.serialization как один из:
        //   { type: 'Ready', exams: [...] }
        //   { type: 'NotYet', availableFrom: 'YYYY-MM-DD' }
        //   { type: 'NoData' }
        const stateType = state.type || '';
        if (stateType.endsWith('NotYet') || state.availableFrom) {
            body.appendChild(emptyState({
                title: t('dayStatusExamSession'),
                subtitle: t('examsAvailableFrom').replace('{date}', formatDate(state.availableFrom)),
            }));
            return;
        }

        const exams = state.exams || [];
        if (exams.length === 0) {
            // «Сессия ещё не опубликована» и «в сессии ничего нет» —
            // разные вещи, и мобилка их различает.
            body.appendChild(emptyState({
                subtitle: stateType.endsWith('Ready') ? t('noExamsToday') : t('dayStatusExamSessionStub'),
            }));
            return;
        }

        const list = el('div.lesson-list');
        for (const exam of exams) {
            // Стрелку «как пройти» показываем только когда навигация доступна
            // (рантайм-гейт) — так же, как на карточке пары и в мобилке.
            const navTo = (appState.navAvailable.get() && exam.room)
                ? firstRoomToken(exam.room)
                : null;
            list.appendChild(
                el('div.lesson-card',
                    null,
                    el('div.lesson-time-row',
                        null,
                        el('span.lesson-time.exam-time', null, formatDateTime(exam.dateTime)),
                        exam.room ? el('span.lesson-room' + (navTo ? '.lesson-room-nav' : ''),
                            navTo ? {
                                role: 'button',
                                'aria-label': t('navHowToGet'),
                                title: t('navHowToGet'),
                                onClick: () => navigate(
                                    `#/nav?from=${encodeURIComponent(DEFAULT_NAV_FROM)}&to=${encodeURIComponent(navTo)}`),
                            } : null,
                            exam.room + (navTo ? '  →' : '')) : null,
                    ),
                    el('div.lesson-subject', null, exam.subject),
                    exam.teacher ? el('div.lesson-teacher', null, exam.teacher) : null,
                ),
            );
        }
        body.appendChild(list);
    }

    // Кнопка «Обновить» рядом с заголовком — как в мобильном экране;
    // раньше в webapp расписание сессии обновлялось только потягиванием.
    const refreshBtn = el('button.icon-btn', {
        onClick: load,
        'aria-label': t('refresh'),
    }, icons.refresh());

    const screen = scaffold({
        topBar: topBar({
            title: t('examScheduleTitle'),
            subtitle: selectedGroup?.name,
            onBack: back,
            actions: [refreshBtn],
        }),
        children: [body],
    });

    queueMicrotask(() => {
        const scrollEl = screen.querySelector('.screen-body');
        if (scrollEl && selectedGroup) attachPullRefresh(scrollEl, load);
    });

    load();
    return screen;
}
