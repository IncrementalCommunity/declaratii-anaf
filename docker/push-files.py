#!/usr/bin/env python3
"""Pushes every mirrored file the registry does not have yet as a blob of an OCI artifact (oras), so the lazy
service and the GUI can fetch any file by the sha256 the catalog records:
    https://ghcr.io/v2/<repo>/blobs/sha256:<sha256>

    docker/push-files.py ghcr.io/incrementalcommunity/declaratii-anaf-files <tag>

Run from the repository root after a sync (lib/ complete), with `oras login ghcr.io` done and GHCR_TOKEN set (to
ask the registry which blobs it has). New files go into artifacts <tag>-1, <tag>-2, ... of at most 400 files; each
layer's title is the file's path under lib/. A file already pushed (same sha256) is not pushed again.
"""
import concurrent.futures
import html
import os
import re
import subprocess
import sys
import urllib.error
import urllib.request

BATCH = 400


def main():
    ref, tag = sys.argv[1], sys.argv[2]
    registry, repo = ref.split("/", 1)
    repo = repo.lower()
    token = os.environ.get("GHCR_TOKEN", "")
    catalog = open("lib/catalog.xml", encoding="utf-8").read()
    files = {}
    # the mirrored files and the earlier copies kept in lib/history
    for m in re.finditer(r'<(?:file|copy) path="([^"]*)" sha256="([0-9a-f]{64})"', catalog):
        path, sha = html.unescape(m.group(1)), m.group(2)
        if os.path.isfile(os.path.join("lib", path)):
            files.setdefault(sha, path)   # one copy of each content is enough

    # a registry token for HEAD requests: the GitHub token exchanged at the registry's token endpoint
    req = urllib.request.Request(f"https://{registry}/token?scope=repository:{repo}:pull",
                                 headers={"Authorization": "Basic " + __import__("base64").b64encode(f"x:{token}".encode()).decode()})
    try:
        bearer = __import__("json").load(urllib.request.urlopen(req)).get("token", "")
    except Exception as e:
        print(f"no registry token ({e}): pushing every file", flush=True)
        bearer = ""   # the repository does not exist yet (or cannot be asked): everything is new

    def missing(sha):
        if not bearer:
            return True
        r = urllib.request.Request(f"https://{registry}/v2/{repo}/blobs/sha256:{sha}", method="HEAD",
                                   headers={"Authorization": f"Bearer {bearer}"})
        try:
            urllib.request.urlopen(r)
            return False
        except urllib.error.HTTPError as e:
            return e.code == 404 or e.code == 401 or e.code == 403
        except Exception:
            return True

    with concurrent.futures.ThreadPoolExecutor(16) as pool:
        todo = [files[sha] for sha, gone in zip(files, pool.map(missing, files)) if gone]
    print(f"files: {len(files)} distinct, {len(todo)} not in {registry}/{repo} yet", flush=True)
    todo.sort()
    for i in range(0, len(todo), BATCH):
        batch = todo[i:i + BATCH]
        name = f"{registry}/{repo}:{tag}-{i // BATCH + 1}"
        print(f"pushing {name}: {len(batch)} files ({batch[0]} ... {batch[-1]})", flush=True)
        subprocess.run(["oras", "push", name, "--artifact-type", "application/vnd.incrementalcommunity.anaf.files",
                        "--annotation", "org.opencontainers.image.source=https://github.com/IncrementalCommunity/declaratii-anaf",
                        "--annotation", "org.opencontainers.image.description=Files of static.anaf.ro mirrored by declaratii-anaf, one blob per file (see lib/catalog.xml)",
                        *batch], cwd="lib", check=True)


if __name__ == "__main__":
    main()
