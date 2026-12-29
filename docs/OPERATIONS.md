# 运维

- 配置：`config/mediaflow.yml`，修改后重启。不要提交到 git。
- 数据：`/app/data`（快照与健康记录），备份该目录即可；删除后下次刷新重建。
- 手动刷新（宿主机，需配置 admin-token）：
  `curl -X POST -H "Authorization: Bearer $TOKEN" http://127.0.0.1:8080/api/v1/refresh`
- 指标：`mediaflow_streams_published`、`mediaflow_refresh_seconds{outcome}`、`mediaflow_candidates_rejected_total{reason}`。
  建议告警：发布数为 0，或 `outcome="failure"` 增加。
- 网络：仅限家庭局域网，不要做公网端口映射；远程访问请用 VPN。
- 升级：`docker compose pull && docker compose up -d`。回滚时指定旧版本标签。
