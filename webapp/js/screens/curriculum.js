import { el } from '../components.js';
import { api } from '../api.js';
import { currentStrings } from '../i18n.js';
import { renderSelectionScreen, renderSetupWizard } from './setup-wizard.js';

const CURRICULUM = {
    cacheKey: 'app.cachedCurriculum',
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
