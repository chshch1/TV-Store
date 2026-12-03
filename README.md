<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="76" height="76" alt="软件商店 Logo" />

# 软件商店 · TV-Store

<p align="center">
  <strong>电视盒子上的 WebDAV 应用备份 + GitHub 批量更新</strong>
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
    <img src="https://img.shields.io/badge/OkHttp-3.12-3E7B27?style=flat" alt="OkHttp" />
  </a>
  <a href="#-许可证">
    <img src="https://img.shields.io/badge/License-Personal%20Use%20Only-9AA5B1?style=flat" alt="License" />
  </a>
</p>

</div>

---

## 📖 项目简介

**软件商店（TV-Store）** 是一款只面向 Android TV / 电视盒子的侧载工具，把电视上难做的两件事放到同一个界面里：**把自己的应用备份到自己的服务器**，以及 **把装在电视上的应用跟着 GitHub 更新**。

纯 Java + 原生控件，零 AndroidX、零 Compose、零 `.so`，整个 APK 不到 1 MB，单包通用所有 ABI。装到 2018 年的老盒子上也不会闪退——因为 `minSdk` 定在 23，`targetSdk` 停在 28，保留旧存储模型，能直接写公共下载目录。

顶栏五个入口，就是全部功能：

```text
WebDav  │  GitHub  │  备份  │  其它  │  设置
```

---

## ✨ 功能

### WebDav（云端首页）

- **目录浏览**：`PROPFIND` 列目录，目录优先 + 中文拼音排序，显示大小与修改时间；两列卡片网格，一行一个焦点。
- **下载与安装**：流式下载，实时进度。装不上时走四层回退链路（会话安装器 → 显式 `content://` → 隐式 `content://` → 公共下载目录 `file://`），并给出未知来源引导。
- **上传**：上传当前目录任意文件；「备份」页可多选本机已装应用批量上传为 `<应用名>_v<版本号>.apk`。
- **云端角标**：每个 APK 标出 `未备份` / `待上传` / `需更新` / `已同步` / `无法比较` / `云端读取失败`，按状态分区排序，一眼能看出哪些还没传。
- **新建与删除**：遥控器菜单键弹出操作；删除有二次确认。

### 备份（应用页）

- 扫描本机已装应用（默认隐藏系统应用，可手动勾选显示）。
- 每个应用一行状态：云端版本、本机版本、大小、角标。
- **进页面只默认勾选「待上传」**（云端有旧版、本机更新的），「未备份」的只做状态提示不勾——避免一进页面就把两三百个应用全选上。
- 上传完自动清掉云端同应用的旧版本备份，提示删了几个。

### GitHub 批量更新

参考 [PushTV](https://github.com/ZhhHugoChang/PushTV) 的更新与下载加速思路，改成**多应用批量模式**。

- **来源登记**：选一个已装应用，填它的 GitHub 仓库。支持 `owner/repo`、完整 URL、`/releases/tag/v1.2.3`、`.git` 后缀，写入前统一归一化。
- **批量检测**：四线程并发拉 `releases/latest`，逐行刷新角标（`可升级` / `已安装` / `未安装` / `检测失败` / `预发布`），结果按「可升级 → 失败 → 未安装 → 已最新」排序。
- **版本详情**：单个应用最多 15 个 release，两列卡片；点进去看更新日志与该版本全部 APK（`legacy → armeabi-v7a → arm64` 排序，带体积），选中即下载安装。
- **下载通道**：`自动`（并发测速直连与 5 个镜像，取最快，缓存 30 分钟）/ `直连` / 指定镜像。失败自动换下一个通道，**镜像级的 403/404 不会中止整批检测**，只有直连 404 才判定仓库不存在。
- **下载可取消**：进度弹窗支持返回键，取消后立即中止并删掉半截文件。
- **GitHub Token（可选）**：填 `ghp_…` / `github_pat_…` 把 API 限额从每小时 60 次提上去。**Token 只发给 `api.github.com`**，镜像通道一律匿名，不把令牌交给第三方代理。

### 设置备份

- 设置页底部一行：**测试 · 保存 · 导出 · 导入**。
- 导出可选本机 `Download` 目录或云端根目录，文件名固定 `TVStore_settings.json`，每次覆盖上一份。
- 导入可选本机文件或云端根目录，导完自动刷新页面与主题。
- 内容：WebDAV 地址 / 账号 / 密码 / 根目录 / 忽略证书、GitHub 来源表、下载通道、Token、主题、应用名记忆表。
- **备份文件含密码与 Token 明文**，请只放在自己可信的位置。

### 播放器与其他

- 内置 `VideoView` 播放器，不依赖第三方播放器，遥控器方向键控制进度。
- 主题深 / 浅色全局生效，`ThemeHelper.tone()` 保证浅色下角标对比度。
- 未安装文件优先显示默认图标，已安装的直接用系统里的真实图标。

### 遥控器操作

| 按键 | 作用 |
| :--- | :--- |
| 方向键 | 移动焦点 |
| 确认键 | 打开 / 执行 / 勾选 |
| 菜单键（或设置键） | 弹出操作菜单：新建目录、删除本地已下载、全选、显示系统应用 |
| 返回键 | 上一级 / 取消下载 |

---

## 🏗️ 工程结构

单模块纯 Java 工程，没有分层框架，文件职责就是它的分层：

```text
app/src/main/java/com/csc/tvstore/
├── MainActivity.java            云端主页：浏览、下载、四层安装、上传、建目录、角标、遥控器
├── AppListActivity.java         已装应用多选页 / 批量备份
├── GithubUpdateActivity.java    GitHub 批量更新页（两栏、通道、刷新、看门狗）
├── GithubDetailActivity.java    单应用版本页（更新日志、安装包、下载）
├── SettingsActivity.java        服务器配置、主题、导出导入
├── LocalPickerActivity.java     本机文件选择器
├── PlayerActivity.java          内置视频播放器
├── WebDavClient.java            PROPFIND / MKCOL / PUT / GET / DELETE
├── GitHubClient.java            releases / latest 拉取（共享 client、Token 隔离）
├── GitHubDownloader.java        通道选择、测速、镜像回退、可取消下载
├── GitHubSourceStore.java       包名 ↔ owner/repo
├── GitHubChannelDialog.java     通道 / Token 对话框
├── ApkInstaller.java            安装器封装与 precheck（降级、签名自查）
├── InstallResultReceiver.java   PackageInstaller 结果回传
├── SettingsTransfer.java        设置导出导入 JSON
├── PreferenceStore.java         偏好持久化（含应用名记忆表）
├── InstalledApp(Repository).java 已装应用扫描与图标缓存
├── VersionComparator.java       版本号比较
├── ApkFileNames.java            备份文件名解析 / 归一化
├── Mojibake.java                中文文件名乱码修复
├── ThemeHelper.java / UiUtils.java / RoundDialog.java / TopBar.java
├── EntryAdapter.java / AppAdapter.java / FileUtils.java
├── WebDavConfig.java / RemoteEntry.java / RowItem.java
└── LocalFileProvider.java       content:// 暴露下载文件
```

约定：

- UI 全在 Activity + `BaseAdapter`，焦点管理集中在 `requestFocus` / `setSelection` 的几处入口。
- 网络线程统一走 `Thread` + `UiUtils.runOnUi()`，后者会在页面已销毁时自动丢弃回调，不碰已消失的 View。
- 不同功能的改动分开提交，提交信息沿用 `type(scope): 描述`。

---

## 🛠️ 技术栈

| 模块 | 方案 |
| :--- | :--- |
| 语言 | Java 8（D8 desugar，可跑在 API 23） |
| UI | 原生 `Activity` + `GridView` / `LinearLayout`，无 AndroidX、无 Compose |
| 网络 | OkHttp 3.12.13（唯一第三方依赖） |
| 协议 | WebDAV（PROPFIND / MKCOL / PUT / GET / DELETE）、GitHub REST v3 |
| 安装 | `PackageInstaller` 会话 + 隐式 / 显式 `Intent` 四层回退 |
| 构建 | Gradle 8.13、AGP 8.6.1、`compileSdk 35` / `buildTools 34.0.0` |
| 兼容 | `minSdk 23` / `targetSdk 28`，无原生库，全 ABI 通用 |

---

## 🚀 构建与运行

### 环境要求

- JDK 17
- Android SDK：`platforms;android-35`、`build-tools;34.0.0`
- Android 6.0（API 23）及以上设备

### 常用命令

```bash
# 本地编译（若 ./gradlew 因证书问题拉不到 distribution，就用本机 gradle）
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
echo "sdk.dir=$ANDROID_HOME" > local.properties

gradle assembleRelease
```

产物：`app/build/outputs/apk/release/TVStore_v<versionName>_release.apk`

### 版本号规则

- `versionCode` 的**唯一权威来源是 `app/build.gradle`**，CI 不会自作主张改它。
- tag 派生时使用公式：`major*1000000 + minor*1000 + patch`，每段上限 999，越界或非纯数字直接失败。
- `versionName` 与 `versionCode` **不强制一一对应**：当前是 `1.1.1` / `1002075`，因为 `versionCode` 要一路高于早先 1.2.x 线积累的号段。发版前把 `build.gradle` 的号 +1 就行，CI 不会改它。
- 发版流程：**改 `versionCode`（+1）与 `versionName` → 提交 → 推 tag**。CI 会把展示名设为 tag 名，`versionCode` 沿用 `build.gradle`，两边打出的包 code 完全一致，可以互相覆盖。
- 不要把 `versionCode` 改小：装过高号的设备会拒装（`INSTALL_FAILED_VERSION_DOWNGRADE`）。

### CI

| 工作流 | 触发 | 作用 |
| :--- | :--- | :--- |
| `build.yml` → `build` | 推 `v*` tag、push main、PR、手动 | 编译 `assembleRelease`，APK 作为 artifact |
| `build.yml` → `release` | 同上（PR 除外） | tag 触发时发布该 tag；push main 时若 `build.gradle` 的版本号还没有对应 Release，**自动建 tag + Release 并上传 APK**；已存在则自动跳过 |

所以日常发版只需要：改版本号 → push。CI 跑完就有一个带安装包的 Release。

默认 WebDAV 配置可由 Secrets 注入：`DAV_URL`、`DAV_USER`、`DAV_PASSWORD`、`DAV_ROOT`、`DAV_INSECURE`，首次启动一次性写入，不覆盖用户已填内容。

---

## 🔐 签名

- 固定签名 `keystore/tvwebdavbox.jks`（alias `tvwebdavbox`，PKCS12），本地与 CI 产出一致，可覆盖升级。
- 证书 SHA-256：

```text
3b150796f595b5aa2471b7e5d78e26adb7d07de38e4bcdf6cddb42a9686dd6f5
```

- **口令不写进仓库**，`app/build.gradle` 按以下顺序回退，命中任一项即可：
  1. 环境变量 `RELEASE_STORE_PASSWORD` / `RELEASESTOREPASSWORD`（同理 `RELEASE_KEY_PASSWORD`）
  2. System property `releaseStorePassword` / `storePassword`
  3. `~/.gradle/gradle.properties` 里的同名键
  4. keystore 路径 `RELEASE_STORE_FILE`，默认 `keystore/tvwebdavbox.jks`
- 一个都没配时自动退回 debug 签名，并在构建日志里告诉缺哪个键、该写在哪一行。

> 密钥库随仓库提交是为了本地与 CI 签名一致。公开仓库意味着别人也能拿到同一张证书，仅适合自用侧载；若要对外发布，应改用一把不公开的正式证书（代价是所有已装用户需卸载重装）。

---

## 🌐 常见 WebDAV 服务器

| 服务 | 地址示例 | 备注 |
| :--- | :--- | :--- |
| 群晖 WebDAV Server | `http://192.168.1.10:5005` | 端口在套件里设，路径通常为 `/` |
| 坚果云 | `https://dav.jianguoyun.com/dav` | 密码填「应用密码」，不是登录密码 |
| Nextcloud | `https://nas.example.com/remote.php/dav/files/<用户名>` | 远端目录填 `/` |
| Alist | `http://192.168.1.10:5244/dav` | 需给账号 WebDAV 读写权限 |
| Nginx DAV | `http://192.168.1.10/dav` | 需开 `PUT DELETE MKCOL PROPFIND` |

连接失败按这个顺序查：地址与端口 → 账号密码 → 远端根目录是否存在（不存在会自动逐级 `MKCOL`）→ HTTPS 证书（可临时勾「忽略证书校验」定位）。

> 目录报 `HTTP 500` 而其他目录正常时，先查服务端权限：WebDAV 进程用户（如 `www-data`）对目标目录需有写权限，否则服务器会把“拒绝写”报成 500。

---

## 🧩 几个实现细节

### 四层安装链路

电视上的安装器经常只认其中一种方式，所以按顺序试：

```text
PackageInstaller 会话 → 显式 content:// 安装器 → 隐式 content:// → 公共下载目录 file://
```

任一成功即停。前两层会回传具体状态码，能区分“用户取消”与“系统限制”。

### 中文文件名乱码

WebDAV 服务端编码不统一的兼容顺序：

1. 响应体按 `Content-Type: charset` → XML 声明 → UTF-8 解码；
2. 文件名取 href 末段并做 percent 还原，UTF-8 还原出替换字符时再用 GBK 还原；
3. 仍无中日韩字符时，按 ISO-8859-1 回退字节后按 UTF-8 重解（修复 `ä¸­æ–‡` 类乱码）；
4. `<displayname>` 只在前三步都拿不到时兜底。

### 版本比较

- 备份文件名约定 `<应用名>_v<版本号>.apk`，如 `微信_v8.0.42.apk`；
- 按点分段做数值比较、末位补 0：`1.10 > 1.9`、`1.2 == 1.2.0`；
- 应用名里的非法文件名字符与空格归一化为 `_`（`Google_Play` ↔ `Google Play`），否则云端与本地对应不上。

---

## 🔍 排查速记

| 现象 | 常见原因 |
| :--- | :--- |
| 安装失败「解析软件包时出现问题」 | 安装包不完整（镜像截断）→ 换通道重下；或 APK 与电视 ABI 不匹配 |
| 「安装被系统限制：INSTALL_FAILED_USER_RESTRICTED」 | 未允许未知来源，按弹窗跳转设置开启 |
| 「没有可以打开该文件的应用」 | 系统里没有能接管 `content://` 的播放器 / 安装器 |
| GitHub 检测全部失败 | 电视直连 GitHub 受限 → 切「自动」或指定镜像；必要时填 Token（只对直连有效） |
| 上传设置报 `HTTP 500` | 服务端目录权限不足，先 `chown` + `chmod 775` |
| 装新包提示版本降级 | `versionCode` 比已装的低，把 `build.gradle` 的号往上加 |

---

## ⚠️ 免责声明

项目仅供个人学习与自用，无任何担保。APK 来源、WebDAV 服务器与账号密码请自行保证可信；备份文件含密码与 Token 明文，请妥善保管。参考项目的版权归原作者所有。

---

## 🤝 致谢

- [PushTV](https://github.com/ZhhHugoChang/PushTV)：GitHub 更新检测与下载加速的原始思路。
- 群晖 WebDAV Server、坚果云、Nextcloud、Alist、Nginx DAV：兼容性测试与协议参考。

---

## 📄 许可证

本项目未采用开源许可证，保留所有权利，仅供个人学习与自用。

---

## 🌐 友情链接

- [实时公交 · CzBus](https://github.com/chshch1/Csc-Bus) —— 同作者的另一个 Android 项目。
- [LINUX DO](https://linux.do/) —— 真诚分享、友好讨论的技术社区。
