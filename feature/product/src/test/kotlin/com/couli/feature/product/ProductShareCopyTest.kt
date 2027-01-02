package com.couli.feature.product

import android.app.Application
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.clientcore.ShareCopyKind
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 【分享】先把完整文案复制好，再交给系统分享（BR-TEXT-14 表 C share.system_share.copied）；复制成功都要说（share.copied），
 * 不分系统版本；复制失败也要说。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class ProductShareCopyTest {
    private val order = mutableListOf<String>()
    private val copied = mutableListOf<String>()
    private var copies = true
    private val api =
        object : PageApi {
            override suspend fun send(call: ApiCall): ApiResult =
                ApiResult.Success(Json.parseToJsonElement(MATERIALS), "trace", call.idempotencyKey)

            override fun cancelOwned(owner: CallOwnership) = Unit

            override fun epochs() = CallEpochs(0, 0)
        }
    private val texts =
        object : ProductTexts {
            override fun text(key: String) = key

            override fun format(
                key: String,
                vars: Map<String, String>,
            ) = key
        }

    private fun model(): ProductShareViewModel =
        ProductShareViewModel(
            ProductShareConfig(
                api = api,
                texts = texts,
                request = ShareRequest("taobao", "tb:7"),
                product = null,
                account = { "u1" },
                images = { null },
                copy = { text ->
                    order += "copy"
                    copied += text
                    copies
                },
                handoff = {
                    order += "share"
                    true
                },
            ),
            SavedStateHandle(),
        ).also {
            idle()
            assertEquals(SharePhase.READY, it.controller.state.value.phase)
        }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun sharingCopiesTheWholeTextFirst() {
        val model = model()
        model.share(BASIS)
        idle()
        assertEquals(listOf("copy", "share"), order)
        assertEquals(listOf(model.controller.fullText(BASIS)), copied)
        assertEquals(ShareKeys.SHARE_COPIED, model.notice.value?.key)
    }

    /** 【复制文案】也一样：Android 13 起系统自己会提示，规则没有为它开例外。 */
    @Test
    fun whereTheSystemConfirmsTheCopyThePageStillSaysIt() {
        val model = model()
        assertNull(model.notice.value)
        model.copy("text", ShareCopyKind.FULL_TEXT)
        idle()
        assertEquals(listOf("text"), copied)
        assertEquals(ShareKeys.COPIED, model.notice.value?.key)
    }

    /** 复制没成功照样能分享，但要说出来。 */
    @Test
    fun aFailedCopyIsAlwaysSaidAndStillShares() {
        copies = false
        val model = model()
        model.share(BASIS)
        idle()
        assertEquals(listOf("copy", "share"), order)
        assertEquals(ShareKeys.COPY_FAILED, model.notice.value?.key)
    }

    /** 有没完成的草稿时不复制也不分享。 */
    @Test
    fun nothingIsCopiedWhileADraftIsOpen() {
        val model = model()
        model.controller.startEdit()
        model.controller.updateDraft("改了一半")
        model.controller.collapseEditor()
        model.share(BASIS)
        idle()
        assertTrue(order.isEmpty())
    }

    private companion object {
        const val BASIS = "basis"
        const val MATERIALS =
            """{"link_id":"link-1","share_url":"https://share.example.test/s/1","tpwd":"￥AbCd123￥","images":[],
            "copy":{"default_text":"音箱\n口令 ￥AbCd123￥","parts":{"title":"音箱","tpwd_line":"口令 ￥AbCd123￥"},
            "include_default":["title","tpwd_line"]}}"""
    }
}
