/** Старт webapp: сохранённые настройки и выбранный субъект. */
import { store } from './cache.js';

const STORE_KEYS = {
    settings: 'app.settings',
    customColors: 'app.customColors',
    selectedSubject: 'app.selectedSubject',
    selectedGroup: 'app.selectedGroup',
};

// Выбор на этом устройстве удаляли: переносить его с прежней модели больше нельзя.
// { subject } – удаление ещё не закончено, true – закончено.
const REMOVED_KEY = 'app.subjectRemoved';

function removeSubject(subject) {
    // Пометка – первой и сразу: закроют страницу посередине, удаление закончит следующий запуск.
    store.setMark(REMOVED_KEY, { subject });
    store.remove(STORE_KEYS.selectedSubject).then(saved => {
        if (saved !== false && store.getMark(REMOVED_KEY)) store.setMark(REMOVED_KEY, true);
    }).catch(() => {});
    store.remove(STORE_KEYS.selectedGroup);
    // Иначе следующий запуск восстановил бы по ним давний выбор вместо удалённого.
    store.remove('app.educationForm');
    store.remove('app.zaochSelection');
}

/** Субъект → очная группа {id,name} либо null (для производного атома). */
function deriveGroup(subject) {
    return subject && subject.kind === 'group' && Number.isFinite(subject.id)
        ? { id: subject.id, name: subject.name } : null;
}

/** Читает сохранённые настройки в атомы `appState` и дальше сохраняет каждое изменение. */
export async function bootSettings(appState) {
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
    // До чтения: оно само дошлёт удаление, и отметка о нём пропадёт.
    const removed = store.getMark(REMOVED_KEY);
    const subjectRemoved = removed
        || await store.localJson(STORE_KEYS.selectedSubject) === null;
    const [s, cc, saved] = await Promise.all(
        [STORE_KEYS.settings, STORE_KEYS.customColors, STORE_KEYS.selectedSubject].map(read));
    if (s) appState.settings.set(s);
    if (cc) appState.customColors.set(cc);

    // Субъект. Если его ещё нет — миграция со старой модели
    // (selectedGroup + educationForm/zaochSelection).
    let subject = saved;
    // Удаление прервали: выбор тот же – доводим до конца, другой сделан уже после него.
    if (subject && removed?.subject && JSON.stringify(subject) === JSON.stringify(removed.subject)) {
        removeSubject(subject);
        subject = null;
    }
    // Выбор удалён на этом устройстве – мигрировать нечего, и ждать облако незачем.
    if (!subject && !subjectRemoved) {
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
            const previous = last;
            last = v;
            save(v, previous);
        });
    };
    onChange(appState.settings, v => store.setJson(STORE_KEYS.settings, v));
    onChange(appState.customColors, v => {
        if (v) store.setJson(STORE_KEYS.customColors, v);
        else   store.remove(STORE_KEYS.customColors);
    });
    onChange(appState.selectedSubject, (v, previous) => {
        if (v) {
            // Выбрали снова, хоть бы и то же самое: незаконченное удаление его не касается.
            if (store.getMark(REMOVED_KEY)) store.setMark(REMOVED_KEY, true);
            store.setJson(STORE_KEYS.selectedSubject, v);
        } else removeSubject(previous);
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
