// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.gui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.text.PrecomputedTextCompat;
import androidx.core.view.MenuProvider;
import androidx.core.widget.TextViewCompat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import be.ppareit.swiftp.FsSettings;
import be.ppareit.swiftp.R;
import be.ppareit.swiftp.utils.AppLanguageHelper;
import be.ppareit.swiftp.utils.Logging;
import be.ppareit.swiftp.utils.Tv;

public class LogActivity extends AppCompatActivity {

    private static final long POLL_INTERVAL_MS = 1500L;

    private boolean isDisplayingLogcat = false;
    private Handler handler;
    private Runnable pollRunnable;
    private ExecutorService loaderExecutor;
    private TextView logTextView;
    private ScrollView logScrollView;
    private volatile boolean loadInFlight = false;
    private volatile String lastSignature = null;
    private String currentLogText = "";

    @Override
    protected void attachBaseContext(Context newBase) {
        AppLanguageHelper.applyToDefaultLocale();
        super.attachBaseContext(AppLanguageHelper.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        setContentView(R.layout.logs_layout);

        AppToolbar.install(this);
        setTitle(R.string.log_title);

        logTextView = findViewById(R.id.logs_textview);
        logScrollView = findViewById(R.id.logs_scrollview);

        if (!Tv.isTv(this)) {
            addMenuProvider(new MenuProvider() {
                @Override
                public void onCreateMenu(@NonNull Menu menu, @NonNull MenuInflater menuInflater) {
                    menuInflater.inflate(R.menu.log_menu, menu);
                }

                @Override
                public void onPrepareMenu(@NonNull Menu menu) {
                    MenuItem toggle = menu.findItem(R.id.action_log_toggle_logcat);
                    if (toggle != null) {
                        toggle.setTitle(isDisplayingLogcat
                                ? R.string.log_display_connection
                                : R.string.display_logcat);
                    }
                }

                @Override
                public boolean onMenuItemSelected(@NonNull MenuItem menuItem) {
                    int id = menuItem.getItemId();
                    if (id == R.id.action_log_copy) {
                        copyCurrentLog();
                        return true;
                    } else if (id == R.id.action_log_clear) {
                        Logging.clearLogFile();
                        lastSignature = null;
                        currentLogText = "";
                        Toast.makeText(LogActivity.this, R.string.log_cleared, Toast.LENGTH_SHORT).show();
                        handler.postDelayed(() -> requestReload(true), 150L);
                        return true;
                    } else if (id == R.id.action_log_toggle_logcat) {
                        isDisplayingLogcat = !isDisplayingLogcat;
                        lastSignature = null;
                        invalidateOptionsMenu();
                        requestReload(true);
                        return true;
                    }
                    return false;
                }
            }, this);
        }

        loaderExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "SwiFTP-LogViewer");
            t.setDaemon(true);
            return t;
        });

        handler = new Handler(Looper.getMainLooper());
        pollRunnable = new Runnable() {
            @Override
            public void run() {
                requestReload(false);
                handler.postDelayed(this, POLL_INTERVAL_MS);
            }
        };
    }

    @Override
    protected void onResume() {
        super.onResume();
        lastSignature = null;
        handler.removeCallbacks(pollRunnable);
        handler.post(pollRunnable);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(pollRunnable);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(pollRunnable);
        if (loaderExecutor != null) {
            loaderExecutor.shutdownNow();
        }
        super.onDestroy();
    }

    private void copyCurrentLog() {
        String textToCopy = currentLogText;
        if (textToCopy == null || textToCopy.trim().isEmpty()) {
            Toast.makeText(this, R.string.log_empty_no_entries, Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.log_title), textToCopy));
            Toast.makeText(this, R.string.log_copied, Toast.LENGTH_SHORT).show();
        }
    }

    private boolean isNearBottom() {
        if (logScrollView == null || logTextView == null) return true;
        int contentHeight = logTextView.getHeight();
        if (contentHeight <= logScrollView.getHeight()) return true;
        int distanceFromBottom = contentHeight - (logScrollView.getScrollY() + logScrollView.getHeight());
        return distanceFromBottom <= (int) (48 * getResources().getDisplayMetrics().density);
    }

    private void requestReload(boolean force) {
        if (loadInFlight || isFinishing() || isDestroyed()) return;
        final boolean showLogcat = isDisplayingLogcat;
        if (!showLogcat && !force) {
            String sig = (FsSettings.isLoggingEnabled() ? "1:" : "0:") + Logging.getLogSignature();
            if (sig.equals(lastSignature)) {
                return;
            }
        }
        loadInFlight = true;
        final boolean shouldStickToBottom = force || isNearBottom();
        final PrecomputedTextCompat.Params textParams = TextViewCompat.getTextMetricsParams(logTextView);

        loaderExecutor.execute(() -> {
            try {
                final String rawText;
                final String displayText;
                final String newSig;
                if (showLogcat) {
                    rawText = getLogcat();
                    displayText = rawText.isEmpty()
                            ? getString(R.string.log_empty_no_entries)
                            : rawText;
                    newSig = null;
                } else {
                    boolean enabled = FsSettings.isLoggingEnabled();
                    newSig = (enabled ? "1:" : "0:") + Logging.getLogSignature();
                    rawText = enabled ? new Logging(true).readLogFile() : "";
                    if (!enabled) {
                        displayText = getString(R.string.log_empty_disabled);
                    } else if (rawText.trim().isEmpty()) {
                        displayText = getString(R.string.log_empty_no_entries);
                    } else {
                        displayText = rawText;
                    }
                }
                final PrecomputedTextCompat precomputed =
                        PrecomputedTextCompat.create(displayText, textParams);
                runOnUiThread(() -> {
                    loadInFlight = false;
                    if (isFinishing() || isDestroyed()) return;
                    if (showLogcat != isDisplayingLogcat) return;
                    lastSignature = newSig;
                    currentLogText = rawText;
                    TextViewCompat.setPrecomputedText(logTextView, precomputed);
                    if (shouldStickToBottom) {
                        logScrollView.post(() -> logScrollView.fullScroll(ScrollView.FOCUS_DOWN));
                    }
                });
            } catch (Exception ignored) {
                loadInFlight = false;
            }
        });
    }

    private String getLogcat() {
        StringBuilder log = new StringBuilder();
        Process process = null;
        try {
            process = Runtime.getRuntime().exec(new String[]{"logcat", "-d", "-t", "300"});
            try (BufferedReader bufferedReader = new BufferedReader(
                    new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = bufferedReader.readLine()) != null) {
                    log.append(line).append('\n');
                }
            }
        } catch (IOException ignored) {
        } finally {
            if (process != null) {
                process.destroy();
            }
        }
        return log.toString();
    }
}
