/** Старт webapp: сохранённые настройки и выбранный субъект. */
import { store, CACHE_KEYS } from './cache.js';

const STORE_KEYS = {
    settings: 'app.settings',
    customColors: 'app.customColors',
    selectedSubject: 'app.selectedSubject',
    selectedGroup: 'app.selectedGroup',
};

// Выбор на этом устройстве удаляли: переносить его с прежней модели больше нельзя.
// { subjects, id, picked } – удаление `subjects` ещё не закончено, старт вместо них показывает
// выбранное после (`picked`) или ничего; true – закончено.
const REMOVED_KEY = 'app.subjectRemoved';

/** Пометка всё та же: её не сменили ни следующий выбор, ни другая вкладка. */
const isCurrent = mark => JSON.stringify(store.getMark(REMOVED_KEY)) === JSON.stringify(mark);

/** Пометка `mark` отработала, когда `write` легла. Поставленную позже не трогает. */
function finishRemoval(mark, write) {
    write.then(saved => {
        if (saved !== false && mark?.id && isCurrent(mark)) store.setMark(REMOVED_KEY, true);
    }).catch(() => {});
}

/** Новый выбор, хоть бы и тот же самый, отменяет незаконченное удаление `mark`. */
function saveSubject(subject, mark) {
    // В пометку – сразу: закроют страницу, пока выбор пишется, и старт не отличил бы его от удалённого.
    const pending = mark?.id ? { ...mark, picked: subject } : null;
    if (pending) store.setMark(REMOVED_KEY, pending);
    finishRemoval(pending, store.setJson(STORE_KEYS.selectedSubject, subject));
    const group = deriveGroup(subject);
    // На неё смотрит analytics (app_started читает app.selectedGroup для панели «Топ групп»).
    if (group) store.setJson(STORE_KEYS.selectedGroup, group);
    else store.remove(STORE_KEYS.selectedGroup);
}

function removeSubject(subject) {
    // Прошлое удаление не закончено – в хранилище может лежать ещё тот выбор.
    const mark = {
        subjects: [...(store.getMark(REMOVED_KEY)?.subjects || []), subject],
        id: Math.random().toString(36).slice(2),
    };
    // Пометка – первой и сразу: страницу могут закрыть посередине.
    store.setMark(REMOVED_KEY, mark);
    finishRemoval(mark, store.remove(STORE_KEYS.selectedSubject));
    store.remove(STORE_KEYS.selectedGroup);
    // Иначе следующий запуск восстановил бы по ним давний выбор вместо удалённого.
    store.remove('app.educationForm');
    store.remove('app.zaochSelection');
}

/** Субъект → очная группа {id,name} либо null (для производного атома). */
function deriveGroup(subject) {
    return subject && subject.kind === 'group' && Number.isFinite(subject.id)
        ? { id: subject.id, name: subject.name, ...(subject.linkName && { linkName: subject.linkName }) } : null;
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
                late.push({ key, fromCloud });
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
    // Удаление прервали. Выбор тот же – не показываем, но и не удаляем: в облаке к этому мигу
    // мог появиться новый, с другого устройства. Другой выбор сделан уже после удаления.
    const isRemoved = v => v != null && !!removed?.subjects?.some(s => JSON.stringify(s) === JSON.stringify(v));
    // `stored` – что лежит в хранилище на самом деле, а не копия, взятая вместо медленного облака.
    const settleRemoval = stored => {
        if (!removed?.id || !isCurrent(removed)) return;
        const gone = stored == null;
        // Выбранное после удаления записать тогда не успели.
        if (removed.picked && (gone || isRemoved(stored))) saveSubject(removed.picked, removed);
        // Удаление дошло или выбор уже другой. Без облака пустота ничего не доказывает.
        else if (gone ? !store.cloudLost() : !isRemoved(stored)) store.setMark(REMOVED_KEY, true);
    };
    if (removed?.id && (subject == null || isRemoved(subject))) subject = removed.picked ?? null;
    if (!late.some(l => l.key === STORE_KEYS.selectedSubject)) settleRemoval(saved);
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

    // Опоздавшие ответы облака: пришли оттуда, обратно их не пишем – там уже могло быть новее.
    const fromStore = new WeakSet();
    // Сохраняем в store на каждое изменение. Подписка отдаёт и текущее, только что
    // прочитанное значение: записать его значило бы затереть облако копией с устройства.
    // Что меняли после старта, опоздавший ответ не трогает – даже если вернули как было.
    const touched = new Set();
    const onChange = (atom, save) => {
        let last = atom.get();
        atom.subscribe(v => {
            if (v === last) return;
            const previous = last;
            last = v;
            touched.add(atom);
            if (!fromStore.has(v)) save(v, previous);
        });
    };
    onChange(appState.settings, v => store.setJson(STORE_KEYS.settings, v));
    onChange(appState.customColors, v => {
        if (v) store.setJson(STORE_KEYS.customColors, v);
        else   store.remove(STORE_KEYS.customColors);
    });
    onChange(appState.selectedSubject, (v, previous) => {
        // Другой группе достался id прежней, а в кэше прежних версий имени нет – только этот id.
        // `#<id>` – та же группа до ответа справочника.
        if (v?.kind === 'group' && previous?.id === v.id && previous.name !== v.name
            && !previous.name.startsWith('#')) store.remove(CACHE_KEYS.schedule);
        if (v) saveSubject(v, store.getMark(REMOVED_KEY));
        else removeSubject(previous);
    });
    // Держим производный атом в синхроне.
    appState.selectedSubject.subscribe(v => {
        const group = deriveGroup(v);
        if (JSON.stringify(group) !== JSON.stringify(appState.selectedGroup.get())) appState.selectedGroup.set(group);
    });

    // Иначе первая же правка настроек ушла бы в облако поверх изменений с другого устройства.
    // Открытый экран не перерисовываем – новый субъект покажет следующий переход.
    const atoms = {
        [STORE_KEYS.settings]: appState.settings,
        [STORE_KEYS.customColors]: appState.customColors,
        [STORE_KEYS.selectedSubject]: appState.selectedSubject,
    };
    for (const { key, fromCloud } of late) {
        fromCloud.then(v => {
            if (touched.has(atoms[key])) return;
            if (key === STORE_KEYS.selectedSubject) {
                settleRemoval(v);
                if (isRemoved(v)) return;
            }
            if (v == null || JSON.stringify(v) === JSON.stringify(atoms[key].get())) return;
            fromStore.add(v);
            atoms[key].set(v);
        }).catch(() => {});
    }
}
