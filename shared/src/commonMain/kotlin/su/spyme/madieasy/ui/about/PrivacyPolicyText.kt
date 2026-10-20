package su.spyme.madieasy.ui.about

// Текст повторяет опубликованную политику на
// https://spyme.su/jobs/madieasy/privacy.html — при её изменении править
// здесь тоже, иначе в приложении останется устаревшая редакция.
//
// Лежит в :shared, потому что читают его обе стороны: мобильный экран
// напрямую, а webapp — через privacy.json, который собирает
// :server:generateWebappAssets.

val PRIVACY_POLICY_RU = """
Политика конфиденциальности MadiEasy
Последнее обновление: 20 октября 2026 г.

1. Общие положения
Настоящая Политика конфиденциальности описывает, как сервис MadiEasy (далее — «Сервис») обрабатывает данные пользователей. Под Сервисом понимаются все его формы: мобильное приложение для Android, веб-версия на madieasy.spyme.su и мини-приложение в Telegram (@madieasy_bot). Используя любую из них, вы соглашаетесь с условиями данной Политики.

2. Данные, которые хранятся на устройстве
Перечисленные ниже данные создаются и хранятся локально — в памяти мобильного приложения, в локальном хранилище браузера или в хранилище Telegram Mini App. Они используются для работы Сервиса:
• Выбранная учебная группа
• Заметки к занятиям
• Закреплённые занятия
• Настройки темы, языка и уведомлений
• Кэшированное расписание для офлайн-доступа
• Избранные преподаватели

Часть этих данных в обезличенном виде (например, идентификатор выбранной группы, язык или тема оформления) может попадать в анонимную статистику — подробнее в разделе 4. Содержимое заметок разработчику не передаётся. Если на Android включено резервное копирование, система сохраняет данные приложения, в том числе заметки, в вашу резервную копию Google — так они переезжают на новый телефон; отключается это в настройках Android.

3. Сетевые запросы
Сервис обращается к серверу raspisanie.madi.ru для получения актуального расписания занятий, экзаменов, учебных планов и информации о преподавателях. Сервис не передаёт персональные данные пользователя на данный сервер — отправляются только идентификаторы групп и преподавателей для получения соответствующего расписания.

4. Анонимная статистика и отчёты об ошибках
Чтобы находить и устранять сбои и делать Сервис удобнее, приложение отправляет разработчику анонимную техническую статистику об использовании и ошибках. Эти данные не позволяют идентифицировать вас лично.

Что отправляется:
• Отчёты об ошибках — тип ошибки, текст сообщения и трассировка стека вызовов, а также экран, на котором произошёл сбой
• События использования — какие экраны и функции открываются (например, открытие расписания, поиск преподавателя, выбор группы)
• Технический контекст — версия и номер сборки приложения, тип платформы (устройство/браузер), язык и тема оформления, идентификатор выбранной группы или преподавателя, параметры уведомлений
• Анонимный идентификатор — случайная строка (или необратимый хэш, не позволяющий восстановить ваш профиль Telegram), нужная лишь для того, чтобы отличать сессии друг от друга

Отдельно: если вы сами заполняете форму «Сообщить об ошибке», разработчику уходит написанный вами текст и, если вы оставили галочку, обезличенный снимок состояния приложения — версия, устройство и размер экрана, язык и тема, выбранная группа, состояние кэшей и последние ошибки. Без вашего нажатия эта форма ничего не отправляет.

Что не отправляется: ваше имя, контактные данные, точное местоположение, содержимое заметок и любые другие персональные данные.

Данные обрабатываются и хранятся на собственной инфраструктуре разработчика (системы мониторинга Grafana, Prometheus и Loki на сервере Сервиса) и не передаются сторонним сервисам. Срок хранения — до 90 дней, после чего записи автоматически удаляются.

Сбор статистики можно отключить в любой момент в настройках приложения — пункт «Делиться статистикой и отчётами об ошибках». После отключения новые данные не отправляются, а ещё не отправленные — удаляются.

5. Передача данных третьим лицам
Сервис не передаёт, не продаёт и не предоставляет ваши персональные данные третьим лицам. Сервис не содержит рекламы и не использует сторонние рекламные или аналитические SDK (такие как Google Analytics, Firebase, AppMetrica и т. п.). Анонимная статистика собирается и обрабатывается силами собственной инфраструктуры разработчика (см. раздел 4).

При запуске Сервиса в Telegram клиент Telegram может передавать базовую информацию о пользователе (идентификатор, имя, язык) в соответствии со стандартом Telegram Mini Apps. Эти данные обрабатываются только в момент запуска для отображения интерфейса, не сохраняются на серверах разработчика и не передаются третьим лицам.

6. Разрешения
В зависимости от формы использования Сервис может запрашивать следующие разрешения:
• Доступ к интернету — для загрузки расписания с сервера МАДИ (все формы)
• Уведомления — для напоминаний о предстоящих занятиях (мобильное приложение)
• Локальное хранилище — для сохранения настроек и кэша расписания (веб-версия и Telegram Mini App)

Все разрешения необходимы для корректной работы Сервиса.

7. Удаление данных
Вы можете удалить все локальные данные в любой момент:
• Мобильное приложение — удалить приложение с устройства
• Веб-версия — очистить данные сайта madieasy.spyme.su в настройках браузера
• Telegram Mini App — очистить кэш мини-приложений в настройках Telegram или удалить чат с ботом @madieasy_bot

Разработчик копий локальных данных не хранит и восстановить их после удаления не может; на Android вернуть их может только ваша собственная резервная копия Google.

Прекратить сбор анонимной статистики можно в настройках приложения (см. раздел 4). Поскольку статистика обезличена и не привязана к вашей личности, удалить отдельные записи по запросу невозможно — все они в любом случае автоматически удаляются не позднее чем через 90 дней.

8. Дети
Сервис не предназначен для детей младше 12 лет и не собирает данные детей намеренно.

9. Изменения политики
Разработчик оставляет за собой право обновлять данную Политику. Актуальная версия всегда доступна на странице spyme.su/jobs/madieasy/privacy.html. При существенных изменениях пользователи будут уведомлены через Сервис.

10. Контакты
По вопросам, связанным с конфиденциальностью, вы можете связаться с разработчиком: через раздел «Сообщить об ошибке» в Сервисе, в боте @madieasy_bot или через GitHub Issues.

ОТКАЗ ОТ ГАРАНТИЙ (AS IS)
Сервис предоставляется «как есть» (as is), без каких-либо гарантий, явных или подразумеваемых, включая, но не ограничиваясь, гарантии товарной пригодности, пригодности для определённой цели и ненарушения прав. Разработчик не несёт ответственности за любые убытки, прямые или косвенные, возникшие в связи с использованием или невозможностью использования Сервиса, включая потерю данных. Сервис не является официальным продуктом МАДИ и не связан с университетом.
""".trimIndent()

val PRIVACY_POLICY_EN = """
MadiEasy Privacy Policy
Last updated: 20 October 2026

1. General
This Privacy Policy describes how the MadiEasy service (the "Service") handles user data. The Service means all of its forms: the Android application, the web version at madieasy.spyme.su and the Telegram mini app (@madieasy_bot). By using any of them you agree to this Policy.

2. Data stored on your device
The data below is created and kept locally — in the mobile app's storage, in the browser's local storage or in Telegram Mini App storage. It is used to run the Service:
• The selected study group
• Lesson notes
• Pinned lessons
• Theme, language and notification settings
• Cached schedule for offline access
• Favourite teachers

Some of this data, in anonymised form (for example the identifier of the selected group, the language or the theme), may end up in anonymous statistics — see section 4. The contents of your notes are never sent to the developer. If backup is enabled on Android, the system saves app data, including notes, to your own Google backup — that is how they move to a new phone; you can turn this off in Android settings.

3. Network requests
The Service contacts raspisanie.madi.ru to fetch the current class schedule, exams, curricula and teacher information. The Service does not send your personal data to that server — only group and teacher identifiers needed to fetch the corresponding schedule.

4. Anonymous statistics and error reports
To find and fix failures and to make the Service better, the app sends the developer anonymous technical statistics about usage and errors. This data cannot identify you personally.

What is sent:
• Error reports — the error type, its message and stack trace, and the screen where the failure happened
• Usage events — which screens and features are opened (for example opening the schedule, searching for a teacher, selecting a group)
• Technical context — app version and build number, platform type (device/browser), language and theme, the identifier of the selected group or teacher, notification settings
• An anonymous identifier — a random string (or an irreversible hash that cannot be turned back into your Telegram profile), used only to tell sessions apart

Separately: if you fill in the "Report a problem" form yourself, the developer receives the text you wrote and, if you left the checkbox on, an anonymised snapshot of the app state — version, device and screen size, language and theme, the selected group, cache state and recent errors. Without your tap this form sends nothing.

What is not sent: your name, contact details, precise location, the contents of your notes, or any other personal data.

The data is processed and stored on the developer's own infrastructure (Grafana, Prometheus and Loki monitoring on the Service's server) and is not shared with third-party services. It is kept for up to 90 days and then deleted automatically.

Statistics collection can be turned off at any time in the app settings — the "Share usage statistics and error reports" item. After turning it off no new data is sent, and anything not yet sent is discarded.

5. Sharing data with third parties
The Service does not share, sell or disclose your personal data to third parties. The Service contains no advertising and uses no third-party advertising or analytics SDKs (such as Google Analytics, Firebase or AppMetrica). Anonymous statistics are collected and processed by the developer's own infrastructure (see section 4).

When the Service is launched inside Telegram, the Telegram client may pass basic user information (identifier, name, language) according to the Telegram Mini Apps standard. This data is processed only at launch to render the interface, is not stored on the developer's servers and is not shared with third parties.

6. Permissions
Depending on the form of use, the Service may request the following permissions:
• Internet access — to download the schedule from the МАДИ server (all forms)
• Notifications — for reminders about upcoming lessons (mobile app)
• Local storage — to keep settings and the schedule cache (web version and Telegram mini app)

All permissions are required for the Service to work correctly.

7. Deleting your data
You can delete all local data at any time:
• Mobile app — uninstall the app from your device
• Web version — clear site data for madieasy.spyme.su in your browser settings
• Telegram mini app — clear the mini app cache in Telegram settings or delete the chat with @madieasy_bot

The developer keeps no copies of local data and cannot recover it after deletion; on Android only your own Google backup can bring it back.

Anonymous statistics collection can be stopped in the app settings (see section 4). Because the statistics are anonymised and not tied to your identity, individual records cannot be deleted on request — all of them are removed automatically within 90 days in any case.

8. Children
The Service is not intended for children under 12 and does not knowingly collect children's data.

9. Changes to this Policy
The developer may update this Policy. The current version is always available at spyme.su/jobs/madieasy/privacy.html. Users will be notified through the Service about significant changes.

10. Contact
For privacy-related questions you can reach the developer through the "Report a problem" section in the Service, via the @madieasy_bot bot, or through GitHub Issues.

DISCLAIMER (AS IS)
The Service is provided "as is", without warranties of any kind, express or implied, including but not limited to warranties of merchantability, fitness for a particular purpose and non-infringement. The developer is not liable for any damages, direct or indirect, arising from the use of or inability to use the Service, including loss of data. The Service is not an official МАДИ product and is not affiliated with the university.
""".trimIndent()
