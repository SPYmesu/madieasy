import { el, topBar, scaffold, spinner, segmented } from '../components.js';
import { api } from '../api.js';
import { t } from '../i18n.js';
import { back } from '../router.js';
import { appState } from '../main.js';

// В топ входят все строки с местом не дальше десятого: равные делят место.
const TOP_PLACES = 10;
const PLATFORMS = { telegram: 'Telegram', vk: 'VK', android: 'Android', ios: 'iOS' };

// Период живёт до перезагрузки страницы, между запусками не хранится.
let days = 30;

const section = (text) => el('div.section-title.settings-section-title', null, text);
const unavailable = () => el('div.card.rating-empty', null, t('ratingsUnavailable'));

function row(entry, leader, mine) {
    return el(`div.rating-row${mine ? '.mine' : ''}`, null,
        el('span.rating-place', null, entry.place),
        el('span.rating-name', null, entry.name, mine ? el('span.rating-mine', null, t('ratingsYourGroup')) : null),
        el('span.rating-users', null, entry.users),
        el('div.rating-bar', null, el('span', { style: { width: `${Math.max(1, entry.users * 100 / leader)}%` } })));
}

function groupsCard(groups, myGroup) {
    if (!groups?.length) return unavailable();
    const leader = groups[0].users;
    const top = groups.filter(g => g.place <= TOP_PLACES);
    const mine = groups.find(g => g.name === myGroup);
    return el('div.card.rating-card', null,
        top.map(g => row(g, leader, g === mine)),
        mine && !top.includes(mine) ? [el('div.rating-gap', null, '⋮'), row(mine, leader, true)] : null);
}

function platformsCard(platforms) {
    if (!platforms?.length) return unavailable();
    const leader = platforms[0].users;
    const name = (key) => key === 'web' ? t('ratingsBrowser') : (PLATFORMS[key] || key);
    return el('div.card.rating-card', null, platforms.map(p => row({ ...p, name: name(p.name) }, leader, false)));
}

export async function renderRatings() {
    // У WebView мобилки своё хранилище: текущую группу приложение передаёт в ?name=.
    const native = document.documentElement.classList.contains('native-embed');
    const subject = appState.selectedSubject.get();
    const myGroup = native
        ? new URLSearchParams(location.search).get('name')
        : (subject && subject.kind !== 'teacher' ? subject.name : null);
    const periods = el('div');
    const stats = el('div', null, el('div.center-pad', null, spinner()));
    const donors = el('div');

    let request = 0;
    function load() {
        const id = ++request;
        periods.replaceChildren(segmented(
            [[1, t('ratingsDays1')], [7, t('ratingsDays7')], [30, t('ratingsDays30')]],
            days,
            (d) => { days = d; load(); }));
        // Прежние цифры остаются видны, пока не пришли новые.
        stats.classList.add('rating-loading');
        api.ratings(days).catch(() => null).then(r => {
            if (id !== request) return; // ответ на уже сменённый период
            stats.classList.remove('rating-loading');
            stats.replaceChildren(
                section(t('ratingsGroups')),
                el('div.rating-hint', null, t('ratingsGroupsHint')),
                groupsCard(r?.groups, myGroup),
                section(t('ratingsPlatforms')),
                platformsCard(r?.platforms));
            donors.replaceChildren(...(r?.donors?.length
                ? [section(t('ratingsDonors')), el('div.card.rating-card', null, r.donors.map(n => el('div.rating-donor', null, n)))]
                : []));
        });
    }
    load();

    return scaffold({
        topBar: topBar({ title: t('ratingsMenu'), onBack: back }),
        children: [periods, stats, donors],
    });
}
