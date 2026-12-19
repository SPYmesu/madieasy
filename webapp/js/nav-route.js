/**
 * Чистые помощники навигатора: порядок участков маршрута, подсказка
 * «что делать» на каждом и пара, до которой строить маршрут. Без DOM и
 * без i18n — их гоняют тесты (webapp/tests/nav-route.test.js).
 */
/** Слой плана, на котором стоит точка: `glk:1` или двор `campus`. */
export function layerOf(point) {
    return point.building && point.floor != null ? `${point.building}:${point.floor}` : 'campus';
}

/** Ломаная, которую есть смысл показывать: хотя бы две разные точки. */
/**
 * Части маршрута на слое. Если маршрут уходит со слоя и возвращается,
 * сервер кладёт все части в polylineSegmentsByFloor, а в polylineByFloor
 * только первую.
 */
export function partsOf(route, layer) {
    const line = route?.polylineByFloor?.[layer];
    return route?.polylineSegmentsByFloor?.[layer] ?? (line ? [line] : []);
}

export function hasMeaningfulPolyline(points) {
    if (!points || points.length < 2) return false;
    const first = points[0];
    return points.some(p => p[0] !== first[0] || p[1] !== first[1]);
}

/** Слои маршрута в порядке прохождения: старт, шаги, цель, остальное. */
export function orderLayers(layers, route) {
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

/**
 * Подсказка для каждого слоя маршрута: сколько пройти и чем участок
 * кончается — лестницей, лифтом, выходом во двор или целью. Сервер отдаёт
 * шаги по рёбрам графа, а лестницу — по этажу на шаг; подъёмы подряд
 * одной лестницей склеиваются в один.
 *
 * Возвращает `{ [layer]: { kind, key, params } }`: `kind` — иконка
 * (`walk`, `stairs`, `elevator`), `key` и `params` — строка для `t()`.
 */
export function layerHints(route) {
    const hints = {};
    let layer = layerOf(route.from);
    let meters = 0;
    let lastVertical = null;
    const m = () => Math.max(1, Math.round(meters));
    const put = (hint) => { if (!hints[layer]) hints[layer] = hint; };

    for (const step of route.steps || []) {
        if (step.kind === 'walk') {
            const next = step.outdoor || !step.building ? 'campus' : `${step.building}:${step.floor}`;
            if (next !== layer) {
                if (next === 'campus') put({ kind: 'walk', key: 'navStepToYard', params: { m: m() } });
                else if (layer === 'campus') put({ kind: 'walk', key: 'navStepYard', params: { m: m(), building: step.building } });
                else put({ kind: 'walk', key: 'navStepWalk', params: { m: m() } });
                layer = next;
                meters = 0;
                lastVertical = null;
            }
            meters += step.lengthM || 0;
        } else if (step.kind === 'stairs' || step.kind === 'elevator') {
            const up = step.toFloor > step.fromFloor;
            if (lastVertical && lastVertical.kind === step.kind && lastVertical.up === up && meters < 3) {
                lastVertical.params.floor = step.toFloor;
            } else {
                const name = step.kind === 'stairs' ? 'Stairs' : 'Elevator';
                lastVertical = { kind: step.kind, up, key: `navStep${name}${up ? 'Up' : 'Down'}`, params: { m: m(), floor: step.toFloor } };
                put(lastVertical);
            }
            layer = `${step.building}:${step.toFloor}`;
            meters = 0;
        }
    }
    put({ kind: 'walk', key: 'navStepArrive', params: { m: m(), room: route.to.displayName } });
    for (const hint of Object.values(hints)) delete hint.up;
    return hints;
}

/**
 * Пара, до которой предложить маршрут: идущая сейчас, иначе ближайшая
 * следующая сегодня. Только пары с кабинетом. `null` — таких нет.
 * `rangeOf` — разбор «09:00-10:30» в минуты (`parseTimeRange` из dateutil.js).
 */
export function pickNavLesson(lessons, nowMinutes, rangeOf) {
    let next = null;
    for (const lesson of lessons || []) {
        if (!lesson.room) continue;
        const range = rangeOf(lesson.time);
        if (!range || range.end <= nowMinutes) continue;
        if (range.start <= nowMinutes) return { lesson, current: true };
        if (!next || range.start < next.start) next = { lesson, start: range.start };
    }
    return next ? { lesson: next.lesson, current: false } : null;
}
