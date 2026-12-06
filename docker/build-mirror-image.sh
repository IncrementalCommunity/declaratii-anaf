#!/usr/bin/env bash
# Builds the mirror data image from lib/.
#
#   docker/build-mirror-image.sh <image:tag> [previous image]
#
# With a previous image, only files whose sha256 differs from the previous image's catalog.json (and the new
# catalog.json) go in, as one layer on top of it, so a weekly update pushes megabytes, not gigabytes. Without one, or
# once the previous image has 100 layers, the whole mirror is built from scratch.
set -euo pipefail
image=$1
previous=${2:-}
root=$(cd "$(dirname "$0")/.." && pwd)
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT

base=scratch
if [[ -n "$previous" ]] && docker pull -q "$previous" >/dev/null 2>&1; then
  layers=$(docker image inspect -f '{{len .RootFS.Layers}}' "$previous")
  if (( layers < 100 )); then
    base=$previous
    cid=$(docker create "$previous" /none)
    docker cp "$cid:/anaf/catalog.json" "$stage/previous-catalog.json"
    docker rm "$cid" >/dev/null
  fi
fi

python3 - "$root/lib" "$stage" "$base" <<'PY'
import json, os, sys
lib, stage, base = sys.argv[1:4]
cur = json.load(open(os.path.join(lib, "catalog.json")))
def files(cat):
    out = {}
    for f in cat["files"]:
        if f.get("sha256"):
            out[f["path"]] = f["sha256"]
        for h in f.get("history", []):
            out[h["path"]] = h["sha256"]
    return out
now = files(cur)
if base != "scratch":
    before = files(json.load(open(os.path.join(stage, "previous-catalog.json"))))
    paths = [p for p, s in now.items() if before.get(p) != s]
    os.remove(os.path.join(stage, "previous-catalog.json"))
else:
    paths = list(now)
ctx = os.path.join(stage, "ctx")
for p in paths + ["catalog.json"]:
    src = os.path.join(lib, p)
    if not os.path.isfile(src):
        continue
    dst = os.path.join(ctx, p)
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    try:
        os.link(src, dst)
    except OSError:
        import shutil; shutil.copy2(src, dst)
print(f"{len(paths)} files {'on top of ' + base if base != 'scratch' else 'from scratch'}")
PY

docker build -f "$root/docker/mirror.Dockerfile" --build-arg "BASE=$base" -t "$image" "$stage/ctx"
