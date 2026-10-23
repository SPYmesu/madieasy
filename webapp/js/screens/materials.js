import { el, topBar, scaffold, spinner, emptyState, textField } from '../components.js';
import { isTabRoot } from '../tab-bar.js';
import { api } from '../api.js';
import { t, getLanguage } from '../i18n.js';
import { back, navigate } from '../router.js';
import { openLink, isAppWebView } from '../platform.js';
import { event as analyticsEvent } from '../analytics.js';

/** «1,2 МБ» / «340 КБ» на языке приложения. */
function formatSize(bytes) {
    if (!bytes) return '';
    const mb = bytes >= 1048576;
    return new Intl.NumberFormat(getLanguage(), {
        style: 'unit', unit: mb ? 'megabyte' : 'kilobyte', maximumFractionDigits: mb ? 1 : 0,
    }).format(mb ? bytes / 1048576 : Math.max(1, bytes / 1024));
}

/** Строка документа: название, ниже кафедра (если ищем по всем), раздел, тип, размер, год. */
function materialCard(doc, { showKafedra }) {
    const meta = [showKafedra ? doc.kafedra : null, doc.section, doc.ext?.toUpperCase(), formatSize(doc.size), doc.date?.slice(0, 4)]
        .filter(Boolean).join(' · ');
    return el('button.news-card', {
        type: 'button',
        onClick: () => {
            analyticsEvent('material_opened', 'Materials');
            const url = `/api/materials/${encodeURIComponent(doc.id)}/file`;
            // В WebView приложения window.open не открывает файлы: переходим по
            // ссылке, а приложение отдаёт её системе (WebView.android/ios.kt).
            if (isAppWebView) location.href = url;
            else openLink(url);
        },
    },
        el('div.news-card-title', null, doc.title),
        el('div.news-card-date', null, meta),
    );
}

/**
 * «Материалы кафедр»: поиск по копии документов с madi.ru — методички,
 * лабораторные, вопросы к сессии, формы. Без запроса — список кафедр;
 * `?kafedra=` (из карточки пары) — документы одной кафедры, поиск внутри неё.
 * Приложение показывает этот же экран в WebView (MaterialsScreen.kt).
 */
export async function renderMaterials(params) {
    const kafedra = params.kafedra || '';
    const listEl = el('div');
    let query = '';
    let timer = 0;
    let seq = 0;

    function show(nodes) {
        listEl.replaceChildren(...nodes);
    }

    async function load() {
        const mine = ++seq;
        const q = query.trim();
        show([el('div.center-pad', null, spinner())]);
        try {
            if (!q && !kafedra) {
                const kafedras = await api.materials.kafedras();
                if (mine !== seq) return;
                show(kafedras.map(k => el('button.news-card', {
                    type: 'button',
                    onClick: () => navigate(`#/materials?kafedra=${encodeURIComponent(k.kafedra)}`),
                },
                    el('div.news-card-title', null, k.kafedra),
                    el('div.news-card-date', null, String(k.count)),
                )));
                return;
            }
            const docs = await api.materials.search(q, kafedra || undefined);
            if (mine !== seq) return;
            show(docs.length ? docs.map(d => materialCard(d, { showKafedra: !kafedra })) : [emptyState({ subtitle: t('nothingFound') })]);
        } catch {
            if (mine === seq) show([emptyState({ title: t('materialsLoadFailed') })]);
        }
    }

    function onInput(value) {
        query = value;
        clearTimeout(timer);
        timer = setTimeout(load, 300);
    }

    load();

    return scaffold({
        topBar: topBar({ title: kafedra || t('materialsMenu'), onBack: isTabRoot() ? null : back }),
        children: [
            textField({ placeholder: t('materialsSearchHint'), onInput }),
            listEl,
            el('div.materials-note', null, t('materialsSource')),
        ],
    });
}
