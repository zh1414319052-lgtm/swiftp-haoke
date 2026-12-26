// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.gui;

import android.content.Context;
import android.os.Bundle;
import androidx.appcompat.app.AppCompatActivity;

import be.ppareit.swiftp.R;
import be.ppareit.swiftp.utils.AppLanguageHelper;

public class ManageUsersActivity extends AppCompatActivity {

    @Override
    protected void attachBaseContext(Context newBase) {
        AppLanguageHelper.applyToDefaultLocale();
        super.attachBaseContext(AppLanguageHelper.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.manage_users_layout);
        AppToolbar.install(this);
        setTitle(R.string.manage_users_title);
        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(R.id.manage_users_activity_fragment, UserListFragment.newInstance())
                    .commit();
        }
    }
}
