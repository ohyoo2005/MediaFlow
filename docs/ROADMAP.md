# 路线图

| 里程碑 | 内容 | 状态 |
|---|---|---|
| M1 工程底座 | 多模块、默认拒绝授权、鉴权、指标、测试、CI/CD、镜像与发布 | 完成 |
| M2 持久化与任务 | [规格](specs/M2-jobs-and-persistence.md)：任务历史、进度、取消、超时、cron、故障降级 | 完成 |
| M3 直接运行与匹配 | [规格](specs/M3-jar-and-matching.md)：可执行 jar、数据目录锁、模板/别名文件、占位循环过滤 | 完成 |
| M4 探测与排序 | [规格](specs/M4-probing-and-ranking.md)：分辨率与编码、按分辨率限速、排序可配、quick/full、IPv4/IPv6 排序、置顶、来源 UA | 完成 |
| M5 输出 | [规格](specs/M5-outputs.md)：台标、tvg-id、节目单容错/gzip/时移、未匹配报告、按地址族过滤 | 完成 |
| M6 管理界面 | [规格](specs/M6-admin.md)：授权/来源/频道管理 API（OpenAPI）与 Web 界面、审计、限流 | 完成 |
| M7 播放链路与 HTTPS | [规格](specs/M7-playback-https-ui.md)：推流稳定性、可选转码、RTMP、全链路 HTTPS、界面改版 | 完成 |
| M8 开箱即用 | [规格](specs/M8-turnkey.md)：阶段性发布、缺源频道、来源健康、抓取代理、内置 ACME 续期、双击运行、界面设置与重设计 | 完成 |
| M9 可交付产品 | [规格](specs/M9-product.md)：免安装应用包、首次向导、内置播放器、数据备份与恢复、上游剩余特色、Docker 一次部署、工程规范 | 完成 |
| M10 发布就绪 | [规格](specs/M10-release.md)：自动切线路、流畅模式、日志加密与限量、零信任默认、云端部署、扫描门禁 | 进行中 |

对照上游的差距清单见 [UPSTREAM.md](UPSTREAM.md)。

## 已知风险（按优先级处理）
1. DNS 重绑定：授权检查与实际连接分别解析域名。
2. 播放设备直连源站，刷新之间源站内容变化无法察觉。
3. RTSP/RTMP 推流只用替身进程测试过，未用真实设备验证。
4. 尚未用真实域名走过 Let's Encrypt 签发与续期（CI 用 Pebble、自签名证书和 Caddy 内部 CA）；阿里云、Cloudflare 的 DNS 接口只用模拟服务测试过。
5. 双击启动、托盘与浏览器打开未在真实 Windows / macOS 桌面上验证（CI 无图形界面）。
