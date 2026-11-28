/**
 * Шторка «Поделиться маршрутом»: QR-код, ссылка, картинка кода — поделиться или скачать.
 *
 * Сам QR рисует сервер (Kotlin-генератор в `:shared`, эндпоинт `/api/navigation/qr`), сюда
 * приходит готовый SVG. Он самодостаточный — логотип внутри вшит как `data:`-URI, поэтому
 * картинку можно перенести на canvas и получить PNG: будь там внешняя ссылка, canvas стал бы
 * «испорченным» и `toBlob()` бросил бы SecurityError.
 */
import { el, spinner, emptyState, openSheet, copyText } from './components.js';
import { t } from './i18n.js';
import { api } from './api.js';
import { event as analyticsEvent } from './analytics.js';
import { openLink, appBridge, isAppWebView } from './platform.js';
import { icons } from './icons.js';

/** Сторона PNG, который уходит в шаринг и в скачивание. */
const PNG_SIZE = 1024;

/** Сколько держим подсказку под кнопками (снекбара в webapp нет). */
const HINT_MS = 1600;

/**
 * Ссылки ведут на основное имя сайта, как и QR с сервера: у каждого домена
 * своё хранилище, и получатель ссылки на madieasy.spyme.su, зайдя потом на
 * madieasy.ru, считался бы вторым человеком. Локальный сервер — как есть.
 */
const SHARE_ORIGIN = ['madieasy.ru', 'www.madieasy.ru', 'madieasy.spyme.su'].includes(location.hostname)
    ? 'https://madieasy.ru' : location.origin;

/**
 * @param {object} opts
 * @param {string} opts.from  id точки отправления
 * @param {string} opts.to    id точки назначения
 * @param {string} [opts.caption]  подпись под кодом, по умолчанию `from → to`
 */
export function openQrSheet({ from, to, caption }) {
    const sheet = el('div.bottom-sheet.qr-sheet');
    openSheet(sheet);

    const text = caption || `${from} → ${to}`;
    // Ссылка та же, что у кнопки «скопировать», но с ref=nav-qr — чтобы в дашборде отличать
    // переходы по отсканированному коду от переходов по скопированной ссылке.
    const linkUrl = `${SHARE_ORIGIN}/?from=${encodeURIComponent(from)}`
        + `&to=${encodeURIComponent(to)}&ref=nav-qr`;

    const hint = el('div.qr-sheet-hint');
    let hintTimer = 0;
    function showHint(message) {
        hint.textContent = message;
        clearTimeout(hintTimer);
        hintTimer = setTimeout(() => { hint.textContent = ''; }, HINT_MS);
    }

    const image = el('img.qr-sheet-image', {
        src: api.navigation.qrUrl(from, to),
        alt: t('navQrTitle'),
    });

    // ref=nav-share атрибутирует переходы по ссылке в дашборде (иначе
    // браузерный заход теряется в общем «direct»).
    const shareUrl = `${SHARE_ORIGIN}/?from=${encodeURIComponent(from)}`
        + `&to=${encodeURIComponent(to)}&ref=nav-share`;
    const copyIcon = el('span.qr-copy-ic', null, icons.msContentCopy(), icons.msCheck());
    const copyBtn = el('button.btn.btn-tonal.qr-copy', {
        type: 'button',
        onClick: () => {
            copyText(shareUrl);
            copyBtn.classList.add('is-done');
            showHint(t('navLinkCopied'));
            setTimeout(() => copyBtn.classList.remove('is-done'), HINT_MS);
            analyticsEvent('nav_share_link_copied', null, { navFrom: from, navTo: to });
        },
    }, copyIcon, el('span', null, t('navCopyLink')));

    const shareBtn = el('button.lesson-sheet-action.qr-sheet-action', {
        onClick: () => share(),
    }, t('navShare'));
    // WebView приложения не скачивает blob: кнопка молча ничего не делала.
    const downloadBtn = isAppWebView ? null : el('button.lesson-sheet-action.qr-sheet-action', {
        onClick: () => download(),
    }, t('navDownloadQr'));
    const actions = el('div.qr-sheet-actions', null, shareBtn, downloadBtn);

    const loader = spinner();
    let ready = false;
    image.addEventListener('load', () => {
        ready = true;
        loader.remove();
        image.classList.add('is-loaded');
    });
    image.addEventListener('error', () => {
        // Показываем ошибку вместо кода: без картинки делиться нечем.
        loader.remove();
        image.remove();
        actions.remove();
        copyBtn.remove();
        sheet.insertBefore(emptyState({ title: t('navQrError') }), hint);
    });

    sheet.appendChild(el('div.bottom-sheet-handle'));
    sheet.appendChild(el('div.qr-sheet-title', null, t('navShareTitle')));
    sheet.appendChild(el('div.qr-sheet-caption', null, `${text}. ${t('navShareHint')}`));
    sheet.appendChild(loader);
    sheet.appendChild(image);
    sheet.appendChild(hint);
    sheet.appendChild(copyBtn);
    sheet.appendChild(actions);
    analyticsEvent('nav_qr_opened', null, { navFrom: from, navTo: to });

    /** PNG считаем один раз на открытие шита — обе кнопки берут один и тот же блоб. */
    let pngPromise = null;
    function toPng() {
        if (!pngPromise) pngPromise = rasterize(image);
        return pngPromise;
    }

    async function share() {
        if (!ready) return;
        if (appBridge.canShare) {
            // Картинку через мостик не передаём – ссылки достаточно.
            appBridge.share(text, linkUrl);
            analyticsEvent('nav_qr_shared', null, { navFrom: from, navTo: to, outcome: 'link' });
            return;
        }
        try {
            const blob = await toPng();
            const file = blob && new File([blob], fileName(from, to), { type: 'image/png' });
            if (file && navigator.canShare?.({ files: [file] })) {
                await navigator.share({ files: [file], title: t('navQrTitle'), text });
                analyticsEvent('nav_qr_shared', null, { navFrom: from, navTo: to, outcome: 'file' });
                return;
            }
            if (navigator.share) {
                // Картинку шарить нельзя — отдаём хотя бы ссылку.
                await navigator.share({ title: t('navQrTitle'), text, url: linkUrl });
                analyticsEvent('nav_qr_shared', null, { navFrom: from, navTo: to, outcome: 'link' });
                return;
            }
            // Десктоп: системного шаринга нет, кладём ссылку в буфер.
            await navigator.clipboard.writeText(linkUrl);
            showHint(t('navLinkCopied'));
            analyticsEvent('nav_qr_shared', null, { navFrom: from, navTo: to, outcome: 'copy' });
        } catch (e) {
            // Пользователь мог просто закрыть системную шторку — это не ошибка.
            if (e?.name !== 'AbortError') showHint(t('navQrError'));
        }
    }

    async function download() {
        if (!ready) return;
        try {
            const blob = await toPng();
            if (!blob) throw new Error('нет PNG');
            const url = URL.createObjectURL(blob);
            const a = el('a', { href: url, download: fileName(from, to) });
            document.body.appendChild(a);
            a.click();
            a.remove();
            URL.revokeObjectURL(url);
            analyticsEvent('nav_qr_downloaded', null, { navFrom: from, navTo: to });
        } catch {
            // WebView Telegram на Android умеет игнорировать download — открываем SVG вкладкой.
            // Через openLink: window.open во встроенном браузере
            // Telegram блокируется молча.
            openLink(api.navigation.qrUrl(from, to));
        }
    }
}

/**
 * Переносит SVG-картинку на canvas и отдаёт PNG.
 *
 * SVG приходит с нашего origin и без внешних ссылок, поэтому canvas не «портится» и `toBlob()`
 * разрешён. Белую подложку заливаем явно: у PNG иначе будет прозрачный фон, а прозрачность
 * в мессенджерах часто становится чёрной — и код перестаёт читаться.
 */
function rasterize(image) {
    return new Promise((resolve) => {
        const canvas = document.createElement('canvas');
        canvas.width = PNG_SIZE;
        canvas.height = PNG_SIZE;
        const ctx = canvas.getContext('2d');
        ctx.fillStyle = '#FFFFFF';
        ctx.fillRect(0, 0, PNG_SIZE, PNG_SIZE);
        ctx.drawImage(image, 0, 0, PNG_SIZE, PNG_SIZE);
        canvas.toBlob(resolve, 'image/png');
    });
}

function fileName(from, to) {
    return `madieasy-qr-${slug(from)}-${slug(to)}.png`;
}

function slug(s) {
    return String(s).toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '') || 'route';
}
