#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
按 keep.txt 清单维护 tvlogo/：只保留清单里的图标，只补清单里缺的。

规则：
    1) keep.txt 存在时启用“清单模式”：
       - 删除 tvlogo/ 里不在清单的 PNG（清单外一律不要）
       - 只从 taksssss/tv 下载清单内缺的，已有同名不覆盖
    2) keep.txt 不存在时退化为“全量补齐”（保留旧行为，不会误删）
    3) 下载先试 gcore CDN，失败退到 raw.githubusercontent，各自重试 2 次
    4) 日志写 sync_last.log，随提交入库

keep.txt：每行一个文件名（可不带 .png），与三份列表实际引用的图标一致。
在 TV-Store 自己的 Actions 里跑，用本仓 GITHUB_TOKEN 提交。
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
KEEP_FILE = os.path.join(HERE, "keep.txt")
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


def load_keep():
    if not os.path.exists(KEEP_FILE):
        return None
    out = set()
    for line in io.open(KEEP_FILE, encoding="utf-8"):
        s = line.strip()
        if not s or s.startswith("#"):
            continue
        if s.lower().endswith(".png"):
            s = s[:-4]
        out.add(norm(s))
    return out or None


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
    last = "unknown"
    for src in (CDN, RAW):
        for attempt in range(2):
            try:
                data = fetch(src + q, 25)
            except Exception as e:
                last = str(e)[:60]
                if attempt == 0:
                    time.sleep(0.4)
                    continue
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
    ap.add_argument("--no-prune", action="store_true", help="不删清单外的图标")
    args = ap.parse_args()

    keep = load_keep()
    data = load_list()
    haven = existing()
    print("上游清单 %d 条 | tvlogo 现有 %d 个 | keep %s"
          % (len(data), len(haven), ("%d 条" % len(keep)) if keep else "未启用（全量模式）"))

    removed = 0
    if keep is not None and not args.no_prune:
        for f in sorted(os.listdir(ICON_DIR)):
            if not f.lower().endswith(".png"):
                continue
            if norm(f[:-4]) not in keep:
                os.remove(os.path.join(ICON_DIR, f))
                removed += 1
        print("清理掉 %d 个不在清单里的图标" % removed)
        haven = existing()

    table = {norm(k): k for k in data}
    todo, bad = [], []
    for n, name in table.items():
        if n in haven:
            continue
        if keep is not None and n not in keep:
            continue
        if not safe(name):
            bad.append(name)
            continue
        todo.append((name, urllib.parse.quote(name + ".png")))

    print("待补 %d 个 | 非法名跳过 %d 个" % (len(todo), len(bad)))
    if keep is not None:
        lack = sorted(keep - haven - set(table))
        if lack:
            print("清单内但上游没有（需手工补图）%d 个: %s" % (len(lack), " ".join(lack[:12])))

    ok = fail = total_bytes = 0
    fails = []
    if todo and not args.dry_run:
        with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as ex:
            for name, st, size in ex.map(download, todo):
                if st == "ok":
                    ok += 1
                    total_bytes += size
                else:
                    fail += 1
                    fails.append((name, st))

    now = len([f for f in os.listdir(ICON_DIR) if f.lower().endswith(".png")]) if os.path.isdir(ICON_DIR) else 0
    lines = [
        time.strftime("%Y-%m-%d %H:%M UTC", time.gmtime()),
        "模式 %s | 上游 %d | keep %s | 清理 %d | 新增 %d (%.2f MB) | 失败 %d | tvlogo 共 %d"
        % ("清单模式" if keep else "全量模式", len(data), len(keep) if keep else "-",
           removed, ok, total_bytes / 1048576.0, fail, now),
    ]
    for n, st in fails[:40]:
        lines.append("  失败 %s -> %s" % (n, st))
    with io.open(LOG_FILE, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
