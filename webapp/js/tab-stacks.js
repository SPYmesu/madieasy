/**
 * Стеки экранов по вкладкам нижней панели — то же поведение, что у
 * saveState/restoreState навигации в приложении (App.kt):
 *  - у каждой вкладки свой стек, при уходе он сохраняется;
 *  - повторное нажатие на текущую вкладку ведёт к её корню;
 *  - «назад» с корня вкладки ведёт на расписание;
 *  - переход на расписание (выбор группы, корень `#/`) сбрасывает все стеки.
 *
 * Чистая логика без DOM: router.js держит экземпляр и рисует экраны,
 * tab-bar.js переключает вкладки.
 */

export const TABS = ['schedule', 'nav', 'center', 'menu'];

const pathOf = (hash) => hash.replace(/^#/, '').split('?')[0];

/**
 * `rootOf(tab)` — хэш корня вкладки (у кнопки в центре он меняется).
 * `saved` — состояние из прошлой загрузки страницы; берётся, только если
 * оно заканчивается на тот же экран, что открыт сейчас.
 */
export function createTabStacks(rootOf, initialHash, saved = null) {
    let tab;
    let stacks;

    function reset() {
        tab = 'schedule';
        stacks = Object.fromEntries(TABS.map(t => [t, [rootOf(t)]]));
    }

    function tabOf(hash) {
        const path = pathOf(hash);
        if (path === '/nav') return 'nav';
        if (hash === rootOf('center')) return 'center';
        if (path.startsWith('/settings') || path.startsWith('/news') || path === '/ratings' || path === '/materials' || path === '/kb' || path.startsWith('/kb/') || path.startsWith('/rollcall')) return 'menu';
        return 'schedule';
    }

    if (saved && TABS.includes(saved.tab) && saved.stacks?.[saved.tab]?.at(-1) === initialHash) {
        tab = saved.tab;
        stacks = saved.stacks;
    } else {
        reset();
        tab = tabOf(initialHash);
        // Открыли раздел меню или маршрут (обновили страницу, пришли по
        // ссылке): под ним корень вкладки, чтобы «назад» вело туда же, что
        // в приложении. Стартовые экраны сами себе корень.
        stacks[tab] = (tab === 'menu' || tab === 'nav') && initialHash !== rootOf(tab)
            ? [rootOf(tab), initialHash]
            : [initialHash];
    }

    const current = () => stacks[tab].at(-1);

    return {
        get tab() { return tab; },
        current,
        /** Корень текущей вкладки — экран без стрелки «назад». */
        isRoot: () => stacks[tab].length === 1,
        /** Есть ли куда вернуться внутри приложения. */
        canGoBack: () => !(tab === 'schedule' && stacks.schedule.length === 1),

        push(hash) {
            if (pathOf(hash) === '/schedule') reset();
            else if (current() !== hash) stacks[tab].push(hash);
        },
        replace(hash) {
            if (pathOf(hash) === '/schedule') reset();
            else stacks[tab][stacks[tab].length - 1] = hash;
        },
        /** Хэш экрана после «назад» или null, если возвращаться некуда. */
        back() {
            if (stacks[tab].length > 1) {
                stacks[tab].pop();
                return current();
            }
            if (tab !== 'schedule') {
                tab = 'schedule';
                return current();
            }
            return null;
        },
        /** Хэш экрана, который показать после нажатия на вкладку. */
        select(next) {
            if (next === tab) stacks[tab] = [stacks[tab][0]];
            else tab = next;
            return current();
        },
        /** Новый корень вкладки — у кнопки в центре сменили действие. */
        setRoot(t, hash) {
            stacks[t] = [hash];
        },
        toJSON: () => ({ tab, stacks }),
    };
}
