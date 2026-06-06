/**
 * Рендерит SVG-план этажа в контейнере и накладывает поверх него
 * полилинию маршрута. Поддерживает зум колесом и панорамирование
 * перетаскиванием — без сторонних библиотек.
 *
 *   const renderer = createFloorRenderer(container);
 *   await renderer.show({
 *       svgUrl: '/assets/floors/glk/1.svg',
 *       polyline: [[400, 720], [380, 530], [100, 200]],
 *       highlight: { from: 'main-entrance-glk', to: 'room-403-glk' },
 *   });
 *
 * Все координаты — в системе viewBox того SVG, который грузится:
 * фронту не нужно знать ничего про pxPerMeter, он просто рисует то,
 * что прислал сервер в `polylineByFloor[layer]`.
 */

const SVG_NS = 'http://www.w3.org/2000/svg';

const ZOOM_MIN = 0.5;
const ZOOM_MAX = 6;
const ZOOM_STEP = 0.0015; // чувствительность колеса

export function createFloorRenderer(container) {
    container.classList.add('floor-renderer');

    let viewport = null; // обёртка <g>, к которой применяем transform
    let scale = 1;
    let tx = 0;
    let ty = 0;
    let dragging = null; // {pointerId, startX, startY, startTx, startTy} — pan одним пальцем
    const pointers = new Map(); // pointerId -> {x, y} — для pinch-зума
    let pinch = null; // {startDist, startScale, startTx, startTy, centerSvg:{x,y}, worldCenter:{x,y}}

    async function show({ svgUrl, polyline, highlight }) {
        const text = await fetch(svgUrl).then(r => {
            if (!r.ok) throw new Error(`SVG ${svgUrl}: ${r.status}`);
            return r.text();
        });
        container.innerHTML = text;
        const svg = container.querySelector('svg');
        if (!svg) throw new Error(`в ${svgUrl} нет корневого <svg>`);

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
        // утолщалась/утончалась при зуме.
        if (polyline && polyline.length >= 2) {
            const path = document.createElementNS(SVG_NS, 'path');
            path.setAttribute('class', 'nav-polyline');
            path.setAttribute('d', toPathData(polyline));
            path.setAttribute('fill', 'none');
            path.setAttribute('vector-effect', 'non-scaling-stroke');
            viewport.appendChild(path);
        }

        scale = 1;
        tx = 0;
        ty = 0;
        applyTransform();
        bindPanZoom(svg);
    }

    function markNode(svg, nodeId, klass) {
        const el = svg.querySelector(`#${cssEscape(nodeId)}`);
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
            tx = dragging.startTx + (e.clientX - dragging.startX);
            ty = dragging.startTy + (e.clientY - dragging.startY);
            applyTransform();
        }
    }

    function onPointerUp(e) {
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

    return { show };
}

function clamp(v, min, max) { return Math.max(min, Math.min(max, v)); }

// id из JSON-графа могут содержать дефисы, цифры, иногда «:» —
// последний делает CSS-селектор невалидным без эскейпа.
function cssEscape(s) {
    if (window.CSS && CSS.escape) return CSS.escape(s);
    return s.replace(/[^a-zA-Z0-9_-]/g, ch => '\\' + ch);
}
