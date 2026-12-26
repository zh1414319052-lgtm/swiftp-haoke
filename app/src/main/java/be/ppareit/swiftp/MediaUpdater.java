// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp;

import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.util.Log;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Background media scanner ensuring newly uploaded photos, videos, and audio files
 * appear immediately in Android gallery & music apps (including Android 11+).
 */
public enum MediaUpdater {
    INSTANCE;

    private final static String TAG = MediaUpdater.class.getSimpleName();

    private static final ExecutorService SCAN_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SwiFTP-MediaScan");
        t.setDaemon(true);
        return t;
    });

    private static final Set<String> MEDIA_EXTENSIONS = new HashSet<>(Arrays.asList(
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif", "dng",
            "mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v", "ts",
            "mp3", "flac", "wav", "aac", "ogg", "m4a", "opus", "wma"
    ));

    private static class ScanCompletedListener implements
            MediaScannerConnection.OnScanCompletedListener {
        @Override
        public void onScanCompleted(String path, Uri uri) {
            Log.i(TAG, "Scan completed: " + path + " : " + uri);
        }
    }

    public static boolean isMediaFile(String path) {
        if (path == null) return false;
        int dot = path.lastIndexOf('.');
        if (dot < 0 || dot == path.length() - 1) return false;
        String ext = path.substring(dot + 1).toLowerCase(Locale.ROOT);
        return MEDIA_EXTENSIONS.contains(ext);
    }

    public static void notifyFileCreated(String path) {
        if (path == null || path.isEmpty()) return;
        if (!FsSettings.isAutoMediaScanEnabled()) return;
        // On Android 11+ limit scan to actual media files to avoid scanning temp/binary blobs
        if (Util.useScopedStorage() && !isMediaFile(path)) return;
        SCAN_EXECUTOR.execute(() -> {
            try {
                Log.d(TAG, "Scanning created media file: " + path);
                Context context = App.getAppContext();
                MediaScannerConnection.scanFile(context, new String[]{path}, null,
                        new ScanCompletedListener());
            } catch (Exception e) {
                Log.w(TAG, "Media scan failed for " + path, e);
            }
        });
    }

    public static void notifyFileDeleted(String path) {
        if (path == null || path.isEmpty()) return;
        if (!FsSettings.isAutoMediaScanEnabled()) return;
        if (Util.useScopedStorage() && !isMediaFile(path)) return;
        SCAN_EXECUTOR.execute(() -> {
            try {
                Log.d(TAG, "Scanning deleted media file: " + path);
                Context context = App.getAppContext();
                MediaScannerConnection.scanFile(context, new String[]{path}, null,
                        new ScanCompletedListener());
            } catch (Exception e) {
                Log.w(TAG, "Media scan failed for deleted " + path, e);
            }
        });
    }
}
