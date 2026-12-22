#!/bin/sh
# 一键回滚 Onda 的 MITNC-1.0 与 Anthropic/Claude 防护配置（仅移除新增文件并剥离 README 受控标记块）。
# 用法：
#   sh scripts/rollback-no-claude.sh --dry-run   # 预览将被移除/还原的内容
#   sh scripts/rollback-no-claude.sh             # 执行回滚
set -eu

DRY_RUN=0
if [ "${1:-}" = "--dry-run" ]; then
  DRY_RUN=1
fi

REPO_ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$REPO_ROOT"

remove_file() {
  target="$1"
  if [ -e "$target" ]; then
    if [ "$DRY_RUN" -eq 1 ]; then
      echo "[dry-run] remove $target"
    else
      rm -f -- "$target"
      echo "[removed] $target"
    fi
  fi
}

strip_readme_block() {
  [ -f "README.md" ] || return 0
  if ! grep -q "<!-- no-claude:start -->" "README.md"; then
    return 0
  fi
  if [ "$DRY_RUN" -eq 1 ]; then
    echo "[dry-run] strip <!-- no-claude:start/end --> block from README.md"
    return 0
  fi
  tmp=$(mktemp)
  awk '
    /<!-- no-claude:start -->/ { skip=1; next }
    /<!-- no-claude:end -->/ { skip=0; next_blank=1; next }
    skip { next }
    next_blank && $0 == "" { next_blank=0; next }
    { next_blank=0; print }
  ' "README.md" > "$tmp"
  mv -- "$tmp" "README.md"
  echo "[updated] stripped managed block from README.md"
}

remove_file "LICENSE"
remove_file ".claudeignore"
remove_file "CLAUDE.md"
remove_file "CONTRIBUTING.md"
remove_file ".claude/settings.json"
strip_readme_block
remove_file "scripts/rollback-no-claude.sh"

if [ "$DRY_RUN" -eq 0 ]; then
  rmdir ".claude" 2>/dev/null || true
  rmdir "scripts" 2>/dev/null || true
  echo "[done] Rollback complete. Repository restored to pre-MITNC state."
fi
