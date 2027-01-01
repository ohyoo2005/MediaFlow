'use strict';
// Adding a list: read it, say what may be played, try it, keep what works.
// Shares api(), say(), element(), run() and load() with app.js; names from a list are only ever written as text.
const RECOMMENDED = 'https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8';
const SHOWN = 300; // rows drawn at once; the search box reaches the rest
let setup = null;
let poll = null;

function wizardStep(step) {
  for (const n of [1, 2, 3, 4]) $('step-' + n).hidden = n !== step;
  document.querySelectorAll('#steps li').forEach((li, i) => {
    li.setAttribute('aria-current', i + 1 === step ? 'step' : 'false');
  });
}

function showWizard(system, again = false) {
  setup = { system, again };
  $('app').hidden = true;
  $('login-page').hidden = true;
  $('wizard').hidden = false;
  $('wizard-title').textContent = again ? '导入直播列表' : 'MediaFlow 初次设置';
  $('skip').textContent = again ? '返回管理页面' : '跳过，稍后手动设置';
  $('autostart-choice').hidden = again || system.autostart === null;
  $('step-1').reset();
  wizardStep(1);
}

function checkbox(checked, label) {
  const box = document.createElement('input');
  box.type = 'checkbox';
  box.checked = checked;
  box.setAttribute('aria-label', label);
  return box;
}

function guideHosts(guides) {
  return guides.flatMap(guide => {
    try { return [new URL(guide).hostname]; } catch { return []; } // a broken guide address is skipped
  });
}

async function readList(source) {
  const result = await api('import/preview', 'POST', source.request);
  const preview = result.preview;
  const groups = new Map();
  for (const channel of preview.channels) groups.set(channel.group, (groups.get(channel.group) || 0) + 1);
  // a small list is taken whole; from a large one the owner picks what is wanted first
  const all = preview.channels.length <= 200 || groups.size < 2;
  Object.assign(setup, {
    location: result.location, preview, groups, chosenGroups: new Set(all ? groups.keys() : []),
    allowed: new Set(), extra: new Set(), listHost: source.listHost, lanHosts: new Set(
      preview.hosts.filter(h => h.lan).map(h => h.host))
  });
  if (result.lan && setup.listHost) setup.lanHosts.add(setup.listHost);
  $('found').textContent = `读到 ${preview.channels.length} 个频道。` +
    (all ? '' : '请先选择要看的分组，再确认授权。');
  drawGroups();
  drawHosts();
  wizardStep(2);
}

function wantedChannels() {
  return setup.preview.channels.filter(c => setup.chosenGroups.has(c.group));
}

function drawGroups() {
  $('group-choice').hidden = setup.groups.size < 2;
  $('groups').replaceChildren(...[...setup.groups].map(([group, count]) => {
    const chip = element('label', '', 'chip');
    const box = checkbox(setup.chosenGroups.has(group), `分组 ${group}`);
    box.addEventListener('change', () => {
      if (box.checked) setup.chosenGroups.add(group);
      else setup.chosenGroups.delete(group);
      drawHosts();
    });
    chip.append(box, element('span', `${group} ${count}`));
    return chip;
  }));
}

/** Every host that would be contacted for the chosen groups, most used first. */
function hostsWanted() {
  const count = new Map();
  for (const channel of wantedChannels()) {
    for (const host of channel.hosts) count.set(host, (count.get(host) || 0) + 1);
  }
  const notes = new Map([...count].map(([host, n]) => [host, `${n} 个频道`]));
  for (const host of guideHosts(setup.preview.guides)) if (!notes.has(host)) notes.set(host, '节目单');
  notes.delete(setup.listHost);
  return [...notes].sort((a, b) => (count.get(b[0]) || 0) - (count.get(a[0]) || 0));
}

function drawHosts() {
  const hosts = hostsWanted();
  const rows = hosts.map(([host, note]) => {
    const row = element('li', '');
    const label = element('label', '', 'check');
    const box = checkbox(setup.allowed.has(host), `允许 ${host}`);
    box.addEventListener('change', () => {
      if (box.checked) setup.allowed.add(host);
      else setup.allowed.delete(host);
      countHosts(hosts);
    });
    label.append(box, element('strong', host), element('small', note));
    row.append(label);
    if (setup.lanHosts.has(host)) row.append(element('span', '局域网', 'badge good'));
    return row;
  });
  $('hosts').replaceChildren(...rows);
  $('hosts').hidden = !rows.length;
  countHosts(hosts);
}

function countHosts(hosts) {
  const ticked = hosts.filter(([host]) => setup.allowed.has(host)).length;
  $('host-count').textContent = `将检测 ${wantedChannels().length} 个频道，涉及 ${hosts.length} 个主机，已允许 ${ticked} 个。` +
    (setup.listHost ? `列表地址 ${setup.listHost} 会一并授权，用于定时更新。` : '');
}

function allowedHosts() {
  const wanted = new Set(hostsWanted().map(([host]) => host));
  const hosts = new Set([...setup.allowed].filter(host => wanted.has(host)).concat([...setup.extra]));
  if (setup.listHost) hosts.add(setup.listHost); // the owner named it, and updates come from there
  return [...hosts].map(host => ({ host, lan: setup.lanHosts.has(host) }));
}

async function startCheck() {
  const hosts = allowedHosts();
  const basis = $('basis').value.trim();
  if (!basis) throw new Error('请写明授权依据');
  const channels = wantedChannels()
    .filter(c => c.hosts.some(h => hosts.some(allowed => allowed.host === h))).map(c => c.name);
  if (!channels.length) throw new Error('请至少勾选一个有频道的分组和主机');
  setup.basis = basis;
  setup.results = [];
  setup.picked = new Map();
  await api('import/check', 'POST', { location: setup.location, channels, hosts, basis });
  $('search').value = '';
  say('');
  wizardStep(3);
  await watch();
}

async function watch() {
  clearTimeout(poll);
  const progress = await api('import/check?from=' + setup.results.length);
  setup.results.push(...progress.results);
  setup.progress = progress;
  drawResults();
  if (progress.running && !$('step-3').hidden) poll = setTimeout(() => run(watch), 1000);
}

/** Works are chosen unless the owner says otherwise. */
function picked(result) {
  return setup.picked.has(result.name) ? setup.picked.get(result.name) : result.ok;
}

function drawResults() {
  const { total, done, running } = setup.progress;
  const ok = setup.results.filter(r => r.ok).length;
  $('check-progress').max = total || 1;
  $('check-progress').value = done;
  $('check-summary').textContent = (running ? `正在检测 ${done} / ${total}` : `已检测 ${done} / ${total}`) +
    `，可访问 ${ok} 个。` + (!running && done < total ? `其余 ${total - done} 个未检测。` : '');
  $('stop-check').hidden = !running;
  const query = $('search').value.trim().toLowerCase();
  const only = $('only-ok').checked;
  const matching = setup.results.filter(r => (!only || r.ok) &&
    (!query || (r.name + ' ' + r.group).toLowerCase().includes(query)));
  if (!$('results').contains(document.activeElement)) {
    $('results').replaceChildren(...matching.slice(0, SHOWN).map(resultRow));
    if (matching.length > SHOWN) {
      $('results').append(element('li', `还有 ${matching.length - SHOWN} 个，请用搜索缩小范围`, 'hint'));
    }
    if (!matching.length) $('results').append(element('li', running ? '等待结果…' : '没有符合条件的频道', 'hint'));
  }
  const plain = setup.results.filter(r => r.reason === 'insecure_transport').length;
  $('plain-http').hidden = running || !plain;
  $('plain-http').textContent = `有 ${plain} 个频道只提供明文 HTTP 地址。公网明文地址内容可能被篡改，默认不访问；` +
    '确需使用，请在配置文件设置 mediaflow.require-https: false 后重启。';
  const refused = [...new Set(setup.results.flatMap(r => r.refused))].filter(h => !setup.extra.has(h));
  $('refused').hidden = running || !refused.length;
  setup.refused = refused;
  $('refused-text').textContent = `有些频道的画面存放在另外 ${refused.length} 个主机上，未经授权没有访问：` +
    refused.slice(0, 8).join('、') + (refused.length > 8 ? ' 等' : '');
  countPicked();
}

function resultRow(result) {
  const row = element('li', '');
  const label = element('label', '', 'check');
  const box = checkbox(picked(result), `添加 ${result.name}`);
  box.addEventListener('change', () => { setup.picked.set(result.name, box.checked); countPicked(); });
  label.append(box, element('strong', result.name), element('small', result.group));
  const speed = result.height ? `${result.height}p · ${result.kilobytesPerSecond} KB/s` : `${result.kilobytesPerSecond} KB/s`;
  row.append(label, element('span', result.ok ? speed : REASONS[result.reason] || '无法访问',
    'badge ' + (result.ok ? 'good' : 'bad')));
  return row;
}

function countPicked() {
  const count = setup.results.filter(picked).length;
  $('add').textContent = `添加所选（${count}）`;
  $('add').disabled = !count;
}

/** The server treats these spellings as one channel name. */
const sameName = name => name.normalize('NFKC').toLowerCase().replace(/[\s\-_·]/g, '');

/** Adds to what is already there: nothing the owner configured before is removed. */
function proposal(current) {
  const ids = new Set([...current.grants, ...current.sources].map(item => item.id));
  let n = 0;
  const free = stem => {
    do { n++; } while (ids.has(`${stem}-${n}`));
    return `${stem}-${n}`;
  };
  const granted = new Set(current.grants.filter(g => !g.pathPrefix).map(g => g.host));
  const grants = [...current.grants];
  for (const { host, lan } of allowedHosts()) {
    if (granted.has(host)) continue;
    granted.add(host);
    grants.push({ id: free('setup'), host, pathPrefix: null, basis: setup.basis, validUntil: null, lan });
  }
  const sources = current.sources.some(s => s.location === setup.location) ? current.sources
    : [...current.sources, { id: free('list'), location: setup.location, userAgent: '' }];
  const known = new Set(current.channels.map(c => c.name).concat(current.file.channels).map(sameName));
  const channels = [...current.channels];
  for (const result of setup.results.filter(picked)) {
    if (known.has(sameName(result.name))) continue;
    known.add(sameName(result.name));
    channels.push({ group: result.group, name: result.name, aliases: [] });
  }
  return { revision: current.revision, grants, sources, channels };
}

async function finish() {
  if (setup.progress.running) await api('import/check', 'DELETE');
  await watch();
  await api('config', 'PUT', proposal(await api('config')));
  let note = '';
  if (!setup.again && setup.system.autostart !== null) {
    try {
      await api('system/autostart', 'PUT', { enabled: $('autostart-box').checked });
    } catch (e) {
      note = '开机自启设置失败：' + e.message;
    }
  }
  await refreshNow();
  drawAddresses($('done-addresses'), setup.system.playlists);
  $('done-player').href = setup.system.player;
  wizardStep(4);
  say(note || '已添加，正在测速和整理频道', note ? 'bad' : 'good');
}

function drawAddresses(list, addresses) {
  const row = (label, address) => {
    const li = element('li', '');
    li.append(element('small', label + ' '), element('code', address));
    return li;
  };
  const perChannel = a => a + (a.includes('?') ? '&' : '?') + 'mode=auto';
  list.replaceChildren(...(addresses.length
    ? addresses.flatMap(a => [row('推荐', perChannel(a)), row('网速慢或老设备', perChannel(a) + '&q=smooth')])
    : [element('li', '未发现局域网地址；本机可直接使用内置播放器。')]));
}

function busy(button, task) {
  button.disabled = true;
  run(task).finally(() => { button.disabled = false; });
}

function read(button, source) {
  say('正在读取列表…');
  busy(button, async () => { await readList(await source()); say(''); });
}

$('step-1').addEventListener('submit', event => {
  event.preventDefault();
  const form = event.target.elements;
  read(event.submitter, async () => {
    const file = form.file.files[0];
    const url = form.url.value.trim();
    if (!file && !url) throw new Error('请填写列表地址，或选择一个列表文件');
    if (file && file.size > 5 * 1024 * 1024) throw new Error('列表文件不能超过 5 MB');
    if (file) return { request: { content: await file.text(), lan: false }, listHost: null };
    let listHost;
    try { listHost = new URL(url).hostname; } catch { throw new Error('列表地址格式不正确'); }
    return { request: { url, lan: false }, listHost };
  });
});
$('use-recommended').addEventListener('click', event => read(event.target,
  () => ({ request: { url: RECOMMENDED, lan: false }, listHost: new URL(RECOMMENDED).hostname })));
$('step-2').addEventListener('submit', event => {
  event.preventDefault();
  busy(event.submitter, startCheck);
});
$('step-3').addEventListener('submit', event => {
  event.preventDefault();
  busy(event.submitter, finish);
});
$('allow-all').addEventListener('click', () => {
  hostsWanted().forEach(([host]) => setup.allowed.add(host));
  drawHosts();
});
for (const [id, chosen] of [['groups-all', true], ['groups-none', false]]) {
  $(id).addEventListener('click', () => {
    setup.chosenGroups = new Set(chosen ? setup.groups.keys() : []);
    drawGroups();
    drawHosts();
  });
}
$('search').addEventListener('input', drawResults);
$('only-ok').addEventListener('change', drawResults);
$('pick-ok').addEventListener('click', () => {
  setup.picked.clear();
  document.activeElement.blur();
  drawResults();
});
$('pick-none').addEventListener('click', () => {
  setup.results.forEach(r => setup.picked.set(r.name, false));
  document.activeElement.blur();
  drawResults();
});
$('stop-check').addEventListener('click', () => run(async () => { await api('import/check', 'DELETE'); await watch(); }));
$('allow-refused').addEventListener('click', event => busy(event.target, async () => {
  setup.refused.forEach(host => setup.extra.add(host));
  await startCheck();
}));
$('back').addEventListener('click', () => wizardStep(1));
$('back-to-hosts').addEventListener('click', () => run(async () => {
  clearTimeout(poll);
  await api('import/check', 'DELETE');
  wizardStep(2);
}));
for (const id of ['skip', 'to-admin']) {
  $(id).addEventListener('click', () => run(async () => {
    $('wizard').hidden = true;
    sessionStorage.setItem('skip-setup', '1');
    await load();
  }));
}
