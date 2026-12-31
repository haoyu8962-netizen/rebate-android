package com.couli.app.product

import android.app.Application
import android.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.ProductImageLoader
import com.couli.feature.product.ProductTags
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** D2 / D3 / D6：真实宽位图像素，不能用标签字符串假装已经 contain / 下架后不画图。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProductVisualImageTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductVisualTestHost(rule) }
    private val description = "商品主图"

    @After fun close() = host.close()

    @Test fun heroContainsBothEdgesAndKeepsPlaceholderAboveAndBelow() = assertContain(false)

    @Test fun darkHeroContainsBothEdgesAndKeepsPlaceholder() = assertContain(true)

    private fun assertContain(dark: Boolean) {
        host.launch(dark = dark)
        val bounds = rule.onNodeWithContentDescription(description).fetchSemanticsNode().boundsInRoot
        val bitmap = rule.productPixels()
        try {
            val center = bounds.center
            assertEquals("上部留底", host.placeholder.toArgb(), bitmap.getPixel(center.x.toInt(), (bounds.top + bounds.height * .1f).toInt()))
            assertEquals(
                "下部留底",
                host.placeholder.toArgb(),
                bitmap.getPixel(center.x.toInt(), (bounds.bottom - bounds.height * .1f).toInt()),
            )
            assertEquals("左红边完整", Color.RED, bitmap.getPixel((bounds.left + bounds.width * .1f).toInt(), center.y.toInt()))
            assertEquals("右蓝边完整", Color.BLUE, bitmap.getPixel((bounds.right - bounds.width * .1f).toInt(), center.y.toInt()))
            assertEquals(Color.GREEN, bitmap.getPixel(center.x.toInt(), center.y.toInt()))
        } finally {
            bitmap.recycle()
        }
        rule.onAllNodes(hasContentDescription(description)).assertCountEquals(1)
        val density =
            rule
                .onNodeWithTag(ProductTags.PAGE)
                .fetchSemanticsNode()
                .layoutInfo.density.density
        // B4 高保真稿：头图改成 1:1、左右通栏（原画板是 358×262、两侧留边）
        val page = rule.onNodeWithTag(ProductTags.PAGE).fetchSemanticsNode().boundsInRoot
        assertEquals("头图 1:1", 1f, bounds.width / bounds.height, .02f)
        assertEquals("左右通栏", page.width / density, bounds.width / density, 1f)
    }

    @Test fun failedImageStillHasPlaceholderAndKeepsItsNameFirst() {
        host.imageLoader = ProductImageLoader { null }
        host.launch()
        val bounds = rule.onNodeWithContentDescription("$description，图片加载失败").fetchSemanticsNode().boundsInRoot
        val bitmap = rule.productPixels()
        try {
            assertEquals(host.placeholder.toArgb(), bitmap.getPixel((bounds.left + 20).toInt(), (bounds.top + 20).toInt()))
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun adLabelIsVerbatimAtTopLeftAndReadBeforeImageName() {
        host.launch("ad_label")
        val label = "广告 · 平台原文"
        rule.onAllNodesWithText(label, useUnmergedTree = true).assertCountEquals(1)
        val ad = rule.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
        val hero = rule.onNode(hasContentDescription(description, substring = true)).fetchSemanticsNode()
        val density = hero.layoutInfo.density.density
        assertEquals("左上角标 left=8dp（文字有胶囊内边距）", 8f, (ad.boundsInRoot.left - hero.boundsInRoot.left) / density, 8f)
        assertTrue(ad.boundsInRoot.top >= hero.boundsInRoot.top + 7 * density)
        assertTrue(ad.boundsInRoot.top <= hero.boundsInRoot.top + 16 * density)
        rule.onNode(hasContentDescription(description, substring = true)).assert(
            SemanticsMatcher("角标在头图读屏名前") {
                val spoken = it.config[SemanticsProperties.ContentDescription].joinToString("，")
                spoken.indexOf(label) >= 0 && spoken.indexOf(label) < spoken.indexOf(description)
            },
        )
    }

    @Test fun loadedHeroMergedNodeHasImageRole() {
        host.launch()
        assertMergedImageRole()
    }

    /** 取不到图时整格是重试按钮，读屏只有这一项，没有空的图片项。 */
    @Test fun failedHeroIsReadOnceAsARetryButton() {
        host.imageLoader = ProductImageLoader { null }
        host.launch()
        assertMergedRole(Role.Button)
        rule
            .onAllNodes(
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image) and hasAnyAncestor(hasTestTag(ProductTags.PAGE)),
            ).assertCountEquals(0)
    }

    @Test fun adLabelHeroMergedNodeHasImageRole() {
        host.launch("ad_label")
        assertMergedImageRole()
    }

    private fun assertMergedImageRole() = assertMergedRole(Role.Image)

    private fun assertMergedRole(role: Role) {
        // 默认 merged tree，断言最终读屏项；只给内部装饰 Image 补角色不算通过。
        rule.onAllNodes(hasContentDescription(description, substring = true)).assertCountEquals(1)
        rule
            .onNode(hasContentDescription(description, substring = true))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, role))
    }

    @Test fun nullAdLabelDoesNotInventPromotion() {
        host.launch()
        listOf("推广", "广告", "广告 · 平台原文").forEach { rule.onNodeWithText(it).assertDoesNotExist() }
        rule.onNodeWithContentDescription(description).assertExists()
    }

    /** 下架后标题用次要色，状态是标题下面的一句字，不再是灰胶囊（BR-PRICE-08 细则「搜相似商品」的「按钮」）。 */
    @Test fun offShelfUsesPlainStatusLineAndSecondaryTitle() {
        host.launch("tb_off_shelf")
        val status = rule.onNodeWithText("商品已下架", useUnmergedTree = true).fetchSemanticsNode()
        val density = status.layoutInfo.density.density
        val pixels = rule.productPixels()
        try {
            val text = status.boundsInRoot
            val x = (text.left - 4 * density).toInt()
            val beside = pixels.getPixel(x, text.center.y.toInt())
            assertEquals("状态左侧就是页面底色", pixels.getPixel(x, (text.bottom + 40 * density).toInt()), beside)
            assertNotEquals("没有灰胶囊底", host.muted.toArgb(), beside)
        } finally {
            pixels.recycle()
        }
        val title =
            ProductVisualFixtures
                .card()
                .getValue("title")
                .jsonPrimitive.content
        assertEquals(
            "下架标题次要色",
            host.secondary,
            rule
                .onNodeWithText(title, substring = true, useUnmergedTree = true)
                .textLayout()
                .layoutInput.style.color,
        )
    }

    @Test fun offShelfReallyRemovesTheImage() = assertImageRemoved(false)

    @Test fun darkOffShelfReallyRemovesTheImage() = assertImageRemoved(true)

    /** 不显示图（BR-PRICE-08 细则「搜相似商品」的「按钮」）；先量到样例图的绿色，再量它消失，免得空白图也算通过。 */
    private fun assertImageRemoved(dark: Boolean) {
        host.launch(dark = dark)
        assertTrue("先正：下架前画着样例图", greenPixels() > 0)
        host.updateTo("tb_off_shelf")
        assertEquals("下架后没有样例图的像素", 0, greenPixels())
        rule.onAllNodes(hasContentDescription(description, substring = true), useUnmergedTree = true).assertCountEquals(0)
        rule.onNodeWithTag("product_hero").assertDoesNotExist()
    }

    private fun greenPixels(): Int {
        val bitmap = rule.productPixels()
        try {
            val all = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(all, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            return all.count { it == Color.GREEN }
        } finally {
            bitmap.recycle()
        }
    }
}
