// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.gui;

import androidx.appcompat.app.AlertDialog;
import android.graphics.Rect;
import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.widget.SwitchCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.floatingactionbutton.FloatingActionButton;

import be.ppareit.swiftp.FsService;
import be.ppareit.swiftp.FsSettings;
import be.ppareit.swiftp.R;
import be.ppareit.swiftp.Util;
import be.ppareit.swiftp.server.UserPermission;
import be.ppareit.swiftp.users.FtpUser;
import be.ppareit.swiftp.users.UserStore;
import be.ppareit.swiftp.utils.AllFilesVolumes;
import be.ppareit.swiftp.utils.ChrootPicker;

public class UserListFragment extends Fragment {

    private static final float KEYBOARD_SCREEN_FRACTION = 0.15f;
    // Upstream #193: allow standard safe ASCII symbols in usernames and strong passwords
    private static final String SAFE_CREDENTIAL_REGEX = "[a-zA-Z0-9._@#!$%^&*+-]{1,64}";

    private ScrollView scrollView;
    private LinearLayout listView;
    private FloatingActionButton addBtn;
    private ViewTreeObserver.OnGlobalLayoutListener keyboardWatcher;

    public static UserListFragment newInstance() {
        return new UserListFragment();
    }

    @Nullable
    @Override
    public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container, Bundle savedInstanceState) {
        View root = inflater.inflate(R.layout.user_list_layout, container, false);
        scrollView = root.findViewById(R.id.user_list_scroll);
        listView = root.findViewById(R.id.user_list);
        addBtn = root.findViewById(R.id.user_add_btn);
        addBtn.setOnClickListener((buttonView) -> addUser());
        keyboardWatcher = () -> updateAddButton(root);
        root.getViewTreeObserver().addOnGlobalLayoutListener(keyboardWatcher);
        refreshUserList();
        return root;
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        View root = getView();
        if (root != null) root.getViewTreeObserver().removeOnGlobalLayoutListener(keyboardWatcher);
    }

    private void updateAddButton(View root) {
        final Rect visible = new Rect();
        root.getWindowVisibleDisplayFrame(visible);
        final int windowHeight = root.getRootView().getHeight();
        if (windowHeight <= 0) return;
        final boolean keyboardVisible =
                windowHeight - visible.height() > windowHeight * KEYBOARD_SCREEN_FRACTION;
        if (keyboardVisible) {
            addBtn.hide();
        } else {
            addBtn.show();
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        commitFocusedField();
    }

    private void commitFocusedField() {
        View focused = listView.findFocus();
        if (focused != null) focused.clearFocus();
    }

    private void addUser() {
        commitFocusedField();
        FtpUser user = new FtpUser(
                freeUsername(),
                UserStore.generateStrongPassword(10),
                UserStore.ALL_ALLOWED_FOLDERS,
                UserPermission.READ_WRITE.getId(),
                true
        );
        UserStore.INSTANCE.add(user);
        FsService.checkUsersAvailable();
        refreshUserList();
        scrollView.post(() -> scrollView.fullScroll(View.FOCUS_DOWN));
    }

    private String freeUsername() {
        String username = "ftp";
        for (int i = 2; UserStore.INSTANCE.user(username) != null; i++) {
            username = "ftp" + i;
        }
        return username;
    }

    private void showDeleteConfirmationDialog(FtpUser item) {
        AlertDialog dialog = new AlertDialog.Builder(getActivity())
                .setMessage(getString(R.string.confirm_delete_message, item.getUsername()))
                .setNegativeButton(android.R.string.no, null)
                .setPositiveButton(android.R.string.yes, (dialogInterface, whichButton) -> {
                    UserStore.INSTANCE.remove(item.getUsername());
                    FsService.checkUsersAvailable();
                    refreshUserList();
                })
                .create();
        dialog.show();
    }

    private void refreshUserList() {
        final LayoutInflater inflater = LayoutInflater.from(getActivity());
        listView.removeAllViews();
        View anonRow = inflater.inflate(R.layout.anon_list_item_layout, listView, false);
        new AnonItemViewHolder(anonRow).show();
        listView.addView(anonRow);
        for (FtpUser user : UserStore.INSTANCE.users()) {
            View row = inflater.inflate(R.layout.user_list_item_layout, listView, false);
            new UserItemViewHolder(row).show(user);
            listView.addView(row);
        }
    }

    private void showToast(int errorResId) {
        Toast.makeText(getActivity(), errorResId, Toast.LENGTH_LONG).show();
    }

    private String permissionLabel(UserPermission permission) {
        switch (permission) {
            case READ_ONLY:
                return getString(R.string.user_perm_read_only);
            case UPLOAD_ONLY:
                return getString(R.string.user_perm_upload_only);
            default:
                return getString(R.string.user_perm_read_write);
        }
    }

    private void chooseChroot(String current, ChrootPicker.OnTextEventListener onChosen) {
        final CharSequence[] items = {
                unrestrictedLabel(),
                getString(R.string.chroot_restrict_to_folder),
        };
        new AlertDialog.Builder(getActivity())
                .setTitle(R.string.chroot_label)
                .setItems(items, (dialog, which) -> {
                    if (which == 0) {
                        onChosen.OnEvent(UserStore.ALL_ALLOWED_FOLDERS);
                        return;
                    }
                    ChrootPicker picker = new ChrootPicker();
                    picker.setOnTextEventListener(onChosen);
                    picker.showFolderPicker(current, null, getContext());
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private String chrootText(String chroot) {
        return chroot.isEmpty() ? unrestrictedLabel() : chroot;
    }

    private String unrestrictedLabel() {
        if (Util.useScopedStorage()) return getString(R.string.chroot_all_allowed_folders);
        final int cards = AllFilesVolumes.cards().size();
        return cards == 0
                ? getString(R.string.chroot_internal_storage)
                : getResources().getQuantityString(R.plurals.chroot_internal_storage_and_cards, cards);
    }

    private void showChrootWarning(TextView warning, String chroot) {
        final boolean stranded = !chroot.isEmpty() && !Util.isPathServed(chroot);
        warning.setVisibility(stranded ? View.VISIBLE : View.GONE);
        if (stranded) warning.setText(getString(R.string.chroot_not_shared, chroot));
    }

    private class AnonItemViewHolder {
        private final SwitchCompat enable;
        private final View details;
        private final TextView chroot;
        private final TextView chrootWarning;
        private final EditText maxConnections;
        private String chrootPath;

        private AnonItemViewHolder(View row) {
            enable = row.findViewById(R.id.anon_enable);
            details = row.findViewById(R.id.anon_details);
            chroot = row.findViewById(R.id.anon_chroot);
            chrootWarning = row.findViewById(R.id.anon_chroot_warning);
            maxConnections = row.findViewById(R.id.anon_max);

            enable.setOnClickListener(v -> toggle(enable.isChecked()));
            chroot.setOnClickListener(v -> pickChroot());
            maxConnections.setOnFocusChangeListener((v, hasFocus) -> {
                if (!hasFocus) commitMaxConnections();
            });
            maxConnections.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId != EditorInfo.IME_ACTION_DONE) return false;
                maxConnections.clearFocus();
                return false;
            });
        }

        private void show() {
            final boolean allowed = FsSettings.allowAnonymous();
            chrootPath = FsSettings.getAnonChroot();
            chroot.setText(chrootText(chrootPath));
            showChrootWarning(chrootWarning, chrootPath);
            maxConnections.setText(String.valueOf(FsSettings.getAnonMaxConNumber()));
            enable.setChecked(allowed);
            details.setVisibility(allowed ? View.VISIBLE : View.GONE);
        }

        private void toggle(boolean allowed) {
            if (allowed && !chrootPath.isEmpty() && !Util.isPathServed(chrootPath)) {
                setChroot(UserStore.ALL_ALLOWED_FOLDERS);
            }
            FsSettings.setAllowAnonymous(allowed);
            FsService.checkUsersAvailable();
            details.setVisibility(allowed ? View.VISIBLE : View.GONE);
        }

        private void pickChroot() {
            chooseChroot(chrootPath, this::setChroot);
        }

        private void setChroot(String path) {
            chrootPath = path;
            chroot.setText(chrootText(path));
            showChrootWarning(chrootWarning, path);
            FsSettings.setAnonChroot(path);
            FsService.checkUsersAvailable();
        }

        private void commitMaxConnections() {
            int max;
            try {
                max = Integer.parseInt(maxConnections.getText().toString().trim());
            } catch (NumberFormatException e) {
                max = 0;
            }
            if (max < 1) max = 1;
            FsSettings.setAnonMaxConNumber(max);
            maxConnections.setText(String.valueOf(max));
        }
    }

    private class UserItemViewHolder {
        private final EditText username, password;
        private final SwitchCompat enabledSwitch;
        private final Button togglePassBtn;
        private final Button genPassBtn;
        private final Button permissionBtn;
        private final TextView chroot;
        private final TextView chrootWarning;
        private FtpUser item;
        private String chrootPath;
        private UserPermission permission = UserPermission.READ_WRITE;
        private boolean enabled = true;
        private boolean passwordVisible = false;

        private UserItemViewHolder(View row) {
            username = row.findViewById(R.id.user_name);
            password = row.findViewById(R.id.user_password);
            enabledSwitch = row.findViewById(R.id.user_enabled_switch);
            togglePassBtn = row.findViewById(R.id.user_toggle_pass_btn);
            genPassBtn = row.findViewById(R.id.user_gen_pass_btn);
            permissionBtn = row.findViewById(R.id.user_permission_btn);
            chroot = row.findViewById(R.id.user_chroot);
            chrootWarning = row.findViewById(R.id.user_chroot_warning);

            username.setOnFocusChangeListener((v, hasFocus) -> {
                if (!hasFocus) commit();
            });
            password.setOnFocusChangeListener((v, hasFocus) -> {
                if (!hasFocus) commit();
            });
            password.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId != EditorInfo.IME_ACTION_DONE) return false;
                password.clearFocus();
                return false;
            });
            enabledSwitch.setOnClickListener(v -> {
                enabled = enabledSwitch.isChecked();
                commit();
            });
            togglePassBtn.setOnClickListener(v -> togglePasswordVisibility());
            genPassBtn.setOnClickListener(v -> {
                String generated = UserStore.generateStrongPassword(12);
                passwordVisible = true;
                applyPasswordMask();
                password.setText(generated);
                commit();
                Toast.makeText(getActivity(), R.string.user_pass_generated, Toast.LENGTH_SHORT).show();
            });
            permissionBtn.setOnClickListener(v -> choosePermission());
            chroot.setOnClickListener(v -> pickChroot());
            row.findViewById(R.id.user_delete_btn)
                    .setOnClickListener(v -> showDeleteConfirmationDialog(item));
        }

        private void togglePasswordVisibility() {
            passwordVisible = !passwordVisible;
            applyPasswordMask();
        }

        private void applyPasswordMask() {
            int selection = password.getSelectionEnd();
            if (passwordVisible) {
                password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
                togglePassBtn.setText(R.string.user_hide_pass);
            } else {
                password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                togglePassBtn.setText(R.string.user_show_pass);
            }
            if (selection >= 0 && selection <= password.length()) {
                password.setSelection(selection);
            }
        }

        private void choosePermission() {
            final UserPermission[] values = {
                    UserPermission.READ_WRITE,
                    UserPermission.READ_ONLY,
                    UserPermission.UPLOAD_ONLY,
            };
            final CharSequence[] labels = {
                    getString(R.string.user_perm_read_write),
                    getString(R.string.user_perm_read_only),
                    getString(R.string.user_perm_upload_only),
            };
            int currentIdx = 0;
            for (int i = 0; i < values.length; i++) {
                if (values[i] == permission) currentIdx = i;
            }
            new AlertDialog.Builder(getActivity())
                    .setTitle(R.string.user_perm_title)
                    .setSingleChoiceItems(labels, currentIdx, (dialog, which) -> {
                        permission = values[which];
                        updatePermissionButton();
                        commit();
                        dialog.dismiss();
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        }

        private void updatePermissionButton() {
            permissionBtn.setText(getString(R.string.user_perm_badge, permissionLabel(permission)));
        }

        private void show(FtpUser user) {
            item = user;
            username.setText(user.getUsername());
            password.setText(user.getPassword());
            applyPasswordMask();
            chrootPath = user.getChroot();
            permission = user.accessPermission();
            enabled = user.getEnabled();
            enabledSwitch.setChecked(enabled);
            updatePermissionButton();
            chroot.setText(chrootText(chrootPath));
            showChrootWarning(chrootWarning, chrootPath);
        }

        private void pickChroot() {
            chooseChroot(chrootPath, path -> {
                chrootPath = path;
                commit();
            });
        }

        private void commit() {
            final String newUsername = username.getText().toString().trim();
            final String newPassword = password.getText().toString().trim();
            final String newChroot = chrootPath;
            final String newPerm = permission.getId();
            if (newUsername.equals(item.getUsername())
                    && newPassword.equals(item.getPassword())
                    && newChroot.equals(item.getChroot())
                    && newPerm.equals(item.getPermission())
                    && enabled == item.getEnabled()) {
                return;
            }
            if (!newUsername.matches(SAFE_CREDENTIAL_REGEX)) {
                showToast(R.string.username_validation_error);
                show(item);
                return;
            }
            if (!newPassword.matches(SAFE_CREDENTIAL_REGEX)) {
                showToast(R.string.password_validation_error);
                show(item);
                return;
            }
            if (newUsername.equalsIgnoreCase("anonymous")) {
                showToast(R.string.username_anonymous_error);
                show(item);
                return;
            }
            if (!newUsername.equals(item.getUsername()) && UserStore.INSTANCE.user(newUsername) != null) {
                showToast(R.string.user_exists_error);
                show(item);
                return;
            }
            FtpUser newItem = new FtpUser(newUsername, newPassword, newChroot, newPerm, enabled);
            show(UserStore.INSTANCE.modify(item.getUsername(), newItem));
            FsService.checkUsersAvailable();
        }
    }
}
