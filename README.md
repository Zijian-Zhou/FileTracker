# FileTracker

[English](README.md) | [简体中文](README.zh-CN.md)

FileTracker is an Android application that monitors one or more folders on a device, records every file creation, modification and deletion, and keeps a versioned backup of each change. Folders that require elevated privileges (for example `/data/data/<package>` or `/sdcard/Android/data`) are accessed through [Shizuku](https://shizuku.rikka.app/), which runs a small service as `shell` (ADB) or `root`.

**Current version:** 1.0.0 &nbsp;|&nbsp; [Download the latest release](https://github.com/Zijian-Zhou/FileTracker/releases/latest)

> **Status:** the project builds successfully, but it has not yet been validated on physical devices. Treat it as an early release.

## Installation

1. Download `FileTracker-1.0.0.apk` from the [Releases](https://github.com/Zijian-Zhou/FileTracker/releases) page and install it (allow installation from unknown sources if prompted).
2. Install and start [Shizuku](https://shizuku.rikka.app/), then grant it to FileTracker (see [Usage](#usage)).

Release builds are signed with the project's release key. A build signed with a different key (for example a debug build) must be uninstalled before installing a release build, and vice versa.

## Features

- **Multi-folder tracking** with per-folder options (access mode, backup on/off, enable/disable).
- **Change history** for creations, modifications and deletions, filterable by type and by folder.
- **Versioned backups** with SHA-256 checksums. Files that were only touched (same content, new timestamp) are not recorded again.
- **Real-time detection** using recursive inotify watches, with an immediate stash copy so that files that are written and deleted in quick succession can usually still be recovered.
- **Polling fallback** (foreground service plus a 15-minute WorkManager job) to recover from inotify overflow or service restarts.
- **Restore** any backed-up version to its original path.
- **Backup management:** clear all backups, clear the backups of a single folder, delete an individual record, and preview a backup (text and images in-app; other files via an external application).
- **Safe scanning:** a scan that cannot read a directory is aborted and reported, so an access failure is never recorded as mass deletion.
- **Interface:** Chinese and English (follows the system language or can be set manually), light, dark and system themes.

## How it works

| Component | Responsibility |
|---|---|
| `privileged/FileService` | AIDL service started by Shizuku in a privileged process. Lists directory trees, hands out file descriptors, hosts the recursive inotify watcher. |
| `core/RecursiveWatcher` | Recursive inotify watcher. On create/close-write it copies the file into a stash directory on the event thread, then reports the event. Also used in-process for non-privileged folders. |
| `core/Tracker` | Diffs a scan against the stored snapshot (size and modification time), creates backups, applies real-time events, restores and deletes. |
| `core/Realtime` | Keeps one watch per enabled folder alive and re-establishes watches after the Shizuku service restarts. |
| `service/WatchService` | Foreground service that runs the polling loop and consumes real-time events. |
| `data/Db` | Room database: folders, file-state snapshot, change events. |
| `ui/*` | Jetpack Compose user interface. |

Change notes and errors are stored as language-neutral codes and translated when displayed, so switching language also translates existing records.

## Requirements

- Android 8.0 (API 26) or later.
- [Shizuku](https://shizuku.rikka.app/) running (wireless debugging or root) and authorized for this app, for restricted paths. Folders under shared storage can alternatively be accessed directly after granting "All files access".
- To build: Docker, or Android Studio with JDK 17 and Android SDK 35.

## Build

With Docker (no local Android SDK required):

```bash
docker run --rm -v "$PWD":/project -v filelocker-gradle:/root/.gradle -w /project \
  mingc/android-build-box:latest bash -c '
    G=/root/.gradle/gradle-8.9
    [ -x $G/bin/gradle ] || { curl -sL https://services.gradle.org/distributions/gradle-8.9-bin.zip -o /tmp/g.zip \
        && unzip -q /tmp/g.zip -d /root/.gradle; }
    echo "sdk.dir=$ANDROID_HOME" > local.properties
    $G/bin/gradle --no-daemon :app:assembleDebug; r=$?; rm -f local.properties; exit $r'
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Alternatively, open the project in Android Studio and run the `app` configuration.

### Release build

Use the task `:app:assembleRelease` instead. It is signed when a `keystore.properties` file exists in the project root:

```properties
storeFile=keystore/release.jks
storePassword=<password>
keyAlias=<alias>
keyPassword=<password>
```

Both `keystore.properties` and the `keystore/` directory are excluded from version control. Without them the release APK is produced unsigned and cannot be installed. The output is `app/build/outputs/apk/release/app-release.apk`.

## Usage

1. Install and start Shizuku, then open FileTracker and choose **Request permission**.
2. Tap **+**, enter the absolute path of a folder, choose whether to access it through Shizuku and whether to back up each version.
3. The first scan records existing files as a baseline. Enable **Continuous monitoring** to keep watching in the background.
4. Open a folder (or **All records**) to browse its history. Select a record to view or restore the backup, or to delete the record.

## Data and storage

- Backups are stored under `Android/data/com.filelocker/files/backups/<folder id>/` and are removed when the application is uninstalled.
- Files larger than the configured limit (default 100 MB) are recorded but not backed up. Files larger than 16 MB are not stashed instantly.
- The privileged service uses `/data/local/tmp/filelocker_stash` as a temporary stash, which is emptied after each event is processed.
- The application ID remains `com.filelocker`.

## Limitations

- Without root, true file-system-level interception (for example a FUSE overlay) is not possible. If a file is deleted before the stash copy completes, only a "created and deleted" record without content is kept.
- Change detection compares size and modification time; a content change that preserves both is not detected by the polling scan.
- Stash copies run on the inotify event thread, so very large bursts of events may be delayed or overflow (a rescan is then triggered).
- Files restored through Shizuku are owned by the `shell` or `root` user and may need their permissions adjusted.

## Project layout

```
app/src/main/
├── aidl/com/filelocker/      IFileService, IWatchCallback
├── java/com/filelocker/
│   ├── core/                 Tracker, Realtime, RecursiveWatcher, ShizukuBridge, FileAccess, ...
│   ├── data/                 Room entities, DAO, database
│   ├── privileged/           FileService (runs in the Shizuku process)
│   ├── service/              WatchService, BootReceiver, ScanWorker
│   └── ui/                   Compose screens, ViewModel, backup viewer
└── res/                      Strings (en, zh), themes, FileProvider paths
```
