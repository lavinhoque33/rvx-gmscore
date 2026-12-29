/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.ui

import android.accounts.Account
import android.content.Context
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.microg.gms.auth.Access
import org.microg.gms.auth.LocalAccess

internal fun Fragment.showAccountDialog(builder: AlertDialog.Builder) {
    val lifecycle = viewLifecycleOwner.lifecycle
    val dialog = builder.create()
    val observer = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) = dialog.dismiss()
    }
    lifecycle.addObserver(observer)
    dialog.setOnDismissListener { lifecycle.removeObserver(observer) }
    dialog.show()
}

object AccountAccess {
    fun summary(context: Context, packageName: String): String {
        val entries = runCatching { LocalAccess.list(context, null, packageName) }
            .getOrElse { return context.getString(R.string.rvx_account_unavailable) }
        if (entries.isEmpty()) return context.getString(R.string.rvx_account_none)

        return buildList {
            if (entries.any { it.grants > 0 }) add(context.getString(R.string.rvx_account_granted))
            if (entries.any { it.cached }) add(context.getString(R.string.rvx_account_cached))
            if (entries.any { it.visible }) add(context.getString(R.string.rvx_account_visible))
        }.joinToString("\n")
    }

    fun review(fragment: Fragment, packageName: String) = show(fragment, null, packageName)

    internal fun review(fragment: Fragment, account: Account) = show(fragment, account, null)

    private fun show(fragment: Fragment, account: Account?, app: String?) {
        val context = fragment.requireContext()
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val entries = withContext(Dispatchers.IO) {
                runCatching { LocalAccess.list(context, account, app) }.getOrNull()
            }
            val dialog = AlertDialog.Builder(context)
                .setTitle(app ?: context.getString(R.string.rvx_account_apps))
                .setNegativeButton(android.R.string.cancel, null)
            if (entries.isNullOrEmpty()) {
                dialog.setMessage(if (entries == null) R.string.rvx_account_unavailable else R.string.rvx_account_none)
            } else {
                val labels = entries.map { entry ->
                    val name = if (app == null) entry.app else entry.account.name
                    name + "\n" + describe(context, entry)
                }
                dialog.setItems(labels.toTypedArray()) { _, index -> confirm(fragment, entries[index], account, app) }
            }
            fragment.showAccountDialog(dialog)
        }
    }

    private fun describe(context: Context, access: Access) = buildList {
        if (access.grants > 0) add(context.getString(R.string.rvx_account_count, access.grants))
        if (access.cached) add(context.getString(R.string.rvx_account_cached))
        if (access.visible) add(context.getString(R.string.rvx_account_visible))
    }.joinToString(" • ")

    private fun confirm(fragment: Fragment, access: Access, account: Account?, app: String?) {
        val context = fragment.requireContext()
        val message = context.getString(R.string.rvx_account_revoke_explain, access.app, access.account.name)
        fragment.showAccountDialog(AlertDialog.Builder(context)
            .setTitle(R.string.rvx_account_revoke)
            .setMessage("${describe(context, access)}\n\n$message")
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.rvx_account_revoke) { _, _ ->
                fragment.viewLifecycleOwner.lifecycleScope.launch {
                    val success = withContext(Dispatchers.IO) {
                        runCatching { LocalAccess.revoke(context, access) }.getOrDefault(false)
                    }
                    val result = if (success) R.string.rvx_account_revoked else R.string.rvx_account_revoke_failed
                    Toast.makeText(context, result, Toast.LENGTH_LONG).show()
                    show(fragment, account, app)
                }
            })
    }
}
