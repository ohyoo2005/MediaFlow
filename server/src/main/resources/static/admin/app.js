'use strict';
// Names come from remote lists: everything is written with textContent, never as HTML.
const $ = id => document.getElementById(id);
const TABS = ['overview', 'grants', 'sources', 'channels', 'records'];
const REASONS = {
  no_grant: '没有授权', grant_expired: '授权已过期', insecure_transport: '公网地址未使用 HTTPS',
  blocked_keyword: '命中屏蔽词', rtsp_only_for_lan: 'RTSP/RTMP 仅限内网', encrypted: '内容已加密',
  unreachable: '无法访问', timeout: '超时', too_slow: '速度太慢', placeholder_loop: '占位循环片段',
  unsupported_format: '不支持的格式', too_little_data: '数据太少'
};
const OUTCOMES = {
  RUNNING: ['进行中', ''], SUCCESS: ['成功', 'good'], DEGRADED: ['部分成功', 'warn'], FAILED: ['失败', 'bad'],
  CANCELLED: ['已取消', 'warn'], INTERRUPTED: ['被中断', 'warn']
};
const CERTIFICATE = {
  OK: ['正常', 'good'], RENEWAL_OVERDUE: ['续期超时', 'warn'], EXPIRED: ['已过期', 'bad'],
  UNREADABLE: ['无法读取', 'bad']
};
let token = sessionStorage.getItem('token') || '';
let config = null;
let dirty = false;
let toastTimer;

async function api(path, method = 'GET', body) {
  const headers = { Authorization: 'Bearer ' + token };
  if (body) headers['Content-Type'] = 'application/json';
  const response = await fetch('/api/v1/' + path, { method, headers, body: body && JSON.stringify(body) });
  const text = await response.text();
  let data = null;
  try { data = text ? JSON.parse(text) : null; } catch { /* error pages are not JSON */ }
  if (!response.ok) {
    // the server's own words only where no translation exists: they name the offending field
    const error = new Error(({
      401: '令牌不正确', 403: '请先在配置文件设置 admin-token', 429: '失败次数过多，请一分钟后再试',
      409: '已有任务在运行或配置已被他人修改', 404: '没有正在运行的任务'
    })[response.status] || (data && data.error) || '请求失败 ' + response.status);
    error.status = response.status;
    throw error;
  }
  return data;
}

/** Errors stay until the next message; confirmations fade. */
function say(text, kind = 'good') {
  clearTimeout(toastTimer);
  const message = $('message');
  message.textContent = text;
  message.className = kind;
  if (text && kind === 'good') toastTimer = setTimeout(() => { message.textContent = ''; }, 6000);
}

function element(tag, text, className) {
  const node = document.createElement(tag);
  node.textContent = text ?? '';
  if (className) node.className = className;
  return node;
}

/**
 * cells: strings, or [text, kind] for a coloured label.
 * On narrow screens each row becomes a card, labelled from data-label.
 */
function table(id, headings, items, cells, empty, action) {
  const target = $(id);
  if (target.contains(document.activeElement)) return; // do not pull the button from under the keyboard
  const head = document.createElement('thead');
  const headRow = head.insertRow();
  headings.concat(action ? [''] : []).forEach(h => headRow.append(element('th', h)));
  const body = document.createElement('tbody');
  items.forEach((item, i) => {
    const tr = body.insertRow();
    cells(item).forEach((cell, column) => {
      const td = tr.insertCell();
      td.dataset.label = headings[column];
      const [text, kind] = Array.isArray(cell) ? cell : [cell, null];
      td.append(element('span', text, kind === null ? '' : 'badge ' + kind));
    });
    if (action) {
      const button = element('button', action.label, action.className);
      button.type = 'button';
      button.setAttribute('aria-label', `${action.label} ${action.name(item)}`);
      button.addEventListener('click', () => { button.blur(); action.run(item, i); });
      const td = tr.insertCell();
      td.className = 'row-action';
      td.append(button);
    }
  });
  if (!items.length) {
    const td = body.insertRow().insertCell();
    td.colSpan = headings.length + (action ? 1 : 0);
    td.className = 'empty';
    td.textContent = empty;
  }
  target.replaceChildren(...(items.length ? [head, body] : [body]));
}

function changed(text) {
  dirty = true;
  say(text || '已修改，保存后生效');
  draw();
}

function remove(list, name) {
  return { label: '删除', className: 'danger', name, run: (item, i) => { config[list].splice(i, 1); changed(); } };
}

function draw() {
  table('grants', ['标识', '主机', '路径', '依据', '有效期', '范围'], config.grants,
    g => [g.id, g.host, g.pathPrefix || '全部', g.basis, g.validUntil || '长期',
      g.lan ? ['内网', 'good'] : ['公网', '']],
    '还没有界面添加的授权', remove('grants', g => g.id));
  table('sources', ['标识', '地址', 'User-Agent'], config.sources,
    s => [s.id, s.location, s.userAgent || '默认'], '还没有界面添加的来源', remove('sources', s => s.id));
  table('channels', ['分组', '频道', '别名'], config.channels,
    c => [c.group, c.name, c.aliases.join('，') || '无'], '还没有界面添加的频道', remove('channels', c => c.name));
  const file = config.file;
  $('file-note').textContent = `配置文件另有 ${file.grants.length} 项授权、${file.sources.length} 个来源、` +
    `${file.channels.length} 个频道（此处不可修改）。` +
    (config.status === 'DAMAGED' ? ' 上次保存的界面配置已损坏，被移到 managed.tsv.damaged。' : '');
  $('savebar').hidden = !dirty;
}

function tile(label, value, note, kind = '') {
  const node = element('div', '', 'tile ' + kind);
  node.append(element('span', label, 'label'), element('strong', value), element('span', note, 'note'));
  return node;
}

function drawStatus(status) {
  const { done, total } = status.progress;
  const report = status.lastReport;
  const tiles = [
    tile('刷新', status.running ? '进行中' : '空闲',
      status.running ? `${done} / ${total}` : report ? '上次 ' + new Date(report.finishedAt).toLocaleString('zh-CN') : '尚未完成过'),
    tile('已发布', `${status.streams} 条`, report ? `候选 ${report.candidates} 条` : '', status.streams ? 'good' : 'warn'),
    tile('画质检测', status.mediaInspection ? '可用' : 'ffprobe 不可用',
      status.mediaInspection ? '分辨率与编码' : '请安装 FFmpeg', status.mediaInspection ? 'good' : 'warn'),
    tile('历史记录', status.historyAvailable ? '正常' : '不可用', '', status.historyAvailable ? 'good' : 'bad')
  ];
  if (status.tls) {
    const [text, kind] = CERTIFICATE[status.tls.state] || [status.tls.state, 'warn'];
    const until = status.tls.expiresAt ? '到期 ' + new Date(status.tls.expiresAt).toLocaleDateString('zh-CN') : '';
    tiles.push(tile('TLS 证书', text, until, kind));
  }
  $('status').replaceChildren(...tiles);
  const progress = $('progress');
  progress.hidden = !status.running;
  progress.max = total || 1;
  progress.value = done;
  $('cancel').hidden = !status.running;
  $('refresh').disabled = status.running;

  const reasons = Object.entries(report ? report.rejected : {}).sort((a, b) => b[1] - a[1])
    .map(([reason, count]) => [REASONS[reason] || reason, count]);
  for (const error of report ? report.sourceErrors : []) reasons.unshift(['来源出错：' + error, '—']);
  table('rejected', ['原因', '数量'], reasons, r => [r[0], String(r[1])], '没有被拦截的地址');
}

async function monitor() {
  const [status, restreams, unmatched, runs, audit] = await Promise.all(
    [api('status'), api('restreams'), api('unmatched'), api('runs?limit=10'), api('audit?limit=20')]);
  drawStatus(status);
  table('restreams', ['频道', '状态', '失败次数', '最近错误'], restreams,
    r => [r.channel, r.running ? ['运行中', 'good'] : ['等待重试', 'warn'], String(r.failures), r.lastError || '无'],
    '当前没有转流');
  table('unmatched', ['名称', '次数'], unmatched.slice(0, 50), u => [u.name, String(u.count)], '没有未匹配的名称', {
    label: '加为频道', name: u => u.name, run: u => {
      if (config.channels.some(c => c.name === u.name)) return;
      config.channels.push({ group: '未分组', name: u.name, aliases: [] });
      changed('已加入频道列表，保存后生效');
    }
  });
  table('runs', ['开始', '触发', '结果', '发布', '说明'], runs,
    r => [new Date(r.startedAt).toLocaleString('zh-CN'), r.trigger, OUTCOMES[r.status] || r.status, String(r.published),
      r.detail], '还没有任务记录');
  table('audit', ['时间', '来自', '操作', '内容'], audit,
    a => [new Date(a.time).toLocaleString('zh-CN'), a.actor, a.action, a.detail], '还没有修改记录');
}

function select(name, focus) {
  for (const tab of TABS) {
    const active = tab === name;
    const button = $('tab-' + tab);
    button.setAttribute('aria-selected', String(active));
    button.tabIndex = active ? 0 : -1;
    $('panel-' + tab).hidden = !active;
    if (active && focus) button.focus();
  }
}

TABS.forEach((tab, i) => {
  $('tab-' + tab).addEventListener('click', () => select(tab));
  $('tab-' + tab).addEventListener('keydown', event => {
    const target = { ArrowRight: i + 1, ArrowLeft: i - 1, Home: 0, End: TABS.length - 1 }[event.key];
    if (target === undefined) return;
    event.preventDefault();
    select(TABS[(target + TABS.length) % TABS.length], true);
  });
});

function signedIn(value) {
  $('app').hidden = !value;
  $('logout').hidden = !value;
  $('login').hidden = value;
}

async function load() {
  config = await api('config');
  dirty = false;
  draw();
  signedIn(true);
  await monitor();
}

function logout(text) {
  sessionStorage.removeItem('token');
  token = '';
  signedIn(false);
  say(text || '', 'bad');
}

function run(task) {
  return Promise.resolve().then(task)
    .catch(e => e.status === 401 || e.status === 403 ? logout(e.message) : say(e.message, 'bad'));
}

$('login').addEventListener('submit', event => {
  event.preventDefault();
  token = $('token').value;
  $('token').value = '';
  run(async () => { say(''); select('overview'); await load(); sessionStorage.setItem('token', token); });
});

function onAdd(form, list, build) {
  $(form).addEventListener('submit', event => {
    event.preventDefault();
    const fields = Object.fromEntries(new FormData(event.target));
    config[list].push(build(fields));
    event.target.reset();
    changed();
  });
}
onAdd('add-grant', 'grants', f => ({ id: f.id, host: f.host, pathPrefix: f.pathPrefix || null, basis: f.basis,
  validUntil: f.validUntil || null, lan: f.lan === 'on' }));
onAdd('add-source', 'sources', f => ({ id: f.id, location: f.location, userAgent: f.userAgent || '' }));
onAdd('add-channel', 'channels', f => ({ group: f.group, name: f.name,
  aliases: (f.aliases || '').split(/[,，]/).map(a => a.trim()).filter(Boolean) }));

$('save').addEventListener('click', () => run(async () => {
  const { revision, grants, sources, channels } = config;
  config = await api('config', 'PUT', { revision, grants, sources, channels });
  dirty = false;
  draw();
  say('已保存并生效；新来源和频道在下次刷新后出现');
  await monitor();
}));
$('reload').addEventListener('click', () => run(async () => { await load(); say('已重新载入'); }));
$('refresh').addEventListener('click', () => run(async () => { await api('refresh', 'POST'); say('已开始刷新'); await monitor(); }));
$('cancel').addEventListener('click', () => run(async () => { await api('refresh', 'DELETE'); say('已请求取消'); }));
$('logout').addEventListener('click', () => logout());
window.addEventListener('beforeunload', event => { if (dirty) event.preventDefault(); });
setInterval(() => { if (token && !$('app').hidden) run(monitor); }, 5000);

$('secure').textContent = location.protocol === 'https:' ? 'HTTPS' : '未加密连接';
$('secure').className = 'badge ' + (location.protocol === 'https:' ? 'good' : 'warn');
select('overview');
if (token) run(load);
