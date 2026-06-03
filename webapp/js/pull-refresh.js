/**
 * Жест «потянуть, чтобы обновить». Навешивается на скроллируемый
 * контейнер: когда пользователь оттягивает страницу вниз от
 * scrollTop=0 за пределы порога, вызывается `onRefresh` (он должен
 * возвращать Promise).
 *
 * Возвращает функцию-`dispose()`, которая снимает слушатели.
 */
const TRIGGER_PX = 70;
const MAX_PULL_PX = 110;

export function attachPullRefresh(scrollEl, onRefresh) {
    const indicator = document.createElement('div');
    indicator.className = 'pull-refresh-indicator';
    const sp = document.createElement('div');
    sp.className = 'pull-refresh-spinner';
    indicator.appendChild(sp);
    scrollEl.style.position = scrollEl.style.position || 'relative';
    scrollEl.insertBefore(indicator, scrollEl.firstChild);

    let startY = null;
    let pullDist = 0;
    let refreshing = false;

    function applyPull(dist) {
        const clamped = Math.min(MAX_PULL_PX, Math.max(0, dist));
        pullDist = clamped;
        indicator.style.transform = `translateY(${clamped - 40}px)`;
        indicator.style.opacity = String(Math.min(1, clamped / TRIGGER_PX));
        indicator.classList.toggle('ready', clamped >= TRIGGER_PX);
    }

    function reset() {
        indicator.style.transition = 'transform 250ms ease, opacity 250ms ease';
        indicator.style.transform = 'translateY(-40px)';
        indicator.style.opacity = '0';
        indicator.classList.remove('ready', 'refreshing');
        setTimeout(() => { indicator.style.transition = ''; }, 260);
        pullDist = 0;
    }

    function onTouchStart(e) {
        if (refreshing) return;
        if (scrollEl.scrollTop > 0) return;
        startY = e.touches[0].clientY;
    }
    function onTouchMove(e) {
        if (startY == null || refreshing) return;
        const dy = e.touches[0].clientY - startY;
        if (dy <= 0) return;
        if (scrollEl.scrollTop > 0) { startY = null; return; }
        applyPull(dy * 0.5); // приглушённое сопротивление — палец двигается на 2x, индикатор на 1x
    }
    async function onTouchEnd() {
        if (refreshing || startY == null) { startY = null; return; }
        startY = null;
        if (pullDist >= TRIGGER_PX) {
            refreshing = true;
            indicator.style.transform = 'translateY(20px)';
            indicator.style.opacity = '1';
            indicator.classList.add('refreshing');
            try { await onRefresh(); }
            finally { refreshing = false; reset(); }
        } else {
            reset();
        }
    }

    scrollEl.addEventListener('touchstart', onTouchStart, { passive: true });
    scrollEl.addEventListener('touchmove',  onTouchMove,  { passive: true });
    scrollEl.addEventListener('touchend',   onTouchEnd);
    scrollEl.addEventListener('touchcancel', onTouchEnd);

    return () => {
        scrollEl.removeEventListener('touchstart', onTouchStart);
        scrollEl.removeEventListener('touchmove',  onTouchMove);
        scrollEl.removeEventListener('touchend',   onTouchEnd);
        scrollEl.removeEventListener('touchcancel', onTouchEnd);
        try { indicator.remove(); } catch {}
    };
}
