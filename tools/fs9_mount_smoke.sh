#!/usr/bin/env bash
# fs9 mount smoke test: append an existing file, symlink, truncate semantics.
# Run from the repository root:  bash tools/fs9_mount_smoke.sh
set -euo pipefail

mkdir -p artifacts/fs9-smoke

# Two separate appends to the same log file.
date '+%Y-%m-%dT%H:%M:%S%z epoch=%s write=1' >> artifacts/fs9-smoke/append.log
date '+%Y-%m-%dT%H:%M:%S%z epoch=%s write=2' >> artifacts/fs9-smoke/append.log

# Symlink pointing at the log file (relative target).
ln -sfn append.log artifacts/fs9-smoke/latest

# Write v1, truncate the file to 0 bytes, then write v2.
printf 'v1\n' > artifacts/fs9-smoke/notes.txt
truncate -s 0 artifacts/fs9-smoke/notes.txt
printf 'v2\n' > artifacts/fs9-smoke/notes.txt

echo '== ls -l artifacts/fs9-smoke =='
ls -l artifacts/fs9-smoke

echo '== readlink artifacts/fs9-smoke/latest =='
readlink artifacts/fs9-smoke/latest

echo '== cat artifacts/fs9-smoke/append.log =='
cat artifacts/fs9-smoke/append.log

echo "== stat -c '%a %n' tools/fs9_mount_smoke.sh =="
stat -c '%a %n' tools/fs9_mount_smoke.sh
