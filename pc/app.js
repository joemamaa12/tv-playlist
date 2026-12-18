'use strict';
// Monke TV for Windows: grid guide + player. Same playlist and guide as the TV app.

const PLAYLIST = 'https://raw.githubusercontent.com/joemamaa12/tv-playlist/main/us.m3u';
const GUIDE = 'https://raw.githubusercontent.com/joemamaa12/tv-playlist/guide/guide.xml.gz';
const MIN = 60000, HALF = 30 * MIN, WIN = 120 * MIN, DAY = 24 * 60 * MIN;
const ALL = 'All channels', FAV = '\u2605 Favorites';

const $ = (id) => document.getElementById(id);
const video = $('video'), guideEl = $('guide'), rowsEl = $('rows'), rulerEl = $('ruler'), detailEl = $('detail');
const stripEl = $('strip'), drawerEl = $('drawer'), drawerPanel = $('drawerPanel'), searchEl = $('search');

const store = {
  get(k, d) { try { const v = localStorage.getItem(k); return v === null ? d : JSON.parse(v); } catch (e) { return d; } },
  set(k, v) { try { localStorage.setItem(k, JSON.stringify(v)); } catch (e) { /* not essential */ } }
};

let all = [];                 // channels
let guide = new Map();        // guide id -> programmes sorted by start
let favs = new Set(store.get('favs', []));
let section = store.get('section', ALL);
let rows = [];
let focusRow = 0, topRow = 0, visRows = 6, focusTime = Date.now(), winStart = floor30(Date.now());
let current = null;           // channel being watched
let drawerOpen = false, drawerIdx = 0, drawerItems = [];
let stripIdx = -1, stripTimer = 0;
let hls = null, ts = null;

function floor30(t) { return t - (t % HALF); }
function esc(s) { return String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c])); }
function unesc(s) {
  return s.replace(/&(amp|lt|gt|quot|apos|#39|#x27);/g, (m, e) => ({ amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", '#39': "'", '#x27': "'" }[e]));
}
function clock(t) { return new Date(t).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' }); }
function toast(msg, ms) {
  const t = $('toast');
  t.textContent = msg;
  t.classList.remove('hidden');
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => t.classList.add('hidden'), ms || 4000);
}

// ------------------------------------------------------------------ data

function parsePlaylist(text) {
  const out = [], rules = {};
  let cur = null;
  for (const raw of text.split('\n')) {
    const ln = raw.trim();
    if (ln.startsWith('#EXTINF')) {
      const attr = (k) => { const m = ln.match(new RegExp(k + '="([^"]*)"')); return m ? m[1] : ''; };
      cur = { id: attr('tvg-id'), logo: attr('tvg-logo'), group: attr('group-title'), name: ln.slice(ln.lastIndexOf('",') + 2).trim(),
        referrer: attr('http-referrer'), agent: attr('http-user-agent'), url: '' };
    } else if (cur && ln.startsWith('#EXTVLCOPT:')) {
      const m = ln.match(/http-(referrer|user-agent)=(.*)$/);
      if (m) cur[m[1] === 'referrer' ? 'referrer' : 'agent'] = m[2];
    } else if (cur && ln && !ln.startsWith('#')) {
      cur.url = ln;
      out.push(cur);
      if (cur.referrer || cur.agent) {
        try { rules[new URL(ln).host] = { referrer: cur.referrer, agent: cur.agent }; } catch (e) { /* skip */ }
      }
      cur = null;
    }
  }
  if (window.monke) window.monke.headerRules(rules);
  return out;
}

function xmltvTime(s) {
  const t = Date.UTC(+s.slice(0, 4), +s.slice(4, 6) - 1, +s.slice(6, 8), +s.slice(8, 10), +s.slice(10, 12), +s.slice(12, 14));
  const m = s.match(/ ([+-])(\d\d)(\d\d)/);
  if (!m) return t;
  const off = (+m[2] * 60 + +m[3]) * MIN;
  return m[1] === '+' ? t - off : t + off;
}

function parseGuide(text) {
  const map = new Map();
  const now = Date.now(), lo = now - 2 * 60 * MIN, hi = now + 26 * 60 * MIN;
  const re = /<programme start="([^"]+)" stop="([^"]+)" channel="([^"]*)"><title>([\s\S]*?)<\/title>(?:<desc>([\s\S]*?)<\/desc>)?(?:<sub-title>([\s\S]*?)<\/sub-title>)?(?:<episode-num[^>]*>([\s\S]*?)<\/episode-num>)?(?:<icon src="([^"]*)"\/>)?<\/programme>/g;
  let m;
  while ((m = re.exec(text))) {
    const start = xmltvTime(m[1]), stop = xmltvTime(m[2]);
    if (!(stop > start) || stop <= lo || start >= hi) continue;
    const id = unesc(m[3]);
    let list = map.get(id);
    if (!list) map.set(id, (list = []));
    list.push({ start, stop, title: unesc(m[4]), desc: unesc(m[5] || ''), sub: unesc(m[6] || ''), ep: unesc(m[7] || ''), icon: unesc(m[8] || '') });
  }
  for (const list of map.values()) {
    list.sort((a, b) => a.start - b.start);
    let end = -Infinity;
    for (let i = 0; i < list.length; i++) {       // no overlaps
      if (list[i].start < end) {
        if (list[i].stop <= end) { list.splice(i--, 1); continue; }
        list[i].start = end;
      }
      end = list[i].stop;
    }
  }
  return map;
}

async function fetchText(url, gz) {
  const r = await fetch(url + (url.includes('?') ? '&' : '?') + 't=' + Math.floor(Date.now() / 600000), { cache: 'no-store' });
  if (!r.ok) throw new Error('HTTP ' + r.status);
  if (!gz) return r.text();
  return new Response(r.body.pipeThrough(new DecompressionStream('gzip'))).text();
}

async function loadAll(first) {
  try {
    const list = parsePlaylist(await fetchText(PLAYLIST, false));
    if (list.length) { all = list; store.set('playlistCache', list); }
  } catch (e) {
    if (first) all = store.get('playlistCache', []);
    if (!all.length) toast('Could not load the channel list. Check your internet connection.', 8000);
  }
  rebuildRows();
  render();
  try {
    guide = parseGuide(await fetchText(GUIDE, true));
  } catch (e) {
    if (first) toast('Could not load the guide; channels still play.', 6000);
  }
  render();
}

// ------------------------------------------------------------------ guide model

function listFor(ch) { return guide.get(ch.id) || []; }
function firstEndingAfter(a, t) {
  let lo = 0, hi = a.length;
  while (lo < hi) { const mid = (lo + hi) >> 1; if (a[mid].stop > t) hi = mid; else lo = mid + 1; }
  return lo;
}
/** The programme (or an empty half-hour slot) covering time t. */
function span(ch, t) {
  const a = listFor(ch), j = firstEndingAfter(a, t);
  if (j < a.length && a[j].start <= t) return { start: a[j].start, stop: a[j].stop, p: a[j], next: a[j + 1] };
  let gs = floor30(t), ge = gs + HALF;
  if (j < a.length) ge = Math.min(ge, a[j].start);
  if (j > 0) gs = Math.max(gs, a[j - 1].stop);
  return { start: gs, stop: ge, p: null, next: a[j] };
}

function sections() {
  const out = [ALL];
  if (all.some((c) => favs.has(c.url))) out.push(FAV);
  for (const c of all) if (c.group && !out.includes(c.group)) out.push(c.group);
  return out;
}

function rebuildRows() {
  const q = searchEl.value.trim().toLowerCase();
  if (q) rows = all.filter((c) => c.name.toLowerCase().includes(q));
  else if (section === FAV) rows = all.filter((c) => favs.has(c.url));
  else if (section !== ALL) rows = all.filter((c) => c.group === section);
  else rows = all.slice();
  if (!rows.length && !q) { section = ALL; rows = all.slice(); }
  clampRows();
}

function clampRows() {
  focusRow = Math.max(0, Math.min(focusRow, rows.length - 1));
  if (focusRow < topRow) topRow = focusRow;
  if (focusRow >= topRow + visRows) topRow = focusRow - visRows + 1;
  topRow = Math.max(0, Math.min(topRow, Math.max(0, rows.length - visRows)));
}

// ------------------------------------------------------------------ rendering

function unit() { return Math.min(innerWidth / 1920, innerHeight / 1080); }

function infoHtml(ch, s, now) {
  const p = s.p;
  const art = p && p.icon
    ? `<img src="${esc(p.icon)}" referrerpolicy="no-referrer" onerror="this.remove()">`
    : ch.logo ? `<img class="logo" src="${esc(ch.logo)}" referrerpolicy="no-referrer" onerror="this.remove()">` : '';
  const meta = [];
  if (p) meta.push(clock(s.start) + ' \u2013 ' + clock(s.stop));
  meta.push(ch.name);
  if (p && p.ep) meta.push(p.ep);
  if (p && p.sub) meta.push(p.sub);
  const live = p && s.start <= now && now < s.stop;
  return `<div class="art">${art}</div><div class="text"><h2>${esc(p ? p.title : ch.name)}</h2>` +
    `<div class="meta">${esc(meta.join('   \u00B7   '))}</div>` +
    (live ? `<div class="bar"><b style="width:${(100 * (now - s.start) / (s.stop - s.start)).toFixed(1)}%"></b></div>` : '') +
    `<div class="desc">${esc(p ? p.desc : 'No guide information for this time.')}</div></div>`;
}

function render() {
  const now = Date.now(), min = floor30(now), u = unit();
  if (winStart < min) winStart = min;
  if (focusTime < now) focusTime = now;
  if (focusTime < winStart) focusTime = winStart;
  $('clock').textContent = clock(now);
  $('sectionName').textContent = searchEl.value.trim() ? 'Search' : section;
  const rowH = 96 * u;
  visRows = Math.max(1, Math.floor((rowsEl.clientHeight + 6 * u) / rowH));
  clampRows();
  const winEnd = winStart + WIN;
  const gridW = rowsEl.clientWidth - 406 * u, pxPerMs = gridW / WIN;

  // ruler
  let h = '';
  for (let t = winStart; t < winEnd; t += HALF) {
    const day = t === winStart && new Date(t).getDate() !== new Date(now).getDate()
      ? new Date(t).toLocaleDateString([], { weekday: 'short' }) + ' ' : '';
    h += `<div style="left:${(t - winStart) * pxPerMs}px">${day}${clock(t)}</div>`;
  }
  rulerEl.innerHTML = h + '<button class="back" data-shift="-1" title="Earlier">\u25C0</button><button data-shift="1" title="Later">\u25B6</button>';

  // rows
  h = '';
  let focused = null;
  for (let i = 0; i < visRows && topRow + i < rows.length; i++) {
    const r = topRow + i, ch = rows[r], rowFocus = r === focusRow;
    h += `<div class="row${rowFocus ? ' focus' : ''}" style="top:${i * rowH}px" data-row="${r}"><div class="ch" title="Watch ${esc(ch.name)}">` +
      (ch.logo ? `<img src="${esc(ch.logo)}" loading="lazy" referrerpolicy="no-referrer" onerror="this.remove()">` : '') +
      `<span>${esc(ch.name)}</span>${favs.has(ch.url) ? '<i>\u2605</i>' : ''}</div><div class="cells">`;
    let t = winStart, guard = 0;
    while (t < winEnd && guard++ < 64) {
      const s = span(ch, t);
      if (s.stop <= t) { t += HALF; continue; }
      const l = (Math.max(s.start, winStart) - winStart) * pxPerMs;
      const w = (Math.min(s.stop, winEnd) - winStart) * pxPerMs - l - 6 * u;
      const isFocus = rowFocus && focusTime >= s.start && focusTime < s.stop;
      if (isFocus) focused = { ch, s };
      if (w > 4) {
        const cls = 'cell' + (isFocus ? ' focus' : '') + (s.p ? (s.start <= now && now < s.stop ? ' live' : '') : ' none');
        const title = s.p ? (s.start < winStart ? '\u2039 ' : '') + s.p.title : 'No information';
        h += `<div class="${cls}" style="left:${l}px;width:${w}px" data-t="${Math.max(s.start, now)}">${esc(title)}</div>`;
      }
      t = s.stop;
    }
    h += '</div></div>';
  }
  if (!rows.length) h = `<div style="padding:40px;font-size:${28 * u}px;color:#aaa">${all.length ? 'No channels match.' : 'Loading channels\u2026'}</div>`;
  if (now >= winStart && now < winEnd && rows.length) {
    h += `<div id="nowline" style="left:${406 * u + (now - winStart) * pxPerMs}px;height:${Math.min(visRows, rows.length - topRow) * rowH - 6 * u}px"></div>`;
  }
  rowsEl.innerHTML = h;
  if (!focused && rows.length) focused = { ch: rows[focusRow], s: span(rows[focusRow], focusTime) };
  detailEl.innerHTML = focused ? infoHtml(focused.ch, focused.s, now) : '';
}

function renderStrip() {
  const list = stripList();
  const ch = list[stripIdx];
  if (!ch) return hideStrip();
  const now = Date.now(), s = span(ch, now);
  const other = !current || current.url !== ch.url;
  const nx = s.p ? s.next : s.next;
  stripEl.innerHTML = (other ? '<div class="preview">PREVIEW</div>' : '') + '<div class="info">' + infoHtml(ch, s, now) +
    (nx ? `<div class="next"><small>UP NEXT</small><div>${esc(nx.title)}</div><p>${clock(nx.start)} \u2013 ${clock(nx.stop)}</p></div>` : '') +
    `</div><div class="striphint">${other ? 'Enter  Watch this channel' : 'Enter  Guide'}      \u25B2\u25BC  Other channels      \u25B6  Guide</div>`;
}

function renderDrawer() {
  drawerPanel.innerHTML = '<h3>SECTIONS</h3>' + drawerItems.map((it, i) =>
    `<div class="${i === drawerIdx ? 'focus ' : ''}${it === section ? 'cur' : ''}" data-i="${i}">${esc(it)}</div>`).join('');
}

// ------------------------------------------------------------------ actions

function guideOpen() { return !guideEl.classList.contains('hidden'); }
function stripOpen() { return !stripEl.classList.contains('hidden'); }

function openGuide() {
  hideStrip();
  const now = Date.now();
  winStart = floor30(now);
  focusTime = now;
  rebuildRows();
  const i = current ? rows.findIndex((c) => c.url === current.url) : -1;
  if (i >= 0) { focusRow = i; topRow = Math.max(0, i - 2); }
  guideEl.classList.remove('hidden');
  render();
}
function closeGuide() {
  if (!current) return;       // nothing to go back to
  guideEl.classList.add('hidden');
  closeDrawer();
  searchEl.blur();
}
function openDrawer() {
  drawerItems = sections();
  drawerIdx = Math.max(0, drawerItems.indexOf(section));
  drawerOpen = true;
  drawerEl.classList.remove('hidden');
  renderDrawer();
}
function closeDrawer() { drawerOpen = false; drawerEl.classList.add('hidden'); }
function pickSection(name) {
  section = name;
  store.set('section', section);
  searchEl.value = '';
  focusRow = 0;
  topRow = 0;
  closeDrawer();
  rebuildRows();
  render();
}
function toggleFav(ch) {
  if (!ch) return;
  if (favs.has(ch.url)) favs.delete(ch.url); else favs.add(ch.url);
  store.set('favs', [...favs]);
  if (section === FAV) rebuildRows();
  render();
}

function stripList() { return rows.some((c) => current && c.url === current.url) ? rows : all; }
function showStrip(ch, ms) {
  const list = stripList();
  stripIdx = ch ? list.findIndex((c) => c.url === ch.url) : -1;
  if (stripIdx < 0) return false;
  stripEl.classList.remove('hidden');
  renderStrip();
  clearTimeout(stripTimer);
  stripTimer = setTimeout(hideStrip, ms || 9000);
  return true;
}
function hideStrip() { stripEl.classList.add('hidden'); clearTimeout(stripTimer); }

function stopPlayers() {
  if (hls) { try { hls.destroy(); } catch (e) { /* gone */ } hls = null; }
  if (ts) { try { ts.destroy(); } catch (e) { /* gone */ } ts = null; }
  video.removeAttribute('src');
  video.load();
}

function tune(ch) {
  if (!ch) return;
  current = ch;
  store.set('last', ch.url);
  guideEl.classList.add('hidden');
  closeDrawer();
  searchEl.blur();
  stopPlayers();
  const url = ch.url, isHls = /\.m3u8(\?|$)/i.test(url) || /jmp2\.uk\//.test(url);
  const failed = () => { if (current === ch) { toast(ch.name + ' is not responding right now.', 5000); openGuide(); } };
  let started = false;
  const watchdog = setTimeout(() => { if (!started) failed(); }, 20000);
  video.onplaying = () => { started = true; clearTimeout(watchdog); };
  const playHls = () => {
    hls = new Hls({ enableWorker: true, lowLatencyMode: false });
    hls.on(Hls.Events.ERROR, (_e, d) => {
      if (!d.fatal) return;
      if (d.type === Hls.ErrorTypes.MEDIA_ERROR && !hls.recovered) { hls.recovered = true; hls.recoverMediaError(); return; }
      clearTimeout(watchdog);
      failed();
    });
    hls.loadSource(url);
    hls.attachMedia(video);
  };
  const playTs = () => {
    ts = mpegts.createPlayer({ type: 'mpegts', isLive: true, url }, { enableWorker: true, liveBufferLatencyChasing: false });
    ts.on(mpegts.Events.ERROR, () => { clearTimeout(watchdog); if (current === ch && !started) { stopPlayers(); playHls(); } else failed(); });
    ts.attachMediaElement(video);
    ts.load();
  };
  if (isHls || !window.mpegts || !mpegts.isSupported()) playHls(); else playTs();
  video.play().catch(() => {});
  showStrip(ch, 5000);
}

// ------------------------------------------------------------------ input

function moveTime(dir) {
  if (!rows.length) return;
  const now = Date.now(), min = floor30(now), s = span(rows[focusRow], focusTime);
  if (dir > 0) {
    if (s.stop < min + DAY) focusTime = s.stop;
    if (focusTime >= winStart + WIN) winStart = Math.max(min, floor30(focusTime) - HALF);
  } else if (s.start <= Math.max(now, min)) {
    openDrawer();
  } else {
    focusTime = Math.max(now, s.start - MIN);
    if (focusTime < winStart) winStart = Math.max(min, floor30(focusTime) - HALF);
  }
}
function shiftWindow(steps) {
  const now = Date.now(), min = floor30(now);
  winStart = Math.max(min, Math.min(winStart + steps * HALF, min + DAY - WIN));
  focusTime = Math.max(now, Math.min(Math.max(focusTime, winStart), winStart + WIN - MIN));
  render();
}

document.addEventListener('keydown', (e) => {
  const k = e.key;
  if (k === 'F11') { e.preventDefault(); if (window.monke) window.monke.fullscreen(); return; }
  if (document.activeElement === searchEl) {
    if (k === 'Escape') { searchEl.value = ''; searchEl.blur(); rebuildRows(); render(); }
    else if (k === 'Enter' || k === 'ArrowDown') { searchEl.blur(); render(); }
    return;
  }
  if (k === '+' || k === '=') { video.volume = Math.min(1, video.volume + 0.1); store.set('vol', video.volume); toast('Volume ' + Math.round(video.volume * 100) + '%', 1200); return; }
  if (k === '-') { video.volume = Math.max(0, video.volume - 0.1); store.set('vol', video.volume); toast('Volume ' + Math.round(video.volume * 100) + '%', 1200); return; }
  if (k === 'm' || k === 'M') { video.muted = !video.muted; toast(video.muted ? 'Muted' : 'Sound on', 1200); return; }
  const back = k === 'Escape' || k === 'Backspace';
  if (drawerOpen) {
    if (k === 'ArrowUp') drawerIdx = Math.max(0, drawerIdx - 1);
    else if (k === 'ArrowDown') drawerIdx = Math.min(drawerItems.length - 1, drawerIdx + 1);
    else if (k === 'Enter') return pickSection(drawerItems[drawerIdx]);
    else if (back || k === 'ArrowRight') return closeDrawer();
    renderDrawer();
    e.preventDefault();
    return;
  }
  if (guideOpen()) {
    if (k === 'ArrowUp') { if (focusRow > 0) focusRow--; }
    else if (k === 'ArrowDown') { if (focusRow < rows.length - 1) focusRow++; }
    else if (k === 'PageUp') focusRow = Math.max(0, focusRow - visRows);
    else if (k === 'PageDown') focusRow = Math.min(rows.length - 1, focusRow + visRows);
    else if (k === 'ArrowRight') moveTime(1);
    else if (k === 'ArrowLeft') moveTime(-1);
    else if (k === 'Enter') return tune(rows[focusRow]);
    else if (k === 'f' || k === 'F') return toggleFav(rows[focusRow]);
    else if (k === '/' || k === 's' || k === 'S') { e.preventDefault(); searchEl.focus(); return; }
    else if (back || k === 'g' || k === 'G') return closeGuide();
    else return;
    e.preventDefault();
    clampRows();
    render();
    return;
  }
  if (stripOpen()) {
    const list = stripList();
    if (k === 'ArrowUp') stripIdx = (stripIdx + 1) % list.length;
    else if (k === 'ArrowDown') stripIdx = (stripIdx - 1 + list.length) % list.length;
    else if (k === 'Enter') { const ch = list[stripIdx]; return current && ch.url === current.url ? openGuide() : tune(ch); }
    else if (k === 'ArrowRight' || k === 'g' || k === 'G') return openGuide();
    else if (back || k === 'ArrowLeft') return hideStrip();
    else return;
    e.preventDefault();
    renderStrip();
    clearTimeout(stripTimer);
    stripTimer = setTimeout(hideStrip, 9000);
    return;
  }
  if (k === 'Enter' || k === 'ArrowRight' || k === 'g' || k === 'G') openGuide();
  else if (k === 'ArrowUp' || k === 'ArrowDown') { if (!showStrip(current, 9000)) openGuide(); }
});

rowsEl.addEventListener('click', (e) => {
  const row = e.target.closest('.row');
  if (!row) return;
  const r = +row.dataset.row;
  if (e.target.closest('.ch')) return tune(rows[r]);
  const cell = e.target.closest('.cell');
  if (!cell) return;
  const t = +cell.dataset.t;
  if (cell.classList.contains('focus')) return tune(rows[r]);
  focusRow = r;
  focusTime = t;
  render();
});
rowsEl.addEventListener('dblclick', (e) => { const row = e.target.closest('.row'); if (row) tune(rows[+row.dataset.row]); });
rowsEl.addEventListener('wheel', (e) => {
  e.preventDefault();
  if (e.shiftKey || Math.abs(e.deltaX) > Math.abs(e.deltaY)) return shiftWindow((e.deltaX || e.deltaY) > 0 ? 1 : -1);
  const d = e.deltaY > 0 ? 1 : -1;
  topRow = Math.max(0, Math.min(topRow + d, Math.max(0, rows.length - visRows)));
  focusRow = Math.max(topRow, Math.min(focusRow, topRow + visRows - 1));
  render();
}, { passive: false });
rulerEl.addEventListener('click', (e) => { const b = e.target.closest('button'); if (b) shiftWindow(+b.dataset.shift * 2); });
detailEl.addEventListener('click', () => tune(rows[focusRow]));
$('sectionBtn').addEventListener('click', openDrawer);
$('logo').addEventListener('click', openDrawer);
drawerEl.addEventListener('click', (e) => {
  const it = e.target.closest('[data-i]');
  if (it) pickSection(drawerItems[+it.dataset.i]); else if (e.target === drawerEl) closeDrawer();
});
searchEl.addEventListener('input', () => { focusRow = 0; topRow = 0; rebuildRows(); render(); });
video.addEventListener('click', () => { if (!guideOpen()) openGuide(); });
video.addEventListener('dblclick', () => { if (window.monke) window.monke.fullscreen(); });
stripEl.addEventListener('click', () => { const ch = stripList()[stripIdx]; if (ch && (!current || ch.url !== current.url)) tune(ch); else openGuide(); });
window.addEventListener('resize', render);

// ------------------------------------------------------------------ start

video.volume = store.get('vol', 1);
setTimeout(() => $('splash').remove(), 3000);
loadAll(true);
setInterval(() => { if (guideOpen()) render(); if (stripOpen()) renderStrip(); }, 30000);
setInterval(() => loadAll(false), 6 * 60 * MIN);
