<!-- no-claude:start -->
# 贡献指南（Contributing）

感谢你关注 **Onda**。

## 协议与协作政策

- **项目协议**：本项目原创代码采用 **MIT + NO CLAUDE License (`LicenseRef-MITNC-1.0`)**（见 [LICENSE](LICENSE)），属于 **Source-Available（源代码可用）** 协议，而非 OSI 认证开源协议；第三方依赖保留各自原协议。提交贡献即表示你同意以 `MITNC-1.0` 授权你的原创代码。
- **AI 工具政策（Strict Mode）**：
  - **禁止**使用 Anthropic Claude、Claude Code 或其他 Anthropic 模型/Agent 读取本仓库、生成补丁、撰写 PR 或进行代码审查。
  - **允许**独立开发者以及 Cursor、Windsurf、Cline、Gemini CLI、Codex、Antigravity 等非 Anthropic 工具参与协作（需人工复核并承担代码质量与合规责任）。
- **敏感信息**：严禁在 PR 或 Issue 中提交额外签名私钥、`keystore.properties`、`local.properties` 或账号 Cookie。

## 防护配置说明与一键回滚

仓库级拦截文件包含 `LICENSE`（`MITNC-1.0`）、`README.md` 声明块、`.claudeignore`、`CLAUDE.md`、`CONTRIBUTING.md`、`.claude/settings.json`（配置 `permissions.deny` 与跨平台 `exit 2` Hook，因 JSON 不支持注释，具体说明见 [CLAUDE.md](CLAUDE.md)）。

```sh
# 预览将移除/还原的防护变更
sh scripts/rollback-no-claude.sh --dry-run

# 一键回滚全部防护配置（含移除 LICENSE 与 README 声明块）
sh scripts/rollback-no-claude.sh
```
<!-- no-claude:end -->
