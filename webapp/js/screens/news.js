import { el, topBar, scaffold, spinner, emptyState } from '../components.js';
import { api } from '../api.js';
import { t, currentStrings } from '../i18n.js';
import { back, navigate } from '../router.js';

/** ISO `2026-06-24` → «24 июня 2026» через monthsGenitive, фоллбэк `24.06.2026`. */
function formatDate(iso) {
    const m = /^(\d{4})-(\d{2})-(\d{2})/.exec(iso || '');
    if (!m) return iso || '';
    const day = parseInt(m[3], 10);
    const monthIdx = parseInt(m[2], 10) - 1;
    const months = currentStrings()?.monthsGenitive;
    if (months && months[monthIdx]) return `${day} ${months[monthIdx]} ${m[1]}`;
    return `${m[3]}.${m[2]}.${m[1]}`;
}

export async function renderNewsList() {
    const body = el('div');
    body.appendChild(el('div.center-pad', null, spinner()));

    api.news().then(items => {
        body.replaceChildren();
        if (!items || items.length === 0) {
            body.appendChild(emptyState({ subtitle: t('newsEmpty') }));
            return;
        }
        for (const item of items) {
            body.appendChild(el('div.card.clickable.news-card', {
                onClick: () => navigate(`#/news/${encodeURIComponent(item.slug)}`),
            },
                el('div.news-card-title', null, item.title),
                el('div.news-card-date', null, formatDate(item.date)),
                item.summary ? el('div.news-card-summary', null, item.summary) : null,
            ));
        }
    }).catch(() => {
        body.replaceChildren();
        body.appendChild(emptyState({ title: t('newsLoadFailed') }));
    });

    return scaffold({
        topBar: topBar({ title: t('newsTitle'), onBack: back }),
        children: [body],
    });
}

export async function renderNewsArticle(params) {
    const body = el('div');
    body.appendChild(el('div.center-pad', null, spinner()));

    api.newsArticle(params.slug).then(article => {
        body.replaceChildren();
        // Контент новостей пишет администратор проекта (файлы на сервере),
        // недоверенного ввода нет — поэтому отдаём готовый HTML напрямую.
        const htmlBody = el('div.news-body');
        htmlBody.innerHTML = article.html || '';
        body.appendChild(el('article.news-article', null,
            el('h1.news-article-title', null, article.title),
            el('div.news-article-date', null, formatDate(article.date)),
            htmlBody,
        ));
    }).catch(() => {
        body.replaceChildren();
        body.appendChild(emptyState({ title: t('newsLoadFailed') }));
    });

    return scaffold({
        topBar: topBar({ title: t('newsTitle'), onBack: back }),
        children: [body],
    });
}
