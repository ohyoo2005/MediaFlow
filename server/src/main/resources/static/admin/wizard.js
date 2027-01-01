'use strict';
// First-run guide: one list, an explicit statement of what may be played, then everything runs by itself.
// Shares api(), say(), element() and run() with app.js; names from the list are only ever written as text.
let setup = null;

function wizardStep(step) {
  for (const n of [1, 2, 3]) $('step-' + n).hidden = n !== step;
  document.querySelectorAll('#steps li').forEach((li, i) => {
    li.setAttribute('aria-current', i + 1 === step ? 'step' : 'false');
  });
}

function showWizard(system) {
  setup = { system };
  $('app').hidden = true;
  $('login-page').hidden = true;
  $('wizard').hidden = false;
  $('autostart-choice').hidden = system.autostart === null;
  wizardStep(1);
}

/** One row per host that will be contacted: the list itself, its streams and its programme guide. */
function hostsOf(url, lan, preview) {
  const hosts = new Map();
  const add = (host, home, note) => {
    const found = hosts.get(host);
    if (found) Object.assign(found, { lan: found.lan || home, notes: [...found.notes, note] });
    else hosts.set(host, { host, lan: home, notes: [note] });
  };
  if (url) add(new URL(url).hostname, lan, '列表地址');
  for (const h of preview.hosts) add(h.host, h.lan, `${h.streams} 条线路`);
  for (const guide of preview.guides) {
    try { add(new URL(guide).hostname, false, '节目单'); } catch { /* a broken guide address is skipped */ }
  }
  return [...hosts.values()];
}

function checkbox(checked, label) {
  const box = document.createElement('input');
  box.type = 'checkbox';
  box.checked = checked;
  box.setAttribute('aria-label', label);
  return box;
}

function drawHosts() {
  $('hosts').replaceChildren(...setup.hosts.map(h => {
    const row = element('li', '');
    const allow = element('label', '', 'check');
    h.allow = checkbox(false, `允许 ${h.host}`);
    allow.append(h.allow, element('strong', h.host), element('small', h.notes.join('，')));
    const home = element('label', '', 'check home');
    h.home = checkbox(h.lan, `${h.host} 是家中设备`);
    home.append(h.home, element('span', '家中设备'));
    row.append(allow, home);
    return row;
  }));
}

async function readList(form) {
  const file = form.file.files[0];
  const url = form.url.value.trim();
  if (!file && !url) throw new Error('请填写列表地址，或选择一个列表文件');
  if (file && file.size > 5 * 1024 * 1024) throw new Error('列表文件不能超过 5 MB');
  const lan = form.lan.checked;
  const request = file ? { content: await file.text(), lan } : { url, lan };
  const result = await api('import/preview', 'POST', request);
  setup.location = result.location;
  setup.preview = result.preview;
  setup.hosts = hostsOf(file ? null : url, lan, result.preview);
  $('found').textContent = `读到 ${result.preview.channels.length} 个频道，涉及 ${setup.hosts.length} 个主机。`;
  drawHosts();
  wizardStep(2);
}

/** Adds to what is already there: nothing the owner configured before is removed. */
function proposal(current, basis) {
  const allowed = setup.hosts.filter(h => h.allow.checked);
  const free = (list, stem) => {
    let n = 1;
    while (list.some(item => item.id === `${stem}-${n}`)) n++;
    return `${stem}-${n}`;
  };
  const grants = [...current.grants];
  for (const h of allowed) {
    if (grants.some(g => g.host === h.host && !g.pathPrefix)) continue;
    grants.push({ id: free(grants, 'setup'), host: h.host, pathPrefix: null, basis, validUntil: null, lan: h.home.checked });
  }
  const sources = current.sources.some(s => s.location === setup.location) ? current.sources
    : [...current.sources, { id: free(current.sources, 'list'), location: setup.location, userAgent: '' }];
  const known = new Set(current.channels.map(c => c.name).concat(current.file.channels).map(n => n.toLowerCase()));
  const channels = current.channels.concat(setup.preview.channels
    .filter(c => !known.has(c.name.toLowerCase()))
    .map(c => ({ group: c.group, name: c.name, aliases: [] }))).slice(0, 2000);
  return { revision: current.revision, grants, sources, channels };
}

async function finish(form) {
  if (!setup.hosts.some(h => h.allow.checked)) throw new Error('请至少勾选一个你有权播放的主机');
  const basis = form.basis.value.trim();
  if (!basis) throw new Error('请写明授权依据');
  const current = await api('config');
  await api('config', 'PUT', proposal(current, basis));
  let note = '';
  if (setup.system.autostart !== null) {
    try {
      await api('system/autostart', 'PUT', { enabled: form.autostart.checked });
    } catch (e) {
      note = '开机自启设置失败：' + e.message;
    }
  }
  try {
    await api('refresh', 'POST');
  } catch (e) {
    if (e.status !== 409) throw e; // a refresh that is already running picks the new list up next time
  }
  drawAddresses($('done-addresses'), setup.system.playlists);
  $('done-player').href = setup.system.player;
  wizardStep(3);
  say(note || '设置完成，正在测速和整理频道', note ? 'bad' : 'good');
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

$('step-1').addEventListener('submit', event => {
  event.preventDefault();
  const button = event.submitter;
  button.disabled = true;
  say('正在读取列表…');
  run(async () => { await readList(event.target.elements); say(''); }).finally(() => { button.disabled = false; });
});
$('step-2').addEventListener('submit', event => {
  event.preventDefault();
  const button = event.submitter;
  button.disabled = true;
  run(() => finish(event.target.elements)).finally(() => { button.disabled = false; });
});
$('allow-all').addEventListener('click', () => setup.hosts.forEach(h => { h.allow.checked = true; }));
$('back').addEventListener('click', () => wizardStep(1));
for (const id of ['skip', 'to-admin']) {
  $(id).addEventListener('click', () => run(async () => {
    $('wizard').hidden = true;
    sessionStorage.setItem('skip-setup', '1');
    await load();
  }));
}
