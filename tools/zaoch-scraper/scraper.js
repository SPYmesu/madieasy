// Скрапер заочного расписания МАДИ.
// Данные заперты внутри Google Apps Script (год→период→ключ→таблица через
// приватный RPC google.script.run). Чистого API нет, поэтому снимаем их
// настоящим браузером и кэшируем в статический JSON, который отдаётся
// клиентам как /assets/generated/zaoch/*.json.
const { chromium } = require('playwright');
const fs = require('fs');
const path = require('path');

// task_id → семантика. 17/18 — группы студентов, 15/16 — преподаватели.
const TASKS = {
  17: { kind: 'groups',   what: 'расписание занятий' },
  18: { kind: 'groups',   what: 'зачётно-экзаменационные сессии' },
  15: { kind: 'teachers', what: 'расписание занятий преподавателей' },
  16: { kind: 'teachers', what: 'сессии преподавателей' },
};
const PERIODS = ['1', '2'];
const OUT = process.argv[2] || path.resolve(__dirname, 'zaoch-out');
// Пишем рядом и подменяем OUT целиком только после удачного прохода: упавший
// или наполовину пустой прогон оставляет прежние данные нетронутыми.
const TMP = OUT + '.new';
const OLD = OUT + '.old';

async function findRunFrame(page) {
  for (let i = 0; i < 60; i++) {
    for (const f of page.frames()) {
      try {
        if (await f.evaluate(() => typeof google !== 'undefined' && !!(google.script && google.script.run))) return f;
      } catch (_) {}
    }
    await page.waitForTimeout(500);
  }
  throw new Error('run-frame not found');
}

// Обёртка google.script.run.<fn>(...args) → Promise, исполняется во фрейме.
const CALL = ([fn, args]) => new Promise((resolve, reject) => {
  const to = setTimeout(() => reject(new Error('rpc timeout ' + fn)), 90000);
  google.script.run
    .withSuccessHandler(r => { clearTimeout(to); resolve(r); })
    .withFailureHandler(e => { clearTimeout(to); reject(new Error(String(e && e.message || e))); })
    [fn](...args);
});

// getList/getListGod возвращают массив из одноэлементных массивов; берём [0],
// выкидываем пустышку-заглушку, которую скрипт добавляет первой опцией.
const norm = arr => (arr || []).map(g => Array.isArray(g) ? g[0] : g)
  .map(g => (g == null ? '' : String(g)).trim()).filter(Boolean);

async function callRetry(frame, page, fn, args, tries = 3) {
  for (let i = 0; ; i++) {
    try { return await frame.evaluate(CALL, [fn, args]); }
    catch (e) {
      if (i >= tries - 1) throw e;
      await page.waitForTimeout(1000 * (i + 1));
    }
  }
}

async function execUrl(ctx, taskId) {
  const r = await ctx.request.post('https://raspisanie.madi.ru/tplan/tasks/zaoch.php', {
    headers: { 'X-Requested-With': 'XMLHttpRequest', 'Content-Type': 'application/x-www-form-urlencoded' },
    form: { task_id: String(taskId), step_no: '1' },
  });
  const html = await r.text();
  const m = html.match(/script\.google\.com\/macros\/s\/([A-Za-z0-9_-]+)\/exec/);
  if (!m) throw new Error('no exec url for task ' + taskId);
  return `https://script.google.com/macros/s/${m[1]}/exec`;
}

(async () => {
  fs.rmSync(TMP, { recursive: true, force: true });
  fs.mkdirSync(TMP, { recursive: true });
  const browser = await chromium.launch();
  const ctx = await browser.newContext({ ignoreHTTPSErrors: true });

  const index = { generatedAt: new Date().toISOString(), year: null, sections: {} };
  let prevIndex = null;
  try { prevIndex = JSON.parse(fs.readFileSync(path.join(OUT, 'index.json'), 'utf8')); } catch {}

  for (const [taskId, meta] of Object.entries(TASKS)) {
    const url = await execUrl(ctx, taskId);
    const page = await ctx.newPage();
    await page.goto(url, { waitUntil: 'networkidle', timeout: 90000 });
    const frame = await findRunFrame(page);

    const years = norm(await callRetry(frame, page, 'getListGod', []));
    // Новый учебный год скрипты публикуют порознь: занятия могут быть уже
    // за новый, а сессии ещё за прошлый. Поэтому год пишется в каждую секцию,
    // по нему клиенты отбрасывают устаревшие.
    const year = years[years.length - 1];
    // Без года все списки пустые, и «успешный» проход заменил бы рабочие данные пустыми.
    if (!year) throw new Error(`task${taskId}: getListGod не вернул учебный год`);
    index.year = year;
    index.sections[taskId] = { kind: meta.kind, what: meta.what, year, periods: {} };

    for (const period of PERIODS) {
      const keys = norm(await callRetry(frame, page, 'getList', [year, period]));
      index.sections[taskId].periods[period] = keys;
      const tables = {};
      // Таблица ключа, не скачавшегося сейчас, берётся из прошлого прохода.
      const prevFile = path.join(OUT, `${taskId}_${period}.json`);
      let prev = {};
      // Таблица прошлого учебного года под новой секцией выглядела бы актуальной.
      if (prevIndex?.sections?.[taskId]?.year === year) {
        try { prev = JSON.parse(fs.readFileSync(prevFile, 'utf8')); } catch {}
      }
      const lost = new Set();
      let n = 0, failed = 0;
      for (const key of keys) {
        try {
          const t = await callRetry(frame, page, 'getResultsSQL', [key, year, period]);
          // getResultsSQL возвращает [[headers],[row]...]; length<=1 значит пусто.
          if (Array.isArray(t) && t.length > 1) tables[key] = t;
        } catch (e) {
          failed++;
          if (prev[key]) tables[key] = prev[key]; else lost.add(key);
          console.error(`  ! task${taskId} p${period} "${key}": ${e.message}`);
        }
        if (++n % 20 === 0) console.error(`  task${taskId} p${period}: ${n}/${keys.length}`);
      }
      if (failed > keys.length / 2) throw new Error(`task${taskId} p${period}: не ответили ${failed} из ${keys.length}`);
      // Ключ без таблицы клиент показал бы как группу с пустым расписанием.
      index.sections[taskId].periods[period] = keys.filter(k => !lost.has(k));
      fs.writeFileSync(path.join(TMP, `${taskId}_${period}.json`), JSON.stringify(tables));
      console.error(`task${taskId} p${period}: ${Object.keys(tables).length}/${keys.length} tables written`);
    }
    await page.close();
  }

  fs.writeFileSync(path.join(TMP, 'index.json'), JSON.stringify(index, null, 1));
  await browser.close();

  fs.rmSync(OLD, { recursive: true, force: true });
  if (fs.existsSync(OUT)) fs.renameSync(OUT, OLD);
  fs.renameSync(TMP, OUT);
  fs.rmSync(OLD, { recursive: true, force: true });
  console.error('DONE →', OUT);
})().catch(e => {
  console.error('FATAL', e, '— прежние данные не тронуты');
  fs.rmSync(TMP, { recursive: true, force: true });
  process.exit(1);
});
