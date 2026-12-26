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
Последнее обновление: 25 декабря 2026 г.

1. Общие положения
Настоящая Политика конфиденциальности описывает, как сервис MadiEasy (далее — «Сервис») обрабатывает данные пользователей. Под Сервисом понимаются все его формы: мобильное приложение для Android, веб-версия на madieasy.spyme.su и мини-приложения в Telegram (@madieasy_bot) и MAX. Используя любую из них, вы соглашаетесь с условиями данной Политики.

2. Данные, которые хранятся на устройстве
Перечисленные ниже данные создаются и хранятся локально — в памяти мобильного приложения, в локальном хранилище браузера или в хранилище мини-приложения мессенджера. Они используются для работы Сервиса:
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
• Запросы в навигаторе: что вы искали на схемах корпусов, даже если ничего не нашли или не выбрали. Так мы узнаём, каких кабинетов и мест не хватает. Перед записью сервер автоматически вырезает то, что похоже на телефоны, адреса почты, ссылки, @имена и длинные номера. Остальной текст сохраняется как есть, поэтому не вводите в поиск личные данные
• Технический контекст — версия и номер сборки приложения, тип платформы (устройство/браузер), язык и тема оформления, идентификатор выбранной группы или преподавателя, параметры уведомлений
• Анонимный идентификатор — случайная строка (или необратимый хэш, не позволяющий восстановить ваш профиль Telegram или MAX), нужная лишь для того, чтобы отличать сессии друг от друга

Отдельно: если вы сами заполняете форму «Сообщить об ошибке», разработчику уходит написанный вами текст и, если вы оставили галочку, обезличенный снимок состояния приложения — версия, устройство и размер экрана, язык и тема, выбранная группа, состояние кэшей и последние ошибки. Без вашего нажатия эта форма ничего не отправляет.

Что не отправляется: ваше имя, контактные данные, точное местоположение, содержимое заметок и любые другие персональные данные.

Данные обрабатываются и хранятся на собственной инфраструктуре разработчика (системы мониторинга Grafana, Prometheus и Loki на сервере Сервиса) и не передаются сторонним сервисам. Срок хранения — до 90 дней, после чего записи автоматически удаляются.

Сбор статистики можно отключить в любой момент в настройках приложения — пункт «Делиться статистикой и отчётами об ошибках». После отключения новые данные не отправляются, а ещё не отправленные — удаляются. В Telegram и VK этот выбор переносится и на другие ваши устройства через облако мессенджера: когда он там сохранится, то подействует при следующем запуске Сервиса. В приложении, браузере и MAX его нужно сделать на каждом устройстве.

5. Передача данных третьим лицам
Сервис не передаёт, не продаёт и не предоставляет ваши персональные данные третьим лицам. Сервис не содержит рекламы и не использует сторонние рекламные или аналитические SDK (такие как Google Analytics, Firebase, AppMetrica и т. п.). Анонимная статистика собирается и обрабатывается силами собственной инфраструктуры разработчика (см. раздел 4).

При запуске Сервиса в Telegram или MAX мессенджер может передавать базовую информацию о пользователе (идентификатор, имя, язык) по своим правилам для мини-приложений. Имя и язык используются только в момент запуска для отображения интерфейса и на серверах не сохраняются. Идентификатор сохраняется, только если вы пользуетесь функциями бота из раздела 6. Третьим лицам эти данные не передаются.

6. Данные ботов в Telegram и MAX
Учёт посещаемости. Персональные данные студентов хранятся на сервере разработчика только для системы контроля посещаемости, которой пользуются старосты учебных групп, и ни для чего другого не используются. Это:
• фамилия, имя и дата рождения, которые внёс староста, и идентификатор студента в мессенджере (Telegram или MAX)
• ответы на переклички: был на паре, отсутствовал, причина уважительная или нет, время ответа и число нажатий
• название беседы, её настройки и идентификаторы администраторов

Данные появляются, только если администратор добавил бота в беседу группы и внёс студентов. Дата рождения нужна для поздравления в беседе, староста может её не хранить или удалить. Список студентов и историю перекличек видят только администраторы этой беседы.

Срок хранения: история перекличек удаляется 1 августа, после окончания учебного года. Список студентов и настройки хранятся, пока бот состоит в беседе, и удаляются через 30 дней после того, как его убрали.

Выбор группы и уведомления. Если вы выбрали группу командой бота или включили уведомления о парах, на сервере хранятся ваш идентификатор в мессенджере, группа и настройки уведомлений. Бот также помнит идентификаторы тех, кто писал ему в личные сообщения: без этого он не может показать старосте его раздел. Выбор группы и эта отметка удаляются, когда вы блокируете бота, настройки уведомлений – когда вы их выключаете.

Вопросы боту. Бот отвечает на вопросы, которые вы пишете ему в личные сообщения, через упоминание в беседе или в строке ввода после его имени. Вопрос обрабатывается на сервере разработчика, сторонним сервисам, в том числе внешним нейросетям, не передаётся. Заданные вопросы сохраняются на 90 дней вместе с тем, удалось ли на них ответить: по ним разработчик видит, чего бот не знает, и дополняет его. Вместо имени и идентификатора спросившего записывается обезличенный код: по нему видно, что вопросы задал один и тот же человек, но не кто он. В какой беседе спросили, не сохраняется, а имена пользователей (@имя), ссылки, адреса почты и длинные номера из текста вырезаются. Не пишите в вопросе личных сведений. Вопрос из строки ввода сохраняется, только когда вы отправили его в чат. До этого бот временно держит его и ваш идентификатор в оперативной памяти, чтобы было на что ответить после отправки, а в статистику идёт лишь счётчик. Чтобы понять продолжение («а потом?»), бот держит в оперативной памяти и 15 минут учитывает, о чём был последний ответ: вид вопроса, день, предмет, преподавателя, группу. Прогноз погоды сервер берёт у Open-Meteo одним общим запросом о погоде у здания МАДИ: данных о вас и вашего вопроса в нём нет.

7. Разрешения
В зависимости от формы использования Сервис может запрашивать следующие разрешения:
• Доступ к интернету — для загрузки расписания с сервера МАДИ (все формы)
• Уведомления — для напоминаний о предстоящих занятиях (мобильное приложение)
• Локальное хранилище — для сохранения настроек и кэша расписания (веб-версия и мини-приложения)

Все разрешения необходимы для корректной работы Сервиса.

8. Удаление данных
Вы можете удалить все локальные данные в любой момент:
• Мобильное приложение — удалить приложение с устройства
• Веб-версия — очистить данные сайта madieasy.spyme.su в настройках браузера
• Мини-приложения — очистить кэш мини-приложений в настройках Telegram или MAX либо удалить чат с ботом
• Данные учёта посещаемости — попросить старосту удалить вас из списка. В уже проведённых перекличках имя и ответ останутся до 1 августа; чтобы убрать их раньше, напишите разработчику (раздел 11)

Разработчик копий локальных данных не хранит и восстановить их после удаления не может; на Android вернуть их может только ваша собственная резервная копия Google.

Прекратить сбор анонимной статистики можно в настройках приложения (см. раздел 4). Поскольку статистика обезличена и не привязана к вашей личности, удалить отдельные записи по запросу невозможно — все они в любом случае автоматически удаляются не позднее чем через 90 дней.

9. Дети
Сервис не предназначен для детей младше 12 лет и не собирает данные детей намеренно.

10. Изменения политики
Разработчик оставляет за собой право обновлять данную Политику. Актуальная версия всегда доступна на странице spyme.su/jobs/madieasy/privacy.html. При существенных изменениях пользователи будут уведомлены через Сервис.

11. Контакты
По вопросам, связанным с конфиденциальностью, вы можете связаться с разработчиком: через раздел «Сообщить об ошибке» в Сервисе, в боте @madieasy_bot или через GitHub Issues.

ОТКАЗ ОТ ГАРАНТИЙ (AS IS)
Сервис предоставляется «как есть» (as is), без каких-либо гарантий, явных или подразумеваемых, включая, но не ограничиваясь, гарантии товарной пригодности, пригодности для определённой цели и ненарушения прав. Разработчик не несёт ответственности за любые убытки, прямые или косвенные, возникшие в связи с использованием или невозможностью использования Сервиса, включая потерю данных. Сервис не является официальным продуктом МАДИ и не связан с университетом.
""".trimIndent()

val PRIVACY_POLICY_EN = """
MadiEasy Privacy Policy
Last updated: 25 December 2026

1. General
This Privacy Policy describes how the MadiEasy service (the "Service") handles user data. The Service means all of its forms: the Android application, the web version at madieasy.spyme.su and the mini apps in Telegram (@madieasy_bot) and MAX. By using any of them you agree to this Policy.

2. Data stored on your device
The data below is created and kept locally — in the mobile app's storage, in the browser's local storage or in the messenger's mini app storage. It is used to run the Service:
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
• Navigator searches: what you looked for on the building plans, even if you found or picked nothing. This tells us which rooms and places are missing. Before saving, the server automatically cuts out anything that looks like a phone number, email address, link, @name or long number. The rest of the text is stored as is, so please do not enter personal details in the search
• Technical context — app version and build number, platform type (device/browser), language and theme, the identifier of the selected group or teacher, notification settings
• An anonymous identifier — a random string (or an irreversible hash that cannot be turned back into your Telegram or MAX profile), used only to tell sessions apart

Separately: if you fill in the "Report a problem" form yourself, the developer receives the text you wrote and, if you left the checkbox on, an anonymised snapshot of the app state — version, device and screen size, language and theme, the selected group, cache state and recent errors. Without your tap this form sends nothing.

What is not sent: your name, contact details, precise location, the contents of your notes, or any other personal data.

The data is processed and stored on the developer's own infrastructure (Grafana, Prometheus and Loki monitoring on the Service's server) and is not shared with third-party services. It is kept for up to 90 days and then deleted automatically.

Statistics collection can be turned off at any time in the app settings — the "Share usage statistics and error reports" item. After turning it off no new data is sent, and anything not yet sent is discarded. In Telegram and VK this choice also carries over to your other devices through the messenger's cloud: once saved there, it takes effect the next time the Service starts. In the app, browser and MAX it has to be made on each device.

5. Sharing data with third parties
The Service does not share, sell or disclose your personal data to third parties. The Service contains no advertising and uses no third-party advertising or analytics SDKs (such as Google Analytics, Firebase or AppMetrica). Anonymous statistics are collected and processed by the developer's own infrastructure (see section 4).

When the Service is launched inside Telegram or MAX, the messenger may pass basic user information (identifier, name, language) under its own rules for mini apps. The name and language are used only at launch to render the interface and are not stored on the servers. The identifier is stored only if you use the bot features described in section 6. This data is not shared with third parties.

6. Data of the Telegram and MAX bots
Attendance. Students' personal data is stored on the developer's server solely for the attendance system used by study group leaders and is not used for anything else. It includes:
• last name, first name and date of birth entered by the group leader, and the student's identifier in the messenger (Telegram or MAX)
• roll call answers: present, absent, excused or not, the time of the answer and the number of taps
• the chat title, its settings and the identifiers of its administrators

This data appears only if an administrator has added the bot to the group chat and entered the students. The date of birth is used for birthday greetings in the chat; the group leader may leave it out or delete it. The list of students and the roll call history are visible only to the administrators of that chat.

Retention: the roll call history is deleted on August 1, after the academic year ends. The list of students and the settings are kept while the bot is a member of the chat and are deleted 30 days after it is removed.

Group choice and notifications. If you chose a group with a bot command or turned on class notifications, the server stores your messenger identifier, the group and the notification settings. The bot also remembers the identifiers of people who have sent it private messages: without this it cannot show group leaders their section. The group choice and this record are deleted when you block the bot, the notification settings when you turn them off.

Questions to the bot. The bot answers questions you send it in private messages, by mentioning it in a chat or in the input field after its name. The question is processed on the developer's server, is not passed to third-party services, including external neural networks. Questions you ask are stored for 90 days together with whether they were answered: this shows the developer what the bot does not know so that it can be improved. Instead of your name and identifier, an anonymised code is recorded: it shows that questions came from the same person, but not who that person is. The chat is not stored, and usernames (@name), links, email addresses and long numbers are cut out of the text. Please do not include personal details in your question. A question from the input field is stored only once you send it to the chat. Before that the bot temporarily keeps it and your identifier in memory so that it can answer after you send it, and only a counter goes into the statistics. To understand a follow-up ("and then?"), the bot keeps in memory and takes into account for 15 minutes what its last answer was about: the kind of question, day, subject, teacher and group. The server gets the weather forecast from Open-Meteo with a single shared request about the weather at the MADI building: it contains no data about you or your question.

7. Permissions
Depending on the form of use, the Service may request the following permissions:
• Internet access — to download the schedule from the МАДИ server (all forms)
• Notifications — for reminders about upcoming lessons (mobile app)
• Local storage — to keep settings and the schedule cache (web version and mini apps)

All permissions are required for the Service to work correctly.

8. Deleting your data
You can delete all local data at any time:
• Mobile app — uninstall the app from your device
• Web version — clear site data for madieasy.spyme.su in your browser settings
• Mini apps — clear the mini app cache in Telegram or MAX settings, or delete the chat with the bot
• Attendance data — ask your group leader to remove you from the list. Your name and answers in past roll calls are kept until August 1; to have them removed earlier, contact the developer (section 11)

The developer keeps no copies of local data and cannot recover it after deletion; on Android only your own Google backup can bring it back.

Anonymous statistics collection can be stopped in the app settings (see section 4). Because the statistics are anonymised and not tied to your identity, individual records cannot be deleted on request — all of them are removed automatically within 90 days in any case.

9. Children
The Service is not intended for children under 12 and does not knowingly collect children's data.

10. Changes to this Policy
The developer may update this Policy. The current version is always available at spyme.su/jobs/madieasy/privacy.html. Users will be notified through the Service about significant changes.

11. Contact
For privacy-related questions you can reach the developer through the "Report a problem" section in the Service, via the @madieasy_bot bot, or through GitHub Issues.

DISCLAIMER (AS IS)
The Service is provided "as is", without warranties of any kind, express or implied, including but not limited to warranties of merchantability, fitness for a particular purpose and non-infringement. The developer is not liable for any damages, direct or indirect, arising from the use of or inability to use the Service, including loss of data. The Service is not an official МАДИ product and is not affiliated with the university.
""".trimIndent()
