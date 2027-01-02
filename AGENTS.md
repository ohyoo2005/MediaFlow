# MediaFlow：给协作者与 AI 代理的说明

家庭直播源整理服务（Java 25 LTS、Spring Boot 4.2）。按可商用标准开发，不做演示性代码。

## 不可破坏的约束
1. **默认拒绝**：没有授权依据的地址不探测、不发布、不代理。任何功能都不得绕过。
2. 读取远程地址只经过 `SafeFetcher`，每一跳重定向重新授权。
3. 用户资产不可丢：覆盖文件用 `AtomicFiles`；用户录入的内容覆盖前备份；损坏时恢复或保留原文件，绝不静默清空。
4. 故障要可见、可恢复：单个来源、频道或组件失败不能拖垮整体。
5. 页面在严格 CSP 下运行：无内联脚本与样式，不引用任何外部资源；远程名称只用 `textContent` 写入。
6. **能原样退回旧版本**：`data/` 里已有文件的格式只许旧版本读得了；新内容放旁路文件，且旧版本忽略它时只能收紧权限、不能放宽。见 [core/AGENTS.md](core/AGENTS.md#数据格式)。
7. 上游 `Guovin/iptv-api` 是 AGPL-3.0：只借鉴设计，不复制代码与数据。引入第三方代码须为兼容许可并记入 `deploy/THIRD-PARTY.txt`。

## 布局
| 目录 | 内容 |
|---|---|
| `core/` | 纯 Java 领域逻辑，见 [core/AGENTS.md](core/AGENTS.md) |
| `server/` | Spring Boot、HTTP 接口、网页，见 [server/AGENTS.md](server/AGENTS.md) |
| `ci/` | 应用包构建、端到端测试脚本、客户端示例 |
| `build/` | 静态检查规则 |
| `docs/INTEGRATION.md` | 客户端与代理的接入契约；改接入行为时同步更新它和 `ci/client_example.py` |
| `deploy/` | Caddy 配置、图标、第三方声明 |
| `docs/` | 架构、运维、路线图、各里程碑规格 |

依赖方向只有 `server → core`。

## 工作方式（SDD → TDD → 面向失败）
1. 在 `docs/specs/` 写清行为、不做什么、故障矩阵（超时、损坏、半途中断、并发、恶意输入、磁盘不可写）。
2. 先写失败的测试，再写实现；每个故障场景至少一个测试。
3. 行为变化同时更新 README、运维文档、`openapi.yaml`、配置示例与 CHANGELOG。

## 命令
```bash
mvn verify                                        # 编译(-Werror)、测试、覆盖率、PMD/CPD
sh build/lint-web.sh                              # 网页脚本检查
python3 ci/smoke_jar.py server/target/mediaflow.jar [--ui --acme]
python3 ci/package.py server/target/mediaflow.jar 0.0.0 out   # 当前系统的应用包
```

## 约定
- 提交用 Conventional Commits；分支 `feat/`、`fix/`、`chore/`；经 PR 合并，CI 全绿才合并。
- 面向用户的文字用中文；代码、注释、提交信息用英文。注释只解释原因。
- 不提交生成物、密钥、`config/mediaflow.yml`、`data/`。
