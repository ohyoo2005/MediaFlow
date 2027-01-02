# 开发流程

1. 从 `main` 切分支（`feat/`、`fix/`、`chore/`），提交信息用 Conventional Commits。
2. 规格先行：在 `docs/specs/` 写清行为与故障矩阵。
3. 测试先行：先提交失败的测试（`test:`），再提交实现（`feat:`/`fix:`）。每个故障场景至少一个测试。
4. 改动持久化内容时遵守 [数据格式](core/AGENTS.md#数据格式) 规则，保证能换回旧版本。
5. 本地 `mvn verify` 与 `sh build/lint-web.sh`。约束与目录说明见 [AGENTS.md](AGENTS.md)。
6. 提 PR；CI 与 CodeQL 通过后合并。
7. 发布：在 `main` 打标签 `vX.Y.Z`，流水线构建应用包、多架构镜像（GHCR）和 GitHub Release。

建议在仓库设置中保护 `main`：要求 PR 且 `verify`、`jar`、`package`、`image` 检查通过。
