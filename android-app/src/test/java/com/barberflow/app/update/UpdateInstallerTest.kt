package com.barberflow.app.update

import android.app.Application
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateInstallerTest {
    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        UpdateRuntime.resetForTest()
    }

    @Test(timeout = 30_000)
    fun `manifest declares install packages permission and unexported receiver`() {
        @Suppress("DEPRECATION")
        val pkgInfo = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue(
            "AndroidManifest deve declarar REQUEST_INSTALL_PACKAGES",
            "android.permission.REQUEST_INSTALL_PACKAGES" in requested,
        )

        val component = ComponentName(app, UpdateInstallReceiver::class.java)
        @Suppress("DEPRECATION")
        val receiverInfo = app.packageManager.getReceiverInfo(component, 0)
        assertFalse("UpdateInstallReceiver não pode ser exportado", receiverInfo.exported)
    }

    @Test(timeout = 30_000)
    fun `commit pending intent is explicit and uses FLAG_MUTABLE on API 31 plus`() {
        val intent = UpdateInstaller.createCommitIntent(app, expectedVersionCode = 6)
        assertEquals(UpdateInstallReceiver::class.java.name, intent.component?.className)
        assertEquals(UpdateInstaller.ACTION_INSTALL_RESULT, intent.action)
        assertEquals(6, intent.getIntExtra(UpdateInstaller.EXTRA_EXPECTED_VERSION_CODE, -1))

        val flagsApi34 = UpdateInstaller.pendingIntentFlags()
        assertEquals(PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE, flagsApi34)

        val pendingIntent = UpdateInstaller.createCommitPendingIntent(app, sessionId = 42, expectedVersionCode = 6)
        assertNotNull(pendingIntent)
    }

    @Test(timeout = 30_000)
    @Config(sdk = [30])
    fun `commit pending intent omits FLAG_MUTABLE below API 31`() {
        val flagsApi30 = UpdateInstaller.pendingIntentFlags()
        assertEquals(PendingIntent.FLAG_UPDATE_CURRENT, flagsApi30)
        assertEquals(0, flagsApi30 and PendingIntent.FLAG_MUTABLE)

        val pendingIntent = UpdateInstaller.createCommitPendingIntent(app, sessionId = 43, expectedVersionCode = 6)
        assertNotNull(pendingIntent)
    }

    @Test(timeout = 30_000)
    fun `receiver launches Android confirmation intent with NEW_TASK on STATUS_PENDING_USER_ACTION`() {
        val events = mutableListOf<InstallCallbackEvent>()
        UpdateInstaller.setEventListener { events.add(it) }

        val confirmIntent = Intent("android.content.pm.action.CONFIRM_INSTALL")
        val broadcast = Intent(UpdateInstaller.ACTION_INSTALL_RESULT).apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            putExtra(PackageInstaller.EXTRA_SESSION_ID, 77)
            putExtra(Intent.EXTRA_INTENT, confirmIntent)
        }

        UpdateInstallReceiver().onReceive(app, broadcast)

        val started = shadowOf(app).nextStartedActivity
        assertNotNull("receiver deve abrir a tela de confirmação do Android", started)
        assertEquals("android.content.pm.action.CONFIRM_INSTALL", started.action)
        assertTrue(
            "EXTRA_INTENT deve receber FLAG_ACTIVITY_NEW_TASK",
            (started.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0,
        )
        assertEquals(listOf(InstallCallbackEvent.PendingUserAction(77)), events)
    }

    @Test(timeout = 30_000)
    fun `receiver delivers success and mapped failures and ignores foreign actions`() {
        val events = mutableListOf<InstallCallbackEvent>()
        UpdateInstaller.setEventListener { events.add(it) }
        val receiver = UpdateInstallReceiver()

        receiver.onReceive(app, Intent("com.other.ACTION"))
        assertTrue(events.isEmpty())

        receiver.onReceive(
            app,
            Intent(UpdateInstaller.ACTION_INSTALL_RESULT).apply {
                putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS)
                putExtra(PackageInstaller.EXTRA_SESSION_ID, 10)
            },
        )
        receiver.onReceive(
            app,
            Intent(UpdateInstaller.ACTION_INSTALL_RESULT).apply {
                putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_ABORTED)
                putExtra(PackageInstaller.EXTRA_SESSION_ID, 11)
            },
        )
        receiver.onReceive(
            app,
            Intent(UpdateInstaller.ACTION_INSTALL_RESULT).apply {
                putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_STORAGE)
                putExtra(PackageInstaller.EXTRA_SESSION_ID, 12)
            },
        )

        assertEquals(
            listOf(
                InstallCallbackEvent.Succeeded(10),
                InstallCallbackEvent.Failed(11, UpdateFailureReason.INSTALL_CANCELLED),
                InstallCallbackEvent.Failed(12, UpdateFailureReason.STORAGE_FULL),
            ),
            events,
        )
    }

    @Test(timeout = 30_000)
    fun `openUnknownSourcesSettings opens ACTION_MANAGE_UNKNOWN_APP_SOURCES for app package`() {
        assertTrue(UpdateInstaller.openUnknownSourcesSettings(app))
        val started = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, started.action)
        assertEquals(Uri.parse("package:${app.packageName}"), started.data)
    }

    @Test(timeout = 30_000)
    @Config(sdk = [26])
    fun `apk inspector extracts legacy signatures and versionCode on API 26`() {
        val info = PackageInfo().apply {
            packageName = "com.barberflow.app"
            @Suppress("DEPRECATION")
            versionCode = 9
            @Suppress("DEPRECATION")
            signatures = arrayOf(Signature(byteArrayOf(0x01, 0x02, 0x03, 0x04)))
        }

        val extracted = UpdateApkValidator.extractArchiveInfo(info)
        assertNotNull(extracted)
        assertEquals("com.barberflow.app", extracted!!.packageName)
        assertEquals(9L, extracted.versionCode)
        assertEquals(1, extracted.signingCertDigests.size)
        assertEquals(64, extracted.signingCertDigests.single().length)
    }

    @Test(timeout = 30_000)
    fun `apk inspector extracts longVersionCode on API 28 plus`() {
        val info = PackageInfo().apply {
            packageName = "com.barberflow.app"
            longVersionCode = 12L
        }
        assertEquals(12L, UpdateApkValidator.extractLongVersionCode(info))
    }

    @Test(timeout = 30_000)
    fun `shared prefs update check store persists timestamp`() {
        val store = SharedPrefsUpdateCheckStore(app)
        assertEquals(0L, store.readLastCheckMs())
        store.writeLastCheckMs(1_234_567_890L)
        assertEquals(1_234_567_890L, SharedPrefsUpdateCheckStore(app).readLastCheckMs())
    }
}
