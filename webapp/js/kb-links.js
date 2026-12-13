/**
 * Ссылки в ответах базы знаний: `[текст](#/маршрут)` – раздел MadiEasy,
 * `[текст](https://…)` – внешний сайт. Другие адреса остаются текстом.
 * Тот же разбор у сервера (`KnowledgeService.plain`): адрес не идёт в поиск.
 */
const LINK = /\[([^\]\n]+)\]\((#\/[^)\s]*|https:\/\/[^)\s]+)\)/g;

/** Ответ → куски: строки и `{ text, href }`. */
export function answerParts(answer) {
    const parts = [];
    let last = 0;
    for (const m of answer.matchAll(LINK)) {
        if (m.index > last) parts.push(answer.slice(last, m.index));
        parts.push({ text: m[1], href: m[2] });
        last = m.index + m[0].length;
    }
    if (last < answer.length) parts.push(answer.slice(last));
    return parts;
}

/** Ответ без разметки ссылок – для карточки списка. */
export const plainAnswer = (answer) => answer.replace(LINK, '$1');
