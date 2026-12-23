// Зимнее оформление расписания: снег оседает на плитках дней и карточках пар,
// стряхивается при смене недели и нажатии на день. Зеркало ui/winter/Snowfall.kt.

/** С 25 ноября по 1 марта включительно. */
export function isWinterSeason(d = new Date()) {
    const m = d.getMonth() + 1, day = d.getDate();
    return m === 12 || m === 1 || m === 2 || (m === 11 && day >= 25) || (m === 3 && day === 1);
}

/** Настройка «Зимнее оформление» по умолчанию включена. */
export function winterEnabled(settings, d = new Date()) {
    return settings?.winterDecor !== false && isWinterSeason(d);
}

/** Гирлянда под плитками дней: провода и лампочки рисует CSS (.garland). */
export function garlandEl() {
    const g = document.createElement('div');
    g.className = 'garland';
    g.setAttribute('aria-hidden', 'true');
    for (let i = 0; i < 7; i++) g.appendChild(document.createElement('span'));
    return g;
}

const COL = 2;            // ширина столбика снега, px
const SNOW_MIN = 0.3;     // тоньше не рисуем
const MIN_RUN = 3;        // кусок уже стольких столбиков не рисуем: в углах он мерцает
const DAY = { max: 9, catchP: 0.9, slope: 1.1 };
const CARD = { max: 4.5, catchP: 0.55, slope: 0.35 };   // на парах тонкий рыхлый слой
const BAR = { max: 7, catchP: 1, slope: 0.5 };          // нижнее меню ловит всё, что до него долетело
const KINDS = { day: DAY, card: CARD, bar: BAR };
const rnd = (a, b) => a + Math.random() * (b - a);

// У каждого дня свой сугроб: вершина смещена, по гребню пара бугров.
function dayShape(n) {
    const height = rnd(0.55, 1), peak = rnd(0.15, 0.85), freq = rnd(1.5, 3), ph = rnd(0, 6.3);
    return Array.from({ length: n }, (_, i) => {
        const u = i / Math.max(1, n - 1);
        return Math.max(0.3, Math.min(1, height * (1 - 0.7 * Math.abs(u - peak)) + 0.15 * Math.sin(u * freq * 2 * Math.PI + ph)));
    });
}

/** Меню ловит всё и быстро заполняется до предела, поэтому неровный сам предел: бугры разной высоты по всей длине. */
export function barShape(n) {
    const f1 = rnd(2, 3.5), f2 = rnd(5, 8), p1 = rnd(0, 6.3), p2 = rnd(0, 6.3);
    return Array.from({ length: n }, (_, i) => {
        const a = i / Math.max(1, n - 1) * 2 * Math.PI;
        return Math.max(0.2, Math.min(1, 0.58 + 0.27 * Math.sin(a * f1 + p1) + 0.17 * Math.sin(a * f2 + p2)));
    });
}

// Столбики поверхности: drop – на сколько верх ниже края (на углах он уходит вниз
// по дуге скругления), cap – сколько снега держит столбик.
function makeSurface(cfg, radius, w) {
    const n = Math.ceil(w / COL);
    const shape = cfg === DAY ? dayShape(n) : cfg === BAR ? barShape(n) : null;
    const drop = new Float32Array(n), cap = new Float32Array(n);
    for (let i = 0; i < n; i++) {
        const d = Math.min(i * COL + COL / 2, w - i * COL - COL / 2);
        if (d < radius) { const dx = radius - d; drop[i] = radius - Math.sqrt(radius * radius - dx * dx); }
        // на крутом скате угла снег не держится
        cap[i] = cfg.max * Math.pow(Math.max(0, Math.min(1, (d - 2) / (radius * 0.9))), 0.8) * (shape ? shape[i] : 1);
    }
    return { cfg, w, radius, n, h: new Float32Array(n), drop, cap, x: 0, y: 0, hgt: 0, visible: false, frame: 0 };
}

/**
 * Запускает снег поверх экрана. `surfaces()` каждый кадр отдаёт поверхности
 * [{ key, el, kind: 'day' | 'card' | 'bar' }]; снег хранится по ключу, поэтому
 * переживает перерисовку DOM. Плитка дня пропала (сменилась неделя) – её
 * снег осыпается с последнего места. `clipTop()` – граница, выше которой
 * карточки уехали под липкую полосу дней; `skyTop()` – откуда идёт снег
 * (низ шапки экрана).
 */
export function attachSnow(surfaces, clipTop, skyTop) {
    if (matchMedia('(prefers-reduced-motion: reduce)').matches) return { shake() {}, dispose() {} };

    const canvas = document.createElement('canvas');
    canvas.className = 'snow-layer';
    canvas.setAttribute('aria-hidden', 'true');
    document.body.appendChild(canvas);
    const ctx = canvas.getContext('2d');
    let W = 0, H = 0, dpr = 1;
    // Размер – по самому холсту: innerWidth на ПК включает полосу прокрутки,
    // и картинка сжималась бы на её ширину. Полоса появляется и без resize окна.
    const resize = () => {
        W = canvas.clientWidth; H = canvas.clientHeight; dpr = devicePixelRatio || 1;
        canvas.width = Math.round(W * dpr); canvas.height = Math.round(H * dpr);
    };
    resize();
    const ro = new ResizeObserver(resize);
    ro.observe(canvas);
    addEventListener('resize', resize);

    const bg = getComputedStyle(document.documentElement).getPropertyValue('--md-background').trim();
    const light = luminance(bg) > 0.5;
    const snowColor = light ? '#DCE7F4' : '#F4F8FC';
    const flakeRgb = light ? '160,185,215' : '240,246,252';
    const capShadow = light ? 'rgba(30,60,110,.55)' : 'rgba(0,0,0,.45)';

    const map = new Map();     // key → поверхность из makeSurface
    const bits = [];           // стряхнутые и сползшие комья
    let frameNo = 0, sky = 0;

    const baseY = (s, i) => s.y + s.drop[i];

    function deposit(s, i, amount) {
        const k = [0.25, 0.6, 1, 0.6, 0.25];
        for (let j = -2; j <= 2; j++) {
            const c = i + j;
            if (c < 0 || c >= s.n) continue;
            s.h[c] += amount * k[j + 2] * 0.45;
            const over = s.h[c] - s.cap[c];
            if (over > 0) {
                s.h[c] -= over;
                if (over > 0.5 && Math.random() < 0.3) {      // лишнее сползает с края
                    const edge = c < s.n / 2 ? -1 : 1;
                    bits.push({ x: s.x + c * COL, y: baseY(s, c) - 1, vx: edge * rnd(0.1, 0.3), vy: 0, s: rnd(1, 1.8) });
                }
            }
        }
    }
    function relax(s) {         // угол естественного откоса
        const h = s.h, cap = s.cap, slope = s.cfg.slope;
        for (let i = 0; i < s.n - 1; i++) {
            const d = h[i] - h[i + 1];
            if (Math.abs(d) > slope) {
                const m = (d - Math.sign(d) * slope) * 0.25;
                // выше предела не сдвигаем: иначе угол то засыпает, то срезает
                h[i] = Math.min(h[i] - m, cap[i]);
                h[i + 1] = Math.min(h[i + 1] + m, cap[i + 1]);
            }
        }
    }
    function shed(s, frac, vx) {
        for (let i = 0; i < s.n; i++) {
            const take = s.h[i] * frac;
            s.h[i] -= take;
            for (let n = Math.round(take / 1.3); n > 0; n--) {
                const clump = Math.random() < 0.12;
                // стряхнутое на плитки дней не возвращается: иначе новая неделя тут же ловит его обратно
                bits.push({ x: s.x + i * COL + rnd(0, COL), y: baseY(s, i) - rnd(0, take + 1),
                            vx: vx + rnd(-0.12, 0.12), vy: rnd(-0.35, 0.1), s: clump ? rnd(2.4, 3.6) : rnd(1, 2.2), shaken: true });
            }
        }
    }

    function sync() {
        frameNo++;
        const top = clipTop();
        sky = Math.max(0, skyTop());
        for (const { key, el, kind } of surfaces()) {
            const r = el.getBoundingClientRect();
            if (r.width < 8) continue;
            let s = map.get(key);
            if (!s || Math.abs(s.w - r.width) > COL) {
                // скругление берём у самой плитки: у карточек, дней и меню оно разное
                const radius = parseFloat(getComputedStyle(el).borderTopLeftRadius) || 12;
                s = makeSurface(KINDS[kind], radius, r.width);
                map.set(key, s);
                // первые полсекунды экрана сугробы уже лежат; появившееся позже начинает с нуля
                if (frameNo <= 30) seed(s);
            }
            s.x = r.left; s.y = r.top; s.hgt = r.height; s.frame = frameNo;
            s.visible = r.bottom > 0 && r.top < H && (s.cfg !== CARD || r.top >= top);
        }
        for (const [key, s] of map) {
            if (s.frame === frameNo) continue;
            if (s.cfg === DAY) shed(s, 1, rnd(-0.3, 0.3));
            map.delete(key);
        }
    }
    // первый кадр экрана: сугробы уже лежат, на парах и меню редкие пятна
    function seed(s) {
        if (s.cfg === DAY) {
            const ph = Math.random() * 10;
            for (let i = 0; i < s.n; i++) s.h[i] = s.cap[i] * (0.72 + 0.2 * Math.sin(i * 0.55 + ph));
            for (let k = 0; k < 6; k++) relax(s);
        } else {
            for (let p = 0; p < s.n / 6; p++) deposit(s, Math.floor(rnd(0, s.n)), rnd(1.5, 4));
            for (let k = 0; k < 15; k++) relax(s);
        }
    }

    function landOn(px, py, ny, catchMul, cardsOnly) {
        for (const s of map.values()) {
            if (!s.visible || (cardsOnly && s.cfg === DAY)) continue;
            const i = Math.floor((px - s.x) / COL);
            if (i < 0 || i >= s.n) continue;
            const surf = baseY(s, i) - s.h[i];
            // сквозь нижнее меню снег не пролетает
            const p = s.cfg === BAR ? 1 : s.cfg.catchP * catchMul;
            if (py < surf && ny >= surf && Math.random() < p) return { s, i };
        }
        return null;
    }

    function drawCap(s) {
        const h = s.h, n = s.n;
        const x = i => s.x + i * COL + COL / 2;
        ctx.beginPath();
        let any = false;
        // Каждый лежащий кусок – свой контур. Где снега нет, не рисуем ничего:
        // контур нулевой высоты сглаживание превращает в белый волосок.
        for (let a = 0; a < n; a++) {
            if (h[a] <= SNOW_MIN) continue;
            let b = a;
            while (b + 1 < n && h[b + 1] > SNOW_MIN) b++;
            if (b - a + 1 >= MIN_RUN) {
                any = true;
                ctx.moveTo(x(a) - COL / 2, baseY(s, a));
                for (let i = a; i <= b; i++) ctx.lineTo(x(i), baseY(s, i) - h[i]);
                ctx.lineTo(x(b) + COL / 2, baseY(s, b));
                // нижняя кромка идёт по контуру плитки и чуть нависает там, где снега много
                for (let i = b; i >= a; i--) ctx.lineTo(x(i), baseY(s, i) + Math.min(2.6, h[i] * 0.32));
                ctx.closePath();
            }
            a = b;
        }
        if (!any) return;
        // тень – тот же контур на пиксель ниже: дешевле shadowBlur и так же в мобилке
        ctx.save(); ctx.translate(0, 1); ctx.fillStyle = capShadow; ctx.fill(); ctx.restore();
        ctx.fillStyle = snowColor; ctx.fill();
    }

    sync();
    const area = W * H / (390 * 760);
    const flakes = Array.from({ length: Math.round(Math.min(90, Math.max(24, 46 * area))) }, () => newFlake(rnd(sky - 20, H)));
    function newFlake(y) {
        return { x: rnd(0, W), y, vy: rnd(0.35, 0.9), s: rnd(1.2, 3), ph: rnd(0, 6.3), amp: rnd(0.15, 0.45), a: rnd(0.45, 0.9) };
    }

    let raf = 0, last = 0, t = 0;
    function frame(now) {
        raf = requestAnimationFrame(frame);
        // шаги рассчитаны на 60 Гц; на 120 Гц и при подтормаживании снег идёт с той же скоростью
        const k = last ? Math.min(3, (now - last) / 16.67) : 1;
        last = now; t += k;
        sync();
        ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
        ctx.clearRect(0, 0, W, H);

        // Снег – только ниже шапки и снаружи капсулы меню: холст лежит над меню,
        // а сугроб карточки, уехавшей под него, и хлопья его закрывать не должны.
        let bar = null;
        for (const s of map.values()) if (s.cfg === BAR && s.visible) bar = s;
        ctx.save();
        ctx.beginPath(); ctx.rect(0, sky, W, H - sky);
        if (bar) ctx.roundRect ? ctx.roundRect(bar.x, bar.y, bar.w, bar.hgt, bar.radius) : ctx.rect(bar.x, bar.y, bar.w, bar.hgt);
        ctx.clip('evenodd');

        for (const s of map.values()) {
            if (!s.visible) continue;
            // на плитках дней снег понемногу нарастает от мелкой крупы
            if (s.cfg === DAY && Math.random() < 0.5 * k) deposit(s, Math.floor(rnd(0, s.n)), 0.35);
            relax(s);
            if (s !== bar) drawCap(s);
        }

        ctx.fillStyle = snowColor;
        for (let i = bits.length - 1; i >= 0; i--) {
            const b = bits[i];
            const ny = b.y + b.vy * k;
            const hit = b.vy > 0 && landOn(b.x, b.y, ny, 0.6, b.shaken);
            if (hit) { deposit(hit.s, hit.i, b.s); bits.splice(i, 1); continue; }
            b.x += b.vx * k; b.y = ny;
            b.vy = Math.min(b.vy + 0.07 * k, 2.2); b.vx *= Math.pow(0.96, k);
            if (b.y > H + 10) { bits.splice(i, 1); continue; }
            ctx.beginPath(); ctx.arc(b.x, b.y, b.s / 2, 0, 6.283); ctx.fill();
        }

        for (const f of flakes) {
            const ny = f.y + f.vy * k;
            const nx = f.x + Math.sin(f.ph + t * 0.02) * f.amp * k;
            const hit = landOn(nx, f.y, ny, 1);
            if (hit) { deposit(hit.s, hit.i, f.s * 0.9); Object.assign(f, newFlake(sky - 5)); continue; }
            f.x = nx; f.y = ny;
            if (f.y > H + 5) Object.assign(f, newFlake(sky - 5));
            ctx.fillStyle = `rgba(${flakeRgb},${f.a})`;
            ctx.beginPath(); ctx.arc(f.x, f.y, f.s / 2, 0, 6.283); ctx.fill();
        }
        ctx.restore();
        if (bar) drawCap(bar);
    }
    raf = requestAnimationFrame(frame);

    return {
        /** Встряхнуть поверхность: часть снега осыпается вниз. */
        shake(key, frac = 0.5) { const s = map.get(key); if (s) shed(s, frac, 0); },
        dispose() {
            cancelAnimationFrame(raf);
            ro.disconnect();
            removeEventListener('resize', resize);
            canvas.remove();
        },
    };
}


// Цвет темы бывает в любом CSS-виде; canvas приводит его к #rrggbb.
function luminance(css) {
    const c = document.createElement('canvas').getContext('2d');
    c.fillStyle = css || '#000';
    const m = /^#([0-9a-f]{6})$/i.exec(c.fillStyle);
    if (!m) return 0;
    const n = parseInt(m[1], 16);
    return (0.299 * (n >> 16) + 0.587 * ((n >> 8) & 255) + 0.114 * (n & 255)) / 255;
}
