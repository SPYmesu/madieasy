// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { shareUrl, parseShareLink, teacherLink, findLinkedTeacher, teacherHash } from '../js/share-link.js';
import { findTeacher, mergeTeachers } from '../js/subject.js';

const ORIGIN = 'https://madieasy.ru';
const EX_KEY = 'Аббасов Эльшан Магеррам оглы (Электротехники)';

// Те же токены в ShareLinkTest.kt: приложение и сайт должны собирать и читать одинаково.
const GOLDEN = [
    [teacherLink({ fullTimeId: 2162 }), '/link/prep/AfMQISGp'],
    [teacherLink({ fullTimeId: null, extramuralKey: EX_KEY }), '/link/prep/AQDMCBcfeHdS'],
    [{ kind: 'nav', from: 'room-101-glk', to: 'Актовый', ref: 'nav-qr' }, '/link/nav/Awxyb29tLTEwMS1nbGsO0JDQutGC0L7QstGL0Lm_Yuk'],
    [{ kind: 'nav', from: '', to: '913н' }, '/link/nav/AgAFOTEz0L38U2I'],
    [{ kind: 'kb', id: 123 }, '/link/kb/BHtpRDs'],
];

test('токены совпадают с приложением и читаются обратно', () => {
    for (const [link, path] of GOLDEN) {
        assert.equal(shareUrl(link, ORIGIN), ORIGIN + path);
        const parsed = parseShareLink(path);
        for (const [k, v] of Object.entries(link)) assert.equal(parsed[k], v, `${path}: ${k}`);
    }
});

test('исправленный токен и чужой вид не открываются', () => {
    assert.equal(parseShareLink('/link/prep/AfMQISGq'), null);
    assert.equal(parseShareLink('/link/kb/AfMQISGp'), null);
    assert.equal(parseShareLink('/link/kb/BHtpRDt'), null);
    assert.equal(parseShareLink('/link/prep/'), null);
    assert.equal(parseShareLink('/'), null);
    assert.equal(parseShareLink(shareUrl({ kind: 'nav', from: '', to: '' }, '')), null);
    assert.equal(teacherHash('Иванов\u00a0Иван\u202fИванович'), teacherHash('Иванов Иван Иванович'));
});

test('преподаватель ищется по id, а без очного – по заочному ключу', () => {
    const teachers = [
        { displayName: 'Иванов', fullTimeId: 2162, fullTimeName: 'Иванов И.И.', extramuralKey: null },
        { displayName: 'Аббасов', fullTimeId: null, extramuralKey: EX_KEY },
    ];
    assert.equal(findLinkedTeacher(parseShareLink(GOLDEN[0][1]), teachers).displayName, 'Иванов');
    assert.equal(findLinkedTeacher(parseShareLink(GOLDEN[1][1]), teachers).displayName, 'Аббасов');
    // Однофамильцы с теми же инициалами в объединённом списке не схлопываются: ссылка на каждого открывается.
    const namesakes = mergeTeachers([{ id: 101, name: 'Иванов И.И.' }, { id: 205, name: 'Иванов И.И.' }], []);
    assert.equal(findLinkedTeacher(teacherLink({ fullTimeId: 101 }), namesakes)?.fullTimeId, 101);
    assert.equal(findLinkedTeacher(teacherLink({ fullTimeId: 205 }), namesakes)?.fullTimeId, 205);
    // По имени с карточки пары (без id) однофамильцев не угадываем – там откроется поиск.
    assert.equal(findTeacher(namesakes, 'Иванов И.И.'), null);
    // Ссылка по хешу – к тому, у кого заочный ключ, а не к однофамильцу с тем же коротким именем.
    const withEx = mergeTeachers([{ id: 101, name: 'Иванов И.И.' }, { id: 205, name: 'Иванов И.И.' }], ['Иванов Иван Иванович (Каф)']);
    assert.equal(findLinkedTeacher(teacherLink({ fullTimeId: null, extramuralKey: 'Иванов Иван Иванович (Каф)' }), withEx)?.fullTimeId, 101);
});
