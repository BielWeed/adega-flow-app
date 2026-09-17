package com.barberflow.app

import org.junit.Assert.assertEquals
import org.junit.Test

class EntryPolicyTest {
    @Test fun loadingNeverShowsLoginOrWorkspaceBeforeStorageIsRead() {
        assertEquals(EntryRoute.LOADING, entryRoute(false, false, false))
        assertEquals(EntryRoute.LOADING, entryRoute(false, true, true))
    }
    @Test fun signedInSessionDoesNotRequireNetworkOrLicenseToOpenLocalAgenda() {
        assertEquals(EntryRoute.WORKSPACE, entryRoute(true, true, false))
    }
    @Test fun signedOutSessionShowsLoginUnlessLocalAccessWasExplicitlyChosen() {
        assertEquals(EntryRoute.LOGIN, entryRoute(true, false, false))
        assertEquals(EntryRoute.WORKSPACE, entryRoute(true, false, true))
    }
}
