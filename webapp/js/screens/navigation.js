import { el, topBar, emptyState } from '../components.js';
import { api, ApiError } from '../api.js';
import { t } from '../i18n.js';
import { back, navigate } from '../router.js';
import { appState } from '../main.js';
import { createFloorRenderer } from '../floor-renderer.js';
import { event as analyticsEvent } from '../analytics.js';
import { icons } from '../icons.js';
import { openQrSheet } from '../qr-sheet.js';

const BUILDING_SHORT_NAMES = { glk: 'ГК', nk: 'НК', lab: 'Лаб' };

/**
 * Экран `#/nav?from=...&to=...`.
 *
 * Layout: TopBar — поля from/to с автоподсказками — fullscreen-карта —
 * пейджер этажей внизу. Поля редактируемые: смена значения и Enter
 * пересчитывает маршрут на месте без navigate, hash обновляется чтобы
 * ссылку можно было поделиться.
 */
export async function renderNavigation(params) {
    // Навигация ещё не готова на бэкенде — экран недоступен. Уводим на
    // корень (там решится расписание/выбор группы).
    if (!appState.navAvailable.get()) {
        navigate('#/');
        return el('div');
    }
    const state = {
        from: params.from || '',
        to: params.to || '',
        route: null,
        layers: [],
        activeIdx: 0,
    };

    const summary = el('div.nav-summary-chip');
    const canvas = el('div.nav-canvas-full');
    const prevBtn = el('button.nav-pager-btn', { onClick: () => move(-1) }, '◀');
    const nextBtn = el('button.nav-pager-btn', { onClick: () => move(+1) }, '▶');
    const pagerLabel = el('div.nav-pager-label');
    const pager = el('div.nav-pager', null, prevBtn, pagerLabel, nextBtn);

    const fromInput = createSearchInput({
        kind: 'from',
        placeholder: t('navFromHint'),
        value: state.from,
        onPick: (query) => { state.from = query; rebuild(); },
        onClear: () => { state.from = ''; fromInput.setValue(''); rebuild(); },
        onSwapRequested: () => swapPoints(),
    });
    const toInput = createSearchInput({
        kind: 'to',
        placeholder: t('navToHint'),
        value: state.to,
        onPick: (query) => { state.to = query; rebuild(); },
        onClear: () => { state.to = ''; toInput.setValue(''); rebuild(); },
        onSwapRequested: () => swapPoints(),
    });

    function swapPoints(animate = true) {
        const fromRow = fromInput.root;
        const toRow = toInput.root;
        const dy = toRow.offsetTop - fromRow.offsetTop;
        const duration = 240;

        const apply = () => {
            const fromState = state.from;
            const toState = state.to;
            state.from = toState;
            state.to = fromState;
            const fromDisplay = fromInput.value;
            fromInput.setValue(toInput.value);
            toInput.setValue(fromDisplay);
            rebuild();
        };

        if (!animate || dy === 0) {
            apply();
            return;
        }
        // FLIP-подобный обмен: оба row анимированно едут на чужое
        // место, потом transform сбрасывается одновременно с подменой
        // значений — пользователь видит плавный swap без скачка.
        fromRow.style.transition = `transform ${duration}ms cubic-bezier(.2,.7,.2,1)`;
        toRow.style.transition = `transform ${duration}ms cubic-bezier(.2,.7,.2,1)`;
        fromRow.style.transform = `translateY(${dy}px)`;
        toRow.style.transform = `translateY(${-dy}px)`;

        setTimeout(() => {
            fromRow.style.transition = 'none';
            toRow.style.transition = 'none';
            fromRow.style.transform = '';
            toRow.style.transform = '';
            apply();
            // На следующий кадр возвращаем дефолтные transitions.
            requestAnimationFrame(() => {
                fromRow.style.transition = '';
                toRow.style.transition = '';
            });
        }, duration);
    }

    const searchOverlay = el('div.nav-search-overlay', null,
        fromInput.root,
        toInput.root,
    );

    const screen = el('section.screen.nav-screen', null,
        topBar({
            title: t('navigationTitle'),
            onBack: back,
            actions: buildShareActions(() => state),
        }),
        searchOverlay,
        canvas,
        summary,
        pager,
    );

    const renderer = createFloorRenderer(canvas);

    function move(delta) {
        const next = state.activeIdx + delta;
        if (next < 0 || next >= state.layers.length) return;
        showLayer(next);
    }

    function showLayer(idx) {
        state.activeIdx = idx;
        if (state.layers.length === 0) {
            pagerLabel.textContent = '';
            prevBtn.disabled = true;
            nextBtn.disabled = true;
            return;
        }
        const layer = state.layers[idx];
        const polyline = state.route.polylineByFloor[layer] || [];
        const highlight = {};
        if (layerOf(state.route.from) === layer) highlight.from = state.route.from.id;
        if (layerOf(state.route.to)   === layer) highlight.to   = state.route.to.id;
        renderer.show({ svgUrl: layerSvgUrl(layer), polyline, highlight }).catch(err => {
            canvas.replaceChildren(emptyState({
                title: t('navFloorLoadFailed'),
                subtitle: err.message || '',
            }));
        });
        pagerLabel.textContent = `${layerLabel(layer)} · ${idx + 1} из ${state.layers.length}`;
        prevBtn.disabled = idx === 0;
        nextBtn.disabled = idx === state.layers.length - 1;
    }

    function showLoading() {
        summary.textContent = '…';
        canvas.replaceChildren();
        pagerLabel.textContent = '…';
        prevBtn.disabled = true;
        nextBtn.disabled = true;
    }

    function showEmpty(message) {
        summary.textContent = '';
        pagerLabel.textContent = '';
        prevBtn.disabled = true;
        nextBtn.disabled = true;
        canvas.replaceChildren(emptyState({ title: message, subtitle: '' }));
    }

    function rebuild() {
        if (!state.from || !state.to) {
            showEmpty(t('navFromHint') + ' · ' + t('navToHint'));
            return;
        }
        showLoading();
        // Обновляем hash чтобы пользователь мог поделиться этим маршрутом.
        const newHash = `#/nav?from=${encodeURIComponent(state.from)}&to=${encodeURIComponent(state.to)}`;
        if (location.hash !== newHash) {
            history.replaceState(null, '', newHash);
        }
        analyticsEvent('nav_route_requested', null, { navFrom: state.from, navTo: state.to });

        api.navigation.route(state.from, state.to).then(route => {
            state.route = route;
            state.layers = orderLayers(Object.keys(route.polylineByFloor), route)
                .filter(layer => hasMeaningfulPolyline(route.polylineByFloor[layer]));
            state.activeIdx = 0;

            analyticsEvent('nav_route_built', null, {
                navFrom: route.from.id,
                navTo: route.to.id,
                navBuildings: route.from.building === route.to.building
                    ? route.from.building
                    : `${route.from.building}→${route.to.building}`,
            });

            summary.textContent = `${route.from.displayName} → ${route.to.displayName} · ${route.totalMeters} ${t('navMeters')} · ~${route.etaMinutes} ${t('navMinutes')}`;
            // В поле показываем человеческое имя (101, 101н, Актовый зал),
            // а во внутреннем state.from/to держим стабильный id — он
            // и уходит в URL и в следующий вызов /route.
            state.from = route.from.id;
            state.to = route.to.id;
            fromInput.setValue(route.from.displayName);
            toInput.setValue(route.to.displayName);
            if (state.layers.length > 0) {
                showLayer(0);
            } else {
                showEmpty(t('navNoPath'));
            }
        }).catch(err => {
            analyticsEvent('nav_route_failed', null, { navFrom: state.from, navTo: state.to });
            const code = err instanceof ApiError ? err.code : 'http_error';
            const msg = code === 'invalid_room' ? t('navInvalidRoom')
                : code === 'no_path' ? t('navNoPath')
                : t('networkErrorMessage');
            showEmpty(msg);
        });
    }

    // Первый рендер
    if (state.from && state.to) {
        rebuild();
    } else {
        showEmpty(t('navFromHint') + ' · ' + t('navToHint'));
    }

    return screen;
}

// ---- Поле ввода с автоподсказками ----

function createSearchInput({ kind, placeholder, value, onPick, onClear, onSwapRequested }) {
    const input = el('input.nav-search-input', {
        type: 'text',
        placeholder,
        value: value || '',
        autocomplete: 'off',
        spellcheck: 'false',
    });
    const suggestions = el('div.nav-suggestions');
    const marker = el(`span.nav-search-marker.nav-search-marker-${kind}`);
    const clearBtn = el('button.nav-search-clear', {
        type: 'button',
        'aria-label': 'Очистить',
        title: 'Очистить',
        onClick: (e) => { e.preventDefault(); onClear?.(); },
    }, '✕');
    const dragBtn = el('button.nav-search-drag', {
        type: 'button',
        'aria-label': 'Поменять местами',
        title: 'Перетащить, чтобы поменять местами',
    }, '≡');
    const root = el('div.nav-search-row', { dataset: { kind } }, marker, input, clearBtn, dragBtn, suggestions);

    // Pointer Events работают и для мыши, и для тача — HTML5 native
    // drag-and-drop на touch-устройствах не срабатывает. Мы вручную
    // отслеживаем pointer, подсвечиваем целевой ряд и на pointerup
    // зовём swap, если цель — другое поле.
    let dragging = false;
    let dragPointerId = null;
    let lastHoveredRow = null;

    function clearHover() {
        if (lastHoveredRow) lastHoveredRow.classList.remove('is-drag-over');
        lastHoveredRow = null;
    }

    function rowAt(x, y) {
        const el = document.elementFromPoint(x, y);
        return el && el.closest('.nav-search-row');
    }

    dragBtn.addEventListener('pointerdown', (e) => {
        if (e.button != null && e.button !== 0 && e.pointerType === 'mouse') return;
        // Останавливаем native browser drag — мы тащим сами.
        e.preventDefault();
        dragging = true;
        dragPointerId = e.pointerId;
        dragBtn.setPointerCapture?.(e.pointerId);
        root.classList.add('is-dragging');
    });
    dragBtn.addEventListener('pointermove', (e) => {
        if (!dragging || e.pointerId !== dragPointerId) return;
        const target = rowAt(e.clientX, e.clientY);
        if (target !== lastHoveredRow) {
            clearHover();
            if (target && target !== root) {
                target.classList.add('is-drag-over');
                lastHoveredRow = target;
            }
        }
    });
    dragBtn.addEventListener('pointerup', (e) => {
        if (!dragging || e.pointerId !== dragPointerId) return;
        const target = rowAt(e.clientX, e.clientY);
        dragging = false;
        dragPointerId = null;
        root.classList.remove('is-dragging');
        clearHover();
        if (target && target !== root && target.dataset.kind && target.dataset.kind !== kind) {
            onSwapRequested?.();
        }
    });
    dragBtn.addEventListener('pointercancel', () => {
        dragging = false;
        dragPointerId = null;
        root.classList.remove('is-dragging');
        clearHover();
    });
    // На touch браузеры пытаются прокрутить страницу при долгом нажатии
    // на handle — отключаем это поведение явно.
    dragBtn.style.touchAction = 'none';

    let pickGuard = false;
    const debounced = debounce(async (q) => {
        if (!q || q.length < 1) {
            suggestions.replaceChildren();
            return;
        }
        try {
            const results = await api.navigation.search(q, 8);
            suggestions.replaceChildren();
            for (const r of results) {
                const item = el('button.nav-suggestion', {
                    onClick: (e) => {
                        e.preventDefault();
                        pickGuard = true;
                        // В поле показываем человеческое имя, а в state
                        // через onPick улетает стабильный id.
                        input.value = r.displayName;
                        suggestions.replaceChildren();
                        api_pick(r.id);
                    },
                },
                    el('span.nav-suggestion-name', null, r.displayName),
                    el('span.nav-suggestion-meta', null, `${(BUILDING_SHORT_NAMES[r.building] || r.building).toUpperCase()}, ${r.floor} ${t('navFloor')}`),
                );
                suggestions.appendChild(item);
            }
        } catch {
            suggestions.replaceChildren();
        }
    }, 200);

    function api_pick(id) {
        onPick(id);
        // Лёгкая задержка чтобы клик закрыл список без повторного раскрытия.
        setTimeout(() => { pickGuard = false; }, 50);
    }

    input.addEventListener('input', () => {
        if (pickGuard) return;
        debounced(input.value.trim());
    });
    input.addEventListener('keydown', (e) => {
        if (e.key === 'Enter') {
            e.preventDefault();
            suggestions.replaceChildren();
            api_pick(input.value.trim());
        }
        if (e.key === 'Escape') {
            suggestions.replaceChildren();
            input.blur();
        }
    });
    input.addEventListener('blur', () => {
        // Закрываем список с задержкой — иначе click по suggestion не успевает.
        setTimeout(() => suggestions.replaceChildren(), 150);
    });

    return {
        root,
        get value() { return input.value; },
        setValue(v) { input.value = v; },
    };
}

function debounce(fn, ms) {
    let timer = null;
    return (...args) => {
        if (timer) clearTimeout(timer);
        timer = setTimeout(() => fn(...args), ms);
    };
}

// ---- Действия «Поделиться» ----

function buildShareActions(getState) {
    const copyBtn = el('button.icon-btn', {
        'aria-label': t('navCopyLink'),
        title: t('navCopyLink'),
        onClick: async () => {
            const { from, to } = getState();
            if (!from || !to) return;
            // ref=nav-share атрибутирует переходы по этой ссылке в дашборде
            // (иначе браузерный заход теряется в общем «direct»). Для
            // печатных QR админ ставит свой ?ref=qr… вручную.
            const url = `${location.origin}/?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}&ref=nav-share`;
            try {
                await navigator.clipboard.writeText(url);
                analyticsEvent('nav_share_link_copied', null, { navFrom: from, navTo: to });
                flashTitle(copyBtn, '✓');
            } catch {
                flashTitle(copyBtn, '×');
            }
        },
    }, '🔗');

    const qrBtn = el('button.icon-btn', {
        'aria-label': t('navShareQr'),
        title: t('navShareQr'),
        onClick: () => {
            const { from, to } = getState();
            if (!from || !to) return;
            openQrSheet({ from, to, caption: routeCaption(getState()) });
        },
    }, icons.qrCode());

    return [copyBtn, qrBtn];
}

/**
 * Подпись под кодом. В state.from/to лежат стабильные id («room-101-glk»), а человеку нужны
 * имена из маршрута («101 → Актовый зал»). Если маршрут ещё не посчитан — показываем id.
 */
function routeCaption(state) {
    const route = state.route;
    if (!route) return `${state.from} → ${state.to}`;
    return `${route.from.displayName} → ${route.to.displayName}`;
}

function flashTitle(btn, marker) {
    const original = btn.textContent;
    btn.textContent = marker;
    setTimeout(() => { btn.textContent = original; }, 1200);
}

// ---- Слои ----

function orderLayers(layers, route) {
    const order = [];
    const seen = new Set();
    function push(l) { if (l && layers.includes(l) && !seen.has(l)) { order.push(l); seen.add(l); } }

    push(layerOf(route.from));
    for (const step of route.steps || []) {
        if (step.building && step.floor != null) {
            push(`${step.building}:${step.floor}`);
        } else if (step.outdoor) {
            push('campus');
        }
        if (step.kind === 'stairs' || step.kind === 'elevator') {
            if (step.building && step.toFloor != null) push(`${step.building}:${step.toFloor}`);
        }
    }
    push(layerOf(route.to));
    for (const l of layers) push(l);
    return order;
}

function hasMeaningfulPolyline(points) {
    if (!points || points.length < 2) return false;
    const first = points[0];
    return points.some(p => p[0] !== first[0] || p[1] !== first[1]);
}

function layerOf(point) {
    return point.building && point.floor != null ? `${point.building}:${point.floor}` : 'campus';
}

function layerLabel(layer) {
    if (layer === 'campus') return t('navCampus');
    const [b, f] = layer.split(':');
    const short = BUILDING_SHORT_NAMES[b] || b.toUpperCase();
    return `${short}, ${f} ${t('navFloor')}`;
}

function layerSvgUrl(layer) {
    if (layer === 'campus') return '/assets/floors/_campus.svg';
    const [b, f] = layer.split(':');
    return `/assets/floors/${b}/${f}.svg`;
}
