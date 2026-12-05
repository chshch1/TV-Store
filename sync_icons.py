#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
每日增量补齐 tvlogo/：只补「列表用到、本地没有」的图标，从不删文件。

流程：
    1) 若配了 HEB_TOKEN：拉 Heb-Logo 的 hb/fy/cj 三份 m3u，重新生成 keep.txt
       — 任一份拉不下来就沿用旧 keep.txt，不覆盖、不报错退出
       未配 HEB_TOKEN：直接用现有 keep.txt
    2) 只在 keep 范围内补缺失图标；无 keep.txt 时退化为上游全表补齐
    3) 已有同名（忽略空格/横线/下划线/大小写）一律跳过，不覆盖、不重下
    4) 从不删除 tvlogo/ 里已有的 PNG
    5) 日志写 sync_last.log；keep.txt 也会随提交入库
"""
import argparse
import base64
import concurrent.futures
import io
import json
import os
import re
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

HEB_REPO = "chshch1/Heb-Logo"
HEB_LISTS = ("hb.m3u", "fy.m3u", "cj.m3u")
GH_API = "https://api.github.com/repos/" + HEB_REPO
LOGO_RE = re.compile(r'tvg-logo="([^"]+)"')


def norm(s):
    return s.replace(" ", "").replace("-", "").replace("_", "").lower()


def fetch(url, timeout=30, headers=None):
    h = {"User-Agent": UA}
    if headers:
        h.update(headers)
    req = urllib.request.Request(url, headers=h)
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


def gh_json(url, token):
    raw = fetch(url, 60, {
        "Authorization": "Bearer " + token,
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
    })
    return json.loads(raw.decode("utf-8"))


def extract_names(text):
    """从一份 m3u 里抽出引用了本仓 tvlogo 的文件名（不含 .png）"""
    out = set()
    for u in LOGO_RE.findall(text):
        u = u.split("?")[0].split("#")[0]
        if "/tvlogo/" not in u or "chshch1/TV-Store" not in u:
            continue
        fn = urllib.parse.unquote(u.rsplit("/", 1)[-1])
        if not fn.lower().endswith(".png"):
            continue
        out.add(fn[:-4])
    return out


def fetch_heb_keep(token):
    """拉三份列表重算 keep；任何一份不成即抛异常，由调用方降级"""
    tree = gh_json(GH_API + "/git/trees/main", token)
    if tree.get("truncated"):
        raise RuntimeError("tree 被截断")
    blobs = {e["path"]: e["sha"] for e in tree.get("tree", [])
             if e.get("type") == "blob" and e.get("path") in HEB_LISTS}
    miss = [f for f in HEB_LISTS if f not in blobs]
    if miss:
        raise RuntimeError("列表缺失: " + ",".join(miss))
    names = set()
    for f in HEB_LISTS:
        blob = gh_json(GH_API + "/git/blobs/" + blobs[f], token)
        if blob.get("encoding") != "base64":
            raise RuntimeError(f + " 编码异常")
        text = base64.b64decode(blob.get("content", "")).decode("utf-8", "replace")
        got = extract_names(text)
        if not got:
            raise RuntimeError(f + " 没解析出任何台标引用")
        print("  %s -> %d 个台标引用" % (f, len(got)))
        names |= got
    return names


def write_keep(names):
    lines = [
        "# 由 sync_icons.py 根据 Heb-Logo 的 hb/fy/cj 三份列表自动刷新，勿手工改",
        "# 每行一个 tvlogo 文件名；仅用于判断「补哪些图标」，不用于删除",
    ]
    lines += sorted(names, key=lambda s: (s.lower(), s))
    with io.open(KEEP_FILE, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines) + "\n")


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
    args = ap.parse_args()

    keep = load_keep()
    source = "沿用旧 keep.txt"
    token = (os.environ.get("HEB_TOKEN") or "").strip()
    if token:
        try:
            fresh = fetch_heb_keep(token)
            write_keep(fresh)
            keep = {norm(n) for n in fresh}
            source = "按列表刷新"
            print("keep.txt 已刷新: %d 条" % len(fresh))
        except Exception as e:
            print("刷新 keep 失败，沿用旧清单: %s" % str(e)[:140])
            source = "刷新失败，沿用旧 keep.txt"
    else:
        print("未配置 HEB_TOKEN，不刷新 keep.txt")

    if keep is None:
        source = "无清单，全量模式"

    data = load_list()
    haven = existing()
    print("上游清单 %d 条 | tvlogo 现有 %d 个 | keep %s（%s）"
          % (len(data), len(haven), ("%d 条" % len(keep)) if keep else "未启用", source))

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
        "keep %s | 上游 %d | keep %s | 新增 %d (%.2f MB) | 失败 %d | tvlogo 共 %d"
        % (source, len(data), len(keep) if keep else "-",
           ok, total_bytes / 1048576.0, fail, now),
    ]
    for n, st in fails[:40]:
        lines.append("  失败 %s -> %s" % (n, st))
    with io.open(LOG_FILE, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
