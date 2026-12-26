// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.utils;

import android.content.Context;

import net.vrallev.android.cat.Cat;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import be.ppareit.swiftp.App;
import be.ppareit.swiftp.FsSettings;

public class Logging {

    private static final String LOG_FILE_NAME = "connLog";
    private static final long MAX_LOG_BYTES = 128 * 1024L;
    private static final long RETAIN_LOG_BYTES = 64 * 1024L;

    private static final ExecutorService LOG_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SwiFTP-Logger");
        t.setDaemon(true);
        return t;
    });

    private static final Object FILE_LOCK = new Object();

    private boolean logging = true;

    /** Asks the preferences whether logging is on. For callers with no settings to hand. */
    public Logging() {
        initializeLogging();
    }

    /**
     * Told whether logging is on, rather than asking. The server package takes this one, so a
     * session can be built without the preferences behind it. See
     * {@link be.ppareit.swiftp.server.Settings}.
     */
    public Logging(boolean enabled) {
        logging = enabled;
        Cat.d("Logging enabled: " + logging);
    }

    public void initializeLogging() {
        logging = FsSettings.isLoggingEnabled();
        Cat.d("Logging enabled: " + logging);
    }

    public boolean isLoggingEnabled() {
        return logging;
    }

    private void saveLogging(String s) {
        LOG_EXECUTOR.execute(() -> {
            synchronized (FILE_LOCK) {
                controlSizeLocked();
                try (FileOutputStream fos = App.getAppContext().openFileOutput(LOG_FILE_NAME,
                        Context.MODE_PRIVATE | Context.MODE_APPEND)) {
                    fos.write(s.getBytes(StandardCharsets.UTF_8));
                } catch (IOException ignored) {
                }
            }
        });
    }

    public void appendLog(String s) {
        if (isLoggingEnabled()) {
            SimpleDateFormat sdf = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);
            saveLogging(sdf.format(new Date()) + ": " + s + '\n');
        }
    }

    public String readLogFile() {
        if (!FsSettings.isLoggingEnabled() && !logging) return "";
        synchronized (FILE_LOCK) {
            File file = getLogFile();
            if (!file.exists() || file.length() == 0L) return "";
            try (FileInputStream fis = new FileInputStream(file);
                 BufferedReader reader = new BufferedReader(
                         new InputStreamReader(fis, StandardCharsets.UTF_8))) {
                StringBuilder stringBuilder = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    stringBuilder.append(line).append('\n');
                }
                return stringBuilder.toString();
            } catch (Exception ignored) {
            }
            return "";
        }
    }

    /** Clears the stored log file regardless of whether logging is currently enabled. */
    public void clearLog() {
        clearLogFile();
    }

    public static void clearLogFile() {
        LOG_EXECUTOR.execute(() -> {
            synchronized (FILE_LOCK) {
                try (FileOutputStream fos = App.getAppContext().openFileOutput(
                        LOG_FILE_NAME, Context.MODE_PRIVATE)) {
                    fos.write(new byte[0]);
                } catch (IOException ignored) {
                }
            }
        });
    }

    /** Snapshot key used by LogActivity to avoid re-reading unchanged log files every second. */
    public static String getLogSignature() {
        File file = getLogFile();
        if (!file.exists()) return "0:0";
        return file.lastModified() + ":" + file.length();
    }

    private static File getLogFile() {
        return new File(App.getAppContext().getFilesDir(), LOG_FILE_NAME);
    }

    /**
     * Keeps the log bounded by retaining the newest tail instead of wiping all recent context.
     */
    private static void controlSizeLocked() {
        File file = getLogFile();
        long len = file.length();
        if (len < MAX_LOG_BYTES) return;
        try {
            long skip = Math.max(0L, len - RETAIN_LOG_BYTES);
            byte[] tail;
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                raf.seek(skip);
                tail = new byte[(int) (len - skip)];
                raf.readFully(tail);
            }
            int start = 0;
            // Align to next newline boundary so the first retained line is intact.
            for (int i = 0; i < tail.length; i++) {
                if (tail[i] == '\n') {
                    start = i + 1;
                    break;
                }
            }
            try (FileOutputStream fos = App.getAppContext().openFileOutput(
                    LOG_FILE_NAME, Context.MODE_PRIVATE)) {
                if (start < tail.length) {
                    fos.write(tail, start, tail.length - start);
                }
            }
        } catch (IOException ignored) {
            try (FileOutputStream fos = App.getAppContext().openFileOutput(
                    LOG_FILE_NAME, Context.MODE_PRIVATE)) {
                fos.write(new byte[0]);
            } catch (IOException ignoredAgain) {
            }
        }
    }
}
