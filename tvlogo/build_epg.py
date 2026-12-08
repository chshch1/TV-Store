#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
合并 112114 + fanmingming + peterhchina 三份公开 EPG，只保留 hb/fy/cj 三份列表用到的频道。

产物（同目录两份，内容完全一致）：
    tvlogo/epg.xml.gz   gz 版，体积小，给认 gz 的播放器
    tvlogo/epg.xml      明文版，给直接当 XML 解析、不认 gz 的播放器

设计要点：
1) 这三个源都是"频道名即 id"，同名即同一台，合并没有 id 冲突。ERW / epg.pw 那类数字 id
   源不能混拼，混了就串台。
2) 同一频道整体只取一个源（112114 > fanmingming > peterhchina），不混合时间轴。
3) 频道 id 自己定 = canon(频道名)，programme 的 channel 一并改写，m3u 的 tvg-id 以此为准。
   一分多的写法（fy 的 "CCTV-1综合" 对源里的 "CCTV1"）走 epg_keys() 逐级放宽再取，
   取不到才放弃：先精确 canon，再逐层剥 综合/财经/新闻 这类类别后缀。
4) 只留 [-12h, +72h] 的节目，desc 截 80 字。
5) 解析用 iterparse，只在 channel / programme 的结束事件上 clear：子节点（title/desc）的
   end 事件早于父节点，在子节点上提前 clear() 会把文字抹掉，写出来就只剩时间没节目名。
6) 简介去样板：源头（fanmingming）经常把所有节目塞同一句“欢迎使用”，
   同一句话重复出现的直接不写，宁可不显示简介也不污染节目单。

用法：
    HEB_TOKEN=xxx python3 tvlogo/build_epg.py        # 从私有库 Heb-Logo 拉三份列表
    python3 tvlogo/build_epg.py --lists ./lists      # 用本地 hb/fy/cj.m3u
    python3 tvlogo/build_epg.py --no-plain           # 只出 gz，不出明文
"""
import argparse
import collections
import gzip
import io
import os
import re
import urllib.request
import xml.etree.ElementTree as ET
from datetime import datetime, timedelta, timezone
from xml.sax.saxutils import escape, quoteattr

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "epg.xml.gz")
OUT_PLAIN = os.path.join(HERE, "epg.xml")

LISTS_REPO = "https://raw.githubusercontent.com/chshch1/Heb-Logo/main/"
LIST_NAMES = ("hb.m3u", "fy.m3u", "cj.m3u")

# 优先级从高到低，命中即定，后面的源只补前面的缺口
SOURCES = (
    ("112114", "https://raw.githubusercontent.com/taksssss/tv/main/epg/112114.xml.gz"),
    ("fanmingming", "https://raw.githubusercontent.com/fanmingming/live/main/e.xml"),
    ("peterhchina", "https://peterhchina.github.io/iptv/EPG.xml"),
)

UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
CLEAR_SUFFIX = r"(4k|4k高清|高清|普清|超清|标清)"
# 频道名尾部的类别词：列表侧爱写成 "CCTV-1综合"，源里通常只叫 "CCTV1"。
# 与 laqu_fy_m3u.py 的 logo_candidates 用的是同一套词，保持口径一致。
CATEGORY_SUFFIX = ("综合", "财经", "综艺", "中文国际", "体育赛事", "体育", "电影", "电视剧",
                   "纪录", "科教", "戏曲", "社会与法", "新闻", "国防军事", "外语纪录", "外语",
                   "少儿", "音乐", "农业农村", "文旅", "欧美洲", "频道", "台")
CST = timezone(timedelta(hours=8))
WIN_BACK = timedelta(hours=12)
WIN_AHEAD = timedelta(hours=72)
DESC_MAX = 80

# 简介样板：这些句子（或同一句重复几十次）对观看无意义，直接不写
PLACEHOLDER_DESC = {"欢迎使用", "欢迎使用本节目单", "暂无简介", "无简介", "暂无节目简介", ""}
DESC_SAME_MAX = 50      # 同一句 desc 出现到这个次数就当成样板


# ---------------------------------------------------------------- 归一化
def norm(s):
    """与 laqu_hb_m3u.py 的 norm 一致：去空白、小写、全角括号转半角"""
    s = re.sub(r"\s+", "", str(s).strip().lower())
    return s.replace("（", "(").replace("）", ")")


def canon(s):
    """频道 id：去空白与短横/点号，再剥掉 4K/高清/普清 之类后缀

    去短横是必须的：EPG 侧常写 CCTV-13，列表侧写 CCTV13，不去就对不上。
    CCTV4K 剥完只剩 cctv，会和真叫 CCTV 的台撞，这类保留原样。
    必须与 laqu_hb_m3u.py 的同名函数完全一致，否则 tvg-id 对不上。
    """
    s = re.sub(r"\s+", "", str(s).strip().lower()).replace("（", "(").replace("）", ")")
    s = re.sub(r"[\-_·・.]+", "", s)
    t = re.sub(CLEAR_SUFFIX + r"$", "", s)
    return s if t in ("cctv", "cgtn", "cctv+", "") else t


def epg_keys(orig, c):
    """我方频道名的候选查表键，从最严到最松

    例："CCTV-1综合" → cctv1综合 / cctv1；"石家庄新闻综合" → 石家庄新闻综合 /
    石家庄新闻 / 石家庄。逐个试，第一个能命中的就取；都不中就放弃（不硬塞）。
    只做尾部剥离，不猜别名，避免把 "河北经济生活" 之类的误配到别的台。
    """
    s = re.sub(r"\s+", "", str(orig).strip())
    keys = [c]

    def add(k):
        if k and k not in keys:
            keys.append(k)

    # 单层剥：综合 / 新闻 / 频道 ...
    for suf in CATEGORY_SUFFIX:
        if s.endswith(suf) and len(s) > len(suf):
            add(canon(s[: -len(suf)]))
    # 双层剥："石家庄新闻综合"、"CCTV1综合高清"
    for suf1 in ("综合", "频道", "台"):
        if not s.endswith(suf1):
            continue
        head = s[: -len(suf1)]
        for suf2 in CATEGORY_SUFFIX:
            if head.endswith(suf2) and len(head) > len(suf2):
                add(canon(head[: -len(suf2)]))
                break
    add(norm(orig))
    return keys


def parse_time(s):
    s = (s or "").strip()
    for fmt in ("%Y%m%d%H%M%S %z", "%Y%m%d%H%M%S"):
        try:
            dt = datetime.strptime(s, fmt)
            return dt if fmt.endswith("%z") else dt.replace(tzinfo=CST)
        except ValueError:
            pass
    return None


def tfmt(dt):
    return dt.astimezone(CST).strftime("%Y%m%d%H%M%S +0800")


# ---------------------------------------------------------------- 拉取
def fetch(url, token=None, timeout=180):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    if token:
        req.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        data = r.read()
    if data[:2] == b"\x1f\x8b":
        data = gzip.decompress(data)
    return data


def list_names(text):
    """从 m3u 里取频道名（#EXTINF 行最后一个引号外的逗号之后）"""
    out = []
    for line in text.splitlines():
        s = line.strip()
        if not s.startswith("#EXTINF"):
            continue
        quote, cut = False, -1
        for i, ch in enumerate(s):
            if ch == '"':
                quote = not quote
            elif ch == "," and not quote:
                cut = i
                break
        if cut < 0:
            continue
        name = s[cut + 1:].strip()
        if name:
            out.append(name)
    return out


# ---------------------------------------------------------------- 解析 EPG
def parse_epg(data, desc_max):
    """返回 (名字索引 {norm名: 源内id}, 节目 {源内id: [(start, stop, title, desc)]})

    iterparse 的 end 事件会先到达子节点（title / desc），再到达 programme。
    旧实现每个 end 都调 elem.clear()，子节点文字被提前抹掉，导致所有 programme
    只剩 start/stop、title 与 desc 全空。所以只允许在 channel / programme 上 clear。
    """
    idx, progs = {}, {}

    def add(k, v):
        if k and v:
            idx.setdefault(k, v)

    for _, elem in ET.iterparse(io.BytesIO(data), events=("end",)):
        if elem.tag == "channel":
            cid = (elem.get("id") or "").strip()
            for d in elem.findall("display-name"):
                add(canon(d.text or ""), cid)
            if cid and not cid.isdigit():
                add(canon(cid), cid)
            elem.clear()
        elif elem.tag == "programme":
            cid = (elem.get("channel") or "").strip()
            st = parse_time(elem.get("start"))
            if cid and st is not None:
                progs.setdefault(cid, []).append((
                    st,
                    parse_time(elem.get("stop")),
                    (elem.findtext("title") or "").strip(),
                    (elem.findtext("desc") or "").strip()[:desc_max],
                ))
            elem.clear()
    return idx, progs


# ---------------------------------------------------------------- 主流程
def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--lists", default=None, help="本地三份 m3u 所在目录；不给则从 Heb-Logo 拉")
    ap.add_argument("--out", default=OUT, help="gz 产物路径")
    ap.add_argument("--plain-out", default=OUT_PLAIN, help="明文产物路径（与 gz 内容完全一致）")
    ap.add_argument("--no-plain", action="store_true", help="只出 gz，不出明文")
    ap.add_argument("--desc-max", type=int, default=DESC_MAX)
    args = ap.parse_args()

    token = os.environ.get("HEB_TOKEN") or os.environ.get("GH_TOKEN")

    # 1) 三份列表用到的频道 → canon
    want = {}
    for fn in LIST_NAMES:
        if args.lists:
            p = os.path.join(args.lists, fn)
            if not os.path.exists(p):
                print("跳过（本地没有）：%s" % p)
                continue
            text = io.open(p, encoding="utf-8-sig", errors="replace").read()
        else:
            if not token:
                raise SystemExit("读私有库 Heb-Logo 需要 HEB_TOKEN")
            text = fetch(LISTS_REPO + fn, token).decode("utf-8", "replace")
        names = list_names(text)
        for n in names:
            want.setdefault(canon(n), n)
        print("列表 %-7s 频道 %4d（累计去重 %d）" % (fn, len(names), len(want)))
    if not want:
        raise SystemExit("三份列表里一个频道都没读到")

    # 2) 逐源补位：同一频道只认第一个有节目的源
    now = datetime.now(CST)
    picked, rows, per_src = {}, [], {}
    loose = []              # 靠剥后缀才命中的：单独计数，便于核对没有误配
    for label, url in SOURCES:
        try:
            data = fetch(url, token)
        except Exception as e:
            print("源 %s 拉取失败（%s），跳过" % (label, e))
            continue
        idx, progs = parse_epg(data, args.desc_max)
        hit = 0
        for c, orig in want.items():
            if c in picked:
                continue
            keys = epg_keys(orig, c)
            sid, used = None, c
            for k in keys:
                if idx.get(k):
                    sid, used = idx[k], k
                    break
            if not sid:
                continue
            if used != c:
                loose.append((orig, used))
            kept, seen = [], set()
            for st, sp, ti, de in progs.get(sid, ()):
                if not (now - WIN_BACK <= st <= now + WIN_AHEAD):
                    continue
                k = (st, ti)
                if k in seen:
                    continue
                seen.add(k)
                kept.append((st, sp, ti, de))
            if not kept:
                continue
            picked[c] = label
            rows.extend((c, st, sp, ti, de) for st, sp, ti, de in kept)
            hit += 1
        per_src[label] = hit
        print("源 %-12s 索引 %5d 台 | 本次补上 %d 台" % (label, len(idx), hit))

    # 2.2) 松散命中留痕：这些是"列表名比源名多带了类别后缀"的台
    if loose:
        print("松散命中 %d 台（剥后缀后对上）：%s"
              % (len(loose), "；".join("%s→%s" % (a, b) for a, b in loose[:12])))

    # 2.5) 节目名体检：全空说明解析把文字抹了，宁可不写盘也不能发空壳节目单
    if rows:
        no_title = sum(1 for r in rows if not r[3])
        print("节目名：非空 %d / %d" % (len(rows) - no_title, len(rows)))
        if no_title >= len(rows) * 0.9:
            raise SystemExit("超过 90%% 的节目 title 为空，产物不写盘（先查解析）")

    # 3) 简介去样板（同一句重复出现的直接省略）
    freq = collections.Counter(r[4] for r in rows if r[4])
    kept_desc = {d for d, n in freq.items()
                 if d not in PLACEHOLDER_DESC and n < DESC_SAME_MAX}
    dropped_desc = len(rows) - sum(1 for r in rows if r[4] in kept_desc)
    if freq:
        print("简介：源里 %d 条，保留 %d 条，剔除 %d 条（样板句：%s）"
              % (sum(freq.values()), sum(n for d, n in freq.items() if d in kept_desc),
                 sum(n for d, n in freq.items() if d not in kept_desc),
                 "；".join("%s×%d" % (d[:12], n) for d, n in freq.most_common(3) if d not in kept_desc)
                 or "无"))

    # 4) 输出（gz 与明文同一份字节，只是压缩与不压缩的区别）
    rows.sort(key=lambda r: (r[0], r[1]))
    buf = ['<?xml version="1.0" encoding="UTF-8"?>',
           '<tv generator-info-name="Heb-Logo EPG merge">']
    for c in sorted(picked):
        buf.append('  <channel id=%s><display-name>%s</display-name></channel>'
                   % (quoteattr(c), escape(want[c])))
    for c, st, sp, ti, de in rows:
        attr = ' start="%s"' % tfmt(st)
        if sp:
            attr += ' stop="%s"' % tfmt(sp)
        body = "    <title>%s</title>" % escape(ti)
        if de in kept_desc:
            body += "<desc>%s</desc>" % escape(de)
        buf.append('  <programme channel=%s%s>%s</programme>' % (quoteattr(c), attr, body))
    buf.append('</tv>')
    raw = "\n".join(buf) + "\n"
    raw_b = raw.encode("utf-8")

    def mkdirs(p):
        d = os.path.dirname(os.path.abspath(p))
        if d and not os.path.isdir(d):
            os.makedirs(d)

    mkdirs(args.out)
    with open(args.out, "wb") as f:
        with gzip.GzipFile(filename="", mode="wb", fileobj=f, mtime=0, compresslevel=9) as gz:
            gz.write(raw_b)
    sz = os.path.getsize(args.out) / 1024.0

    plain_sz = 0.0
    if not args.no_plain:
        mkdirs(args.plain_out)
        with io.open(args.plain_out, "w", encoding="utf-8", newline="\n") as f:
            f.write(raw)
        plain_sz = os.path.getsize(args.plain_out) / 1024.0

    tb = {}
    for c, _s, _e, _t, _d in rows:
        tb[picked[c]] = tb.get(picked[c], 0) + 1
    print("产物：%s（明文 %.2f MB → gz %.0f KB）"
          % (args.out, len(raw_b) / 1048576.0, sz))
    if not args.no_plain:
        print("       %s（%.0f KB，给不认 gz 的播放器）" % (args.plain_out, plain_sz))
    if not rows:
        print("警告：一条节目都没匹配上")
    print("EPGSTATS %d 台 / %d 条 / %.0f KB（%s）"
          % (len(picked), len(rows), sz,
             " ".join("%s:%d" % (k, tb.get(k, 0)) for k, _ in SOURCES)))


if __name__ == "__main__":
    main()
