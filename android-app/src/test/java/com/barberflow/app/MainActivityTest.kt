package com.barberflow.app

import com.barberflow.app.data.AppDatabase
import org.junit.Assert.assertSame
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MainActivityTest {
    @Test fun `operational activity starts without external credentials`() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { activity ->
            assertFalse(activity.get().isFinishing)
        }
    }
    @Config(sdk = [34])
    @Test fun activityStartsWithInjectedSharedDatabase() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val activity = controller.get()
            assertSame(AppDatabase.open(activity), activity.database)
        } finally { controller.destroy() }
    }
}
