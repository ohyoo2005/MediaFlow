# MediaFlow

家庭直播源整理服务：从你**有权使用**的来源中筛选、测速、排序，向家中设备提供 M3U / TXT / EPG。
Java 25 LTS + Spring Boot 4.2。默认拒绝一切未登记授权依据的地址。

## 快速开始

### 双击运行（需要 Java 25+）
1. 从 [Releases](https://github.com/ohyoo2005/MediaFlow/releases) 下载 `mediaflow.jar`（首个版本发布前请自行 `mvn package`，产物在 `server/target/`），放进一个单独的可写文件夹。
2. 双击运行。首次启动会生成管理令牌、打开浏览器并自动登录；托盘菜单里可以打开页面、复制令牌、退出。再次双击只打开页面。
3. 在页面里添加授权、来源和频道；在“设置”里调整刷新周期、抓取代理与 HTTPS。

数据写在 jar 旁的 `data/`（目录不可写时改用 `~/.mediaflow/data`），日志是 `data/mediaflow.log`。
程序运行期间会定时刷新信号源、自动续期证书；关机或退出后不会执行，开机自启需自行设置。
RTSP/RTMP 转流需要 ffmpeg 与 ffprobe，HTTP 流的分辨率与编码过滤需要 ffprobe；jar 内不含它们。

### 命令行 / 服务器
```bash
mkdir -p config && cp mediaflow.example.yml config/mediaflow.yml   # 然后编辑
java -jar mediaflow.jar
```
此方式下 `config/` 与 `data/` 相对**当前目录**。管理界面在 `http://<地址>:8080/admin/`，需要在配置里设置 `admin-token`；未设置时使用 `data/admin-token`（若存在）。

### Docker
```bash
cp config/mediaflow.example.yml config/mediaflow.yml   # 然后编辑
docker compose up -d --build
```
镜像内置 FFmpeg。

### HTTPS
- **接入**：公网来源与直播地址必须是 HTTPS（`mediaflow.require-https`，默认开启）；`lan: true` 的家庭设备不受此限。证书校验不可关闭。
- **对外**：在“设置”里填域名与邮箱即可自动申请、续期 Let's Encrypt 证书（端口 8443）。HTTP-01 验证需要公网能访问 80 端口；家庭宽带通常不行，改用 DNS-01（阿里云或 Cloudflare）。证书生效后，其他设备的 HTTP 请求会跳转到 `https://域名:8443`，所以家里要能解析并访问这个域名。详见[运维](docs/OPERATIONS.md#https)。

默认不启用 HTTPS，此时 8080 端口是明文 HTTP，只适合可信的家庭内网。
不配置授权清单时播放列表为空，这是预期行为。

## 接口
| 路径 | 鉴权 |
|---|---|
| `GET /playlist.m3u`、`/playlist.txt`、`/epg.xml` | 配置了 `playlist-token` 时需 `?token=` |
| `GET /epg.xml.gz`、`/logos/{频道id}` | 同播放列表；`/playlist.*?ip=4` 或 `6` 按地址族过滤 |
| `GET /api/v1/unmatched` | 同管理接口 |
| `GET /api/v1/restreams` | 同管理接口 |
| `GET /api/v1/missing`、`/api/v1/sources/status` | 同管理接口 |
| `GET`/`PUT /api/v1/settings` | 同管理接口 |
| `GET /api/v1/status`、`GET /api/v1/runs[/{id}]`、`POST`/`DELETE /api/v1/refresh` | `Authorization: Bearer <admin-token>`；未配置时仅本机 |
| `GET /actuator/health` | 无 |
| `GET /actuator/prometheus`、`/actuator/info` | 同管理接口 |

## 开发
`mvn verify`（编译告警即失败，含覆盖率门槛）。流程见 [CONTRIBUTING.md](CONTRIBUTING.md)。

文档：[架构](docs/ARCHITECTURE.md) · [运维](docs/OPERATIONS.md) · [路线图](docs/ROADMAP.md) · [安全](SECURITY.md)
