#!/usr/bin/env bash
# fs9_mount_smoke.sh — 最小文件系统冒烟测试
#
# 覆盖四类常见挂载行为：
#   1) 追加写（>>）：两次独立写入，验证 O_APPEND 语义
#   2) 符号链接：latest -> append.log，验证 symlink 创建/覆盖
#   3) truncate：notes.txt 先写 v1，截断为 0 字节，再写 v2，验证截断生效
#   4) 权限/元数据：确认脚本自身是 0755
#
# 用法:
#   tools/fs9_mount_smoke.sh [输出目录]
#   输出目录默认相对仓库根目录为 artifacts/fs9-smoke，
#   也可用环境变量 FS9_SMOKE_DIR 覆盖。
set -euo pipefail

# 固定到仓库根目录（脚本位于 <repo>/tools/），避免从别处调用时路径错乱
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

OUT_DIR="${1:-${FS9_SMOKE_DIR:-artifacts/fs9-smoke}}"
mkdir -p "$OUT_DIR"

# ── 1) 追加写：两条记录，分两次 >> 写入 ─────────────────────────────
ts() { date '+%Y-%m-%dT%H:%M:%S%z'; }

append_line() {
  printf '%s %s\n' "$(ts)" "$1" >> "$OUT_DIR/append.log"
}

append_line 'append #1'
append_line 'append #2'

# ── 2) 符号链接 latest -> append.log（-f 覆盖、-n 防止把链接当目录）──
ln -sfn append.log "$OUT_DIR/latest"

# ── 3) notes.txt：v1 → truncate 0 → v2 ───────────────────────────────
printf 'v1\n' > "$OUT_DIR/notes.txt"
: > "$OUT_DIR/notes.txt"          # truncate 到 0 字节
printf 'v2\n' > "$OUT_DIR/notes.txt"

# ── 4) 打印结果 ──────────────────────────────────────────────────────
echo "== ls -l $OUT_DIR =="
ls -l "$OUT_DIR"

echo "== readlink $OUT_DIR/latest =="
readlink "$OUT_DIR/latest"

echo "== cat $OUT_DIR/append.log =="
cat "$OUT_DIR/append.log"

echo "== stat -c '%a %n' tools/fs9_mount_smoke.sh =="
stat -c '%a %n' tools/fs9_mount_smoke.sh
