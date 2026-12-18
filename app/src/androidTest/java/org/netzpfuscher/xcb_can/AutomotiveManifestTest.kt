package org.netzpfuscher.xcb_can

import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AutomotiveManifestTest {
    @Test
    fun appIsMarkedDistractionOptimized() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val packageManager = context.packageManager

        val activityInfo = packageManager.getActivityInfo(
            ComponentName(context, MainActivity::class.java),
            PackageManager.GET_META_DATA,
        )
        assertTrue(activityInfo.metaData?.getBoolean("distractionOptimized", false) == true)

        val applicationInfo = packageManager.getApplicationInfo(
            context.packageName,
            PackageManager.GET_META_DATA,
        )
        assertTrue(applicationInfo.metaData?.getBoolean("distractionOptimized", false) == true)
    }

    @Test
    fun runsOnAutomotive() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE))
    }
}
