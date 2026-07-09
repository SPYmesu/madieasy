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

## qrcode.min.js

Используется в экране indoor-навигации для кнопки «Скачать QR» — гостям
университета админ генерирует QR со ссылкой `?from=...&to=...` на нужный
кабинет.

**Источник:** [kazuhikoarase/qrcode-generator](https://github.com/kazuhikoarase/qrcode-generator),
файл `js/qrcode.js` (или его минифицированная версия). Сборка не нужна
— это один самодостаточный файл, кладётся в `qrcode.min.js`.

После того как файл лежит в этой папке, подключи его в
`webapp/index.html`:

```html
<script src="/assets/vendor/qrcode.min.js"></script>
```

Контракт, под который написан `screens/navigation.js`:

```js
const q = QRCode(0, 'M');   // typeNumber=0 (auto), уровень коррекции 'M'
q.addData(stringToEncode);
q.make();
const dataUrl = q.createDataURL(cellSize, margin); // PNG data: URL
```
