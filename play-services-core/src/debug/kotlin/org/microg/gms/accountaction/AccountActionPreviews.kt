/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.accountaction

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview

private val exampleActions = mapOf(
    Requirement.ENABLE_CHECKIN to true,
    Requirement.ENABLE_GCM to true,
    Requirement.ALLOW_MICROG_GCM to false,
    Requirement.ENABLE_LOCKSCREEN to false
)

@Preview
@Composable
private fun AccountActionPreview() {
    Content("admin@example.com", exampleActions) {}
}

@Preview
@Composable
private fun InterventionPreview() {
    Column {
        UserInterventionComponents(exampleActions)
        HorizontalDivider()
        UserInterventionComponents(mapOf(Requirement.ENABLE_LOCKSCREEN to false))
    }
}
