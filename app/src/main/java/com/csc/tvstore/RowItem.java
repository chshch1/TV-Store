package com.csc.tvstore;

import android.graphics.drawable.Drawable;

/** 列表行数据，远端目录、本地目录、应用列表共用同一套适配器。 */
public final class RowItem {

    public final String name;
    public final String subtitle;
    public final boolean directory;
    /** 关联的原始对象（RemoteEntry / File / InstalledApp）。 */
    public final Object tag;
    /** 右侧角标文字，null 表示不显示。 */
    public final String badge;
    /** 角标颜色，0 表示使用默认色。 */
    public final int badgeColor;
    /** 本地下载目录里是否已经有这个名字的包。 */
    public final boolean downloaded;
    /** 自定义图标（能匹配到已安装应用时用它的图标）。 */
    public Drawable icon;
    /** 角标是否用大字号（"可升级"这类需要更醒目的状态）。 */
    public boolean badgeLarge;
    /**
     * 主列表状态分区排序：0 可升级（有更新）、1 未安装、2 已安装；
     * -1 表示目录或非 APK 文件，不参与 APK 状态分组。
     */
    public int statusRank = -1;

    public RowItem(String name, String subtitle, boolean directory, Object tag) {
        this(name, subtitle, directory, tag, null, 0);
    }

    public RowItem(String name, String subtitle, boolean directory, Object tag,
                   String badge, int badgeColor) {
        this(name, subtitle, directory, tag, badge, badgeColor, false);
    }

    public RowItem(String name, String subtitle, boolean directory, Object tag,
                   String badge, int badgeColor, boolean downloaded) {
        this.name = name;
        this.subtitle = subtitle;
        this.directory = directory;
        this.tag = tag;
        this.badge = badge;
        this.badgeColor = badgeColor;
        this.downloaded = downloaded;
    }
}
