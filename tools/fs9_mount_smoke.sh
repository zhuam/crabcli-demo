#!/usr/bin/env bash
# fs9 mount smoke test: append, symlink, truncate, and stat behavior.
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

out_dir="artifacts/fs9-smoke"
log_file="$out_dir/append.log"
notes_file="$out_dir/notes.txt"
link_path="$out_dir/latest"

mkdir -p "$out_dir"

# Two separate append writes with timestamps.
printf '%s first append\n' "$(date -u '+%Y-%m-%dT%H:%M:%SZ')" >> "$log_file"
printf '%s second append\n' "$(date -u '+%Y-%m-%dT%H:%M:%SZ')" >> "$log_file"

# Symlink latest -> append.log (recreate if present).
rm -f "$link_path"
ln -s append.log "$link_path"

# Write v1, truncate to zero, then write v2.
printf 'v1\n' > "$notes_file"
truncate -s 0 "$notes_file"
printf 'v2\n' > "$notes_file"

echo "== ls -l $out_dir =="
ls -l "$out_dir"
echo "== readlink $link_path =="
readlink "$link_path"
echo "== cat $log_file =="
cat "$log_file"
echo "== stat tools/fs9_mount_smoke.sh =="
stat -c '%a %n' tools/fs9_mount_smoke.sh
