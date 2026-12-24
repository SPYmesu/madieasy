/**
 * Рендерит SVG-план этажа в контейнере и накладывает поверх него
 * полилинию маршрута. Поддерживает зум колесом и панорамирование
 * перетаскиванием — без сторонних библиотек.
 *
 *   const renderer = createFloorRenderer(container);
 *   await renderer.show({
 *       svgUrl: '/assets/floors/glk/1.svg',
 *       parts: [[[400, 720], [380, 530], [100, 200]]],
 *       highlight: { from: 'main-entrance-glk', to: 'room-403-glk' },
 *   });
 *
 * Все координаты — в системе viewBox того SVG, который грузится:
 * фронту не нужно знать ничего про pxPerMeter, он просто рисует то,
 * что прислал сервер для слоя. Маршрут может уйти с этажа и вернуться
 * на него: тогда частей несколько и рисуются они раздельно.
 */

const SVG_NS = 'http://www.w3.org/2000/svg';

const ZOOM_MIN = 0.5;
const ZOOM_MAX = 6;
const ZOOM_STEP = 0.0015; // чувствительность колеса
const TAP_SLOP = 6; // сдвиг в px, до которого жест ещё считается тапом

export function createFloorRenderer(container) {
    container.classList.add('floor-renderer');

    let viewport = null; // обёртка <g>, к которой применяем transform
    let scale = 1;
    let tx = 0;
    let ty = 0;
    let dragging = null; // {pointerId, startX, startY, startTx, startTy} — pan одним пальцем
    const pointers = new Map(); // pointerId -> {x, y} — для pinch-зума
    let pinch = null; // {startDist, startScale, startTx, startTy, centerSvg:{x,y}, worldCenter:{x,y}}
    let picker = null; // колбэк режима разбора: во что ткнули
    let tapper = null; // колбэк обычного режима: кабинет или точка под пальцем
    let markers = []; // значки полезных точек — держат размер на экране при зуме
    let picked = null; // выбранный тапом кабинет
    let segments = []; // отрезки маршрута, по одному на ребро

    /**
     * `fit` — отступы в px от краёв контейнера (там лежат подписи и
     * кнопки поверх карты): карта сразу приближается к маршруту этажа.
     */
    let showSeq = 0;

    async function show({ svgUrl, parts = [], altParts = null, highlight, debug = false, onPick = null, onTap = null, pois = [], fit = null }) {
        // Два быстрых тапа по этажам: медленный ответ первого не должен затереть второй.
        const seq = ++showSeq;
        const text = await fetch(svgUrl).then(r => {
            if (!r.ok) throw new Error(`SVG ${svgUrl}: ${r.status}`);
            return r.text();
        }).catch(e => {
            // Ошибка устаревшего показа не должна стереть карту нового.
            if (seq !== showSeq) return null;
            throw e;
        });
        if (seq !== showSeq) return;
        container.innerHTML = text;
        // Жесты прошлого плана: потерянный pointerup оставил бы «призрачный» палец и pinch.
        pointers.clear();
        dragging = null;
        pinch = null;
        const svg = container.querySelector('svg');
        if (!svg) throw new Error(`в ${svgUrl} нет корневого <svg>`);
        picker = onPick;
        tapper = onPick ? null : onTap;
        segments = [];
        picked = null;
        parts = parts.filter(part => part?.length >= 2);
        const polyline = parts.flat();


        // Заворачиваем оригинальное содержимое в <g class="viewport">,
        // чтобы все pan/zoom-преобразования жили на одном элементе и
        // не зависели от того, как именно структурирован документ.
        viewport = document.createElementNS(SVG_NS, 'g');
        viewport.classList.add('viewport');
        while (svg.firstChild) viewport.appendChild(svg.firstChild);
        svg.appendChild(viewport);

        // Подсветка узлов: ищем элементы по id и помечаем CSS-классами.
        // Стиль задаёт SVG через styles/screens.css.
        if (highlight?.from) markNode(svg, highlight.from, 'nav-from');
        if (highlight?.to)   markNode(svg, highlight.to, 'nav-to');

        // Полилиния маршрута. Рисуем поверх всего — в самом конце viewport-а.
        // Цвет, толщина, dasharray и анимация — всё в CSS-классе .nav-polyline
        // (см. webapp/styles/screens.css). vector-effect нужен, чтобы линия не
        // утолщалась/утончалась при зуме. Второй вариант маршрута (лифтом
        // или лестницей) — серой линией под основной.
        for (const [lines, cls] of [[altParts, 'nav-polyline-alt'], [parts, 'nav-polyline-casing'], [parts, 'nav-polyline']]) {
            const d = (lines ?? []).filter(line => line?.length >= 2).map(toPathData).join(' ');
            if (!d) continue;
            const path = document.createElementNS(SVG_NS, 'path');
            path.setAttribute('class', cls);
            path.setAttribute('d', d);
            path.setAttribute('fill', 'none');
            path.setAttribute('vector-effect', 'non-scaling-stroke');
            viewport.appendChild(path);
        }
        // Начало и конец участка — точки постоянного размера при любом
        // зуме: отрезок нулевой длины с круглым концом толщиной в диаметр.
        if (polyline?.length >= 2) {
            const dot = (p, cls) => {
                const path = document.createElementNS(SVG_NS, 'path');
                path.setAttribute('class', cls);
                path.setAttribute('d', `M${p[0]},${p[1]}h0`);
                path.setAttribute('vector-effect', 'non-scaling-stroke');
                viewport.appendChild(path);
            };
            dot(polyline[0], 'nav-start');
            dot(polyline[0], 'nav-start-in');
            dot(polyline.at(-1), 'nav-end');
            dot(polyline.at(-1), 'nav-end-in');
        }

        // Полезные точки — кружок со значком поверх линии: у цели виден значок,
        // а не точка конца. Размер задан в пикселях экрана, applyTransform
        // пересчитывает масштаб значка при каждом зуме.
        markers = pois.map(poi => {
            const g = document.createElementNS(SVG_NS, 'g');
            g.setAttribute('class', 'nav-poi');
            g.dataset.poiId = poi.id;
            g.dataset.x = poi.x;
            g.dataset.y = poi.y;
            const circle = document.createElementNS(SVG_NS, 'circle');
            circle.setAttribute('r', '13');
            const icon = poi.icon;
            for (const [k, v] of Object.entries({ x: -9, y: -9, width: 18, height: 18 })) icon.setAttribute(k, v);
            g.append(circle, icon);
            viewport.appendChild(g);
            return g;
        });

        // Режим разбора: показываем сеть коридоров (в плане она лежит
        // скрытым слоем) и раскладываем маршрут на отдельные отрезки,
        // чтобы по каждому можно было ткнуть.
        container.classList.toggle('is-debug', !!debug);
        if (debug) {
            const layer = svg.querySelector('#nav-layer');
            if (layer) layer.removeAttribute('style');
            addSegments(polyline);
        }

        scale = 1;
        tx = 0;
        ty = 0;
        applyTransform();
        if (fit && polyline?.length >= 2) fitTo(polyline, fit);
        drawIn(viewport.querySelectorAll('.nav-polyline, .nav-polyline-casing'));
        bindPanZoom(svg);
        // Экран мог ещё не встать в документ — размер значков пересчитаем после раскладки.
        if (markers.length) requestAnimationFrame(applyTransform);
    }

    /**
     * Линия маршрута прорисовывается от начала. Штрих считаем в пикселях
     * экрана (у линии non-scaling-stroke), а после анимации снимаем: при
     * зуме длина на экране меняется, и штрих обрезал бы линию.
     */
    function drawIn(paths) {
        if (matchMedia('(prefers-reduced-motion: reduce)').matches) return;
        for (const path of paths) {
            const length = path.getTotalLength() * (path.getScreenCTM()?.a || 1) + 2;
            path.style.strokeDasharray = `${length} ${length}`;
            path.style.strokeDashoffset = String(length);
            path.getBoundingClientRect();
            path.style.transition = 'stroke-dashoffset 900ms cubic-bezier(.2, 0, 0, 1)';
            path.style.strokeDashoffset = '0';
            path.addEventListener('transitionend', () => {
                path.style.transition = '';
                path.style.strokeDasharray = '';
                path.style.strokeDashoffset = '';
            }, { once: true });
        }
    }

    /** Приближает карту так, чтобы `points` заняли видимую часть с отступами `pad`. */
    function fitTo(points, pad) {
        const r = container.getBoundingClientRect();
        if (!r.width || !r.height) return;
        const a = clientToSvg(r.left + pad.left, r.top + pad.top);
        const b = clientToSvg(r.right - pad.right, r.bottom - pad.bottom);
        const xs = points.map(p => p[0]);
        const ys = points.map(p => p[1]);
        const [minX, maxX, minY, maxY] = [Math.min(...xs), Math.max(...xs), Math.min(...ys), Math.max(...ys)];
        // Короткий участок не раздуваем: хотя бы 15 м плана по каждой стороне.
        const w = Math.max(maxX - minX, 150);
        const h = Math.max(maxY - minY, 150);
        scale = clamp(Math.min((b.x - a.x) / w, (b.y - a.y) / h), 1, ZOOM_MAX);
        tx = (a.x + b.x) / 2 - ((minX + maxX) / 2) * scale;
        ty = (a.y + b.y) / 2 - ((minY + maxY) / 2) * scale;
        applyTransform();
    }

    /**
     * Поверх маршрута кладём по отрезку на каждое ребро: видимый —
     * для подсветки выбранного, и толстый прозрачный — чтобы попадать
     * пальцем.
     */
    function addSegments(polyline) {
        if (!polyline || polyline.length < 2) return;
        const group = document.createElementNS(SVG_NS, 'g');
        group.setAttribute('class', 'nav-segments');
        for (let i = 0; i + 1 < polyline.length; i++) {
            const [ax, ay] = polyline[i];
            const [bx, by] = polyline[i + 1];
            const d = `M${ax},${ay} L${bx},${by}`;
            const hit = document.createElementNS(SVG_NS, 'path');
            hit.setAttribute('class', 'nav-seg-hit');
            hit.setAttribute('d', d);
            hit.setAttribute('fill', 'none');
            hit.dataset.index = String(i);
            const line = document.createElementNS(SVG_NS, 'path');
            line.setAttribute('class', 'nav-seg');
            line.setAttribute('d', d);
            line.setAttribute('fill', 'none');
            line.setAttribute('vector-effect', 'non-scaling-stroke');
            group.append(line, hit);
            segments.push({ line, hit, index: i });
        }
        viewport.appendChild(group);
    }

    /** Подсвечивает отрезок маршрута; `null` снимает выделение. */
    function selectSegment(index) {

        for (const s of segments) s.line.classList.toggle('is-selected', s.index === index);
    }

    function markNode(svg, nodeId, klass) {
        // В id графа бывает «:», без эскейпа селектор невалиден.
        const el = svg.querySelector(`#${CSS.escape(nodeId)}`);
        if (!el) return;
        el.classList.add(klass);
    }

    function toPathData(points) {
        const ROUND_R = 14; // радиус скругления углов маршрута, px
        const f = (n) => n.toFixed(2);
        if (points.length === 0) return '';
        if (points.length === 1) return `M${f(points[0][0])},${f(points[0][1])}`;
        if (points.length === 2) {
            const [a, b] = points;
            return `M${f(a[0])},${f(a[1])} L${f(b[0])},${f(b[1])}`;
        }
        let d = `M${f(points[0][0])},${f(points[0][1])} `;
        for (let i = 1; i < points.length - 1; i++) {
            const [px, py] = points[i - 1];
            const [cx, cy] = points[i];
            const [nx, ny] = points[i + 1];
            const dPrev = Math.hypot(cx - px, cy - py);
            const dNext = Math.hypot(nx - cx, ny - cy);
            if (dPrev < 0.01 || dNext < 0.01) {
                d += `L${f(cx)},${f(cy)} `;
                continue;
            }
            const r1 = Math.min(ROUND_R, dPrev / 2);
            const r2 = Math.min(ROUND_R, dNext / 2);
            const ex = cx - (cx - px) * r1 / dPrev;
            const ey = cy - (cy - py) * r1 / dPrev;
            const xx = cx + (nx - cx) * r2 / dNext;
            const xy = cy + (ny - cy) * r2 / dNext;
            d += `L${f(ex)},${f(ey)} Q${f(cx)},${f(cy)} ${f(xx)},${f(xy)} `;
        }
        const last = points[points.length - 1];
        d += `L${f(last[0])},${f(last[1])}`;
        return d.trim();
    }

    function applyTransform() {
        if (!viewport) return;
        viewport.setAttribute('transform', `translate(${tx} ${ty}) scale(${scale})`);
        if (!markers.length) return;
        // Пикселей экрана в единице плана: viewBox корня, умноженный на зум.
        const unit = (container.querySelector('svg')?.getScreenCTM()?.a || 1) * scale;
        for (const g of markers) g.setAttribute('transform', `translate(${g.dataset.x} ${g.dataset.y}) scale(${1 / unit})`);
    }

    /** Подсвечивает выбранный кабинет (null — снять подсветку). */
    function setPicked(id) {
        picked?.classList.remove('nav-picked');
        picked = id ? container.querySelector(`#${CSS.escape(id)}`) : null;
        picked?.classList.add('nav-picked');
    }

    function bindPanZoom(svg) {
        svg.addEventListener('wheel', onWheel, { passive: false });
        svg.addEventListener('pointerdown', onPointerDown);
        svg.addEventListener('pointermove', onPointerMove);
        svg.addEventListener('pointerup', onPointerUp);
        svg.addEventListener('pointercancel', onPointerUp);
    }

    function onWheel(e) {
        e.preventDefault();
        const factor = Math.exp(-e.deltaY * ZOOM_STEP);
        const newScale = clamp(scale * factor, ZOOM_MIN, ZOOM_MAX);
        // Зум вокруг точки курсора: до зума мировые координаты под
        // курсором — (cx - tx)/scale; после зума они должны быть
        // теми же — отсюда новые tx/ty.
        const pt = svgPoint(e);
        const wx = (pt.x - tx) / scale;
        const wy = (pt.y - ty) / scale;
        scale = newScale;
        tx = pt.x - wx * scale;
        ty = pt.y - wy * scale;
        applyTransform();
    }

    function onPointerDown(e) {
        if (e.button != null && e.button !== 0 && e.pointerType === 'mouse') return;
        e.target.setPointerCapture?.(e.pointerId);
        pointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
        if (pointers.size === 1) {
            dragging = {
                pointerId: e.pointerId,
                startX: e.clientX,
                startY: e.clientY,
                startTx: tx,
                startTy: ty,
            };
            pinch = null;
        } else if (pointers.size === 2) {
            // Появился второй палец — отменяем pan и считаем pinch.
            dragging = null;
            startPinch();
        }
    }

    function onPointerMove(e) {
        if (!pointers.has(e.pointerId)) return;
        pointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
        if (pinch && pointers.size === 2) {
            updatePinch();
        } else if (dragging && e.pointerId === dragging.pointerId) {
            // Сдвиг пальца — в единицах плана: на телефоне единица плана
            // много меньше пикселя, и схема отставала бы от пальца.
            const from = clientToSvg(dragging.startX, dragging.startY);
            const to = clientToSvg(e.clientX, e.clientY);
            tx = dragging.startTx + (to.x - from.x);
            ty = dragging.startTy + (to.y - from.y);
            applyTransform();
        }
    }

    function onPointerUp(e) {
        // Тап или конец перетаскивания? Считаем тапом, если палец почти
        // не сдвинулся: иначе каждый pan заканчивался бы выбором.
        if ((picker || tapper) && dragging && e.pointerId === dragging.pointerId && pointers.size === 1) {
            const moved = Math.hypot(e.clientX - dragging.startX, e.clientY - dragging.startY);
            if (moved < TAP_SLOP) (picker ? pick(e) : tap(e));
        }
        pointers.delete(e.pointerId);
        if (pinch && pointers.size < 2) {
            pinch = null;
            // Если остался один палец — начинаем pan с этого момента.
            const remaining = pointers.entries().next().value;
            if (remaining) {
                const [pointerId, p] = remaining;
                dragging = { pointerId, startX: p.x, startY: p.y, startTx: tx, startTy: ty };
            }
        }
        if (dragging && e.pointerId === dragging.pointerId) {
            dragging = null;
        }
    }

    function startPinch() {
        const [p1, p2] = [...pointers.values()];
        const startDist = Math.hypot(p1.x - p2.x, p1.y - p2.y);
        if (startDist < 1) return;
        const center = { x: (p1.x + p2.x) / 2, y: (p1.y + p2.y) / 2 };
        const centerSvg = clientToSvg(center.x, center.y);
        const worldCenter = {
            x: (centerSvg.x - tx) / scale,
            y: (centerSvg.y - ty) / scale,
        };
        pinch = { startDist, startScale: scale, startTx: tx, startTy: ty, worldCenter };
    }

    function updatePinch() {
        const [p1, p2] = [...pointers.values()];
        const dist = Math.hypot(p1.x - p2.x, p1.y - p2.y);
        if (dist < 1) return;
        const newScale = clamp(pinch.startScale * (dist / pinch.startDist), ZOOM_MIN, ZOOM_MAX);
        const center = { x: (p1.x + p2.x) / 2, y: (p1.y + p2.y) / 2 };
        const centerSvg = clientToSvg(center.x, center.y);
        scale = newScale;
        // Сохраняем точку, которая была под центром pinch'а, на месте.
        tx = centerSvg.x - pinch.worldCenter.x * scale;
        ty = centerSvg.y - pinch.worldCenter.y * scale;
        applyTransform();
    }

    /**
     * Из всех элементов под пальцем берём самый содержательный: узел
     * или кабинет, а не контур этажа, который лежит поверх и накрывает
     * собой всё. При прочих равных — самый мелкий: он и есть тот, во
     * что целились.
     */
    function mostSpecific(under) {
        const area = (n) => {
            try {
                const b = n.getBBox();
                return b.width * b.height;
            } catch {
                return Infinity;
            }
        };
        const rank = (n) => {
            const id = n.dataset?.nodeId || n.getAttribute?.('id') || '';
            if (/^(room|elev|stairs|main-entrance|corr)/.test(id)) return 0;
            if (id) return 1;
            return 2;
        };
        return under
            .filter(n => n.tagName && n.tagName.toLowerCase() !== 'svg')
            .map(n => (n.getAttribute?.('id') ? n : n.closest?.('[id]') || n))
            .sort((a, b) => rank(a) - rank(b) || area(a) - area(b))[0];
    }

    /**
     * Разбирает, во что ткнули: в отрезок маршрута или в элемент плана.
     */
    function pick(e) {
        const under = document.elementsFromPoint(e.clientX, e.clientY).filter(n => container.contains(n));
        if (!under.length) return;
        const hit = under.find(n => n.classList?.contains('nav-seg-hit'));
        if (hit) {
            const index = Number(hit.dataset.index);
            selectSegment(index);
            picker({ kind: 'segment', index });
            return;
        }
        const el = mostSpecific(under);
        if (!el) return;
        const point = clientToSvg(e.clientX, e.clientY);
        let box = null;
        try {
            const b = el.getBBox();
            box = { x: b.x, y: b.y, width: b.width, height: b.height };
        } catch {
            box = null;
        }
        selectSegment(null);
        picker({
            kind: 'element',
            id: el.dataset.nodeId || el.getAttribute('id') || null,
            tag: el.tagName.toLowerCase(),
            layer: el.closest('g[inkscape\\:label]')?.getAttribute('inkscape:label') || null,
            box,
            at: [point.x, point.y],
        });
    }

    /**
     * Обычный тап: значок точки или кабинет (`room-*` в слое кабинетов;
     * метки дверей `*-ent` — не кабинеты). Мимо — `onTap(null, …)`.
     */
    function tap(e) {
        const under = document.elementsFromPoint(e.clientX, e.clientY).filter(n => container.contains(n));
        let id = null;
        for (const n of under) {
            const poi = n.closest?.('[data-poi-id]');
            const room = n.closest?.('#layer-rooms [id^="room-"]');
            id = poi?.dataset.poiId || (room && !/-ent$/.test(room.id) ? room.id : null);
            if (id) break;
        }
        tapper(id, { clientX: e.clientX, clientY: e.clientY });
    }

    function clientToSvg(clientX, clientY) {
        const svg = container.querySelector('svg');
        if (!svg) return { x: clientX, y: clientY };
        const pt = svg.createSVGPoint();
        pt.x = clientX;
        pt.y = clientY;
        const ctm = svg.getScreenCTM();
        if (!ctm) return { x: clientX, y: clientY };
        const p = pt.matrixTransform(ctm.inverse());
        return { x: p.x, y: p.y };
    }

    function svgPoint(e) {
        return clientToSvg(e.clientX, e.clientY);
    }

    return { show, selectSegment, setPicked };
}

function clamp(v, min, max) { return Math.max(min, Math.min(max, v)); }
