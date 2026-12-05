#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
从 Heb-Logo 同步 EPG 到 tvepg/，供公开订阅。

只同步 112114.xml：它是三份列表 tvg-id 的唯一依据（channel id 就是频道名），
其他源（51zmt / epg.pw）id 是数字，与列表对不上，同步过去也没用。

注意：读子目录必须用 git/trees?recursive=1，不递归时只返回顶层。
任何失败也写 tvepg/status.json（带 error 字段），保证可追查，不静默失败。
"""
import base64
import gzip
import io
import json
import os
import time
import traceback
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
OUT_DIR = os.path.join(HERE, "tvepg")
STATUS = os.path.join(OUT_DIR, "status.json")

HEB_REPO = "chshch1/Heb-Logo"
API = "https://api.github.com/repos/" + HEB_REPO
SRC_PATH = "epg/112114.xml"
DST_NAME = "112114.xml"
UA = "Mozilla/5.0 (compatible; TV-Store-epg-sync)"


def write_status(**kw):
    os.makedirs(OUT_DIR, exist_ok=True)
    kw["updated"] = time.strftime("%Y-%m-%d %H:%M:%S", time.localtime())
    with io.open(STATUS, "w", encoding="utf-8", newline="\n") as f:
        json.dump(kw, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print(json.dumps(kw, ensure_ascii=False))


def gh_json(url, token):
    req = urllib.request.Request(url, headers={
        "Authorization": "Bearer " + token,
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": UA,
    })
    with urllib.request.urlopen(req, timeout=120) as r:
        return json.loads(r.read().decode("utf-8"))


def main():
    token = (os.environ.get("HEB_TOKEN") or "").strip()
    if not token:
        write_status(ok=False, error="未配置 HEB_TOKEN")
        return

    try:
        # recursive=1 必须带，否否则子目录里的文件不会出现
        tree = gh_json(API + "/git/trees/main?recursive=1", token)
    except Exception as e:
        write_status(ok=False, error="取 tree 失败: %s" % str(e)[:180])
        return

    entries = tree.get("tree", [])
    shas = {e["path"]: e["sha"] for e in entries
            if e.get("type") == "blob" and e.get("path") == SRC_PATH}
    if SRC_PATH not in shas:
        epg_files = [e["path"] for e in entries
                     if e.get("type") == "blob" and e["path"].startswith("epg/")]
        write_status(ok=False, error="上游没有 %s" % SRC_PATH,
                     truncated=tree.get("truncated"),
                     entries=len(entries), upstream_epg=epg_files[:20])
        return

    try:
        blob = gh_json(API + "/git/blobs/" + shas[SRC_PATH], token)
        if blob.get("encoding") != "base64":
            write_status(ok=False, error="blob 编码异常: %s" % blob.get("encoding"))
            return
        data = base64.b64decode(blob.get("content", ""))
    except Exception as e:
        write_status(ok=False, error="取 blob 失败: %s" % str(e)[:180])
        return

    if b"<channel" not in data[:200000]:
        write_status(ok=False, error="内容不像 XMLTV，前 80 字节: %r" % data[:80])
        return

    dst = os.path.join(OUT_DIR, DST_NAME)
    old = None
    if os.path.exists(dst):
        with io.open(dst, "rb") as f:
            old = f.read()

    changed = old != data
    if changed:
        with io.open(dst, "wb") as f:
            f.write(data)
        with io.open(dst + ".gz", "wb") as f:
            f.write(gzip.compress(data, 6, mtime=0))

    write_status(ok=True, changed=changed,
                 size_mb=round(len(data) / 1048576.0, 2),
                 channels=data.count(b"<channel"),
                 source="%s/%s" % (HEB_REPO, SRC_PATH))


if __name__ == "__main__":
    try:
        main()
    except Exception:
        write_status(ok=False, error="未捕获异常: " + traceback.format_exc()[-600:])
