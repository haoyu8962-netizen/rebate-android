package com.couli.app.discovery

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.share.PromotionFixture
import com.couli.app.share.PromotionFixture.Companion.card
import com.couli.app.share.PromotionFixture.Companion.json
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 热销榜整页截图（design/specs/app-hot-rank-list.md §1）。商品、销量和金额都是本机样例。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1000dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HotRankSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PromotionFixture(rule) }
    private val source = DiscoverySource.Hot("jd")
    private val categories = listOf("美妆个护", "食品生鲜", "家居日用").mapIndexed { index, name -> RankCategory("$index", name) }

    @After fun close() = host.close()

    private fun item(
        rank: Int,
        title: String,
        sales: String? = null,
        coupon: Boolean = true,
    ): DiscoveryItem.Product {
        val raw = card("jd:$rank", title)
        val plain = raw.replace("\"coupon_fen\":1000", "\"coupon_fen\":0").replace("\"final_price_fen\":7900", "\"final_price_fen\":8900")
        return DiscoveryItem.Product(json(if (coupon) raw else plain.replace("\"price_basis\"", "\"price_basis.general\"")), rank, sales)
    }

    private val full =
        DiscoveryState(
            source,
            DiscoveryPhase.READY,
            categories,
            listOf(
                item(1, "山茶保湿精华 30ml × 3 支", "1.2万+"),
                item(2, "原味即食燕麦片 800g", coupon = false),
                item(3, "手编收纳篮 一对装，可放在衣柜和书架里的大号款", "8000+"),
                item(4, "青瓷手绘花朵马克杯 350ml", "500+"),
            ),
            channel = "sales",
        )

    @Test fun light() = page("HotRank-light", full)

    @Test fun dark() = page("HotRank-dark", full, dark = true)

    @Test
    @Config(qualifiers = "w390dp-h2400dp-xhdpi")
    fun font200() = page("HotRank-font200-w390", full, fontScale = 2f)

    @Test
    @Config(qualifiers = "w320dp-h2400dp-xhdpi")
    fun narrowFont200() = page("HotRank-font200-w320", full, fontScale = 2f)

    /** 被过滤的名次空着，不补号。 */
    @Test fun gap() = page("HotRank-gap", full.copy(items = listOf(item(2, "建筑图鉴"), item(5, "园艺图鉴", "82"), item(23, "鸟类图鉴"))))

    @Test fun paused() = page("HotRank-paused", full, status = "maintenance")

    @Test fun emptyCategory() =
        page(
            "HotRank-empty",
            full.copy(source = source.copy(category = "1"), items = emptyList(), channel = "sales"),
        )

    @Test fun unavailable() =
        page("HotRank-unavailable", DiscoveryState(source, categories = categories).failed(DiscoveryProblem.RANK_UNAVAILABLE))

    @Test fun offline() = page("HotRank-offline", DiscoveryState(source, categories = categories).failed(DiscoveryProblem.OFFLINE))

    @Test fun nextPageFailed() = page("HotRank-more-failed", full.copy(items = full.items.take(2), nextCursor = "next").failed())

    @Test fun loading() = page("HotRank-loading", DiscoveryState(source, categories = categories))

    @Test fun nextPageLoading() =
        page("HotRank-more-loading", full.copy(items = full.items.take(2), nextCursor = "next", phase = DiscoveryPhase.LOADING))

    @OptIn(ExperimentalRoborazziApi::class)
    @Test
    fun explanation() {
        show(full)
        rule.onAllNodesWithContentDescription("价格与返利说明")[0].performClick()
        rule.waitForIdle()
        captureScreenRoboImage("$DIR/HotRank-explained.png")
    }

    private fun show(
        state: DiscoveryState,
        dark: Boolean = false,
        fontScale: Float = 1f,
        status: String = "on",
    ) = host.show(dark, fontScale) {
        HotRankPage(state, listOf("taobao", "jd", "pdd"), DiscoveryActions({}, {}, {}, { status }, false))
    }

    private fun page(
        name: String,
        state: DiscoveryState,
        dark: Boolean = false,
        fontScale: Float = 1f,
        status: String = "on",
    ) {
        show(state, dark, fontScale, status)
        rule.onRoot().captureRoboImage("$DIR/$name.png")
    }

    private companion object {
        const val DIR = "src/test/snapshots/promo-v"
    }
}
