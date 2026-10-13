// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';

const DIR = new URL('../styles/', import.meta.url);
const GUARD = '@supports (color: color-mix(';

/** Строки с color-mix() вне блока `@supports (color: color-mix(…))`. */
function unguarded(css) {
    const found = [];
    let depth = 0;
    let guardDepth = -1;
    let line = 1;
    for (let i = 0; i < css.length; i++) {
        const ch = css[i];
        if (ch === '\n') line++;
        else if (ch === '/' && css[i + 1] === '*') {
            const end = css.indexOf('*/', i + 2);
            line += css.slice(i, end).split('\n').length - 1;
            i = end + 1;
        } else if (guardDepth < 0 && css.startsWith(GUARD, i)) {
            i = css.indexOf('{', i);
            guardDepth = depth++;
        } else if (ch === '{') {
            depth++;
        } else if (ch === '}') {
            depth--;
            if (depth === guardDepth) guardDepth = -1;
        } else if (guardDepth < 0 && css.startsWith('color-mix(', i)) {
            found.push(line);
        }
    }
    return found;
}

// WebView до Chrome 111 не знает color-mix(), но объявление с var() внутри не
// отбрасывает при разборе — свойство становится пустым: прозрачная нижняя
// панель, плашки без фона. Поэтому рядом всегда простой цвет темы, а смесь —
// только для тех, кто её понимает.
test('color-mix() в стилях webapp только под @supports', () => {
    for (const file of readdirSync(DIR).filter(f => f.endsWith('.css'))) {
        assert.deepEqual(unguarded(readFileSync(new URL(file, DIR), 'utf8')), [], `${file}: строки с color-mix() вне @supports`);
    }
});

test('проверка ловит color-mix() вне @supports', () => {
    const css = '.a { color: red; }\n.b { background: color-mix(in srgb, var(--x) 10%, transparent); }\n'
        + '@supports (color: color-mix(in srgb, red 50%, blue)) {\n    .c { background: color-mix(in srgb, var(--x) 10%, transparent); }\n}\n';
    assert.deepEqual(unguarded(css), [2]);
});
