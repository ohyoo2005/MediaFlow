# M4：探测质量与排序

## 行为
- HTTP 流的分辨率与编码：只把已授权下载的样本经 stdin 交给 ffprobe（`-protocol_whitelist pipe`），ffprobe 不得自行联网或读文件。
- `min-height` / `max-height`（0 为不限）、`excluded-codecs`：只过滤**已知**的值。
- `min-speed-by-height`：取不大于流高度的最大档位阈值，否则用 `min-kilobytes-per-second`。
- `sort-by`：`success`、`resolution`、`speed`、`delay`、`ipv4`、`ipv6`；默认前三项。
- `pinned`：URL 前缀，排在最前。**不**免授权、加密与测速检查。
- `test-mode`：`full`（默认）全测；`quick` 每频道测够 `streams-per-channel` 即停，按置顶与历史成功率排队。
- `sources[].user-agent`：仅用于抓取来源列表。

## 故障矩阵
| # | 场景 | 期望 |
|---|---|---|
| P1 | 未安装 ffprobe | 流照常发布，分辨率未知；状态 `mediaInspection=false` |
| P2 | ffprobe 卡死 | 超时杀掉，按未知处理 |
| P3 | ffprobe 输出垃圾或非零退出 | 按未知处理 |
| P4 | 旧版 5 列 health.tsv | 正常加载，历史保留 |
| P5 | 置顶地址未授权 | 仍拒绝 |
| P6 | quick 模式下靠前候选失败 | 继续测后面的候选 |
| P7 | 非法 `sort-by`、高度范围颠倒、UA 含控制字符 | 启动失败并指出配置项 |

## 不做
IPv4/IPv6 分版本输出、按截图判断画面、带请求头的流。
