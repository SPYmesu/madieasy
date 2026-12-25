# webapp/ — мультиплатформенный WebApp (Telegram · VK · MAX · браузер)

Фронтенд на чистом JS + CSS, повторяющий мобильное приложение MadiEasy.
Раздаётся напрямую из этой папки модулем `:server` (Ktor) — без сборки и
транспиляции. ES-модули, CSS custom properties.

**Один и тот же бандл работает в четырёх средах:**

- **Telegram WebApp** — `window.Telegram.WebApp` (SDK `telegram-web-app.js`);
- **VK Mini App** — VK Bridge (`window.vkBridge`), грузится условно, когда в
  query-строке есть `vk_app_id`;
- **мини-приложение MAX** — MAX Bridge (`window.WebApp`, `max-web-app.js`);
- **обычный браузер** — без SDK, всё в localStorage.

Различия SDK спрятаны за адаптером `js/platform.js`. Остальной код зовёт
единый интерфейс (`storage`, `backButton`, `haptic`, `openLink`, `userId`,
`colorScheme`, …) и про конкретный мессенджер ничего не знает. Среда
определяется автоматически на старте (`detectPlatform()`).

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
- Тронули что-то, специфичное для мессенджера (хранилище, кнопка «назад»,
  хаптик, открытие ссылки, тема, deep-link) — править **только**
  `js/platform.js`, чтобы не расходились Telegram, VK и MAX.

Намеренное исключение: временный просмотр чужой группы по ссылкам бота `group-…` и `zgroup-…`
(`viewSubject`) есть только здесь. Эти ссылки открываются в Mini App, приложение их не получает.
Просмотр группы из сравнения есть и там и тут: `#/settings/compare/group` ↔ `GroupViewRoute`.

Ещё одно: владелец заметок, пинов и событий очной группы здесь – её имя (`noteOwner` в
`js/notes-pins.js`), а в приложении – id. Приложение переносит записи вместе с выбором одной
транзакцией, а здесь списки лежат в облаке порознь.

И третье: в сохранённых графике и плане здесь есть поле `group` – имя группы, для которой их
собрали. По нему уведомления бота не получают график прежней группы. В `CachedCalendar` и
`CachedCurriculum` его нет: приложение планирует напоминания само, на устройстве.

И четвёртое: переклички старосты (`#/rollcall`, кнопка у пары, `js/rollcall.js`) есть только
внутри соцсети с нашим ботом, это Telegram и MAX. Человека сервер узнаёт по подписи соцсети
(`socialAuth` в `js/platform.js`), а в приложении и на сайте её нет. Беседы у каждой соцсети свои.
Новая соцсеть – это её подпись в `socialAuth`, реализация `ChatBot` на сервере (образцы –
`TelegramChat` и `MaxChat`) и `RollcallBackend` в `plugins/Routing.kt`.

Цвета меняем только в `DefaultThemeColors` (`:shared`) — обе платформы
наследуют автоматически.

Навигация — тоже часть паритета, поведение нижней панели одинаковое
(`App.kt` ↔ `js/tab-stacks.js`, проверка — `node --experimental-detect-module
--test webapp/tests/`):

- у каждой вкладки свой стек экранов, при переходе на другую он сохраняется;
- повторное нажатие на текущую вкладку ведёт к её корню;
- корень вкладки открывается без стрелки «назад»;
- «назад» с корня вкладки ведёт на расписание, с корня расписания — выход;
- переход на расписание (выбор группы) сбрасывает стеки всех вкладок.

Экраны ходят только через `navigate()` / `back()` / `replaceHash()` из
`router.js`, `history.*` напрямую не трогают — иначе стеки разойдутся с
адресом.

Навигатор в приложении — эта же страница в WebView (`NavigationScreen.kt`),
по экрану webapp на нативный экран. Приложение открывает её с
`?native=1&shell=1`: шапку и «назад» рисует страница, а `navigate()` и
`back()` уходят в нативный стек через мостик `appBridge` (`js/platform.js`;
Android — `MadiEasyApp`, iOS — `messageHandlers.madiEasy`). `back=1` — у
экрана есть куда вернуться, `palette=` и `lang=` — тема и язык приложения,
`group=`/`name=` — группа для карточки «Ваша пара сейчас». Без `shell=1`
(старые версии приложения и новости) шапка нативная. `aid=` — id аналитики
приложения, `analytics=0` — человек от неё отказался (тогда без `aid`):
страница считает его тем же, кем приложение, или молчит.

`bridge=` – версия мостика. С `bridge=2` (приложение 1.1+) есть
`appBridge.share(text, url)` – системное «Поделиться», а `navigate()` на любой
экран открывает его в приложении: нативный двойник или эта же страница в
отдельном WebView (`parseBridgeHash` в `NavigationScreen.kt`). У 1.0.x
параметра нет: мостик знает только `#/nav` и расписание преподавателя,
остальные переходы молча пропадают.

Ссылки «Поделиться» короткие: `/link/nav|prep|kb/<токен>` (хэш в превью
мессенджеров обрезается, поэтому цель в пути). Токен – base64url с меткой `ref`
и контрольной суммой, формат общий с приложением (`js/share-link.js` и
`shared/.../data/link/ShareLink.kt`, общие эталонные токены в тестах). Сервер
отдаёт по ним главную с превью из своих справочников, `main.js` переносит цель
в хэш и снимает путь, Android-приложение открывает у себя (App Links,
`.well-known/assetlinks.json`). Старые `/?from=…&to=…`, `/?teacher=<id>&name=…`,
`/?kb=<id>` по-прежнему открываются.

## Структура

- `index.html` — единая точка входа, подключает `/js/main.js`. Telegram SDK
  (завендорен в `assets/vendor/`) грузится всегда, VK Bridge — условно (только при `vk_app_id` в query).
- `styles/` — `reset.css`, `theme.css` (CSS-переменные, заполняются `theme.js`),
  `components.css`, `screens.css`.
- `js/` — `main.js` (бутстрап, состояние, маршруты), `platform.js` (адаптер
  Telegram/VK/MAX/браузера), `api.js` (обёртка над `/api/*`), `cache.js`
  (облако платформы + localStorage), `i18n.js`, `theme.js`, `state.js`
  (`atom`/`derived`), `router.js` (hash-роутер), `components.js`,
  `dateutil.js`, и экраны в `js/screens/`.
- `assets/generated/` — `i18n.json`, `theme.json`, `version.json`,
  перегенерируются при каждой сборке (в git не уходят).

## `js/platform.js` — что абстрагировано

| Возможность | Telegram | VK Mini App | MAX | Браузер |
|---|---|---|---|---|
| инициализация `ready()` | `ready()` + `expand()` | `VKWebAppInit` + свайп-назад | `ready()` | — |
| облако `cloud` | `CloudStorage` (таймаут) | `VKWebAppStorage*` (ключи `.`→`_`) | нет → localStorage | нет → localStorage |
| `backButton` | нативная BackButton | no-op (стрелка в topBar) | нативная BackButton | no-op |
| `haptic()` | `HapticFeedback` | `VKWebAppTapticImpactOccurred` | `HapticFeedback` | — |
| `openLink()` | `tg.openLink` | `window.open` | `WebApp.openLink` | `window.open` |
| `userId()` | `initDataUnsafe.user.id` | `vk_user_id` | `initDataUnsafe.user.id` | — |
| `startParam()` | `start_param` | `#group-NNNN` во фрагменте | `start_param` | `?group=` в query |
| `colorScheme()` | media query | `vk_appearance` + `VKWebAppUpdateConfig` | media query | media query |

Ключи VK-storage допускают только `[a-zA-Z0-9_-]` (точки запрещены) — адаптер
санитизирует их сам. VK-storage доступен только при реальном запуске внутри
VK; вне — прозрачный фолбэк в localStorage, как и с Telegram CloudStorage.

## Запуск локально

```powershell
./gradlew :server:run
```

Сервер слушает `PORT=8080` (переопределяется через env). После строки
`Application started` открыть http://localhost:8080/. Локально среда
определяется как «браузер» (нет ни Telegram, ни VK launch-параметров) —
чтобы сымитировать VK, добавь `?vk_app_id=1&vk_user_id=1` к URL.

## Deep-link'и и standalone

- `?group=<id>&name=<name>` (query) и `start_param=group-<id>` (Telegram) /
  `#group-<id>` (VK) — предвыбирают группу до маршрутизации (см. `main.js`).
- `?from=...&to=...` — QR-сценарий indoor-навигации: переносится в `#/nav`,
  включается `standalone-nav` (без нижней панели и нативной кнопки «назад»).
- `?ref=<метка>` — источник браузерного (direct) захода: попадает в
  `app_started` (см. `startupRef` в `platform.js`) и в дашборд «Продукт».
  Проставляй во внешних ссылках/печатных QR (`?ref=qr`, `?ref=qr-glk-vhod`
  и т.п.), чтобы `direct`-трафик не сливался в одну строку. Кнопка
  «Поделиться» сама кладёт метку в токен короткой ссылки (`nav-share`, `nav-qr`,
  `teacher-share`, `kb-share`).
- `?aid=` и `?analytics=0` принимаются только от своих (`js/analytics-launch.js`):
  в WebView приложения (`native=1`, там же `app_started` уходит с
  `source=app`) и у иконки на главном экране iOS. Safari на iOS ставит ссылку
  на `/manifest.webmanifest?aid=<свой id>`, сервер кладёт его в `start_url`, и
  иконка с отдельным от Safari хранилищем не считается вторым человеком. В
  обычной вкладке параметры игнорируются и вычищаются из адреса — иначе
  пересланная ссылка склеивала бы разных людей.

## Хостинг VK Mini App

VK грузит Mini App в iframe (web) / WebView (моб.), указывая на тот же
`madieasy.spyme.su`. Сервер не выставляет `X-Frame-Options`/CSP, поэтому
фрейминг не блокируется – проверить только, что обратный прокси не добавляет
своих запрещающих заголовков (при необходимости — `frame-ancestors
https://*.vk.com https://vk.com`).
