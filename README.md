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

## ✨ 功能

### 应用安装与更新

- **GitHub Release 批量检测**：拉取仓库最新 Release，按包名与本机已装应用比对版本号，标注「可更新」。
- **本地 APK 扫描**：扫描设备存储里的 APK，读取包名、版本、图标，直接安装。
- **WebDAV 仓库**：支持 PROPFIND 列目录、MKCOL 建目录、PUT 上传、GET 下载、DELETE 删除。

---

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
| 本地存储 | SharedPreferences（已装应用、收藏 / 记录） |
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
