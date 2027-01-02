# MediaFlow

家庭直播源整理服务：从你**有权使用**的来源中筛选、测速、排序，向家中设备提供 M3U / TXT / EPG。
Java 25 LTS + Spring Boot 4.2。默认拒绝一切未登记授权依据的地址。

## 快速开始

### 应用包（推荐，不需要安装任何东西）
1. 从 本仓库的 Releases 页面 下载对应系统的包（已含 Java 运行时与 FFmpeg）。
2. 解压后启动：Windows 运行 `MediaFlow\MediaFlow.exe`；macOS 打开 `MediaFlow.app`（Apple 芯片）；Linux 运行 `MediaFlow/bin/MediaFlow`。
3. 第一次打开按向导完成：填写直播列表 → 确认你有权播放的主机 → 是否开机自启。之后无需再操作。

应用包没有代码签名（需要付费证书）：Windows 提示“已保护你的电脑”时选“更多信息 → 仍要运行”；macOS 在“系统设置 → 隐私与安全性”中允许打开。
尚未发布版本时，可在 CI 运行记录里下载 `package-*`，或本地执行 `python3 ci/package.py`。

- 内置播放器：`http://localhost:8080/player/`（托盘菜单“打开播放器”）。其他设备用向导最后给出的订阅地址。
- 数据保存在系统用户目录（见[运维](docs/OPERATIONS.md#应用包与数据)），升级时直接替换程序目录即可。
- 只在电脑开机且程序运行时定时更新信号源与证书。

### jar（需要 Java 25+）
`jar` 不含 Java 与 FFmpeg。双击 `mediaflow.jar` 的行为与应用包相同；没有 FFmpeg 时不做分辨率识别与 RTSP/RTMP 转流。
服务器上：
```bash
mkdir -p config && cp mediaflow.example.yml config/mediaflow.yml   # 然后编辑
java -jar mediaflow.jar
```
命令行方式下 `config/` 与 `data/` 相对**当前目录**，管理页面在 `http://<地址>:8080/admin/`。

### Docker
```bash
docker compose up -d --build
docker compose exec mediaflow cat /app/data/admin-token   # 首次启动生成的初始密码
```
打开 `http://<地址>:8080/admin/`，输入初始密码，按提示改成自己的密码，再按向导设置。配置文件 `config/mediaflow.yml` 可选。

### 云服务器
见 [在阿里云上部署](docs/DEPLOY-ALIYUN.md)。

## 首次设置
1. **设置管理密码**：自动生成的初始密码只能用来设置你自己的密码。忘记时用托盘菜单“重置管理密码”。
2. **选列表**：填地址、传文件，或点“使用推荐列表”（社区维护的 [Free-TV/IPTV](https://github.com/Free-TV/IPTV)，本项目不打包它的数据，也无法核实授权）。
3. **确认授权**：确认你有权观看并写明依据（可展开去掉个别主机）。
4. **自动检测与收录**：实测可用的频道自动收录，以后每次刷新继续复查、收录新频道，无需逐个挑选。之后可在“来源”页用“导入直播列表”添加更多。

## 日常维护
- **分组**：“频道”页可编辑单个频道、批量移到分组、整组重命名。
- **删除来源**：只由它提供的频道一并删除；删除或改名过的频道不会被自动收回（以原名手动新增即恢复）。
- **限定设备可看内容**：添加设备时勾选分组，之后可在设备列表里修改。仅对使用设备链接的访问生效，要挡住内网匿名访问须打开“仅限已配对设备”。节目单不按分组裁剪。
- **提示**：有频道无可用线路、或画面放在未授权主机上时，管理页面会提示；后者可一键确认授权。
- 网页播放器约 30 秒内同步列表变化，长暂停后自动重新接入。

## 在电视和手机上看
在播放软件里填向导最后给出的地址，加上 `mode=auto`：`http://<电脑地址>:8080/playlist.m3u?mode=auto`。
每个频道一条，线路失效时服务端自动换下一条。网速慢或设备旧时再加 `&q=smooth`（转成 480p，需要 FFmpeg，且占用电脑 CPU）。

### HTTPS
- **接入**：公网来源与直播地址必须是 HTTPS（`mediaflow.require-https`，默认开启）；`lan: true` 的家庭设备不受此限。证书校验不可关闭。
- **对外**：在“设置”里填域名与邮箱即可自动申请、续期 Let's Encrypt 证书（端口 8443）。HTTP-01 验证需要公网能访问 80 端口；家庭宽带通常不行，改用 DNS-01（阿里云或 Cloudflare）。证书生效后，其他设备的 HTTP 请求会跳转到 `https://域名:8443`，所以家里要能解析并访问这个域名。详见[运维](docs/OPERATIONS.md#https)。

默认不启用 HTTPS，此时 8080 端口是明文 HTTP，只适合可信的家庭内网。
不配置授权清单时播放列表为空，这是预期行为。

## 接入其他设备
- 家里内网：播放软件里填播放列表地址即可。
- 在外面、给客人、给应用用：管理页面“设备”→ 添加设备，扫码、复制链接，或用 6 位配对码。链接有有效期，可随时重置或吊销。
- 需要注意的事（来源失效、授权或设备到期、磁盘、证书、地址变化）会自动列在概览页顶部。
- 开发客户端或接入监控代理：见 [接入指南](docs/INTEGRATION.md)。

## 接口
完整定义见 `/openapi.yaml`。
| 路径 | 鉴权 |
|---|---|
| `/player/` | 页面公开；频道列表同播放列表 |
| `GET /api/v1/system`、`PUT /api/v1/system/autostart`、`POST /api/v1/system/password`、`/api/v1/import/preview`、`/api/v1/sources/{id}/channels`、`/api/v1/groups`、`POST /api/v1/groups/rename` | 同管理接口 |
| `GET /playlist.m3u`、`/playlist.txt`、`/epg.xml` | 配置了 `playlist-token` 时需 `?token=` |
| `GET /epg.xml.gz`、`/logos/{频道id}` | 同播放列表；`/playlist.*?ip=4` 或 `6` 按地址族过滤 |
| `GET /api/v1/unmatched` | 同管理接口 |
| `GET /api/v1/restreams` | 同管理接口 |
| `GET /api/v1/missing`、`/api/v1/sources/status` | 同管理接口 |
| `GET`/`PUT /api/v1/settings` | 同管理接口 |
| `GET /api/v1/status`、`GET /api/v1/runs[/{id}]`、`POST`/`DELETE /api/v1/refresh` | `Authorization: Bearer <admin-token>`；未配置且数据目录无令牌时仅本机 |
| `GET /actuator/health` | 无 |
| `GET /actuator/prometheus`、`/actuator/info` | 同管理接口 |

## 开发
`mvn verify`（编译告警即失败，含覆盖率、废代码与重复代码检查）；约定见 [AGENTS.md](AGENTS.md)。流程见 [CONTRIBUTING.md](CONTRIBUTING.md)。

文档：[架构](docs/ARCHITECTURE.md) · [运维](docs/OPERATIONS.md) · [路线图](docs/ROADMAP.md) · [安全](SECURITY.md)
