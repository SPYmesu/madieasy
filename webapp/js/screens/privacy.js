import { el, topBar, scaffold } from '../components.js';
import { t, getLanguage } from '../i18n.js';
import { back } from '../router.js';
import { openLink } from '../platform.js';

const PRIVACY_URL = 'https://spyme.su/jobs/madieasy/privacy.html';

// Тот же текст, что в мобильном экране: собирается из
// shared/.../PrivacyPolicyText.kt таском :server:generateWebappAssets.
let policyBundle = null;

async function loadPolicy() {
    if (policyBundle) return policyBundle;
    const res = await fetch('/assets/generated/privacy.json', { cache: 'no-cache' });
    if (!res.ok) throw new Error(`privacy.json HTTP ${res.status}`);
    policyBundle = await res.json();
    return policyBundle;
}

export async function renderPrivacy() {
    const lang = getLanguage();
    const linkLabel = {
        en: 'Open online version',
        fr: 'Ouvrir la version en ligne',
        pt: 'Abrir a versão online',
        ar: 'فتح النسخة عبر الإنترنت',
    }[lang] || 'Открыть онлайн-версию';

    // Русский текст только для ru: остальные локали читают английскую
    // редакцию, как и мобилка — переведённой политики просто нет.
    const body = el('div.privacy-text');
    loadPolicy()
        .then(bundle => {
            const text = lang === 'ru' ? bundle.ru : bundle.en;
            body.replaceChildren(...text.split('\n\n').map(p => el('p', null, p)));
        })
        .catch(() => {
            // Без текста остаётся ссылка на опубликованную редакцию —
            // она и так первая на экране.
            body.replaceChildren(el('p', null, t('loadingError')));
        });

    return scaffold({
        topBar: topBar({ title: t('privacyPolicy'), onBack: back }),
        children: [
            el('div.card.clickable.privacy-link', {
                onClick: () => openLink(PRIVACY_URL),
            },
                el('div.settings-row-title', null, linkLabel),
                el('div.settings-row-sub', null, PRIVACY_URL),
            ),
            body,
        ],
    });
}
