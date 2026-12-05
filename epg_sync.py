#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
把 epg_sources.json 里的 XMLTV 源镜像到 epg/，逐项校验，内容变化才覆盖。

与上游 taksssss/tv 的 epg.yml 行为对齐，但去掉 jq / xmllint / file 依赖：
    - 自动识别 gzip（按魔数，不靠 file 命令）
    - 校验：非空 / 非 HTML / XML 合法 / 根节点为 tv / channel+programme 节点数 > 0
    - epg.pw 源做 +0000 -> +0800 时区修正
    - 下载失败时，本地文件 24 小时内更新过则忽略，超过则记入失败（不删旧文件）
    - 内容未变不写文件，避免无体位 commit
    - 同时输出 .xml 和 .xml.gz（mtime 固定，字节省定）
    - last_update.json 记录每个文件的最后变更时间；超 3 天未更新记入 stale
    - 结果写 epg_status.json，供 Actions 日志 / 外部监控使用

可选环境变量：
    EPG_PROXY  指向一个取 URL 参数的代理（形如 https://proxy/ ?url=），配了则走代理
"""
import concurrent.futures
import gzip
import io
import json
import os
import time
import urllib.parse
import urllib.request
import xml.parsers.expat

HERE = os.path.dirname(os.path.abspath(__file__))
EPG_DIR = os.path.join(HERE, "epg")
SRC_FILE = os.path.join(HERE, "epg_sources.json")
STATUS_FILE = os.path.join(EPG_DIR, "epg_status.json")
UPDATE_FILE = os.path.join(EPG_DIR, "last_update.json")

MAX_BYTES = 90 * 1024 * 1024
TIMEOUT = 240
UA = "Mozilla/5.0 (compatible; TV-Store-epg-mirror)"
SOFT_KEEP_HOURS = 24
STALE_DAYS = 3


def now_str():
    return time.strftime("%Y-%m-%d %H:%M:%S", time.localtime())


def fetch(url):
    target = url
    proxy = (os.environ.get("EPG_PROXY") or "").strip()
    if proxy:
        target = proxy + urllib.parse.quote(url, safe="")
    req = urllib.request.Request(target, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=TIMEOUT) as r:
        data = r.read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES:
        raise ValueError("超过 %d MB 上限" % (MAX_BYTES // 1048576))
    if not data:
        raise ValueError("下载内容为空")
    return data


def demux(data):
    if data[:2] == b"\x1f\x8b":
        try:
            return gzip.decompress(data)
        except Exception as e:
            raise ValueError("gzip 解压失败: %s" % str(e)[:60])
    return data


def validate(xml_bytes, is_epgpw=False):
    head = xml_bytes[:4096].lower()
    if b"<!doctype html" in head or b"<html" in head:
        raise ValueError("服务器返回 HTML 页面")

    if is_epgpw:
        xml_bytes = xml_bytes.replace(b"+0000", b"+0800")

    st = {"root": None, "n": 0}
    p = xml.parsers.expat.ParserCreate()

    def on_start(name, attrs):
        short = name.rsplit("}", 1)[-1]
        if st["root"] is None:
            st["root"] = short
        if short in ("channel", "programme"):
            st["n"] += 1

    p.StartElementHandler = on_start
    try:
        p.Parse(xml_bytes, True)
    except xml.parsers.expat.ExpatError as e:
        raise ValueError("XML 解析失败: %s" % str(e)[:150])

    if st["root"] != "tv":
        raise ValueError("根节点应为 tv，实际为 %s" % (st["root"] or "空"))
    if st["n"] <= 0:
        raise ValueError("没有频道或节目数据")
    return st["n"], xml_bytes


def last_commit_hours(path):
    """本地无记录时用文件 mtime 估算（git checkout 后 mtime 为检出时间，仅供参考）"""
    try:
        return (time.time() - os.path.getmtime(path)) / 3600.0
    except OSError:
        return 99999.0


def main():
    os.makedirs(EPG_DIR, exist_ok=True)
    src = json.load(io.open(SRC_FILE, encoding="utf-8"))
    try:
        last_update = json.load(io.open(UPDATE_FILE, encoding="utf-8"))
    except Exception:
        last_update = {}

    print("源 %d 个 | 已有记录 %d 条" % (len(src), len(last_update)))

    def work(item):
        name, url = item
        try:
            raw = fetch(url)
            n, xml_bytes = validate(demux(raw), "epg.pw" in url)
            return name, url, "ok", n, xml_bytes, len(raw)
        except Exception as e:
            return name, url, str(e)[:160], 0, None, 0

    results = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as ex:
        for r in ex.map(work, src.items()):
            results.append(r)

    ok = changed = kept = 0
    failed, stale, skipped = [], [], []
    total_bytes = 0

    for name, url, st, count, xml_bytes, raw_len in results:
        xml_path = os.path.join(EPG_DIR, name)
        gz_path = xml_path[:-4] + ".gz" if name.endswith(".xml") else xml_path + ".gz"

        if st != "ok":
            hrs = last_commit_hours(xml_path) if os.path.exists(xml_path) else 99999.0
            if os.path.exists(xml_path) and hrs <= SOFT_KEEP_HOURS:
                kept += 1
                print("忽略 %s（%s，%.1f 小时内更新过，沿用旧文件）" % (name, st, hrs))
            else:
                failed.append({"file": name, "reason": st})
                print("失败 %s（%s）" % (name, st))
            if os.path.exists(xml_path):
                total_bytes += os.path.getsize(xml_path)
            continue

        old = None
        if os.path.exists(xml_path):
            with io.open(xml_path, "rb") as f:
                old = f.read()

        if old == xml_bytes:
            kept += 1
            print("未变 %s（节点 %d）" % (name, count))
        else:
            with io.open(xml_path, "wb") as f:
                f.write(xml_bytes)
            with io.open(gz_path, "wb") as f:
                f.write(gzip.compress(xml_bytes, 6, mtime=0))
            last_update[name] = now_str()
            changed += 1
            total_bytes += len(xml_bytes)
            print("更新 %s（节点 %d，%.1f MB）" % (name, count, len(xml_bytes) / 1048576.0))
        ok += 1

    # 过期检测（超过 STALE_DAYS 天没有新内容）
    now_ts = time.time()
    for name in src:
        xml_path = os.path.join(EPG_DIR, name)
        if not os.path.exists(xml_path):
            continue
        ts_str = last_update.get(name, "")
        ts = 0
        if ts_str:
            try:
                ts = time.mktime(time.strptime(ts_str, "%Y-%m-%d %H:%M:%S"))
            except Exception:
                ts = 0
        if ts <= 0:
            skipped.append(name)
            continue
        days = (now_ts - ts) / 86400.0
        if days >= STALE_DAYS:
            stale.append({"file": name, "days": round(days, 1), "last": ts_str})

    with io.open(UPDATE_FILE, "w", encoding="utf-8", newline="\n") as f:
        json.dump(last_update, f, ensure_ascii=False, indent=2, sort_keys=True)
        f.write("\n")

    status = {
        "updated": now_str(),
        "sources": len(src),
        "ok": ok,
        "changed": changed,
        "unchanged_or_kept": kept,
        "total_mb": round(total_bytes / 1048576.0, 1),
        "failed": failed,
        "stale": stale,
        "no_record": skipped,
    }
    with io.open(STATUS_FILE, "w", encoding="utf-8", newline="\n") as f:
        json.dump(status, f, ensure_ascii=False, indent=2)
        f.write("\n")

    print("\n汇总：成功 %d / 变更 %d / 沿用 %d / 失败 %d / 过期 %d / 共 %.1f MB"
          % (ok, changed, kept, len(failed), len(stale), total_bytes / 1048576.0))
    for i in failed:
        print("  失败 %s -> %s" % (i["file"], i["reason"]))
    for i in stale:
        print("  过期 %s（%s 天未更新，最后 %s）" % (i["file"], i["days"], i["last"]))

    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with io.open(summary, "a", encoding="utf-8") as f:
            f.write("### EPG 镜像\n\n")
            f.write("- 源 %d，成功 %d，本次变更 %d，沿用 %d\n" % (len(src), ok, changed, kept))
            f.write("- 总大小 %.1f MB\n" % (total_bytes / 1048576.0))
            if failed:
                f.write("- 失败：" + "；".join("%s(%s)" % (x["file"], x["reason"]) for x in failed) + "\n")
            if stale:
                f.write("- 过期：" + "；".join("%s %s天" % (x["file"], x["days"]) for x in stale) + "\n")


if __name__ == "__main__":
    main()
