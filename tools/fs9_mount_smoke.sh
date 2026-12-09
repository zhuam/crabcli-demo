#!/usr/bin/env bash
# fs9 mount smoke test: append / symlink / truncate / stat sanity checks.
set -euo pipefail

mkdir -p artifacts/fs9-smoke

echo "$(date -Is) fs9 smoke record #1" >> artifacts/fs9-smoke/append.log
echo "$(date -Is) fs9 smoke record #2" >> artifacts/fs9-smoke/append.log

ln -sfn append.log artifacts/fs9-smoke/latest

printf 'v1\n' > artifacts/fs9-smoke/notes.txt
truncate -s 0 artifacts/fs9-smoke/notes.txt
printf 'v2\n' > artifacts/fs9-smoke/notes.txt

echo "== ls -l artifacts/fs9-smoke =="
ls -l artifacts/fs9-smoke
echo "== readlink artifacts/fs9-smoke/latest =="
readlink artifacts/fs9-smoke/latest
echo "== cat artifacts/fs9-smoke/append.log =="
cat artifacts/fs9-smoke/append.log
echo "== stat -c '%a %n' tools/fs9_mount_smoke.sh =="
stat -c '%a %n' tools/fs9_mount_smoke.sh
