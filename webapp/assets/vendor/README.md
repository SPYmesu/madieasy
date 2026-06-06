# Vendored зависимости webapp

Сюда положены сторонние JS-библиотеки, которые тащить через CDN мы не
хотим: пользователи WebApp в Telegram часто сидят на медленных каналах,
плюс CDN могут отвалиться или измениться.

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
