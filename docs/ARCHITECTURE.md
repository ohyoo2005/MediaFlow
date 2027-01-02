# 架构

## 模块
- `core`：纯 Java，无第三方运行时依赖。授权策略、受控抓取、解析、探测、健康记录、排序、导出、持久化、播放代理与转流、设备链接。
- `server`：Spring Boot。配置与校验、鉴权、定时任务、HTTP 接口、指标、内置 HTTPS 与桌面启动。

续期时机与退避在 `core`（`CertificateRenewer`），ACME 协议用 acme4j 在 `server` 实现。

依赖方向只有 `server → core`。

## 一次刷新
来源加载 → 解析 → 频道匹配 → **授权检查** → 并发探测（全局与单主机限流）→ 过滤与排序 → 原子写入快照。

## 播放
内置播放器只读 `/player/playlist.m3u`，其中地址是不可伪造的标识（`/play/{key}`）。HLS 由 `PlaybackProxy` 改写后同源转发，每个上游请求重新授权，加密流拒绝；其他 HTTP 流经本机回环地址交给 ffmpeg 转封装。

## 接入
`HttpsFilter` → `DeviceFilter`（限速、验证设备链接并把它计入 context path）→ `AccessFilter`（管理鉴权、`MediaAccess` 判定）→ 控制器。

## 升级与回退
启动时先拿数据目录锁，若程序构建变了就复制一份数据（`UpgradeSnapshot`），之后才有组件读写。主数据文件格式保持向下兼容，新内容在旁路文件（见 [core/AGENTS.md](../core/AGENTS.md#数据格式)）。

## 应用包
`ci/package.py` 用 jpackage 生成自带运行时的程序目录，FFmpeg 放在 `app/ffmpeg/`，由 `BundledTools` 查找。数据在用户目录（`AppData`），与程序分离。

## 不变量
1. 任何 HTTP 读取都经过 `SafeFetcher`，每一跳重定向重新授权。
2. 读取播放列表时再次按当前策略过滤，撤销授权立即生效。
3. 只有暂时性故障才保留上一版列表；授权类拒绝一律移除。
4. 用户录入的内容原子写入、覆盖前备份。
5. 换回旧版本不丢数据、不放宽权限。

## 与 iptv-api 的关系
借鉴其“模板频道 → 别名归并 → 测速 → 排序 → 多格式输出”的流水线、失败冻结与按需推流思路。
代码独立编写，未复制其源码或数据（原项目为 AGPL-3.0）；设计时阅读过其源码，因此不是严格的净室实现。
