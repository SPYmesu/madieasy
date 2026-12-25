// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { routeLegs, pickNavLesson, partsOf } from '../js/nav-route.js';

const walk = (building, floor, lengthM, outdoor = null) => ({ kind: 'walk', building, floor, lengthM, outdoor });
const vertical = (kind, building, fromFloor, toFloor) => ({ kind, building, fromFloor, toFloor });
const rangeOf = (time) => { const [a, b] = time.split('-').map(x => x.split(':').map(Number)); return { start: a[0] * 60 + a[1], end: b[0] * 60 + b[1] }; };
// Подсказки по слоям для маршрута без геометрии: на любом слое сколько угодно частей-линий.
const line = [[0, 0], [1, 0]];
const layerHints = (r) => Object.fromEntries(
    routeLegs({ ...r, polylineSegmentsByFloor: new Proxy({}, { get: () => Array(9).fill(line) }) })
        .filter(leg => leg.hint).map(leg => [leg.layer, leg.hint]));
const route = (steps, to = { displayName: '913н', building: 'nk', floor: 9 }) =>
    ({ from: { building: 'glk', floor: 1 }, to, steps: [{ kind: 'start' }, ...steps, { kind: 'arrive' }] });

test('через двор и лифт: выход во двор, вход в корпус, лифт, цель', () => {
    const hints = layerHints(route([
        walk('glk', 1, 20), walk('glk', 1, 4.4),
        walk(null, null, 144, true), walk('nk', 1, 4, true),
        walk('nk', 1, 6),
        vertical('elevator', 'nk', 1, 9),
        walk('nk', 9, 30.2),
    ]));
    assert.deepEqual(hints['glk:1'], { kind: 'walk', key: 'navStepToYard', params: { m: 24 } });
    assert.deepEqual(hints.campus, { kind: 'walk', key: 'navStepYard', params: { m: 148, building: 'nk' } });
    assert.deepEqual(hints['nk:1'], { kind: 'elevator', key: 'navStepElevatorUp', params: { m: 6, floor: 9 } });
    assert.deepEqual(hints['nk:9'], { kind: 'walk', key: 'navStepArrive', params: { m: 30, room: '913н' } });
});

test('склеенные сервером walk-шаги дают те же подсказки, что россыпь по рёбрам', () => {
    const steps = (list) => route([...list, vertical('elevator', 'nk', 1, 9), walk('nk', 9, 30.2)]);
    const split = layerHints(steps([walk('glk', 1, 20), walk('glk', 1, 4.4), walk(null, null, 144, true), walk('nk', 1, 4, true), walk('nk', 1, 6)]));
    const merged = layerHints(steps([walk('glk', 1, 24.4), walk(null, null, 144, true), walk('nk', 1, 4, true), walk('nk', 1, 6)]));
    assert.deepEqual(merged, split);
});

test('лестница по этажу на шаг склеивается в один подъём', () => {
    const hints = layerHints(route([
        walk('glk', 1, 12),
        vertical('stairs', 'glk', 1, 2), vertical('stairs', 'glk', 2, 3), vertical('stairs', 'glk', 3, 4),
        walk('glk', 4, 8),
    ], { displayName: '403', building: 'glk', floor: 4 }));
    assert.deepEqual(hints['glk:1'], { kind: 'stairs', key: 'navStepStairsUp', params: { m: 12, floor: 4 } });
    assert.equal(hints['glk:2'], undefined);
    assert.deepEqual(hints['glk:4'].key, 'navStepArrive');
});

test('спуск и маршрут без смены этажа', () => {
    const down = layerHints({ from: { building: 'lab', floor: 5 }, to: { displayName: '101л', building: 'lab', floor: 1 }, steps: [walk('lab', 5, 3), vertical('stairs', 'lab', 5, 1), walk('lab', 1, 2)] });
    assert.equal(down['lab:5'].key, 'navStepStairsDown');
    const flat = layerHints({ from: { building: 'glk', floor: 2 }, to: { displayName: '212', building: 'glk', floor: 2 }, steps: [walk('glk', 2, 0.2)] });
    assert.deepEqual(flat, { 'glk:2': { kind: 'walk', key: 'navStepArrive', params: { m: 1, room: '212' } } });
});

test('пара для маршрута: идущая, иначе ближайшая следующая с кабинетом', () => {
    const lessons = [
        { time: '09:00-10:30', room: '101' },
        { time: '10:40-12:10', room: '' },
        { time: '13:45-15:15', room: '913н' },
        { time: '12:20-13:50', room: '501л' },
    ];
    assert.deepEqual(pickNavLesson(lessons, 600, rangeOf), { lesson: lessons[0], current: true });
    assert.deepEqual(pickNavLesson(lessons, 650, rangeOf), { lesson: lessons[3], current: false });
    assert.equal(pickNavLesson(lessons, 16 * 60, rangeOf), null);
});

test('маршрут, вернувшийся на этаж, отдаёт все свои части на этом этаже', () => {
    const a = [[0, 0], [10, 0]];
    const b = [[50, 0], [60, 0]];
    const route = { polylineByFloor: { 'glk:1': a, 'glk:2': [[1, 1], [2, 2]] }, polylineSegmentsByFloor: { 'glk:1': [a, b] } };
    assert.deepEqual(partsOf(route, 'glk:1'), [a, b]);
    assert.deepEqual(partsOf(route, 'glk:2'), [[[1, 1], [2, 2]]]);
    assert.deepEqual(partsOf(route, 'nk:3'), []);
});

test('маршрут, ушедший во двор и вернувшийся на этаж, – отдельный шаг со своей частью и подсказкой', () => {
    // Главный вход ГК → столовая ГК 4: двором к другому входу ГК 1, лестницей наверх.
    const out = [[1149, 792], [1278, 601]];
    const back = [[1798, 486], [1890, 444]];
    const yard = [[248, 374], [249, 357]];
    const top = [[1892, 425], [1892, 430]];
    const legs = routeLegs({
        from: { building: 'glk', floor: 1 },
        to: { displayName: 'Столовая', building: 'glk', floor: 4 },
        steps: [
            walk('glk', 1, 37.8), walk(null, null, 57.8, true), walk('glk', 1, 12.2, true), walk('glk', 1, 13),
            vertical('stairs', 'glk', 1, 2), vertical('stairs', 'glk', 2, 3), vertical('stairs', 'glk', 3, 4),
            walk('glk', 4, 6.5),
        ],
        polylineByFloor: { 'glk:2': [[1892, 425]], 'glk:3': [[1892, 425]], 'glk:1': out, campus: yard, 'glk:4': top },
        polylineSegmentsByFloor: { 'glk:1': [out, back] },
    });
    assert.deepEqual(legs.map(leg => [leg.layer, leg.points]), [['glk:1', out], ['campus', yard], ['glk:1', back], ['glk:4', top]]);
    assert.equal(legs[0].hint.key, 'navStepToYard');
    assert.deepEqual(legs[2].hint, { kind: 'stairs', key: 'navStepStairsUp', params: { m: 13, floor: 4 } });
    assert.equal(legs[3].hint.key, 'navStepArrive');
});

test('часть слоя, которой нет в шагах, не теряется', () => {
    const a = [[0, 0], [10, 0]];
    const b = [[50, 0], [60, 0]];
    const legs = routeLegs({ from: { building: 'glk', floor: 1 }, to: { displayName: '101' }, steps: [walk('glk', 1, 5)], polylineByFloor: { 'glk:1': a }, polylineSegmentsByFloor: { 'glk:1': [a, b] } });
    assert.deepEqual(legs.map(leg => leg.points), [a, b]);
});

test('двором ко входу и сразу на лестницу: заход на этаж входа – свой шаг, лишнего в конце нет', () => {
    const out = [[0, 0], [10, 0]];
    const back = [[50, 0], [60, 0]];
    const top = [[60, 0], [60, 5]];
    const legs = routeLegs({
        from: { building: 'glk', floor: 1 },
        to: { displayName: '403', building: 'glk', floor: 4 },
        steps: [walk('glk', 1, 10), walk(null, null, 40, true), walk('glk', 1, 5, true), vertical('stairs', 'glk', 1, 4), walk('glk', 4, 5)],
        polylineByFloor: { 'glk:1': out, campus: [[0, 0], [9, 9]], 'glk:4': top },
        polylineSegmentsByFloor: { 'glk:1': [out, back] },
    });
    assert.deepEqual(legs.map(leg => leg.layer), ['glk:1', 'campus', 'glk:1', 'glk:4']);
    assert.equal(legs[1].hint.key, 'navStepYard');
    assert.equal(legs[2].hint.key, 'navStepStairsUp');
});

test('старт прямо у лестницы: подсказка подъёма достаётся первому показанному шагу', () => {
    const legs = routeLegs({
        from: { building: 'glk', floor: 1 },
        to: { displayName: '403', building: 'glk', floor: 4 },
        steps: [vertical('stairs', 'glk', 1, 2), vertical('stairs', 'glk', 2, 4), walk('glk', 4, 5)],
        polylineByFloor: { 'glk:1': [[5, 5]], 'glk:2': [[5, 5], [5, 9]], 'glk:4': [[5, 5], [20, 5]] },
    });
    assert.deepEqual(legs.map(leg => [leg.layer, leg.hint.key]), [['glk:2', 'navStepStairsUp'], ['glk:4', 'navStepArrive']]);
});
