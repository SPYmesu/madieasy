import { el, topBar, scaffold, emptyState } from '../components.js';
import { back } from '../router.js';

/** Универсальная заглушка для экранов, которые ещё не реализованы. */
export function stubScreen(title) {
    return scaffold({
        topBar: topBar({ title, onBack: back }),
        children: [
            emptyState({
                title,
                subtitle: 'Этот экран будет добавлен в Фазе 2 (реализация UI).',
            }),
        ],
    });
}
