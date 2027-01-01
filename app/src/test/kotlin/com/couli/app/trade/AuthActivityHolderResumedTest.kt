package com.couli.app.trade

import android.app.Activity
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.tradejump.BaichuanAuthResult
import com.couli.core.tradejump.BaichuanSdkPort
import com.couli.core.tradejump.SdkBaichuanAdapter
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * TB-APP-AUTH-AND 评审 r2 N1：[AuthActivityHolder.current] 只给至少 RESUMED 的 Activity（真实 Activity 生命周期）。
 * - h04：挂上但还没 resume、进了 onPause、onStop 都为 null，onResume 之后才有；不是 LifecycleOwner 的看不出来，也为 null；
 * - h05：真实适配层：换人先 logout 那几秒里切到后台，logout 回来不拉起中转页，2 秒没回前台按 NotLaunched 结束；回到前台同页再点照常调起
 *   （单飞已放开）；
 * - h06（D10-3917）：拉起请求到达时 Activity 还在 onPause（中转页刚结束、凑狸页面还没 onResume）：真实 ON_RESUME 到了才拉起，恰一次。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class AuthActivityHolderResumedTest {
    private class Port : BaichuanSdkPort {
        val inits = mutableListOf<() -> Unit>()
        val logouts = mutableListOf<(Boolean) -> Unit>()
        val shownOn = mutableListOf<Any>()

        override fun init(
            onSuccess: () -> Unit,
            onFailure: (code: Int, msg: String?) -> Unit,
        ) {
            inits += onSuccess
        }

        override fun showAuth(
            activity: Any,
            appKey: String,
            onSuccess: (token: String, expire: String?) -> Unit,
            onError: (code: Int, msg: String?) -> Unit,
        ) {
            shownOn += activity
        }

        override fun logout(onDone: (succeeded: Boolean) -> Unit) {
            logouts += onDone
        }
    }

    @Test
    fun h04_onlyAResumedActivityIsCurrent() {
        val holder = AuthActivityHolder()
        val main = Robolectric.buildActivity(ComponentActivity::class.java).create()
        holder.attach(main.get())
        assertNull("onCreate 里挂上、还没 resume：不拉起", holder.current())
        main.start()
        assertNull("只 start", holder.current())
        main.resume()
        assertSame("resume 之后才有", main.get(), holder.current())
        main.pause()
        assertNull("onPause（被盖着）", holder.current())
        main.stop()
        assertNull("onStop（按 Home、锁屏）", holder.current())
        main.restart()
        main.resume()
        assertSame("回到前台又有", main.get(), holder.current())
        val plain = Robolectric.buildActivity(Activity::class.java).setup().get()
        holder.attach(plain)
        assertNull("不是 LifecycleOwner：看不出是否在前台，不拉起", holder.current())
    }

    @Test
    fun h05_goingToTheBackgroundDuringTheLogoutLaunchesNothingAndFreesTheSingleFlight() =
        runTest {
            val port = Port()
            val holder = AuthActivityHolder()
            val main = Robolectric.buildActivity(ComponentActivity::class.java).create()
            holder.attach(main.get())
            main.start().resume().visible()
            val adapter =
                SdkBaichuanAdapter(port, holder::current, { "u-1001" }, main = StandardTestDispatcher(testScheduler))
            holder.listen(adapter::onOverlayGone, adapter::onActivityPaused, adapter::onActivityResumed)
            adapter.initialize()
            port.inits.single()()
            runCurrent()

            val running = start(adapter)
            assertEquals("第一次授权：先 logout", 1, port.logouts.size)
            main.pause()
            main.stop()
            port.logouts.single()(true)
            runCurrent()
            assertFalse("logout 回来时在后台：不拉起，一次性等 onResume（D10-3917）", running.isCompleted)
            advanceTimeBy(SdkBaichuanAdapter.RESUME_WAIT_MILLIS)
            runCurrent()
            assertTrue("2 秒没回前台：结束", running.isCompleted)
            assertEquals("按本端没调起（不排除 sdk_token）", BaichuanAuthResult.NotLaunched, running.getCompleted())
            assertEquals("没有拉起中转页", emptyList<Any>(), port.shownOn)

            main.restart()
            main.resume()
            val again = start(adapter)
            assertFalse("单飞已放开：同页再点不是 busy", again.isCompleted)
            port.logouts.last()(true)
            runCurrent()
            assertEquals("照常调起", listOf<Any>(main.get()), port.shownOn)
        }

    @Test
    fun h06_aRequestArrivingBeforeTheResumeLaunchesOnceOnTheRealResume() =
        runTest {
            val port = Port()
            val holder = AuthActivityHolder()
            val main = Robolectric.buildActivity(ComponentActivity::class.java).create()
            holder.attach(main.get())
            main.start().resume().visible()
            val adapter =
                SdkBaichuanAdapter(port, holder::current, { "u-1001" }, main = StandardTestDispatcher(testScheduler))
            holder.listen(adapter::onOverlayGone, adapter::onActivityPaused, adapter::onActivityResumed)
            adapter.initialize()
            port.inits.single()()
            runCurrent()
            main.pause()
            val running = start(adapter)
            assertEquals("等待期间不碰 SDK", 0, port.logouts.size)
            main.resume()
            runCurrent()
            port.logouts.single()(true)
            runCurrent()
            assertEquals("onResume 之后照常（先 logout 再）调起", listOf<Any>(main.get()), port.shownOn)
            main.pause()
            main.resume()
            runCurrent()
            assertEquals("只调起一次", 1, port.shownOn.size)
            assertFalse(running.isCompleted)
        }

    private fun TestScope.start(adapter: SdkBaichuanAdapter): Deferred<BaichuanAuthResult> {
        val job = backgroundScope.async { adapter.authorize("fixture-sdk-app-key") }
        runCurrent()
        return job
    }
}
