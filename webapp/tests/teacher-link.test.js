// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { teacherHashFromQuery, teacherHref } from '../js/subject.js';

test('старая ссылка «Поделиться» открывает того же преподавателя', () => {
    const fullTime = { displayName: 'Иванов Иван Иванович', fullTimeId: 42, fullTimeName: 'Иванов И.И.', extramuralKey: '' };
    const old = 'teacher=42&name=%D0%98%D0%B2%D0%B0%D0%BD%D0%BE%D0%B2+%D0%98%D0%B2%D0%B0%D0%BD+%D0%98%D0%B2%D0%B0%D0%BD%D0%BE%D0%B2%D0%B8%D1%87'
        + '&ftName=%D0%98%D0%B2%D0%B0%D0%BD%D0%BE%D0%B2+%D0%98.%D0%98.&ref=teacher-share';
    assert.equal(teacherHashFromQuery(new URLSearchParams(old)), teacherHref(fullTime));

    const extramural = { displayName: 'Z9', fullTimeId: null, fullTimeName: null, extramuralKey: 'Z9 (Кафедра)' };
    assert.equal(teacherHashFromQuery(new URLSearchParams('teacher=_&name=Z9&exKey=Z9+%28%D0%9A%D0%B0%D1%84%D0%B5%D0%B4%D1%80%D0%B0%29')), teacherHref(extramural));
});

test('без id или имени ссылка не про преподавателя', () => {
    assert.equal(teacherHashFromQuery(new URLSearchParams('teacher=42')), null);
    assert.equal(teacherHashFromQuery(new URLSearchParams('group=1&name=1бДВСн1')), null);
});

test('группа из ссылки: имя важнее id, которое могли отдать другой', async () => {
    const { groupFromLink } = await import('../js/subject.js');
    const groups = [{ id: 1, name: '2бИТС1' }, { id: 9, name: '1бИТС1' }];
    assert.equal(groupFromLink(groups, 1, '1бИТС1').id, 9);
    assert.equal(groupFromLink(groups, 1, 'выдумка').name, '2бИТС1');
    assert.equal(groupFromLink(groups, 1, undefined).name, '2бИТС1');
    assert.equal(groupFromLink(groups, 5, 'выдумка'), null);
});
