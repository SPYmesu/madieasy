// Список групп со звёздочками – зеркало mobile GroupList + FavoriteGroupRepository.
import { el, iconButton } from './components.js';
import { store } from './cache.js';
import { t } from './i18n.js';
import { icons } from './icons.js';

const FAVORITES_KEY = 'app.favoriteGroups';

/** Имена избранных групп. id не храним: у очной группы он может смениться, актуальный – в списке групп. */
export async function loadFavoriteGroups() {
    return new Set(await store.getJson(FAVORITES_KEY, []).catch(() => []) || []);
}

/** Меняет [favorites] сразу, а в хранилище правит последнюю сохранённую версию: её могла записать другая вкладка. */
export function toggleFavoriteGroup(favorites, name) {
    const add = !favorites.has(name);
    const change = set => { if (add) set.add(name); else set.delete(name); return set; };
    const shown = [...favorites];
    change(favorites);
    return store.updateJson(FAVORITES_KEY, saved => [...change(new Set(saved || shown))]);
}

// По имени группы, а не по карточке: пока звезда сохраняется, поиск строит карточки заново.
const lastSaves = new Map();
const painters = new Map();

/**
 * Карточки групп; пока поиск пуст, избранные стоят сверху. Звёздочка порядок сразу не меняет:
 * карточка не уезжает из-под пальца, и случайное нажатие можно отменить.
 */
export function groupCards({ groups, favorites, searching, onSelect }) {
    const top = searching ? [] : groups.filter(g => favorites.has(g.name));
    const rest = top.length ? groups.filter(g => !favorites.has(g.name)) : groups;
    const card = (g, highlighted) => {
        const star = iconButton({
            label: t('favoriteGroup'),
            onClick: async () => {
                const saving = toggleFavoriteGroup(favorites, g.name).catch(() => false);
                lastSaves.set(g.name, saving);
                paint();
                // Не сохранилось – возвращаем звезду к записанному, если её с тех пор не нажали снова.
                if (await saving !== false) return;
                const stored = await loadFavoriteGroups();
                if (saving !== lastSaves.get(g.name)) return;
                if (stored.has(g.name)) favorites.add(g.name); else favorites.delete(g.name);
                painters.get(g.name)();
            },
        });
        const paint = () => {
            const on = favorites.has(g.name);
            star.replaceChildren(on ? icons.star() : icons.starOutline());
            star.classList.toggle('starred', on);
            star.setAttribute('aria-pressed', String(on));
        };
        painters.set(g.name, paint);
        paint();
        return el('div.group-row', null,
            el(`button.card.clickable.group-card${highlighted ? '.favorite' : ''}`, { type: 'button', onClick: () => onSelect(g) },
                el('span.group-card-col', null,
                    el('span.group-name', null, g.name),
                    g.isExtramural ? el('span.group-sub', null, t('educationExtramural')) : null,
                )),
            star,
        );
    };
    return [
        top.length ? el('div.section-title', null, '★') : null,
        ...top.map(g => card(g, true)),
        ...rest.map(g => card(g, false)),
    ].filter(Boolean);
}
