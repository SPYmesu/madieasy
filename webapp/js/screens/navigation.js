import { el, emptyState, copyText, hasOwnChrome } from '../components.js';
import { isTabRoot } from '../tab-bar.js';
import { api, ApiError } from '../api.js';
import { t } from '../i18n.js';
import { back, navigate, replaceHash } from '../router.js';
import { appState } from '../main.js';
import { createFloorRenderer } from '../floor-renderer.js';
import { event as analyticsEvent, mayLogInput } from '../analytics.js';
import { icons } from '../icons.js';
import { openQrSheet } from '../qr-sheet.js';
import { layerOf, routeLegs } from '../nav-route.js';
import { renderNavHome, rememberRoute } from './nav-home.js';
import { openRoomSheet } from '../room-sheet.js';
import { DEFAULT_NAV_FROM } from '../nav-helpers.js';

// Короткие имена корпусов приходят с сервера (shortName в nav-data/buildings.json);
// зашитые — только пока каталог не загрузился.
const buildingShortNames = { glk: 'ГК', nk: 'НК', lab: 'Лаб' };
let buildingsRequest = null;

/** Каталог корпусов с этажами; один запрос на сессию, неудачный повторится. */
export function loadBuildings() {
    if (!buildingsRequest) {
        buildingsRequest = api.navigation.buildings()
            .then(list => {
                if (!Array.isArray(list)) throw new Error('нет каталога корпусов');
                for (const b of list) buildingShortNames[b.id] = b.shortName;
                return list;
            })
            .catch(err => {
                buildingsRequest = null;
                throw err;
            });
    }
    return buildingsRequest;
}

export const buildingShortName = (id) => buildingShortNames[id] || String(id || '').toUpperCase();

/** Значок полезной точки по категории (`PoiCategory` на сервере). */
const POI_ICONS = {
    food: icons.msFastfood,
    coffee: icons.msLocalCafe,
    atm: icons.msLocalAtm,
    'wc-m': icons.msMan,
    'wc-f': icons.msWoman,
    canteen: icons.msRestaurant,
    coworking: icons.msGroups,
    wardrobe: icons.msCheckroom,
    library: icons.msLocalLibrary,
};
export const poiIcon = (category) => POI_ICONS[category]();
let poisRequest = null;

/** Все полезные точки; список грузится раз за сессию. */
export function loadPois() {
    poisRequest ??= api.navigation.pois()
        .then(all => (Array.isArray(all) ? all : []))
        .catch(() => { poisRequest = null; return []; });
    return poisRequest;
}

/**
 * Имя точки без корпуса и этажа, когда они и так стоят рядом:
 * «Гардероб (ГК, 1 этаж)» → «Гардероб», «Библиотека (ЛК, 3 этаж, 302л)» → «Библиотека (302л)».
 */
export function shortPointName(name, where) {
    return name.replace(` (${where})`, '').replace(`(${where}, `, '(');
}

/**
 * Подразделение и кто сидит в кабинете: «Кафедра АСУ · Остроух А. В. · Зав. кафедрой».
 * Больше двух человек (отделы, бухгалтерия) – «ещё N», остальное в «Подробнее».
 */
function whoIsHere({ unit, occupants = [] }) {
    const people = occupants.slice(0, 2).map(o => [initials(o.name), o.role].filter(Boolean).join(' · '));
    // Человек на строке подразделения, только если он из него: иначе читается как его сотрудник.
    const lines = unit ? [[shortUnit(unit), unit === occupants[0]?.unit ? people.shift() : null].filter(Boolean).join(' · ')] : [];
    lines.push(...people);
    if (occupants.length > 2) lines.push(t('navMorePeople', { n: occupants.length - 2 }));
    return lines;
}

/** «Остроух Андрей Владимирович» → «Остроух А. В.»; уже короткое имя не трогаем. */
function initials(name) {
    const [surname, ...rest] = name.trim().split(/\s+/);
    return rest.length === 2 && !name.includes('.') ? `${surname} ${rest.map(w => `${w[0]}.`).join(' ')}` : name;
}

/**
 * Длинное название кафедры – по первым буквам, как его и говорят:
 * «Кафедра «Автоматизированные системы управления»» → «Кафедра АСУ».
 * Из одного-двух слов оставляем целиком: «Автомобили» в «А» не узнать.
 */
function shortUnit(unit) {
    return unit.replace(/«([^»]+)»/, (whole, name) => {
        const words = name.split(/[\s,-]+/).filter(w => w.length > 1);
        return words.length >= 3 ? words.map(w => w[0].toUpperCase()).join('') : whole;
    });
}

/** Полезные точки слоя со значками. */
function poisOf(layer) {
    const [building, floor] = layer.split(':');
    return loadPois().then(all => all
        .filter(p => p.building === building && String(p.floor) === floor && POI_ICONS[p.category])
        .map(p => ({ ...p, icon: POI_ICONS[p.category]() })));
}

/** Кабинет или точка по id — имя для подсказки над планом; ответы держим до перезагрузки. */
const pointCache = new Map();
function pointInfo(id) {
    if (!pointCache.has(id)) {
        pointCache.set(id, api.navigation.search(id, 1)
            .then(found => (found[0]?.id === id ? found[0] : null))
            .catch(() => { pointCache.delete(id); return null; }));
    }
    return pointCache.get(id);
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
 * `#/nav` — навигатор: без `to` главный экран (поиск, недавние, корпуса),
 * с `building` — планы корпуса по этажам, с `to` — маршрут.
 */
export async function renderNavigation(params) {
    // Навигация ещё не готова на бэкенде — экран недоступен. Уводим на
    // корень (там решится расписание/выбор группы).
    if (!appState.navAvailable.get()) {
        navigate('#/');
        return el('div');
    }
    loadBuildings().catch(() => {});
    if (params.to) return renderRoute(params);
    if (params.building) return renderBuilding(params);
    return renderNavHome(params);
}

/** Стрелка «назад» в своей шапке: не на корне вкладки и не под нативной шапкой. */
function backButton() {
    if (!hasOwnChrome() || isTabRoot()) return null;
    return el('button.icon-btn.route-back', { type: 'button', onClick: back, 'aria-label': t('navBack') }, icons.msArrowBack());
}

/**
 * Карта на весь экран: план слоя, его название слева сверху и колонка
 * слоёв справа. `layers` — ключи слоёв в порядке показа, `railHead` —
 * узел над слоями в той же колонке (переключатель корпусов на планах).
 */
function createMap({ onSelect, floorsOnly = false, railHead = null }) {
    const canvas = el('div.nav-canvas-full');
    const name = el('div.nav-layer-name');
    const steps = el('div.nav-rail-steps');
    const rail = el('div.nav-rail', { role: 'group', 'aria-label': t('navFloors') }, railHead, steps);
    const popup = el('div.nav-point-popup');
    popup.hidden = true;
    const root = el('div.nav-map', null, canvas, name, rail, popup);
    let layers = [];
    // Любое касание карты (сдвиг, зум, тап мимо) закрывает подсказку.
    canvas.addEventListener('pointerdown', () => hidePopup());

    function setLayers(list) {
        layers = list;
        steps.replaceChildren(...list.map((layer, i) => {
            const [building, floor] = layer.split(':');
            return el('button.nav-rail-btn', {
                type: 'button',
                'aria-label': layerLabel(layer),
                'aria-pressed': 'false',
                onClick: () => onSelect(i),
            }, floor ?? '', floorsOnly ? null : el('small', null, layer === 'campus' ? t('navCampus') : buildingShortName(building)));
        }));
        rail.hidden = list.length < 2 && !railHead;
    }

    function setActive(i) {
        name.textContent = layers[i] ? layerLabel(layers[i]) : '';
        name.hidden = !layers[i];
        [...steps.children].forEach((btn, j) => btn.setAttribute('aria-pressed', String(i === j)));
    }

    function clear() {
        setLayers([]);
        setActive(-1);
        hidePopup();
    }

    let onHide = null;
    function hidePopup() {
        if (popup.hidden) return;
        popup.hidden = true;
        onHide?.();
    }

    /**
     * Подсказка над кабинетом или точкой: имя, этаж и кнопки «Отсюда»,
     * «Сюда», у кабинета ещё «Подробнее». Ставится над местом касания и
     * не вылезает за края карты.
     */
    function showPopup({ at, point, onFrom, onTo, onMore, onClose }) {
        hidePopup();
        onHide = onClose;
        const btn = (label, fn, cls) => el(`button.btn.${cls}`, { type: 'button', onClick: () => { hidePopup(); fn(); } }, label);
        // Как у кабинетов: имя, под ним корпус и этаж. У именных помещений
        // этаж уже в названии («Актовый зал (ГК, 3 этаж)») — его оттуда убираем.
        const where = layerLabel(`${point.building}:${point.floor}`);
        const kindKey = `roomKind_${point.kind}`;
        const kindLabel = point.kind && t(kindKey) !== kindKey ? t(kindKey) : '';
        popup.replaceChildren(
            el('b', null, shortPointName(point.displayName, where)),
            el('small', null, where),
            // Тип – из room-types.json, незнакомый код не показываем; подразделение и кто здесь сидит – whoIsHere.
            // replaceChildren пишет null текстом «null» – пустые строки раскрываем в ничто.
            ...(kindLabel ? [el('small', null, kindLabel)] : []),
            ...whoIsHere(point).map(line => el('small', null, line)),
            el('div.nav-point-acts', null,
                btn(t('navFromHere'), onFrom, 'btn-tonal'),
                btn(t('navToHere'), onTo, 'btn-primary'),
                onMore ? btn(t('navMore'), onMore, 'btn-text') : null,
            ),
        );
        popup.hidden = false;
        const box = root.getBoundingClientRect();
        const x = at.clientX - box.left;
        const y = at.clientY - box.top;
        const w = popup.offsetWidth;
        const h = popup.offsetHeight;
        const above = y - h - 14;
        popup.style.left = `${Math.max(8, Math.min(box.width - w - 8, x - w / 2))}px`;
        popup.style.top = `${above >= 8 ? above : Math.max(8, Math.min(box.height - h - 8, y + 14))}px`;
    }

    return { root, canvas, setLayers, setActive, clear, showPopup, hidePopup };
}

/** Какой по счёту заход на свой слой у шага `idx` (с нуля). */
function visitOf(legs, idx) {
    return legs.slice(0, idx).filter(leg => leg.layer === legs[idx].layer).length;
}

/** Экран маршрута `#/nav?from=…&to=…`. */
function renderRoute(params) {
    const debug = inspectEnabled(params);
    const state = {
        from: params.from || '',
        to: params.to || '',
        // Откуда запущен маршрут; без src – внешняя ссылка, QR или старая закладка.
        src: params.src || 'link',
        route: null,
        // Самый быстрый маршрут и, если есть, он же другим способом
        // (лифтом или лестницей). route — выбранный из них.
        variants: [],
        // Шаги маршрута: заходы на слои плана по порядку (routeLegs).
        legs: [],
        activeIdx: 0,
        // Сеть коридоров по слоям — тянется только в режиме разбора.
        graphs: new Map(),
    };

    const map = createMap({ onSelect: (i) => showLayer(i) });
    const canvas = map.canvas;
    const hintIcon = el('span.nav-hint-ic');
    const hintText = el('span.nav-hint-text');
    const hint = el('div.nav-hint', null, hintIcon, hintText);
    const variantsBox = el('div.nav-variants');
    const sheet = el('div.route-sheet', null, el('div.route-sheet-handle'), hint, variantsBox);

    const toMeta = el('small.route-point-meta');
    const fromInput = createSearchInput({
        kind: 'from',
        placeholder: t('navFromHint'),
        value: state.from,
        onPick: (query) => { state.from = query; state.src = 'search'; rebuild(); },
        onClear: () => { state.from = ''; fromInput.setValue(''); rebuild(); },
    });
    const toInput = createSearchInput({
        kind: 'to',
        placeholder: t('navToHint'),
        value: state.to,
        extra: toMeta,
        from: () => state.from,
        onPick: (query) => { state.to = query; state.src = 'search'; rebuild(); },
        onClear: () => { state.to = ''; toInput.setValue(''); rebuild(); },
    });

    function swapPoints() {
        const fromRow = fromInput.root;
        const toRow = toInput.root;
        const dy = toRow.offsetTop - fromRow.offsetTop;
        const duration = 240;

        const apply = () => {
            [state.from, state.to] = [state.to, state.from];
            state.src = 'swap';
            const fromDisplay = fromInput.value;
            fromInput.setValue(toInput.value);
            toInput.setValue(fromDisplay);
            toMeta.textContent = '';
            rebuild();
        };

        if (dy === 0 || matchMedia('(prefers-reduced-motion: reduce)').matches) {
            apply();
            return;
        }
        // Оба поля едут на чужое место, потом transform сбрасывается
        // одновременно с подменой значений — обмен без скачка.
        for (const [row, shift] of [[fromRow, dy], [toRow, -dy]]) {
            row.style.transition = `transform ${duration}ms cubic-bezier(.2,.7,.2,1)`;
            row.style.transform = `translateY(${shift}px)`;
        }
        setTimeout(() => {
            for (const row of [fromRow, toRow]) {
                row.style.transition = 'none';
                row.style.transform = '';
            }
            apply();
            requestAnimationFrame(() => {
                fromRow.style.transition = '';
                toRow.style.transition = '';
            });
        }, duration);
    }

    const top = el('div.route-top', null,
        backButton(),
        el('div.route-points', null, fromInput.root, toInput.root,
            el('button.icon-btn.route-swap', { type: 'button', onClick: swapPoints, 'aria-label': t('navSwap'), title: t('navSwap') }, icons.msSwapVert()),
        ),
        el('div.route-acts', null,
            el('button.icon-btn', { type: 'button', onClick: () => openShareSheet(state), 'aria-label': t('navShareTitle'), title: t('navShareTitle') }, icons.msShare()),
        ),
    );

    const inspector = debug ? createInspector({ onPickStep: (i) => renderer.selectSegment(i) }) : null;

    const screen = el('section.screen.nav-screen.nav-route', debug ? { class: 'is-debug' } : null,
        top,
        map.root,
        sheet,
        ...(inspector ? [inspector.root] : []),
    );

    const renderer = createFloorRenderer(canvas);

    function showLayer(idx) {
        state.activeIdx = idx;
        map.setActive(idx);
        const leg = state.legs[idx];
        if (!leg) return;
        const { layer } = leg;
        // Только текущий заход на слой: другие части маршрута на этом же
        // этаже – свои шаги, иначе карта вписывает их все и отдаляется.
        const parts = [leg.points];
        // Второй вариант показываем только там, где он идёт иначе: на этажах,
        // где лифт и лестница ведут одним путём, серая линия лишь дублировала
        // бы основную. Берём его заход на этот слой с тем же номером.
        const nth = visitOf(state.legs, idx);
        const other = state.variants.find(v => v !== state.route);
        const otherLine = other && routeLegs(other).filter(l => l.layer === layer)[nth]?.points;
        const altParts = otherLine && JSON.stringify(otherLine) !== JSON.stringify(leg.points) ? [otherLine] : null;
        const highlight = {};
        // Начало и цель – только на своих шагах: на другом заходе на тот же
        // этаж линия к ним не ведёт.
        const layers = state.legs.map(l => l.layer);
        if (layers.indexOf(layerOf(state.route.from)) === idx) highlight.from = state.route.from.id;
        if (layers.lastIndexOf(layerOf(state.route.to)) === idx) highlight.to = state.route.to.id;
        map.hidePopup();
        poisOf(layer).then(pois => renderer.show({
            svgUrl: layerSvgUrl(layer),
            parts,
            altParts,
            highlight,
            debug,
            onPick: inspector ? (pick) => inspector.show(pick) : null,
            onTap: (id, at) => onMapTap(map, renderer, id, at, {
                onFrom: (point) => { state.from = point.id; state.src = 'map'; fromInput.setValue(point.displayName); rebuild(); },
                onTo: (point) => { state.to = point.id; state.src = 'map'; toInput.setValue(point.displayName); rebuild(); },
            }),
            pois,
            fit: { top: 56, right: 72, bottom: 36, left: 20 },
        })).catch(err => {
            canvas.replaceChildren(emptyState({
                title: t('navFloorLoadFailed'),
                subtitle: err.message || '',
            }));
        });
        if (inspector) loadFloorGraph(layer).then(graph => inspector.setLayer({ layer, polyline: leg.points, graph }));
        showHint(idx);
    }

    /** Что делать на этом шаге; у проходного этажа – подсказка предыдущего. */
    function showHint(idx) {
        let found = null;
        for (let i = idx; i >= 0 && !found; i--) found = state.legs[i].hint;
        if (!found) {
            hint.hidden = true;
            return;
        }
        const params = { ...found.params };
        if (params.building) params.building = buildingShortName(params.building);
        hint.hidden = false;
        hintIcon.replaceChildren(found.kind === 'stairs' ? icons.msStairs() : found.kind === 'elevator' ? icons.msElevator() : icons.icFootprints());
        hintText.textContent = t(found.key, params);
        hintText.classList.remove('is-new');
        void hintText.offsetWidth;
        hintText.classList.add('is-new');
    }

    function showLoading() {
        sheet.classList.add('is-loading');
        hint.hidden = true;
        variantsBox.replaceChildren();
        canvas.replaceChildren();
        map.clear();
    }

    function showEmpty(message) {
        sheet.classList.remove('is-loading');
        hint.hidden = true;
        variantsBox.replaceChildren();
        map.clear();
        canvas.replaceChildren(emptyState({ title: message, subtitle: '' }));
    }

    let routeSeq = 0;
    let disposed = false;

    function rebuild() {
        // Номер берём до раннего выхода: очистка поля тоже отменяет ответ уже
        // летящего запроса, иначе он перерисовал бы маршрут поверх пустого экрана.
        const seq = ++routeSeq;
        if (!state.from || !state.to) {
            showEmpty(t('navFromHint') + ' · ' + t('navToHint'));
            return;
        }
        showLoading();
        // Обновляем hash чтобы пользователь мог поделиться этим маршрутом.
        replaceHash(`#/nav?from=${encodeURIComponent(state.from)}&to=${encodeURIComponent(state.to)}`);
        analyticsEvent('nav_route_requested', null, { navFrom: state.from, navTo: state.to, source: state.src });

        // Ответ устарел, если за это время запросили другой маршрут или ушли
        // с экрана: иначе он перетёр бы новый маршрут или адрес чужой вкладки.
        const stale = () => seq !== routeSeq || disposed;
        api.navigation.route(state.from, state.to, mayLogInput()).then(route => {
            if (stale()) return;
            sheet.classList.remove('is-loading');
            state.variants = route.alternative ? [route, route.alternative] : [route];
            applyRoute(route);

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
            // Этаж рядом с целью — если его нет в самом названии («Актовый зал (ГК, 3 этаж)»).
            const toLayer = layerLabel(layerOf(route.to));
            toMeta.textContent = route.to.displayName.includes(toLayer) ? '' : toLayer;
            replaceHash(`#/nav?from=${encodeURIComponent(state.from)}&to=${encodeURIComponent(state.to)}`);
            rememberRoute(route);
            if (state.legs.length > 0) {
                showLayer(0);
            } else {
                // Линии нет и тогда, когда «откуда» и «куда» – одно место: зал, где была прошлая пара.
                showEmpty(t(route.from.id === route.to.id ? 'navAlreadyHere' : 'navNoPath'));
            }
        }).catch(err => {
            if (stale()) return;
            analyticsEvent('nav_route_failed', null, { navFrom: state.from, navTo: state.to });
            const code = err instanceof ApiError ? err.code : 'http_error';
            const input = err instanceof ApiError ? err.details?.input : null;
            const msg = code === 'invalid_room'
                ? (input ? t('navRoomNotOnPlans', { room: input }) : t('navInvalidRoom'))
                : code === 'no_path' ? t('navNoPath')
                : code === 'room_closed' ? t('navRoomClosed')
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
        state.legs = routeLegs(route);
        map.setLayers(state.legs.map(leg => leg.layer));
        renderVariants();
    }

    /**
     * Без второго варианта — строка «время · длина». С ним — две плитки,
     * как в Яндекс.Картах: у выбранной время и длина, у другой — насколько
     * она дольше или быстрее.
     */
    function renderVariants() {
        const route = state.route;
        if (state.variants.length < 2) {
            variantsBox.replaceChildren(el('div.nav-route-meta', null,
                `~${route.etaMinutes} ${t('navMinutes')} · ${route.totalMeters} ${t('navMeters')}`));
            return;
        }
        variantsBox.replaceChildren(el('div.nav-variant-tiles', null, ...state.variants.map(variant => {
            const active = variant === route;
            const minutes = Math.max(1, Math.round(Math.abs(variant.etaSeconds - route.etaSeconds) / 60));
            const sub = active
                ? `~${variant.etaMinutes} ${t('navMinutes')} · ${variant.totalMeters} ${t('navMeters')}`
                : t(variant.etaSeconds >= route.etaSeconds ? 'navSlowerBy' : 'navFasterBy', { time: `${minutes} ${t('navMinutes')}` });
            return el('button.nav-variant', {
                type: 'button',
                'aria-pressed': String(active),
                onClick: () => { if (!active) selectVariant(variant); },
            },
                variant.vertical === 'elevator' ? icons.msElevator() : icons.msStairs(),
                el('span', null,
                    el('b', null, t(variant.vertical === 'elevator' ? 'navByElevator' : 'navByStairs')),
                    el('span', null, sub)),
            );
        })));
    }

    function selectVariant(variant) {
        const layer = state.legs[state.activeIdx]?.layer;
        const nth = layer ? visitOf(state.legs, state.activeIdx) : 0;
        applyRoute(variant);
        analyticsEvent('nav_route_variant_selected', null, {
            navFrom: variant.from.id,
            navTo: variant.to.id,
            navVertical: variant.vertical,
        });
        // Этаж, который сейчас открыт, остаётся, если новый маршрут через него идёт:
        // тот же по счёту заход на него, иначе первый.
        const same = state.legs.filter(leg => leg.layer === layer);
        showLayer(Math.max(0, state.legs.indexOf(same[nth] ?? same[0])));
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
        // Двор – отдельный граф без этажей: сервер отдаёт его как building=campus.
        const [building, floor] = layer === 'campus' ? ['campus', '0'] : layer.split(':');
        return api.navigation.graph(building, Number(floor))
            .then(graph => {
                state.graphs.set(layer, graph);
                return graph;
            })
            .catch(() => null);
    }

    rebuild();
    // Роутер зовёт dispose, когда снимает экран (router.js).
    screen.dispose = () => { disposed = true; };
    return screen;
}

/**
 * Тап по плану: над кабинетом или точкой — подсказка «Отсюда / Сюда /
 * Подробнее», мимо — подсказка закрывается. Выбранный кабинет подсвечен,
 * пока подсказка открыта.
 */
function onMapTap(map, renderer, id, at, { onFrom, onTo }) {
    if (!id) {
        map.hidePopup();
        return;
    }
    pointInfo(id).then(point => {
        if (!point) return;
        map.showPopup({
            at,
            point,
            onFrom: () => onFrom(point),
            onTo: () => onTo(point),
            // Подробности есть у кабинета; у туалета, автомата или точки во дворе — нечего.
            onMore: point.category || !point.building ? null : () => openRoomSheet({
                id: point.id,
                name: point.displayName,
                meta: layerLabel(`${point.building}:${point.floor}`),
                onFrom: () => onFrom(point),
                onTo: () => onTo(point),
            }),
            onClose: () => renderer.setPicked(null),
        });
        renderer.setPicked(id);
    });
}

/**
 * Планы корпуса по этажам `#/nav?building=glk&floor=1` — без маршрута.
 * Над этажами в колонке — корпуса: план соседнего открывается тут же.
 */
async function renderBuilding(params) {
    const buildingsHead = el('div.nav-rail-head');
    const map = createMap({ onSelect: (i) => show(i), floorsOnly: true, railHead: buildingsHead });
    const renderer = createFloorRenderer(map.canvas);
    const title = el('div.topbar-title-main');
    const screen = el('section.screen.nav-screen.nav-floors', null,
        hasOwnChrome()
            ? el('header.topbar', null, backButton(), el('div.topbar-title', null, title))
            : null,
        map.root,
    );
    let layers = [];
    let buildings = [];
    let showSeq = 0;

    function openBuilding(id, floor) {
        const building = buildings.find(b => b.id === id);
        if (!building) throw new Error(id);
        title.textContent = building.name;
        [...buildingsHead.children].forEach(btn => btn.setAttribute('aria-pressed', String(btn.dataset.id === id)));
        layers = building.floors.map(f => `${building.id}:${f.num}`);
        map.setLayers(layers);
        const wanted = layers.indexOf(`${building.id}:${floor ?? 1}`);
        show(wanted >= 0 ? wanted : 0);
    }

    function show(i) {
        map.setActive(i);
        // Пока грузятся точки, корпус или этаж могли сменить: ответ для прежнего не показываем.
        const seq = ++showSeq;
        const layer = layers[i];
        const [building, floor] = layer.split(':');
        replaceHash(`#/nav?building=${encodeURIComponent(building)}&floor=${floor}`);
        map.hidePopup();
        poisOf(layer).then(pois => seq === showSeq && renderer.show({
            svgUrl: layerSvgUrl(layer),
            pois,
            onTap: (id, at) => onMapTap(map, renderer, id, at, {
                onFrom: (point) => navigate(`#/nav?from=${encodeURIComponent(point.id)}&src=map`),
                onTo: (point) => navigate(`#/nav?from=${encodeURIComponent(DEFAULT_NAV_FROM)}&to=${encodeURIComponent(point.id)}&src=map`),
            }),
        })).catch(err => {
            if (seq !== showSeq) return;
            map.canvas.replaceChildren(emptyState({ title: t('navFloorLoadFailed'), subtitle: err.message || '' }));
        });
    }

    try {
        buildings = await loadBuildings();
        buildingsHead.replaceChildren(...buildings.map(b => el('button.nav-rail-btn.nav-rail-building', {
            type: 'button',
            dataset: { id: b.id },
            'aria-label': b.name,
            'aria-pressed': 'false',
            onClick: () => openBuilding(b.id),
        }, b.shortName)));
        openBuilding(params.building, params.floor);
    } catch {
        map.canvas.replaceChildren(emptyState({ title: t('navFloorLoadFailed'), subtitle: '' }));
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
        onClick: () => copyText(lines.join('\n')),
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


// ---- Поле ввода с автоподсказками ----

/**
 * Поле точки маршрута со списком подсказок. В поле — имя точки, в
 * `onPick` уходит её стабильный id. `icon` — значок вместо цветной точки,
 * `extra` — узел справа (этаж цели), `autofocus` — сразу поставить курсор,
 * `from` — текущая точка «откуда»: от неё сервер решает, предлагать ли
 * «Ближайший туалет» (туалеты ищутся только в своём корпусе).
 * `presets` — что показать в фокусе при пустом поле: функция, отдающая
 * промис точек в формате поиска (`meta` вместо корпуса и этажа — можно).
 */
export function createSearchInput({ kind, placeholder, value, onPick, onClear, icon, extra, autofocus, from, presets }) {
    const input = el('input.nav-search-input', {
        type: 'text',
        placeholder,
        value: value || '',
        autocomplete: 'off',
        spellcheck: 'false',
        'aria-label': placeholder,
    });
    const suggestions = el('div.nav-suggestions');
    const marker = icon ? el('span.nav-search-icon', null, icon) : el(`span.nav-search-marker.nav-search-marker-${kind}`);
    const clearBtn = el('button.nav-search-clear', {
        type: 'button',
        'aria-label': 'Очистить',
        title: 'Очистить',
        // mousedown, а не click: иначе поле теряет фокус раньше и кнопка прячется.
        onMousedown: (e) => { e.preventDefault(); onClear?.(); },
    }, '✕');
    const root = el('div.nav-search-row', { dataset: { kind } }, marker, input, extra, clearBtn, suggestions);

    let pickGuard = false;
    // Текст, который ввели, но ещё не выбрали: бросили – событие nav_search_abandoned.
    let typed = '';
    let shown = [];
    // Для какого запроса построен список: Enter берёт первую подсказку, только если она не от старого ввода.
    let shownFor = '';
    const slot = kind === 'from' ? 'navFrom' : 'navTo';
    const searchEvent = (name, extra) => analyticsEvent(name, null, { navQuery: typed, ...extra });
    // «Ближайший туалет» считается от точки «откуда» — сам он отправной точкой быть не может.
    const nearest = (r) => r.id.startsWith('nearest:');
    // У преподавателя: «сейчас пара · 403л» или «кафедра · 389а».
    const personMeta = (r) => `${r.personReason === 'now' ? t('navPersonNow') : (r.personNote || t('navPersonOffice'))} · ${r.canonicalName}`;
    const metaOf = (r) => r.meta ?? (r.person ? personMeta(r) : nearest(r) || !r.building ? null : layerLabel(`${r.building}:${r.floor}`));

    function showList(results, query = '') {
        shownFor = query;
        shown = results.filter(r => kind !== 'from' || !nearest(r));
        suggestions.replaceChildren(...shown.map((r, i) =>
            el('button.nav-suggestion', {
                type: 'button',
                onClick: (e) => {
                    e.preventDefault();
                    pickGuard = true;
                    searchEvent('nav_search_picked', {
                        [slot]: r.id, navRank: i + 1, count: shown.length,
                        source: !typed ? 'preset' : r.person ? 'teacher' : 'search',
                    });
                    typed = '';
                    // В поле показываем человеческое имя, а в state
                    // через onPick улетает стабильный id.
                    input.value = r.displayName;
                    suggestions.replaceChildren();
                    pick(r.id, r);
                },
            },
                el('span.nav-suggestion-name', null, r.person || r.displayName),
                metaOf(r) ? el('span.nav-suggestion-meta', null, metaOf(r)) : null,
            )));
    }

    // Список «по умолчанию» — только пока поле пустое и в фокусе: ответ мог прийти, когда уже печатают.
    function showPresets() {
        if (!presets) { shown = []; return suggestions.replaceChildren(); }
        presets().then(list => {
            if (!input.value.trim() && document.activeElement === input) showList(list);
        }).catch(() => {});
    }

    const debounced = debounce(async (q) => {
        if (!q || q.length < 1) {
            showPresets();
            return;
        }
        try {
            const found = await api.navigation.search(q, 10, from?.() || undefined);
            // Поле за это время очистили, дописали или покинули.
            if (input.value.trim() === q && document.activeElement === input) showList(found, q);
        } catch {
            suggestions.replaceChildren();
        }
    }, 200);
    input.addEventListener('focus', () => { if (!input.value.trim()) showPresets(); });

    function pick(id, point) {
        onPick(id, point);
        // Лёгкая задержка чтобы клик закрыл список без повторного раскрытия.
        setTimeout(() => { pickGuard = false; }, 50);
    }

    input.addEventListener('input', () => {
        if (pickGuard) return;
        typed = input.value.trim();
        debounced(typed);
    });
    input.addEventListener('keydown', (e) => {
        if (e.key === 'Enter') {
            e.preventDefault();
            const q = input.value.trim();
            // «Туалет», «буфет» сами по себе не адрес: берём первую подсказку к этому тексту, но только
            // «ближайший …» или точное имя. Остальное («тир» → 415) – догадка поиска, маршрут по ней не строим.
            const top = q && shownFor === q ? shown[0] : null;
            const sure = top && (nearest(top) || [top.displayName, top.canonicalName, top.person].some(n => n?.toLowerCase() === q.toLowerCase()));
            // Список могли закрыть Escape-ом: без кнопки идём по тексту, как без подсказки.
            const button = sure && suggestions.querySelector('.nav-suggestion');
            if (button) return button.click();
            suggestions.replaceChildren();
            if (q) {
                searchEvent('nav_search_picked', { [slot]: q, navRank: 0, count: shown.length, source: 'search' });
                typed = '';
                pick(q, null);
            }
        }
        if (e.key === 'Escape') {
            suggestions.replaceChildren();
            input.blur();
        }
    });
    input.addEventListener('blur', () => {
        // Закрываем список с задержкой — иначе click по suggestion не успевает.
        setTimeout(() => {
            suggestions.replaceChildren();
            if (typed) searchEvent('nav_search_abandoned', { count: shown.length, source: kind });
            typed = '';
        }, 150);
    });
    if (autofocus) queueMicrotask(() => input.focus());

    return {
        root,
        get value() { return input.value; },
        setValue(v) { input.value = v; },
        showPresets,
    };
}

function debounce(fn, ms) {
    let timer = null;
    return (...args) => {
        if (timer) clearTimeout(timer);
        timer = setTimeout(() => fn(...args), ms);
    };
}

// ---- «Поделиться» ----

/** Шторка «Поделиться маршрутом»: QR, ссылка, картинка кода. */
function openShareSheet(state) {
    const { from, to } = state;
    if (!from || !to) return;
    openQrSheet({ from, to, caption: routeCaption(state) });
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

// ---- Слои ----

export function layerLabel(layer) {
    const [b, f] = layer.split(':');
    // Точка во дворе приходит без корпуса и этажа (`:0`).
    if (layer === 'campus' || !b) return t('navCampus');
    return `${buildingShortName(b)}, ${f} ${t('navFloor')}`;
}

function layerSvgUrl(layer) {
    if (layer === 'campus') return '/assets/floors/_campus.svg';
    const [b, f] = layer.split(':');
    return `/assets/floors/${b}/${f}.svg`;
}
