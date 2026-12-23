# FileTracker

[English](README.md) | [简体中文](README.zh-CN.md)

FileTracker 是一款 Android 应用，用于监控设备上的一个或多个文件夹，记录每一次文件的新建、修改和删除，并为每次变化保留带版本的备份。需要更高权限的目录（例如 `/data/data/<包名>`、`/sdcard/Android/data`）通过 [Shizuku](https://shizuku.rikka.app/) 访问，由其以 `shell`（ADB）或 `root` 身份运行一个轻量服务。

**当前版本：** 1.0.0 &nbsp;|&nbsp; [下载最新版本](https://github.com/Zijian-Zhou/FileTracker/releases/latest)

> **项目状态：** 项目可以成功编译，但尚未在真机上验证，请视为早期版本。

## 安装

1. 在 [Releases](https://github.com/Zijian-Zhou/FileTracker/releases) 页面下载 `FileTracker-1.0.0.apk` 并安装（如有提示，请允许安装未知来源应用）。
2. 安装并启动 [Shizuku](https://shizuku.rikka.app/)，然后向 FileTracker 授权（参见[使用方法](#使用方法)）。

发布版使用项目的发布密钥签名。若设备上已安装用其他密钥签名的版本（例如调试版），需先卸载再安装发布版，反之亦然。

## 功能

- **多文件夹跟踪**，每个文件夹可单独设置访问方式、是否备份以及启用/停用。
- **变更历史**：记录新建、修改、删除，可按类型和文件夹筛选。
- **版本化备份**，附带 SHA-256 校验。仅时间戳变化而内容不变的文件不会重复记录。
- **实时检测**：基于递归 inotify 监听，并在事件发生时立即做暂存复制，因此"写入后很快被删除"的文件通常仍可找回。
- **轮询兜底**：前台服务加每 15 分钟一次的 WorkManager 任务，用于应对 inotify 队列溢出或服务重启。
- **恢复**：可将任意已备份版本写回原路径。
- **备份管理**：清除全部备份、清除单个文件夹的备份、删除单条记录，并可预览备份（文本和图片在应用内显示，其他文件交由外部应用打开）。
- **安全扫描**：无法读取目录时整次扫描会中止并报告错误，不会把访问失败误记为大量删除。
- **界面**：支持中文和英文（跟随系统或手动设置），支持浅色、深色和跟随系统主题。

## 工作原理

| 组件 | 职责 |
|---|---|
| `privileged/FileService` | 由 Shizuku 在特权进程中启动的 AIDL 服务，负责列出目录树、传递文件描述符并承载递归 inotify 监听。 |
| `core/RecursiveWatcher` | 递归 inotify 监听器。在创建/写入完成事件上于事件线程内将文件复制到暂存目录，再上报事件；非特权文件夹也在应用进程内使用它。 |
| `core/Tracker` | 将扫描结果与已存快照（大小和修改时间）比对，生成备份，处理实时事件，并负责恢复与删除。 |
| `core/Realtime` | 为每个启用的文件夹维持一个监听，并在 Shizuku 服务重启后重新建立监听。 |
| `service/WatchService` | 前台服务，运行轮询循环并消费实时事件。 |
| `data/Db` | Room 数据库：文件夹、文件状态快照、变更事件。 |
| `ui/*` | Jetpack Compose 界面。 |

变更备注和错误以与语言无关的代码存储，显示时再翻译，因此切换语言后已有记录也会同步变化。

## 环境要求

- Android 8.0（API 26）及以上。
- 访问受限路径需要 [Shizuku](https://shizuku.rikka.app/) 处于运行状态（无线调试或 root）并已授权本应用。共享存储下的文件夹也可在授予"所有文件访问"后直接访问。
- 编译需要 Docker，或安装有 JDK 17 与 Android SDK 35 的 Android Studio。

## 编译

使用 Docker（无需本地安装 Android SDK）：

```bash
docker run --rm -v "$PWD":/project -v filelocker-gradle:/root/.gradle -w /project \
  mingc/android-build-box:latest bash -c '
    G=/root/.gradle/gradle-8.9
    [ -x $G/bin/gradle ] || { curl -sL https://services.gradle.org/distributions/gradle-8.9-bin.zip -o /tmp/g.zip \
        && unzip -q /tmp/g.zip -d /root/.gradle; }
    echo "sdk.dir=$ANDROID_HOME" > local.properties
    $G/bin/gradle --no-daemon :app:assembleDebug; r=$?; rm -f local.properties; exit $r'
```

调试版 APK 输出到 `app/build/outputs/apk/debug/app-debug.apk`。也可以在 Android Studio 中打开项目并运行 `app`。

### 发布版构建

改用 `:app:assembleRelease` 任务。当项目根目录存在 `keystore.properties` 时会自动签名：

```properties
storeFile=keystore/release.jks
storePassword=<密码>
keyAlias=<别名>
keyPassword=<密码>
```

`keystore.properties` 和 `keystore/` 目录均已排除在版本控制之外。缺少它们时生成的是未签名的 release APK，无法安装。输出文件为 `app/build/outputs/apk/release/app-release.apk`。

## 使用方法

1. 安装并启动 Shizuku，然后打开 FileTracker，点击**请求授权**。
2. 点击 **+**，输入文件夹的绝对路径，选择是否通过 Shizuku 访问以及是否备份每个版本。
3. 首次扫描会把现有文件记录为基线。开启**持续监控**即可在后台持续监视。
4. 进入某个文件夹（或**全部记录**）查看历史。选中一条记录可查看或恢复备份，也可删除该记录。

## 数据与存储

- 备份保存在 `Android/data/com.filelocker/files/backups/<文件夹 id>/`，卸载应用时会一并删除。
- 超过设定上限（默认 100 MB）的文件只记录、不备份；超过 16 MB 的文件不做即时暂存。
- 特权服务使用 `/data/local/tmp/filelocker_stash` 作为临时暂存目录，每个事件处理完后即清理。
- 应用 ID 仍为 `com.filelocker`。

## 已知限制

- 没有 root 时无法做到真正的文件系统层拦截（例如 FUSE 覆盖层）。如果文件在暂存复制完成之前被删除，则只会留下"创建后立即删除"的记录，没有内容。
- 变更检测比较大小和修改时间；内容变化但二者都不变的情况，轮询扫描无法发现。
- 暂存复制在 inotify 事件线程内执行，事件密集爆发时可能延迟或溢出（溢出后会触发重新扫描）。
- 通过 Shizuku 恢复的文件所有者为 `shell` 或 `root`，可能需要自行调整权限。

## 目录结构

```
app/src/main/
├── aidl/com/filelocker/      IFileService、IWatchCallback
├── java/com/filelocker/
│   ├── core/                 Tracker、Realtime、RecursiveWatcher、ShizukuBridge、FileAccess 等
│   ├── data/                 Room 实体、DAO、数据库
│   ├── privileged/           FileService（运行在 Shizuku 进程中）
│   ├── service/              WatchService、BootReceiver、ScanWorker
│   └── ui/                   Compose 界面、ViewModel、备份查看器
└── res/                      字符串（英文、中文）、主题、FileProvider 路径
```
