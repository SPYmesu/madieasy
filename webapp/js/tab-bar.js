/**
 * Нижняя панель-капсула: расписание, навигатор, кнопка в центре, меню —
 * зеркало AppBottomBar из приложения. Все четыре кнопки одинаковые, у
 * выбранной — подложка и подпись. Долгое нажатие на центральную открывает
 * выбор её действия (тот же выбор — в «Меню»).
 *
 * У каждой вкладки свой стек экранов (tab-stacks.js), как в приложении;
 * корень вкладки открывается без стрелки «назад» (см. isTabRoot).
 */
import { el, openSheet } from './components.js';
import { icons } from './icons.js';
import { t } from './i18n.js';
import { parseHash, onBeforeRoute, useTabStacks, tabStacks, savedTabStacks, switchTab, resetTab, canGoBack } from './router.js';
import { createTabStacks } from './tab-stacks.js';
import { appState } from './main.js';

/** Что открывает кнопка в центре — зеркало CenterAction в shared. */
const CENTER = {
    TEACHER:    { path: '/settings/teacher-search', icon: 'msPersonSearch', label: 'centerTeacher', title: 'teacherSearchTitle', desc: 'centerTeacherDesc' },
    ROOM:       { path: '/settings/room',           icon: 'msMeetingRoom',  label: 'centerRoom',    title: 'roomSearchTitle',    desc: 'centerRoomDesc' },
    CURRICULUM: { path: '/settings/curriculum',     icon: 'msMenuBook',     label: 'centerCurriculum', title: 'curriculumTitle', desc: 'centerCurriculumDesc' },
    EXAMS:      { path: '/settings/exams',          icon: 'msEventNote',    label: 'centerExams',      title: 'examScheduleTitle', desc: 'centerExamsDesc' },
    COMPARE:    { path: '/settings/compare',        icon: 'msCompareArrows', label: 'centerCompare',   title: 'compareTitle',     desc: 'centerCompareDesc' },
    APPEARANCE: { path: '/settings/appearance',     icon: 'msPalette',      label: 'centerAppearance', title: 'appearanceMenu',  desc: 'centerAppearanceDesc' },
    NEWS:       { path: '/news',                    icon: 'msNewspaper',    label: 'centerNews',       title: 'newsTitle',        desc: 'centerNewsDesc' },
};

export function centerAction() {
    return CENTER[appState.settings.get().centerAction] ? appState.settings.get().centerAction : 'TEACHER';
}

/** Описание текущего действия кнопки в центре — для строки в «Меню». */
export function centerInfo() {
    return CENTER[centerAction()];
}

function rootHash(tab) {
    return '#' + (tab === 'schedule' ? '/schedule'
        : tab === 'nav' ? '/nav'
        : tab === 'menu' ? '/settings'
        : CENTER[centerAction()].path);
}

let bar = null;

/** Открыт ли сейчас корень вкладки — там стрелка «назад» не нужна. */
export function isTabRoot() {
    const stacks = tabStacks();
    return stacks ? stacks.isRoot() : !canGoBack();
}

/** Шторка выбора, что открывает кнопка в центре. */
export function openCenterActionSheet() {
    const current = centerAction();
    const sheet = el('div.bottom-sheet.center-sheet');
    const close = openSheet(sheet);
    const option = (key) => {
        const info = CENTER[key];
        return el('button.center-opt', {
            type: 'button', role: 'radio', 'aria-checked': String(key === current),
            onClick: () => {
                close();
                if (key === current) return;
                appState.settings.update(s => ({ ...s, centerAction: key }));
                if (tabStacks()) resetTab('center', rootHash('center'));
            },
        },
            el('span.center-opt-icon', null, icons[info.icon]()),
            el('span.center-opt-text', null, el('b', null, t(info.title)), el('span', null, t(info.desc))),
            el('span.radio-dot'),
        );
    };
    sheet.append(
        el('div.bottom-sheet-handle'),
        el('div.center-sheet-title', null, t('centerActionTitle')),
        el('div.center-sheet-hint', null, t('centerActionHint')),
        el('div', { role: 'radiogroup' }, ...Object.keys(CENTER).map(option)),
    );
}

function tabButton(tab, icon, label, extra = {}) {
    return el('button.tab-btn', {
        type: 'button', 'aria-label': label, dataset: { tab }, ...extra,
    },
        el('span.tab-ic', null, icons[icon](), (icons[icon + 'Fill'] ?? icons[icon])()),
        el('span.tab-label', null, el('span', null, label)),
    );
}

function render() {
    const center = CENTER[centerAction()];
    let held = false;
    let timer = null;
    const centerBtn = tabButton('center', center.icon, t(center.label), {
        onPointerdown: () => {
            held = false;
            timer = setTimeout(() => { held = true; openCenterActionSheet(); }, 450);
        },
        onPointerup: () => clearTimeout(timer),
        onPointerleave: () => clearTimeout(timer),
        onContextmenu: (e) => e.preventDefault(),
    });
    // replaceChildren пишет null текстом — без навигации на панели было «null».
    bar.replaceChildren(...[
        tabButton('schedule', 'msCalendarMonth', t('tabSchedule')),
        appState.navAvailable.get() ? tabButton('nav', 'msMap', t('tabNavigator')) : null,
        centerBtn,
        tabButton('menu', 'msMenu', t('settingsTitle')),
    ].filter(Boolean));
    for (const btn of bar.children) {
        btn.addEventListener('click', () => {
            if (btn === centerBtn && held) { held = false; return; }
            switchTab(btn.dataset.tab);
        });
    }
    markActive();
}

function markActive() {
    const current = tabStacks()?.tab;
    for (const btn of bar.children) {
        if (btn.dataset.tab === current) btn.setAttribute('aria-current', 'page');
        else btn.removeAttribute('aria-current');
    }
}

function updateVisibility(path) {
    const visible = !!appState.selectedSubject.get() && path !== '/groups' && path !== '/';
    bar.classList.toggle('hidden', !visible);
    document.body.classList.toggle('has-tab-bar', visible);
}

/**
 * Монтирует панель и включает стеки вкладок в роутере. Внутри приложения
 * (native-embed) не делает ничего — там своя нативная панель и обычная
 * история.
 */
export function initTabBar() {
    if (document.documentElement.classList.contains('native-embed')) return;
    useTabStacks(createTabStacks(rootHash, location.hash || '#/', savedTabStacks()));
    bar = el('nav.tab-bar', { 'aria-label': t('settingsTitle') });
    document.body.appendChild(bar);
    render();
    updateVisibility(parseHash().path);
    onBeforeRoute(route => {
        markActive();
        updateVisibility(route.path);
    });
    appState.settings.subscribe(render);
    appState.navAvailable.subscribe(render);
    // Экранная клавиатура поднимает fixed-панель над собой и закрывает поле
    // ввода — на время набора прячем.
    document.addEventListener('focusin', e => {
        if (e.target.matches('input, textarea')) bar.classList.add('typing');
    });
    document.addEventListener('focusout', () => bar.classList.remove('typing'));
}
