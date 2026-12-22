package com.filelocker;

import android.os.ParcelFileDescriptor;
import com.filelocker.IWatchCallback;

// Runs inside the Shizuku (shell/root) process.
interface IFileService {
    // Transaction id reserved by Shizuku for destroying the user service.
    void destroy() = 16777114;

    int uid() = 1;
    // Returns the read end of a pipe carrying the recursive listing (see TreeWalker.writeScan).
    ParcelFileDescriptor scan(String root) = 2;
    ParcelFileDescriptor openRead(String path) = 3;
    ParcelFileDescriptor openWrite(String path) = 4;

    // Recursive inotify watch; changed files are copied to a stash dir right inside the event thread.
    void startWatch(long watchId, String root, long maxBytes, IWatchCallback cb) = 5;
    void stopWatch(long watchId) = 6;
    void deleteStash(String path) = 7;
}
