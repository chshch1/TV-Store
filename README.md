<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="76" height="76" alt="软件商店 Logo" />

# 软件商店 · TV-Store

<p align="center">
  <strong>Android TV 应用备份、GitHub 批量更新，以及 IPTV 台标托管仓库</strong>
</p>

<p align="center">
  <a href="https://github.com/chshch1/TV-Store/releases/latest">
    <img src="https://img.shields.io/github/v/release/chshch1/TV-Store?label=Release&color=4A5496&logo=github&style=flat" alt="Release" />
  </a>
  <a href="https://developer.android.com">
    <img src="https://img.shields.io/badge/Platform-Android%206.0%2B-3DDC84?style=flat&logo=android&logoColor=white" alt="Android" />
  </a>
  <a href="https://www.java.com">
    <img src="https://img.shields.io/badge/Java-8-007396?style=flat&logo=openjdk&logoColor=white" alt="Java" />
  </a>
  <a href="https://square.github.io/okhttp/">
    <img src="https://img.shields.io/badge/OkHttp-3.12.13-3E7B27?style=flat" alt="OkHttp" />
  </a>
  <a href="#-许可证">
    <img src="https://img.shields.io/badge/License-Personal%20Use%20Only-9AA5B1?style=flat" alt="License" />
  </a>
</p>

</div>

---

## 📖 项目简介

**TV-Store** 是面向 Android TV / 电视盒子的侧载工具。App 本体把电视上常用的两件事放在同一界面：

- **把本机已装应用备份到自己的 WebDAV 服务器**；
- **按 GitHub 仓库批量检测应用更新、下载并安装。**

仓库同时托管 IPTV 列表使用的频道台标：`tvlogo/` 目录中的 PNG 供 [Heb-Logo](https://github.com/chshch1/Heb-Logo) 的 `hb.m3u`、`fy.m3u`、`cj.m3u` 引用；`sync_icons.py` 只增量补齐缺失台标，不覆盖、不删除已有文件。

工程为纯 Java + 原生控件，不使用 AndroidX、Jetpack Compose 或原生 `.so`；`minSdk 23`、`targetSdk 28`，便于在旧电视盒子上运行。

顶部五个功能入口：

```text
WebDav  │  GitHub  │  备份  │  其它  │  设置
```

---

## ✨ App 功能

### WebDAV 云端首页

- **目录浏览**：通过 `PROPFIND` 列目录，目录优先并按名称排序，显示文件大小与修改时间。
- **下载安装**：流式下载并显示进度；安装失败时按四层链路依次回退：
  `PackageInstaller` 会话 → 显式 `content://` → 隐式 `content://` → 公共下载目录 `file://`。
- **上传与整理**：上传当前目录文件；可在备份页多选本机应用批量上传；支持新建目录和删除，删除前二次确认。
- **云端状态角标**：每个 APK 显示未备份、待上传、需更新、已同步、无法比较或读取失败等状态，并按状态排序。

### 备份页

- 扫描本机已装应用，默认隐藏系统应用，可手动开启显示。
- 每行显示云端版本、本机版本、大小和同步状态。
- 进入页面默认只勾选「待上传」应用；未备份应用只提示状态，避免一次性全选。
- 上传完成后清理云端同应用的旧版本备份，并提示删除数量。

### GitHub 批量更新

- **仓库登记**：选择已装应用并填写 GitHub 仓库；支持 `owner/repo`、完整 URL、release tag URL 和 `.git` 后缀，写入前归一化。
- **并发检测**：多线程拉取各仓库 `releases/latest`，刷新可升级、已安装、未安装、检测失败或预发布状态。
- **版本详情**：查看单个应用的 Release 更新日志和 APK；APK 按架构顺序排列并显示体积，选中后下载安装。
- **下载通道**：支持自动测速、直连和指定镜像；下载失败自动切换通道。镜像侧 403/404 不会中止整批检测。
- **可取消下载**：进度弹窗可通过返回键取消，中止后删除半截文件。
- **可选 Token**：GitHub Token 只发给 `api.github.com`；镜像通道保持匿名，不把令牌交给第三方代理。

### 设置导出与导入

- 设置页提供测试、保存、导出、导入操作；导出文件名固定为 `TVStore_settings.json`。
- 可导出到本机 `Download` 目录或 WebDAV 根目录，导入来源相同。
- 保存内容包括 WebDAV 地址、账号、密码、根目录、忽略证书开关、GitHub 来源表、下载通道、Token、主题和应用名记忆表。
- **备份文件包含密码与 Token 明文**，只能保存在自己信任的位置。

### 播放器、主题与遥控器

- 内置 `VideoView` 播放器，不依赖第三方播放器；遥控器方向键控制进度。
- 浅色 / 深色主题全局生效，并保证浅色下角标可读。
- 未安装文件显示默认图标；已安装应用直接使用系统真实图标。

| 遥控器按键 | 作用 |
| :--- | :--- |
| 方向键 | 移动焦点 |
| 确认键 | 打开、执行或勾选 |
| 菜单键 / 设置键 | 新建目录、删除已下载文件、全选、显示系统应用等 |
| 返回键 | 返回上一级或取消下载 |

---

## 🖼️ 仓库内的台标资源与同步

| 路径 | 作用 |
| :--- | :--- |
| `tvlogo/` | IPTV 频道台标 PNG，供 Heb-Logo 的三路 M3U 引用。 |
| `keep.txt` | 由 Heb-Logo 三路列表提取出的台标保留清单；只用于判断需要补哪些图标，不用于删除。 |
| `sync_icons.py` | 从上游 `taksssss/tv` 图标清单增量下载缺失 PNG；已有同名文件跳过，不覆盖、不删除。 |
| `sync_last.log` | 最近一次图标同步的时间、清单数量、新增数量、失败项和目录总数。 |
| `.github/workflows/sync-icons.yml` | 定时同步作业；每天北京时间 02:00 运行，也支持手动触发或在脚本 / 工作流变更后推送触发。 |

`HEB_TOKEN` 仅用于读取 Heb-Logo 仓库以刷新 `keep.txt`；未配置 Token 时沿用现有 `keep.txt`。同步作业只提交新增台标、保留清单和日志。

---

## 🏗️ 工程结构

```text
app/src/main/java/com/csc/tvstore/
├── MainActivity.java            云端主页：浏览、下载、安装、上传、建目录、角标与遥控器
├── AppListActivity.java         已装应用多选页与批量备份
├── GithubUpdateActivity.java    GitHub 批量更新页：通道、刷新、并发检测与取消
├── GithubDetailActivity.java    单应用版本页：更新日志、APK 列表与下载
├── SettingsActivity.java        服务器配置、主题、设置导出导入
├── LocalPickerActivity.java      本机文件选择器
├── PlayerActivity.java          内置视频播放器
├── WebDavClient.java            PROPFIND / MKCOL / PUT / GET / DELETE
├── GitHubClient.java             Releases / latest 拉取与 Token 隔离
├── GitHubDownloader.java         通道选择、测速、镜像回退、可取消下载
├── GitHubSourceStore.java         包名与 owner/repo 映射
├── ApkInstaller.java             安装封装、降级检查与签名自查
├── InstallResultReceiver.java     PackageInstaller 结果回传
├── SettingsTransfer.java         设置 JSON 导出导入
├── PreferenceStore.java           偏好持久化与应用名记忆表
├── InstalledApp.java / InstalledAppRepository.java  已装应用扫描与图标缓存
├── VersionComparator.java         版本号比较
├── ApkFileNames.java              备份文件名解析与归一化
├── Mojibake.java                  中文文件名乱码修复
├── ThemeHelper.java / UiUtils.java / RoundDialog.java / TopBar.java
├── EntryAdapter.java / AppAdapter.java / FileUtils.java
├── WebDavConfig.java / RemoteEntry.java / RowItem.java
└── LocalFileProvider.java        通过 content:// 暴露下载文件
```

约定：

- UI 使用 Activity 与 `BaseAdapter`；焦点管理集中在页面的 `requestFocus` / `setSelection` 入口。
- 网络线程统一使用后台线程，回主线程时若页面已销毁则丢弃回调。
- 不同功能分开提交，提交信息沿用 `type(scope): 描述`。

---

## 🛠️ 技术栈

| 模块 | 方案 |
| :--- | :--- |
| 语言 | Java 8，D8 desugar 后运行于 API 23 |
| UI | 原生 Activity、GridView / LinearLayout；无 AndroidX、无 Compose |
| 网络 | OkHttp 3.12.13，唯一第三方依赖 |
| 协议 | WebDAV（PROPFIND / MKCOL / PUT / GET / DELETE）、GitHub REST v3 |
| 安装 | `PackageInstaller` 会话与隐式 / 显式 Intent 四层回退 |
| 构建 | Gradle 8.13、AGP 8.6.1、`compileSdk 35`、`buildTools 34.0.0` |
| 兼容 | `minSdk 23`、`targetSdk 28`；无原生库，全 ABI 通用 |

---

## 🚀 构建与运行

### 环境要求

- JDK 17；
- Android SDK：`platforms;android-35`、`build-tools;34.0.0`；
- Android 6.0（API 23）及以上设备。

### 常用命令

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
echo "sdk.dir=$ANDROID_HOME" > local.properties

./gradlew assembleRelease
```

Release 产物：

```text
app/build/outputs/apk/release/TVStore_v<versionName>_release.apk
```

### 版本号规则

- `app/build.gradle` 中的 `versionName`、`versionCode` 是本地构建的权威版本。
- 推送 `vX.Y.Z` tag 时，CI 按 `major * 1000000 + minor * 1000 + patch` 派生 `versionCode`；派生值大于仓库现有代码时采用派生值，否则沿用 `build.gradle`。
- 发版前应同步更新 `build.gradle` 中的版本号；不要把 `versionCode` 改小，否则已装高版本设备会拒绝降级安装。

### CI 工作流

| 工作流 | 触发条件 | 作用 |
| :--- | :--- | :--- |
| `build.yml` → `build` | `v*` tag、push `main` / `master`、PR、手动触发 | 编译 Release APK 并上传 artifact。 |
| `build.yml` → `release` | 仅 `v*` tag | 下载构建产物，创建或更新同名 Release 并补传 APK；附件上传幂等。 |
| `sync-icons.yml` | 每日定时、手动触发、脚本或工作流路径变更 | 增量同步 `tvlogo/`、`keep.txt` 和 `sync_last.log`。 |

默认 WebDAV 配置可由 Secrets 注入：`DAV_URL`、`DAV_USER`、`DAV_PASSWORD`、`DAV_ROOT`、`DAV_INSECURE`；首次启动一次性写入，不覆盖用户已填内容。

---

## 🔐 签名

- 固定签名文件：`keystore/tvwebdavbox.jks`，alias 为 `tvwebdavbox`，格式 PKCS12。
- 本地与 CI 使用同一证书时，产物可以覆盖升级。
- 证书 SHA-256：

```text
3b150796f595b5aa2471b7e5d78e26adb7d07de38e4bcdf6cddb42a9686dd6f5
```

签名口令不写入仓库。`app/build.gradle` 按以下顺序读取：

1. 环境变量 `RELEASE_STORE_PASSWORD` / `RELEASESTOREPASSWORD`，以及对应的 Key 口令变量；
2. System property `releaseStorePassword` / `storePassword` 等；
3. `~/.gradle/gradle.properties` 中的同名属性；
4. keystore 文件路径可由 `RELEASE_STORE_FILE` 指定，默认使用 `keystore/tvwebdavbox.jks`。

缺少口令时自动退回 debug 签名，并在构建日志中提示缺失项。

> 密钥库随仓库提交是为了保证本地与 CI 签名一致。公开仓库意味着他人也能拿到同一证书，因此本项目只适合自用侧载；对外发布应更换不公开的正式证书，代价是已装用户需要卸载重装。

---

## 🌐 常见 WebDAV 服务

| 服务 | 地址示例 | 备注 |
| :--- | :--- | :--- |
| 群晖 WebDAV Server | `http://192.168.1.10:5005` | 端口在套件中配置，路径通常为 `/`。 |
| 坚果云 | `https://dav.jianguoyun.com/dav` | 密码填写应用密码，不是登录密码。 |
| Nextcloud | `https://nas.example.com/remote.php/dav/files/<用户名>` | 远端目录填写 `/`。 |
| Alist | `http://192.168.1.10:5244/dav` | 需要给账号 WebDAV 读写权限。 |
| Nginx DAV | `http://192.168.1.10/dav` | 需要开放 `PUT`、`DELETE`、`MKCOL`、`PROPFIND`。 |

连接失败时按顺序检查：地址与端口 → 账号密码 → 远端根目录是否存在（不存在时逐级 `MKCOL`）→ HTTPS 证书；可临时忽略证书校验以定位问题。目录报 `HTTP 500` 而其他目录正常时，优先检查服务端进程用户对目录的写权限。

---

## 🔍 实现细节

### 四层安装链路

电视安装器常只识别其中一种方式，因此按顺序尝试，任一成功即停止：

```text
PackageInstaller 会话 → 显式 content:// 安装器 → 隐式 content:// → 公共下载目录 file://
```

前两层可回传具体状态码，用于区分用户取消与系统限制。

### 中文文件名兼容

1. 响应体按 `Content-Type: charset`、XML 声明、UTF-8 顺序解码；
2. 文件名取 href 末段并做 percent 还原，UTF-8 失败时再尝试 GBK；
3. 仍无中日韩字符时，按 ISO-8859-1 取字节后重新按 UTF-8 解析；
4. `displayname` 仅作为最后兜底。

### 版本与文件名比较

- 备份文件名约定：`<应用名>_v<版本号>.apk`，例如 `微信_v8.0.42.apk`。
- 版本号按点分段做数值比较，末位补 0：`1.10 > 1.9`，`1.2 == 1.2.0`。
- 应用名中的非法文件名字符和空格归一化为 `_`，保证云端与本地记录对应。

---

## ⚠️ 排查速记

| 现象 | 常见原因与处理 |
| :--- | :--- |
| 安装失败，提示解析软件包有问题 | 安装包被镜像截断，切换通道重新下载；或 APK 与电视 ABI 不匹配。 |
| `INSTALL_FAILED_USER_RESTRICTED` | 未允许未知来源，按弹窗跳转系统设置开启。 |
| 没有可打开文件的应用 | 系统缺少能接管 `content://` 的播放器或安装器。 |
| GitHub 检测全部失败 | 电视直连 GitHub 受限；切换自动通道或指定镜像，必要时填写 Token。 |
| 上传设置报 `HTTP 500` | 服务端目录权限不足，检查目录属主与写权限。 |
| 新包提示版本降级 | 新包 `versionCode` 低于已装版本，提高 `build.gradle` 中的版本代码。 |

---

## ⚠️ 免责声明

项目仅供个人学习与自用，不提供任何担保。APK 来源、WebDAV 服务器和账号密码需自行保证可信；备份文件含密码与 Token 明文，应妥善保管。参考项目的版权归原作者所有。

## 🤝 致谢

- [PushTV](https://github.com/ZhhHugoChang/PushTV)：GitHub 更新检测与下载加速思路。
- 群晖 WebDAV Server、坚果云、Nextcloud、Alist、Nginx DAV：兼容性测试与协议参考。
- [taksssss/tv](https://github.com/taksssss/tv)：台标图标上游清单与素材来源。

## 📄 许可证

本项目未采用开源许可证，保留所有权利，仅供个人学习与自用。

## 🌐 友情链接

- [实时公交 · CzBus](https://github.com/chshch1/Csc-Bus)：同作者的 Android 项目。
- [Heb-Logo](https://github.com/chshch1/Heb-Logo)：引用本仓库台标的 IPTV 列表仓库。
- [LINUX DO](https://linux.do/)：技术交流社区。
