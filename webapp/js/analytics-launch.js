// Id и отказ от аналитики, которые страница получает в адресе запуска (`aid`,
// `analytics=0`). Принимаются только от своих: WebView приложения (`native=1`)
// передаёт id приложения, иконка на главном экране iOS — id из Safari через
// start_url своего манифеста (StaticRoutes.kt). В обычной вкладке параметры
// не берутся: пересланная ссылка склеивала бы в одного разных людей.
const UUID = '[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}';
const APP_ID = new RegExp(`^${UUID}$`);
const WEB_ID = new RegExp(`^web-${UUID}$`);

/**
 * `search` — новая query-строка без этих параметров, если адрес надо
 * почистить, иначе null. В WebView адрес никто не видит и не пересылает,
 * там параметры остаются: перезагрузка страницы не потеряет отказ.
 */
export function launchAnalytics(search, { native, standalone }) {
    const q = new URLSearchParams(search);
    const pattern = native ? APP_ID : standalone ? WEB_ID : null;
    const id = q.get('aid') || '';
    const result = {
        id: pattern?.test(id) ? id : null,
        optOut: !!pattern && q.get('analytics') === '0',
        search: null,
    };
    if (!native && (q.has('aid') || q.has('analytics'))) {
        q.delete('aid');
        q.delete('analytics');
        const rest = q.toString();
        result.search = rest ? '?' + rest : '';
    }
    return result;
}
