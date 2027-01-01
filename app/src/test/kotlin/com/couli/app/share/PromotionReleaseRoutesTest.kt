package com.couli.app.share

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture
import com.couli.app.discovery.FAVORITES
import com.couli.app.discovery.HOT_RANK
import com.couli.core.me.MeView
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 正式包没有路由覆盖：分享赚、商品分享、我的收藏、热销榜、补填邀请码都不在可用路由里。
 * 首页、「我的」、商品详情上的入口都按这份可用路由判定，所以正式包里一个都不出现；调试包用状态文件逐个打开。
 * 首页「我的返利」在正式包里照常出现，但只有订单、钱包和邀请好友，没有分享赚和收益看板。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class PromotionReleaseRoutesTest {
    private val pages = listOf(HUB, AppShare.PRODUCT_SHARE_ROUTE, FAVORITES, HOT_RANK, BACKFILL)

    @Test fun withoutAnOverrideNoneOfTheNewPagesIsAvailable() {
        val board = Clipboard0724Fixture(TestScope(), enabled = false)
        try {
            board.routing.availabilityOverrides = { emptySet() }
            val open = board.routing.availableRoutes()
            pages.forEach { assertFalse("$it 不该在正式包里可用", it in open) }
            assertFalse("收益看板不该在正式包里可用", MeView.EARNINGS in open)
            // 路由表确实读到了：已经开放的页面在里面
            assertTrue(listOf("OrderList", "InviteShare", "OrderDetail", MeView.WALLET, "Messages").all { it in open })
            board.routing.availabilityOverrides = { pages.toSet() }
            assertTrue(board.routing.availableRoutes().containsAll(pages))
        } finally {
            board.close()
        }
    }
}
