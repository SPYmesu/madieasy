import { el } from '../components.js';
import { api } from '../api.js';
import { currentStrings, t } from '../i18n.js';
import { renderSelectionScreen, renderSetupWizard } from './setup-wizard.js';
import { CACHE_KEYS } from '../cache.js';

const CURRICULUM = {
    cacheKey: CACHE_KEYS.curriculum,
    field: 'curriculum',
    setupHref: '#/settings/curriculum/setup',
    fetch: api.curriculum,
};

export function renderCurriculum() {
    return renderSelectionScreen({
        ...CURRICULUM,
        title: 'curriculumTitle',
        emptyText: 'curriculumNotConfigured',
        renderContent: renderCurriculumBody,
    });
}

export function renderCurriculumSetup() {
    return renderSetupWizard({
        ...CURRICULUM,
        title: 'curriculumSetupTitle',
        loadLevels: api.curriculumLevels,
        loadSelectors: api.curriculumSelectors,
        // Курс у плана — пара { id, displayName }: «1 курс, 2 семестр».
        courseStep: { title: 'stepCourseSemester', label: c => c.displayName, same: (a, b) => a?.id === b.id },
        selection: (base, course) => ({ ...base, crsNo: course.id, crsSem: course.displayName }),
    });
}

function renderCurriculumBody(body, c) {
    const s = currentStrings();

    // Шапка: уровень, год и форма мелко, курс и семестр крупно, недели и число дисциплин.
    const line = [c.meta?.level, c.meta?.year, c.meta?.form].filter(Boolean).join(' · ');
    body.appendChild(el('section.now-card.curriculum-head', null,
        line ? el('small', null, line) : null,
        el('h2', null, c.meta?.courseSemester || s.curriculumTitle),
        el('p', null, t('curriculumSummary', { weeks: c.meta?.weeksInSemester || 0, count: (c.disciplines || []).length })),
    ));

    // Фильтр по форме контроля: сколько экзаменов и зачётов в семестре — видно сразу.
    const FILTERS = [
        ['filterAll', () => true],
        ['filterExams', d => d.hasExam],
        ['filterZachet', d => d.hasZachet],
        ['filterCourseWork', d => d.hasCourseWork || d.hasCourseProject],
    ];
    const all = c.disciplines || [];
    const list = el('div.discipline-list');
    const chipsRow = el('div.filter-chips');
    let active = 0;
    const renderList = () => {
        chipsRow.replaceChildren(...FILTERS.map(([key, test], i) => {
            const count = all.filter(test).length;
            if (i > 0 && count === 0) return null;
            return el('button.filter-chip', {
                type: 'button',
                'aria-pressed': String(i === active),
                onClick: () => { active = i; renderList(); },
            }, t(key), el('b', null, String(count)));
        }).filter(Boolean));
        list.replaceChildren(...all.filter(FILTERS[active][1]).map(disciplineCard));
    };
    body.appendChild(chipsRow);
    body.appendChild(list);
    renderList();
}

function disciplineCard(d) {
    const s = currentStrings();
    const chips = el('div.discipline-chips');
    if (d.hasExam) chips.appendChild(el('span.lesson-chip lesson-chip-error', null, s.controlExam));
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

    return el('div.card.discipline-card',
        null,
        el('div.discipline-name', null, d.name),
        chips,
        hoursLine.length
            ? el('div.discipline-meta', null, `${s.hoursPerWeek}: ${hoursLine.join(', ')}`)
            : null,
        extras.length ? el('div.discipline-meta', null, extras.join(', ')) : null,
    );
}
