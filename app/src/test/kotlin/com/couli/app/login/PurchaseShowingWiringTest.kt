package com.couli.app.login

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.clipboard.ClipboardReviewLogin0724Graph
import com.couli.app.clipboard.ClipboardReviewLogin0724Wire
import com.couli.app.trade.AppTrade
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 登录侧知不知道屏上有购买弹层，接的是真实 AppModule：点了购买就有，取消或离开那一页就没有。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], shadows = [ClipboardReviewLogin0724Wire::class, ClipboardReviewCipher0724::class])
class PurchaseShowingWiringTest {
    @Test
    fun theLoginSideSeesThePurchaseOnScreen() {
        ClipboardReviewLogin0724Graph().use { graph ->
            assertFalse("还没点购买", graph.login.purchaseShowing())
            val trade = tradeOf(graph)
            val page = trade.purchaseController(purchasePage(trade), CoroutineScope(NeverRuns))
            assertFalse("只是开着能买的页面", graph.login.purchaseShowing())
            page.buy(PostLoginPurchase.CARD, null)
            assertTrue("正在打开购买", graph.login.purchaseShowing())
            page.cancelLoading()
            assertFalse("取消了", graph.login.purchaseShowing())
            page.buy(PostLoginPurchase.CARD, null)
            assertTrue("再点一次", graph.login.purchaseShowing())
            trade.release(page)
            assertFalse("离开了那一页", graph.login.purchaseShowing())
        }
    }

    /** [graph] 里由 AppModule 建好的那个 AppTrade（冻结的底座没有公开它）。 */
    private fun tradeOf(graph: ClipboardReviewLogin0724Graph): AppTrade =
        ClipboardReviewLogin0724Graph::class.java
            .getDeclaredField("trade")
            .apply { isAccessible = true }
            .get(graph) as AppTrade

    /** 请求停在「已发出、没有回包」。 */
    private object NeverRuns : CoroutineDispatcher() {
        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) = Unit
    }
}
