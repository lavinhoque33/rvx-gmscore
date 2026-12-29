/*
 * Copyright (C) 2013-2017 microG Project Team
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth;

import android.accounts.AccountAuthenticatorActivity;
import android.accounts.AccountManager;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.gms.R;

import org.microg.gms.people.PeopleManager;

import java.io.IOException;

import static android.accounts.AccountManager.KEY_ACCOUNT_NAME;
import static android.accounts.AccountManager.KEY_ACCOUNT_TYPE;
import static android.accounts.AccountManager.KEY_ANDROID_PACKAGE_NAME;
import static android.accounts.AccountManager.KEY_AUTHTOKEN;
import static android.view.View.GONE;
import static android.view.View.VISIBLE;

public class AskPermissionActivity extends AccountAuthenticatorActivity {
    public static final String EXTRA_CONSENT_DATA = "consent_data";

    private static final String TAG = "GmsAuthAskPermission";
    private ConsentRequest data;
    private boolean review;
    private boolean awaitingChoice;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Intent request = getIntent();
        review = this instanceof ReviewPermissionActivity;
        try {
            if (request != null) data = ConsentRequest.read(request);
        } catch (IllegalArgumentException | SecurityException ignored) {
            // Reject old, incomplete or malformed recovery requests before accepting callbacks.
        }
        if (request != null && (review || data == null || data.getBinding().getRoute() != AuthRoute.ACCOUNT_MANAGER)) {
            request.removeExtra(AccountManager.KEY_ACCOUNT_AUTHENTICATOR_RESPONSE);
        }
        super.onCreate(savedInstanceState);
        if (data == null) {
            finish();
            return;
        }
        if (review) {
            if (!ConsentRecovery.open(this, request, data.getRequester(), savedInstanceState != null)) {
                unavailable();
                return;
            }
        } else {
            ConsentRecovery.handledByClient(this, request);
        }
        setContentView(R.layout.ask_permission);
        CharSequence appLabel;
        Drawable appIcon;
        try {
            if (!accountAvailable(data.manager(this))) {
                verificationFailed();
                finish();
                return;
            }
            PackageManager pm = getPackageManager();
            appLabel = pm.getApplicationLabel(pm.getApplicationInfo(data.getRequester(), 0));
            appIcon = pm.getApplicationIcon(data.getRequester());
        } catch (PackageManager.NameNotFoundException | SecurityException | IllegalArgumentException e) {
            Log.w(TAG, "Verification failed");
            verificationFailed();
            finish();
            return;
        }

        ConsentData consentData = null;
        byte[] encoded = request.getByteArrayExtra(EXTRA_CONSENT_DATA);
        if (encoded != null) {
            try {
                consentData = ConsentData.ADAPTER.decode(encoded);
            } catch (IOException | IllegalArgumentException e) {
                Log.w(TAG, "ConsentData decode failed");
            }
        }

        // This makes the dialog take up the full width
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
        lp.copyFrom(getWindow().getAttributes());
        lp.width = WindowManager.LayoutParams.MATCH_PARENT;
        lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
        getWindow().setAttributes(lp);

        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (data.getBinding().getRoute() == AuthRoute.DIRECT) nm.cancel(data.getRequester(), 0);

        String accountName = data.getAccount().name;
        Bitmap profileIcon = PeopleManager.getOwnerAvatarBitmap(this, accountName, false);

        // receive profile icon
        if (profileIcon != null) {
            ((ImageView) findViewById(R.id.account_photo)).setImageBitmap(profileIcon);
        } else {
            new Thread(() -> {
                Bitmap profileIcon1 = PeopleManager.getOwnerAvatarBitmap(
                        AskPermissionActivity.this, accountName, true);
                runOnUiThread(() -> ((ImageView) findViewById(R.id.account_photo)).setImageBitmap(profileIcon1));
            }).start();
        }

        ((ImageView) findViewById(R.id.app_icon)).setImageDrawable(appIcon);
        int title = isOAuth() ? R.string.ask_scope_permission_title : R.string.ask_service_permission_title;
        String prompt = getString(title, appLabel) + "\n" + accountName;
        ConsentBinding binding = data.getBinding();
        if (binding.getOverridePackage() != null) {
            prompt += "\n" + getString(R.string.rvx_review_override, binding.getRequester(), binding.getTarget());
        } else if (binding.getDelegatee() != null) {
            prompt += "\n" + getString(R.string.rvx_review_delegate, binding.getDelegatee());
        }
        ((TextView) findViewById(R.id.title)).setText(prompt);
        awaitingChoice = true;
        findViewById(android.R.id.button1).setOnClickListener(v -> onAllow());
        findViewById(android.R.id.button2).setOnClickListener(v -> onDeny());
        ListView list = findViewById(R.id.permissions);
        list.setAdapter(new PermissionAdapter(data.getService(), data.permissionItems(), consentData));
    }

    private boolean accountAvailable(AuthManager manager) {
        if (manager.accountExists()) return true;
        AuthDiagnostics.record(this, data.getRequester(), AuthEvent.ACCOUNT_MISSING);
        return false;
    }

    private void unavailable() {
        Toast.makeText(this, R.string.rvx_auth_review_expired, Toast.LENGTH_SHORT).show();
        finish();
    }

    private void verificationFailed() {
        if (review) ConsentRecovery.dismiss(this, getIntent(), false);
        else AuthDiagnostics.record(this, data.getRequester(), AuthEvent.REVIEW_FAILED);
    }

    @Override
    public void finish() {
        if (awaitingChoice) {
            awaitingChoice = false;
            if (review) ConsentRecovery.dismiss(this, getIntent(), true);
            else AuthDiagnostics.record(this, data.getRequester(), AuthEvent.REVIEW_REJECTED);
        }
        super.finish();
    }

    public void onAllow() {
        if (!awaitingChoice) return;
        awaitingChoice = false;
        findViewById(android.R.id.button1).setEnabled(false);
        findViewById(android.R.id.button2).setEnabled(false);
        findViewById(R.id.progress_bar).setVisibility(VISIBLE);
        findViewById(R.id.no_progress_bar).setVisibility(GONE);
        new Thread(this::approve).start();
    }

    private void approve() {
        AuthManager manager;
        String revision;
        try {
            manager = data.manager(this);
            if (!accountAvailable(manager)) {
                verificationFailed();
                runOnUiThread(this::onDeny);
                return;
            }
            // A revocation between claiming the review and starting the network request must still win.
            revision = LocalAccess.approvalRevision(this, data.getAccount(), data.getRequester());
        } catch (SecurityException | IllegalArgumentException e) {
            verificationFailed();
            runOnUiThread(this::onDeny);
            return;
        }
        if (review && !ConsentRecovery.claim(this, getIntent(), data.getRequester())) {
            runOnUiThread(this::unavailable);
            return;
        }
        String token = null;
        try {
            token = manager.requestAfterApproval(data.getLegacy(), revision).auth;
        } catch (IOException | SecurityException | IllegalArgumentException e) {
            Log.w(TAG, "Token request failed");
        } finally {
            if (review) ConsentRecovery.complete(this, getIntent());
        }
        String result = token;
        runOnUiThread(() -> complete(result));
    }

    private void complete(String token) {
        if (isFinishing() || isDestroyed()) return;
        if (!ConsentPolicy.hasValue(token)) {
            onDeny();
            return;
        }
        if (review) {
            finish();
            return;
        }

        Bundle result = new Bundle();
        result.putString(KEY_AUTHTOKEN, token);
        result.putString(KEY_ACCOUNT_NAME, data.getAccount().name);
        result.putString(KEY_ACCOUNT_TYPE, data.getAccount().type);
        result.putString(KEY_ANDROID_PACKAGE_NAME, data.getRequester());
        result.putBoolean(AccountManager.KEY_BOOLEAN_RESULT, true);
        if (data.getBinding().getRoute() == AuthRoute.ACCOUNT_MANAGER) setAccountAuthenticatorResult(result);
        setResult(RESULT_OK, new Intent().putExtras(result));
        finish();
    }

    public void onDeny() {
        if (isFinishing() || isDestroyed()) return;
        setResult(RESULT_CANCELED);
        finish();
    }

    private boolean isOAuth() {
        return data.getService().startsWith("oauth2:") || data.getService().startsWith("oauth:");
    }

    private static class PermissionAdapter extends BaseAdapter {
        private final String service;
        private final String[] permissions;
        private final ConsentData consentData;

        PermissionAdapter(String service, String[] permissions, ConsentData consentData) {
            this.service = service;
            this.permissions = permissions;
            this.consentData = consentData;
        }

        @Override
        public int getCount() {
            return permissions.length;
        }

        @Override
        public String getItem(int position) {
            return permissions[position];
        }

        @Override
        public long getItemId(int position) {
            return getItem(position).hashCode();
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Context context = parent.getContext();
            PermissionLabel item = PermissionLabel.resolve(service, getItem(position), consentData);
            String label = item.title;
            String description = item.description;
            if (label == null && item.resource != null) {
                int resource = context.getResources().getIdentifier(item.resource, "string", context.getPackageName());
                if (resource != 0) label = context.getString(resource);
            }
            if (label == null) {
                if (item.unverifiedCategory != 0) {
                    label = context.getString(R.string.rvx_review_unverified_category, position + 1,
                            context.getString(item.unverifiedCategory));
                } else if (item.product != null) {
                    label = context.getString(R.string.rvx_review_unverified_product, position + 1, item.product);
                } else {
                    label = context.getString(R.string.rvx_review_unverified, position + 1);
                }
                if (description == null) description = context.getString(R.string.rvx_review_unverified_description);
            }

            View view = convertView;
            if (view == null) {
                view = LayoutInflater.from(context)
                        .inflate(R.layout.ask_permission_list_entry, parent, false);
            }
            ((TextView) view.findViewById(android.R.id.text1)).setText(label);
            TextView textView = (TextView) view.findViewById(android.R.id.text2);
            textView.setText(description);
            textView.setVisibility(description == null ? GONE : VISIBLE);
            return view;
        }
    }
}
