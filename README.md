<div align="center">

<img src="webapp/promo/app-icon.png" alt="MadiEasy" width="128" height="128">

# MadiEasy

**Расписание МАДИ и маршруты по корпусам – в одном приложении**

[![Релиз](https://img.shields.io/github/v/release/SPYmesu/madieasy?label=%D1%80%D0%B5%D0%BB%D0%B8%D0%B7)](https://github.com/SPYmesu/madieasy/releases/latest)
[![Лицензия](https://img.shields.io/badge/%D0%BB%D0%B8%D1%86%D0%B5%D0%BD%D0%B7%D0%B8%D1%8F-AGPL--3.0-blue)](LICENSE)
[![Build](https://img.shields.io/github/actions/workflow/status/SPYmesu/madieasy/build.yml?branch=master&label=build)](https://github.com/SPYmesu/madieasy/actions/workflows/build.yml)

<img src="webapp/promo/shots/1-schedule.jpg" alt="Расписание" width="23%">
<img src="webapp/promo/shots/2-navigator.jpg" alt="Навигатор" width="23%">
<img src="webapp/promo/shots/3-route.jpg" alt="Маршрут" width="23%">
<img src="webapp/promo/shots/4-menu.jpg" alt="Меню" width="23%">

</div>

## О проекте

MadiEasy – неофициальное приложение для студентов и преподавателей Московского автомобильно-дорожного университета (МАДИ). Расписание, поиск аудиторий и преподавателей, маршруты по корпусам. Работает на Android, iPhone, в браузере и как мини-приложение в Telegram, ВКонтакте и MAX. Код приложения и сайта открыт.

## Возможности

- **Расписание по дням**: неделя одной полосой, числитель и знаменатель, отсчёт до конца пары, окна; очные и заочные группы.
- **Сессия в ленте**: экзамены прямо в расписании, каникулы, практика и праздники отмечены.
- **Маршрут по корпусам**: путь по шагам от двери до двери, через этажи и двор. Кабинет ищется по номеру, кафедре или фамилии преподавателя, на схеме видно, кто в нём сидит.
- **Преподаватели**: расписание любого преподавателя; поиск понимает «ё», латинскую раскладку и инициалы.
- **Поиск аудитории**: кто занимается в кабинете и когда.
- **Сравнение расписаний**: две группы в соседних колонках, видны общие окна; избранные группы – сверху списка.
- **Заметки к парам** и **закрепление пар**, когда в одном слоте висят пары «раз в месяц».
- **Экспорт в календарь**: весь семестр одним файлом `.ics`.
- **Напоминания** о первой паре дня и о паре после окна (Android).
- **Работа без интернета**: показывается сохранённое расписание с датой актуальности.
- **График учебного процесса и учебный план** подтягиваются по группе.
- **База знаний**: ответы на частые вопросы студентов, и **материалы кафедр** с сайта МАДИ.
- **Бот для беседы группы** (Telegram и MAX): переклички и расписание по утрам, в Telegram ещё и ответы на вопросы о парах обычными словами.
- **25 тем** оформления и редактор цветов, виджет на рабочий стол.
- Пять языков интерфейса: русский, английский, арабский, французский, португальский.

## Скачать

| Платформа | Где взять |
|---|---|
| Android | [RuStore](https://www.rustore.ru/catalog/app/su.spyme.madieasy) или APK из [GitHub Releases](https://github.com/SPYmesu/madieasy/releases/latest) |
| iPhone | неподписанный `.ipa` из [GitHub Releases](https://github.com/SPYmesu/madieasy/releases/latest), ставится через свой Apple ID (например, AltStore, Sideloadly) |
| Сайт | [madieasy.ru](https://madieasy.ru) |
| Telegram | [@madieasy_bot](https://t.me/madieasy_bot) |
| ВКонтакте | [мини-приложение](https://vk.com/app54660936) |
| MAX | [бот и мини-приложение](https://max.ru/se1000017893_bot) |

## Стек и структура

Kotlin Multiplatform и Compose Multiplatform, сервер на Ktor, веб-клиент на чистом JS.

| Каталог | Что внутри |
|---|---|
| `composeApp/` | приложение Android и iOS (Compose Multiplatform) |
| `shared/` | общий код: модели, API-клиент, строки, темы, расписание |
| `iosApp/` | оболочка iOS и виджет (проект генерируется XcodeGen из `project.yml`) |
| `server/` | сервер на Ktor: API, раздача `webapp/`, Telegram-бот |
| `webapp/` | сайт, Telegram mini-app и PWA на чистом JS, зеркало `composeApp` |
| `tools/zaoch-scraper/` | сбор заочного расписания через Playwright |

## Сборка

Нужен JDK 21. Gradle запускается только через обёртку.

```bash
# Android
./gradlew :composeApp:assembleDebug
./gradlew :composeApp:assembleRelease   # подпись берётся из keystore.properties (шаблон: keystore.properties.template)

# Сервер (по умолчанию порт 8080, раздаёт webapp/)
./gradlew :server:generateWebappAssets  # строки, темы и версия для webapp из shared/
./gradlew :server:run

# Тесты
node --experimental-detect-module --test webapp/tests/*.test.js
./gradlew :server:test :shared:jvmTest :shared:testDebugUnitTest :composeApp:testDebugUnitTest
```

iOS собирается на macOS с Xcode и [XcodeGen](https://github.com/yonaskolb/XcodeGen). Kotlin-фреймворк собирает Gradle из этапа сборки Xcode:

```bash
xcodegen generate --spec iosApp/project.yml
xcodebuild -project iosApp/iosApp.xcodeproj -scheme MadiEasy -configuration Release \
    -sdk iphoneos CODE_SIGNING_ALLOWED=NO build
```

Чтобы приложение на телефоне ходило на локальный сервер, добавьте в `local.properties` строку `nav.url=http://<адрес компьютера>:8080` (в релизной сборке она запрещена).

## Навигация по корпусам

Код навигатора открыт, а поэтажные планы и графы маршрутов не публикуются: приложение получает их с сервера. Для локальной разработки положите графы в каталог, указанный переменной окружения `NAV_DATA_DIR` (см. `ServerConfig.kt`), а SVG-планы – в `webapp/assets/floors/<корпус>/<этаж>.svg` (каталог в `.gitignore`). Без них сервер запускается, но навигатор остаётся без схем.

## Как помочь

- **Нашли ошибку** – заведите [issue](https://github.com/SPYmesu/madieasy/issues/new/choose) по шаблону: платформа, версия, шаги, что ожидалось и что получилось.
- **Хотите предложить правку** – откройте pull request. Правила:
  - `webapp/` повторяет `composeApp` один в один: изменение в одном месте отражается в другом (подробности в [webapp/README.md](webapp/README.md));
  - строки интерфейса живут только в `shared/src/commonMain/kotlin/su/spyme/madieasy/ui/strings/Strings.kt` на пяти языках (ru, en, ar, fr, pt), полноту проверяет `StringsTest`;
  - без Room и SQL: хранилище – DataStore и JSON;
  - тесты должны проходить.

## Благодарности

[@baty951](https://github.com/baty951) – за вклад в проект.

## Лицензия

[GNU AGPL-3.0](LICENSE). Если вы запускаете изменённую версию сервера как сетевую службу, исходный код изменений должен быть доступен её пользователям.
