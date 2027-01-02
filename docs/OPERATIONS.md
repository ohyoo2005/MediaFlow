# 运维

## 应用包与数据
| 系统 | 数据目录 |
|---|---|
| Windows | `%LOCALAPPDATA%\MediaFlow\data` |
| macOS | `~/Library/Application Support/MediaFlow/data` |
| Linux | `~/.local/share/mediaflow/data`（或 `$XDG_DATA_HOME`） |

- 首次启动会从旧版位置（jar 旁的 `data/`、`~/.mediaflow/data`）复制数据，旧数据保留。
- 可选配置文件放在数据目录旁的 `config/mediaflow.yml`。
- 默认端口 8080，被占用时改用下一个空闲端口并记住（`data/port`）。
- 开机自启在向导或“设置”里开关，只对当前用户生效；Linux 需要图形会话，服务器请用下面的 systemd。
- 卸载：关闭自启，删除程序目录；要清除数据再删除数据目录。

## 备份与恢复
- 界面配置与设置每次覆盖前备份到 `data/backups/`（各保留 10 份）。
- 从旧版本迁移时不删除任何文件：旧数据原样保留；新目录里原有的文件会并入，原目录改名为 `data.previous-序号`，确认无用后可手工删除。
- 主文件损坏时自动用最近的可读备份恢复，页面会提示；都损坏时按空配置运行（默认拒绝），原文件保留。
- “设置 → 导出配置”得到授权、来源、频道的 JSON；上传的列表文件在 `data/imports/`。完整备份请复制整个数据目录。

## 服务器
- 配置：`config/mediaflow.yml`，修改后重启。不要提交到 git。
- 界面“设置”保存在 `data/settings.properties`（含 DNS 密钥，仅属主可读），立即生效；文件损坏时按默认值启动。
- 抓取代理只用于订阅源与节目单，内网授权地址直连；经代理时公网域名由代理解析。代理不可达时记为来源失败并使用缓存。
- “来源”页显示每个来源的连续失败次数、最近成功时间与原因，只提示、不停用。
- 定时：默认每 6 小时，可在界面修改；也可在配置里设 `refresh-cron: "0 0 4 * * *"`（六段，含秒）。单次上限 `refresh-timeout`。
- 取消刷新：`curl -X DELETE -H "Authorization: Bearer $TOKEN" http://127.0.0.1:8080/api/v1/refresh`
- `historyAvailable=false`：历史库不可写或版本更新于程序，播放不受影响；检查磁盘与权限后重启。
- jar 方式常驻（Linux systemd）：
  ```ini
  [Service]
  User=mediaflow
  WorkingDirectory=/opt/mediaflow
  ExecStart=/usr/bin/java -XX:+ExitOnOutOfMemoryError -jar /opt/mediaflow/mediaflow.jar
  Restart=on-failure
  [Install]
  WantedBy=multi-user.target
  ```
- 界面添加的内容在 `data/managed.tsv` 与 `data/managed-extra.tsv`，审计在 `data/audit.log`（超过 1 MB 轮换一份）。备份数据目录即可带走。
- 令牌失败 10 次/分钟后该地址收到 429，一分钟后自动解除。
- 界面提示配置已损坏且无可用备份时：原文件在 `managed.tsv.damaged`，当前只用配置文件。
- 在反向代理后面时，限流和审计看到的是代理地址。
- 一个数据目录只能运行一个实例（`data/instance.lock`）。
- Docker 数据卷 `/app/data` 含界面配置、令牌与历史，请备份，不要随意删除。
- 管理密码：首次启动生成初始密码（`data/admin-token`），登录后必须先改成自己的，改之前管理接口返回 428。之后只保存哈希（`data/admin-password`），初始密码文件删除。忘记时：托盘菜单“重置管理密码”；服务器或 Docker 删除 `data/admin-password` 后重启，会生成新的初始密码。配置了 `admin-token` 则以配置为准，不强制修改。
- 列表规模：频道、来源、授权各最多 5000。几千条线路的首次测速需要较长时间，已测完的频道会先发布；一次刷新超过 `refresh-timeout`（默认 2 小时）会放弃本次结果。
- 检测并发：`concurrency`（默认 16）、`per-host`（默认 2）只影响定时刷新。
- 手动刷新（宿主机，需配置 admin-token）：
  `curl -X POST -H "Authorization: Bearer $TOKEN" http://127.0.0.1:8080/api/v1/refresh`
- 指标：`mediaflow_streams_published`、`mediaflow_refresh_seconds{outcome}`、`mediaflow_candidates_rejected_total{reason}`。
  建议告警：发布数为 0，或 `outcome="failure"` 增加。
- 网络：默认仅限家庭局域网；远程访问优先用 VPN。确需公网开放时必须启用 HTTPS，并设置 `admin-token` 与 `playlist-token`。
- 升级与回退见[下文](#升级与回退)。

## HTTPS

### 从 M6 升级（不兼容变更）
公网授权（非 `lan: true`）下的 `http://` 来源、节目单与直播地址现在一律拒绝，概览页“拦截原因”显示“公网地址未使用 HTTPS”。请改用 HTTPS 地址；确实只能用 HTTP 时可设 `mediaflow.require-https: false`（全局生效，不建议）。

### 前提
Let's Encrypt 只给公网域名签发证书，需要一个解析到你家的域名。内网 IP 与 `.local` 名称签不了。

### 方式 A：内置 ACME（jar，推荐）
在界面“设置”里打开 HTTPS，填域名、邮箱并同意服务条款。
| 验证方式 | 需要 | 适用 |
|---|---|---|
| HTTP-01 | 公网 80 端口能到达本机 | 有公网 80 端口 |
| DNS-01 | 阿里云 AccessKey 或 Cloudflare API Token（只给该域名的解析权限） | 80/443 不通的家庭宽带 |

- 证书与账户在 `data/acme/`。每小时检查一次，按签发方建议时间（ARI）续期，拿不到时在有效期约三分之二处续期；失败按 1 小时起、最长 12 小时退避，旧证书继续使用，原因显示在设置页。换证不需重启。
- 路由器需把公网端口转发到本机的 8443（HTTP-01 另需 80）。Linux 非 root 账号监听 80 需要授权（如 systemd 的 `AmbientCapabilities=CAP_NET_BIND_SERVICE`）。
- 证书生效后，非本机的 HTTP 请求返回 308 到 `https://域名:8443`。家里设备按内网 IP 访问也会跳转，因此路由器需支持回环访问，或在内网 DNS 把域名指向本机。本机 `localhost` 始终可用 HTTP。不想跳转时设 `mediaflow.redirect-http: false`。
- 可调项：`https-port`、`challenge-port`、`redirect-http`、`acme-directory`（调试时可指向 Let's Encrypt staging：`acme://letsencrypt.org/staging`）、`dns-propagation`。

### 方式 B：Caddy（Docker）
```bash
MEDIAFLOW_DOMAIN=tv.example.org docker compose -f compose.yml -f compose.tls.yml up -d --build
```
- 需要公网能访问 80 或 443 端口；Caddy 自动签发、续期并把 HTTP 跳转到 HTTPS。
- 配置 `admin-token`（所有请求都经代理到达）和 `public-url: https://tv.example.org`。
- 不要删除 `caddy-data` 卷，反复重新签发会撞上 Let's Encrypt 的限额。
- 不要同时打开界面里的 HTTPS。

### 方式 C：外部 ACME 客户端 + `tls` profile
使用其他 DNS 服务商时，用 lego、acme.sh 或 certbot 签发。
```bash
export MEDIAFLOW_TLS_CERTIFICATE=/etc/mediaflow/tls/fullchain.pem
export MEDIAFLOW_TLS_KEY=/etc/mediaflow/tls/privkey.pem
java -jar mediaflow.jar --spring.profiles.active=tls   # https://<域名>:8443
```
- 让客户端的续期钩子把新文件**复制**到上述固定路径（运行账号可读，私钥不要给其他人读），服务约 10 秒后自动换用。
- 续期任务至少每天运行一次，让客户端按 ARI 或有效期比例决定何时续，不要写死天数。
- Docker 使用此方式时：挂载证书目录、设置上述两个变量和 `SPRING_PROFILES_ACTIVE=tls`，映射 8443。

### 证书有效期政策（2026-12-30 查阅 letsencrypt.org，请以官网为准）
- 默认有效期：现行 90 天；2027-02-10 起 64 天；2028-02-16 起 45 天。
- 续期时机应按有效期比例（约三分之二处）或 ARI，而不是固定天数。
- 本服务在剩余有效期不足 1/4、已过期或文件读不了时告警：日志、概览页“TLS 证书”、指标 `mediaflow_tls_certificate_expiry_seconds`。适用于方式 A、C；方式 B 请看 Caddy 日志并从外部监控到期时间。

### 老旧设备
Android 7.1.1 之前的系统（部分旧电视与盒子）默认不信任 Let's Encrypt 的根证书，HTTPS 播放会失败。请先用实际设备验证。

## 转流（RTSP / RTMP）
- 默认只转封装（`restream-video: copy`）。旧设备放不了时设 `restream-video: h264`（占 CPU），可配 `restream-max-height: 720`。
- 进程退出或 20 秒无输出会停止，按 5 秒起、最长 60 秒的间隔在下次请求时重试；原因见概览页“实时转流”。

## 设备接入与自检
- `data/devices.txt`（设备记录与“仅限已配对设备”开关）、`data/devices-restricted.txt`（限定分组的设备）、`data/device.key`（签名密钥）随数据目录一起备份。
- 记录文件损坏时：原文件另存为同名 `.damaged`，读不出的设备视为吊销，并暂停匿名访问；在本机管理页面核对后关闭开关。
- 把自己挡在外面时：本机访问不受开关限制；或删除 `devices.txt` 后重启。
- 反向代理须传递客户端地址与协议（`compose.cloud.yml` 已设置），否则限速会按代理地址合并计算。不要在代理开启含完整路径的访问日志：路径里有设备链接。
- 监控：用“只读监控”设备轮询 `/api/v1/health/report`。

## 升级与回退
**升级**：停掉服务，换上新程序，启动。数据目录不用动。
| 方式 | 操作 |
|---|---|
| 应用包 | 退出程序，用新版本替换程序目录 |
| jar | 替换 `mediaflow.jar` 后重启 |
| Docker（源码） | `git pull && docker compose up -d --build` |
| Docker（镜像） | 设置 `MEDIAFLOW_IMAGE=<镜像:版本>` 后 `docker compose pull && docker compose up -d` |

建议保留旧的 jar、程序目录或镜像标签，回退时要用。

**回退**：按同样方法换回旧程序即可，可退到 M12 及以后的版本。旧版本里：
- 频道、来源、授权、设备照常可用；
- “自动收录”开关和忽略名单不起作用，升回新版本后还在（在旧版本里做的改动可能被升回后的记录覆盖：被删的名称仍不会自动收回，开着的自动收录仍然开着）；
- 限定了分组的设备**链接暂时无效**（不会变成全部可看），升回后恢复。要撤销这类设备请在新版本里操作。

**万一数据出问题**：每次换版本启动前，数据会先复制到 `data/upgrade-backups/<时间>/`（保留 3 份，含密钥，按密钥保管；退回 M12、M13 后再换回同一个新版本时不会重新复制，它们不记录版本）。停止服务，把其中的文件复制回 `data/`，并删除 `data/` 里有、而副本里没有的 `managed-extra.tsv`、`devices-restricted.txt`，再启动旧版本。副本之后做的改动会丢失。概览页提示“升级前的数据副本没有做成”时，检查磁盘和权限后重启。

**版本说明**
- 升级前已有的来源保持原样（不自动收录）；需要的话在“来源”页点“开关自动收录”。
- `/api/v1/import/check` 自 M13 起移除；脚本改为写入带 `"follow": true` 的来源后调用 `POST /api/v1/refresh`。
- 从 M10 及更早升级：原来自动生成的令牌视为初始密码，首次登录要求改掉；用它写脚本的，请改用新密码或在配置里固定 `admin-token`。
- 从 M6 及更早升级另见下文 HTTPS 一节的不兼容变更。

## 日志与磁盘
- 审计日志 `data/audit.log`（加密，约 2 MB 上限）。应用包与双击运行另有 `data/mediaflow.log`（加密，总量 40 MB 上限）。
- 读取：管理页面“下载运行日志”；启动失败时以参数 `--export-log` 运行，得到明文副本 `data/mediaflow-export.log`，看完删除。
- 服务器与 Docker 只输出到控制台，由 systemd 或容器日志限额管理。
- 磁盘剩余不足 512 MB 时不再启动新的推流与转码，不足 500 MB 时概览页提示。
