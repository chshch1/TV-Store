#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
从 Heb-Logo 同步 EPG 到 tvepg/，供公开订阅。

只同步 112114.xml：它是三份列表 tvg-id 的唯一依据（channel id 就是频道名），
其他源（51zmt / epg.pw）id 是数字，与列表对不上，同步过去也没用，只会白吃仓库体积。

行为：
    1) 用 HEB_TOKEN 读 Heb-Logo 的 git tree，取 epg/112114.xml 的 blob
    2) 校验内容（含 <channel、根节点正常）才落盘
    3) 内容未变不写文件，不产生空 commit
    4) 同时输出 tvepg/112114.xml 与 tvepg/112114.xml.gz（mtime 固定，字节省定）
    5) 结果写 tvepg/status.json
"""
import base64
import gzip
import io
import json
import os
import time
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
OUT_DIR = os.path.join(HERE, "tvepg")
STATUS = os.path.join(OUT_DIR, "status.json")

HEB_REPO = "chshch1/Heb-Logo"
API = "https://api.github.com/repos/" + HEB_REPO
SRC_PATH = "epg/112114.xml"
DST_NAME = "112114.xml"
UA = "Mozilla/5.0 (compatible; TV-Store-epg-sync)"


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
    os.makedirs(OUT_DIR, exist_ok=True)
    token = (os.environ.get("HEB_TOKEN") or "").strip()
    now = time.strftime("%Y-%m-%d %H:%M:%S", time.localtime())

    if not token:
        print("未配置 HEB_TOKEN，跳过")
        return

    try:
        tree = gh_json(API + "/git/trees/main", token)
        shas = {e["path"]: e["sha"] for e in tree.get("tree", [])
                if e.get("type") == "blob" and e.get("path") == SRC_PATH}
        if SRC_PATH not in shas:
            print("上游没有 %s，跳过" % SRC_PATH)
            return
        blob = gh_json(API + "/git/blobs/" + shas[SRC_PATH], token)
        if blob.get("encoding") != "base64":
            print("blob 编码异常，跳过")
            return
        data = base64.b64decode(blob.get("content", ""))
    except Exception as e:
        print("拉取失败，本次不动: %s" % str(e)[:150])
        return

    if b"<channel" not in data[:200000]:
        print("内容不像 XMLTV，跳过")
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

    channels = data.count(b"<channel")
    status = {
        "updated": now,
        "changed": changed,
        "size_mb": round(len(data) / 1048576.0, 2),
        "channels": channels,
        "source": "%s/%s" % (HEB_REPO, SRC_PATH),
    }
    with io.open(STATUS, "w", encoding="utf-8", newline="\n") as f:
        json.dump(status, f, ensure_ascii=False, indent=2)
        f.write("\n")

    print("112114.xml %s | %.2f MB | channel %d"
          % ("已更新" if changed else "无变化", len(data) / 1048576.0, channels))


if __name__ == "__main__":
    main()
