import { el, topBar, scaffold } from '../components.js';
import { t, getLanguage } from '../i18n.js';
import { back } from '../router.js';
import { openLink } from '../platform.js';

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
                onClick: () => openLink(PRIVACY_URL),
            },
                el('div.settings-row-title', null, linkLabel),
                el('div.settings-row-sub', null, PRIVACY_URL),
            ),
            el('div.privacy-summary', null,
                el('p', null, t('privacyPolicy') + '.'),
                el('p', null,
                    lang === 'en'
                        ? 'MadiEasy stores your data only on your device (your messenger\'s cloud storage — Telegram or VK — and browser localStorage) and proxies requests to raspisanie.madi.ru for schedule data. We do not collect personal information on our servers.'
                        : 'MadiEasy хранит ваши данные только на вашем устройстве (облачное хранилище мессенджера — Telegram или VK — и localStorage браузера) и проксирует запросы к raspisanie.madi.ru для получения расписания. Мы не собираем персональные данные на наших серверах.',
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
