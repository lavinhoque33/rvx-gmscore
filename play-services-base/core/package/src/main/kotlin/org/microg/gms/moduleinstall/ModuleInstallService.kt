/*
 * SPDX-FileCopyrightText: 2023 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.moduleinstall

import android.util.Log
import com.google.android.gms.common.Feature
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Status
import com.google.android.gms.common.api.internal.IStatusCallback
import com.google.android.gms.common.internal.ConnectionInfo
import com.google.android.gms.common.internal.GetServiceRequest
import com.google.android.gms.common.internal.IGmsCallbacks
import com.google.android.gms.common.moduleinstall.ModuleAvailabilityResponse
import com.google.android.gms.common.moduleinstall.ModuleAvailabilityResponse.AvailabilityStatus
import com.google.android.gms.common.moduleinstall.ModuleInstallIntentResponse
import com.google.android.gms.common.moduleinstall.ModuleInstallResponse
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusCodes
import com.google.android.gms.common.moduleinstall.internal.ApiFeatureRequest
import com.google.android.gms.common.moduleinstall.internal.IModuleInstallCallbacks
import com.google.android.gms.common.moduleinstall.internal.IModuleInstallService
import com.google.android.gms.common.moduleinstall.internal.IModuleInstallStatusListener
import org.microg.gms.BaseService
import org.microg.gms.common.GmsService
import org.microg.gms.core.pkg.R

private const val TAG = "ModuleInstall"

private const val FACE_DETECTION_FEATURE = "vision.face"

/** Covers detect, crop, enhance, ui, stain and shadow. */
private const val DOCUMENT_SCANNER_FEATURE_PREFIX = "mlkit.docscan."

class ModuleInstallService : BaseService(TAG, GmsService.MODULE_INSTALL) {
    override fun handleServiceRequest(callback: IGmsCallbacks, request: GetServiceRequest, service: GmsService) {
        val hasOpenCvFeatures = resources.getBoolean(R.bool.rvx_opencv_features)
        val binder = ModuleInstallServiceImpl(hasOpenCvFeatures).asBinder()
        callback.onPostInitCompleteWithConnectionInfo(CommonStatusCodes.SUCCESS, binder, ConnectionInfo().apply {
            features = arrayOf(Feature("moduleinstall", 7))
        })
    }
}

class ModuleInstallServiceImpl(private val hasOpenCvFeatures: Boolean) : IModuleInstallService.Stub() {
    override fun areModulesAvailable(callbacks: IModuleInstallCallbacks?, request: ApiFeatureRequest?) {
        Log.d(TAG, "Not yet implemented: areModulesAvailable")

        val response = if (requestsMissingModule(request)) {
            ModuleAvailabilityResponse(false, AvailabilityStatus.STATUS_UNKNOWN_MODULE)
        } else {
            ModuleAvailabilityResponse(true, AvailabilityStatus.STATUS_ALREADY_AVAILABLE)
        }

        runCatching { callbacks?.onModuleAvailabilityResponse(Status.SUCCESS, response) }
    }

    override fun installModules(
        callbacks: IModuleInstallCallbacks?,
        request: ApiFeatureRequest?,
        listener: IModuleInstallStatusListener?
    ) {
        Log.d(TAG, "Not yet implemented: installModules")

        if (requestsMissingModule(request)) {
            runCatching { callbacks?.rejectInstall(request) }
            return
        }

        runCatching { callbacks?.onModuleInstallResponse(Status.SUCCESS, ModuleInstallResponse(0, true)) }
    }

    override fun getInstallModulesIntent(callbacks: IModuleInstallCallbacks?, request: ApiFeatureRequest?) {
        Log.d(TAG, "Not yet implemented: getInstallModulesIntent")

        if (requestsMissingModule(request)) {
            runCatching { callbacks?.onModuleInstallIntentResponse(missingModuleStatus(), null) }
            return
        }

        runCatching { callbacks?.onModuleInstallIntentResponse(Status.CANCELED, ModuleInstallIntentResponse(null)) }
    }

    override fun releaseModules(callback: IStatusCallback?, request: ApiFeatureRequest?) {
        Log.d(TAG, "Not yet implemented: releaseModules")
        runCatching { callback?.onResult(Status.SUCCESS) }
    }

    override fun unregisterListener(callback: IStatusCallback?, listener: IModuleInstallStatusListener?) {
        Log.d(TAG, "Not yet implemented: unregisterListener")
        runCatching { callback?.onResult(Status.SUCCESS) }
    }

    private fun requestsMissingModule(request: ApiFeatureRequest?): Boolean {
        if (hasOpenCvFeatures) return false

        return request?.features.orEmpty().any { feature -> isOpenCvFeature(feature?.name) }
    }

    private fun isOpenCvFeature(featureName: String?): Boolean {
        if (featureName == null) return false

        return featureName == FACE_DETECTION_FEATURE || featureName.startsWith(DOCUMENT_SCANNER_FEATURE_PREFIX)
    }

    /**
     * Clients send deferredInstall() as a non-urgent install request and only handle onStatus() for it.
     * The null response avoids session id 0, which clients read as "already installed".
     */
    private fun IModuleInstallCallbacks.rejectInstall(request: ApiFeatureRequest?) {
        if (request?.urgent == false) {
            onStatus(missingModuleStatus())
        } else {
            onModuleInstallResponse(missingModuleStatus(), null)
        }
    }

    private fun missingModuleStatus() =
        Status(ModuleInstallStatusCodes.UNKNOWN_MODULE, "Module is not included in this edition")
}