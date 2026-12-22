/** Старт webapp: сохранённые настройки и выбранный субъект. */
import { store } from './cache.js';

const STORE_KEYS = {
    settings: 'app.settings',
    customColors: 'app.customColors',
    selectedSubject: 'app.selectedSubject',
    selectedGroup: 'app.selectedGroup',
};

// Выбор на этом устройстве удаляли: переносить его с прежней модели больше нельзя.
const REMOVED_KEY = 'app.subjectRemoved';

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
    const subjectRemoved = store.getMark(REMOVED_KEY)
        || await store.localJson(STORE_KEYS.selectedSubject) === null;
    const [s, cc, saved] = await Promise.all(
        [STORE_KEYS.settings, STORE_KEYS.customColors, STORE_KEYS.selectedSubject].map(read));
    if (s) appState.settings.set(s);
    if (cc) appState.customColors.set(cc);

    // Субъект. Если его ещё нет — миграция со старой модели
    // (selectedGroup + educationForm/zaochSelection).
    let subject = saved;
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
        else {
            // Первой и сразу: закроют страницу посреди удалений, давние ключи останутся.
            store.setMark(REMOVED_KEY, true);
            store.remove(STORE_KEYS.selectedSubject);
            // Иначе следующий запуск восстановил бы по ним давний выбор вместо удалённого.
            store.remove('app.educationForm');
            store.remove('app.zaochSelection');
        }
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
