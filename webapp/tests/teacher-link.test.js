// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { teacherHashFromQuery, teacherHref, teacherShareUrl } from '../js/subject.js';

const queryOf = (url) => new URL(url).searchParams;

test('ссылка «Поделиться» открывает того же преподавателя', () => {
    const fullTime = { displayName: 'Иванов Иван Иванович', fullTimeId: 42, fullTimeName: 'Иванов И.И.', extramuralKey: '' };
    const url = teacherShareUrl(fullTime, 'https://madieasy.ru');
    assert.ok(url.startsWith('https://madieasy.ru/?teacher=42&'));
    assert.equal(teacherHashFromQuery(queryOf(url)), teacherHref(fullTime));

    const extramural = { displayName: 'Z9', fullTimeId: null, fullTimeName: null, extramuralKey: 'Z9 (Кафедра)' };
    assert.equal(teacherHashFromQuery(queryOf(teacherShareUrl(extramural, 'https://madieasy.ru'))), teacherHref(extramural));
});

test('без id или имени ссылка не про преподавателя', () => {
    assert.equal(teacherHashFromQuery(new URLSearchParams('teacher=42')), null);
    assert.equal(teacherHashFromQuery(new URLSearchParams('group=1&name=1бДВСн1')), null);
});
