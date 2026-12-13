// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { answerParts, plainAnswer } from '../js/kb-links.js';

test('ссылки на разделы и сайты становятся ссылками, прочие адреса – текстом', () => {
    const answer = 'Открой [расписание сессии](#/settings/exams) или [сайт](https://madi.ru), но не [это](javascript:alert(1)).';
    assert.deepEqual(answerParts(answer), [
        'Открой ',
        { text: 'расписание сессии', href: '#/settings/exams' },
        ' или ',
        { text: 'сайт', href: 'https://madi.ru' },
        ', но не [это](javascript:alert(1)).',
    ]);
    assert.equal(plainAnswer(answer), 'Открой расписание сессии или сайт, но не [это](javascript:alert(1)).');
});
