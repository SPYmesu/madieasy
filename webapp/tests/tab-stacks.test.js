// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createTabStacks } from '../js/tab-stacks.js';

const ROOTS = { schedule: '#/schedule', nav: '#/nav', center: '#/settings/teacher-search', menu: '#/settings' };
const make = (hash = '#/schedule', saved) => createTabStacks(t => ROOTS[t], hash, saved);

test('вкладка помнит свой стек, повторное нажатие ведёт к корню', () => {
    const s = make();
    assert.equal(s.select('menu'), '#/settings');
    s.push('#/settings/exams');
    assert.equal(s.select('schedule'), '#/schedule');
    assert.equal(s.select('menu'), '#/settings/exams');
    assert.equal(s.isRoot(), false);
    assert.equal(s.select('menu'), '#/settings');
    assert.equal(s.isRoot(), true);
});

test('«назад» идёт по стеку вкладки, с корня — на расписание, с расписания — некуда', () => {
    const s = make();
    s.select('center');
    s.push('#/settings/teacher/5');
    assert.equal(s.back(), '#/settings/teacher-search');
    assert.equal(s.back(), '#/schedule');
    assert.equal(s.tab, 'schedule');
    assert.equal(s.canGoBack(), false);
    assert.equal(s.back(), null);
});

test('маршрут из карточки пары ложится в стек расписания', () => {
    const s = make();
    s.push('#/nav?from=a&to=b');
    assert.equal(s.tab, 'schedule');
    assert.equal(s.isRoot(), false);
    assert.equal(s.back(), '#/schedule');
});

test('переход на расписание сбрасывает все стеки', () => {
    const s = make();
    s.select('menu');
    s.push('#/groups');
    s.replace('#/schedule');
    assert.equal(s.tab, 'schedule');
    assert.equal(s.select('menu'), '#/settings');
});

test('после обновления страницы раздел меню и маршрут стоят над корнем вкладки', () => {
    const s = make('#/settings/exams');
    assert.equal(s.tab, 'menu');
    assert.equal(s.back(), '#/settings');
    const route = make('#/nav?from=a&to=b');
    assert.equal(route.tab, 'nav');
    assert.equal(route.back(), '#/nav');
    assert.equal(make('#/nav').isRoot(), true);
});

test('сохранённые стеки берутся, только если открыт тот же экран', () => {
    const a = make();
    a.select('menu');
    a.push('#/settings/exams');
    const saved = JSON.parse(JSON.stringify(a));
    assert.equal(make('#/settings/exams', saved).select('schedule'), '#/schedule');
    assert.equal(make('#/settings/exams', saved).isRoot(), false);
    assert.equal(make('#/ratings', saved).tab, 'menu');
    assert.deepEqual(make('#/ratings', saved).toJSON().stacks.menu, ['#/settings', '#/ratings']);
});

test('своя кнопка на «Новости» — корень своей вкладки, а не раздел меню', () => {
    const roots = { ...ROOTS, center: '#/news' };
    const s = createTabStacks(t => roots[t], '#/news', null);
    assert.equal(s.tab, 'center');
    assert.equal(s.isRoot(), true);
    s.push('#/news/hello');
    assert.equal(s.back(), '#/news');
    assert.equal(s.select('menu'), '#/settings');
});

test('из временного просмотра «назад» ведёт в сравнение, вкладка «Расписание» – к своему', () => {
    const s = make();
    s.select('menu');
    s.push('#/settings/compare');
    s.push('#/settings/compare/group?id=2&name=2');
    assert.equal(s.tab, 'menu');
    assert.equal(s.select('schedule'), '#/schedule');
    s.select('menu');
    assert.equal(s.back(), '#/settings/compare');
});
