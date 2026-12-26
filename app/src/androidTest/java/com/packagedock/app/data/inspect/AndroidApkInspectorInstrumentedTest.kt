package com.packagedock.app.data.inspect

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AndroidApkInspectorInstrumentedTest {
    @Test
    fun inspectsTheInstalledPackageApk() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        @Suppress("DEPRECATION")
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val sourceDir = requireNotNull(packageInfo.applicationInfo?.sourceDir)
        val report = AndroidApkInspector(context).inspect(File(sourceDir), expectedSha256Hex = null)

        assertEquals("com.packagedock.app", report.packageName)
        assertEquals("0.2.0", report.versionName)
        assertTrue(report.permissions.contains(android.Manifest.permission.INTERNET))
        assertNotNull(report.signerSha256)
        assertFalse(report.isSplit)
        assertNull(report.expectedSha256)
        assertTrue(report.blockers.isEmpty())
        assertTrue(report.fileSizeBytes > 0L)
        assertTrue(report.localSha256.matches(Regex("[0-9a-f]{64}")))
    }
}
