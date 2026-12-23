package com.csc.tvstore;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 蓝奏云 / 阿里 CDN 的 acw_sc__v2 反爬挑战求解。
 *
 * 页面会给一段 `var arg1='40位十六进制';` 加一段混淆脚本，脚本做的事是：
 * 1) 按固定位置表把 arg1 打乱（unsbox）；
 * 2) 与固定串 {@link #KEY} 按「两位十六进制」为一组逐组异或；
 * 3) 结果写进 cookie `acw_sc__v2`，然后 reload。
 *
 * 注意：必须按两位一组异或，按单字符异或会算出一个“看起来像”但服务端不认的值。
 */
public final class AcwSolver {

    private static final String KEY = "3000176000856006061501533003690027800375";

    /** 1 基的置换表：第 i 个字符（i 从 1 起）落到表里值为 i 的位置上。 */
    private static final int[] BOX = {
            15, 35, 29, 24, 33, 16, 1, 38, 10, 9, 19, 31, 40, 27, 22, 23,
            25, 13, 6, 11, 39, 18, 20, 8, 14, 21, 32, 26, 2, 30, 7, 4,
            17, 5, 3, 28, 34, 37, 12, 36,
    };

    private static final Pattern P_ARG = Pattern.compile("arg1\\s*=\\s*'([0-9A-Fa-f]{40})'");

    private AcwSolver() {
    }

    /** 从页面 HTML 里取 arg1；不是挑战页返回 null。 */
    public static String arg1Of(String html) {
        if (html == null) {
            return null;
        }
        Matcher m = P_ARG.matcher(html);
        return m.find() ? m.group(1) : null;
    }

    /** 页面是挑战页就返回 `acw_sc__v2=值`，否则返回 null。 */
    public static String cookieFrom(String html) {
        String arg1 = arg1Of(html);
        if (arg1 == null) {
            return null;
        }
        return "acw_sc__v2=" + solve(arg1);
    }

    /** 由 arg1 算出 cookie 值（40 位小写十六进制）。 */
    public static String solve(String arg1) {
        if (arg1 == null || arg1.length() < BOX.length) {
            return "";
        }
        char[] shuffled = new char[BOX.length];
        for (int i = 0; i < BOX.length; i++) {
            char ch = arg1.charAt(i);
            for (int j = 0; j < BOX.length; j++) {
                if (BOX[j] == i + 1) {
                    shuffled[j] = ch;
                    break;
                }
            }
        }
        StringBuilder out = new StringBuilder(BOX.length);
        for (int i = 0; i + 2 <= BOX.length; i += 2) {
            int left = Integer.parseInt(new String(shuffled, i, 2), 16);
            int right = Integer.parseInt(KEY.substring(i, i + 2), 16);
            out.append(String.format(java.util.Locale.ROOT, "%02x", left ^ right));
        }
        return out.toString();
    }
}