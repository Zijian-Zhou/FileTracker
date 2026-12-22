package com.filelocker;

// Implemented by the app, called from the Shizuku process for every inotify event.
oneway interface IWatchCallback {
    // kind: see WatchKinds. stash = absolute path of an instant copy made by the service (or null).
    void onEvent(long watchId, int kind, String rel, boolean isDir, long size, long mtime, String stash);
    void onOverflow(long watchId);
}
