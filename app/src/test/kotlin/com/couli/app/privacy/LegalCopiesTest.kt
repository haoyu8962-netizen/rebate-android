package com.couli.app.privacy

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.RequestSigner
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** 包内协议副本的读取：四份齐全且正文与哈希相符才给出，其余一律当作没有。正文是这里虚构的。 */
@RunWith(AndroidJUnit4::class)
class LegalCopiesTest {
    @Test fun readsAllFourWithTheirStructure() {
        val copies = checkNotNull(LegalCopies.parse(document()))
        assertEquals(setOf("privacy", "agreement", "sdk_list", "collect_list"), copies.keys)
        val privacy = copies.getValue("privacy")
        assertEquals(listOf("3", "标题 privacy", PUBLISHED_AT), listOf("${privacy.version}", privacy.title, privacy.publishedAt))
        val content = privacy.body.getValue("content").jsonArray
        val blocks = content.map { it.jsonObject }
        assertEquals(listOf("heading", "paragraph"), blocks.map { it.text("type") })
        val heading = blocks[0].getValue("attrs").jsonObject
        assertEquals("标题层级还在", "2", heading.text("level"))
    }

    @Test fun aBuildWithoutTheAssetHasNoCopies() {
        assertNull("开发包没有导出过正文", LegalCopies.load(ApplicationProvider.getApplicationContext<Context>().assets::open))
    }

    /** 夹具由导出工具的自测生成并逐字节核对（tools/legal/test_bundle.py）：两端的文件名、字段名只改一边时这里会红。 */
    @Test fun loadsWhatTheExportToolWrites() {
        val copies = checkNotNull(LegalCopies.load { checkNotNull(javaClass.getResourceAsStream("/legal/$it")) })
        assertEquals(
            mapOf("privacy" to 3, "agreement" to 2, "sdk_list" to 5, "collect_list" to 4),
            copies.mapValues { it.value.version },
        )
        assertEquals("测试 privacy", copies.getValue("privacy").title)
    }

    @Test fun anythingBrokenMeansNoCopies() {
        val cases =
            mapOf(
                "空" to "",
                "不是 JSON" to "{",
                "不是对象" to "[]",
                "别的格式版本" to document(schema = 2),
                "缺一份" to document(pages.dropLast(1)),
                "多一份重复的" to document(pages + pages[0]),
                "重复顶替了一份" to document(pages.dropLast(1) + pages[0]),
                "不认识的类型" to document(pages.dropLast(1) + page("labor_agreement")),
                "改了一个字" to document().replace("正文 sdk_list", "证文 sdk_list"),
                "版本是 0" to document(pages.dropLast(1) + page("collect_list", "version" to JsonPrimitive(0))),
                "没有标题" to document(pages.dropLast(1) + JsonObject(page("collect_list") - "title")),
                "正文不是对象" to document(pages.dropLast(1) + page("collect_list", body = "[]")),
            )
        cases.forEach { (name, raw) -> assertNull(name, LegalCopies.parse(raw)) }
    }

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

    private val pages = listOf("privacy", "agreement", "sdk_list", "collect_list").map { page(it) }

    private fun document(
        pages: List<JsonObject> = this.pages,
        schema: Int = 1,
    ): String =
        buildJsonObject {
            put("schema", schema)
            put("env", "prod")
            put("pages", JsonArray(pages))
        }.toString()

    private fun page(
        type: String,
        vararg replaced: Pair<String, JsonElement>,
        body: String =
            """{"type":"doc","content":[{"type":"heading","attrs":{"level":2},"content":[{"type":"text","text":"小标题"}]},""" +
                """{"type":"paragraph","content":[{"type":"text","text":"正文 $type"}]}]}""",
    ): JsonObject =
        JsonObject(
            mapOf(
                "type" to JsonPrimitive(type),
                "version" to JsonPrimitive(3),
                "text_sha256" to JsonPrimitive(RequestSigner.sha256Hex(body.encodeToByteArray())),
                "title" to JsonPrimitive("标题 $type"),
                "published_at" to JsonPrimitive(PUBLISHED_AT),
                "body" to JsonPrimitive(body),
            ) + replaced,
        )

    private companion object {
        const val PUBLISHED_AT = "2026-12-01T09:00:00+08:00"
    }
}
