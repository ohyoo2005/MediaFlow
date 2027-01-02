'use strict';
// The devices page and the list of things that need attention. Shares the scope of app.js.
const VALIDITY = { DAY: '访客 1 天', WEEK: '访客 7 天', YEAR: '1 年', ONGOING: '长期' };
const LINKS = { playlist: '播放列表（电视、IPTV 应用）', player: '网页播放器（手机、电脑）', guide: '节目单', sync: '同步信息（开发者）' };
const PAGES = { setup: 'sources', streams: 'sources', sources: 'sources', stale: 'overview', password: 'settings',
  'grant-expired': 'grants', 'grant-expiring': 'grants', certificate: 'settings', 'device-expiring': 'devices',
  'devices-damaged': 'devices', address: 'devices' };

function drawNotices(notices) {
  const list = $('notices');
  list.hidden = !notices.length;
  list.replaceChildren(...notices.map(notice => {
    const item = element('li', '', 'alert ' + (notice.level === 'bad' ? 'bad' : 'warn'));
    item.append(element('span', notice.text));
    const page = PAGES[notice.code];
    if (page && page !== 'overview') {
      const go = element('button', '去处理', 'link');
      go.type = 'button';
      go.addEventListener('click', () => select(page, true));
      item.append(go);
    }
    return item;
  }));
}

function drawQr(text) {
  const canvas = $('access-qr');
  canvas.hidden = !text;
  if (!text) return;
  const code = qrcode(0, 'M');
  code.addData(text);
  code.make();
  const modules = code.getModuleCount();
  const scale = 4;
  const quiet = 4;
  canvas.width = canvas.height = (modules + quiet * 2) * scale;
  const context = canvas.getContext('2d');
  // always dark on white: scanners do not read a themed code reliably
  context.fillStyle = '#fff';
  context.fillRect(0, 0, canvas.width, canvas.height);
  context.fillStyle = '#000';
  for (let row = 0; row < modules; row++) {
    for (let column = 0; column < modules; column++) {
      if (code.isDark(row, column)) context.fillRect((column + quiet) * scale, (row + quiet) * scale, scale, scale);
    }
  }
}

function copyable(label, value) {
  const item = document.createElement('li');
  const copy = element('button', '复制');
  copy.type = 'button';
  copy.addEventListener('click', () => {
    // the clipboard is only offered on HTTPS and localhost; elsewhere the text is selected for copying by hand
    if (navigator.clipboard) navigator.clipboard.writeText(value).then(() => { copy.textContent = '已复制'; });
    else getSelection().selectAllChildren(item.querySelector('code'));
  });
  item.append(element('span', label, 'hint'), element('code', value), copy);
  return item;
}

function showAccess(title, note, code, access) {
  $('h-access').textContent = title;
  $('access-note').textContent = note;
  $('pairing-code').hidden = !code;
  $('pairing-code').textContent = code || '';
  const links = access ? access.links : [];
  drawQr(links.length ? links[0].player : '');
  const rows = links.flatMap(link => Object.entries(LINKS).map(([key, label]) => copyable(label, link[key])));
  if (access && !links.length) rows.push(copyable('访问令牌（放在 Authorization: Bearer 里）', access.token));
  $('access-links').replaceChildren(...rows);
  $('dlg-access').showModal();
}

function showDevice(access) {
  const until = new Date(access.expires).toLocaleString('zh-CN');
  showAccess(access.name, `链接有效期至 ${until}。手机扫码打开播放器；电视或 IPTV 应用填播放列表地址。`, null, access);
}

async function reloadDevices() {
  drawDevices(await api('devices'));
}

/** One box per group; nothing ticked means everything. */
async function groupChoice(target, chosen) {
  const groups = [...new Set((await api('groups')).concat(chosen))];
  target.replaceChildren(...groups.map(group => {
    const chip = element('label', '', 'chip');
    const box = checkbox(chosen.includes(group), `分组 ${group}`);
    box.value = group;
    chip.append(box, element('span', group));
    return chip;
  }));
  if (!groups.length) target.append(element('span', '还没有分组', 'hint'));
}

const ticked = target => [...target.querySelectorAll('input:checked')].map(box => box.value);
let restricting = null;

function drawDevices(view) {
  $('require-pairing').checked = view.requirePairing;
  table('devices', ['名称', '用途', '可看分组', '有效期', '到期', '最近使用'], view.devices,
    d => [d.name, d.scope === 'PLAY' ? '观看' : '只读监控',
      d.scope === 'PLAY' ? d.groups.join('、') || '全部' : '不适用', VALIDITY[d.validity],
      d.expired ? ['已过期', 'bad'] : new Date(d.expires).toLocaleDateString('zh-CN'), d.lastSeen || '从未'],
    '还没有设备', [
      { label: '分组', name: d => d.name, run: d => run(async () => {
        restricting = d.id;
        await groupChoice($('restrict-groups'), d.groups);
        $('dlg-groups').showModal();
      }) },
      { label: '链接', name: d => d.name, run: d => run(async () => showDevice(await api(`devices/${d.id}/access`))) },
      { label: '重置', name: d => d.name, run: d => run(async () => {
        if (!confirm(`重置“${d.name}”的链接？旧链接会立即失效，需要在设备上换成新的。`)) return;
        showDevice(await api(`devices/${d.id}/reset`, 'POST'));
        await reloadDevices();
      }) },
      { label: '吊销', className: 'danger', name: d => d.name, run: d => run(async () => {
        if (!confirm(`吊销“${d.name}”？它会立即无法观看。`)) return;
        await api(`devices/${d.id}`, 'DELETE');
        say('已吊销');
        await reloadDevices();
      }) }
    ]);
}

$('new-device').addEventListener('click', () => run(async () => {
  await groupChoice($('device-groups'), []);
  $('dlg-device').showModal();
}));
$('restrict').addEventListener('submit', event => {
  event.preventDefault();
  run(async () => {
    drawDevices(await api(`devices/${restricting}`, 'PUT', { groups: ticked($('restrict-groups')) }));
    $('dlg-groups').close();
    say('已更新，立即生效');
  });
});
$('add-device').addEventListener('submit', event => {
  event.preventDefault();
  const form = event.target;
  const { name, scope, validity: chosen, method } = Object.fromEntries(new FormData(form));
  run(async () => {
    const wanted = { name, scope, validity: chosen, groups: scope === 'PLAY' ? ticked($('device-groups')) : [] };
    const result = await api(method === 'code' ? 'devices/pairing' : 'devices', 'POST', wanted);
    form.reset();
    $('dlg-device').close();
    if (method === 'code') {
      showAccess('配对码', '在应用里输入这 6 位数字。10 分钟内有效，只能用一次。', result.code, null);
    } else {
      showDevice(result);
    }
    await reloadDevices();
  });
});
$('require-pairing').addEventListener('change', event => run(async () => {
  const wanted = event.target.checked;
  const agreed = !wanted || confirm('打开后，没有设备链接的播放器（包括家里电视上现在填的地址）将无法观看。继续吗？');
  try {
    if (agreed) await api('devices/settings', 'PUT', { requirePairing: wanted });
  } finally {
    await reloadDevices();
  }
}));
