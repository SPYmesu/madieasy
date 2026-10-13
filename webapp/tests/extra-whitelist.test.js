// node --experimental-detect-module --test webapp/tests/
// Сервер молча отбрасывает ключи `extra`, которых нет в его whitelist'е, —
// при расхождении со списком клиента дашборды остаются пустыми.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const read = (rel) => readFileSync(new URL(rel, import.meta.url), 'utf8');

/** Строковые литералы из тела списка; комментарии вырезаются до разбора. */
function keysOf(source, opener) {
    const start = source.indexOf(opener);
    assert.notEqual(start, -1, `не найдено «${opener}»`);
    const body = source.slice(start + opener.length);
    const end = body.search(/^\s*(\]\)|\))\s*;?\s*$/m);
    assert.notEqual(end, -1, `не найден конец списка после «${opener}»`);
    const noComments = body.slice(0, end).replace(/\/\/.*$/gm, '');
    return new Set([...noComments.matchAll(/(["'])([A-Za-z0-9_]+)\1/g)].map(m => m[2]));
}

test('EXTRA_WHITELIST клиента совпадает с серверным', () => {
    const client = keysOf(read('../js/analytics.js'), 'EXTRA_WHITELIST = new Set([');
    const server = keysOf(read('../../server/src/main/kotlin/su/spyme/madieasy/server/api/EventsRoute.kt'), 'EXTRA_WHITELIST = setOf(');
    assert.ok(client.size > 20 && server.size > 20, 'списки не пустые');
    const onlyClient = [...client].filter(k => !server.has(k));
    const onlyServer = [...server].filter(k => !client.has(k));
    assert.deepEqual(
        { onlyClient, onlyServer },
        { onlyClient: [], onlyServer: [] },
        `списки разошлись: только в analytics.js — [${onlyClient}], только в EventsRoute.kt — [${onlyServer}]`,
    );
});
