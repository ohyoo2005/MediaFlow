# Changelog

## [Unreleased]
### Changed
- `POST /api/v1/refresh` 返回 `{"runId": n}`
- 指标 `mediaflow.refresh` 的 `outcome` 改为任务状态名（success、degraded、failed、cancelled）
### Fixed
- 数据文件损坏导致无法启动；单个来源故障导致频道消失；故障时健康历史被清空
### Added
- 分辨率/编码识别与过滤、按分辨率限速、可配置排序、quick 模式、置顶、来源 User-Agent
- 支持 `java -jar` 直接运行（Linux/Windows/macOS 端到端验证）；数据目录锁
- 频道模板文件、别名文件与正则别名
- 过滤占位/广告循环流
- 任务历史（SQLite）、进度、取消、超时、cron 定时、来源内容缓存
- 默认拒绝的授权过滤、直播源测速排序、M3U/TXT/EPG 输出、RTSP 转 HLS
- 管理与播放令牌、Prometheus 指标、CI/CD 与容器发布
