# Vendored зависимости webapp

Сюда положены сторонние JS-библиотеки, которые тащить через CDN мы не
хотим: пользователи WebApp в Telegram часто сидят на медленных каналах,
плюс CDN могут отвалиться или измениться.

## vk-bridge.min.js

SDK VK Mini Apps (`@vkontakte/vk-bridge`, browser-сборка). Подключается в
`index.html` **условно** — только когда в query-строке есть `vk_app_id`
(т.е. приложение открыто как VK Mini App). Telegram- и браузерные
пользователи его не тянут.

Держим локально, а не с CDN, потому что `VKWebAppInit` критичен: пока
мини-приложение его не вызвало, VK не убирает свой экран запуска.
Зависеть от внешнего хоста на этом пути нельзя.

**Источник:** `https://unpkg.com/@vkontakte/vk-bridge@2/dist/browser.min.js`
(на момент вендоринга — 2.15.12). Экспортирует `window.vkBridge` с
методами `send(method, params) -> Promise` и `subscribe/unsubscribe`.
Обновлять — перекачать тот же файл и заменить.

## max-web-app.js

SDK мини-приложений MAX (MAX Bridge, `window.WebApp`). Подключается всегда,
обычным `<script>`: данные запуска он берёт из фрагмента адреса, который
потом переписывает роутер. Вне MAX безвреден, `initData` там пустой.

**Источник:** `https://st.max.ru/js/max-web-app.js` (на момент вендоринга –
24.12.2026). Обновлять — перекачать тот же файл и заменить.

## telegram-web-app.js

SDK Telegram Mini Apps (`window.Telegram.WebApp`). Раньше грузился
напрямую с telegram.org обычным `<script>` в `<head>` и блокировал разбор
страницы: отдельный TLS-хендшейк (~1 с) плюс замедление telegram.org у
российских провайдеров. Вне Telegram безвреден.

**Источник:** `https://telegram.org/js/telegram-web-app.js` (на момент
вендоринга — с методами до Bot API 9.6). Обновлять — перекачать тот же
файл и заменить, когда понадобятся новые методы `Telegram.WebApp`.
