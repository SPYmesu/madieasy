import { el, topBar, scaffold, spinner, emptyState, button, iconButton } from '../components.js';
import { api, errorText } from '../api.js';
import { t } from '../i18n.js';
import { isTabRoot } from '../tab-bar.js';
import { back } from '../router.js';
import { appState } from '../main.js';
import { attachPullRefresh } from '../pull-refresh.js';
import { dateFromIso, formatDateDot, examSession, isoDate, madiNow } from '../dateutil.js';
import { icons } from '../icons.js';
import { DEFAULT_NAV_FROM } from '../nav-helpers.js';
import { store, CACHE_KEYS, cachedScheduleOf } from '../cache.js';
import { keepsKnownExams } from '../schedule-fresh-or-cached.js';
import { examCard, sessionSummary, rangeText, untilText, retakesBlock } from '../exam-card.js';

export async function renderExamSchedule() {
    let selectedGroup = appState.selectedGroup.get();
    const body = el('div');
    let loading = true;
    let error = null;
    let state = null;
    let retakes = [];
    let loadedRetakes = null;   // последний удачный ответ: сбой обновления его не прячет
    let loadSeq = 0;   // ответ прежнего обновления не затирает свежий
    // Сроки сессии по графику учебного процесса — пока МАДИ не выложил
    // экзамены, их видно хотя бы так.
    const cachedCalendar = await store.getJson(CACHE_KEYS.calendar, null).catch(() => null);
    const session = examSession(cachedCalendar?.calendar, madiNow());
    const calendarSummary = () => session
        ? sessionSummary(t('sessionByCalendar', { range: rangeText(session.start, session.end) }), t('fromAcademicCalendar'))
        : null;

    async function load() {
        if (!selectedGroup) {
            render();
            return;
        }
        const seq = ++loadSeq;
        loading = true;
        error = null;
        render();
        // Сессию показываем из кэша, а сеть догоняет — как в мобилке, где
        // экран подписан на кэш и без него экзамены офлайн не открыть.
        if (!state) {
            const cached = await cachedScheduleOf(selectedGroup);
            if (seq !== loadSeq) return;
            if (cached?.examState) {
                state = cached.examState;
                loading = false;
                render();
            }
        }
        // Пересдачи с нашего сервера, не с МАДИ. Не ответил (503): «недоступны», а не «пересдач нет».
        api.retakes({ group: selectedGroup.linkName || selectedGroup.name }).then(list => list || [], () => null).then(list => {
            if (seq !== loadSeq) return;
            retakes = loadedRetakes = list ?? loadedRetakes;
            if (!loading) render();
        });
        try {
            const exams = await api.exams(selectedGroup);
            if (seq === loadSeq && !keepsKnownExams(state, exams, isoDate(madiNow()))) state = exams;
        } catch (e) {
            // Ошибку показываем, только когда показать больше нечего.
            if (seq === loadSeq && !state) error = errorText(e, 'examsMadiUnavailable');
        }
        if (seq !== loadSeq) return;
        loading = false;
        render();
    }

    // Дата, с которой появится расписание, — в том же формате, что в
    // мобильном экране: dd.MM.yyyy. И разбираем «YYYY-MM-DD» локально:
    // new Date(iso) для строки без времени даёт UTC-полночь.
    function formatDate(iso) {
        return formatDateDot(dateFromIso(iso));
    }

    function render() {
        renderState();
        const block = loading ? null : retakesBlock(retakes);
        if (block) body.appendChild(block);
    }

    function renderState() {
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
            const summary = calendarSummary();
            if (summary) body.appendChild(el('div.exam-list', null, summary));
            return;
        }

        const exams = state.exams || [];
        if (exams.length === 0) {
            // «Сессия ещё не опубликована» и «в сессии ничего нет» —
            // разные вещи, и мобилка их различает.
            if (stateType.endsWith('Ready')) {
                body.appendChild(emptyState({ subtitle: t('noExamsToday') }));
            } else {
                body.appendChild(emptyState({ title: t('dayStatusExamSession'), subtitle: t('dayStatusExamSessionStub') }));
                const summary = calendarSummary();
                if (summary) body.appendChild(el('div.exam-list', null, summary));
            }
            return;
        }

        // Сроки сессии — по графику, а без него — от первого экзамена до последнего.
        const first = isoDate(new Date(exams[0].dateTime));
        const lastDay = isoDate(new Date(exams[exams.length - 1].dateTime));
        const next = exams.find(e => untilText(new Date(e.dateTime)));
        const list = el('div.exam-list', null,
            sessionSummary(
                t('sessionDates', { range: rangeText(session?.start || first, session?.end || lastDay) }),
                next ? t('examsCountFirst', { count: exams.length, when: untilText(new Date(next.dateTime)) }) : null,
            ),
            ...exams.map(exam => examCard(exam, { from: DEFAULT_NAV_FROM })),
        );
        body.appendChild(list);
    }

    // Кнопка «Обновить» рядом с заголовком — как в мобильном экране;
    // раньше в webapp расписание сессии обновлялось только потягиванием.
    const refreshBtn = iconButton({ label: t('refresh'), glyph: icons.refresh(), onClick: load });

    const groupNameEl = el('span', null, selectedGroup?.name);
    const screen = scaffold({
        topBar: topBar({
            title: t('examScheduleTitle'),
            subtitle: selectedGroup && groupNameEl,
            onBack: isTabRoot() ? null : back,
            actions: [refreshBtn],
        }),
        children: [body],
    });

    queueMicrotask(() => {
        const scrollEl = screen.querySelector('.screen-body');
        if (scrollEl && selectedGroup) attachPullRefresh(scrollEl, load);
    });

    // Справочник назвал группу из ссылки – экзамены и пересдачи нужны уже под этим именем.
    screen.dispose = appState.selectedGroup.subscribe(group => {
        if (!group || !selectedGroup || group.name === selectedGroup.name) return;
        selectedGroup = group;
        groupNameEl.textContent = group.name;
        state = null;
        retakes = [];
        loadedRetakes = null;
        load();
    });

    load();
    return screen;
}
