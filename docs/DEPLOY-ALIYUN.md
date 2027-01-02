# 在阿里云上部署

对外提供服务只支持这一种方式：Docker + Caddy，全站 HTTPS。

## 开始前
- **备案**：使用中国大陆地域的服务器，域名须先完成 ICP 备案，否则 80/443 的访问会被拦截。香港及海外地域不需要。
- ECS：2 核 4 GB 起；开启流畅模式转码时建议 4 核。安装 Docker 与 Compose。
- 大陆地域直连 Docker Hub 常常失败：先在阿里云“容器镜像服务”里取得镜像加速地址，写入 `/etc/docker/daemon.json` 的 `registry-mirrors`；或在海外机器构建后用 `docker save` / `docker load` 传过来。
- 安全组：只放行 80、443；SSH（22）只对你自己的 IP 开放。不要放行 8080。
- 云解析 DNS：添加 A 记录指向 ECS 公网 IP。证书由 Caddy 自动申请和续期，不需要 AccessKey。

## 部署
```bash
git clone --branch <版本标签> <本仓库地址> mediaflow && cd mediaflow
umask 077
cat > .env <<EOF
MEDIAFLOW_DOMAIN=tv.example.org
MEDIAFLOW_ADMIN_TOKEN=$(openssl rand -hex 24)
MEDIAFLOW_PLAYLIST_TOKEN=$(openssl rand -hex 24)
EOF
docker compose -f compose.yml -f compose.tls.yml -f compose.cloud.yml up -d --build
```
打开 `https://tv.example.org/admin/`，输入 `.env` 里的管理令牌（写定在配置里的令牌不会要求修改），按向导设置。
电视上填 `https://tv.example.org/playlist.m3u?token=<播放令牌>&mode=auto`。

## 安全边界
- 应用容器不发布端口，只有 Caddy 能访问它；容器只读、无多余权限、非 root（应用）。
- 管理接口须带令牌，连续失败会被限速；播放须带播放令牌。
- `.env` 就是钥匙：权限保持 600，不要提交到仓库。更换令牌：改 `.env` 后重新执行 `up -d`。
- 使用内置 DNS-01（非本方案）时，给单独的 RAM 用户，只授予该域名的解析记录增删权限。

## 可用性与恢复
单机部署：进程崩溃和服务器重启后容器自动拉起，但**没有多机热备**。
- 备份（停应用几秒，保证历史库一致；备份里有日志密钥、令牌和证书私钥，按密钥保管），可放进每天的 crontab，并开启 ECS 自动快照：
  ```bash
  F="-f compose.yml -f compose.tls.yml -f compose.cloud.yml"
  docker compose $F stop
  for v in mediaflow-data caddy-data; do
    docker run --rm -v mediaflow_$v:/d:ro -v "$PWD":/b alpine tar czf /b/$v.tgz -C /d .
  done
  docker compose $F start
  ```
- 恢复或换机器：放回仓库目录、`.env` 和两个 `.tgz`，先 `docker compose $F create`，再执行下面命令，然后 `up -d`，最后把解析指过去：
  ```bash
  for v in mediaflow-data caddy-data; do
    docker run --rm -v mediaflow_$v:/d -v "$PWD":/b alpine tar xzf /b/$v.tgz -C /d
  done
  ```
- 升级：`git checkout <新标签>` 后重新执行（带同样的三个 `-f`）`up -d --build`；回退同理。数据兼容性与升级前副本见[运维](OPERATIONS.md#升级与回退)。
- 监控：用云监控探测 `https://tv.example.org/actuator/health`。
