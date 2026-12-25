import { el, topBar, scaffold, spinner, pillSegments } from '../components.js';
import { icons } from '../icons.js';
import { api } from '../api.js';
import { t } from '../i18n.js';
import { back } from '../router.js';
import { appState } from '../main.js';

// В топе первые 10 строк и все, у кого столько же, сколько у десятой.
const TOP_ROWS = 10;
const DEVICES = ['pc', 'android', 'ios'];
const SOURCES = { web: 'ratingsBrowser', telegram: 'Telegram', vk: 'VK', max: 'MAX', app: 'ratingsApp' };
const deviceName = (key) => ({ pc: t('ratingsPc'), android: 'Android', ios: 'iOS' })[key] || key;
const sourceName = (key) => SOURCES[key]?.startsWith('ratings') ? t(SOURCES[key]) : (SOURCES[key] || key);

// Период живёт до перезагрузки страницы, между запусками не хранится.
let days = 30;

const section = (text) => el('h2.menu-section-title', null, text);
const unavailable = () => el('div.card.rating-empty', null, t('ratingsUnavailable'));
const percent = (n, total) => `${n} · ${n * 100 < total ? '<1' : Math.round(n * 100 / total)}%`;

// Полоска — доля от лидера; у групп она поделена по устройствам.
function bar(entry, leader, device) {
    const width = `${Math.max(1, entry.users * 100 / leader)}%`;
    const parts = entry.devices ? DEVICES.filter(k => entry.devices[k]) : [device];
    const sum = entry.devices ? parts.reduce((a, k) => a + entry.devices[k], 0) : 1;
    return el('div.rating-bar', null, el('div.rating-fill', { style: { width } },
        parts.map(k => el(`span.dev-${k || 'none'}`, { style: { flexGrow: entry.devices ? entry.devices[k] / sum : 1 } }))));
}

function row(entry, leader, { mine = false, value = entry.users, label = entry.name, device } = {}) {
    return el(`div.rating-row${mine ? '.mine' : ''}`, null,
        el('span.rating-place', null, entry.place),
        el('span.rating-name', null, label, mine ? el('span.rating-mine', null, t('ratingsYourGroup')) : null),
        el('span.rating-users', null, value),
        bar(entry, leader, device));
}

function groupsCard(groups, myGroup) {
    if (!groups?.length) return unavailable();
    const leader = groups[0].users;
    const cut = groups[Math.min(TOP_ROWS, groups.length) - 1].users;
    const top = groups.filter(g => g.users >= cut);
    const mine = groups.find(g => g.name === myGroup);
    return el('div.card.rating-card', null,
        el('div.rating-legend', null, DEVICES.map(k => el('span', null, el(`i.dev-${k}`), deviceName(k)))),
        top.map(g => row(g, leader, { mine: g === mine })),
        mine && !top.includes(mine) ? [el('div.rating-gap', null, '⋮'), row(mine, leader, { mine: true })] : null);
}

// Доля — от суммы секции: аккаунт Telegram с двух устройств посчитан в обоих.
function shareCard(entries, name, colored) {
    if (!entries?.length) return unavailable();
    const leader = entries[0].users;
    const total = entries.reduce((a, e) => a + e.users, 0);
    return el('div.card.rating-card', null, entries.map(e =>
        row(e, leader, { label: name(e.name), value: percent(e.users, total), device: colored ? e.name : null })));
}

export async function renderRatings() {
    // Старые версии приложения открывают рейтинги в WebView. У него своё
    // хранилище, поэтому текущую группу приложение передаёт в ?name=.
    const native = document.documentElement.classList.contains('native-embed');
    const subject = appState.selectedSubject.get();
    const myGroup = native
        ? new URLSearchParams(location.search).get('name')
        : (subject && subject.kind !== 'teacher' ? subject.name : null);
    const PERIODS = [1, 7, 30];
    const periods = pillSegments(
        [[t('ratingsDays1')], [t('ratingsDays7')], [t('ratingsDays30')]],
        PERIODS.indexOf(days),
        (i) => { days = PERIODS[i]; load(); });
    const stats = el('div', null, el('div.center-pad', null, spinner()));
    const donors = el('div');

    let request = 0;
    function load() {
        const id = ++request;
        // Прежние цифры остаются видны, пока не пришли новые.
        stats.classList.add('rating-loading');
        api.ratings(days).catch(() => null).then(r => {
            if (id !== request) return; // ответ на уже сменённый период
            stats.classList.remove('rating-loading');
            stats.replaceChildren(
                section(t('ratingsGroups')),
                el('div.rating-hint', null, t('ratingsGroupsHint')),
                groupsCard(r?.groups, myGroup),
                section(t('ratingsDevices')),
                shareCard(r?.devices, deviceName, true),
                section(t('ratingsSources')),
                shareCard(r?.sources, sourceName, false));
            donors.replaceChildren(...(r?.donors?.length
                ? [section(t('ratingsDonors')), el('div.rating-donors', null, r.donors.map(n => el('span.rating-donor', null, icons.msFavoriteFill(), n)))]
                : []));
        });
    }
    load();

    return scaffold({
        topBar: topBar({ title: t('ratingsMenu'), onBack: back }),
        children: [periods, stats, donors],
    });
}
