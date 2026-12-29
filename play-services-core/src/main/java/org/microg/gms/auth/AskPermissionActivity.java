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
import android.text.Html;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;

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
    private ConsentData consentData;
    private String[] permissions;
    private boolean review;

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
        if (data == null || (review && !ConsentRecovery.open(this, request, savedInstanceState != null))) {
            finish();
            return;
        }
        if (!review) ConsentRecovery.dismiss(this, request);
        setContentView(R.layout.ask_permission);
        CharSequence appLabel;
        Drawable appIcon;
        try {
            if (!accountAvailable(data.manager(this))) {
                finish();
                return;
            }
            PackageManager pm = getPackageManager();
            appLabel = pm.getApplicationLabel(pm.getApplicationInfo(data.getRequester(), 0));
            appIcon = pm.getApplicationIcon(data.getRequester());
        } catch (PackageManager.NameNotFoundException | SecurityException | IllegalArgumentException e) {
            Log.w(TAG, "Verification failed");
            finish();
            return;
        }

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
        permissions = data.permissionItems();
        findViewById(android.R.id.button1).setOnClickListener(v -> onAllow());
        findViewById(android.R.id.button2).setOnClickListener(v -> onDeny());
        ((ListView) findViewById(R.id.permissions)).setAdapter(new PermissionAdapter());
    }

    private boolean accountAvailable(AuthManager manager) {
        if (manager.accountExists()) return true;
        AuthDiagnostics.record(this, data.getRequester(), AuthEvent.ACCOUNT_MISSING);
        return false;
    }

    private String approve() throws IOException {
        AuthManager manager = data.manager(this);
        if (!accountAvailable(manager)) return null;
        if (review && !ConsentRecovery.consume(this, getIntent())) return null;
        return manager.requestAfterApproval(data.getLegacy()).auth;
    }

    @Override
    public void finish() {
        if (review) ConsentRecovery.dismiss(this, getIntent());
        super.finish();
    }

    public void onAllow() {
        findViewById(android.R.id.button1).setEnabled(false);
        findViewById(android.R.id.button2).setEnabled(false);
        findViewById(R.id.progress_bar).setVisibility(VISIBLE);
        findViewById(R.id.no_progress_bar).setVisibility(GONE);
        new Thread(() -> {
            try {
                String token = approve();
                runOnUiThread(() -> complete(token));
            } catch (IOException | SecurityException | IllegalArgumentException e) {
                Log.w(TAG, "Token request failed");
                runOnUiThread(this::onDeny);
            }
        }).start();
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

    private String getScopeLabel(String scope) {
        ConsentData.ScopeDetails matched = findScopeDetails(scope);
        if (matched != null && matched.title != null) {
            return matched.title;
        }
        String labelResourceId = "permission_scope_";
        String escapedScope = scope.replace("/", "_").replace("-", "_");
        if (scope.startsWith("https://")) {
            labelResourceId += escapedScope.substring(8);
        } else {
            labelResourceId += escapedScope;
        }
        int labelResource = getResources().getIdentifier(labelResourceId, "string", getPackageName());
        if (labelResource != 0) {
            return getString(labelResource);
        }
        return "unknown";
    }

    private String getScopeDescription(String scope) {
        ConsentData.ScopeDetails matched = findScopeDetails(scope);
        return matched != null ? matched.description : null;
    }

    private ConsentData.ScopeDetails findScopeDetails(String scope) {
        if (consentData == null || scope == null) return null;
        String aliasFull = canonicalOidcScope(scope);
        for (ConsentData.ScopeDetails sd : consentData.scopes) {
            if (scope.equals(sd.id)) return sd;
            if (aliasFull != null && aliasFull.equals(sd.id)) return sd;
        }
        return null;
    }

    private static String canonicalOidcScope(String scope) {
        switch (scope) {
            case "email":
                return "https://www.googleapis.com/auth/userinfo.email";
            case "profile":
                return "https://www.googleapis.com/auth/userinfo.profile";
            default:
                return null;
        }
    }

    private String getServiceLabel(String service) {
        String resource = "permission_service_" + service + "_label";
        int labelResource = getResources().getIdentifier(resource, "string", getPackageName());
        if (labelResource != 0) {
            return getString(labelResource);
        }
        return "unknown";
    }

    private class PermissionAdapter extends BaseAdapter {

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
            String item = getItem(position);
            String label;
            String description;
            if (item.equals("openid") && data.getService().startsWith("audience:server:client_id:")) {
                label = getString(R.string.rvx_review_identity);
                description = null;
            } else if (isOAuth() || data.getService().startsWith("audience:server:client_id:")) {
                label = getScopeLabel(item);
                description = getScopeDescription(item);
            } else {
                label = getServiceLabel(item);
                description = null;
            }
            View view = convertView;
            if (view == null) {
                view = LayoutInflater.from(AskPermissionActivity.this)
                        .inflate(R.layout.ask_permission_list_entry, parent, false);
            }
            ((TextView) view.findViewById(android.R.id.text1)).setText(label);
            TextView textView = (TextView) view.findViewById(android.R.id.text2);
            if (description != null && !description.isEmpty()) {
                textView.setText(Html.fromHtml(description.trim().replace("\n", "<br>")));
                textView.setVisibility(VISIBLE);
            } else {
                textView.setVisibility(GONE);
            }
            return view;
        }
    }
}
