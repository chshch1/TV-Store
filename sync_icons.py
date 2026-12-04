#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
从 taksssss/tv 补齐 tvlogo/ 里缺的台标：已有同名文件一律保留，不覆盖。

数据源：https://raw.githubusercontent.com/taksssss/tv/main/iconList_default.json
        （该仓库每天重建这份“频道名 → 图标 URL”的全量表）

规则：
    1) tvlogo/ 已有同名（忽略大小写、空格、- _）→ 跳过，保留本地原图
    2) 缺失的才下载：先 gcore.jsDelivr，失败再试 raw.githubusercontent，各自重试 2 次
    3) 文件名含路径分隔符或过长跳过
    4) 失败清单写到 sync_last.log，随台标一起提交，方便回看

在 TV-Store 自己的 Actions 里跑，用本仓 GITHUB_TOKEN 提交，不需要跨仓权限。
"""
import argparse
import concurrent.futures
import io
import json
import os
import time
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
ICON_DIR = os.path.join(HERE, "tvlogo")
LOG_FILE = os.path.join(HERE, "sync_last.log")
LIST_URL = "https://raw.githubusercontent.com/taksssss/tv/main/iconList_default.json"
CDN = "https://gcore.jsdelivr.net/gh/taksssss/tv/icon/"
RAW = "https://raw.githubusercontent.com/taksssss/tv/main/icon/"
PNG_MAGIC = b"\x89PNG\r\n\x1a\n"
UA = "Mozilla/5.0 (compatible; TV-Store-icon-sync)"


def norm(s):
    return s.replace(" ", "").replace("-", "").replace("_", "").lower()


def fetch(url, timeout=30):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def load_list():
    for attempt in range(3):
        try:
            return json.loads(fetch(LIST_URL, 60).decode("utf-8-sig"))
        except Exception as e:
            print("清单拉取失败（%d/3）: %s" % (attempt + 1, str(e)[:80]))
            time.sleep(3)
    raise SystemExit("上游清单拉不下来，本次跳过")


def existing():
    if not os.path.isdir(ICON_DIR):
        os.makedirs(ICON_DIR)
        return set()
    return {norm(f[:-4]) for f in os.listdir(ICON_DIR) if f.lower().endswith(".png")}


def safe(name):
    if not name or len(name) > 120:
        return False
    return not any(c in name for c in "/\\\x00") and name not in (".", "..")


def download(item):
    name, q = item
    for src in (CDN, RAW):
        for attempt in range(2):
            try:
                data = fetch(src + q, 25)
            except Exception as e:
                if attempt == 0:
                    time.sleep(0.4)
                    continue
                last = str(e)[:60]
                break
            if not data.startswith(PNG_MAGIC):
                last = "not-png"
                break
            try:
                with io.open(os.path.join(ICON_DIR, name + ".png"), "wb") as f:
                    f.write(data)
            except Exception as e:
                last = "write:" + str(e)[:40]
                break
            return name, "ok", len(data)
    return name, last, 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--workers", type=int, default=5)
    args = ap.parse_args()

    data = load_list()
    haven = existing()
    print("上游清单 %d 条 | tvlogo 现有 %d 个" % (len(data), len(haven)))

    todo, bad = [], []
    for name in sorted(data):
        if norm(name) in haven:
            continue
        if not safe(name):
            bad.append(name)
            continue
        todo.append((name, urllib.parse.quote(name + ".png")))

    print("待补 %d 个 | 非法名跳过 %d 个" % (len(todo), len(bad)))
    if args.dry_run:
        return
    if not todo:
        with io.open(LOG_FILE, "w", encoding="utf-8", newline="\n") as f:
            f.write("无需补齐：tvlogo 已覆盖上游 %d 条清单\n" % len(data))
        return

    ok, fail, total_bytes = 0, 0, 0
    fails = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as ex:
        for name, st, size in ex.map(download, todo):
            if st == "ok":
                ok += 1
                total_bytes += size
            else:
                fail += 1
                fails.append((name, st))

    now = len([f for f in os.listdir(ICON_DIR) if f.lower().endswith(".png")])
    lines = [
        "%s" % time.strftime("%Y-%m-%d %H:%M UTC", time.gmtime()),
        "清单 %d | 待补 %d | 新增 %d (%.1f MB) | 失败 %d | tvlogo 共 %d"
        % (len(data), len(todo), ok, total_bytes / 1048576.0, fail, now),
    ]
    for n, st in fails[:60]:
        lines.append("  失败 %s -> %s" % (n, st))
    with io.open(LOG_FILE, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
