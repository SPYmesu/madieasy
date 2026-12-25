/**
 * Чистые помощники навигатора: шаги маршрута, подсказка
 * «что делать» на каждом и пара, до которой строить маршрут. Без DOM и
 * без i18n — их гоняют тесты (webapp/tests/nav-route.test.js).
 */
/** Слой плана, на котором стоит точка: `glk:1` или двор `campus`. */
export function layerOf(point) {
    return point.building && point.floor != null ? `${point.building}:${point.floor}` : 'campus';
}

/**
 * Части маршрута на слое. Если маршрут уходит со слоя и возвращается,
 * сервер кладёт все части в polylineSegmentsByFloor, а в polylineByFloor
 * только первую.
 */
export function partsOf(route, layer) {
    const line = route?.polylineByFloor?.[layer];
    return route?.polylineSegmentsByFloor?.[layer] ?? (line ? [line] : []);
}

/** Ломаная, которую есть смысл показывать: хотя бы две разные точки. */
export function hasMeaningfulPolyline(points) {
    if (!points || points.length < 2) return false;
    const first = points[0];
    return points.some(p => p[0] !== first[0] || p[1] !== first[1]);
}

/**
 * Шаги маршрута в порядке прохождения: каждый заход на слой плана –
 * отдельный шаг со своей частью линии и подсказкой «что делать». Маршрут,
 * ушедший с этажа (во двор, на другой этаж) и вернувшийся, даёт на этом
 * этаже два шага: показывать обе части сразу значит отдалить карту.
 *
 * Подсказка – сколько пройти и чем участок кончается: лестницей, лифтом,
 * выходом во двор или целью. Сервер отдаёт шаги по рёбрам графа, а
 * лестницу – по этажу на шаг; подъёмы подряд одной лестницей склеиваются
 * в один. `hint` – `{ kind, key, params }`: `kind` – иконка (`walk`,
 * `stairs`, `elevator`), `key` и `params` – строка для `t()`; у проходных
 * этажей лестницы её нет.
 *
 * Возвращает `[{ layer, points, hint }]`. Шаги без линии (проходной этаж)
 * отбрасываются; части, не сопоставленные шагам, идут в конец.
 */
export function routeLegs(route) {
    const visits = [];
    const seen = {};
    let meters = 0;
    let lastVertical = null;
    const m = () => Math.max(1, Math.round(meters));
    const enter = (layer) => {
        seen[layer] = (seen[layer] ?? -1) + 1;
        visits.push({ layer, part: seen[layer], hint: null });
    };
    const put = (hint) => { visits.at(-1).hint ??= hint; };
    // Пешком на другой слой: подсказка уходящему шагу и новый шаг.
    const move = (next, building) => {
        const layer = visits.at(-1).layer;
        if (next === layer) return;
        if (next === 'campus') put({ kind: 'walk', key: 'navStepToYard', params: { m: m() } });
        else if (layer === 'campus') put({ kind: 'walk', key: 'navStepYard', params: { m: m(), building } });
        else put({ kind: 'walk', key: 'navStepWalk', params: { m: m() } });
        enter(next);
        meters = 0;
        lastVertical = null;
    };

    enter(layerOf(route.from));
    for (const step of route.steps || []) {
        if (step.kind === 'walk') {
            move(step.outdoor || !step.building ? 'campus' : `${step.building}:${step.floor}`, step.building);
            meters += step.lengthM || 0;
        } else if (step.kind === 'stairs' || step.kind === 'elevator') {
            // Двором ко входу и сразу на лестницу: шаги последний метр числят
            // за двором, а линия – за этажом входа.
            move(`${step.building}:${step.fromFloor}`, step.building);
            const up = step.toFloor > step.fromFloor;
            if (lastVertical && lastVertical.kind === step.kind && lastVertical.up === up && meters < 3) {
                lastVertical.params.floor = step.toFloor;
            } else {
                const name = step.kind === 'stairs' ? 'Stairs' : 'Elevator';
                lastVertical = { kind: step.kind, up, key: `navStep${name}${up ? 'Up' : 'Down'}`, params: { m: m(), floor: step.toFloor } };
                put(lastVertical);
            }
            enter(`${step.building}:${step.toFloor}`);
            meters = 0;
        }
    }
    move(layerOf(route.to), route.to.building);
    put({ kind: 'walk', key: 'navStepArrive', params: { m: m(), room: route.to.displayName } });
    for (const v of visits) delete v.hint?.up;

    // ponytail: заходы считаются по шагам, части – по узлам графа; если сервер
    // разрежет слой иначе, лишние части не теряются, а встают в конец.
    for (const layer of Object.keys(route.polylineByFloor || {})) {
        partsOf(route, layer).forEach((_, part) => {
            if (!visits.some(v => v.layer === layer && v.part === part)) visits.push({ layer, part, hint: null });
        });
    }
    // Подсказка шага без линии (старт прямо у лестницы) переходит к следующему.
    let carry = null;
    return visits
        .map(({ layer, part, hint }) => ({ layer, points: partsOf(route, layer)[part], hint }))
        .filter(leg => {
            if (!hasMeaningfulPolyline(leg.points)) { carry ??= leg.hint; return false; }
            leg.hint ??= carry;
            carry = null;
            return true;
        });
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
