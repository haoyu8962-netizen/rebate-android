package com.couli.core.me

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 「更多服务」的本机缓存（BR-TEXT-28）：只留一份，别的账号、别的环境读不到，清理时一起删。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class MeLocalServicesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs = context.getSharedPreferences(MeLocalStore.NAMESPACE, Context.MODE_PRIVATE)
    private val store = MeLocalStore(context).also { it.clearAll() }

    @Test fun onlyTheSameAccountInTheSameEnvironmentReadsItBack() {
        store.saveServices("prod|user-one", "page-1")
        assertEquals("page-1", MeLocalStore(context).services("prod|user-one"))
        assertNull(store.services("prod|user-two"))
        assertNull(store.services("test|user-one"))
        assertFalse("不存明文账号", prefs.all.values.any { it.toString().contains("user-one") })

        store.saveServices("prod|user-two", "page-2")
        assertNull("只留最近一份", store.services("prod|user-one"))
        assertEquals("page-2", store.services("prod|user-two"))
    }

    @Test fun clearingItKeepsTheDevicePreferences() {
        store.markGuideClosed(7L)
        store.saveServices("prod|user-one", "page-1")
        store.clearServices()
        assertNull(store.services("prod|user-one"))
        assertEquals(7L, store.guideClosedAt())

        store.saveServices("prod|user-one", "page-1")
        store.clearAll()
        assertTrue("撤回同意时一起清空", prefs.all.isEmpty())
    }

    @Test fun anOversizedPageReplacesNothingAndLeavesNothing() {
        store.saveServices("prod|user-one", "page-1")
        store.saveServices("prod|user-one", "x".repeat(65 * 1024))
        assertNull(store.services("prod|user-one"))
    }

    // ---------------------------------------------------------------- 删除没有落盘

    private val main = DiskPrefs()
    private val marks = DiskPrefs()

    /** 存好两项设备级偏好和一页服务，然后让写盘失败。 */
    private fun storeOnAFullDisk(): MeLocalStore =
        MeLocalStore(main, marks).also {
            assertTrue(it.markGuideClosed(7L))
            assertTrue(it.setPersonalization(on = false, now = 8L))
            it.saveServices("prod|user-one", "page-1")
            main.failing = true
        }

    private fun assertDevicePreferencesKept(
        message: String,
        store: MeLocalStore,
    ) {
        assertEquals(message, 7L, store.guideClosedAt())
        assertEquals(message, 8L, store.personalizationChangedAt())
        assertTrue(message, store.personalizationOffNow())
    }

    @Test fun aClearThatDidNotReachTheDiskIsReportedAndTheOldPageIsNotRead() {
        val store = storeOnAFullDisk()
        repeat(2) { round -> assertTrue("第 ${round + 1} 次没写进去都要报失败", runCatching { store.clearServices() }.isFailure) }
        assertTrue("旧内容还在磁盘上", "page-1" in main.disk.values)
        assertNull(store.services("prod|user-one"))
        assertDevicePreferencesKept("同一进程", store)

        val restarted = MeLocalStore(DiskPrefs(main.disk, failing = true), DiskPrefs(marks.disk))
        assertNull("重开之后还没清掉，照样不读", restarted.services("prod|user-one"))
        assertDevicePreferencesKept("重开之后", restarted)
    }

    @Test fun anUnfinishedClearIsCompletedBeforeTheNextRead() {
        val store = storeOnAFullDisk()
        assertTrue(runCatching { store.clearServices() }.isFailure)
        main.failing = false
        assertNull(store.services("prod|user-one"))
        assertFalse("磁盘上的旧内容已经删掉", "page-1" in main.disk.values)
        assertDevicePreferencesKept("补清理只动服务缓存", store)

        store.saveServices("prod|user-two", "page-2")
        assertEquals("之后照常缓存", "page-2", store.services("prod|user-two"))
    }

    @Test fun aWithdrawalFinishesAnUnfinishedClear() {
        val store = storeOnAFullDisk()
        assertTrue(runCatching { store.clearServices() }.isFailure)
        main.failing = false
        store.clearAll()
        assertTrue("撤回同意清空全部", main.disk.isEmpty())
        store.saveServices("prod|user-two", "page-2")
        assertEquals("page-2", store.services("prod|user-two"))
    }

    @Test fun itLeavesWithTheSession() {
        listOf("logout", "account_switch", "session_invalid", "consent_revoked", "env_switch").forEach {
            assertTrue(it, MeLocalData.clearsOn(it, "more_services"))
        }
        assertFalse(MeLocalData.clearsOn("background", "more_services"))
    }
}
