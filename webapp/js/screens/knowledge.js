import { el, topBar, scaffold, spinner, emptyState, textField, shareButton } from '../components.js';
import { isTabRoot } from '../tab-bar.js';
import { api } from '../api.js';
import { t } from '../i18n.js';
import { back, navigate, resetTab, switchTab, tabStacks } from '../router.js';
import { appBridge, SHARE_ORIGIN, openLink } from '../platform.js';
import { appState } from '../main.js';
import { event as analyticsEvent } from '../analytics.js';
import { answerParts, plainAnswer } from '../kb-links.js';

const TAB_ROOTS = { '#/schedule': 'schedule', '#/settings': 'menu' };

/** Ответ с кликабельными ссылками: `#/…` – экран MadiEasy (в приложении – нативный), остальное – браузер. */
function answerNodes(answer) {
    return answerParts(answer).map(p => typeof p === 'string' ? p : el('a', {
        href: p.href,
        onClick: (ev) => {
            ev.preventDefault();
            analyticsEvent('kb_link', 'KnowledgeEntry', { to: p.href.startsWith('#') ? p.href.split('?')[0] : 'web' });
            // Корень вкладки: открываем его, как openRoute в App.kt. navigate() положил бы
            // второй корень меню в стек, а #/schedule сбросил бы стеки остальных вкладок.
            // Путь без query и завершающего слэша, как в parseBridgeHash.
            const root = p.href.split('?')[0].replace(/(.)\/+$/, '$1');
            const tab = TAB_ROOTS[root];
            if (tab && tabStacks()) { resetTab(tab, root); switchTab(tab); }
            else if (p.href.startsWith('#')) navigate(p.href); else openLink(p.href);
        },
    }, p.text));
}

/** Ссылка «Поделиться» на вопрос: хэш мессенджеры обрезают, поэтому квери главной (`kbHashFromQuery`). */
export function kbShareUrl(id, origin) {
    return `${origin}/?kb=${encodeURIComponent(id)}&ref=kb-share`;
}

/** Квери `?kb=<id>` → хэш вопроса, иначе null. */
export function kbHashFromQuery(params) {
    const id = params.get('kb');
    return id && /^\d+$/.test(id) ? `#/kb/${id}` : null;
}

// Последний поиск списка: «назад» из вопроса рисует список заново, без этого
// запрос и категория сбрасывались бы.
const lastSearch = { query: '', category: '' };

/**
 * «Назад» экранов базы. Без группы (открыли по ссылке) идти некуда, кроме
 * выбора группы; в приложении стек ведёт оно само.
 */
function onBack(fromList = false) {
    if (!fromList && !appBridge.available && !appState.selectedSubject.get()) return () => navigate('#/groups');
    return isTabRoot() ? null : back;
}

function entryCard(e) {
    return el('button.news-card.kb-card', {
        type: 'button',
        // `from=list` в самом адресе: вопрос, открытый из базы, возвращает «назад»
        // в неё, даже когда роутер рисует его заново после похожего вопроса.
        onClick: () => navigate(`#/kb/${e.id}?from=list`),
    },
        el('div.news-card-title', null, e.question),
        el('div.news-card-summary', null, plainAnswer(e.answer)),
        el('div.news-card-date', null, e.category),
    );
}

const note = () => el('div.materials-note', null, t('kbSource'));

/**
 * База знаний: вопросы студентов с ответами (сервер `kb/KnowledgeService`).
 * Поиск своими словами – сервер ранжирует по смыслу слов, а не требует все.
 * Пустой запрос – свежие вопросы или выбранная категория.
 */
export async function renderKnowledge(params) {
    const listEl = el('div');
    const chipsRow = el('div.filter-chips');
    let category = params.category ?? lastSearch.category;
    let query = lastSearch.query;
    let timer = 0;
    let seq = 0;
    let logged = '';

    async function load() {
        const mine = ++seq;
        Object.assign(lastSearch, { query, category });
        listEl.replaceChildren(el('div.center-pad', null, spinner()));
        try {
            const entries = await api.kb.search(query.trim(), category || undefined);
            if (mine !== seq) return;
            listEl.replaceChildren(...(entries.length ? entries.map(entryCard) : [emptyState({ subtitle: t('nothingFound') })]));
            // Один раз на запрос, а не на каждую паузу в наборе и смену категории.
            const q = query.trim();
            if (q && q !== logged) { logged = q; analyticsEvent('kb_search', 'Knowledge', { count: entries.length }); }
        } catch {
            if (mine === seq) listEl.replaceChildren(emptyState({ title: t('kbLoadFailed') }));
        }
    }

    function renderChips(categories) {
        const chip = (value, label, count) => el('button.filter-chip', {
            type: 'button',
            'aria-pressed': String(value === category),
            onClick: () => { category = value; renderChips(categories); load(); },
        }, label, count != null ? el('b', null, String(count)) : null);
        chipsRow.replaceChildren(chip('', t('kbAll')), ...categories.map(c => chip(c.category, c.category, c.count)));
    }

    api.kb.categories().then(renderChips, () => {});
    load();

    return scaffold({
        topBar: topBar({ title: t('kbMenu'), onBack: onBack() }),
        children: [
            textField({
                value: query,
                placeholder: t('kbSearchHint'),
                // seq++ сразу: ответ на прежний текст, пришедший во время паузы, уже не нужен.
                onInput: (value) => { query = value; seq++; clearTimeout(timer); timer = setTimeout(load, 300); },
            }),
            chipsRow,
            listEl,
            note(),
        ],
    });
}

/** Один вопрос по прямой ссылке `#/kb/<id>` и похожие на него. */
export async function renderKnowledgeEntry(params) {
    const id = Number(params.id);
    const fromList = params.from === 'list';
    const bar = (actions = []) => topBar({ title: t('kbMenu'), onBack: onBack(fromList), actions });

    let entry;
    try {
        entry = await api.kb.get(id);
    } catch (e) {
        return scaffold({ topBar: bar(), children: [emptyState({ title: t(e.status === 404 ? 'kbNotFound' : 'kbLoadFailed') })] });
    }

    const similar = el('div');
    api.kb.search(entry.question, undefined, id).then(list => {
        const top = list.slice(0, 5);
        if (top.length) similar.replaceChildren(el('h2.menu-section-title', null, t('kbSimilar')), ...top.map(entryCard));
    }, () => {});

    const share = shareButton({
        label: t('navShare'),
        title: entry.question,
        url: () => kbShareUrl(id, SHARE_ORIGIN),
        onShare: () => analyticsEvent('kb_shared', 'KnowledgeEntry'),
    });

    return scaffold({
        topBar: bar([share]),
        children: [
            el('article.news-article', null,
                el('div.news-article-date', null, `${entry.category} · ${entry.date.split('-').reverse().join('.')}`),
                el('h1.news-article-title', null, entry.question),
                el('p.kb-answer', null, ...answerNodes(entry.answer)),
            ),
            similar,
            note(),
        ],
    });
}
