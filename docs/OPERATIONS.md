# 运维

- 配置：`config/mediaflow.yml`，修改后重启。不要提交到 git。
- 定时：默认每 6 小时；可设 `refresh-cron: "0 0 4 * * *"`（六段，含秒）。单次上限 `refresh-timeout`。
- 取消刷新：`curl -X DELETE -H "Authorization: Bearer $TOKEN" http://127.0.0.1:8080/api/v1/refresh`
- `historyAvailable=false`：历史库不可写或版本更新于程序，播放不受影响；检查磁盘与权限后重启。
- jar 方式常驻（Linux systemd）：
  ```ini
  [Service]
  User=mediaflow
  WorkingDirectory=/opt/mediaflow
  ExecStart=/usr/bin/java -XX:+ExitOnOutOfMemoryError -jar /opt/mediaflow/mediaflow.jar
  Restart=on-failure
  [Install]
  WantedBy=multi-user.target
  ```
- 界面添加的内容在 `data/managed.tsv`，审计在 `data/audit.log`（超过 1 MB 轮换一份）。备份数据目录即可带走。
- 令牌失败 10 次/分钟后该地址收到 429，一分钟后自动解除。
- 状态里 `managedConfig=DAMAGED`：界面配置损坏，已移到 `managed.tsv.damaged`，当前只用配置文件。
- 在反向代理后面时，限流和审计看到的是代理地址。
- 一个数据目录只能运行一个实例（`data/instance.lock`）。
- 数据：`/app/data`（历史库、快照、健康记录、来源缓存），备份该目录即可；删除后下次刷新重建。
- 手动刷新（宿主机，需配置 admin-token）：
  `curl -X POST -H "Authorization: Bearer $TOKEN" http://127.0.0.1:8080/api/v1/refresh`
- 指标：`mediaflow_streams_published`、`mediaflow_refresh_seconds{outcome}`、`mediaflow_candidates_rejected_total{reason}`。
  建议告警：发布数为 0，或 `outcome="failure"` 增加。
- 网络：仅限家庭局域网，不要做公网端口映射；远程访问请用 VPN。
- 升级：`docker compose pull && docker compose up -d`。回滚时指定旧版本标签。
