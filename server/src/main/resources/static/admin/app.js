'use strict';
// Names come from remote lists: everything is written with textContent, never as HTML.
const $ = id => document.getElementById(id);
const TABS = ['overview', 'grants', 'sources', 'channels', 'devices', 'records', 'settings'];
const FIELDS = {
  refreshHours: '刷新周期须为 1 到 168 小时', fetchProxy: '代理地址格式应为 http://主机:端口',
  domain: '域名须是公网域名', email: '邮箱格式不正确', challenge: '验证方式无效', dnsProvider: '请选择 DNS 服务商',
  dnsKeyId: '请填写 AccessKey ID', dnsSecret: '请填写密钥', acceptTerms: '请先同意服务条款'
};
const ERRORS = [
  [/password needs (\d+) to (\d+)/, '密码须为 $1 到 $2 个字符'], [/without spaces/, '密码只能用字母、数字和符号，不含空格'],
  [/too simple/, '密码太简单，请换一个'], [/current password/, '当前密码不正确'], [/old password is still/, '保存失败，原密码仍然有效'],
  [/no channels were found/, '列表里没有找到频道'], [/larger than 5 MB/, '列表超过 5 MB'], [/could not be read: (.*)/, '读取列表失败：$1'],
  [/^(grants|sources|channels) \(at most (\d+)\)/, '最多 $2 条'], [/check is already running/, '已有一个检测在进行，请稍候'],
  [/none of the chosen/, '所选频道不在列表里，请重新读取列表'],
  [/device name has/, '设备名称须为 1 到 40 个字符'], [/at most \d+ devices/, '设备已达上限，请先吊销不用的设备'],
  [/add a device before/, '请先添加一个可播放的设备，否则其他设备都会被挡在外面'], [/nothing changed/, '保存失败，原状态未改变']
];
function translate(message) {
  const plain = message.replace(/^invalid /, '');
  if (FIELDS[plain.split(':')[0]]) return FIELDS[plain.split(':')[0]];
  const limit = plain.match(/^(grants|sources|channels) \(at most (\d+)\)/);
  if (limit) return `${{ grants: '授权', sources: '来源', channels: '频道' }[limit[1]]}最多 ${limit[2]} 条`;
  const found = ERRORS.find(([pattern]) => pattern.test(message));
  return found ? message.match(found[0])[0].replace(found[0], found[1]) : message;
}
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
      401: '密码不正确', 403: '请先在配置文件设置 admin-token', 428: '请先设置管理密码', 429: '失败次数过多，请一分钟后再试'
    })[response.status] || (data && data.error && translate(data.error))
      || { 409: '已有任务在运行或配置已被他人修改', 404: '没有正在运行的任务' }[response.status]
      || '请求失败 ' + response.status);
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

const PAGE = 100;
const views = {};

/** A search box and page buttons around a table that has grown too long to scroll. */
function pager(id, total, redraw) {
  if (!views[id]) {
    const view = { page: 0, query: '' };
    view.search = document.createElement('input');
    view.search.type = 'search';
    view.search.placeholder = '搜索';
    view.search.setAttribute('aria-label', '搜索');
    view.bar = element('p', '', 'toolbar');
    view.previous = element('button', '上一页');
    view.next = element('button', '下一页');
    view.previous.type = view.next.type = 'button';
    view.count = element('span', '', 'hint');
    view.bar.append(view.previous, view.count, view.next);
    view.search.addEventListener('input', () => { view.query = view.search.value.toLowerCase(); view.page = 0; view.redraw(); });
    view.previous.addEventListener('click', () => { view.page--; view.previous.blur(); view.redraw(); });
    view.next.addEventListener('click', () => { view.page++; view.next.blur(); view.redraw(); });
    $(id).before(view.search);
    $(id).after(view.bar);
    views[id] = view;
  }
  const view = views[id];
  view.redraw = redraw;
  view.search.hidden = total <= PAGE;
  if (total <= PAGE) { view.query = ''; view.page = 0; }
  return view;
}

/**
 * cells: strings, or [text, kind] for a coloured label; actions: one or several row buttons.
 * On narrow screens each row becomes a card, labelled from data-label.
 */
function table(id, headings, items, cells, empty, action) {
  const target = $(id);
  if (target.contains(document.activeElement)) return; // do not pull the button from under the keyboard
  const view = pager(id, items.length, () => table(id, headings, items, cells, empty, action));
  const actions = [].concat(action || []);
  const matching = view.query ? items.filter(item => JSON.stringify(item).toLowerCase().includes(view.query)) : items;
  const pages = Math.max(1, Math.ceil(matching.length / PAGE));
  view.page = Math.min(Math.max(0, view.page), pages - 1);
  view.bar.hidden = pages < 2;
  view.previous.disabled = view.page === 0;
  view.next.disabled = view.page === pages - 1;
  view.count.textContent = `第 ${view.page + 1} / ${pages} 页，共 ${matching.length} 条`;
  const head = document.createElement('thead');
  const headRow = head.insertRow();
  headings.concat(actions.length ? [''] : []).forEach(h => headRow.append(element('th', h)));
  const body = document.createElement('tbody');
  matching.slice(view.page * PAGE, (view.page + 1) * PAGE).forEach(item => {
    const tr = body.insertRow();
    cells(item).forEach((cell, column) => {
      const td = tr.insertCell();
      td.dataset.label = headings[column];
      const [text, kind] = Array.isArray(cell) ? cell : [cell, null];
      td.append(element('span', text, kind === null ? '' : 'badge ' + kind));
    });
    if (actions.length) {
      const td = tr.insertCell();
      td.className = 'row-action';
      for (const one of actions) {
        const button = element('button', one.label, one.className);
        button.type = 'button';
        button.setAttribute('aria-label', `${one.label} ${one.name(item)}`);
        button.addEventListener('click', () => { button.blur(); one.run(item, items.indexOf(item)); });
        td.append(button);
      }
    }
  });
  if (!matching.length) {
    const td = body.insertRow().insertCell();
    td.colSpan = headings.length + (actions.length ? 1 : 0);
    td.className = 'empty';
    td.textContent = empty;
  }
  target.replaceChildren(...(matching.length ? [head, body] : [body]));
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
    g => [g.id, g.host, g.pathPrefix || '全部', g.basis, validity(g.validUntil),
      g.lan ? ['内网', 'good'] : ['公网', '']],
    '还没有界面添加的授权', remove('grants', g => g.id));
  table('sources', ['标识', '地址', 'User-Agent'], config.sources,
    s => [s.id, s.location, s.userAgent || '默认'], '还没有界面添加的来源', remove('sources', s => s.id));
  table('channels', ['分组', '频道', '别名'], config.channels,
    c => [c.group, c.name, c.aliases.join('，') || '无'], '还没有界面添加的频道', remove('channels', c => c.name));
  const file = config.file;
  $('file-note').textContent = `配置文件另有 ${file.grants.length} 项授权、${file.sources.length} 个来源、` +
    `${file.channels.length} 个频道（此处不可修改）。` +
    ({ DAMAGED: ' 上次保存的界面配置已损坏且没有可用备份，已移到 managed.tsv.damaged。',
      RESTORED: ' 上次保存的界面配置已损坏，已自动恢复最近一次备份，请核对。' }[config.status] || '');
  $('savebar').hidden = !dirty;
}

/** Days left of a grant; its channels disappear after the last one. */
function daysLeft(date) {
  return Math.floor((new Date(date + 'T23:59:59') - Date.now()) / 86400000);
}

function validity(date) {
  if (!date) return '长期';
  const days = daysLeft(date);
  return days < 0 ? [date + ' 已过期', 'bad'] : days <= 14 ? [date + ' 即将到期', 'warn'] : date;
}

function tile(label, value, note, kind = '') {
  const node = element('div', '', 'stat ' + kind);
  node.append(element('span', label, 'label'), element('strong', value), element('span', note, 'note'));
  return node;
}

function drawStatus(status, missing, sources) {
  const { done, total } = status.progress;
  const report = status.lastReport;
  const failing = sources.filter(s => s.failures >= 3).length;
  const tiles = [
    tile('已发布', `${status.streams} 条`, report ? `候选 ${report.candidates} 条` : '尚未刷新', status.streams ? 'good' : 'warn'),
    tile('缺源频道', String(missing.length), missing.length ? '见下方清单' : '全部有源', missing.length ? 'warn' : 'good'),
    tile('来源异常', String(failing), '连续失败 3 次以上', failing ? 'bad' : 'good'),
    tile('刷新', status.running ? '进行中' : '空闲',
      status.running ? `${done} / ${total}` : report ? '上次 ' + new Date(report.finishedAt).toLocaleString('zh-CN') : ''),
    tile('画质检测', status.mediaInspection ? '可用' : '不可用',
      status.mediaInspection ? '分辨率与编码' : '请安装 FFmpeg', status.mediaInspection ? 'good' : 'warn')
  ];
  const ending = (config ? config.grants : []).filter(g => g.validUntil && daysLeft(g.validUntil) <= 14).length;
  if (ending) tiles.push(tile('授权到期', String(ending), '14 天内到期或已过期', 'warn'));
  if (!status.historyAvailable) tiles.push(tile('历史记录', '不可用', '检查磁盘与权限', 'bad'));
  if (status.tls) {
    const [text, kind] = CERTIFICATE[status.tls.state] || [status.tls.state, 'warn'];
    tiles.push(tile('TLS 证书', text, expiry(status.tls), kind));
  }
  $('status').replaceChildren(...tiles);
  const progress = $('progress');
  progress.hidden = !status.running;
  progress.max = total || 1;
  progress.value = done;
  $('cancel').hidden = !status.running;
  $('refresh').disabled = status.running;

  $('missing').replaceChildren(...(missing.length
    ? missing.slice(0, PAGE).map(c => element('li', `${c.group} · ${c.name}`)) : [element('li', '没有缺源的频道', 'none')]));
  if (missing.length > PAGE) $('missing').append(element('li', `等 ${missing.length} 个`, 'none'));
  const reasons = Object.entries(report ? report.rejected : {}).sort((a, b) => b[1] - a[1])
    .map(([reason, count]) => [REASONS[reason] || reason, count]);
  for (const error of report ? report.sourceErrors : []) reasons.unshift(['来源出错：' + error, '—']);
  table('rejected', ['原因', '数量'], reasons, r => [r[0], String(r[1])], '没有被拦截的地址');
}

function expiry(certificate) {
  return certificate.expiresAt ? '到期 ' + new Date(certificate.expiresAt).toLocaleDateString('zh-CN') : '';
}

function drawHttps(status) {
  const box = $('https-status');
  const certificate = status.certificate;
  box.hidden = !certificate;
  if (!certificate) return;
  const ok = status.active && !status.lastError && certificate.state === 'OK';
  box.className = 'alert ' + (ok ? 'good' : 'warn');
  box.textContent = status.lastError ? '证书未就绪：' + status.lastError
    : status.active ? `HTTPS 已在端口 ${status.port} 启用，证书${expiry(certificate)}` : '正在申请证书…';
}

/** Fields that do not apply stay out of the way. */
function revealFields() {
  const form = $('settings').elements;
  $('https-fields').hidden = !form.https.checked;
  const dns = form.challenge.value === 'dns-01';
  document.querySelectorAll('.dns').forEach(node => { node.hidden = !dns; });
}

function drawSettings(settings) {
  const form = $('settings').elements;
  for (const name of ['refreshHours', 'fetchProxy', 'domain', 'email', 'challenge', 'dnsKeyId']) {
    form[name].value = settings[name];
  }
  form.dnsProvider.value = settings.dnsProvider || 'aliyun';
  form.https.checked = settings.https;
  form.acceptTerms.checked = settings.https;
  form.dnsSecret.value = '';
  form.dnsSecret.placeholder = settings.hasDnsSecret ? '已保存，留空表示不修改' : '';
  revealFields();
  drawHttps(settings.status);
}

async function monitor() {
  const [status, restreams, unmatched, runs, audit, missing, sources, settings, health, devices] = await Promise.all(
    [api('status'), api('restreams'), api('unmatched'), api('runs?limit=10'), api('audit?limit=20'),
      api('missing'), api('sources/status'), api('settings'), api('health/report'), api('devices')]);
  drawStatus(status, missing, sources);
  drawNotices(health.notices);
  drawDevices(devices);
  drawHttps(settings.status);
  table('source-health', ['来源', '状态', '最近成功', '最近错误'], sources,
    s => [s.id, s.failures ? [`连续失败 ${s.failures} 次`, s.failures >= 3 ? 'bad' : 'warn'] : ['正常', 'good'],
      s.lastSuccess ? new Date(s.lastSuccess).toLocaleString('zh-CN') : '从未', s.lastError || '无'],
    '还没有来源');
  table('restreams', ['频道', '状态', '失败次数', '最近错误'], restreams,
    r => [r.channel, r.running ? ['运行中', 'good'] : ['等待重试', 'warn'], String(r.failures), r.lastError || '无'],
    '当前没有转流');
  table('unmatched', ['名称', '次数'], unmatched, u => [u.name, String(u.count)], '没有未匹配的名称', {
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
    if (active) $('title').textContent = button.textContent;
    if (active && focus) button.focus();
  }
}

TABS.forEach((tab, i) => {
  $('tab-' + tab).addEventListener('click', () => select(tab));
  $('tab-' + tab).addEventListener('keydown', event => {
    const target = { ArrowRight: i + 1, ArrowLeft: i - 1, ArrowDown: i + 1, ArrowUp: i - 1, Home: 0, End: TABS.length - 1 }[event.key];
    if (target === undefined) return;
    event.preventDefault();
    select(TABS[(target + TABS.length) % TABS.length], true);
  });
});

function signedIn(value) {
  $('app').hidden = !value;
  $('login-page').hidden = value;
  $('password-page').hidden = true;
  if (!value) $('wizard').hidden = true;
}

function askForPassword() {
  $('app').hidden = true;
  $('login-page').hidden = true;
  $('wizard').hidden = true;
  $('password-page').hidden = false;
}

function drawSystem(system) {
  $('open-player').href = system.player;
  $('autostart-setting').hidden = system.autostart === null;
  $('autostart').checked = system.autostart === true;
  drawAddresses($('addresses'), system.playlists);
  $('change-password').hidden = !system.passwordChangeable;
  $('download-log').hidden = !system.logs;
}

async function load() {
  const system = await api('system');
  if (system.passwordInitial) {
    askForPassword();
    return;
  }
  $('password-page').hidden = true;
  config = await api('config');
  dirty = false;
  draw();
  drawSettings(await api('settings'));
  drawSystem(system);
  if (system.needsSetup && !sessionStorage.getItem('skip-setup')) {
    showWizard(system);
    return;
  }
  signedIn(true);
  await monitor();
}

/** Asks the server to act on what was just saved; one already running does so next time. */
async function refreshNow() {
  try {
    await api('refresh', 'POST');
  } catch (e) {
    if (e.status !== 409) throw e;
  }
}

/** The new password replaces the one this page signs in with. */
async function setPassword(form, current) {
  if (form.password.value !== form.again.value) throw new Error('两次输入的密码不一致');
  await api('system/password', 'POST', { current, password: form.password.value });
  token = form.password.value;
  sessionStorage.setItem('token', token);
}

$('first-password').addEventListener('submit', event => {
  event.preventDefault();
  const form = event.target;
  run(async () => {
    await setPassword(form.elements, token);
    form.reset();
    say('密码已设置');
    select('overview');
    await load();
  });
});
$('change-password').addEventListener('click', () => $('dlg-password').showModal());
$('set-password').addEventListener('submit', event => {
  event.preventDefault();
  const form = event.target;
  run(async () => {
    await setPassword(form.elements, form.elements.current.value);
    form.reset();
    $('dlg-password').close();
    say('密码已修改');
  });
});
$('import-list').addEventListener('click', () => run(async () => {
  if (dirty) throw new Error('请先保存或放弃当前的修改');
  showWizard(await api('system'), true);
}));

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

function download(name, type, text) {
  const link = document.createElement('a');
  link.href = URL.createObjectURL(new Blob([text], { type }));
  link.download = name;
  link.click();
  URL.revokeObjectURL(link.href);
}

$('download-log').addEventListener('click', () => run(async () => {
  const response = await fetch('/api/v1/logs', { headers: { Authorization: 'Bearer ' + token } });
  if (!response.ok) throw new Error('日志读取失败 ' + response.status);
  download('mediaflow-log.txt', 'text/plain', await response.text());
}));

function onAdd(form, list, build) {
  $(form).addEventListener('submit', event => {
    event.preventDefault();
    const fields = Object.fromEntries(new FormData(event.target));
    config[list].push(build(fields));
    event.target.reset();
    event.target.closest('dialog').close();
    changed();
  });
}
onAdd('add-grant', 'grants', f => ({ id: f.id, host: f.host, pathPrefix: f.pathPrefix || null, basis: f.basis,
  validUntil: f.validUntil || null, lan: f.lan === 'on' }));
onAdd('add-source', 'sources', f => ({ id: f.id, location: f.location, userAgent: f.userAgent || '' }));
onAdd('add-channel', 'channels', f => ({ group: f.group, name: f.name,
  aliases: (f.aliases || '').split(/[,，]/).map(a => a.trim()).filter(Boolean) }));

for (const kind of ['grant', 'source', 'channel']) {
  $('new-' + kind).addEventListener('click', () => $('dlg-' + kind).showModal());
}
document.querySelectorAll('dialog .close').forEach(
  button => button.addEventListener('click', () => button.closest('dialog').close()));

$('settings').addEventListener('change', revealFields);
$('settings').addEventListener('submit', event => {
  event.preventDefault();
  const form = event.target.elements;
  run(async () => {
    const saved = await api('settings', 'PUT', {
      refreshHours: Number(form.refreshHours.value) || 0, fetchProxy: form.fetchProxy.value,
      https: form.https.checked, domain: form.domain.value, email: form.email.value,
      challenge: form.challenge.value, dnsProvider: form.challenge.value === 'dns-01' ? form.dnsProvider.value : '',
      dnsKeyId: form.dnsKeyId.value, dnsSecret: form.dnsSecret.value, acceptTerms: form.acceptTerms.checked
    });
    drawSettings(saved);
    say('设置已保存并生效');
  });
});

$('save').addEventListener('click', () => run(async () => {
  const { revision, grants, sources, channels } = config;
  config = await api('config', 'PUT', { revision, grants, sources, channels });
  dirty = false;
  draw();
  await refreshNow();
  say('已保存，正在更新频道');
  await monitor();
}));
$('reload').addEventListener('click', () => run(async () => { await load(); say('已重新载入'); }));
$('refresh').addEventListener('click', () => run(async () => { await api('refresh', 'POST'); say('已开始刷新'); await monitor(); }));
$('cancel').addEventListener('click', () => run(async () => { await api('refresh', 'DELETE'); say('已请求取消'); }));
$('logout').addEventListener('click', () => logout());
$('autostart').addEventListener('change', event => run(async () => {
  try {
    await api('system/autostart', 'PUT', { enabled: event.target.checked });
    say(event.target.checked ? '已设置开机自启' : '已取消开机自启');
  } catch (e) {
    event.target.checked = !event.target.checked;
    throw e;
  }
}));
$('export').addEventListener('click', () => {
  const { grants, sources, channels } = config;
  download('mediaflow-config.json', 'application/json', JSON.stringify({ grants, sources, channels }, null, 2));
});
$('import').addEventListener('click', () => $('import-file').click());
$('import-file').addEventListener('change', event => run(async () => {
  const [file] = event.target.files;
  event.target.value = '';
  if (!file) return;
  let saved;
  try { saved = JSON.parse(await file.text()); } catch { throw new Error('这不是有效的配置文件'); }
  const lists = ['grants', 'sources', 'channels'];
  const valid = saved && lists.every(name => Array.isArray(saved[name])) &&
    saved.channels.every(c => c && Array.isArray(c.aliases));
  if (!valid) throw new Error('这不是有效的配置文件');
  for (const name of lists) config[name] = saved[name];
  changed('已载入备份内容，检查后点“保存修改”');
}));
window.addEventListener('beforeunload', event => { if (dirty) event.preventDefault(); });
setInterval(() => { if (token && !$('app').hidden) run(monitor); }, 5000);

$('secure').textContent = location.protocol === 'https:' ? 'HTTPS' : '未加密连接';
$('secure').className = 'badge ' + (location.protocol === 'https:' ? 'good' : 'warn');
select('overview');
// the tray icon passes the token in the fragment, which is never sent to a server; drop it at once
if (location.hash.startsWith('#token=')) {
  token = decodeURIComponent(location.hash.slice(7));
  sessionStorage.setItem('token', token);
  history.replaceState(null, '', location.pathname);
}
if (token) window.addEventListener('DOMContentLoaded', () => run(load));
