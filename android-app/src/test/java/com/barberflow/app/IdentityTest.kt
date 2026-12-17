package com.barberflow.app

import com.barberflow.app.update.UpdateDownloader
import org.junit.Assert.assertEquals
import org.junit.Test

class IdentityTest {
    @Test fun appIdentityIsAdegaFlow() {
        assertEquals("com.adegaflow.app", BuildConfig.APPLICATION_ID)
        assertEquals("AdegaFlow", UpdateDownloader.USER_AGENT)
    }
}
