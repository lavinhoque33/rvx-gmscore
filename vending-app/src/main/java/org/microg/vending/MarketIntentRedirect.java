/*
 * SPDX-FileCopyrightText: 2024 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.vending;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

public class MarketIntentRedirect extends Activity {
    private static final String TAG = "IntentForwarder";

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        if (intent != null) {
            try {
                processIntent(intent);
            } catch (Exception e) {
                Log.w(TAG, "Failed forwarding");
            }
        } else {
            Log.w(TAG, "Intent is null, ignoring");
        }
        finish();
    }

    private boolean isNonSelfIntent(@NonNull Intent intent) {
        ResolveInfo resolveInfo = getPackageManager().resolveActivity(intent, 0);
        return resolveInfo != null && resolveInfo.activityInfo != null && !getPackageName().equals(resolveInfo.activityInfo.packageName);
    }

    private void processIntent(@NonNull Intent intent) {
        Log.d(TAG, "Received intent");
        Uri uri = intent.getData();
        if (uri == null && "com.android.finsky.APP_DETAILS_DIALOG".equals(intent.getAction())) {
            // Handle docId extra
            String docId = intent.getStringExtra("docid");
            if (docId != null && docId.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")) {
                uri = new Uri.Builder().scheme("market").authority("details").appendQueryParameter("id", docId).build();
            }
        }
        if (uri == null) return;
        Intent newIntent = new Intent(Intent.ACTION_VIEW);
        newIntent.setData(uri);
        if ("market".equals(uri.getScheme())) {
            try {
                if (isNonSelfIntent(newIntent)) {
                    Log.d(TAG, "Redirecting intent");
                    startActivity(newIntent);
                    return;
                }
            } catch (Exception e) {
                Log.w(TAG, "Failed to redirect intent");
            }
            // Rewrite to market.android.com as there is no handler for market://
            // This allows to always still open in a web browser
            uri = uri.buildUpon()
                    .scheme("https").authority("market.android.com")
                    .encodedPath(uri.getAuthority() + uri.getEncodedPath())
                    .build();
            newIntent.setData(uri);
            Log.d(TAG, "Rewrote redirect target");
        }
        if ("market.android.com".equals(uri.getAuthority()) && uri.getPath() != null && uri.getPath().startsWith("/details")) {
            // Rewrite to play.google.com for better compatibility
            uri = uri.buildUpon()
                    .scheme("https").authority("play.google.com")
                    .encodedPath("/store/apps" + uri.getEncodedPath())
                    .build();
            newIntent.setData(uri);
            Log.d(TAG, "Rewrote redirect target");
        }
        if ("http".equals(uri.getScheme())) {
            // Rewrite to https
            uri = uri.buildUpon().scheme("https").build();
            newIntent.setData(uri);
            Log.d(TAG, "Rewrote redirect target");
        }
        if ("https".equals(uri.getScheme()) && ("play.google.com".equals(uri.getAuthority()) || "market.android.com".equals(uri.getAuthority()))) {
            try {
                if (isNonSelfIntent(newIntent)) {
                    Log.d(TAG, "Redirecting intent");
                    startActivity(newIntent);
                    return;
                }
            } catch (Exception e) {
                Log.w(TAG, "Failed to redirect intent");
                Toast.makeText(this, "Unable to open", Toast.LENGTH_SHORT).show();
            }
        }
        Log.w(TAG, "Intent not forwarded");
    }
}
