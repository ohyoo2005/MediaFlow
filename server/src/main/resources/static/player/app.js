// Adapted from IPTV Studio Pro, Copyright (c) 2026 Lojewski Studio. SPDX-License-Identifier: MIT
(() => {
'use strict';

/* =====================================================================
   Constants and defaults
   ===================================================================== */
const APP = 'MediaFlow';
const DEAD_TTL = 7 * 86400 * 1000;     // failed channels are retried after a week
const START_TIMEOUT = 18000;           // ms to wait for a stream to start
const STALL_TIMEOUT = 12000;           // ms of buffering before something else is tried
const CHUNK = 250;                     // rows rendered per batch
const HISTORY_DEFAULT = 100;
const HISTORY_MIN = 1;
const HISTORY_LIMIT = 1000;

/* =====================================================================
   Logger (console output filtered by level)
   ===================================================================== */
const LEVELS = { DEBUG: 0, INFO: 1, WARN: 2, ERROR: 3 };
const LOG_LEVEL = 'INFO';
const Logger = (() => {
  const min = LEVELS[LOG_LEVEL];
  const make = (lv, fn) => (cat, msg, data) => {
    if (LEVELS[lv] < min) return;
    const p = '[' + APP + '] [' + new Date().toLocaleTimeString() + '] [' + cat + ']';
    data === undefined ? fn(p, msg) : fn(p, msg, data);
  };
  return {
    debug: make('DEBUG', console.debug.bind(console)),
    info: make('INFO', console.log.bind(console)),
    warn: make('WARN', console.warn.bind(console)),
    error: make('ERROR', console.error.bind(console))
  };
})();

/* =====================================================================
   Small utilities
   ===================================================================== */
const $ = id => document.getElementById(id);
const norm = s => String(s || '').toLowerCase().normalize('NFD').replace(/[\u0300-\u036f]/g, '');
const collator = new Intl.Collator('en', { sensitivity: 'base', numeric: true });
const uniq = (arr, v) => { if (v && !arr.includes(v)) arr.push(v); };

/** Tiny DOM builder: h('div', {class:'x', onclick:fn}, child, child…) */
function h(tag, props, ...kids) {
  const e = document.createElement(tag), post = {};
  if (props) for (const k in props) {
    const v = props[k];
    if (v == null || v === false) continue;
    if (k === 'class') e.className = v;
    else if (k === 'text') e.textContent = v;
    else if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
    else if (k === 'value' || k === 'checked') post[k] = v;
    else e.setAttribute(k, v === true ? '' : v);
  }
  for (const c of kids.flat()) if (c != null && c !== false) e.append(c);
  for (const k in post) e[k] = post[k];
  return e;
}

const store = {
  get(k, d) {
    try { const v = localStorage.getItem('iptv.' + k); return v == null ? d : JSON.parse(v); }
    catch (_) { return d; }
  },
  set(k, v) { try { localStorage.setItem('iptv.' + k, JSON.stringify(v)); } catch (_) {} }
};

// IndexedDB key-value store (playlist cache) with an in-memory fallback
const mem = new Map();
let dbPromise = null;
const openDb = () => dbPromise || (dbPromise = new Promise((res, rej) => {
  const r = indexedDB.open('iptv-player', 1);
  r.onupgradeneeded = () => r.result.createObjectStore('kv');
  r.onsuccess = () => res(r.result);
  r.onerror = () => rej(r.error);
}));
async function idbGet(k) {
  if (mem.has(k)) return mem.get(k);
  try {
    const d = await openDb();
    return await new Promise((res, rej) => {
      const q = d.transaction('kv').objectStore('kv').get(k);
      q.onsuccess = () => res(q.result);
      q.onerror = () => rej(q.error);
    });
  } catch (_) { return undefined; }
}
async function idbSet(k, v) {
  mem.set(k, v);
  try {
    const d = await openDb();
    await new Promise((res, rej) => {
      const t = d.transaction('kv', 'readwrite');
      t.objectStore('kv').put(v, k);
      t.oncomplete = res; t.onerror = () => rej(t.error);
    });
  } catch (_) {}
}


/* =====================================================================
   M3U parsing
   ===================================================================== */

function commaAt(s) {            // first comma that is not inside quotes
  let q = false;
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (c === '"') q = !q; else if (c === ',' && !q) return i;
  }
  return -1;
}

function parseExtinf(line) {
  const i = commaAt(line);
  const head = i >= 0 ? line.slice(0, i) : line;
  const name = i >= 0 ? line.slice(i + 1).trim() : '';
  const attrs = {};
  head.replace(/([\w-]+)="([^"]*)"/g, (_, k, v) => { attrs[k.toLowerCase()] = v.trim(); return ''; });
  return {
    name: name || attrs['tvg-name'] || 'Unnamed channel', url: '',
    logo: attrs['tvg-logo'] || '', id: attrs['tvg-id'] || '',
    group: attrs['group-title'] || ''
  };
}

function parseM3U(text) {
  const out = [];
  let cur = null;
  for (const raw of text.split(/\r?\n/)) {
    const line = raw.trim();
    if (!line) continue;
    if (line.startsWith('#EXTINF')) {
      cur = parseExtinf(line);
    } else if (line[0] === '#') {
      /* other tags are ignored */
    } else if (/^(https?:\/\/|\/(?!\/))/i.test(line)) {
      const e = cur || { name: 'Unnamed channel', url: '', logo: '', id: '', group: '' };
      e.url = line; out.push(e); cur = null;
    }
  }
  return out;
}

function resolveEntry(raw, p) {
  return {
    name: raw.name, url: raw.url, logo: raw.logo, id: raw.id,
    cats: raw.group.split(';').map(s => s.trim()).filter(Boolean),
    source: p.name, playlistId: p.id
  };
}

/* =====================================================================
   State
   ===================================================================== */
let settings = Object.assign(
  { smooth: false, hideDead: true, autoSkip: false, autoResume: true, fontSize: 'm', merge: 'id', historyMax: HISTORY_DEFAULT, theme: 'Stendhal', dvrEnabled: true, epgEnabled: true },
  store.get('settings', {})
);
delete settings.fsMode;
delete settings.epgUrl;
settings.historyMax = Math.max(HISTORY_MIN, Math.min(HISTORY_LIMIT, Math.floor(Number(settings.historyMax) || HISTORY_DEFAULT)));
const storedLogoModes = settings.logoModes && typeof settings.logoModes === 'object' ? settings.logoModes : {};
const hasPerThemeLogoModes = Object.values(storedLogoModes).some(v => v && typeof v === 'object' && !Array.isArray(v));
// Migrate the previous one-choice-per-logo format into the currently selected theme.
settings.logoModes = hasPerThemeLogoModes ? storedLogoModes : { [settings.theme || 'midnight']: storedLogoModes };
const logoAnalysis = new Map();
const LOGO_MODES = ['auto', 'dark', 'light', 'theme'];
function logoModesForTheme(theme = settings.theme) {
  const modes = settings.logoModes[theme];
  if (!modes || typeof modes !== 'object' || Array.isArray(modes)) settings.logoModes[theme] = {};
  return settings.logoModes[theme];
}
function applyLogoMode(el, url) {
  const modes = logoModesForTheme();
  const mode = LOGO_MODES.includes(modes[url]) ? modes[url] : 'auto';
  el.dataset.backdrop = mode === 'auto' ? (el.dataset.detectedBackdrop || 'theme') : mode;
  const label = { auto: '自动', dark: '深色', light: '浅色', theme: '跟随配色' }[mode];
  el.title = '台标底色：' + label + ' · 点击切换';
}

/* ---- Logo backdrop detection -------------------------------------------------
   Result per logo URL ('dark' | 'light' | 'theme') is persisted in IndexedDB, so a logo is
   probed at most once ever (a probe is a second, CORS-mode download of the image).
   Unknown logos go through a small LIFO queue (newest = currently visible first) with a
   shared 32x32 canvas, instead of one canvas + one image per logo all at once. */
const LOGO_CACHE_MAX = 20000;
const LOGO_CONCURRENCY = 3;
const LOGO_PROBE_TIMEOUT = 8000;
const logoBd = Object.create(null);
let logoBdCount = 0, logoBdTimer = null;
const logoBdReady = idbGet('logobd').then(saved => {
  if (saved && typeof saved === 'object') for (const k in saved) if (!(k in logoBd)) { logoBd[k] = saved[k]; logoBdCount++; }
}).catch(() => {});
function rememberBackdrop(url, mode) {
  if (!(url in logoBd)) logoBdCount++;
  logoBd[url] = mode;
  if (logoBdCount > LOGO_CACHE_MAX) {            // drop the oldest quarter (insertion order)
    let drop = LOGO_CACHE_MAX >> 2;
    for (const k in logoBd) { delete logoBd[k]; logoBdCount--; if (--drop <= 0) break; }
  }
  clearTimeout(logoBdTimer);
  logoBdTimer = setTimeout(() => idbSet('logobd', { ...logoBd }), 3000);
}
const logoQueue = [];
let logoActive = 0, logoCtx = null;
function probeLogo(url, done) {
  const probe = new Image();
  let finished = false, tm = null;
  const fin = (mode, persist) => {
    if (finished) return;
    finished = true; clearTimeout(tm);
    probe.onload = probe.onerror = null;
    if (persist) rememberBackdrop(url, mode);
    done(mode);
  };
  tm = setTimeout(() => fin('theme', false), LOGO_PROBE_TIMEOUT);   // a hung probe must not block the queue
  probe.crossOrigin = 'anonymous';
  probe.decoding = 'async';
  probe.onload = () => {
    try {
      if (!logoCtx) {
        const canvas = document.createElement('canvas');
        canvas.width = canvas.height = 32;
        logoCtx = canvas.getContext('2d', { willReadFrequently: true });
      }
      logoCtx.clearRect(0, 0, 32, 32);
      logoCtx.drawImage(probe, 0, 0, 32, 32);
      const px = logoCtx.getImageData(0, 0, 32, 32).data;
      let alphaPixels = 0, count = 0, lum = 0;
      for (let i = 0; i < px.length; i += 4) {
        const a = px[i + 3] / 255;
        if (a < .95) alphaPixels++;
        if (a < .2) continue;
        lum += (.2126 * px[i] + .7152 * px[i + 1] + .0722 * px[i + 2]) / 255;
        count++;
      }
      if (alphaPixels / 1024 < .05 || !count) return fin('theme', true);
      const avg = lum / count;
      fin(avg > .70 ? 'dark' : avg < .28 ? 'light' : 'theme', true);
    } catch (_) { fin('theme', true); }
  };
  probe.onerror = () => fin('theme', true);
  probe.src = url;
}
function pumpLogoQueue() {
  while (logoActive < LOGO_CONCURRENCY && logoQueue.length) {
    const job = logoQueue.pop();
    logoActive++;
    probeLogo(job.url, mode => { logoActive--; job.resolve(mode); pumpLogoQueue(); });
  }
}
function detectLogoBackdrop(url) {
  if (logoAnalysis.has(url)) return logoAnalysis.get(url);
  const result = logoBdReady.then(() => {
    const known = logoBd[url];
    if (known) return known;
    return new Promise(resolve => { logoQueue.push({ url, resolve }); pumpLogoQueue(); });
  });
  logoAnalysis.set(url, result);
  return result;
}
function prepareLogo(el, url) {
  el.dataset.logoUrl = url;
  const known = logoBd[url];
  el.dataset.detectedBackdrop = known || 'theme';
  applyLogoMode(el, url);
  if (known) return;                      // already analysed: no probe, no promise
  detectLogoBackdrop(url).then(mode => {
    el.dataset.detectedBackdrop = mode;
    applyLogoMode(el, url);
  });
}
function syncVisibleLogoModes() {
  document.querySelectorAll('.logo[data-logo-url], .nowlogo[data-logo-url]').forEach(el => applyLogoMode(el, el.dataset.logoUrl));
}
function cycleLogoMode(el, url) {
  const modes = logoModesForTheme();
  const current = LOGO_MODES.includes(modes[url]) ? modes[url] : 'auto';
  const next = LOGO_MODES[(LOGO_MODES.indexOf(current) + 1) % LOGO_MODES.length];
  modes[url] = next;
  saveSettings();
  applyLogoMode(el, url);
}

// The player only ever plays what this service publishes; the query carries the playlist token.
// Relative, so that a page opened through a device link stays behind it. Only a well-formed token is passed on.
const playlistToken = new URLSearchParams(location.search).get('token') || '';
const playlistUrl = /^[A-Za-z0-9._~-]{16,}$/.test(playlistToken)
  ? 'playlist.m3u?token=' + encodeURIComponent(playlistToken) : 'playlist.m3u';
const playlists = [{ id: 'mediaflow', name: 'MediaFlow', url: playlistUrl, enabled: true }];

const plData = {};            // playlist id -> { raw, idx, info, ts, sig }
const plStatus = {};          // playlist id -> { n, info, err, warn }

let channels = [];            // merged channel objects
let byUrl = new Map();        // stream url -> channel
let favs = [], favUrls = new Set();
let recent = [];
let dead = store.get('dead', {});
for (const k of Object.keys(dead)) if (Date.now() - dead[k].t > DEAD_TTL) delete dead[k];

let view = store.get('view', 'category');
if (!['fav', 'recent', 'category', 'all'].includes(view)) view = 'category';
let query = '';
let openGroup = null;
let rows = [], rendered = 0;
let shown = [];               // channels currently displayed (zap list)
let loadToken = 0;

/** Channel shape: { uid, name, logo, id, cats[], sources[], streams:[{url,source,name,quality}] } */
function quality(n) {
  n = String(n || '').toLowerCase();
  if (/\b(?:2160p?|4k|uhd)\b/.test(n)) return 2160;
  const m = n.match(/\b(4320|1440|1080|720|576|540|480|360|240)p?\b/);
  return m ? +m[1] : 0;
}
const slim = ch => ({ name: ch.name, logo: ch.logo, id: ch.id, cats: ch.cats, sources: ch.sources, streams: ch.streams });
function revive(o) {
  if (!o || !Array.isArray(o.streams) || !o.streams.length) return null;
  const ch = { name: o.name || 'Unnamed channel', logo: o.logo || '', id: o.id || '', cats: o.cats || [], sources: o.sources || [], streams: o.streams };
  ch.uid = ch.streams[0].url;
  return ch;
}
favs = store.get('favs', []).map(revive).filter(Boolean);
recent = store.get('recent', []).map(revive).filter(Boolean);
const refreshFavUrls = () => { favUrls = new Set(favs.flatMap(f => f.streams.map(s => s.url))); };
refreshFavUrls();
const isFav = ch => ch.streams.some(s => favUrls.has(s.url));

const canonId = id => norm(String(id || '').split('@')[0]).trim();

function buildChannels(entries) {
  const seen = new Set(), byId = new Map(), out = [];
  for (const e of entries) {
    if (!e.url || seen.has(e.url)) continue;       // the same stream URL is never listed twice
    seen.add(e.url);
    const stream = { url: e.url, source: e.source, playlistId: e.playlistId, id: e.id, name: e.name, quality: quality(e.name) };
    const key = settings.merge === 'id' ? canonId(e.id) : '';   // merge ONLY on identical tvg-id, never on name
    let ch = key ? byId.get(key) : null;
    if (!ch) {
      ch = { name: e.name, logo: e.logo, id: e.id, cats: [], sources: [], streams: [] };
      out.push(ch);
      if (key) byId.set(key, ch);
    }
    if (!ch.logo && e.logo) ch.logo = e.logo;
    e.cats.forEach(v => uniq(ch.cats, v));
    uniq(ch.sources, e.source);
    ch.streams.push(stream);
  }
  for (const ch of out) {
    ch.streams.sort((a, b) => b.quality - a.quality);   // stable: playlist order kept for ties
    ch.name = ch.streams[0].name;
    ch.uid = ch.streams[0].url;
    ch.cats.sort(collator.compare);
  }
  return out.sort((a, b) => collator.compare(a.name, b.name));
}

/* =====================================================================
   DOM references
   ===================================================================== */
let video = $('video');          // `let`: the element is replaced when it keeps text tracks of the previous channel
const box = $('video-box'), list = $('channel-list'), searchEl = $('search');
const statusEl = $('status'), noteEl = $('note'), detailsEl = $('details'), epgLineEl = $('epg-line'), recordTimecodeEl = $('record-timecode'), statsEl = $('stats'), dlg = $('settings');
const selStream = $('sel-stream'), selQ = $('sel-quality'), selA = $('sel-audio'), selS = $('sel-subs');
// On mouse/trackpad devices, enable native controls only while the pointer is over the player.
// Touch devices keep controls available because they have no hover state.
const hoverControls = matchMedia('(hover: hover) and (pointer: fine)').matches;
video.controls = !hoverControls || box.matches(':hover');
box.addEventListener('pointerenter', e => {
  if (hoverControls && e.pointerType !== 'touch') video.controls = true;
});
box.addEventListener('pointerleave', e => {
  if (hoverControls && e.pointerType !== 'touch') video.controls = false;
});
box.addEventListener('pointerdown', e => {
  if (e.pointerType === 'touch') video.controls = true;
});
const btnBack = $('btn-back'), btnFwd = $('btn-fwd'), btnFav = $('btn-fav');
const btnRecord = $('btn-record');

/* =====================================================================
   Playlist loading (cached in IndexedDB)
   ===================================================================== */
let guideUrl = '';

async function fetchText(url) {
  const res = await fetch(url, { cache: 'no-cache' });
  if (!res.ok) throw new Error(res.status === 401 || res.status === 403
    ? '访问口令不正确，请从管理页面重新打开播放器' : 'HTTP ' + res.status);
  return res.text();
}

async function loadPlaylist(p) {
  const key = 'pl:' + p.id;
  try {
    const text = await fetchText(p.url);
    const raw = parseM3U(text);
    const guide = /x-tvg-url="(\/(?!\/)[^"]*)"/.exec(text);
    const entry = { raw, guide: guide ? guide[1] : '', text };
    idbSet(key, entry);
    plStatus[p.id] = { n: raw.length };
    return entry;
  } catch (err) {
    Logger.error('PLAYLIST', 'load failed', err);
    const msg = err instanceof TypeError ? '无法连接到 MediaFlow 服务' : err.message;
    plStatus[p.id] = { err: msg };
    return (await idbGet(key)) || { raw: [], guide: '' };
  }
}

async function loadAll() {
  const my = ++loadToken;
  if (!channels.length) setListMsg('正在加载频道…');
  const data = await loadPlaylist(playlists[0]);
  if (my !== loadToken) return;
  plData[playlists[0].id] = data;
  guideUrl = data.guide;
  rebuild();
  if (!channels.length) setListMsg(plStatus[playlists[0].id].err || '还没有频道。请到管理页面添加信号源并刷新。');
}

/* What the management page changes shows up here without reloading: the list is read again now and
   then, when the page is looked at again and when the network comes back. */
const SYNC_EVERY = 30000;
let syncing = false;

async function sync() {
  const p = playlists[0];
  if (syncing || document.hidden) return;
  syncing = true;
  const my = loadToken;
  try {
    const known = plData[p.id] && plData[p.id].text;
    const text = await fetchText(p.url);
    if (my !== loadToken || text === known) return;
    await loadAll();
    follow();
  } catch (err) {
    Logger.warn('PLAYLIST', 'sync failed', err); // the list on screen stays
  } finally {
    syncing = false;
  }
}

/** The playing channel in the new list; playback itself is left alone. */
function follow() {
  if (!cur) return;
  const next = (curStream && byUrl.get(curStream.url)) || channels.find(c => c.name === cur.name);
  if (!next) return setNote('当前频道已从列表中移除。');
  cur = next;
  populateStreamSelect();
  updateFavBtn();
  markActive();
  if (statusEl.classList.contains('error')) retune();
}

/** Tunes in again: after a long pause or an outage the old position no longer exists. */
function retune() {
  if (!cur) return;
  play(cur, { prefer: curStream && curStream.url, record: false, auto: true });
}

/** Re-resolve metadata and re-merge every enabled playlist from the cached raw entries. */
function rebuild() {
  const entries = [];
  for (const p of playlists) {
    if (!p.enabled || !plData[p.id]) continue;
    const d = plData[p.id];
    for (const raw of d.raw) entries.push(resolveEntry(raw, p));
  }
  channels = buildChannels(entries);
  byUrl = new Map();
  for (const ch of channels) for (const s of ch.streams) byUrl.set(s.url, ch);
  bumpList();
  render();
  updateCount();
}

/* =====================================================================
   Channel list: rows, rendering in batches, cursor
   ===================================================================== */
const matches = (ch, q) => !q || (ch._n || (ch._n = norm(ch.name + ' ' + ch.cats.join(' ') + ' ' + ch.sources.join(' ')))).includes(q);
const isHidden = ch =>
  (settings.hideDead && dead[ch.uid] && !(cur && cur.uid === ch.uid));
const unknownLabel = g => g === '未分类';

/* The visible channel set and the category grouping only change when channels, the
   dead list, the hide options or the playing channel change; they are cached until bumpList(). */
let baseCache = null, groupCache = null;
const bumpList = () => { baseCache = null; groupCache = null; };
const getBase = () => baseCache || (baseCache = channels.filter(c => !isHidden(c)));
function getGroups() {
  if (groupCache && groupCache.view === view) return groupCache;
  const map = new Map();
  for (const c of getBase()) {
    const keys = c.cats.length ? c.cats : ['未分类'];
    for (const k of keys) { let a = map.get(k); if (!a) map.set(k, a = []); a.push(c); }
  }
  const keys = [...map.keys()].sort((a, b) => (unknownLabel(a) - unknownLabel(b)) || collator.compare(a, b));
  return (groupCache = { view, map, keys });
}

function buildRows() {
  const q = norm(query.trim());
  const asRows = (arr, group) => arr.map(ch => ({ t: 'c', ch, group }));
  shown = [];
  if (view === 'fav' || view === 'recent') {
    shown = (view === 'fav' ? favs : recent).filter(c => matches(c, q));
    return asRows(shown);
  }
  if (view === 'all' || q) {
    shown = getBase().filter(c => matches(c, q));
    return asRows(shown);
  }
  const { map, keys } = getGroups();
  const out = [];
  for (const k of keys) {
    const arr = map.get(k), open = openGroup === k;
    out.push({ t: 'h', g: k, n: arr.length, open });
    if (open) { shown = arr; out.push(...asRows(arr, k)); }
  }
  return out;
}

const rowMap = new Map();     // data-id -> row element (O(1) lookups instead of attribute selectors)
let activeEl = null;
function setListMsg(text) {
  list.textContent = '';
  rowMap.clear(); activeEl = null;
  list.append(h('li', { class: 'msg', text }));
}
function emptyMessage() {
  if (view === 'fav') return '还没有收藏。\n点频道旁的 ☆，或按 S。';
  if (view === 'recent') return '还没有播放记录。';
  if (query.trim()) return '没有找到“' + query.trim() + '”。';
  if (!channels.length) {
    const errs = playlists.filter(p => p.enabled && plStatus[p.id] && plStatus[p.id].err).map(p => p.name + ': ' + plStatus[p.id].err);
    return errs.length ? errs.join('\n') : '还没有频道。请到管理页面添加信号源。';
  }
  return '暂无内容。';
}

const findRow = id => rowMap.get(id) || null;
const cursorEl = () => {
  const a = document.activeElement;
  return a && a.classList && a.classList.contains('row') && list.contains(a) ? a : null;
};

function render(o = {}) {
  const c = cursorEl();
  const keepId = o.focusId !== undefined ? o.focusId : (c ? c.dataset.id : null);
  rows = buildRows();
  list.textContent = '';
  rowMap.clear(); activeEl = null;
  rendered = 0;
  if (!rows.length) { setListMsg(emptyMessage()); updateCount(); return; }
  appendRows(CHUNK);
  if (keepId) {
    let el = findRow(keepId);
    while (!el && rendered < rows.length) { appendRows(CHUNK); el = findRow(keepId); }
    if (el) { el.focus({ preventScroll: true }); el.scrollIntoView({ block: o.scroll === 'start' ? 'start' : 'nearest' }); }
  }
  updateCount();
}

function appendRows(n) {
  const frag = document.createDocumentFragment();
  const end = Math.min(rows.length, rendered + n);
  for (; rendered < end; rendered++) frag.appendChild(rowEl(rows[rendered]));
  list.appendChild(frag);
}

function rowEl(r) {
  const li = document.createElement('li');
  li.tabIndex = -1;
  if (r.t === 'h') {
    li.className = 'row group' + (r.open ? ' open' : '');
    li.dataset.id = 'g:' + r.g; li.dataset.group = r.g;
    li.setAttribute('role', 'button'); li.setAttribute('aria-expanded', String(r.open));
    li.append(h('span', { text: (r.open ? '▾ ' : '▸ ') + r.g }), h('span', { class: 'cnt', text: r.n }));
    rowMap.set(li.dataset.id, li);
    return li;
  }
  const ch = r.ch;
  li._ch = ch;
  li.className = 'row channel';
  li.dataset.id = 'c:' + ch.uid;
  if (r.group) li.dataset.group = r.group;
  if (cur && cur.uid === ch.uid) { li.classList.add('active'); activeEl = li; }
  if (dead[ch.uid]) { li.classList.add('dead'); li.title = '上次打开失败'; }

  const logo = h('div', { class: 'logo', title: '台标底色：自动 · 点击切换' });
  if (ch.logo) {
    const img = h('img', { alt: '', loading: 'lazy', decoding: 'async', referrerpolicy: 'no-referrer' });
    img.onerror = () => img.remove();
    img.onload = () => prepareLogo(logo, ch.logo);
    img.src = ch.logo;
    logo.append(img);
  }
  const name = h('span', { class: 'name', text: ch.name });
  if (ch.streams.length > 1) name.append(h('span', { class: 'badge multi', text: '×' + ch.streams.length, title: ch.streams.length + ' streams: ' + ch.sources.join(', ') }));
  const sub = view === 'category' ? '' : ch.cats.join(', ');
  const on = isFav(ch);
  li.append(logo, h('div', { class: 'txt' }, name, h('span', { class: 'sub', text: sub })),
    h('button', { class: 'star' + (on ? ' on' : ''), type: 'button', tabindex: '-1', title: '收藏', text: on ? '★' : '☆' }));
  rowMap.set(li.dataset.id, li);
  return li;
}

list.addEventListener('click', e => {
  const logoTile = e.target.closest('.logo');
  if (logoTile) {
    const li = logoTile.closest('li.row');
    if (li && li._ch && li._ch.logo) { e.preventDefault(); e.stopPropagation(); cycleLogoMode(logoTile, li._ch.logo); }
    return;
  }
  const li = e.target.closest('li.row');
  if (!li) return;
  if (li.classList.contains('group')) { toggleGroup(li.dataset.group); return; }
  const ch = li._ch;
  if (!ch) return;
  if (e.target.closest('.star')) { toggleFav(ch); li.focus({ preventScroll: true }); }
  else play(ch);
});
list.addEventListener('scroll', () => {
  if (rendered < rows.length && list.scrollTop + list.clientHeight > list.scrollHeight - 600) appendRows(CHUNK);
}, { passive: true });

function toggleGroup(g, open) {
  const want = open === undefined ? openGroup !== g : open;
  openGroup = want ? g : null;
  render({ focusId: 'g:' + g, scroll: want ? 'start' : 'nearest' });
}

function focusRow(el) { if (el) { el.focus({ preventScroll: true }); el.scrollIntoView({ block: 'nearest' }); } }
const asRow = el => (el && el.classList.contains('row') ? el : null);
function moveCursor(delta) {
  const c = cursorEl();
  let el;
  if (!c) el = asRow(delta > 0 ? list.firstElementChild : list.lastElementChild);
  else {
    el = delta > 0 ? c.nextElementSibling : c.previousElementSibling;
    if (!el && delta > 0 && rendered < rows.length) { appendRows(CHUNK); el = c.nextElementSibling; }
    if (!el) el = c;
  }
  focusRow(el);
}
function jumpCursor(last) {
  if (last) while (rendered < rows.length) appendRows(CHUNK);
  focusRow(asRow(last ? list.lastElementChild : list.firstElementChild));
}
function revealChannel(ch) {
  let el = findRow('c:' + ch.uid);
  while (!el && rendered < rows.length) { appendRows(CHUNK); el = findRow('c:' + ch.uid); }
  if (el) el.scrollIntoView({ block: 'nearest' });
}

function updateCount() {
  $('count').textContent = channels.length.toLocaleString('zh-CN') + ' 个频道';
  $('fav-count').textContent = favs.length ? ' (' + favs.length + ')' : '';
}
function markActive() {
  if (activeEl) activeEl.classList.remove('active');
  activeEl = cur ? findRow('c:' + cur.uid) : null;
  if (activeEl) activeEl.classList.add('active');
}

/* =====================================================================
   Favorites / recent / history
   ===================================================================== */
function toggleFav(ch) {
  if (isFav(ch)) {
    const urls = new Set(ch.streams.map(s => s.url));
    favs = favs.filter(f => !f.streams.some(s => urls.has(s.url)));
  } else favs.push(slim(ch));
  store.set('favs', favs);
  refreshFavUrls();
  if (view === 'fav') {
    const st = list.scrollTop;
    render();
    list.scrollTop = st;
  } else {
    const el = findRow('c:' + ch.uid);
    if (el) { const b = el.querySelector('.star'); const on = isFav(ch); b.classList.toggle('on', on); b.textContent = on ? '★' : '☆'; }
  }
  updateFavBtn();
  updateCount();
}
function updateFavBtn() {
  const on = !!(cur && isFav(cur));
  btnFav.textContent = on ? '★ 已收藏' : '☆ 收藏';
  btnFav.classList.toggle('on', on);
  btnFav.disabled = !cur;
}
function pushRecent(ch) {
  recent = [slim(ch), ...recent.filter(r => r.streams[0].url !== ch.uid)].slice(0, 20).map(revive);
  store.set('recent', recent.map(slim));
  if (view === 'recent') { const st = list.scrollTop; render({ focusId: null }); list.scrollTop = st; }
}

let hist = [], hIdx = -1;
function addHistory(ch, url) {
  const e = hist[hIdx];
  if (e && e.ch.uid === ch.uid) e.url = url;
  else {
    hist = hist.slice(0, hIdx + 1);
    hist.push({ ch, url });
    const limit = settings.historyMax;
    if (hist.length > limit) {
      const excess = hist.length - limit;
      hist.splice(0, excess);
      hIdx = Math.max(-1, hIdx - excess);
    }
    hIdx = hist.length - 1;
  }
  updateNav();
}
function goHistory(d) {
  const i = hIdx + d;
  if (i < 0 || i >= hist.length) return;
  hIdx = i;
  play(hist[i].ch, { record: false, prefer: hist[i].url });
  updateNav();
}
function updateNav() {
  btnBack.disabled = hIdx <= 0;
  btnFwd.disabled = hIdx < 0 || hIdx >= hist.length - 1;
}

/* =====================================================================
   Status, notes, overlay
   ===================================================================== */
let nameTimer = null, noteTimer = null;
const inAppFs = () => document.fullscreenElement === box;

function setStatus(kind, text, detail) {
  statusEl.className = 'status ' + (kind || '');
  statusEl.textContent = text || '';
  statusEl.title = detail || '';
  statusEl.hidden = !text;
  epgLineEl.hidden = !settings.epgEnabled || !!text || !epgLineEl.textContent;
  updateOverlay();
}
function setNote(text) {
  clearTimeout(noteTimer);
  noteEl.textContent = text || '';
  noteEl.hidden = !text;
  if (text) noteTimer = setTimeout(() => { noteEl.hidden = true; }, 8000);
}
function updateOverlay() {
  box.classList.toggle('fs', inAppFs());
  const ov = $('ov-status');
  ov.textContent = statusEl.textContent;
  ov.hidden = !statusEl.textContent;
  ov.className = 'ov-status status ' + statusEl.className.replace(/^status\s*/, '');
}
function flashName() {
  const n = $('ov-name');
  n.classList.add('show');
  clearTimeout(nameTimer);
  nameTimer = setTimeout(() => n.classList.remove('show'), 4000);
}

/* =====================================================================
   Playback engine (hls.js / native HLS, automatic fallback between streams)
   ===================================================================== */
let hls = null, run = 0, attempt = 0, cur = null, curStream = null;
const RETRY_AFTER = [10000, 30000, 60000];
const STALE_AFTER = 20000; // a live stream paused longer than this is no longer there
let retries = 0, pausedAt = 0;
let tried = new Set(), opts = {}, failInfo = { total: 0, geo: 0, last: null };
let timer = null, playing = false, runPlayed = false, recordPending = false;
let smoothNow = false, plainRetried = false, stallTimer = 0, recoveries = 0, netRetries = 0, skipChain = 0, bitrate = 0, ignoreVol = false;
let mediaRecorder = null, recordStream = null, recordedChunks = [], recordingStartedAt = 0, recordingChannelName = '';
let recordRaf = 0, recordLastTc = '', recordingUrl = null, recordFinalizing = false;
const recordFormats = ['video/webm;codecs=vp9,opus', 'video/webm;codecs=vp8,opus', 'video/webm', 'video/mp4'];

function recordSupported() {
  return !!((video.captureStream || video.mozCaptureStream) && typeof MediaRecorder !== 'undefined');
}
// Display-only 25 fps timecode; the source stream's actual frame rate is not exposed here.
function recordTimecode() {
  const totalFrames = Math.floor(Math.max(0, Date.now() - recordingStartedAt) * 25 / 1000);
  const frames = totalFrames % 25;
  const totalSeconds = Math.floor(totalFrames / 25);
  const hours = String(Math.floor(totalSeconds / 3600)).padStart(2, '0');
  const minutes = String(Math.floor(totalSeconds / 60) % 60).padStart(2, '0');
  const seconds = String(totalSeconds % 60).padStart(2, '0');
  return 'REC: ' + hours + ':' + minutes + ':' + seconds + ':' + String(frames).padStart(2, '0');
}
/** Light per-frame loop: touches the DOM only when the timecode text actually changes. */
function tickRecordTimecode() {
  recordRaf = 0;
  if (!mediaRecorder || mediaRecorder.state !== 'recording') return;
  const tc = recordTimecode();
  if (tc !== recordLastTc) { recordLastTc = tc; recordTimecodeEl.textContent = tc; }
  recordRaf = requestAnimationFrame(tickRecordTimecode);
}
function stopRecordTicker() {
  if (recordRaf) { cancelAnimationFrame(recordRaf); recordRaf = 0; }
}
function updateRecordControls() {
  const active = !!mediaRecorder && mediaRecorder.state === 'recording';
  const supported = recordSupported();
  btnRecord.hidden = !settings.dvrEnabled;
  btnRecord.disabled = !supported || recordFinalizing;
  btnRecord.classList.toggle('is-recording', active);
  btnRecord.textContent = '● REC';
  btnRecord.title = !supported ? '此浏览器不支持录制' : active ? '录制中 · 再次点击停止并下载' : recordFinalizing ? '正在生成录制文件' : 'Record the current stream';
  recordTimecodeEl.classList.toggle('is-visible', active);
  if (active) { if (!recordRaf) { recordLastTc = ''; tickRecordTimecode(); } }
  else stopRecordTicker();
}
function startRecording() {
  if (!recordSupported()) {
    btnRecord.title = '此浏览器不支持录制';
    return;
  }
  if (!cur || video.readyState < 2) {
    btnRecord.title = '请先播放频道，画面出现后再录制';
    return;
  }
  try {
    const capture = video.captureStream || video.mozCaptureStream;
    recordStream = capture.call(video);
    if (!recordStream.getTracks().some(t => t.readyState === 'live')) throw new Error('The browser did not provide a live capture stream.');
    const mimeType = recordFormats.find(type => MediaRecorder.isTypeSupported && MediaRecorder.isTypeSupported(type));
    mediaRecorder = mimeType ? new MediaRecorder(recordStream, { mimeType }) : new MediaRecorder(recordStream);
    recordedChunks = [];
    mediaRecorder.ondataavailable = e => { if (e.data && e.data.size) recordedChunks.push(e.data); };
    mediaRecorder.onerror = () => {
      btnRecord.title = '录制出错';
    };
    mediaRecorder.onstop = () => {
      stopRecordTicker(); recordFinalizing = false;
      if (recordStream) { recordStream.getTracks().forEach(track => track.stop()); recordStream = null; }
      const type = mediaRecorder && mediaRecorder.mimeType || 'video/webm';
      const blob = new Blob(recordedChunks, { type });
      recordedChunks = [];
      if (recordingUrl) URL.revokeObjectURL(recordingUrl);
      recordingUrl = blob.size ? URL.createObjectURL(blob) : null;
      const ext = (type.match(/^video\/([a-z0-9.+-]+)/i) || [null, 'webm'])[1];
      const safeName = (recordingChannelName || 'IPTV-recording').replace(/[^a-z0-9._-]+/gi, '_').replace(/^_+|_+$/g, '') || 'IPTV-recording';
      const savedAt = new Date(recordingStartedAt);
      const pad2 = n => String(n).padStart(2, '0');
      const datePart = pad2(savedAt.getDate()) + '.' + pad2(savedAt.getMonth() + 1) + '.' + savedAt.getFullYear();
      // Colons are invalid in Windows filenames, so use dashes between the local-time fields.
      const timePart = pad2(savedAt.getHours()) + '-' + pad2(savedAt.getMinutes()) + '-' + pad2(savedAt.getSeconds());
      const filename = safeName + '_' + datePart + '_' + timePart + '.' + ext;
      mediaRecorder = null;
      updateRecordControls();
      if (recordingUrl) {
        const link = document.createElement('a');
        link.href = recordingUrl;
        link.download = filename;
        link.style.display = 'none';
        document.body.append(link);
        link.click();
        link.remove();
        btnRecord.title = '已开始下载 · ' + filename + ' · ' + (blob.size / 1024 / 1024).toFixed(1) + ' MB';
        const urlToRevoke = recordingUrl;
        setTimeout(() => URL.revokeObjectURL(urlToRevoke), 60000);
      } else btnRecord.title = '这条线路没有录到数据';
    };
    recordingStartedAt = Date.now();
    recordingChannelName = cur.name || 'IPTV-recording';
    mediaRecorder.start(1000);
    updateRecordControls();           // also starts the timecode ticker
  } catch (err) {
    if (recordStream) { recordStream.getTracks().forEach(track => track.stop()); recordStream = null; }
    mediaRecorder = null;
    updateRecordControls();
    btnRecord.title = '无法开始录制：' + (err.message || '线路不支持');
  }
}
function stopRecording(reason) {
  if (!mediaRecorder || mediaRecorder.state !== 'recording') return;
  recordFinalizing = true;
  stopRecordTicker();
  try { mediaRecorder.stop(); }
  catch (err) { recordFinalizing = false; btnRecord.title = (reason ? reason + ' ' : '') + '录制未能完成：' + err.message; }
  updateRecordControls();
}

/** Remove every subtitle / text track left on the <video> by the previous channel.
 *  Without this, the native CC menu keeps the old channel's subtitles until a page refresh. */
function clearTextTracks() {
  // TextTrack objects created by HLS/native playback cannot always be removed in place.
  const tt = video.textTracks;
  if (tt) {
    for (let i = 0; i < tt.length; i++) {
      const t = tt[i];
      try { t.mode = 'disabled'; } catch (_) {}
      try {
        const cues = t.cues;
        if (cues) for (let j = cues.length - 1; j >= 0; j--) { try { t.removeCue(cues[j]); } catch (_) {} }
      } catch (_) {}
    }
  }
  // Also remove any explicit <track> elements from the old video.
  video.querySelectorAll('track').forEach(t => t.remove());
}

function teardown() {
  if (mediaRecorder && mediaRecorder.state === 'recording') stopRecording('Playback changed.');
  if (hls) {
    try { hls.subtitleDisplay = false; } catch (_) {}
    try { hls.destroy(); } catch (_) {}
    hls = null;
  }
  clearTimeout(stallTimer);
  clearTextTracks();
  video.pause();
  video.removeAttribute('src');
  try { video.load(); } catch (_) {}
  replaceVideoElement();
}

/** Recreate the video element on every stream change. Some browsers retain their native CC
 *  selection even after tracks are disabled or removed, so checking textTracks.length is not enough.
 *  In fullscreen, keep the current element to avoid exiting fullscreen and clear tracks in place. */
function replaceVideoElement() {
  const old = video;
  if (document.fullscreenElement === old) { clearTextTracks(); return; }
  const nv = old.cloneNode(false);            // keeps id, playsinline, controls, controlslist, no children
  nv.removeAttribute('src');
  nv.controls = old.controls;
  nv.volume = old.volume;
  nv.muted = old.muted;
  old.replaceWith(nv);
  video = nv;
  bindVideo(nv);
  Logger.debug('PLAYER', 'Video element recreated (cleared leftover text tracks)');
}

function play(ch, o = {}) {
  if (!ch || !ch.streams || !ch.streams.length) return;
  run++;
  // A failed channel is only shown while it is the playing one, so the cached list may change
  if (settings.hideDead && ((cur && dead[cur.uid]) || dead[ch.uid])) bumpList();
  cur = ch; opts = o; smoothNow = settings.smooth; plainRetried = false;
  tried = new Set(); failInfo = { total: 0, geo: 0, last: null };
  runPlayed = false; recordPending = o.record !== false;
  if (!o.auto) { skipChain = 0; retries = 0; }
  store.set('last', slim(ch));

  $('now-name').textContent = ch.name;
  $('now-meta').textContent = ch.cats.join(', ');
  const lg = $('now-logo');
  if (ch.logo) { lg.hidden = false; lg.referrerPolicy = 'no-referrer'; lg.onerror = () => { lg.hidden = true; }; lg.onload = () => prepareLogo(lg, ch.logo); lg.src = ch.logo; }
  else lg.hidden = true;
  $('ov-name').textContent = ch.name;
  if (inAppFs()) flashName();
  document.title = ch.name + ' · ' + APP;
  setNote('');
  resetTracks();
  populateStreamSelect();
  updateFavBtn();
  markActive();
  Logger.info('PLAYER', 'Play: ' + ch.name, { streams: ch.streams.length });
  nextStream(run);
}

function candidates() {
  let s = cur.streams;
  if (opts.force) return s.filter(x => x.url === opts.force);
  if (opts.prefer) {
    const i = s.findIndex(x => x.url === opts.prefer);
    if (i > 0) s = [s[i], ...s.slice(0, i), ...s.slice(i + 1)];
  }
  return s;
}
function nextStream(r) {
  if (r !== run) return;
  const next = candidates().find(s => !tried.has(s.url));
  if (!next) return failAll(r);
  tried.add(next.url);
  startStream(r, next);
}

/** Buffering that does not end: another line first, then the small transcode of this one. */
function onStall(r, a) {
  if (r !== run || a !== attempt) return;
  if (candidates().some(s => !tried.has(s.url))) return failStream(r, a, 'timeout', '缓冲超过 ' + STALL_TIMEOUT / 1000 + ' 秒');
  if (smoothNow) {
    // the transcode itself stalls: the original once more, then give up with a message
    if (plainRetried) return failStream(r, a, 'timeout', '长时间缓冲');
    plainRetried = true;
    smoothNow = false;
    return startStream(r, curStream);
  }
  if (plainRetried) return failStream(r, a, 'timeout', '长时间缓冲');
  smoothNow = true;
  setNote('网络或设备较慢，已改用流畅模式。');
  startStream(r, curStream);
}

function startStream(r, stream) {
  const a = ++attempt;
  const source = smoothNow ? stream.url + (stream.url.includes('?') ? '&' : '?') + 'q=smooth' : stream.url;
  clearTimeout(stallTimer);

  curStream = stream; bitrate = 0; playing = false; recoveries = 0; netRetries = 0; pausedAt = 0;
  updateEpg();
  clearTimeout(timer);
  teardown();
  setStatus('loading', tried.size > 1 ? '正在尝试备用线路…' : '连接中…');
  updateDetails();
  timer = setTimeout(() => { if (r === run && a === attempt && !playing) failStream(r, a, 'timeout', START_TIMEOUT / 1000 + ' 秒内没有数据'); }, START_TIMEOUT);

  if (window.Hls && Hls.isSupported()) {
    // Buffer targets reduce memory use, but maxBufferLength is guaranteed even if maxBufferSize is exceeded;
    // 30 MB is therefore not a strict memory ceiling.
    const hh = new Hls({ enableWorker: true, lowLatencyMode: false, backBufferLength: 30, maxBufferLength: 30, maxBufferSize: 30 * 1000 * 1000 });
    hls = hh;
    hh.on(Hls.Events.MANIFEST_PARSED, () => { if (hh !== hls || a !== attempt) return; buildQuality(hh); startPlayback(r, a); });
    hh.on(Hls.Events.LEVEL_SWITCHED, (_, d) => {
      if (hh !== hls) return;
      const lv = hh.levels[d.level];
      if (lv) { bitrate = lv.bitrate || 0; updateDetails(); }
    });
    hh.on(Hls.Events.AUDIO_TRACKS_UPDATED, () => { if (hh === hls) buildAudio(hh); });
    hh.on(Hls.Events.SUBTITLE_TRACKS_UPDATED, () => { if (hh === hls) buildSubs(hh); });
    // hls.js updates subtitleTrack when its native text track is changed from the browser CC menu.
    hh.on(Hls.Events.SUBTITLE_TRACK_SWITCH, () => { if (hh === hls) buildSubs(hh); });
    hh.on(Hls.Events.ERROR, (_, d) => {
      if (hh !== hls || a !== attempt || !d.fatal) return;
      const code = d.response && d.response.code;
      Logger.warn('HLS', 'Fatal error: ' + d.details, { code, source: stream.source });
      if (d.type === Hls.ErrorTypes.NETWORK_ERROR) {
        if (code === 403 || code === 451) return failStream(r, a, 'geo', 'HTTP ' + code);
        if (code === 404 || code === 410) return failStream(r, a, 'error', 'HTTP ' + code);
        if (netRetries++ < 2) { hh.startLoad(); return; }
        return failStream(r, a, 'error', code ? 'HTTP ' + code : '网络错误');
      }
      if (d.type === Hls.ErrorTypes.MEDIA_ERROR && recoveries++ < 1) { setStatus('loading', '正在恢复…'); hh.recoverMediaError(); return; }
      failStream(r, a, 'error', d.details);
    });
    hh.loadSource(source);
    hh.attachMedia(video);
  } else if (video.canPlayType('application/vnd.apple.mpegurl')) {
    video.src = source;
    startPlayback(r, a);
  } else {
    failStream(r, a, 'error', window.Hls ? '此浏览器无法播放' : '播放组件加载失败，请刷新页面');
  }
}

function startPlayback(r, a) {
  const p = video.play();
  if (p && p.catch) p.catch(err => {
    if (r !== run || a !== attempt || !err) return;
    if (err.name === 'NotAllowedError') {            // autoplay with sound is blocked: start muted
      if (!video.muted) ignoreVol = true;
      video.muted = true;
      video.play().catch(() => {});
      setNote('浏览器限制自动播放声音，已静音播放；点击喇叭图标开启声音。');
    }
  });
}

function failStream(r, a, kind, msg) {
  if (r !== run || a !== attempt) return;
  failInfo.total++;
  if (kind === 'geo') failInfo.geo++;
  failInfo.last = { kind, msg };
  Logger.warn('PLAYER', 'Stream failed (' + kind + '): ' + msg, { url: curStream && curStream.url });
  nextStream(r);
}

function failAll(r) {
  if (r !== run) return;
  clearTimeout(timer);
  teardown();
  const allGeo = failInfo.geo > 0 && failInfo.geo === failInfo.total;
  const last = failInfo.last || { kind: 'error', msg: '' };
  if (allGeo) setStatus('geo', '可能受地区限制', last.msg);
  else if (last.kind === 'timeout') setStatus('error', '线路无响应（超时）', last.msg);
  else setStatus('error', '频道暂时无法播放', last.msg);
  updateDetails();
  Logger.error('PLAYER', 'All streams failed for ' + cur.name);
  const c = cur;
  // a short outage heals by itself: try again a few times, ever more slowly
  if (!settings.autoSkip && retries < RETRY_AFTER.length) {
    setTimeout(() => { if (r === run && cur && statusEl.classList.contains(allGeo ? 'geo' : 'error')) retune(); }, RETRY_AFTER[retries++]);
  }
  if (!runPlayed) markDead(c, allGeo ? 'geo' : last.kind);
  if (settings.autoSkip && skipChain < 10) {
    skipChain++;
    setTimeout(() => { if (cur === c && statusEl.classList.contains(allGeo ? 'geo' : 'error')) zap(1, { auto: true }); }, 1500);
  }
}

function markDead(ch, kind) {
  dead[ch.uid] = { t: Date.now(), k: kind };
  store.set('dead', dead);
  bumpList();
  const el = findRow('c:' + ch.uid);
  if (el) { el.classList.add('dead'); el.title = '打开失败'; }
}

/** All listeners of the <video> element. Called again whenever the element is recreated. */
function bindVideo(v) {
const on = (ev, fn) => v.addEventListener(ev, e => { if (v === video) fn(e); });   // ignore events of a replaced element
on('dblclick', e => { e.preventDefault(); toggleFs(); });
on('playing', () => {
  if (!curStream) return;
  clearTimeout(timer);
  playing = true; runPlayed = true; skipChain = 0; retries = 0;
  clearTimeout(stallTimer);
  setStatus('', '');                    // no “playing” message: the picture says it
  updateDetails();
  if (dead[cur.uid]) {
    delete dead[cur.uid]; store.set('dead', dead);
    bumpList();
    const el = findRow('c:' + cur.uid);
    if (el) { el.classList.remove('dead'); el.removeAttribute('title'); }
  }
  if (recordPending) { recordPending = false; addHistory(cur, curStream.url); pushRecent(cur); }
  markActive();
});
on('pause', () => {
  clearTimeout(stallTimer);                     // paused by the viewer is not stalled
  if (playing) pausedAt = Date.now();
});
on('play', () => {
  const long = pausedAt && Date.now() - pausedAt > STALE_AFTER;
  pausedAt = 0;
  if (long) retune();
});
on('waiting', () => {
  if (!playing) return;
  setStatus('loading', '缓冲中…');
  const r = run, a = attempt;
  clearTimeout(stallTimer);
  stallTimer = setTimeout(() => onStall(r, a), STALL_TIMEOUT);
});
on('loadedmetadata', () => { updateDetails(); buildNativeSubs(v); });
if (v.textTracks) {
  v.textTracks.addEventListener('addtrack', () => { if (v === video) buildNativeSubs(v); });
  v.textTracks.addEventListener('change', () => {
    if (v !== video) return;
    if (hls) buildSubs(hls);       // hls.js path; its switch event refreshes again with the settled track
    else buildNativeSubs(v);       // native HLS path
  });
}
on('resize', updateDetails);
on('error', () => {
  if (hls || !video.getAttribute('src') || !video.error) return;
  failStream(run, attempt, 'error', video.error.message || '播放出错');
});
on('volumechange', () => {
  if (ignoreVol) { ignoreVol = false; return; }
  store.set('vol', video.volume);
  store.set('muted', video.muted);
  if (!video.muted) setNote('');
});
}
bindVideo(video);

/* ---------- Details line, statistics ---------- */
function updateDetails() {
  if (!curStream || !cur) { detailsEl.textContent = ''; return; }
  const w = video.videoWidth, hgt = video.videoHeight;
  const res = w && hgt ? w + '×' + hgt : (curStream.quality ? curStream.quality + 'p' : '');
  const bw = bitrate ? (bitrate >= 1e6 ? (bitrate / 1e6).toFixed(1) + ' Mbps' : Math.round(bitrate / 1000) + ' kbps') : '';
  detailsEl.textContent = [curStream.source, res, bw].filter(Boolean).join(' · ');
  detailsEl.title = '分辨率取自解码画面；码率为线路标称值。';
}

/* ---------- Lightweight Now / Next EPG ----------
   The XMLTV file is parsed ONCE (in a Web Worker, falling back to the main thread) into a
   Map<channelId, [{start, stop, title}]>. Only that small index is kept in memory: the raw XML
   text (up to 32 MB) is discarded right after parsing, and zapping is just a Map lookup. */
/* BEGIN epgParseCore: must stay self-contained (it is also serialized into the worker) */
function epgParseCore(xml, now) {
  const idx = new Map();
  const keepFrom = now - 3600e3, keepTo = now + 48 * 3600e3;
  const reStart = /(?:^|\s)start\s*=\s*(?:"([^"]*)"|'([^']*)')/i;
  const reStop = /(?:^|\s)stop\s*=\s*(?:"([^"]*)"|'([^']*)')/i;
  const reCh = /(?:^|\s)channel\s*=\s*(?:"([^"]*)"|'([^']*)')/i;
  const reTitle = /<title\b[^>]*>([\s\S]*?)<\/title\s*>/i;
  const reTime = /^(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})(?:\s*([+-])(\d{2})(\d{2}))?/;
  const unesc = s => s.replace(/<!\[CDATA\[([\s\S]*?)\]\]>/g, '$1')
    .replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&apos;/g, "'")
    .replace(/&#x([0-9a-f]+);/gi, (_, n) => String.fromCodePoint(parseInt(n, 16)))
    .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(+n))
    .replace(/&amp;/g, '&');
  const val = m => (m ? (m[1] !== undefined ? m[1] : m[2]) : '');
  const time = v => {
    const m = String(v || '').match(reTime);
    if (!m) return NaN;
    const y = +m[1], mo = +m[2] - 1, d = +m[3], hh = +m[4], mi = +m[5], s = +m[6];
    if (m[7]) return Date.UTC(y, mo, d, hh, mi, s) - (m[7] === '+' ? 1 : -1) * (+m[8] * 60 + +m[9]) * 60000;
    return new Date(y, mo, d, hh, mi, s).getTime();
  };
  const re = /<programme\b([^>]*)>([\s\S]*?)<\/programme\s*>/gi;
  let m;
  while ((m = re.exec(xml))) {
    const attrs = m[1];
    const stop = time(val(attrs.match(reStop)));
    if (!(stop > keepFrom)) continue;                          // already finished: drop
    const start = time(val(attrs.match(reStart)));
    if (!Number.isFinite(start) || start > keepTo) continue;   // too far in the future: drop
    let id = val(attrs.match(reCh));
    if (!id) continue;
    const t = m[2].match(reTitle);
    if (!t) continue;
    const title = unesc(t[1]).trim();
    if (!title) continue;
    if (id.indexOf('&') >= 0) id = unesc(id);
    let a = idx.get(id);
    if (!a) idx.set(id, a = []);
    a.push({ start, stop, title });
  }
  for (const a of idx.values()) a.sort((x, y) => x.start - y.start);
  return idx;
}
/* END epgParseCore */

function parseEpg(text) {
  return new Promise((resolve, reject) => {
    const local = () => { try { resolve(epgParseCore(text, Date.now())); } catch (e) { reject(e); } };
    let worker, blobUrl;
    try {
      const src = 'const parse=' + epgParseCore.toString() +
        ';onmessage=e=>{try{postMessage({idx:parse(e.data,Date.now())})}catch(x){postMessage({err:String(x&&x.message||x)})}};';
      blobUrl = URL.createObjectURL(new Blob([src], { type: 'text/javascript' }));
      worker = new Worker(blobUrl);
    } catch (_) { if (blobUrl) URL.revokeObjectURL(blobUrl); return local(); }
    const done = () => { worker.terminate(); URL.revokeObjectURL(blobUrl); };
    worker.onmessage = e => { done(); if (e.data.err) reject(new Error(e.data.err)); else resolve(e.data.idx); };
    worker.onerror = () => { done(); local(); };       // worker blocked or crashed: parse here instead
    worker.postMessage(text);
  });
}

let epgIndexCache = null;       // { key, idx, loadedAt }
let epgPending = null;          // { key, promise, controller }
let epgRequestToken = 0, epgRefreshTimer = null;
const EPG_MAX_BYTES = 32 * 1024 * 1024;
let epgInfoMessage = '';
function epgMessage(text, isGuide = false) {
  epgInfoMessage = isGuide ? '' : (text || '');
  const lines = isGuide && text ? String(text).split('\n').filter(Boolean) : [];
  epgLineEl.replaceChildren(...lines.map(line => h('span', { class: 'epg-item', text: line })));
  epgLineEl.hidden = !settings.epgEnabled || !!statusEl.textContent || !isGuide || !text;
  if (!statsEl.hidden) updateStats();
}
async function readEpgStream(stream) {
    if (!stream) throw new Error('Streaming response is unavailable');
    const reader = stream.getReader(), decoder = new TextDecoder();
    const parts = []; let bytes = 0;
    while (true) {
      const part = await reader.read();
      if (part.done) break;
      bytes += part.value.byteLength;
      if (bytes > EPG_MAX_BYTES) { await reader.cancel(); throw new Error('EPG file is larger than 32 MB'); }
      parts.push(decoder.decode(part.value, { stream: true }));
    }
    parts.push(decoder.decode());
    const text = parts.join('');
    if (!/<tv\b/i.test(text)) throw new Error('The URL did not return an XMLTV guide');
    return text;
}
async function fetchEpgText(url, controller) {
  const timeout = setTimeout(() => controller.abort(), 20000);
  try {
    const response = await fetch(url, { signal: controller.signal, cache: 'no-cache' });
    if (!response.ok) throw new Error('HTTP ' + response.status);
    let stream = response.body;
    const path = new URL(url, location.href).pathname;
    const httpCompressed = /gzip/i.test(response.headers.get('content-encoding') || '');
    if (/\.gz$/i.test(path) && !httpCompressed) {
      if (typeof DecompressionStream !== 'function') throw new Error('This browser cannot open a .gz EPG file');
      stream = stream.pipeThrough(new DecompressionStream('gzip'));
    }
    return await readEpgStream(stream);
  } finally { clearTimeout(timeout); }
}
/** The parsed guide, reloaded every half hour; concurrent callers share one download. */
async function getEpgIndex(url) {
  if (epgIndexCache && epgIndexCache.key === url && Date.now() - epgIndexCache.loadedAt < 30 * 60 * 1000) return epgIndexCache.idx;
  if (epgPending && epgPending.key === url) return epgPending.promise;
  if (epgPending) epgPending.controller.abort();
  const controller = new AbortController();
  const pend = { key: url, controller, promise: null };
  pend.promise = (async () => {
    try {
      const idx = await parseEpg(await fetchEpgText(url, controller));
      epgIndexCache = { key: url, idx, loadedAt: Date.now() };
      return idx;
    } finally { if (epgPending === pend) epgPending = null; }
  })();
  epgPending = pend;
  return pend.promise;
}
async function updateEpg() {
  const token = ++epgRequestToken;
  clearTimeout(epgRefreshTimer); epgRefreshTimer = null;
  if (!settings.epgEnabled || !cur || !curStream || !guideUrl) { epgMessage(''); return; }
  const channelId = String(curStream.id || cur.id || '').trim();
  if (!channelId) { epgMessage(''); return; }
  try {
    const index = await getEpgIndex(guideUrl);
    if (token !== epgRequestToken) return;
    const programmes = index.get(channelId) || [];
    const now = Date.now();
    const current = programmes.find(p => p.start <= now && now < p.stop);
    const next = programmes.find(p => p.start >= (current ? current.stop : now));
    const clock = n => Number.isFinite(n) ? new Intl.DateTimeFormat(undefined, { hour: '2-digit', minute: '2-digit' }).format(new Date(n)) : '';
    const lines = [];
    if (current) lines.push('正在播出 ' + clock(current.start) + ' · ' + current.title);
    if (next) lines.push('即将播出 ' + clock(next.start) + ' · ' + next.title);
    if (lines.length) epgMessage(lines.join('\n'), true);
    else epgMessage('暂无节目信息');
    const boundary = current ? current.stop : next && next.start;
    if (boundary && boundary > now) epgRefreshTimer = setTimeout(updateEpg, Math.min(boundary - now + 1000, 6 * 60 * 60 * 1000));
  } catch (err) {
    if (token === epgRequestToken) epgMessage('节目单暂时不可用');
  }
}

let statsTimer = null;
function toggleStats() {
  statsEl.hidden = !statsEl.hidden;
  clearInterval(statsTimer);
  if (!statsEl.hidden) { updateStats(); statsTimer = setInterval(updateStats, 1000); }
}
function updateStats() {
  if (document.hidden) return;         // nobody is looking: skip the work
  const L = [['Channel', cur ? cur.name : '—'], ['Resolution', video.videoWidth ? video.videoWidth + '×' + video.videoHeight : '—']];
  if (settings.epgEnabled && epgInfoMessage) L.push(['EPG', epgInfoMessage]);
  if (curStream) L.push(['Source', curStream.source + (cur.streams.length > 1 ? ' (stream ' + (cur.streams.indexOf(curStream) + 1) + ' of ' + cur.streams.length + ')' : '')]);
  if (hls) {
    const lv = hls.levels && hls.levels[hls.currentLevel];
    if (lv) {
      L.push(['Level', (lv.height ? lv.height + 'p ' : '') + Math.round((lv.bitrate || 0) / 1000) + ' kbps' + (hls.autoLevelEnabled ? ' (auto)' : '')]);
      const codecs = [lv.videoCodec, lv.audioCodec].filter(Boolean).join(' / ');
      if (codecs) L.push(['Codecs', codecs]);
    }
    if (hls.bandwidthEstimate) L.push(['Bandwidth estimate', (hls.bandwidthEstimate / 1e6).toFixed(2) + ' Mbps']);
    if (isFinite(hls.latency) && hls.latency > 0) L.push(['Live latency', hls.latency.toFixed(1) + ' s']);
  } else if (curStream) L.push(['Engine', 'native HLS']);
  let ahead = 0;
  const b = video.buffered;
  for (let i = 0; i < b.length; i++) if (video.currentTime >= b.start(i) && video.currentTime <= b.end(i)) ahead = b.end(i) - video.currentTime;
  L.push(['Buffer', ahead.toFixed(1) + ' s']);
  const q = video.getVideoPlaybackQuality && video.getVideoPlaybackQuality();
  if (q) L.push(['Dropped frames', q.droppedVideoFrames + ' / ' + q.totalVideoFrames]);
  statsEl.replaceChildren(...L.map(([k, v]) => h('div', { class: 'stats-row' },
    h('span', { class: 'stats-key', text: k }),
    h('span', { class: 'stats-value', text: String(v) })
  )));
}

/* ---------- Stream / quality / audio / subtitle selectors ---------- */
function fillSelect(sel, options, selected, min) {
  sel.textContent = '';
  for (const [v, t] of options) sel.append(h('option', { value: v, text: t }));
  sel.value = String(selected);
  sel.hidden = options.length < (min || 2);
}
function resetTracks() {
  // Hide AND empty the selectors so nothing from the previous channel survives
  [selQ, selA, selS, selStream].forEach(s => { s.textContent = ''; s.hidden = true; });
}
function populateStreamSelect() {
  const s = cur.streams;
  if (s.length < 2) { selStream.hidden = true; return; }
  const o = [['auto', 'Stream: Auto']].concat(s.map((x, i) =>
    [x.url, 'Stream ' + (i + 1) + ' · ' + x.source + (x.quality ? ' · ' + x.quality + 'p' : '')]));
  fillSelect(selStream, o, opts.force || 'auto', 2);
}
function buildQuality(hh) {
  const lv = hh.levels.map((l, i) => ({ i, l })).sort((a, b) => (b.l.height || 0) - (a.l.height || 0) || (b.l.bitrate || 0) - (a.l.bitrate || 0));
  const o = [['-1', 'Quality: Auto']].concat(lv.map(({ i, l }) =>
    [String(i), ((l.height ? l.height + 'p' : '') + (l.bitrate ? ' · ' + Math.round(l.bitrate / 1000) + ' kbps' : '')) || 'Level ' + i]));
  fillSelect(selQ, o, -1, 3);
}
function buildAudio(hh) {
  const tracks = hh.audioTracks || [];
  if (tracks.length < 2) {
    selA.textContent = '';
    selA.hidden = true;
    return;
  }
  const options = [['-1', 'Audio: Auto']].concat(
    tracks.map((t, i) => [String(i), t.name || t.lang || ('Track ' + (i + 1))])
  );
  fillSelect(selA, options, hh.audioTrack == null ? -1 : hh.audioTrack, 2);
}
function buildSubs(hh) {
  fillSelect(selS, [['-1', 'Subtitles: off']].concat(hh.subtitleTracks.map((t, i) => [String(i), 'Sub: ' + (t.name || t.lang || (i + 1))])), hh.subtitleTrack, 2);
}

// Native HLS (such as Firefox) exposes subtitle choices through textTracks.
// Mirror changes from the native CC menu in the app selector.
function buildNativeSubs(v = video) {
  if (v !== video || hls) return;
  const tracks = v.textTracks;
  if (!tracks) return;
  const eligible = [];
  for (let i = 0; i < tracks.length; i++) {
    const t = tracks[i];
    if (t.kind === 'subtitles' || t.kind === 'captions') eligible.push({ track: t, index: i });
  }
  if (!eligible.length) {
    selS.textContent = '';
    selS.hidden = true;
    return;
  }
  const selected = eligible.find(x => x.track.mode === 'showing');
  const options = [['-1', 'Subtitles: off']].concat(eligible.map(({ track, index }, n) => [String(index), 'Sub: ' + (track.label || track.language || ('Track ' + (n + 1)))]));
  fillSelect(selS, options, selected ? selected.index : -1, 2);
}
selStream.addEventListener('change', () => { if (cur) play(cur, { record: false, force: selStream.value === 'auto' ? null : selStream.value }); });
selQ.addEventListener('change', () => { if (hls) hls.currentLevel = parseInt(selQ.value, 10); });
selA.addEventListener('change', () => { if (hls) hls.audioTrack = parseInt(selA.value, 10); });
selS.addEventListener('change', () => {
  if (hls) {
    hls.subtitleTrack = parseInt(selS.value, 10);
    return;
  }
  const tracks = video.textTracks;
  if (!tracks) return;
  const selected = parseInt(selS.value, 10);
  for (let i = 0; i < tracks.length; i++) {
    const t = tracks[i];
    if (t.kind === 'subtitles' || t.kind === 'captions') {
      try { t.mode = i === selected ? 'showing' : 'disabled'; } catch (_) {}
    }
  }
  buildNativeSubs();
});

/* ---------- Zapping ---------- */
function zap(dir, o) {
  const l = shown.length ? shown : getBase();
  if (!l.length) return;
  const idx = cur ? l.findIndex(c => c.uid === cur.uid) : -1;
  let i = idx < 0 ? (dir > 0 ? -1 : 0) : idx;
  for (let step = 0; step < l.length; step++) {
    i = (i + dir + l.length) % l.length;
    if (!dead[l[i].uid]) break;
  }
  play(l[i], o);
  revealChannel(l[i]);
}

/* ---------- Fullscreen ---------- */
function applyFsMode() {
  video.removeAttribute('controlslist');
}
function toggleFs() {
  if (document.fullscreenElement) { document.exitFullscreen(); return; }
  if (video.requestFullscreen) video.requestFullscreen().catch(() => {});
}
document.addEventListener('fullscreenchange', () => { updateOverlay(); if (inAppFs() && cur) flashName(); });

/** Browser fullscreen (F11): the window fills the whole screen. While it does, <html> gets the
 *  "page-fs" class and the CSS centers the player vertically (see `html.page-fs .player`). */
function syncPageFullscreen() {
  const f11 = matchMedia('(display-mode: fullscreen)').matches ||
    (innerWidth >= screen.width - 1 && innerHeight >= screen.height - 1);
  document.documentElement.classList.toggle('page-fs', f11);
}
addEventListener('resize', syncPageFullscreen);
document.addEventListener('fullscreenchange', syncPageFullscreen);
syncPageFullscreen();

/* ---------- Toolbar buttons ---------- */
$('btn-prev').onclick = () => zap(-1);
$('btn-next').onclick = () => zap(1);
btnBack.onclick = () => goHistory(-1);
btnFwd.onclick = () => goHistory(1);
btnFav.onclick = () => { if (cur) toggleFav(cur); };
$('btn-stats').onclick = toggleStats;
btnRecord.onclick = () => { if (mediaRecorder && mediaRecorder.state === 'recording') stopRecording(); else if (!recordFinalizing) startRecording(); };
updateRecordControls();

/* =====================================================================
   Tabs and search
   ===================================================================== */
function syncTabs() { document.querySelectorAll('.tab').forEach(t => t.classList.toggle('active', t.dataset.view === view)); }
$('tabs').addEventListener('click', e => {
  const t = e.target.closest('.tab');
  if (!t) return;
  view = t.dataset.view; openGroup = null;
  store.set('view', view);
  syncTabs();
  render({ focusId: null });
  list.scrollTop = 0;
});
let searchTimer = null;
searchEl.addEventListener('input', () => {
  clearTimeout(searchTimer);
  searchTimer = setTimeout(() => { query = searchEl.value; openGroup = null; render({ focusId: null }); }, 200);
});

/* =====================================================================
   Keyboard
   ===================================================================== */
function activateRow(el) {
  if (el.classList.contains('group')) toggleGroup(el.dataset.group);
  else if (el._ch) play(el._ch);
}

document.addEventListener('keydown', e => {
  if (e.ctrlKey || e.metaKey || e.altKey || dlg.open) return;
  const t = e.target, tag = (t && t.tagName) || '';
  if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') {
    if (t === searchEl) {
      if (e.key === 'ArrowDown') { e.preventDefault(); focusRow(asRow(list.firstElementChild)); }
      else if (e.key === 'Escape') { searchEl.value = ''; query = ''; render({ focusId: null }); searchEl.blur(); }
    }
    return;
  }
  const k = e.key;

  if (inAppFs() && (k === 'ArrowUp' || k === 'ArrowDown')) { e.preventDefault(); zap(k === 'ArrowUp' ? -1 : 1); return; }

  if (tag !== 'VIDEO') {                       // on the video, arrows keep their native seek/volume meaning
    const c = cursorEl();
    switch (k) {
      case 'ArrowDown': e.preventDefault(); moveCursor(1); return;
      case 'ArrowUp': e.preventDefault(); moveCursor(-1); return;
      case 'Home': if (c) { e.preventDefault(); jumpCursor(false); return; } break;
      case 'End': if (c) { e.preventDefault(); jumpCursor(true); return; } break;
      case 'Enter': if (c) { e.preventDefault(); activateRow(c); return; } break;
      case 'ArrowRight':
        if (c && c.classList.contains('group')) {
          e.preventDefault();
          if (openGroup !== c.dataset.group) toggleGroup(c.dataset.group, true); else moveCursor(1);
          return;
        }
        break;
      case 'ArrowLeft':
        if (c && c.classList.contains('group')) {
          e.preventDefault();
          if (openGroup === c.dataset.group) toggleGroup(c.dataset.group, false);
          return;
        }
        if (c && c.dataset.group) { e.preventDefault(); focusRow(findRow('g:' + c.dataset.group)); return; }
        break;
    }
  }

  switch (k.length === 1 ? k.toLowerCase() : k) {
    case 'n': zap(1); break;
    case 'p': zap(-1); break;
    case ',': goHistory(-1); break;
    case '.': goHistory(1); break;
    case 'm': video.muted = !video.muted; break;
    case 'i': toggleStats(); break;
    case 'f': toggleFs(); break;
    case 's': {
      const c = cursorEl();
      const ch = c && c._ch ? c._ch : cur;
      if (ch) toggleFav(ch);
      break;
    }
    case '/': e.preventDefault(); searchEl.focus(); searchEl.select(); break;
  }
});

/* =====================================================================
   Settings dialog
   ===================================================================== */
const FONTS = { s: '12px', m: '14px', l: '18px' };
const applyFont = () => document.body.style.setProperty('--fs', FONTS[settings.fontSize] || FONTS.m);
const saveSettings = () => store.set('settings', settings);
const THEMES = ['midnight', 'aurora', 'stendhal', 'phosphor', 'nordic', 'cinema-gold', 'paper'];
const applyTheme = () => {
  settings.theme = THEMES.includes(settings.theme) ? settings.theme : 'midnight';
  document.body.dataset.theme = settings.theme;
};
const plMsg = t => { $('pl-msg').textContent = t; };
$('pl-refresh').onclick = () => { plMsg('正在刷新…'); loadAll().then(() => plMsg(plStatus.mediaflow.err || '频道列表已更新。')); };

const bindCheck = (id, key) => {
  const el = $(id);
  el.checked = !!settings[key];
  el.onchange = () => { settings[key] = el.checked; saveSettings(); bumpList(); render({ focusId: null }); };
};
const themeInput = $('opt-theme');
themeInput.value = THEMES.includes(settings.theme) ? settings.theme : 'midnight';
themeInput.onchange = () => { settings.theme = themeInput.value; applyTheme(); syncVisibleLogoModes(); saveSettings(); };
bindCheck('opt-smooth', 'smooth');
bindCheck('opt-hideDead', 'hideDead');
bindCheck('opt-autoSkip', 'autoSkip');
bindCheck('opt-autoResume', 'autoResume');
const dvrInput = $('opt-dvr');
dvrInput.checked = !!settings.dvrEnabled;
dvrInput.onchange = () => {
  settings.dvrEnabled = dvrInput.checked;
  saveSettings();
  if (!settings.dvrEnabled && mediaRecorder && mediaRecorder.state === 'recording') stopRecording('DVR disabled.');
  updateRecordControls();
};
const epgInput = $('opt-epg');
epgInput.checked = !!settings.epgEnabled;
epgInput.onchange = () => {
  settings.epgEnabled = epgInput.checked;
  saveSettings();
  if (!settings.epgEnabled) epgIndexCache = null;     // free the guide index when EPG is switched off
  updateEpg();
};
$('opt-merge').value = settings.merge;
$('opt-merge').onchange = e => { settings.merge = e.target.value; saveSettings(); rebuild(); };
$('opt-font').value = settings.fontSize;
$('opt-font').onchange = e => { settings.fontSize = e.target.value; saveSettings(); applyFont(); };
const historyMaxInput = $('opt-history-max');
historyMaxInput.value = settings.historyMax;
historyMaxInput.onchange = () => {
  const parsed = Math.floor(Number(historyMaxInput.value));
  settings.historyMax = Math.max(HISTORY_MIN, Math.min(HISTORY_LIMIT, Number.isFinite(parsed) ? parsed : HISTORY_DEFAULT));
  historyMaxInput.value = settings.historyMax;
  if (hist.length > settings.historyMax) {
    const excess = hist.length - settings.historyMax;
    hist.splice(0, excess);
    hIdx = Math.max(-1, hIdx - excess);
  }
  saveSettings();
  updateNav();
};

$('btn-export').onclick = () => {
  if (!favs.length) return plMsg('没有可导出的收藏。');
  const q = s => String(s || '').replace(/"/g, "'");
  const lines = ['#EXTM3U'];
  for (const f of favs) {
    lines.push('#EXTINF:-1 tvg-id="' + q(f.id) + '" tvg-logo="' + q(f.logo) + '" group-title="' + q(f.cats.join(';')) + '",' + f.name, new URL(f.streams[0].url, location.href).href);
  }
  const a = h('a', { href: URL.createObjectURL(new Blob([lines.join('\n') + '\n'], { type: 'audio/x-mpegurl' })), download: 'favorites.m3u' });
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 2000);
};
$('btn-reset-dead').onclick = () => {
  dead = {}; store.set('dead', dead);
  $('dead-count').textContent = '0';
  bumpList();
  render({ focusId: null });
};
$('btn-clear-recent').onclick = () => {
  recent = []; store.set('recent', recent);
  if (view === 'recent') render({ focusId: null });
};
$('btn-settings').onclick = () => {
  $('dead-count').textContent = Object.keys(dead).length;
  dlg.showModal();
};
const sidebarButton = $('btn-sidebar');
function applySidebarVisibility() {
  const hidden = !!settings.channelPanelHidden;
  document.body.classList.toggle('sidebar-hidden', hidden);
  sidebarButton.textContent = hidden ? '显示列表' : '隐藏列表';
  sidebarButton.setAttribute('aria-expanded', String(!hidden));
  sidebarButton.title = hidden ? '显示频道列表' : '隐藏频道列表';
}
sidebarButton.onclick = () => {
  settings.channelPanelHidden = !settings.channelPanelHidden;
  saveSettings();
  applySidebarVisibility();
  requestAnimationFrame(() => window.dispatchEvent(new Event('resize')));
};
$('dlg-close').onclick = () => dlg.close();
dlg.addEventListener('click', e => { if (e.target === dlg) dlg.close(); });

/* =====================================================================
   Start
   ===================================================================== */
Logger.info('SYSTEM', APP + ' started · hls.js ' + (window.Hls ? 'available' : 'NOT available') + ' · favorites: ' + favs.length);
applyTheme();
applyFont();
applyFsMode();
applySidebarVisibility();
video.volume = store.get('vol', 1);
video.muted = store.get('muted', false);
syncTabs();
updateNav();
updateFavBtn();
updateCount();
render();
setInterval(sync, SYNC_EVERY);
document.addEventListener('visibilitychange', () => { if (!document.hidden) sync(); });
addEventListener('online', () => sync().then(() => { if (statusEl.classList.contains('error')) retune(); }));
loadAll().then(() => {
  if (!settings.autoResume) return;
  const last = revive(store.get('last', null));
  if (last) play(byUrl.get(last.uid) || last);
});
})();
