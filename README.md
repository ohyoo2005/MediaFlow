# MediaFlow

家庭直播源整理服务：从你**有权使用**的来源中筛选、测速、排序，向家中设备提供 M3U / TXT / EPG。
Java 25 LTS + Spring Boot 4.2。默认拒绝一切未登记授权依据的地址。

## 快速开始

### 直接运行 jar（需要 Java 25+）
从 [Releases](https://github.com/ohyoo2005/MediaFlow/releases) 下载 `mediaflow.jar`（首个版本发布前请自行 `mvn package`，产物在 `server/target/`）：
```bash
mkdir -p config && cp mediaflow.example.yml config/mediaflow.yml   # 然后编辑
java -jar mediaflow.jar
```
`config/` 与 `data/` 相对**当前目录**，请固定在同一目录启动。RTSP/RTMP 源需要 ffmpeg/ffprobe；HTTP 流的分辨率与编码过滤需要 ffprobe（缺少时照常发布，状态里 `mediaInspection=false`）。Docker 镜像已内置。

### Docker
```bash
cp config/mediaflow.example.yml config/mediaflow.yml   # 然后编辑
docker compose up -d --build
```
### 管理界面
在配置文件里设置 `admin-token`，然后打开 `http://<地址>:8080/admin/`。界面上可添加授权、来源和频道，保存后立即生效。接口说明见 `/openapi.yaml`。
界面分为概览、授权、来源、频道、记录五页，手机上可用，支持深色模式。

### HTTPS
- **接入**：公网来源与直播地址必须是 HTTPS（`mediaflow.require-https`，默认开启）；`lan: true` 的家庭设备不受此限。证书校验不可关闭。
- **对外**（二选一，详见[运维](docs/OPERATIONS.md#https)）：
  - Caddy 自动签发并续期 Let's Encrypt 证书：`MEDIAFLOW_DOMAIN=tv.example.org docker compose -f compose.yml -f compose.tls.yml up -d --build`
  - 已有 ACME 客户端时：`java -jar mediaflow.jar --spring.profiles.active=tls`（端口 8443，续期后热加载）

默认配置（不启用以上任一方式）仍是 8080 端口的 HTTP，只适合可信的家庭内网。

不配置授权清单时播放列表为空，这是预期行为。

## 接口
| 路径 | 鉴权 |
|---|---|
| `GET /playlist.m3u`、`/playlist.txt`、`/epg.xml` | 配置了 `playlist-token` 时需 `?token=` |
| `GET /epg.xml.gz`、`/logos/{频道id}` | 同播放列表；`/playlist.*?ip=4` 或 `6` 按地址族过滤 |
| `GET /api/v1/unmatched` | 同管理接口 |
| `GET /api/v1/restreams` | 同管理接口 |
| `GET /api/v1/status`、`GET /api/v1/runs[/{id}]`、`POST`/`DELETE /api/v1/refresh` | `Authorization: Bearer <admin-token>`；未配置时仅本机 |
| `GET /actuator/health` | 无 |
| `GET /actuator/prometheus`、`/actuator/info` | 同管理接口 |

## 开发
`mvn verify`（编译告警即失败，含覆盖率门槛）。流程见 [CONTRIBUTING.md](CONTRIBUTING.md)。

文档：[架构](docs/ARCHITECTURE.md) · [运维](docs/OPERATIONS.md) · [路线图](docs/ROADMAP.md) · [安全](SECURITY.md)
