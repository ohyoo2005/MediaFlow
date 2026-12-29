'use strict';
// Names come from remote lists: everything is written with textContent, never as HTML.
const $ = id => document.getElementById(id);
let token = sessionStorage.getItem('token') || '';
let config = null;
let dirty = false;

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

function say(text) { $('message').textContent = text; }

function row(table, cells, action, label, heading) {
  const tr = table.insertRow();
  for (const cell of cells) {
    const td = document.createElement(heading ? 'th' : 'td');
    td.textContent = cell ?? '';
    tr.append(td);
  }
  if (action) {
    const button = document.createElement('button');
    button.type = 'button';
    button.textContent = label;
    button.addEventListener('click', action);
    tr.insertCell().append(button);
  }
}

function table(id, headings, items, cells, action, label) {
  const element = $(id);
  element.replaceChildren();
  row(element, headings, null, null, true);
  items.forEach((item, i) => row(element, cells(item), action && (() => action(item, i)), label));
}

function changed(text) {
  dirty = true;
  say(text || '有未保存的修改');
  draw();
}

function remove(list) {
  return (item, i) => { config[list].splice(i, 1); changed(); };
}

function draw() {
  table('grants', ['id', '主机', '路径', '依据', '有效期', '内网', ''], config.grants,
    g => [g.id, g.host, g.pathPrefix, g.basis, g.validUntil, g.lan ? '是' : ''], remove('grants'), '删除');
  table('sources', ['id', '地址', 'User-Agent', ''], config.sources,
    s => [s.id, s.location, s.userAgent], remove('sources'), '删除');
  table('channels', ['分组', '频道', '别名', ''], config.channels,
    c => [c.group, c.name, c.aliases.join('，')], remove('channels'), '删除');
  const file = config.file;
  $('file-note').textContent = `配置文件另有 ${file.grants.length} 项授权、${file.sources.length} 个来源、` +
    `${file.channels.length} 个频道（此处不可修改）` +
    (config.status === 'DAMAGED' ? '；上次保存的界面配置已损坏，被移到 managed.tsv.damaged' : '');
}

async function monitor() {
  const [status, unmatched, runs, audit] = await Promise.all(
    [api('status'), api('unmatched'), api('runs?limit=10'), api('audit?limit=20')]);
  $('status').textContent = `${status.running ? '刷新中 ' + status.progress.done + '/' + status.progress.total : '空闲'}` +
    `，已发布 ${status.streams} 条` + (status.mediaInspection ? '' : '，ffprobe 不可用');
  table('unmatched', ['名称', '次数', ''], unmatched.slice(0, 50), u => [u.name, u.count], u => {
    if (config.channels.some(c => c.name === u.name)) return;
    config.channels.push({ group: '未分组', name: u.name, aliases: [] });
    changed('已加入频道列表，保存后生效');
  }, '加为频道');
  table('runs', ['开始', '触发', '结果', '发布', '说明'], runs,
    r => [new Date(r.startedAt).toLocaleString(), r.trigger, r.status, r.published, r.detail]);
  table('audit', ['时间', '来自', '操作', '内容'], audit,
    a => [new Date(a.time).toLocaleString(), a.actor, a.action, a.detail]);
}

async function load() {
  config = await api('config');
  dirty = false;
  draw();
  $('app').hidden = false;
  $('login').hidden = true;
  await monitor();
}

function logout(text) {
  sessionStorage.removeItem('token');
  token = '';
  $('app').hidden = true;
  $('login').hidden = false;
  say(text || '');
}

function run(task) {
  return Promise.resolve().then(task).catch(e => e.status === 401 || e.status === 403 ? logout(e.message) : say(e.message));
}

$('login').addEventListener('submit', event => {
  event.preventDefault();
  token = $('token').value;
  $('token').value = '';
  run(async () => { say(''); await load(); sessionStorage.setItem('token', token); });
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
if (token) run(load);
