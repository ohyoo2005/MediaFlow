'use strict';
// Adding a list: read it and say what may be played; the server tries it and takes over what works.
// Shares api(), say(), element(), run() and load() with app.js; names from a list are only ever written as text.
const RECOMMENDED = 'https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8';
let setup = null;
let poll = null;

function wizardStep(step) {
  for (const n of [1, 2, 3]) $('step-' + n).hidden = n !== step;
  document.querySelectorAll('#steps li').forEach((li, i) => {
    li.setAttribute('aria-current', i + 1 === step ? 'step' : 'false');
  });
}

function showWizard(system, again = false) {
  clearTimeout(poll);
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
  Object.assign(setup, {
    location: result.location, preview, listHost: source.listHost,
    lanHosts: new Set(preview.hosts.filter(h => h.lan).map(h => h.host))
  });
  if (result.lan && setup.listHost) setup.lanHosts.add(setup.listHost);
  const count = new Map(preview.hosts.map(h => [h.host, `${h.streams} 条线路`]));
  for (const host of guideHosts(preview.guides)) if (!count.has(host)) count.set(host, '节目单');
  count.delete(setup.listHost);
  setup.allowed = new Set(count.keys());
  $('found').textContent = `读到 ${preview.channels.length} 个频道。` +
    (setup.listHost ? `列表地址 ${setup.listHost} 会一并授权，用于定时更新。` : '');
  $('host-count').textContent = `另外涉及 ${count.size} 个主机（点开查看或去掉）`;
  $('host-count').parentElement.hidden = !count.size;
  $('hosts').replaceChildren(...[...count].map(([host, note]) => {
    const row = element('li', '');
    const label = element('label', '', 'check');
    const box = checkbox(true, `允许 ${host}`);
    box.addEventListener('change', () => { setup.allowed[box.checked ? 'add' : 'delete'](host); });
    label.append(box, element('strong', host), element('small', note));
    row.append(label);
    if (setup.lanHosts.has(host)) row.append(element('span', '局域网', 'badge good'));
    return row;
  }));
  $('confirm').checked = false;
  wizardStep(2);
}

function allowedHosts() {
  const hosts = new Set(setup.allowed);
  if (setup.listHost) hosts.add(setup.listHost); // the owner named it, and updates come from there
  return [...hosts].map(host => ({ host, lan: setup.lanHosts.has(host) }));
}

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
  const sources = current.sources.map(s => s.location === setup.location ? { ...s, follow: true } : s);
  if (!sources.some(s => s.location === setup.location)) {
    sources.push({ id: free('list'), location: setup.location, userAgent: '', follow: true });
  }
  return { revision: current.revision, grants, sources, channels: current.channels };
}

async function submit() {
  setup.basis = $('basis').value.trim();
  if (!$('confirm').checked) throw new Error('请先勾选确认有权观看');
  if (!setup.basis) throw new Error('请写明授权依据');
  const current = await api('config');
  setup.before = current.channels.length;
  await api('config', 'PUT', proposal(current));
  let note = '';
  if (!setup.again && setup.system.autostart !== null) {
    try {
      await api('system/autostart', 'PUT', { enabled: $('autostart-box').checked });
    } catch (e) {
      note = '开机自启设置失败：' + e.message;
    }
  }
  setup.queued = !await startRefresh();
  drawAddresses($('done-addresses'), setup.system.playlists);
  $('done-player').href = setup.system.player;
  $('plain-http').hidden = true;
  $('refused').hidden = true;
  wizardStep(3);
  say(note, 'bad');
  await watch();
}

/** @return false when a refresh that began before this change is still running */
async function startRefresh() {
  try {
    await api('refresh', 'POST');
    return true;
  } catch (e) {
    if (e.status !== 409) throw e;
    return false;
  }
}

async function watch() {
  clearTimeout(poll);
  const status = await api('status');
  if (!status.running && setup.queued) setup.queued = !await startRefresh();
  const running = status.running || setup.queued;
  const { done, total } = status.progress;
  const added = (await api('config')).channels.length - setup.before;
  $('check-progress').max = total || 1;
  $('check-progress').value = running ? done : total || 1;
  $('check-summary').textContent = running ? `正在检测 ${done} / ${total}，已收录 ${Math.max(0, added)} 个新频道…`
    : `完成：新收录 ${Math.max(0, added)} 个频道。` + (added > 0 ? '' : '没有发现新的可用频道，请查看管理页面的提示。');
  if (running) {
    if (!$('wizard').hidden) poll = setTimeout(() => run(watch), 1500);
    return;
  }
  const report = status.lastReport;
  const plain = report ? report.rejected.insecure_transport || 0 : 0;
  $('plain-http').hidden = !plain;
  $('plain-http').textContent = `有 ${plain} 条线路只提供公网明文 HTTP 地址，内容可能被篡改，默认不访问；` +
    '确需使用，请在配置文件设置 mediaflow.require-https: false 后重启。';
  const hosts = report ? report.blockedHosts : [];
  $('refused').hidden = !hosts.length;
  $('refused').textContent = `另有主机未授权，相关频道没有收录：${hosts.join('、')}。可在“来源”页面确认授权。`;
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
  busy(event.submitter, submit);
});
$('back').addEventListener('click', () => wizardStep(1));
for (const id of ['skip', 'to-admin']) {
  $(id).addEventListener('click', () => run(async () => {
    clearTimeout(poll);
    $('wizard').hidden = true;
    sessionStorage.setItem('skip-setup', '1');
    await load();
  }));
}
