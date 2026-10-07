import { el, topBar, scaffold, spinner, emptyState, button } from '../components.js';
import { api, ApiError } from '../api.js';
import { t, currentStrings } from '../i18n.js';
import { back, navigate } from '../router.js';
import { store } from '../cache.js';
import { icons } from '../icons.js';

const CURRICULUM_CACHE_KEY = 'app.cachedCurriculum';

const EDUCATION_LEVELS = [
    { id: 2, key: 'educationLevelBachelor' },
    { id: 5, key: 'educationLevelSpecialist' },
    { id: 8, key: 'educationLevelMaster' },
    { id: 3, key: 'educationLevelSecondary' },
];
const STUDY_FORMS = [
    { id: 1, key: 'studyFormDay' },
    { id: 2, key: 'studyFormEvening' },
];

/** Недоступность МАДИ показываем подсказкой про VPN, а не сырым текстом ошибки. */
const madiError = (e) => (e instanceof ApiError && e.code === 'madi_unavailable')
    ? t('networkErrorMessage')
    : (e?.message || t('loadingError'));

export async function renderCurriculum() {
    const body = el('div');
    let cached = await store.getJson(CURRICULUM_CACHE_KEY, null);
    let refreshing = false;

    function render() {
        body.replaceChildren();
        if (!cached || !cached.curriculum) {
            body.appendChild(emptyState({
                subtitle: t('curriculumNotConfigured'),
                action: button({
                    label: t('calendarSetupConfigure'),
                    onClick: () => navigate('#/settings/curriculum/setup'),
                }),
            }));
            return;
        }
        const s = currentStrings();
        const c = cached.curriculum;

        // Сводка
        const metaRows = el('div.meta-rows');
        const add = (k, v) => v && metaRows.appendChild(el('div.meta-row', null,
            el('span.meta-label', null, k), el('span.meta-value', null, v)));
        add(s.educationLevel, c.meta?.level);
        add(s.academicYear, c.meta?.year);
        add(s.studyForm, c.meta?.form);
        if (c.meta?.weeksInSemester) add(s.weeksInSemester, String(c.meta.weeksInSemester));
        body.appendChild(el('div.card', null,
            el('div.section-subtitle.primary', null, c.meta?.courseSemester || s.curriculumTitle),
            metaRows,
        ));

        // Дисциплины
        for (const d of c.disciplines || []) {
            const chips = el('div.discipline-chips');
            if (d.hasExam) chips.appendChild(el('span.lesson-chip lesson-chip-muted', { style: { background: 'color-mix(in srgb, var(--md-error) 15%, transparent)', color: 'var(--md-error)' } }, s.controlExam));
            if (d.hasZachet) chips.appendChild(el('span.lesson-chip lesson-chip-secondary', null, s.controlZachet));
            if (d.hasCourseWork) chips.appendChild(el('span.lesson-chip lesson-chip-tertiary', null, s.controlCourseWork));
            if (d.hasCourseProject) chips.appendChild(el('span.lesson-chip lesson-chip-tertiary', null, s.controlCourseProject));

            const hoursLine = [];
            // «Часов в неделю: Лекции 1, Практика 2» — без второго двоеточия.
            if (d.lectureHours) hoursLine.push(`${s.hoursLectures} ${d.lectureHours}`);
            if (d.practiceHours) hoursLine.push(`${s.hoursPractice} ${d.practiceHours}`);
            if (d.labHours) hoursLine.push(`${s.hoursLab} ${d.labHours}`);

            const extras = [];
            if (d.rgrCount) extras.push(`${s.workRgr}: ${d.rgrCount}`);
            if (d.referatCount) extras.push(`${s.workReferat}: ${d.referatCount}`);
            if (d.practiceWeeks) extras.push(`${s.practiceWeeks}: ${d.practiceWeeks}`);

            body.appendChild(el('div.card.discipline-card',
                null,
                el('div.discipline-name', null, d.name),
                chips,
                hoursLine.length
                    ? el('div.discipline-meta', null, `${s.hoursPerWeek}: ${hoursLine.join(', ')}`)
                    : null,
                extras.length ? el('div.discipline-meta', null, extras.join(', ')) : null,
            ));
        }
    }

    render();

    // Перезагрузка плана по сохранённой выборке — как кнопка «Обновить»
    // в мобильном экране.
    async function refresh() {
        if (!cached?.selection || refreshing) return;
        refreshing = true;
        refreshBtn.disabled = true;
        try {
            const curriculum = await api.curriculum(cached.selection);
            cached = { ...cached, curriculum, cachedAt: Date.now() };
            await store.setJson(CURRICULUM_CACHE_KEY, cached);
        } catch { /* не вышло — оставляем прежний план */ }
        refreshing = false;
        refreshBtn.disabled = false;
        render();
    }

    const refreshBtn = el('button.icon-btn', {
        onClick: refresh,
        'aria-label': t('refresh'),
    }, icons.refresh());

    const editBtn = el('button.icon-btn', {
        onClick: () => navigate('#/settings/curriculum/setup'),
        'aria-label': 'edit',
    }, icons.edit());

    return scaffold({
        topBar: topBar({ title: t('curriculumTitle'), onBack: back, actions: [refreshBtn, editBtn] }),
        children: [body],
    });
}

export async function renderCurriculumSetup() {
    const wiz = {
        levels: EDUCATION_LEVELS,
        levelId: null,
        selectors: null,
        yearId: null,
        formId: null,
        specialtyId: null,
        course: null, // CourseSemesterOption { id, displayName }
        loading: false,
        error: null,
        applying: false,
    };
    const body = el('div');

    async function loadSelectors() {
        wiz.selectors = null;
        wiz.yearId = wiz.formId = wiz.specialtyId = wiz.course = null;
        wiz.loading = true;
        wiz.error = null;
        render();
        try {
            wiz.selectors = await api.curriculumSelectors(wiz.levelId);
            wiz.yearId = wiz.selectors.years?.[0]?.id || null;
            wiz.formId = wiz.selectors.forms?.[0]?.id || wiz.selectors.forms?.[0] || null;
            // Специальность выбирает человек: подставить первую попавшуюся
            // значит показать чужой учебный план как свой.
            wiz.course = wiz.selectors.courses?.[0] || null;
        } catch (e) {
            wiz.error = madiError(e);
        } finally {
            wiz.loading = false;
            render();
        }
    }

    async function apply() {
        if (!wiz.course) return;
        wiz.applying = true; wiz.error = null; render();
        try {
            const curriculum = await api.curriculum({
                levelId: wiz.levelId,
                yearId: wiz.yearId,
                formId: wiz.formId,
                specialtyId: wiz.specialtyId,
                crsNo: wiz.course.id,
                crsSem: wiz.course.displayName,
            });
            await store.setJson(CURRICULUM_CACHE_KEY, {
                selection: {
                    levelId: wiz.levelId, yearId: wiz.yearId, formId: wiz.formId,
                    specialtyId: wiz.specialtyId, crsNo: wiz.course.id, crsSem: wiz.course.displayName,
                },
                curriculum,
                cachedAt: Date.now(),
            });
            history.back();
        } catch (e) {
            wiz.error = (e instanceof ApiError && e.status === 404)
                ? t('noDataForSelection')
                : madiError(e);
        } finally {
            wiz.applying = false;
            render();
        }
    }

    const sectionTitle = (txt) => el('div.section-title', null, txt);
    const optionRow = (label, selected, onClick) =>
        el(`div.card.clickable.picker-row${selected ? '.selected' : ''}`, { onClick },
            el('div.picker-label', null, label),
            selected ? el('div.picker-check', null, icons.check()) : null,
        );

    function render() {
        body.replaceChildren();
        body.appendChild(sectionTitle(t('stepEducationLevel')));
        for (const lvl of wiz.levels) {
            body.appendChild(optionRow(t(lvl.key), wiz.levelId === lvl.id, () => {
                wiz.levelId = lvl.id;
                loadSelectors();
            }));
        }
        // Спиннер занимает место следующих шагов, а не всего экрана: уже
        // сделанный выбор уровня прятать не за чем.
        if (wiz.loading) {
            body.appendChild(el('div.center-pad', null, spinner()));
        } else if (wiz.selectors) {
            const sel = wiz.selectors;
            body.appendChild(sectionTitle(t('stepYear')));
            for (const y of sel.years || []) {
                body.appendChild(optionRow(y.displayName, wiz.yearId === y.id, () => { wiz.yearId = y.id; render(); }));
            }
            body.appendChild(sectionTitle(t('stepForm')));
            for (const f of sel.forms || []) {
                const fid = f.id != null ? f.id : f;
                const formMeta = STUDY_FORMS.find(sf => sf.id === fid);
                const label = formMeta ? t(formMeta.key) : `forma ${fid}`;
                body.appendChild(optionRow(label, wiz.formId === fid, () => { wiz.formId = fid; render(); }));
            }
            body.appendChild(sectionTitle(t('stepCourseSemester')));
            for (const c of sel.courses || []) {
                body.appendChild(optionRow(c.displayName, wiz.course?.id === c.id, () => { wiz.course = c; render(); }));
            }
            body.appendChild(sectionTitle(t('stepSpecialty')));
            for (const sp of sel.specialties || []) {
                body.appendChild(optionRow(sp.displayName, wiz.specialtyId === sp.id, () => { wiz.specialtyId = sp.id; render(); }));
            }
        }
        if (wiz.error) body.appendChild(el('div.error-banner', null, wiz.error));
        const canApply = wiz.levelId != null && wiz.yearId != null && wiz.formId != null &&
                         wiz.specialtyId != null && wiz.course != null;
        body.appendChild(el('div.wizard-actions', null,
            button({
                label: wiz.applying ? '...' : t('apply'),
                onClick: apply,
                disabled: !canApply || wiz.applying,
            }),
        ));
    }
    render();

    // Набор уровней у МАДИ время от времени короче нашего. Подрезаем список
    // по факту, но ждать ответа не заставляем: мастер открывается сразу.
    api.curriculumLevels().then(list => {
        const ids = new Set((list || []).map(l => l.id));
        const known = EDUCATION_LEVELS.filter(l => ids.has(l.id));
        if (known.length && known.length !== wiz.levels.length) {
            wiz.levels = known;
            render();
        }
    }).catch(() => {});

    return scaffold({
        topBar: topBar({ title: t('curriculumSetupTitle'), onBack: back }),
        children: [body],
    });
}
