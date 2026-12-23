<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="76" height="76" alt="TV-Store Logo" />

# 软件商店 · TV-Store

<p align="center">
  <strong>Android TV 侧载工具 · 批量安装 / 更新检测</strong>
</p>

<p align="center">
  <a href="https://github.com/chshch1/TV-Store/releases/latest">
    <img src="https://img.shields.io/github/v/release/chshch1/TV-Store?label=Release&color=006874&logo=github&style=flat" alt="Release" />
  </a>
  <a href="https://developer.android.com">
    <img src="https://img.shields.io/badge/Platform-Android%20TV-3DDC84?style=flat&logo=android" alt="Android TV" />
  </a>
  <a href="https://github.com/square/okhttp">
    <img src="https://img.shields.io/badge/OkHttp-3.12.13-20B2AA?style=flat" alt="OkHttp" />
  </a>
  <a href="https://github.com/chshch1/TV-Store/blob/main/LICENSE">
    <img src="https://img.shields.io/badge/License-MIT-E91E63?style=flat" alt="License" />
  </a>
</p>

</div>

---

## 📖 项目简介

**软件商店（TV-Store）** 是一个面向 **Android TV / 电视盒子** 的原生侧载工具，解决电视上没有应用商店、APK 只能靠 U 盘来回拷的问题。手机浏览器扫码下载、电视端一键安装。

- **Java 8**，原生 `Activity` + `GridView`/`BaseAdapter`，零 AndroidX、零 Compose；minSdk 23、targetSdk 28，适配老盒子。
- **四层安装链路**：`PackageInstaller` 会话 → 显式 `content://` → 隐式 `content://` → 公共下载目录 `file://`，任一成功即停；Android 6/7 盒子优先走 `file://`，Android 8+ 优先走会话安装。
- **批量检测更新**：逐个比对已装版本与 GitHub `releases/latest`，后台线程不卡界面。

---

## 🆕 v0.2.1 更新要点

- **旧包名来源自动迁移**：早期包名 `com.example.tvwebdavbox` 改成 `com.csc.tvstore` 后，GitHub 来源表里仍留着旧包名当键，本机永远匹配不到，自己那行被误标「未安装」。进 GitHub 页时自动把旧键迁到当前包名。
- **蓝奏云分享作为更新来源**：来源框除了 `owner/repo`，还能填蓝奏分享链接 `https://xxx.lanzou*.com/xxxx#提取码`，后面用 `|文件名` 指定要比对的 APK。检测、角标、排序与 GitHub 来源完全同一套。
- **直链解析**：解 `acw_sc__v2` 挑战拿 Cookie → 文件页 `iframe /fn?` → `ajaxfiles.php` 取 302 → **最后一跳不跟随重定向**，`Location` 即真直链；12-22 蓝奏改版后走新的 `ajaxfolder.php`（密码 + 列表一次返回）。
- **点行直接下载**：网盘行按确认键不再弹菜单，直接解析直链并下载；分享里多个 APK 判断不了时才弹选包框，选完写回来源并刷新检测。**下载完直接安装，不再弹「安装确认」框。**
- **失败可自证**：失败框底部附「——取直链过程——」最近几跳日志，另有「网页验证下载」兜底。
- 中继与飞飞盘来源**已下线**（蓝奏 302 直链稳定后不再需要中转节点）。
- **菜单精简**：主页菜单键/设置键菜单只留「清理本机已下载」，原「新建子目录」「网盘对比」入口已移除（新建目录仍可用目录条目的长按菜单）。

## ✨ 功能

### 应用安装与更新

- **GitHub Release 批量检测**：拉取仓库最新 Release，按包名与本机已装应用比对版本号，标注「可更新」。
- **WebDAV 仓库**：支持 PROPFIND 列目录、MKCOL 建目录、PUT 上传、GET 下载、DELETE 删除。

---

### GitHub 页直接加网盘来源（v0.2.0 新增）

「GitHub 更新」页的“添加来源”现在两种来源都收，**检测、角标、排序、比较方式完全同一套**：

| 来源写法 | 例子 |
| --- | --- |
| GitHub 仓库 | `chshch1/TV-Store` 或整条 `https://github.com/chshch1/TV-Store/releases` |
| 蓝奏云分享 | `https://wfy.lanzout.com/b0izqfjwb#123456`（`#` 后是提取码） |
| 蓝奏云指定包 | `https://wfy.lanzout.com/b0izqfjwb#123456\|Ku9-release_v7_flow_sign.apk` |

实现要点：

- `NetDiskReleaseFetcher`：一条来源 → 一个包的远程版本。分享里多 APK 时优先**按包名匹配**（逐个直链 + Range 预读包名/版本，每次约 200 KB），匹配不到再退回“只有一个 APK 就用它”，仍不行就报错要求带 `|文件名`。
- `GitHubSourceStore.normalizeSource()`：GitHub 地址归一成 `owner/repo`，网盘链接原样保留，两种都非法才报错。
- `GithubUpdateActivity`：检测分支按来源类型走 `GitHubClient.fetchLatest()` 或 `NetDiskReleaseFetcher.fetch()`，之后统一用 `VersionComparator.compare(本机, 远程)` 出「可升级 / 已最新」；列表副标题显示「蓝奏云分享」。
- 网盘行**点一下就直接下载**（不再弹操作菜单）：没直链时先解析、拿到就开下；分享里多个包无法判断时才退回选包框。下载只用 `RemoteApk`（不走 GitHub 镜像前缀，否则会毁掉网盘直链），**下完直接调系统安装器，不再弹「安装确认」**；蓝奏令牌有时效，失败会自动重解析一次。
- `ApkVersionProbe` 用 HTTP Range 只读 APK 尾部的 EOCD → 中央目录 → `AndroidManifest.xml`（AXML），解析包名 / versionName / versionCode，全程不下载整包，实测 4 次请求、约 140–220 KB。
- `LanzouClient`：文件夹分享页先解 `acw_sc__v2` 挑战拿 Cookie，再从页面 `$.ajax({data:{...}})` 抠出 `fid/uid/puid/t/k`，POST `filemoreajax.php`（必须带 `pg=1`）列文件；直链走新版 `iframe → /ajaxfiles.php` 与旧版 `isngis → /ajaxm.php` 两套流程，密码错时带 `p=` 重试一次。
- `RemoteApk`：封装「可 Range 的远程 APK」，支持探测版本、整包下载（带进度与取消），并对返回 `text/html` 的风控页给出明确报错。
- 判定规则：远程 versionCode > 本机 → 可升级；相等 → 已最新；更小 → 本机更高；本机未装 → 未安装；版本读不到（如蓝奏直链被机房 IP 风控）→ 版本未知，同时显示分享目录名里的版本兜底。

## 🏗️ 目录结构

```text
TV-Store/
├── app/                          Android 应用模块
│   ├── src/main/java/...         原生 Java：列表、安装、更新检测、WebDAV
│   └── src/main/res/             布局、图标、字符串
└── .github/workflows/
    └── build.yml                 构建 / Release APK
```

---

## 🛠️ 技术栈

| 模块 | 方案 |
| :--- | :--- |
| 语言 | Java 8 |
| 网络 | OkHttp 3.12.13（GitHub API、WebDAV、APK 下载） |
| 本地存储 | SharedPreferences（服务器配置、主题、GitHub 通道/Token、应用名记忆表）；已装应用每次现扫，不持久化 |
| UI | 原生 `Activity` + `GridView` / `BaseAdapter`，遥控器方向键控制焦点 |
| 平台 | minSdk 23 / targetSdk 28，Android TV 与电视盒子 |
| 签名 | `keystore/tvwebdavbox.jks`，SHA-256 `3b150796f595b5aa2471b7e5d78e26adb7d07de38e4bcdf6cddb42a9686dd6f5` |
| CI | `build.yml`（构建 / Release） |

---

## 🚀 构建与运行

```bash
# Debug 构建
./gradlew assembleDebug

# Release 构建（需配置签名 keystore）
./gradlew assembleRelease
```

Release APK 挂到 GitHub Releases，电视端通过应用内更新检测或扫码下载安装。

---

## 🔗 关联仓库

- [Csc-TV](https://github.com/chshch1/Csc-TV)：IPTV 播放列表、EPG 节目单与频道台标仓库。
- [TV-Launcher](https://github.com/chshch1/TV-Launcher)：同作者的 Android TV 桌面。
- [Csc-Bus](https://github.com/chshch1/Csc-Bus)：同作者的 Android 实时公交应用。

---

## ⚠️ 免责声明

本工具仅用于个人设备侧载与自用，不内置任何第三方应用内容；APK 来源由用户自行选择并承担风险。

## 📄 许可证

[MIT License](LICENSE)。
