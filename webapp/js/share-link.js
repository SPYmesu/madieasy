// Короткие ссылки «Поделиться»: `/link/<вид>/<токен>`. Зеркало
// shared/.../data/link/ShareLink.kt – формат токена общий, эталонные токены
// пинят ShareLinkTest и tests/share-link.test.js.
//
// В токене (base64url) только идентификаторы, номер метки `ref` и три байта
// контрольной суммы: имена клиент берёт из справочников, свой текст в ссылку
// не подставить, а исправленный вручную токен не проходит проверку.

import { normalizeTeacherKey } from './subject.js';

/** Метки источника для аналитики; номер входит в формат ссылок – новые только в конец. */
export const SHARE_REFS = ['', 'teacher-share', 'nav-share', 'nav-qr', 'kb-share'];

const DEFAULT_REF = { prep: 'teacher-share', nav: 'nav-share', kb: 'kb-share' };
const utf8 = new TextEncoder();

/**
 * FNV-1a 32 (беззнаковое) по UTF-8 от `normalizeTeacherKey`: кафедра в скобках
 * меняется от семестра к семестру, а при объединении списков остаётся любой из ключей.
 */
export function teacherHash(name) {
    return fnv(utf8.encode(normalizeTeacherKey(name)));
}

function fnv(bytes) {
    let h = 0x811c9dc5;
    for (const b of bytes) h = Math.imul(h ^ b, 0x01000193) >>> 0;
    return h;
}

// Старшие три байта FNV от вида и данных. Не подпись: код открыт, но поддельный
// токен всё равно укажет только на существующего преподавателя, точку или вопрос.
function check(kind, payload) {
    const prefix = utf8.encode(`madieasy:${kind}:`);
    const all = new Uint8Array(prefix.length + payload.length);
    all.set(prefix);
    all.set(payload, prefix.length);
    const h = fnv(all);
    return [h >>> 24, (h >>> 16) & 0xff, (h >>> 8) & 0xff];
}

function varint(out, v) {
    while (v >= 0x80) { out.push((v & 0x7f) | 0x80); v >>>= 7; }
    out.push(v);
}

function toBase64Url(bytes) {
    return btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

/** Ссылка на преподавателя: очный id, а у кого его нет – хеш заочного ключа. */
export function teacherLink(teacher) {
    const id = teacher.fullTimeId;
    // id + 1 в ссылке: как в Kotlin, где Int.MAX_VALUE переполнился бы в «заочный».
    return id != null && id >= 0 && id < 2147483647
        ? { kind: 'prep', fullTimeId: id, extramuralHash: null }
        : { kind: 'prep', fullTimeId: null, extramuralHash: teacherHash(teacher.extramuralKey || '') };
}

/** `{ kind: 'prep'|'nav'|'kb', …, ref? }` → полный адрес. */
export function shareUrl(link, origin) {
    const out = [Math.max(0, SHARE_REFS.indexOf(link.ref ?? DEFAULT_REF[link.kind]))];
    if (link.kind === 'prep') {
        if (link.fullTimeId != null) varint(out, link.fullTimeId + 1);
        else {
            varint(out, 0);
            const h = link.extramuralHash >>> 0;
            out.push(h >>> 24, (h >>> 16) & 0xff, (h >>> 8) & 0xff, h & 0xff);
        }
    } else if (link.kind === 'nav') {
        for (const s of [link.from || '', link.to || '']) {
            const b = utf8.encode(s);
            varint(out, b.length);
            out.push(...b);
        }
    } else {
        varint(out, link.id);
    }
    const token = toBase64Url([...out, ...check(link.kind, Uint8Array.from(out))]);
    return `${origin.replace(/\/+$/, '')}/link/${link.kind}/${token}`;
}

/** Путь `/link/<вид>/<токен>` → ссылка; чужой путь и испорченный токен – null. */
export function parseShareLink(path) {
    const m = /^\/link\/(prep|nav|kb)\/([A-Za-z0-9_-]+)\/?$/.exec(path || '');
    if (!m) return null;
    const kind = m[1];
    let bytes;
    try {
        bytes = Uint8Array.from(atob(m[2].replace(/-/g, '+').replace(/_/g, '/')), c => c.charCodeAt(0));
    } catch { return null; }
    // Одна ссылка – одна запись: хвостовые биты base64 не дают вариантов того же токена.
    if (bytes.length < 4 || toBase64Url(bytes) !== m[2]) return null;
    const payload = bytes.subarray(0, bytes.length - 3);
    const sum = check(kind, payload);
    if (sum.some((b, i) => b !== bytes[payload.length + i])) return null;

    let pos = 0;
    let broken = false;
    const byte = () => (pos < payload.length ? payload[pos++] : (broken = true, 0));
    const readVarint = () => {
        let v = 0;
        // Не больше 2^31 - 1, как в Kotlin.
        for (let shift = 0; shift <= 28; shift += 7) {
            const b = byte();
            if (shift === 28 && b > 0x07) break;
            v += (b & 0x7f) * 2 ** shift;
            if (!(b & 0x80)) return v;
        }
        broken = true;
        return 0;
    };
    const readString = () => {
        const n = readVarint();
        if (n > payload.length - pos) { broken = true; return ''; }
        const s = new TextDecoder().decode(payload.subarray(pos, pos + n));
        pos += n;
        return s;
    };

    // Метка из версии новее этой – просто без атрибуции.
    const ref = SHARE_REFS[byte()] ?? '';
    let link;
    if (kind === 'prep') {
        const v = readVarint();
        link = v === 0
            ? { kind, fullTimeId: null, extramuralHash: ((byte() << 24) | (byte() << 16) | (byte() << 8) | byte()) >>> 0, ref }
            : { kind, fullTimeId: v - 1, extramuralHash: null, ref };
    } else if (kind === 'nav') {
        link = { kind, from: readString(), to: readString(), ref };
        // Маршрут без обеих точек некуда открыть.
        if (!link.from && !link.to) return null;
    } else {
        link = { kind, id: readVarint(), ref };
    }
    return !broken && pos === payload.length ? link : null;
}

/** Преподаватель ссылки в объединённом списке (`mergeTeachers`), иначе null. */
export function findLinkedTeacher(link, teachers) {
    return teachers.find(t => link.fullTimeId != null
        ? t.fullTimeId === link.fullTimeId
        // Хеш собирается только из заочного ключа: сверка с очным именем открыла бы однофамильца.
        : !!t.extramuralKey && teacherHash(t.extramuralKey) === link.extramuralHash) || null;
}
