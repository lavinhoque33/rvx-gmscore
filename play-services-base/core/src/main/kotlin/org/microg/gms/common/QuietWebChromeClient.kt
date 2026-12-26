/*
 * SPDX-FileCopyrightText: 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.common

import android.webkit.ConsoleMessage
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebView

/**
 * Keeps console output of sign-in pages, including page URLs and script errors, out of the system log.
 *
 * JavaScript dialogs are cancelled, as WebView does when no [WebChromeClient] is set.
 */
class QuietWebChromeClient : WebChromeClient() {
    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true

    override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean =
        cancelDialog(result)

    override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean =
        cancelDialog(result)

    override fun onJsPrompt(
        view: WebView?,
        url: String?,
        message: String?,
        defaultValue: String?,
        result: JsPromptResult?
    ): Boolean = cancelDialog(result)

    override fun onJsBeforeUnload(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean =
        cancelDialog(result)

    private fun cancelDialog(result: JsResult?): Boolean {
        result?.cancel()
        return true
    }
}
