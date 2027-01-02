'use strict';
// Records are stored in English, as the server writes them; the people reading them here are operators.
const ACTIONS = {
  'config.update': '修改配置', 'config.update.failed': '配置保存失败', 'channels.adopt': '自动收录频道',
  'group.rename': '重命名分组', 'import.check': '检测导入列表', 'password.change': '修改管理密码',
  'password.reset': '重置管理密码', 'device.create': '添加设备', 'device.reset': '重置设备链接',
  'device.revoke': '吊销设备', 'device.pair': '设备用配对码接入', 'device.require-pairing': '修改访问控制',
  'device.restrict': '修改设备可看分组'
};
const ACTORS = { system: '系统自动', pairing: '配对设备', '127.0.0.1': '本机', '0:0:0:0:0:0:0:1': '本机' };
const TRIGGERS = { startup: '启动时', manual: '手动', interval: '定时', cron: '计划任务' };
const ERROR_TEXT = [
  [/\(using cached copy\)/, '（暂时沿用上次读到的内容）'], [/new channels not saved:.*/, '新频道保存失败，下次刷新再试'],
  [/cache not written:.*/, '缓存写入失败，请检查磁盘'], [/no entries/, '没有读到任何频道'],
  [/\S*UnknownHost\S*( \S+)?/, '域名无法解析'], [/\S*ConnectException\S*( [^,（\]]*)?/, '无法连接'],
  [/\S*(Timeout\S*Exception)( [^,（\]]*)?/, '连接超时'], [/\S*SSL\S*( [^,（\]]*)?/, '加密连接失败'],
  [/source incomplete or too large/, '内容不完整或过大'], [/internal_error/, '内部错误'],
  [/engine busy/, '已有任务在运行'], [/^timeout$/, '超过时间上限'], [/HTTP (\d+)/, '对方返回 HTTP $1'],
  [/\b(?:IOException|FileNotFoundException|NoSuchFileException)\b:?/, '读取失败']
];

function errorText(message) {
  let text = String(message || '');
  for (const [pattern, chinese] of ERROR_TEXT) text = text.replace(pattern, chinese);
  return text.replace(/\b[a-z]+(?:_[a-z]+)+\b/g, code => REASONS[code] || code)
    .replace(/\b(unreachable|timeout|encrypted)\b/g, code => REASONS[code]);
}

/** "rejected={a=1, b=2} sourceErrors=[x: y]", as a refresh records it. */
function runDetail(detail) {
  const parts = /^rejected=\{(.*?)\} sourceErrors=\[(.*)\]$/.exec(detail);
  if (!parts) return errorText(detail);
  const rejected = parts[1].split(', ').filter(Boolean).map(pair => {
    const [reason, count] = pair.split('=');
    return `${REASONS[reason] || (reason === 'frozen' ? '多次失败暂停检测' : reason)} ${count} 条`;
  });
  const text = [];
  if (rejected.length) text.push('未采用：' + rejected.join('、'));
  if (parts[2]) text.push('来源问题：' + errorText(parts[2]));
  return text.join('；') || '一切正常';
}

function changeList(text) {
  if (text === 'unchanged') return '无变化';
  const more = / and (\d+) more$/.exec(text);
  const words = { '+': '新增 ', '-': '删除 ', '~': '修改 ' };
  return (more ? text.slice(0, more.index) : text).split(/ (?=[+~-])/)
    .map(one => (words[one[0]] || '') + one.slice(words[one[0]] ? 1 : 0)).join('，') + (more ? `，另有 ${more[1]} 项` : '');
}

function auditDetail(action, detail) {
  const config = /^revision (\d+); grants (.*); sources (.*); channels (.*)$/.exec(detail);
  if (config) {
    return `第 ${config[1]} 版。授权：${changeList(config[2])}；来源：${changeList(config[3])}；频道：${changeList(config[4])}`;
  }
  if (action === 'device.require-pairing') return detail === 'true' ? '仅限已配对设备' : '内网可直接观看';
  return detail
    .replace(/, PLAY\)$/, '，观看)').replace(/, MONITOR\)$/, '，只读监控)')
    .replace(/: all groups$/, '：全部分组')
    .replace(/^(\d+) added: (.*?)(?: and (\d+) more)?$/,
      (_, count, names, more) => `收录 ${count} 个：${names}${more ? ' 等' : ''}`)
    .replace(/^revision (\d+) was not saved$/, '第 $1 版未能保存，原配置仍然有效')
    .replace(/^(\d+) hosts allowed for checking; basis: /, '授权 $1 个主机用于检测，依据：')
    .replace(' -> ', ' → ');
}
