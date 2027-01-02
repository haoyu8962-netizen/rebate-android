package com.couli.app.share

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.me.Me
import com.couli.core.me.MeJson
import com.couli.feature.me.MeSnapshot
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 打开页面之前已经替这个账号读到的本人资料：没有共享资料时直接用，不多取，也不盖掉更新的或别人的。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class KnownProfileTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PromotionFixture(rule) }

    @After fun close() = host.close()

    private fun named(name: String): Me = checkNotNull(MeJson.me(host.profile("nickname" to JsonPrimitive(name))))

    private fun main(action: () -> Unit) {
        rule.runOnUiThread(action)
        rule.waitForIdle()
    }

    @Test fun itIsUsedWithoutAnotherRead() {
        host.start(BACKFILL)
        main { host.deps.repo.reset(host.access.user) }
        val reads = host.sent("getMe").size
        main { host.access.adopt(named("登录时读到的")) }
        assertEquals("登录时读到的", host.access.current()?.nickname)
        assertEquals(MeSnapshot.CONTENT, host.deps.repo.state.value.phase)
        assertTrue(host.access.allows(BACKFILL))
        assertEquals(reads, host.sent("getMe").size)
    }

    @Test fun theSharedProfileWins() {
        host.start(BACKFILL, host.profile("nickname" to JsonPrimitive("后来取到的")))
        main { host.access.adopt(named("登录时读到的")) }
        assertEquals("后来取到的", host.access.current()?.nickname)
    }

    /** 同一个账号重新登录之后，之前那次登录的页面交来的不算。 */
    @Test fun aPreviousLoginCannotHandItOver() {
        host.start(BACKFILL)
        val old = host.access.user
        main {
            host.env.identityFlow.value = old.copy(epoch = old.epoch + 1)
            host.deps.repo.reset(host.env.identity())
            host.access.adopt(named("登录时读到的"))
        }
        assertNull(host.deps.repo.state.value.me)
    }

    /** 本次登录里被拒绝过推广的，用这份资料时推广入口照旧不出。 */
    @Test fun aRefusedPromotionStaysHidden() {
        host.start(BACKFILL)
        main {
            host.deps.repo.reset(host.access.user)
            host.access.restricted()
            host.access.adopt(named("登录时读到的"))
        }
        assertEquals(true, host.access.current()?.hidePromotion)
    }
}
