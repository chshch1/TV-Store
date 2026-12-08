# 从上游源 m3u 抓外链台标入库：
# 只补「我们三份列表里出现、本地 tvlogo 还没有、上游源里带 tvg-logo」的频道。
# 上游对未知/长尾频道名返回 404，所以不会把占位图拉进来。
import base64
import concurrent.futures
import io
import json
import os
import urllib.parse
import urllib.request

TOKEN = (os.environ.get("HEB_TOKEN") or "").strip()
if not TOKEN:
    raise SystemExit("未配置 HEB_TOKEN，本次跳过")
HEAD = {"Authorization": "Bearer " + TOKEN, "Accept": "application/vnd.github+json"}
API = "https://api.github.com/repos/chshch1/Heb-Logo"
LIST_NAMES = ("hb.m3u", "fy.m3u", "cj.m3u")
SOURCE_FILE = "icon_sources.json"
ICON_DIR = "tvlogo"
UA = "Mozilla/5.0 (compatible; TV-Store-icon-harvest)"
PNG_MAGIC = b"\x89PNG\r\n\x1a\n"
MAX_BYTES = 200 * 1024
MAX_NEW = 400
MAX_NAME = 60


def encode(u):
    """上游 logo 链接里的中文没做百分号编码，先编码再用"""
    p = urllib.parse.urlsplit(u.strip())
    path = urllib.parse.quote(p.path, safe="/%")
    query = urllib.parse.quote(p.query, safe="=&%")
    return urllib.parse.urlunsplit((p.scheme, p.netloc, path, query, p.fragment))


def fetch(url, timeout=40):
    req = urllib.request.Request(encode(url), headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def gh(url):
    req = urllib.request.Request(url, headers=HEAD)
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.loads(r.read().decode("utf-8"))


def norm(s):
    return s.replace(" ", "").replace("-", "").replace("_", "").lower()


def safe(n):
    return (bool(n) and len(n) <= MAX_NAME
            and not any(c in n for c in "/\\") and n not in (".", ".."))


def parse(text, want_logo):
    """返回 {频道名: logo_url}；频道名取 #EXTINF 行最后一个逗号片段"""
    out = {}
    for line in text.splitlines():
        if not line.startswith("#EXTINF"):
            continue
        parts = line.split(",")
        if len(parts) < 2:
            continue
        title = parts[-1].strip()
        if not safe(title):
            continue
        if not want_logo:
            out.setdefault(title, "")
            continue
        seg = line.split('tvg-logo="', 1)
        url = seg[1].split('"', 1)[0] if len(seg) > 1 else ""
        if url.startswith("http") and "chshch1/TV-Store" not in url:
            out.setdefault(title, url)
    return out


def ours():
    tree = gh(API + "/git/trees/main")
    blobs = {e["path"]: e["sha"] for e in tree.get("tree", [])
             if e.get("type") == "blob" and e.get("path") in LIST_NAMES}
    titles = set()
    for f in LIST_NAMES:
        if f not in blobs:
            continue
        blob = gh(API + "/git/blobs/" + blobs[f])
        text = base64.b64decode(blob.get("content", "")).decode("utf-8", "replace")
        got = set(parse(text, False))
        print("  %s -> %d 个频道名" % (f, len(got)))
        titles |= got
    return titles


def sources():
    raw = gh(API + "/contents/" + SOURCE_FILE + "?ref=main")["content"]
    return json.loads(base64.b64decode(raw).decode("utf-8"))["sources"]


def main():
    print("=== 我们列表里的频道名 ===")
    t_ours = ours()
    print("合计 %d 个" % len(t_ours))
    haven = {norm(f[:-4]) for f in os.listdir(ICON_DIR) if f.lower().endswith(".png")}
    print("tvlogo 现有 %d 个" % len(haven))

    mapping = {}
    print("=== 上游源 ===")
    for url in sources():
        try:
            text = fetch(url, 60).decode("utf-8", "replace")
        except Exception as e:
            print("  源不可用 %s -> %s" % (url, str(e)[:60]))
            continue
        got = parse(text, True)
        print("  %s -> %d 条带 tvg-logo" % (url.rsplit("=", 1)[-1], len(got)))
        for k, v in got.items():
            if v:
                mapping.setdefault(norm(k), v)
    print("可映射 %d 个" % len(mapping))

    todo = []
    for name in sorted(t_ours, key=lambda s: (s.lower(), s)):
        k = norm(name)
        if k in haven or k not in mapping:
            continue
        todo.append((name, mapping[k]))
    print("待抓 %d 个（上限 %d）" % (len(todo), MAX_NEW))
    todo = todo[:MAX_NEW]

    def dl(item):
        name, url = item
        try:
            data = fetch(url, 30)
        except Exception as e:
            return name, "err:" + str(e)[:40], 0
        if not data.startswith(PNG_MAGIC):
            return name, "not-png", 0
        if len(data) > MAX_BYTES:
            return name, "too-big:%d" % len(data), 0
        try:
            with io.open(os.path.join(ICON_DIR, name + ".png"), "wb") as f:
                f.write(data)
        except Exception as e:
            return name, "write:" + str(e)[:40], 0
        return name, "ok", len(data)

    ok = 0
    fails = []
    if todo:
        with concurrent.futures.ThreadPoolExecutor(max_workers=6) as ex:
            for name, st, size in ex.map(dl, todo):
                if st == "ok":
                    ok += 1
                else:
                    fails.append((name, st))
    total = len([f for f in os.listdir(ICON_DIR) if f.lower().endswith(".png")])
    print("=== 结果 ===")
    print("新增 %d 个 | 失败 %d | tvlogo 共 %d" % (ok, len(fails), total))
    for n, st in fails[:25]:
        print("  失败 %s -> %s" % (n[:40], st))


main()
