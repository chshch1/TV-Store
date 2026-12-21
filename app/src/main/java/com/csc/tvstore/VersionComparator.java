package com.csc.tvstore;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 版本号比较：按分隔符切成数字段做数值比较，末位补 0。
 *
 * 分隔符同时接受 "." 与 "_"：同一个版本号在不同来源常被写成
 * "2.2.6.20261220.1403"（点）或 "v2.2.6_20261220.1403"（下划线），
 * 后者若只按点切段会退化成 "2.2.6"，被误判成比前者旧。
 *
 * YYYYMMDD 形式的日期段及其后的构建号不参与语义比较：备份文件名常把
 * 打包日期/构建号拼进版本串（如 "2.2.6.20261220.1403_20261115_1338"），
 * 若让这些尾部段参与比较，同一应用仅因文件名多带一段日期就会被误判成可升级。
 * 兼容 "1.2.3"、"v1.2"、"1.2.3-beta"、"10.0.0 (12)" 等写法
 * （"-beta"、" (12)" 这类非数字尾巴不参与比较）。
 */
public final class VersionComparator {

    public enum Result {
        /** 云端版本更新 */
        REMOTE_NEWER,
        /** 版本相同 */
        EQUAL,
        /** 本机版本更新 */
        LOCAL_NEWER,
        /** 无法解析，不能比较 */
        UNKNOWN
    }

    private static final Pattern VERSION_PATTERN =
            Pattern.compile("(?i)(?:^|[^0-9])v?(\\d+(?:[._-]\\d+)*)");

    private VersionComparator() {
    }

    public static Result compare(String local, String remote) {
        List<BigInteger> localParts = parse(local);
        List<BigInteger> remoteParts = parse(remote);
        if (localParts == null || remoteParts == null) {
            return Result.UNKNOWN;
        }
        int count = Math.max(localParts.size(), remoteParts.size());
        for (int i = 0; i < count; i++) {
            BigInteger l = i < localParts.size() ? localParts.get(i) : BigInteger.ZERO;
            BigInteger r = i < remoteParts.size() ? remoteParts.get(i) : BigInteger.ZERO;
            int order = r.compareTo(l);
            if (order > 0) {
                return Result.REMOTE_NEWER;
            }
            if (order < 0) {
                return Result.LOCAL_NEWER;
            }
        }
        return Result.EQUAL;
    }

    public static boolean isRemoteNewer(String local, String remote) {
        return compare(local, remote) == Result.REMOTE_NEWER;
    }

    public static boolean canCompare(String local, String remote) {
        return compare(local, remote) != Result.UNKNOWN;
    }

    private static List<BigInteger> parse(String value) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        Matcher matcher = VERSION_PATTERN.matcher(value.trim());
        if (!matcher.find()) {
            return null;
        }
        String[] parts = matcher.group(1).split("[._-]");
        List<BigInteger> result = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (part.isEmpty()) {
                return null;
            }
            // 日期段及其后的构建号不参与语义版本比较
            if (isDateSegment(part)) {
                break;
            }
            try {
                result.add(new BigInteger(part));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return result.isEmpty() ? null : result;
    }

    /** 是否为 YYYYMMDD 形式的日期段（年份限定 1900–2099）。 */
    private static boolean isDateSegment(String segment) {
        if (!segment.matches("\\d{8}")) {
            return false;
        }
        int year = Integer.parseInt(segment.substring(0, 4));
        return year >= 1900 && year <= 2099;
    }
}
