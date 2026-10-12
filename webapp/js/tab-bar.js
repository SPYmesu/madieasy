/**
 * Нижняя панель-капсула: расписание, навигатор, кнопка в центре, меню —
 * зеркало AppBottomBar из приложения. Все четыре кнопки одинаковые, у
 * выбранной — подложка и подпись. Долгое нажатие на центральную открывает
 * выбор её действия (тот же выбор — в «Меню»).
 *
 * Вкладка — та, что нажали последней: экраны, открытые из неё, её не
 * меняют, возврат к расписанию — меняет. Корень вкладки открывается без
 * стрелки «назад» (см. isTabRoot).
 */
import { el, openSheet } from './components.js';
import { icons } from './icons.js';
import { t } from './i18n.js';
import { navigate, parseHash, onBeforeRoute } from './router.js';
import { appState } from './main.js';

/** Что открывает кнопка в центре — зеркало CenterAction в shared. */
const CENTER = {
    TEACHER:    { path: '/settings/teacher-search', icon: 'msPersonSearch', label: 'centerTeacher', title: 'teacherSearchTitle', desc: 'centerTeacherDesc' },
    ROOM:       { path: '/settings/room',           icon: 'msMeetingRoom',  label: 'centerRoom',    title: 'roomSearchTitle',    desc: 'centerRoomDesc' },
    CURRICULUM: { path: '/settings/curriculum',     icon: 'msMenuBook',     label: 'centerCurriculum', title: 'curriculumTitle', desc: 'centerCurriculumDesc' },
};

export function centerAction() {
    return CENTER[appState.settings.get().centerAction] ? appState.settings.get().centerAction : 'TEACHER';
}

/** Описание текущего действия кнопки в центре — для строки в «Меню». */
export function centerInfo() {
    return CENTER[centerAction()];
}

function rootPath(tab) {
    return tab === 'schedule' ? '/schedule'
        : tab === 'nav' ? '/nav'
        : tab === 'menu' ? '/settings'
        : CENTER[centerAction()].path;
}

let currentTab = 'schedule';
let bar = null;

/** Открыт ли сейчас корень текущей вкладки — там стрелка «назад» не нужна. */
export function isTabRoot(path = parseHash().path) {
    return path === '/schedule' || (!!bar && path === rootPath(currentTab));
}

function openTab(tab) {
    currentTab = tab;
    // replace: переключение вкладок не копит историю, «назад» внутри
    // вкладки ведёт по её экранам.
    navigate('#' + rootPath(tab), { replace: true });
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
                if (currentTab === 'center') openTab('center');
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
    bar.replaceChildren(
        tabButton('schedule', 'msCalendarMonth', t('tabSchedule')),
        appState.navAvailable.get() ? tabButton('nav', 'msMap', t('tabNavigator')) : null,
        centerBtn,
        tabButton('menu', 'msMenu', t('settingsTitle')),
    );
    for (const btn of bar.children) {
        btn.addEventListener('click', () => {
            if (btn === centerBtn && held) { held = false; return; }
            openTab(btn.dataset.tab);
        });
    }
    markActive();
}

function markActive() {
    for (const btn of bar.children) {
        if (btn.dataset.tab === currentTab) btn.setAttribute('aria-current', 'page');
        else btn.removeAttribute('aria-current');
    }
}

function updateVisibility(path) {
    const visible = !!appState.selectedSubject.get() && path !== '/groups' && path !== '/';
    bar.classList.toggle('hidden', !visible);
    document.body.classList.toggle('has-tab-bar', visible);
}

/**
 * Монтирует панель. Внутри приложения (native-embed) её не рисуем —
 * там своя нативная панель.
 */
export function initTabBar() {
    if (document.documentElement.classList.contains('native-embed')) return;
    const path = parseHash().path;
    currentTab = path === '/settings' ? 'menu'
        : path.startsWith('/nav') ? 'nav'
        : path === CENTER[centerAction()].path ? 'center'
        : 'schedule';
    bar = el('nav.tab-bar', { 'aria-label': t('settingsTitle') });
    document.body.appendChild(bar);
    render();
    updateVisibility(path);
    onBeforeRoute(route => {
        if (route.path === '/schedule') currentTab = 'schedule';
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
