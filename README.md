# FileLocker (FileTracker)

Android app that tracks changes (create / modify / delete) in several folders, records each change and backs up every version. Restricted paths (e.g. `/data/data/<pkg>`, `/sdcard/Android/data`) are read through a [Shizuku](https://shizuku.rikka.app/) user service running as shell or root.

## How it works
- `privileged/FileService` (AIDL `IFileService`) runs in the Shizuku process, lists trees and hands out file descriptors.
- `core/Tracker` scans a folder, diffs against the stored snapshot (size + mtime), copies changed files to the backup dir (SHA-256), and writes `ChangeEvent`s to Room. A scan that fails (e.g. permission) never produces false "deleted" events.
- **Realtime**: `core/RecursiveWatcher` runs a recursive inotify watch (inside the Shizuku process for privileged folders). On every create / close-write it immediately copies the file to a stash dir (`/data/local/tmp/filelocker_stash`) on the event thread, then reports the event to the app via `IWatchCallback`; the app moves the stash into the versioned backup. A file written and deleted right away is therefore normally still recovered.
- `service/WatchService` (foreground) consumes realtime events; the N-second polling scan and the 15-minute WorkManager job are the safety net (inotify overflow, service restarts).
- History screen lists events per folder; "恢复此版本" writes a backed-up version back to the original path.

## Build
```
docker run --rm -v "$PWD":/project -v filelocker-gradle:/root/.gradle -w /project mingc/android-build-box:latest \
  bash -c 'echo "sdk.dir=$ANDROID_HOME" > local.properties && gradle --no-daemon :app:assembleDebug'
```
APK: `app/build/outputs/apk/debug/app-debug.apk`. Or open in Android Studio.

## Use
1. Install and start Shizuku (wireless debugging or root), then grant this app permission.
2. Add folders by absolute path, switch monitoring on.

Limits: without root there is no true filesystem-level interception (that would need a FUSE overlay). If a file is deleted before the stash copy finishes, only a "created then deleted" record without content is kept. Files over 16MB are not stashed instantly.

Notes: backups default to `Android/data/com.filelocker/files/backups` (removed on uninstall); files above the size limit are logged but not backed up; changes between two scans that cancel out are not seen (polling, not inotify).
