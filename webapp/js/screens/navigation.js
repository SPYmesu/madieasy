import { el, topBar, emptyState, iconButton } from '../components.js';
import { api, ApiError } from '../api.js';
import { t } from '../i18n.js';
import { back, navigate } from '../router.js';
import { appState } from '../main.js';
import { createFloorRenderer } from '../floor-renderer.js';
import { event as analyticsEvent } from '../analytics.js';
import { icons } from '../icons.js';
import { openQrSheet } from '../qr-sheet.js';

// Короткие имена корпусов приходят с сервера (shortName в nav-data/buildings.json);
// зашитые — только пока каталог не загрузился.
let buildingShortNames = { glk: 'ГК', nk: 'НК', lab: 'Лаб' };
let shortNamesRequested = false;
function loadBuildingShortNames() {
    if (shortNamesRequested) return;
    shortNamesRequested = true;
    api.navigation.buildings()
        .then(list => {
            if (Array.isArray(list)) {
                buildingShortNames = { ...buildingShortNames, ...Object.fromEntries(list.map(b => [b.id, b.shortName])) };
            }
        })
        .catch(() => { shortNamesRequested = false; });
}

/** Ключ, которым режим разбора маршрута запоминается между экранами. */
const INSPECT_KEY = 'navDebug';

/**
 * Режим разбора включается ссылкой `?inspect=nav` и дальше живёт сам,
 * пока не выключат `?inspect=0`. Обычному пользователю он не покажется:
 * сеть коридоров лежит в планах скрытым слоем.
 */
function inspectEnabled(params) {
    const raw = params.inspect ?? new URLSearchParams(location.search).get('inspect');
    try {
        if (raw === '0' || raw === 'off') {
            localStorage.removeItem(INSPECT_KEY);
            return false;
        }
        if (raw) {
            localStorage.setItem(INSPECT_KEY, '1');
            return true;
        }
        return localStorage.getItem(INSPECT_KEY) === '1';
    } catch {
        // Приватный режим браузера — тогда только на текущую ссылку.
        return !!raw && raw !== '0' && raw !== 'off';
    }
}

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
    loadBuildingShortNames();
    const debug = inspectEnabled(params);
    const state = {
        from: params.from || '',
        to: params.to || '',
        route: null,
        // Самый быстрый маршрут и, если есть, он же другим способом
        // (лифтом или лестницей). route — выбранный из них.
        variants: [],
        layers: [],
        activeIdx: 0,
        // Сеть коридоров по слоям — тянется только в режиме разбора.
        graphs: new Map(),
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
    });
    const toInput = createSearchInput({
        kind: 'to',
        placeholder: t('navToHint'),
        value: state.to,
        onPick: (query) => { state.to = query; rebuild(); },
        onClear: () => { state.to = ''; toInput.setValue(''); rebuild(); },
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

    // Одна кнопка «поменять местами» вместо ручки «≡» у каждого поля: её
    // перетаскивание никто не находил.
    const swapBtn = el('button.nav-swap', {
        type: 'button',
        'aria-label': t('navSwap'),
        title: t('navSwap'),
        onClick: () => swapPoints(),
    }, '⇅');
    const searchOverlay = el('div.nav-search-overlay', null,
        el('div.nav-search-fields', null, fromInput.root, toInput.root),
        swapBtn,
    );

    const inspector = debug ? createInspector({ onPickStep: (i) => renderer.selectSegment(i) }) : null;

    const screen = el('section.screen.nav-screen', debug ? { class: 'is-debug' } : null,
        topBar({
            title: t('navigationTitle'),
            onBack: back,
            actions: buildShareActions(() => state),
        }),
        searchOverlay,
        canvas,
        summary,
        pager,
        ...(inspector ? [inspector.root] : []),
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
        // Второй вариант показываем только там, где он идёт иначе: на этажах,
        // где лифт и лестница ведут одним путём, серая линия лишь дублировала
        // бы основную.
        const otherLine = state.variants.find(v => v !== state.route)?.polylineByFloor[layer];
        const altPolyline = otherLine && JSON.stringify(otherLine) !== JSON.stringify(polyline) ? otherLine : null;
        const highlight = {};
        if (layerOf(state.route.from) === layer) highlight.from = state.route.from.id;
        if (layerOf(state.route.to)   === layer) highlight.to   = state.route.to.id;
        renderer.show({
            svgUrl: layerSvgUrl(layer),
            polyline,
            altPolyline,
            highlight,
            debug,
            onPick: inspector ? (pick) => inspector.show(pick) : null,
        }).catch(err => {
            canvas.replaceChildren(emptyState({
                title: t('navFloorLoadFailed'),
                subtitle: err.message || '',
            }));
        });
        if (inspector) loadFloorGraph(layer).then(graph => inspector.setLayer({ layer, polyline, graph }));
        pagerLabel.textContent = `${layerLabel(layer)} · ${idx + 1} из ${state.layers.length}`;
        prevBtn.disabled = idx === 0;
        nextBtn.disabled = idx === state.layers.length - 1;
    }

    function showLoading() {
        summary.classList.remove('has-variants');
        summary.textContent = '…';
        canvas.replaceChildren();
        pagerLabel.textContent = '…';
        prevBtn.disabled = true;
        nextBtn.disabled = true;
    }

    function showEmpty(message) {
        summary.classList.remove('has-variants');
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
            state.variants = route.alternative ? [route, route.alternative] : [route];
            applyRoute(route);
            state.activeIdx = 0;

            analyticsEvent('nav_route_built', null, {
                navFrom: route.from.id,
                navTo: route.to.id,
                navBuildings: route.from.building === route.to.building
                    ? route.from.building
                    : `${route.from.building}→${route.to.building}`,
            });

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
            const input = err instanceof ApiError ? err.details?.input : null;
            const msg = code === 'invalid_room'
                ? (input ? t('navRoomNotOnPlans', { room: input }) : t('navInvalidRoom'))
                : code === 'no_path' ? t('navNoPath')
                : t('networkErrorMessage');
            showEmpty(msg);
            // Маршрут не построен, и в полях остались id из ссылки
            // (main-entrance-glk) — подставляем вместо них имена точек.
            showPointName(fromInput, state.from);
            showPointName(toInput, state.to);
        });
    }

    function applyRoute(route) {
        state.route = route;
        state.layers = orderLayers(Object.keys(route.polylineByFloor), route)
            .filter(layer => hasMeaningfulPolyline(route.polylineByFloor[layer]));
        renderSummary();
    }

    /**
     * Без второго варианта — строка «откуда → куда · метры · минуты».
     * С ним — две плитки, как в Яндекс.Картах: выбранная со временем и
     * длиной, у другой — насколько она дольше или быстрее.
     */
    function renderSummary() {
        const route = state.route;
        summary.classList.toggle('has-variants', state.variants.length > 1);
        if (state.variants.length < 2) {
            summary.textContent = `${route.from.displayName} → ${route.to.displayName} · ${route.totalMeters} ${t('navMeters')} · ~${route.etaMinutes} ${t('navMinutes')}`;
            return;
        }
        summary.replaceChildren(...state.variants.map(variant => {
            const mode = el('b', null, t(variant.vertical === 'elevator' ? 'navByElevator' : 'navByStairs'));
            if (variant === route) {
                return el('div.nav-variant.is-active', null, mode,
                    el('span', null, `~${variant.etaMinutes} ${t('navMinutes')} · ${variant.totalMeters} ${t('navMeters')}`));
            }
            const minutes = Math.max(1, Math.round(Math.abs(variant.etaSeconds - route.etaSeconds) / 60));
            const delta = t(variant.etaSeconds >= route.etaSeconds ? 'navSlowerBy' : 'navFasterBy',
                { time: `${minutes} ${t('navMinutes')}` });
            return el('button.nav-variant', { type: 'button', onClick: () => selectVariant(variant) },
                mode, el('span', null, delta));
        }));
    }

    function selectVariant(variant) {
        const layer = state.layers[state.activeIdx];
        applyRoute(variant);
        analyticsEvent('nav_route_variant_selected', null, {
            navFrom: variant.from.id,
            navTo: variant.to.id,
            navVertical: variant.vertical,
        });
        // Этаж, который сейчас открыт, остаётся, если новый маршрут через него идёт.
        showLayer(Math.max(0, state.layers.indexOf(layer)));
    }

    function showPointName(input, id) {
        if (!id) return;
        api.navigation.search(id, 1)
            .then(found => { if (found[0]?.id === id) input.setValue(found[0].displayName); })
            .catch(() => {});
    }

    /** Сеть коридоров слоя: тянем один раз и держим до ухода с экрана. */
    function loadFloorGraph(layer) {
        if (state.graphs.has(layer)) return Promise.resolve(state.graphs.get(layer));
        const [building, floor] = layer.split(':');
        if (!floor) return Promise.resolve(null); // слой двора — граф не поэтажный
        return api.navigation.graph(building, Number(floor))
            .then(graph => {
                state.graphs.set(layer, graph);
                return graph;
            })
            .catch(() => null);
    }

    // Первый рендер
    if (state.from && state.to) {
        rebuild();
    } else {
        showEmpty(t('navFromHint') + ' · ' + t('navToHint'));
    }

    return screen;
}

// ---- Разбор маршрута (режим ?debug=nav) ----

/**
 * Панель разбора: во что ткнули на карте и из чего сложен маршрут на
 * текущем этаже. Узлы определяются по координатам — вершины ломаной
 * маршрута это и есть точки графа, а граф этажа приходит с сервера.
 */
function createInspector({ onPickStep }) {
    let context = { layer: null, polyline: [], graph: null };
    let lines = [];

    const body = el('div.nav-inspect-body', null, 'Ткни в маршрут или в элемент плана.');
    const steps = el('div.nav-inspect-steps');
    const copyBtn = el('button.nav-inspect-copy', {
        type: 'button',
        onClick: () => copy(lines.join('\n')),
    }, 'Скопировать');
    // Панель занимает почти половину экрана, поэтому сворачивается
    // нажатием на заголовок — карту тоже надо видеть.
    const title = el('button.nav-inspect-title', {
        type: 'button',
        onClick: () => root.classList.toggle('is-collapsed'),
    }, 'Разбор маршрута');
    const root = el('div.nav-inspect', null,
        el('div.nav-inspect-head', null, title, copyBtn),
        body,
        steps,
    );

    function setLayer(next) {
        context = { layer: next.layer, polyline: next.polyline || [], graph: next.graph || null };
        title.textContent = `Разбор · ${labelOf(context.layer)}`;
        renderSteps();
    }

    function renderSteps() {
        const rows = [];
        for (let i = 0; i + 1 < context.polyline.length; i++) {
            const a = nodeAt(context.graph, context.polyline[i]);
            const b = nodeAt(context.graph, context.polyline[i + 1]);
            const length = edgeLength(context.graph, a, b) ?? distance(context.polyline[i], context.polyline[i + 1]) / scaleOf(context.graph);
            rows.push(el('button.nav-inspect-step', {
                type: 'button',
                onClick: () => {
                    onPickStep?.(i);
                    show({ kind: 'segment', index: i });
                },
            }, `${i + 1}. ${shortId(a)} → ${shortId(b)} · ${length.toFixed(1)} м`));
        }
        steps.replaceChildren(...(rows.length ? rows : [el('div.nav-inspect-empty', null, 'На этом этаже маршрута нет.')]));
    }

    function show(pick) {
        lines = pick.kind === 'segment' ? describeSegment(context, pick.index) : describeElement(context, pick);
        body.replaceChildren(...lines.map(line => el('div.nav-inspect-line', null, line)));
    }

    return { root, setLayer, show };
}

/** Подпись слоя, пока слой ещё не выбран, — прочерк. */
const labelOf = layer => (layer ? layerLabel(layer) : '—');

const scaleOf = graph => graph?.pxPerMeter || 10;
const distance = (a, b) => Math.hypot(a[0] - b[0], a[1] - b[1]);
const shortId = node => (node ? node.id : '?');

/** Ближайший узел графа к точке ломаной — вершины ломаной это узлы. */
function nodeAt(graph, point) {
    if (!graph || !point) return null;
    let best = null;
    for (const node of graph.nodes) {
        const d = distance([node.x, node.y], point);
        if (!best || d < best.d) best = { d, node };
    }
    if (!best) return null;
    return { ...best.node, off: best.d };
}

function edgeLength(graph, a, b) {
    if (!graph || !a || !b) return null;
    const edge = graph.edges.find(e => (e.a === a.id && e.b === b.id) || (e.a === b.id && e.b === a.id));
    return edge ? edge.lengthM : null;
}

function describeSegment(context, index) {
    const { polyline, graph } = context;
    const a = nodeAt(graph, polyline[index]);
    const b = nodeAt(graph, polyline[index + 1]);
    const length = edgeLength(graph, a, b) ?? distance(polyline[index], polyline[index + 1]) / scaleOf(graph);
    const point = (p) => `(${p[0].toFixed(0)}, ${p[1].toFixed(0)})`;
    const side = (node, p) => node
        ? `${node.id} · ${node.kind}${node.displayName ? ` · ${node.displayName}` : ''} · ${point(p)}${node.off > 1 ? ` · узел в ${node.off.toFixed(0)} ед от линии` : ''}`
        : `узел не найден · ${point(p)}`;
    return [
        `${labelOf(context.layer)} · отрезок ${index + 1} из ${Math.max(0, polyline.length - 1)} · ${length.toFixed(1)} м`,
        `из ${side(a, polyline[index])}`,
        `в ${side(b, polyline[index + 1])}`,
    ];
}

function describeElement(context, pick) {
    const { graph } = context;
    const out = [];
    const where = pick.box
        ? `(${(pick.box.x + pick.box.width / 2).toFixed(0)}, ${(pick.box.y + pick.box.height / 2).toFixed(0)})`
        : `(${pick.at[0].toFixed(0)}, ${pick.at[1].toFixed(0)})`;
    out.push(`${labelOf(context.layer)} · ${pick.id || 'без id'} · ${pick.tag}${pick.layer ? ` · слой ${pick.layer}` : ''}`);
    if (pick.box) {
        const m = scaleOf(graph);
        out.push(`центр ${where} · ${(pick.box.width / m).toFixed(1)} × ${(pick.box.height / m).toFixed(1)} м`);
    } else {
        out.push(`точка ${where}`);
    }

    const node = graph?.nodes.find(n => n.id === pick.id)
        ?? (pick.box ? nodeAt(graph, [pick.box.x + pick.box.width / 2, pick.box.y + pick.box.height / 2]) : null);
    if (node) {
        const own = node.off !== undefined && node.off > 1 ? `ближайший узел (в ${node.off.toFixed(0)} ед)` : 'узел';
        out.push(`${own}: ${node.id} · ${node.kind} · (${node.x.toFixed(0)}, ${node.y.toFixed(0)})`);
        const links = (graph?.edges || [])
            .filter(e => e.a === node.id || e.b === node.id)
            .map(e => `${e.a === node.id ? e.b : e.a} ${e.lengthM.toFixed(1)} м`);
        out.push(links.length ? `рёбра: ${links.join(', ')}` : 'рёбер нет — узел вне сети');
    }
    return out;
}

function copy(text) {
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

// ---- Поле ввода с автоподсказками ----

function createSearchInput({ kind, placeholder, value, onPick, onClear }) {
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
    const root = el('div.nav-search-row', { dataset: { kind } }, marker, input, clearBtn, suggestions);

    let pickGuard = false;
    const debounced = debounce(async (q) => {
        if (!q || q.length < 1) {
            suggestions.replaceChildren();
            return;
        }
        try {
            const results = await api.navigation.search(q);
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
                    el('span.nav-suggestion-meta', null, `${buildingShortNames[r.building] || r.building.toUpperCase()}, ${r.floor} ${t('navFloor')}`),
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
    const copyBtn = iconButton({
        label: t('navCopyLink'),
        title: t('navCopyLink'),
        glyph: '🔗',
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
    });

    const qrBtn = iconButton({
        label: t('navShareQr'),
        title: t('navShareQr'),
        glyph: icons.qrCode(),
        onClick: () => {
            const { from, to } = getState();
            if (!from || !to) return;
            openQrSheet({ from, to, caption: routeCaption(getState()) });
        },
    });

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
    const short = buildingShortNames[b] || b.toUpperCase();
    return `${short}, ${f} ${t('navFloor')}`;
}

function layerSvgUrl(layer) {
    if (layer === 'campus') return '/assets/floors/_campus.svg';
    const [b, f] = layer.split(':');
    return `/assets/floors/${b}/${f}.svg`;
}
