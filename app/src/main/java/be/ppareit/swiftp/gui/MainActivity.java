/*******************************************************************************
 * Copyright (c) 2012-2013 Pieter Pareit.
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * <p>
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 * <p>
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 * <p>
 * Contributors:
 * Pieter Pareit - initial API and implementation
 ******************************************************************************/

package be.ppareit.swiftp.gui;

import androidx.appcompat.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.view.MenuItem;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;

import net.vrallev.android.cat.Cat;

import be.ppareit.swiftp.App;
import be.ppareit.swiftp.R;
import be.ppareit.swiftp.updates.HaokeUpdateManager;
import be.ppareit.swiftp.utils.AppLanguageHelper;

/**
 * Main Activity hosting the Style A Glacial Frosted Home Dashboard and sub-screen Advanced Settings.
 */
public class MainActivity extends AppCompatActivity {

    @Override
    protected void attachBaseContext(Context newBase) {
        AppLanguageHelper.applyToDefaultLocale();
        super.attachBaseContext(AppLanguageHelper.wrap(newBase));
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        Cat.d("created");
        super.onCreate(savedInstanceState);

        setContentView(R.layout.main_layout);
        AppToolbar.install(this, false);
        syncToolbarWithFragment();

        if (App.isFreeVersion() && App.isPaidVersionInstalled()) {
            Cat.d("Running demo while paid is installed");
            AlertDialog ad = new AlertDialog.Builder(this)
                    .setTitle(R.string.demo_while_paid_dialog_title)
                    .setMessage(R.string.demo_while_paid_dialog_message)
                    .setPositiveButton(getText(android.R.string.ok), (d, w) -> finish())
                    .create();
            ad.show();
        }

        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(R.id.main_activity_fragment, new HomeDashboardFragment(), null)
                    .commit();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        HaokeUpdateManager.onHostResume(this);
    }

    @Override
    protected void onPause() {
        HaokeUpdateManager.onHostPause(this);
        super.onPause();
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            getSupportFragmentManager().popBackStack();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void syncToolbarWithFragment() {
        getSupportFragmentManager().registerFragmentLifecycleCallbacks(
                new FragmentManager.FragmentLifecycleCallbacks() {
                    @Override
                    public void onFragmentResumed(@NonNull FragmentManager fm, @NonNull Fragment f) {
                        boolean isSubScreen = f.getTag() != null;
                        View toolbar = findViewById(R.id.my_toolbar);
                        if (toolbar != null) {
                            toolbar.setVisibility(isSubScreen ? View.VISIBLE : View.GONE);
                        }
                        if (isSubScreen) {
                            setTitle(R.string.advanced_settings_label);
                            AppToolbar.showUp(MainActivity.this, true);
                        } else {
                            setTitle(App.isFreeVersion() ? R.string.swiftp_name_free : R.string.swiftp_name);
                            AppToolbar.showUp(MainActivity.this, false);
                        }
                    }
                }, false);
    }
}
