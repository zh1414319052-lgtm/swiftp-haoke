// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.gui;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import be.ppareit.swiftp.App;
import be.ppareit.swiftp.BuildConfig;
import be.ppareit.swiftp.R;
import be.ppareit.swiftp.updates.HaokeUpdateManager;
import be.ppareit.swiftp.utils.AppLanguageHelper;
import be.ppareit.swiftp.utils.Tv;

/**
 * About, Open-Source Attribution, Haoke Tools entry & Signed Update Checker screen.
 */
public class AboutActivity extends AppCompatActivity {

    @Override
    protected void attachBaseContext(Context newBase) {
        AppLanguageHelper.applyToDefaultLocale();
        super.attachBaseContext(AppLanguageHelper.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        setContentView(R.layout.about_layout);

        AppToolbar.install(this);
        setTitle(R.string.about);

        TextView appNameText = findViewById(R.id.about_app_name);
        appNameText.setText(App.isFreeVersion() ? R.string.swiftp_name_free : R.string.swiftp_name);

        TextView packageNameText = findViewById(R.id.about_package_name);
        packageNameText.setText(BuildConfig.APPLICATION_ID + " (" + BuildConfig.FLAVOR + ")");

        TextView versionInfoText = findViewById(R.id.about_version_info);
        versionInfoText.setText(BuildConfig.VERSION_NAME + " · " + BuildConfig.VERSION_CODE
                + " (Android " + Build.VERSION.RELEASE + ")");

        View checkUpdateBtn = findViewById(R.id.about_check_update_btn);
        if (checkUpdateBtn != null) {
            checkUpdateBtn.setOnClickListener(v -> HaokeUpdateManager.checkManual(this));
        }

        View haokeToolsBtn = findViewById(R.id.about_haoke_tools_url);
        if (haokeToolsBtn != null) {
            if (Tv.isTv(this)) {
                haokeToolsBtn.setFocusable(false);
            } else {
                haokeToolsBtn.setOnClickListener(v -> openExternalUrl(HaokeUpdateManager.DETAIL_PAGE_URL));
            }
        }

        TextView sourceRepoView = findViewById(R.id.about_haoke_source_repo);
        if (sourceRepoView != null) {
            if (Tv.isTv(this)) {
                showAsText(sourceRepoView);
            } else {
                sourceRepoView.setOnClickListener(v -> openExternalUrl(HaokeUpdateManager.SOURCE_REPO_URL));
            }
        }

        if (Tv.isTv(this)) {
            showAsText(findViewById(R.id.about_url));
            showAsText(findViewById(R.id.about_license_url));
            TextView feedbackText = findViewById(R.id.about_feedback_text);
            feedbackText.setText(getString(R.string.about_feedback_text,
                    getString(R.string.feedback_address)));
            findViewById(R.id.about_feedback).setVisibility(View.VISIBLE);
        }
    }

    private void openExternalUrl(String url) {
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        intent.addCategory(Intent.CATEGORY_BROWSABLE);
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.about_open_browser_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private static void showAsText(TextView link) {
        if (link == null) return;
        link.setAutoLinkMask(0);
        link.setText(link.getText().toString());
        link.setMovementMethod(null);
        link.setFocusable(false);
    }
}
