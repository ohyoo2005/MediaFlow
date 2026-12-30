# 运维

- 配置：`config/mediaflow.yml`，修改后重启。不要提交到 git。
- 定时：默认每 6 小时；可设 `refresh-cron: "0 0 4 * * *"`（六段，含秒）。单次上限 `refresh-timeout`。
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
- 界面添加的内容在 `data/managed.tsv`，审计在 `data/audit.log`（超过 1 MB 轮换一份）。备份数据目录即可带走。
- 令牌失败 10 次/分钟后该地址收到 429，一分钟后自动解除。
- 状态里 `managedConfig=DAMAGED`：界面配置损坏，已移到 `managed.tsv.damaged`，当前只用配置文件。
- 在反向代理后面时，限流和审计看到的是代理地址。
- 一个数据目录只能运行一个实例（`data/instance.lock`）。
- 数据：`/app/data`（历史库、快照、健康记录、来源缓存），备份该目录即可；删除后下次刷新重建。
- 手动刷新（宿主机，需配置 admin-token）：
  `curl -X POST -H "Authorization: Bearer $TOKEN" http://127.0.0.1:8080/api/v1/refresh`
- 指标：`mediaflow_streams_published`、`mediaflow_refresh_seconds{outcome}`、`mediaflow_candidates_rejected_total{reason}`。
  建议告警：发布数为 0，或 `outcome="failure"` 增加。
- 网络：默认仅限家庭局域网；远程访问优先用 VPN。确需公网开放时必须启用 HTTPS，并设置 `admin-token` 与 `playlist-token`。
- 升级：`docker compose pull && docker compose up -d`。回滚时指定旧版本标签。

## HTTPS

### 从 M6 升级（不兼容变更）
公网授权（非 `lan: true`）下的 `http://` 来源、节目单与直播地址现在一律拒绝，概览页“拦截原因”显示“公网地址未使用 HTTPS”。请改用 HTTPS 地址；确实只能用 HTTP 时可设 `mediaflow.require-https: false`（全局生效，不建议）。

### 前提
Let's Encrypt 只给公网域名签发证书，需要一个解析到你家的域名。内网 IP 与 `.local` 名称签不了。

### 方式 A：Caddy（推荐，Docker）
```bash
MEDIAFLOW_DOMAIN=tv.example.org docker compose -f compose.yml -f compose.tls.yml up -d --build
```
- 需要公网能访问 80 或 443 端口；Caddy 自动签发、续期并把 HTTP 跳转到 HTTPS。
- 配置 `admin-token`（所有请求都经代理到达）和 `public-url: https://tv.example.org`。
- 不要删除 `caddy-data` 卷，反复重新签发会撞上 Let's Encrypt 的限额。

### 方式 B：任意 ACME 客户端 + `tls` profile（jar 或 Docker）
适合 80/443 不通（家庭宽带常见）的情况：用 lego、acme.sh 或 certbot 的 DNS-01 验证签发。
```bash
export MEDIAFLOW_TLS_CERTIFICATE=/etc/mediaflow/tls/fullchain.pem
export MEDIAFLOW_TLS_KEY=/etc/mediaflow/tls/privkey.pem
java -jar mediaflow.jar --spring.profiles.active=tls   # https://<域名>:8443
```
- 让客户端的续期钩子把新文件**复制**到上述固定路径（运行账号可读，私钥不要给其他人读），服务约 10 秒后自动换用，无需重启。
- 续期任务至少每天运行一次，让客户端自己决定何时续（支持 ARI 的客户端按签发方建议的时间续）；不要写死“每 60 天”。
- Docker 使用此方式时：挂载证书目录、设置上述两个变量和 `SPRING_PROFILES_ACTIVE=tls`，映射 8443。

### 证书有效期政策（2026-12-30 查阅 letsencrypt.org，请以官网为准）
- 默认有效期：现行 90 天；2027-02-10 起 64 天；2028-02-16 起 45 天。
- 续期时机应按有效期比例（约三分之二处）或 ARI，而不是固定天数。
- 本服务在剩余有效期不足 1/4、已过期或文件读不了时告警：日志、概览页“TLS 证书”、指标 `mediaflow_tls_certificate_expiry_seconds`。仅方式 B 有效；方式 A 请看 Caddy 日志并从外部监控到期时间。

### 老旧设备
Android 7.1.1 之前的系统（部分旧电视与盒子）默认不信任 Let's Encrypt 的根证书，HTTPS 播放会失败。请先用实际设备验证。

## 转流（RTSP / RTMP）
- 默认只转封装（`restream-video: copy`）。旧设备放不了时设 `restream-video: h264`（占 CPU），可配 `restream-max-height: 720`。
- 进程退出或 20 秒无输出会停止，按 5 秒起、最长 60 秒的间隔在下次请求时重试；原因见概览页“实时转流”。
