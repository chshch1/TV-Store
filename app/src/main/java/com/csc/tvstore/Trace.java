package com.csc.tvstore;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;

/**
 * 取直链过程的环形日志。
 *
 * 蓝奏这条链路有 5~6 跳，任何一跳失败，用户只能看到最后一句「直链打开是网页」，
 * 没法判断是挑战没过、302 没拿到、还是验证页 POST 失败。这里把每一跳的状态、
 * Content-Type、体长、重定向目标都记下来，失败对话框和诊断里直接摊出来，
 * 一张截图就能定位是哪一步。
 */
public final class Trace {

    private static final int MAX = 60;
    private static final Deque<String> LINES = new ArrayDeque<>();

    private Trace() {
    }

    public static synchronized void add(String line) {
        if (line == null) {
            return;
        }
        LINES.addLast(line);
        while (LINES.size() > MAX) {
            LINES.removeFirst();
        }
    }

    public static synchronized String tail(int count) {
        if (LINES.isEmpty()) {
            return "";
        }
        int skip = Math.max(0, LINES.size() - count);
        StringBuilder sb = new StringBuilder();
        int index = 0;
        Iterator<String> it = LINES.iterator();
        while (it.hasNext()) {
            String line = it.next();
            if (index++ < skip) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(line);
        }
        return sb.toString();
    }

    public static synchronized void clear() {
        LINES.clear();
    }
}