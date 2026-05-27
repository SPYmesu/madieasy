import { el, topBar, scaffold } from '../components.js';
import { t, getLanguage } from '../i18n.js';
import { back } from '../router.js';

const PRIVACY_URL = 'https://spyme.su/jobs/madieasy/privacy.html';

export async function renderPrivacy() {
    const lang = getLanguage();
    const linkLabel = lang === 'en' || lang === 'fr'
        ? 'Open online version'
        : 'Открыть онлайн-версию';

    return scaffold({
        topBar: topBar({ title: t('privacyPolicy'), onBack: back }),
        children: [
            el('div.card.clickable.privacy-link', {
                onClick: () => {
                    if (window.Telegram?.WebApp?.openLink) window.Telegram.WebApp.openLink(PRIVACY_URL);
                    else window.open(PRIVACY_URL, '_blank');
                },
            },
                el('div.settings-row-title', null, linkLabel),
                el('div.settings-row-sub', null, PRIVACY_URL),
            ),
            el('div.privacy-summary', null,
                el('p', null, t('privacyPolicy') + '.'),
                el('p', null,
                    lang === 'en'
                        ? 'MadiEasy stores your data only on your device (Telegram CloudStorage and browser localStorage) and proxies requests to raspisanie.madi.ru for schedule data. We do not collect personal information on our servers.'
                        : 'MadiEasy хранит ваши данные только на вашем устройстве (Telegram CloudStorage и localStorage браузера) и проксирует запросы к raspisanie.madi.ru для получения расписания. Мы не собираем персональные данные на наших серверах.',
                ),
                el('p', null,
                    lang === 'en'
                        ? 'For the full policy please open the link above.'
                        : 'Полная версия политики доступна по ссылке выше.',
                ),
            ),
        ],
    });
}
