#!/bin/sh
set -eu
append_line() {
  printf '%s %s\n' "$1" "$(date -u +%FT%TZ)" >> artifacts/fs9-smoke/append.log
}
mkdir -p artifacts/fs9-smoke
printf 'a %s\n' "$(date -u +%FT%TZ)" >> artifacts/fs9-smoke/append.log
printf 'b %s\n' "$(date -u +%FT%TZ)" >> artifacts/fs9-smoke/append.log
ln -sfn append.log artifacts/fs9-smoke/latest
printf 'v1' > artifacts/fs9-smoke/notes.txt
: > artifacts/fs9-smoke/notes.txt
printf 'v2' > artifacts/fs9-smoke/notes.txt
ls -l artifacts/fs9-smoke
readlink artifacts/fs9-smoke/latest
cat artifacts/fs9-smoke/append.log
stat -c '%a %n' tools/fs9_mount_smoke.sh
