/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.gcm;

import org.junit.Test;
import org.microg.gms.gcm.McsService.Route;

import static org.junit.Assert.assertEquals;

public class McsRouteTest {
    @Test
    public void implicitBroadcastOnlyTargetsTheNamedPackage() {
        assertEquals(Route.IMPLICIT, Route.select(true, false, false, false));
        assertEquals(Route.NONE, Route.select(false, false, true, false));
    }

    @Test
    public void protectedBroadcastAllowsOwnReceiverWithoutCategory() {
        assertEquals(Route.OWN, Route.select(true, true, false, false));
    }

    @Test
    public void thirdPartyNeedsBothCategoryAndPermission() {
        assertEquals(Route.NONE, Route.select(false, true, false, false));
        assertEquals(Route.NONE, Route.select(false, true, true, false));
        assertEquals(Route.THIRD_PARTY, Route.select(false, true, true, true));
    }
}
