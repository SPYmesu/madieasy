/**
 * Точка входа WebApp. Здесь живёт глобальное состояние (настройки,
 * выбранная группа), здесь же подключается роутер и регистрируются
 * экраны.
 */
import { applyTheme, loadTheme, paletteFromParam } from './theme.js';
import { initI18n, loadBundle, setLanguage } from './i18n.js';
import { store } from './cache.js';
import { atom } from './state.js';
import { followGroup } from './notes-pins.js';
import { initRouter, navigate, onBeforeRoute, parseHash, registerScreen } from './router.js';
import { initAnalytics } from './analytics.js';
import { api } from './api.js';
import { loadAllTeachers, teacherHashFromQuery, teacherHref } from './subject.js';
import { parseShareLink, findLinkedTeacher } from './share-link.js';
import {
    platformName, isVkMobile, isAppWebView, ready, startParam, colorScheme, onColorSchemeChange, setVerticalSwipes,
} from './platform.js';

import { renderGroupSelection } from './screens/group-selection.js';
import { renderSchedule }        from './screens/schedule.js';
import { renderSettings }        from './screens/settings.js';
import { renderAppearance, renderThemeEditor } from './screens/appearance.js';
import { renderExamSchedule }    from './screens/exams.js';
import { renderTeacherSearch, renderTeacherSchedule } from './screens/teachers.js';
import { renderCalendar, renderCalendarSetup } from './screens/calendar.js';
import { renderCurriculum, renderCurriculumSetup } from './screens/curriculum.js';
import { renderCompare }         from './screens/compare.js';
import { renderRoomSearch }      from './screens/room-search.js';
import { renderPrivacy }         from './screens/privacy.js';
import { renderNavigation }      from './screens/navigation.js';
import { renderNewsList, renderNewsArticle } from './screens/news.js';
import { renderRatings } from './screens/ratings.js';
import { renderMaterials } from './screens/materials.js';
import { renderKnowledge, renderKnowledgeEntry, kbHashFromQuery } from './screens/knowledge.js';
import { startNotificationSync } from './notifications.js';
import { initTabBar } from './tab-bar.js';

export const appState = {
    settings:        atom({ themeMode: 'DARK', language: 'ru' }),
    customColors:    atom(null),
    // Субъект расписания — зеркало shared ScheduleSubject:
    //   { kind: 'group',      id, name }
    //   { kind: 'extramural', name }
    //   { kind: 'teacher', displayName, fullTimeId, fullTimeName, extramuralKey }
    selectedSubject: atom(null),
    // Производный от субъекта: очная группа либо null. Экраны экзаменов,
    // сравнения, поиска аудиторий работают только с очной группой — им
    // достаточно этого атома, поэтому их не пришлось трогать.
    selectedGroup:   atom(null),
    // Доступна ли indoor-навигация. Определяется рантайм-пробой сервера
    // (см. probeNavAvailability): бэкенд отдаёт каталог корпусов только
    // когда навигация готова. По умолчанию false — пока сигнала нет, вся
    // nav-UI (стрелки «как пройти», экран маршрута, QR-deeplink) скрыта.
    // Включится сама, без релиза, как только сервер начнёт отдавать данные.
    navAvailable:    atom(false),
    // Итог последней загрузки расписания: `{ groupId, days, weekType,
    // error }`. Нужен только форме «Сообщить об ошибке» — по нему сразу
    // видно, пустое расписание пришло или полное. Не сохраняется.
    lastLoad:        atom(null),
    // Дата из ссылки карточки бота (`d20261024-group-…`): расписание при
    // первом показе открывается на ней, а не на сегодня. Одноразовая —
    // экран расписания её забирает и сбрасывает. Не сохраняется.
    openDate:        atom(null),
    // Чужая группа из ссылки бота, открытая на время: `{ kind: 'group', id, name, view: true }`.
    // Расписание показывает её вместо выбранного субъекта, но свой выбор, кэш и записи своей
    // группы не трогает: заметки, события и пины к чужой паре ложатся под id чужой группы и
    // видны снова, когда её откроют. Сбрасывается при уходе с расписания. Не сохраняется.
    viewSubject:     atom(null),
};

const STORE_KEYS = {
    settings: 'app.settings',
    customColors: 'app.customColors',
    selectedSubject: 'app.selectedSubject',
    selectedGroup: 'app.selectedGroup',
};

/** Субъект → очная группа {id,name} либо null (для производного атома). */
function deriveGroup(subject) {
    return subject && subject.kind === 'group' && Number.isFinite(subject.id)
        ? { id: subject.id, name: subject.name } : null;
}

async function bootSettings() {
    // Параллельно и не дольше 4 с, если есть копия на устройстве: после офлайн-сессии
    // ключ сначала досылается в облако, и медленное не уложилось бы в отведённое старту
    // время. Копии нет – ждём облако: без него выбранная группа выглядела бы пропавшей.
    // Опоздавший ответ облака применяем ниже, если за это время ничего не меняли.
    const late = [];
    const read = key => {
        const fromCloud = store.getJson(key, null);
        return Promise.race([
            fromCloud,
            new Promise(done => setTimeout(async () => {
                const local = await store.localJson(key);
                if (local === undefined) return;
                late.push({ key, local, fromCloud });
                done(local);
            }, 4000)),
        ]);
    };
    const [s, cc, saved] = await Promise.all(
        [STORE_KEYS.settings, STORE_KEYS.customColors, STORE_KEYS.selectedSubject].map(read));
    if (s) appState.settings.set(s);
    if (cc) appState.customColors.set(cc);

    // Субъект. Если его ещё нет — миграция со старой модели
    // (selectedGroup + educationForm/zaochSelection).
    let subject = saved;
    // Выбор удалён на этом устройстве – мигрировать нечего, и ждать облако незачем.
    if (!subject && !late.some(l => l.key === STORE_KEYS.selectedSubject)) {
        // Параллельно: по очереди медленное облако не уложилось бы в срок старта.
        const [ef, zs, oldGroup] = await Promise.all(
            ['app.educationForm', 'app.zaochSelection', STORE_KEYS.selectedGroup].map(k => store.getJson(k, null)));
        if (ef === 'extramural' && zs?.group) {
            subject = { kind: 'extramural', name: zs.group };
        } else if (oldGroup && Number.isFinite(oldGroup.id)) {
            subject = { kind: 'group', id: oldGroup.id, name: oldGroup.name };
        }
        if (subject) await store.setJson(STORE_KEYS.selectedSubject, subject);
    }
    if (subject) appState.selectedSubject.set(subject);
    appState.selectedGroup.set(deriveGroup(subject));
    store.flushDirty().catch(() => {});

    // Сохраняем в store на каждое изменение. Подписка отдаёт и текущее, только что
    // прочитанное значение: записать его значило бы затереть облако копией с устройства.
    const onChange = (atom, save) => {
        let last = atom.get();
        atom.subscribe(v => {
            if (v === last) return;
            last = v;
            save(v);
        });
    };
    onChange(appState.settings, v => store.setJson(STORE_KEYS.settings, v));
    onChange(appState.customColors, v => {
        if (v) store.setJson(STORE_KEYS.customColors, v);
        else   store.remove(STORE_KEYS.customColors);
    });
    onChange(appState.selectedSubject, v => {
        if (v) store.setJson(STORE_KEYS.selectedSubject, v);
        else   store.remove(STORE_KEYS.selectedSubject);
        // Держим производный атom в синхроне.
        appState.selectedGroup.set(deriveGroup(v));
    });
    // Производную группу тоже персистим — на неё смотрит analytics
    // (app_started читает app.selectedGroup для панели «Топ групп»).
    onChange(appState.selectedGroup, v => {
        if (v) store.setJson(STORE_KEYS.selectedGroup, v);
        else   store.remove(STORE_KEYS.selectedGroup);
    });

    // Иначе первая же правка настроек ушла бы в облако поверх изменений с другого устройства.
    // Открытый экран не перерисовываем – новый субъект покажет следующий переход.
    const atoms = {
        [STORE_KEYS.settings]: appState.settings,
        [STORE_KEYS.customColors]: appState.customColors,
        [STORE_KEYS.selectedSubject]: appState.selectedSubject,
    };
    for (const { key, local, fromCloud } of late) {
        fromCloud.then(v => {
            if (v != null && atoms[key].get() === local && JSON.stringify(v) !== JSON.stringify(local)) atoms[key].set(v);
        }).catch(() => {});
    }
}

// Палитра приложения, когда webapp открыт в его WebView (`palette=`): экран
// навигатора красится так же, как остальные экраны приложения.
let appPalette = null;

async function applySettingsToUi() {
    const { themeMode, language } = appState.settings.get();
    const customColors = appState.customColors.get();
    const palette = appPalette ? appPalette
                   : themeMode === 'CUSTOM' && customColors ? customColors
                   : themeMode === 'LIGHT' ? 'light'
                   : themeMode === 'SYSTEM' ? colorScheme()
                   : 'dark';
    await applyTheme(palette);
    setLanguage(language);
}

function registerScreens() {
    // Третий аргумент — имя экрана для аналитики; держать в синхроне
    // с composeApp/.../ui/**/TrackScreenView("X").
    registerScreen('/',                     async () => decideRoot(), 'Schedule');
    registerScreen('/groups',               renderGroupSelection,    'GroupSelection');
    registerScreen('/schedule',             renderSchedule,          'Schedule');
    registerScreen('/settings',             renderSettings,          'Settings');
    registerScreen('/settings/appearance',  renderAppearance,        'Appearance');
    registerScreen('/settings/appearance/editor', renderThemeEditor, 'AppearanceEditor');
    registerScreen('/settings/exams',       renderExamSchedule,      'ExamSchedule');
    registerScreen('/settings/teacher-search', renderTeacherSearch,  'TeacherSearch');
    registerScreen('/settings/teacher/{id}', renderTeacherSchedule,  'TeacherSchedule');
    registerScreen('/settings/calendar',    renderCalendar,          'Calendar');
    registerScreen('/settings/calendar/setup', renderCalendarSetup,  'CalendarSetup');
    registerScreen('/settings/curriculum',  renderCurriculum,        'Curriculum');
    registerScreen('/settings/curriculum/setup', renderCurriculumSetup, 'CurriculumSetup');
    registerScreen('/settings/compare',     renderCompare,           'Compare');
    registerScreen('/settings/room',        renderRoomSearch,        'RoomSearch');
    registerScreen('/settings/privacy',     renderPrivacy,           'PrivacyPolicy');
    registerScreen('/news',                 renderNewsList,          'News');
    registerScreen('/news/{slug}',          renderNewsArticle,       'NewsArticle');
    registerScreen('/ratings',              renderRatings,           'Ratings');
    registerScreen('/materials',            renderMaterials,         'Materials');
    registerScreen('/kb',                   renderKnowledge,         'Knowledge');
    registerScreen('/kb/{id}',              renderKnowledgeEntry,    'KnowledgeEntry');
    registerScreen('/nav',                  renderNavigation,        'Navigation');
}

async function decideRoot() {
    // replace, а не push: корень — техническая запись, возвращаться на неё
    // некуда, она сразу редиректит обратно.
    if (appState.selectedSubject.get()) navigate('#/schedule', { replace: true });
    else navigate('#/groups', { replace: true });
    // Пока редирект ещё не отработал, отдаём заглушку — роутер сразу
    // её заменит при следующей итерации.
    const el = document.createElement('section');
    el.className = 'screen';
    const placeholder = document.createElement('div');
    placeholder.className = 'empty-state';
    const sp = document.createElement('div');
    sp.className = 'spinner';
    placeholder.appendChild(sp);
    el.appendChild(placeholder);
    return el;
}

// Используем window.__push, который ставит inline-проверка в index.html.
// Она гарантированно успевает отработать до всего остального JS, даже если
// ниже что-то развалится. В большинстве Telegram-клиентов DevTools нет, и
// этот overlay — единственный способ увидеть, на чём именно споткнулись.
const dbg = {
    step(msg)  { (window.__push || console.log)('· ' + msg); },
    error(msg) { (window.__push || console.error)('!! ' + msg); },
    clear()    { /* лог не чистим — пусть остаётся виден */ },
};
dbg.step('main.js: top-level reached');

async function withTimeout(label, ms, p) {
    return await Promise.race([
        p,
        new Promise((_, rej) => setTimeout(() => rej(new Error(`${label} timeout after ${ms}ms`)), ms)),
    ]);
}

async function main() {
    dbg.step('starting…');

    // Статические JSON не зависят от настроек — запускаем их сразу и
    // параллельно, а не по одному вслед за bootSettings. Результаты
    // кешируются в i18n.js/theme.js, ошибки всплывут ниже в initI18n.
    const assetsReady = Promise.all([loadBundle(), loadTheme()]).catch(() => {});
    const versionInfo = fetch('/assets/generated/version.json').then(r => r.json()).catch(() => null);
    const envInfo = `env=${platformName}`;

    // Признак загрузки внутри нативного WebView приложения (новости /
    // навигация): приложение добавляет ?native=1. В этом режиме webapp не
    // рисует свой topBar — нативный экран уже даёт заголовок и кнопку назад.
    const launchParams = new URLSearchParams(location.search);
    if (isAppWebView) {
        const root = document.documentElement;
        root.classList.add('native-embed');
        // shell=1 — приложение не рисует свою шапку над экраном, её рисуем мы.
        if (launchParams.get('shell') === '1') root.classList.add('app-shell');
        appPalette = paletteFromParam(launchParams.get('palette'));
        // Приложения до 0.7.18 создают WebView с высотой WRAP_CONTENT: начальный
        // блок там нулевой, и ни vh, ни height: 100% не дают высоты — экран
        // маршрута схлопывался в чёрный. innerHeight при этом верный.
        const fitRoot = () => {
            root.style.height = '';
            if (root.getBoundingClientRect().height === 0) root.style.height = `${innerHeight}px`;
        };
        fitRoot();
        addEventListener('resize', fitRoot);
    }

    try { await ready(); } catch (e) { dbg.error('platform.ready: ' + e); }

    // В мобильном клиенте VK его кнопки «о приложении»/«закрыть» висят
    // поверх правого верхнего угла — класс сдвигает действия topBar
    // левее, чтобы не перекрывались (см. components.css).
    if (isVkMobile) document.body.classList.add('vk-mobile');

    dbg.step(`${envInfo} — bootSettings…`);
    await withTimeout('bootSettings', 8000, bootSettings());
    // Язык приложения, открывшего нас в своём WebView.
    const appLanguage = isAppWebView && launchParams.get('lang');
    if (appLanguage) appState.settings.update(s => ({ ...s, language: appLanguage }));

    // Рантайм-проба доступности навигации. Гоняем параллельно с i18n/темой
    // (результат нужен только к моменту роутинга ниже), чтобы не тормозить
    // холодный старт. Каталог корпусов приходит только когда навигация
    // готова; пустой ответ / ошибка / 404 → навигация скрыта.
    const probeNav = () => api.navigation.buildings()
        .then(b => Array.isArray(b) && b.length > 0)
        .catch(() => false);
    const navProbe = probeNav();
    // Не уложившись в 3 с, проба гасила навигацию до перезагрузки. Ждём
    // запоздавший ответ и повторяем с паузой до минуты, пока не ответит.
    // Открытый экран не перерисовываем — стрелки появятся при следующей отрисовке.
    const retryNav = async (probe, pause) => {
        if (await probe) { appState.navAvailable.set(true); return; }
        setTimeout(() => retryNav(probeNav(), Math.min(pause * 2, 60000)), pause);
    };

    // Подключаем телеметрию как можно раньше — чтобы любые ошибки в
    // оставшейся части бутстрапа (фейл загрузки i18n, поломанный
    // theme.json и т.п.) сразу попали в аналитику. Версия лежит в
    // /assets/generated/version.json, читаем best-effort.
    const v = await versionInfo;
    initAnalytics({ appVersion: v?.version, buildNumber: v?.buildNumber }).catch(() => {});

    await withTimeout('assets', 8000, assetsReady).catch(() => {});
    dbg.step(`${envInfo} — i18n…`);
    await withTimeout('initI18n', 8000, initI18n(appState.settings.get().language || 'ru'));

    dbg.step(`${envInfo} — theme…`);
    await withTimeout('applySettingsToUi', 8000, applySettingsToUi());

    appState.settings.subscribe(applySettingsToUi);
    appState.customColors.subscribe(applySettingsToUi);
    // Живое переключение системной темы: VK шлёт VKWebAppUpdateConfig,
    // браузер/Telegram — media query. Перекрашиваемся только в SYSTEM.
    onColorSchemeChange(() => {
        if (appState.settings.get().themeMode === 'SYSTEM') applySettingsToUi();
    });

    const urlParams = new URLSearchParams(location.search);
    // Короткая ссылка «Поделиться» (`/link/<вид>/<токен>`, share-link.js). Экран откроется
    // хэшем ниже, как у старых ссылок с квери. Путь сразу становится `/`, даже если экран
    // не откроется: иначе адрес любого следующего экрана снова вёл бы на эту ссылку.
    const shared = parseShareLink(location.pathname);
    const appPath = shared ? '/' : location.pathname;
    // Цель короткой ссылки – только из токена, как в приложении: дописанные к ней старые
    // `?kb=`/`?teacher=`/`?group=`/`?from=` не должны открыть не то, что сервер показал в превью.
    // Вычищаем их сразу, иначе они переживут перенос в хэш и сработают при перезагрузке.
    // `ref` тоже: метку короткой ссылки аналитика берёт из токена (startupRef), в адрес она не выносится.
    if (shared) {
        for (const key of ['group', 'name', 'teacher', 'ftName', 'exKey', 'from', 'to', 'kb', 'startapp', 'ref']) urlParams.delete(key);
        const rest = urlParams.toString();
        history.replaceState(null, '', appPath + (rest ? '?' + rest : '') + location.hash);
    }
    const legacy = urlParams;
    // Справочник преподавателей – параллельно с пробой навигации, а не после неё.
    const sharedTeachers = shared?.kind === 'prep' ? loadAllTeachers(api, { forShareLink: true, fullTimeOptional: shared.fullTimeId == null }).catch(() => null) : null;
    const groupId = parseInt(urlParams.get('group'), 10);
    const groupName = urlParams.get('name');
    const groupFromUrl = Number.isFinite(groupId) && !!groupName;
    const beforeUrl = appState.selectedSubject.get();
    if (groupFromUrl) {
        // URLSearchParams уже раскодировал: второй decodeURIComponent падал на `%` в имени.
        appState.selectedSubject.set({ kind: 'group', id: groupId, name: groupName });
    }

    // Навигация показывается (стрелки в расписании и экзаменах, кнопка в поиске
    // аудиторий, экран /nav), когда backend отдал каталог корпусов.
    const navFrom = shared?.kind === 'nav' ? shared.from : legacy.get('from');
    const navTo = shared?.kind === 'nav' ? shared.to : legacy.get('to');
    appState.navAvailable.set(await withTimeout('navProbe', 3000, navProbe).catch(() => false));
    if (!appState.navAvailable.get()) retryNav(navProbe, 5000);
    // Навигация не ответила: маршрут короткой ссылки – в `?from=&to=`, как у старых ссылок,
    // чтобы перезагрузка его открыла (путь `/link/…` уже снят).
    if (shared?.kind === 'nav' && !appState.navAvailable.get()) {
        if (navFrom) urlParams.set('from', navFrom);
        if (navTo) urlParams.set('to', navTo);
        history.replaceState(null, '', appPath + '?' + urlParams.toString() + location.hash);
    }

    // QR-сценарий: гость кликнул прямую ссылку вида
    // `https://madieasy.ru/?from=...&to=...` без хэш-роута.
    // Hash в превью мессенджеров обрезается, поэтому ссылку шарим
    // в query — а здесь переносим параметры в хэш и идём на /nav.
    if ((navFrom || navTo) && appState.navAvailable.get()) {
        const q = new URLSearchParams();
        if (navFrom) q.set('from', navFrom);
        if (navTo) q.set('to', navTo);
        // from/to вычищаем из query после переноса в hash: navigation.js
        // пишет маршрут только в hash, а оставшийся `?from=&to=` копится
        // рядом и накладывается на последующие переходы. Прочие параметры
        // (ref=… для атрибуции) сохраняем.
        urlParams.delete('from');
        urlParams.delete('to');
        const rest = urlParams.toString();
        history.replaceState(null, '', appPath + (rest ? '?' + rest : '') + '#/nav?' + q.toString());
    }

    // Ссылка «Поделиться» преподавателя: в короткой только id, имена – из того же
    // справочника, что в поиске; старая `/?teacher=<id>&name=…` несёт их сама.
    // Переносим в хэш его расписания так же, как маршрут.
    let teacherHash = groupFromUrl ? null : teacherHashFromQuery(legacy);
    if (sharedTeachers) {
        const all = await withTimeout('sharedTeacher', 8000, sharedTeachers).catch(() => null);
        const found = all && findLinkedTeacher(shared, all);
        // Как в приложении: справочник не загрузился или человека нет – поиск преподавателей.
        teacherHash = found ? teacherHref(found) : '#/settings/teacher-search';
    }
    if (teacherHash) {
        for (const key of ['teacher', 'name', 'ftName', 'exKey']) urlParams.delete(key);
        const rest = urlParams.toString();
        history.replaceState(null, '', appPath + (rest ? '?' + rest : '') + teacherHash);
    }

    // Ссылка «Поделиться» вопроса базы знаний: короткая или старая `/?kb=<id>`.
    const kbHash = shared?.kind === 'kb' ? `#/kb/${shared.id}` : kbHashFromQuery(legacy);
    if (kbHash) {
        urlParams.delete('kb');
        const rest = urlParams.toString();
        history.replaceState(null, '', appPath + (rest ? '?' + rest : '') + kbHash);
    }

    // Карточка бота несёт свою дату спереди: `d20261024-group-1234`.
    // Спереди — потому что в base64 имени заочной группы бывают `-` и `_`.
    // У короткой ссылки и `?startapp=` не меняет цель: путь `/link/…` мог остаться в адресе.
    let deepLink = shared ? null : startParam();
    const dated = /^d(\d{4})(\d{2})(\d{2})-/.exec(deepLink || '');
    if (dated) deepLink = deepLink.slice(dated[0].length);
    // Группа из ссылки: выставляем, если своей ещё нет; если своя другая – показываем
    // ссылочную на время, не меняя домашнюю. Дату применяем, только если на экране
    // именно эта группа – иначе человек из другой группы увидел бы своё расписание
    // на чужую дату.
    let linked = null;
    if (deepLink && deepLink.startsWith('group-')) {
        const id = parseInt(deepLink.slice('group-'.length), 10);
        if (Number.isFinite(id)) {
            linked = s => s?.kind === 'group' && s.id === id;
            const own = appState.selectedSubject.get();
            if (!own) appState.selectedSubject.set({ kind: 'group', id, name: '#' + id });
            // Имя-заглушка: справочник групп экран расписания грузит сам, подставит имя
            // и вернёт свою группу, если такого id нет. Старт его не ждёт.
            else if (!linked(own)) appState.viewSubject.set({ kind: 'group', id, name: '#' + id, view: true });
        }
    }
    // Заочная группа со страницы /raspisanie: имя кириллическое, а Telegram
    // пропускает в startapp только латиницу — поэтому оно в base64url.
    if (deepLink && deepLink.startsWith('zgroup-')) {
        try {
            const b64 = deepLink.slice('zgroup-'.length).replace(/-/g, '+').replace(/_/g, '/');
            const name = new TextDecoder().decode(Uint8Array.from(atob(b64), c => c.charCodeAt(0)));
            if (name) {
                linked = s => s?.kind === 'extramural' && s.name === name;
                const own = appState.selectedSubject.get();
                if (!own) appState.selectedSubject.set({ kind: 'extramural', name });
                else if (!linked(own)) appState.viewSubject.set({ kind: 'extramural', name, view: true });
            }
        } catch { /* битая ссылка — открываем как обычно */ }
    }
    if (dated && linked?.(appState.viewSubject.get() ?? appState.selectedSubject.get())) {
        const date = new Date(+dated[1], +dated[2] - 1, +dated[3]);
        if (date.getDate() === +dated[3]) appState.openDate.set(date);
    }
    if (deepLink && deepLink.startsWith('teacher-')) {
        const id = parseInt(deepLink.slice('teacher-'.length), 10);
        if (Number.isFinite(id) && !appState.selectedSubject.get()) selectTeacherById(id);
    }

    dbg.step(`${envInfo} — routing…`);
    // Иконка на главном экране, добавленная со страницы выбора группы,
    // каждый раз открывает её же. Если группа уже выбрана — стартуем как
    // обычно, с расписания.
    if (location.hash.startsWith('#/groups') && appState.selectedSubject.get()) {
        history.replaceState(null, '', location.pathname + location.search + '#/');
    }
    registerScreens();
    // Включённые уведомления бота переезжают вместе со сменой группы.
    startNotificationSync();
    // На карте навигации свайп вниз двигает схему, а не сворачивает Telegram.
    onBeforeRoute(route => setVerticalSwipes(!route.path.startsWith('/nav')));
    // Чужая группа из ссылки живёт, пока открыто расписание; ушёл – вернётся своя.
    onBeforeRoute(route => {
        if (['/', '/schedule'].includes(route.path) || !appState.viewSubject.get()) return;
        appState.viewSubject.set(null);
        // Дата из ссылки относилась к чужой группе – своей её не подставлять.
        appState.openDate.set(null);
    });
    initTabBar();
    initRouter();
    // Гость, попавший на /nav по QR, группы не выбирал — лезть за
    // списком групп ему бессмысленно.
    if (groupFromUrl || !(location.hash.startsWith('#/nav') && appState.navAvailable.get())) {
        // Fire-and-forget самоисцеление: имя вида `#NNNN` означает, что
        // мы получили id из deep-link или из старого state, а настоящего
        // имени у нас нет. Имя из `?group=&name=` тоже не проверено:
        // ссылкой с выдуманным именем подменяли группу. Берём имя из
        // /api/groups; если id не существует, сбрасываем выбор и кидаем
        // пользователя на GroupSelection.
        healPlaceholderGroup(groupFromUrl, beforeUrl);
    }
    dbg.clear();
}

function healPlaceholderGroup(fromUrl, before) {
    const subj = appState.selectedSubject.get();
    if (!subj || subj.kind !== 'group' || typeof subj.name !== 'string') return;
    if (!fromUrl && !subj.name.startsWith('#')) return;
    api.groups().then(groups => {
        // Пока шёл запрос, выбрали другое – ответ про старую группу ему не указ.
        if (appState.selectedSubject.get() !== subj) return;
        const found = groups.find(g => g.id === subj.id);
        if (found?.name) {
            // Свой прежний id ещё живой – значит, это не он сменился, записи остаются при нём.
            if (fromUrl && !groups.some(g => g.id === before?.id)) followGroup(before, found);
            if (found.name !== subj.name) appState.selectedSubject.set({ kind: 'group', id: subj.id, name: found.name });
        } else {
            appState.selectedSubject.set(null);
            // Уводим только с расписания пропавшей группы: открытую ссылку (вопрос, маршрут)
            // или экран, куда человек успел уйти, пока шёл запрос, не перебиваем.
            // Путь – как его видит роутер: в Telegram хэш занят `#tgWebAppData=…`, это тоже корень.
            if (['/', '/schedule'].includes(parseHash().path)) navigate('#/groups');
        }
    }).catch(() => {});
}

// Расписанию преподавателя нужно имя, а в ссылке только id — заглушкой,
// как у группы, не обойтись. Выбор ставим, когда придёт список.
function selectTeacherById(id) {
    loadAllTeachers(api).then(all => {
        const found = all.find(t => t.fullTimeId === id);
        if (!found || appState.selectedSubject.get()) return;
        appState.selectedSubject.set(found);
        navigate('#/schedule', { replace: true });
    }).catch(() => {});
}

main().catch((err) => {
    dbg.error('bootstrap: ' + (err?.stack || err?.message || err));
    // Экран уже нарисован — заставки нет, и функция ничего не тронет.
    window.__bootFailed?.();
});
