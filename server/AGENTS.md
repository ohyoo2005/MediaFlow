# server 模块

Spring Boot 适配层：配置绑定与校验、鉴权、定时任务、接口、指标、HTTPS、桌面启动。业务规则放在 `core`。覆盖率门槛 50%。

## 规则
- 任何读写数据目录的 Bean 都要 `@DependsOn("dataDirectoryLock")`：升级前快照在那里完成。
- 新增任何返回频道、台标或播放内容的接口，都要经 `DeviceLink.allows` 按设备分组过滤。
- 设备链接由 `DeviceFilter` 处理（`/sub/{ticket}` 计入 context path）：生成给播放器的地址必须带 `request.getContextPath()`，且经链接时不得带静态播放令牌或源地址。
- `/api/**` 与 `/actuator/**`（健康检查除外）需要管理令牌，凭据判断统一用 `AdminCredential`，不要直接读配置项。
- 新增或修改接口要同步 `static/openapi.yaml`（有测试核对）。
- 配置项在 `MediaFlowProperties` 启动时校验，错误信息要指出字段。
- 网页：原生 HTML/CSS/JavaScript，无构建步骤；见 `AccessFilter` 中的 CSP。
  - `static/admin/`：管理页面与首次向导（`labels.js`、`app.js`、`devices.js`、`wizard.js` 共享全局作用域；记录按英文存储，中文只在 `labels.js` 里做）
  - `static/player/`：改编自 IPTV Studio Pro，保留其许可声明；只播放本服务的频道；`hls.min.js` 原样引入
- 端到端行为由 `ci/smoke_jar.py`、`ci/ui_test.py` 验证，改启动方式或页面时同步更新。
