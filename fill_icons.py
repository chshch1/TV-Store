# 一次性补图脚本：列表频道名 ∩ 上游台标清单 -> 下载缺失的 PNG
import base64
import io
import json
import os
import time
import urllib.parse
import urllib.request
import concurrent.futures

TOKEN = os.environ["HEB_TOKEN"]
HEAD = {"Authorization": "Bearer " + TOKEN, "Accept": "application/vnd.github+json"}
API = "https://api.github.com/repos/chshch1/Heb-Logo"
LIST_URL = "https://raw.githubusercontent.com/taksssss/tv/main/iconList_default.json"
CDN = "https://gcore.jsdelivr.net/gh/taksssss/tv/icon/"
RAW = "https://raw.githubusercontent.com/taksssss/tv/main/icon/"
PNG_MAGIC = b"\x89PNG\r\n\x1a\n"
UA = "Mozilla/5.0 (compatible; TV-Store-icon-sync)"
LISTS = ("hb.m3u", "fy.m3u", "cj.m3u")
ICON_DIR = "tvlogo"


def fetch(url, timeout=30, headers=None):
    h = {"User-Agent": UA}
    if headers:
        h.update(headers)
    with urllib.request.urlopen(urllib.request.Request(url, headers=h), timeout=timeout) as r:
        return r.read()


def gh(url):
    return json.loads(fetch(url, 60, HEAD).decode("utf-8"))


def norm(s):
    return s.replace(" ", "").replace("-", "").replace("_", "").lower()


def okname(n):
    return bool(n) and len(n) <= 120 and not any(c in n for c in "/\\") and n not in (".", "..")


def titles_of(text):
    out = set()
    lines = [l for l in text.splitlines() if l.startswith("#EXTINF")]
    for line in lines:
        parts = line.split(",")
        if len(parts) < 2:
            continue
        t = parts[-1].strip()
        if okname(t):
            out.add(t)
    return out, len(lines)


def main():
    rep = []
    tree = gh(API + "/git/trees/main")
    blobs = {e["path"]: e["sha"] for e in tree["tree"] if e["type"] == "blob" and e.get("path") in LISTS}
    rep.append("blobs=%s" % sorted(blobs))
    alltitles = set()
    allnames = set()
    for f in LISTS:
        raw = gh(API + "/git/blobs/" + blobs[f])["content"]
        text = base64.b64decode(raw).decode("utf-8", "replace")
        t, nlines = titles_of(text)
        rep.append("%s: 行=%d 频道名=%d 样例=%s" % (f, nlines, len(t), sorted(t)[:3]))
        alltitles |= t
        for line in text.splitlines():
            if 'tvg-logo="' in line:
                u = line.split('tvg-logo="', 1)[1].split('"', 1)[0]
                if "/tvlogo/" in u and "TV-Store" in u:
                    allnames.add(urllib.parse.unquote(u.rsplit("/", 1)[-1])[:-4])
    rep.append("合计频道名=%d 已引用台标名=%d" % (len(alltitles), len(allnames)))

    data = json.loads(fetch(LIST_URL, 60).decode("utf-8-sig"))
    table = {norm(k): k for k in data}
    rep.append("上游清单=%d" % len(table))

    haven = {norm(f[:-4]) for f in os.listdir(ICON_DIR) if f.endswith(".png")}
    cand = {t for t in alltitles if norm(t) in table}
    rep.append("名单内频道名=%d 其中上游有图=%d" % (len(alltitles), len(cand)))
    todo = [t for t in cand if norm(t) not in haven]
    rep.append("待补=%d 例=%s" % (len(todo), sorted(todo)[:10]))

    def dl(name):
        q = urllib.parse.quote(name + ".png")
        for src in (CDN, RAW):
            try:
                d = fetch(src + q, 25)
            except Exception as e:
                last = str(e)[:50]
                continue
            if d.startswith(PNG_MAGIC):
                with io.open(os.path.join(ICON_DIR, name + ".png"), "wb") as fh:
                    fh.write(d)
                return name, "ok", len(d)
            last = "not-png"
        return name, last, 0

    okc = 0
    fails = []
    if todo:
        with concurrent.futures.ThreadPoolExecutor(max_workers=6) as ex:
            for name, st, size in ex.map(dl, todo):
                if st == "ok":
                    okc += 1
                else:
                    fails.append((name, st))
    rep.append("下载成功=%d 失败=%d" % (okc, len(fails)))
    for n, st in fails[:20]:
        rep.append("  失败 %s -> %s" % (n, st))
    rep.append("tvlogo 现有=%d" % len([f for f in os.listdir(ICON_DIR) if f.endswith(".png")]))
    open("report.txt", "w", encoding="utf-8").write("\n".join(rep) + "\n")
    print("\n".join(rep))


main()
