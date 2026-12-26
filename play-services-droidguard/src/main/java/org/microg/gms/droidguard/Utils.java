/*
 * SPDX-FileCopyrightText: 2022 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.droidguard;

import android.util.Base64;
import android.util.Log;

public class Utils {
    public static final String TAG = "DroidGuardUtils";
    public static byte[] getErrorBytes(String s) {
        Log.w(TAG, "Returning DroidGuard error result");
        return ("ERROR : " + s).getBytes();
    }

    public static String toBase64(byte[] result) {
        return Base64.encodeToString(result, Base64.URL_SAFE + Base64.NO_WRAP + Base64.NO_PADDING);
    }
}
