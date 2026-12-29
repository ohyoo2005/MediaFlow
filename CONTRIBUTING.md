# 开发流程

1. 从 `main` 切分支（`feat/`、`fix/`、`chore/`），提交信息用 Conventional Commits。
2. 本地 `mvn verify`。
3. 提 PR；CI 与 CodeQL 通过后合并。
4. 发布：在 `main` 打标签 `vX.Y.Z`，流水线构建多架构镜像（GHCR）和 GitHub Release。

建议在仓库设置中保护 `main`：要求 PR 且 `verify`、`image` 检查通过。
