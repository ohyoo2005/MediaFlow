# Changelog

## [Unreleased]
### Changed
- **不兼容**：公网授权下的 HTTP 地址默认拒绝（`mediaflow.require-https`）
- 管理界面改版：分页、自适应、深色模式
- `POST /api/v1/refresh` 返回 `{"runId": n}`
- 指标 `mediaflow.refresh` 的 `outcome` 改为任务状态名（success、degraded、failed、cancelled）
### Fixed
- 来源地址变更后不再使用旧地址的缓存
- 一份损坏的节目单会使整次合并失败
- 数据文件损坏导致无法启动；单个来源故障导致频道消失；故障时健康历史被清空
### Added
- HTTPS：`tls` profile（证书热加载、到期告警）、Caddy compose 覆盖文件、HSTS
- RTMP 输入、可选 H.264 转码、推流看门狗与退避、`/api/v1/restreams`
- 管理界面与 `/api/v1/config`、`/api/v1/audit`、OpenAPI 文档、令牌尝试限流
- 台标与 tvg-id、`/epg.xml.gz`、节目单时移与落盘、未匹配频道报告、`?ip=4|6`
- 分辨率/编码识别与过滤、按分辨率限速、可配置排序、quick 模式、置顶、来源 User-Agent
- 支持 `java -jar` 直接运行（Linux/Windows/macOS 端到端验证）；数据目录锁
- 频道模板文件、别名文件与正则别名
- 过滤占位/广告循环流
- 任务历史（SQLite）、进度、取消、超时、cron 定时、来源内容缓存
- 默认拒绝的授权过滤、直播源测速排序、M3U/TXT/EPG 输出、RTSP 转 HLS
- 管理与播放令牌、Prometheus 指标、CI/CD 与容器发布
