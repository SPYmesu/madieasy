import { el, topBar, scaffold, spinner, emptyState } from '../components.js';
import { api } from '../api.js';
import { t } from '../i18n.js';
import { back, navigate } from '../router.js';
import { event as analyticsEvent, flush as flushAnalytics } from '../analytics.js';
import { dateFromIso, dayMonth } from '../dateutil.js';

/** ISO `2026-06-24` → «24 июня 2026»; не дата — как есть. */
function formatDate(iso) {
    return /^\d{4}-\d{2}-\d{2}/.test(iso || '') ? dayMonth(dateFromIso(iso), true) : (iso || '');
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
            // Дата, заголовок, две строки текста — как в макете.
            body.appendChild(el('button.news-card', {
                type: 'button',
                onClick: () => navigate(`#/news/${encodeURIComponent(item.slug)}`),
            },
                el('div.news-card-date', null, formatDate(item.date)),
                el('div.news-card-title', null, item.title),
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
    const slug = params.slug;
    const body = el('div');
    body.appendChild(el('div.center-pad', null, spinner()));

    // Замер времени чтения. Старт — когда статья реально показана,
    // отправка — когда пользователь уходит со статьи (смена hash) или
    // прячет страницу (свернул Telegram / закрыл вкладку / свернул
    // приложение). Событие news_read несёт newsSlug + readMs, по нему
    // считаем уникальных читателей и среднее время на каждую новость.
    // Шлём ровно один раз.
    let startedAt = 0;
    let sent = false;
    let title = '';

    function reportRead() {
        if (sent || !startedAt) return;
        sent = true;
        const readMs = Date.now() - startedAt;
        analyticsEvent('news_read', 'NewsArticle', {
            newsSlug: slug,
            newsTitle: title.slice(0, 80),
            readMs,
        });
        // Дёргаем flush сами: на pagehide наш слушатель может сработать
        // позже флашера аналитики, и событие иначе осталось бы в очереди
        // и пропало при закрытии.
        flushAnalytics();
        teardown();
    }

    function onHide() {
        if (document.visibilityState === 'hidden') reportRead();
    }
    function teardown() {
        window.removeEventListener('hashchange', reportRead);
        window.removeEventListener('pagehide', reportRead);
        document.removeEventListener('visibilitychange', onHide);
    }

    let disposed = false;
    api.newsArticle(slug).then(article => {
        if (disposed) return;
        body.replaceChildren();
        title = article.title || slug;
        // Контент новостей пишет администратор проекта (файлы на сервере),
        // недоверенного ввода нет — поэтому отдаём готовый HTML напрямую.
        const htmlBody = el('div.news-body');
        htmlBody.innerHTML = article.html || '';
        body.appendChild(el('article.news-article', null,
            el('div.news-article-date', null, formatDate(article.date)),
            el('h1.news-article-title', null, article.title),
            htmlBody,
        ));
        // Засекаем только после успешного показа — неудачная загрузка
        // прочтением не считается.
        startedAt = Date.now();
        window.addEventListener('hashchange', reportRead, { once: true });
        window.addEventListener('pagehide', reportRead);
        document.addEventListener('visibilitychange', onHide);
    }).catch(() => {
        body.replaceChildren();
        body.appendChild(emptyState({ title: t('newsLoadFailed') }));
    });

    const screen = scaffold({
        topBar: topBar({ title: t('newsTitle'), onBack: back }),
        children: [body],
    });
    // Во вкладках роутер меняет адрес через replaceState, и hashchange не
    // приходит: без этого прочтение считалось бы до сворачивания приложения,
    // а слушатели каждой открытой статьи копились бы.
    screen.dispose = () => { disposed = true; reportRead(); teardown(); };
    return screen;
}
