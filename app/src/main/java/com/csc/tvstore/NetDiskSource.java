package com.csc.tvstore;

/**
 * 网盘版本对比页里的固定来源。
 *
 * 目前盯的就是老程要跟的 Ku9 播放器：蓝奏云文件夹分享，单文件 25MB。
 * 飞飞盘来源已按需求下线。
 *
 * pkg 是“读不到远程包名时的兜底”，用来在本机按下包名找已安装版本。
 */
public final class NetDiskSource {

    public static final int LANZOU = 0;

    public final int kind;
    /** 列表里的名字 */
    public final String label;
    public final String shareUrl;
    public final String pwd;
    /** 目标文件名（精确或前缀匹配） */
    public final String fileName;
    /** 兜底包名 */
    public final String pkg;

    public NetDiskSource(int kind, String label, String shareUrl, String pwd, String fileName,
                         String pkg) {
        this.kind = kind;
        this.label = label;
        this.shareUrl = shareUrl;
        this.pwd = pwd;
        this.fileName = fileName;
        this.pkg = pkg;
    }

    public String kindName() {
        return "蓝奏云";
    }

    /** 页面里固定的对比来源。 */
    public static NetDiskSource[] presets() {
        return new NetDiskSource[]{
                new NetDiskSource(LANZOU, "Ku9", "https://wfy.lanzout.com/b0izqfjwb", "123456",
                        "Ku9-release_v7_flow_sign.apk", "com.player.ku9py")
        };
    }
}