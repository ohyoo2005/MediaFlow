# Changelog

## [Unreleased]
### Added (M14)
- 可无损换回旧版本（M12 及以后）；换版本启动前自动复制数据到 `data/upgrade-backups/`
- 订阅地址带复制按钮；频道可批量删除
### Changed (M14)
- 自动收录开关、忽略名单、限定分组的设备改存旁路文件，`managed.tsv`、`devices.txt` 回到旧版本可读的格式
### Added (M13)
- 来源“自动收录”：实测可用的新频道在刷新时自动进入系统；画面所在主机未授权时提示并可一键确认
- 设备可限定只看指定分组；频道可编辑、批量移组、整组重命名
- 列表支持首页、末页、跳页和每页条数
- 网页播放器自动同步列表变化，长暂停后重新接入，线路全部失败时自动重试
### Changed (M13)
- 删除来源时同时删除只由它提供的频道
- 导入改为“确认授权后自动检测收录”，移除逐条挑选和 `/api/v1/import/check`
- 任务与审计记录以中文呈现
### Added (M12)
- 设备接入：签名、限期、可吊销的设备链接，二维码与 6 位配对码；只读监控令牌；“仅限已配对设备”开关
- 按设备限速；清单 `ETag`；`/.well-known/mediaflow.json` 与 `device.json`
- 每小时自检，概览页列出需要处理的事项
- 接入指南与可运行的客户端示例
### Changed (M12)
- **Java 包名改为 `app.mediaflow`**；`compose.yml` 默认镜像名改为本地构建的 `mediaflow:latest`（用已发布镜像时设置 `MEDIAFLOW_IMAGE`）
### Fixed (M12)
- 播放器不再把页面地址里的任意查询串拼进请求（CodeQL `js/client-side-request-forgery`）
### Added (M11)
- 导入列表后先逐频道检测可访问性，再挑选要添加的；“来源”页可随时再导入
- 可选推荐列表 Free-TV/IPTV（用户点击后才读取，不打包其数据）
- 长表格分页与搜索
### Changed (M11)
- **自动生成的管理令牌改为初始密码，首次登录必须修改**（配置文件写定的 `admin-token` 不受影响）；移除“更换管理令牌”和 `POST /api/v1/system/token`
- 频道、来源、授权上限提高到 5000；大列表下授权判断与发布不再随条数平方增长，订阅来源并行读取
- 默认测速并发 6 → 16，单次刷新时限 30 分钟 → 2 小时
- 保存来源或频道后立即刷新
- 局域网地址自动识别，取消“家中的设备”复选框
### Fixed (M11)
- Windows 托盘菜单中文乱码
### Added (M10)
- 频道级订阅（`mode=auto`）：服务端按线路健康自动切换；流畅模式 `q=smooth`
- 播放器长时间缓冲时自动换线路或降为流畅模式
- 管理令牌可在界面更换；运行日志下载与 `--export-log`；授权到期提醒
- 阿里云部署（`compose.cloud.yml`）
### Changed (M10)
- **未设置播放令牌时，公网地址访问播放列表与播放地址返回 403**
- **审计与运行日志改为加密存储**，运行日志文件有总量上限
- 生成的管理令牌不再写进日志
- 配色与图标改为松墨绿
### Fixed (M10)
- HTTP 跳转地址中请求内容无法影响主机名；磁盘将满时不再启动推流；FFmpeg 错误日志有上限
### Added (M9)
- Windows / macOS / Linux 应用包，自带 Java 与 FFmpeg
- 首次运行向导、开机自启、内置播放器（改编自 IPTV Studio Pro，MIT）与同源播放代理
- 配置自动备份与恢复、导出导入、数据迁移到用户目录
- 订阅声明的节目单地址（`source-guides`）、更新时间（`show-update-time`）、放宽速度（`relax-speed`）
- 废代码与重复代码检查、网页脚本检查、`AGENTS.md`
### Changed (M9)
- **双击运行的数据目录改为系统用户目录**（旧数据自动复制）
- **Docker 镜像首次启动生成管理令牌**：原来容器内免令牌的本机调用现在需要令牌
- 新图标；`/hls/` 由播放接口提供
### Fixed (M9)
- 旧数据迁移不再删除新目录里已有的其它文件
- 配置与令牌先落盘再替换，断电不会留下空文件
- 中继内容只按音视频格式读取，上游无法借播放列表让 FFmpeg 访问未授权地址
- 双击运行时页面无法保存授权、来源与频道（生成的令牌未被配置接口识别）
### Added (M8)
- 双击运行：数据放在 jar 旁、首次启动生成令牌、打开浏览器、托盘菜单
- 内置 ACME：HTTP-01 与 DNS-01（阿里云、Cloudflare）、ARI、自动续期与热换证
- 界面“设置”与 `/api/v1/settings`：刷新周期、抓取代理、HTTPS
- 频道测完即发布；缺源频道与来源健康（`/api/v1/missing`、`/api/v1/sources/status`）
### Changed (M8)
- 管理界面按 Ant Design 规范重做：登录页、侧边导航、统计卡片、弹窗表单
- 证书生效后，非本机的 HTTP 请求跳转到 HTTPS（`mediaflow.redirect-http`）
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
