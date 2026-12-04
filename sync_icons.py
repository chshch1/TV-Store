#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
从 taksssss/tv 补齐 tvlogo/ 里缺的台标：已有同名文件一律保留，不覆盖。

数据源：https://raw.githubusercontent.com/taksssss/tv/main/iconList_default.json
        （该仓库每天重建这份“频道名 → 图标 URL”的全量表）

规则：
    1) tvlogo/ 已有同名（忽略大小写、空格、- _）→ 跳过，保留本地原图
    2) 缺失的才下载，校验 PNG 头，写进 tvlogo/
    3) 文件名含路径分隔符或非法长度的跳过，日志里会列出来

在 TV-Store 自己的 Actions 里跑，用本仓 GITHUB_TOKEN 提交，不需要跨仓权限。

用法：
    python3 sync_icons.py            # 补齐
    python3 sync_icons.py --dry-run  # 只看差多少，不下载
"""
import argparse
import concurrent.futures
import io
import json
import os
import sys
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
ICON_DIR = os.path.join(HERE, "tvlogo")
LIST_URL = "https://raw.githubusercontent.com/taksssss/tv/main/iconList_default.json"
BASE = "https://gcore.jsdelivr.net/gh/taksssss/tv/icon/"
PNG_MAGIC = b"\x89PNG\r\n\x1a\n"
UA = "Mozilla/5.0 (compatible; TV-Store-icon-sync)"


def norm(s):
    return s.replace(" ", "").replace("-", "").replace("_", "").lower()


def fetch(url, timeout=60):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def load_list():
    raw = fetch(LIST_URL)
    return json.loads(raw.decode("utf-8-sig"))


def existing():
    if not os.path.isdir(ICON_DIR):
        os.makedirs(ICON_DIR)
        return set(), set()
    files = [f[:-4] for f in os.listdir(ICON_DIR) if f.lower().endswith(".png")]
    return set(files), {norm(f) for f in files}


def safe(name):
    if not name or len(name) > 120:
        return False
    return not any(c in name for c in "/\\\x00") and name not in (".", "..")


def download(item):
    name, url = item
    try:
        data = fetch(url, timeout=30)
    except Exception as e:
        return name, "err:" + str(e)[:50]
    if not data.startswith(PNG_MAGIC):
        return name, "not-png"
    try:
        with io.open(os.path.join(ICON_DIR, name + ".png"), "wb") as f:
            f.write(data)
    except Exception as e:
        return name, "write:" + str(e)[:40]
    return name, "ok"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--workers", type=int, default=8)
    args = ap.parse_args()

    data = load_list()
    have, haven = existing()
    print("上游清单 %d 条 | tvlogo 现有 %d 个" % (len(data), len(have)))

    todo, bad = [], []
    for name, url in data.items():
        if norm(name) in haven:
            continue
        if not safe(name):
            bad.append(name)
            continue
        todo.append((name, url or (BASE + urllib.parse.quote(name + ".png"))))

    print("待补 %d 个 | 文件名非法跳过 %d 个" % (len(todo), len(bad)))
    for n in bad[:10]:
        print("   跳过非法名:", n)
    if args.dry_run or not todo:
        return

    ok = fail = 0
    fails = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as ex:
        for name, st in ex.map(download, todo):
            if st == "ok":
                ok += 1
            else:
                fail += 1
                fails.append((name, st))
    print("新增 %d 个 | 失败 %d 个" % (ok, fail))
    for n, st in fails[:15]:
        print("   失败:", n, st)
    if fail > 20:
        print("::warning::失败 %d 个，上游 CDN 可能限流" % fail)

    total = len([f for f in os.listdir(ICON_DIR) if f.lower().endswith(".png")])
    print("tvlogo 现在共 %d 个" % total)


if __name__ == "__main__":
    main()
