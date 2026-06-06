# webapp/ — Telegram WebApp

Фронтенд на чистом JS + CSS, повторяющий мобильное приложение MadiEasy.
Раздаётся напрямую из этой папки модулем `:server` (Ktor) — без сборки и
транспиляции. ES-модули, CSS custom properties и SDK `window.Telegram.WebApp`.

## Правило паритета

Любое изменение в мобильном приложении должно быть отражено здесь, и наоборот.
По типам изменений:

- Добавили/переименовали строку в `shared/.../ui/strings/Strings.kt` —
  перегенерировать ассеты (`:server:generateWebappAssets`), новый ключ брать
  через `t('newKey')`.
- Поменяли цвет в `shared/.../ui/theme/DefaultThemeColors.kt` —
  перегенерировать `theme.json`, CSS-переменная подхватится сама.
- Добавили поле в модель данных — отрендерить его в нужном `screens/*.js`
  (по проводу JSON просто добавит поле).
- Переименовали эндпойнт в `MadiApi.kt` — поправить `:server` и `webapp/js/api.js`.
- Добавили экран в `composeApp` — завести парный `webapp/js/screens/<name>.js`,
  зарегистрировать в `webapp/js/main.js`, добавить маршрут в `router.js`.

Цвета меняем только в `DefaultThemeColors` (`:shared`) — обе платформы
наследуют автоматически.

## Структура

- `index.html` — единая точка входа, подключает `/js/main.js`.
- `styles/` — `reset.css`, `theme.css` (CSS-переменные, заполняются `theme.js`),
  `components.css`, `screens.css`.
- `js/` — `main.js` (бутстрап, состояние, маршруты), `api.js` (обёртка над
  `/api/*`), `cache.js` (CloudStorage + localStorage), `i18n.js`, `theme.js`,
  `state.js` (`atom`/`derived`), `router.js` (hash-роутер), `components.js`,
  `dateutil.js`, и экраны в `js/screens/`.
- `assets/generated/` — `i18n.json`, `theme.json`, `version.json`,
  перегенерируются при каждой сборке (в git не уходят).

## Запуск локально

```powershell
./gradlew :server:run
```

Сервер слушает `PORT=8080` (переопределяется через env). После строки
`Application started` открыть http://localhost:8080/.

## Особенности Telegram

- `Telegram.WebApp.expand()` вызывается на старте, чтобы занять весь экран.
- `Telegram.WebApp.BackButton` показывается на всех экранах, кроме корневого
  (расписание/группы).
- Настройки хранятся в `Telegram.WebApp.CloudStorage` (синхронизируются между
  устройствами), с прозрачным фолбэком на `localStorage`.
- Deep-link'и `?group=<id>&name=<name>` и `start_param=group-<id>`
  обрабатываются в `main.js` и предвыбирают группу до маршрутизации.
