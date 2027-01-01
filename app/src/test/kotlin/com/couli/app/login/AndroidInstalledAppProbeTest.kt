package com.couli.app.login

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** 装了、没装、查不出来是三种结果：只有系统明说没有这个包才算没装，别的失败都是未知。 */
@RunWith(RobolectricTestRunner::class)
class AndroidInstalledAppProbeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun theSystemDecidesWhetherAPackageIsInstalled() {
        val probe = AndroidInstalledAppProbe(context, mapOf(SDK to listOf(FIRST, SECOND)))
        assertEquals(false, probe.installed(SDK))
        shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = SECOND })
        assertEquals(true, probe.installed(SDK))
    }

    @Test
    fun anUnregisteredSdkIsUnknown() {
        assertNull(AndroidInstalledAppProbe(context, emptyMap()).installed(SDK))
    }

    @Test
    fun aFailedLookupIsUnknownAndNeverNotInstalled() {
        for (failure in listOf<Exception>(SecurityException("denied"), IllegalStateException("system server gone"))) {
            assertNull("$failure", probe { throw failure }.installed(SDK))
            assertNull("后一个包查不出来：$failure", probe { throw if (it == FIRST) missing() else failure }.installed(SDK))
        }
    }

    /** 几个包名里装了一个就算装了，前面那个查失败不影响。 */
    @Test
    fun oneInstalledPackageIsEnough() {
        assertEquals(true, probe { if (it == FIRST) throw SecurityException("denied") }.installed(SDK))
        assertEquals(false, probe { throw missing() }.installed(SDK))
    }

    private fun probe(query: (String) -> Unit) = AndroidInstalledAppProbe(context, mapOf(SDK to listOf(FIRST, SECOND)), query = query)

    private fun missing() = PackageManager.NameNotFoundException("missing")

    private companion object {
        const val SDK = "wechat"
        const val FIRST = "com.example.first"
        const val SECOND = "com.example.second"
    }
}
