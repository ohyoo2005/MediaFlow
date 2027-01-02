# core 模块

纯 Java，不依赖 Spring 或其他第三方运行时库（SQLite JDBC 除外）。测试覆盖率门槛 75%。

## 主要部件
- 授权与抓取：`AuthorizationPolicy`、`SafeFetcher`
- 流水线：`SourceParser` → `ChannelCatalog` → `Prober` → `Selection` → `Exporter`，由 `IptvEngine` 编排
- 界面配置：`ConfigService`（校验、级联删除、自动收录、分组）
- 持久化：`AtomicFiles`、`ManagedConfigStore`、`SettingsStore`、`RunStore`、`AuditLog`、`UpgradeSnapshot`
- 播放：`PlaybackProxy`（HLS 同源代理）、`Restreamer`（ffmpeg 转封装/转码）
- 接入：`DeviceRegistry`、`PairingCodes`、`RateLimiter`、`MediaAccess`；自检 `Advisor`、`AddressMemory`
- 桌面：`AppData`、`Autostart`、`BundledTools`、`Desktop`、`Importer`

## 数据格式
| 文件 | 说明 |
|---|---|
| `managed.tsv`、`devices.txt` | M12 的格式，**不要加字段或行类型**：旧版本遇到不认识的行会当作损坏 |
| `managed-extra.tsv` | 自动收录开关、忽略名单 |
| `devices-restricted.txt` | 限定分组的设备（旧版本看不到，链接即无效） |

新增持久化内容：放进旁路文件；想清楚旧版本不读它会怎样、中途断电留下什么；在 `UpgradeTest` 补测试。快照按文件自动带上数据目录顶层与 `imports/`，新增子目录要同时改 `UpgradeSnapshot`。

## 规则
- 删除来源的级联范围、忽略表和自动收录都在 `ConfigService`；引擎只上报发现（`IptvEngine.Adopter`），不直接改配置。
- 时间通过 `Clock` 注入；外部进程和网络要有超时与大小上限。
- 缓存、映射表必须有上限。
- 来自外部的路径与标识先校验格式，再拼接路径。
- 测试用 `TestOrigin` 起本地源站，不访问公网。
