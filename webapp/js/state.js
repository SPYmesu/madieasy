/**
 * Маленький реактивный store по мотивам StateFlow из Compose. Каждый
 * `Atom` хранит одно значение, подписчики вызываются при изменении.
 *
 *   const counter = atom(0);
 *   counter.subscribe(v => console.log('count', v));
 *   counter.set(counter.get() + 1);
 */
export function atom(initial) {
    let value = initial;
    const target = new EventTarget();
    const evt = 'change';
    return {
        get() { return value; },
        set(next) {
            if (next === value) return;
            value = next;
            target.dispatchEvent(new Event(evt));
        },
        update(fn) {
            this.set(fn(value));
        },
        subscribe(listener) {
            const handler = () => listener(value);
            target.addEventListener(evt, handler);
            // Сразу отдаём подписчику текущее значение, чтобы ему не
            // приходилось делать отдельный .get() после подписки.
            queueMicrotask(() => listener(value));
            return () => target.removeEventListener(evt, handler);
        },
    };
}

/** Склеивает несколько атомов в один производный атом. */
export function derived(atoms, combine) {
    let value = combine(atoms.map(a => a.get()));
    const target = new EventTarget();
    const evt = 'change';
    atoms.forEach(a => a.subscribe(() => {
        const next = combine(atoms.map(x => x.get()));
        if (next !== value) {
            value = next;
            target.dispatchEvent(new Event(evt));
        }
    }));
    return {
        get() { return value; },
        subscribe(listener) {
            const handler = () => listener(value);
            target.addEventListener(evt, handler);
            queueMicrotask(() => listener(value));
            return () => target.removeEventListener(evt, handler);
        },
    };
}
