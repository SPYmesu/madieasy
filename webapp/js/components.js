/**
 * Маленький набор хелперов для сборки DOM плюс типовые компоненты.
 * Зеркалит Material 3 surface'ы из мобильного приложения, чтобы UI
 * выглядел один-в-один на обеих платформах.
 */

/** Фабрика DOM-элементов. `el('div.card', { onClick, dataset: {…} }, children…)`. */
export function el(tag, props, ...children) {
    const [name, ...classes] = tag.split('.');
    const node = document.createElement(name);
    if (classes.length) node.className = classes.join(' ');
    if (props) {
        for (const [k, v] of Object.entries(props)) {
            if (v === undefined || v === null || v === false) continue;
            if (k === 'class' || k === 'className') {
                node.className = (node.className ? node.className + ' ' : '') + v;
            } else if (k === 'style' && typeof v === 'object') {
                Object.assign(node.style, v);
            } else if (k === 'dataset' && typeof v === 'object') {
                for (const [dk, dv] of Object.entries(v)) node.dataset[dk] = dv;
            } else if (k.startsWith('on') && typeof v === 'function') {
                node.addEventListener(k.slice(2).toLowerCase(), v);
            } else if (k === 'text') {
                node.textContent = v;
            } else if (v === true) {
                node.setAttribute(k, '');
            } else {
                node.setAttribute(k, v);
            }
        }
    }
    appendChildren(node, children);
    return node;
}

function appendChildren(node, children) {
    for (const child of children) {
        if (child === null || child === undefined || child === false) continue;
        if (Array.isArray(child)) appendChildren(node, child);
        else if (typeof child === 'string' || typeof child === 'number') {
            node.appendChild(document.createTextNode(String(child)));
        } else if (child instanceof Node) {
            node.appendChild(child);
        }
    }
}

/**
 * Рисует ли webapp свою шапку. Не рисует только в WebView приложения без
 * `shell=1` (новости, навигатор старых версий): там заголовок и «назад» нативные.
 */
export function hasOwnChrome() {
    const c = document.documentElement.classList;
    return !c.contains('native-embed') || c.contains('app-shell');
}

/** Верхняя панель — повторяет TopAppBar из мобилки: surface-фон, заголовок слева, действия справа. */
export function topBar({ title, subtitle, onBack, actions = [] } = {}) {
    // Внутри нативного WebView (новости/навигация в приложении) свой
    // заголовок не рисуем — нативный экран уже даёт TopAppBar с рабочей
    // кнопкой назад, иначе получаются два заголовка и мёртвая стрелка.
    // Флаг ставит main.js по ?native=1. Читаем DOM, чтобы не тянуть сюда
    // зависимости на другие модули (см. коммент к backArrowSvg).
    //
    // Кнопки действий при этом оставляем: у экрана навигации только в них
    // живут QR маршрута и «поделиться», и вместе с заголовком они пропадали
    // — в приложении шаринг маршрута был недоступен вовсе.
    if (!hasOwnChrome()) {
        if (actions.length === 0) return null;
        return el('header.topbar.topbar-actions-only',
            null,
            el('div.topbar-actions', null, ...actions),
        );
    }
    return el('header.topbar',
        null,
        onBack ? el('button.topbar-back', { onClick: onBack, 'aria-label': 'Back' }, backArrowSvg()) : null,
        el('div.topbar-title',
            null,
            el('div.topbar-title-main', null, title),
            subtitle ? el('div.topbar-title-sub', null, subtitle) : null,
        ),
        el('div.topbar-actions', null, ...actions),
    );
}

function backArrowSvg() {
    // Иконку рисуем здесь же — components.js должен быть свободен
    // от зависимостей на другие наши модули (icons.js, наоборот,
    // зависит от тех же примитивов).
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('width', '22');
    svg.setAttribute('height', '22');
    svg.setAttribute('fill', 'currentColor');
    svg.setAttribute('aria-hidden', 'true');
    const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
    path.setAttribute('d', 'M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20v-2z');
    svg.appendChild(path);
    return svg;
}

/** Кнопка-иконка для действий верхней панели. */
export function iconButton({ label, onClick, glyph, title }) {
    return el('button.icon-btn', { onClick, 'aria-label': label, title }, glyph);
}

/** Кладёт текст в буфер обмена; где Clipboard API нет или он запрещён — через execCommand. */
export function copyText(text) {
    if (navigator.clipboard?.writeText) {
        navigator.clipboard.writeText(text).catch(() => fallbackCopy(text));
        return;
    }
    fallbackCopy(text);
}

function fallbackCopy(text) {
    const area = document.createElement('textarea');
    area.value = text;
    area.style.position = 'fixed';
    area.style.opacity = '0';
    document.body.appendChild(area);
    area.select();
    try {
        document.execCommand('copy');
    } finally {
        area.remove();
    }
}

/**
 * Показывает `content` поверх экрана на затемнении. Закрывается тапом по
 * затемнению и клавишей Escape. Возвращает функцию закрытия; `onClose`
 * вызывается при любом закрытии.
 */
export function openSheet(content, { onClose } = {}) {
    const scrim = el('div.bottom-sheet-scrim', {
        onClick: (e) => { if (e.target === scrim) close(); },
    }, content);
    const onKey = (e) => { if (e.key === 'Escape') close(); };
    function close() {
        if (!scrim.isConnected) return;
        scrim.remove();
        document.removeEventListener('keydown', onKey);
        onClose?.();
    }
    document.addEventListener('keydown', onKey);
    document.body.appendChild(scrim);
    return close;
}

export function scaffold({ topBar, children, padBottom = true } = {}) {
    return el('section.screen',
        null,
        topBar,
        el('div.screen-body' + (padBottom ? '.with-bottom-pad' : ''), null, ...(Array.isArray(children) ? children : [children])),
    );
}

export function spinner() {
    return el('div.spinner');
}

export function emptyState({ icon, title, subtitle, action } = {}) {
    return el('div.empty-state',
        null,
        icon ? el('div.empty-state-icon', null, icon) : null,
        title ? el('div.empty-state-title', null, title) : null,
        subtitle ? el('div.empty-state-subtitle', null, subtitle) : null,
        action,
    );
}

export function button({ label, onClick, kind = 'primary', disabled }) {
    return el(`button.btn.btn-${kind}`, { onClick, disabled }, label);
}

/**
 * Сегменты с галочкой у выбранного — как SegmentedButton в приложении.
 * `options` — пары [значение, подпись].
 */
export function segmented(options, selected, onSelect) {
    return el('div.segmented', null, ...options.map(([value, label]) =>
        el(`div.segment${value === selected ? '.active' : ''}`, { onClick: () => onSelect(value) }, label)));
}

/**
 * Переключатель-капсула: выбранный пункт стоит на подложке, она переезжает
 * к нажатому. `items` — `[подпись, строка под ней?]`. Зеркало PillSegments.kt.
 */
export function pillSegments(items, selected, onSelect) {
    const thumb = el('span.pill-thumb');
    const root = el('div.pill-segments', { role: 'tablist', style: { '--n': items.length } }, thumb);
    if (items.some(([, sub]) => sub)) root.classList.add('is-tall');
    const buttons = items.map(([label, sub], i) => el('button.pill-segment', {
        type: 'button',
        role: 'tab',
        onClick: () => {
            if (i === selected) return;
            select(i);
            onSelect(i);
        },
    }, el('span', null, label), sub ? el('small', null, sub) : null));
    root.append(...buttons);
    function select(i) {
        selected = i;
        thumb.style.translate = `${Math.max(0, i) * 100}% 0`;
        thumb.hidden = i < 0;
        buttons.forEach((b, j) => b.setAttribute('aria-selected', String(i === j)));
    }
    select(selected);
    // Выбор снаружи (экран перерисовал состояние) — без пересоздания, подложка переезжает.
    root.select = select;
    return root;
}

/** «Эта неделя / Следующая», под ними — числитель или знаменатель (`current` — тип текущей недели). */
export function weekSegmentItems(current, s, t) {
    const next = current === 'NUMERATOR' ? 'DENOMINATOR' : 'NUMERATOR';
    const name = (type) => (type === 'NUMERATOR' ? s.numerator : s.denominator).toLowerCase();
    return [[t('thisWeek'), name(current)], [t('nextWeek'), name(next)]];
}

export function textField({ value, placeholder, onInput, autofocus } = {}) {
    const node = el('input.text-field', {
        type: 'text',
        value: value ?? '',
        placeholder: placeholder ?? '',
        onInput: (e) => onInput?.(e.target.value),
    });
    if (autofocus) queueMicrotask(() => node.focus());
    return node;
}
