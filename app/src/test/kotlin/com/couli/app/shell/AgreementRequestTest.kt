package com.couli.app.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 协议页显示包内还是线上的判断（BR-ID-11 细则「包内协议副本」、BR-ID-12）。包内是第 3 版。 */
class AgreementRequestTest {
    @Test
    fun aRequestedVersionShowsTheBundledTextOnlyWhenItIsThatVersion() {
        listOf("privacy", "agreement", "sdk_list", "collect_list").forEach { type ->
            // 线上版本不参与：打开的就是记下的那一版
            listOf(null, 1, 3, 9).forEach { online ->
                assertEquals("$type 请求更旧的版本", false, shows(type, 2, online))
                assertEquals("$type 请求包内那一版", true, shows(type, 3, online))
                assertEquals("$type 请求更高的版本", false, shows(type, 4, online))
            }
        }
    }

    @Test
    fun withoutAVersionTheOnlineOneWinsOnlyWhenItIsHigher() {
        listOf("privacy", "agreement").forEach { type ->
            assertEquals("$type 配置还没到", true, shows(type, null, null))
            assertEquals("$type 线上更低", true, shows(type, null, 2))
            assertEquals("$type 线上相同", true, shows(type, null, 3))
            assertEquals("$type 线上更高", false, shows(type, null, 4))
        }
        listOf("sdk_list", "collect_list").forEach { assertEquals("清单先显示包内", true, shows(it, null, null)) }
    }

    @Test
    fun withoutACopyEverythingIsOnline() {
        listOf("privacy", "agreement", "sdk_list", "collect_list").forEach { type ->
            listOf(null, 3).forEach { version ->
                assertEquals(false, AgreementRequest(type, version).showsBundled(bundled = null, online = null))
            }
        }
    }

    @Test
    fun onlyAListWithoutAVersionAsksForTheOnlineVersion() {
        listOf("sdk_list", "collect_list").forEach {
            assertEquals(true, AgreementRequest(it, null).asksOnline)
            assertEquals(false, AgreementRequest(it, 5).asksOnline)
        }
        listOf("privacy", "agreement").forEach { assertEquals(false, AgreementRequest(it, null).asksOnline) }
    }

    @Test
    fun whatCannotBeBundledIsNotARequest() {
        assertEquals(AgreementRequest("privacy", null), AgreementRequest.of("""{"type":"privacy"}"""))
        assertEquals(AgreementRequest("agreement", 6), AgreementRequest.of("""{"version":6,"type":"agreement"}"""))
        listOf(
            "没有类型" to "{}",
            "只有版本" to """{"version":3}""",
            "劳务协议" to """{"type":"labor_agreement"}""",
            "劳务协议带版本" to """{"type":"labor_agreement","version":3}""",
            "不认识的类型" to """{"type":"invite_rules"}""",
            "类型不是文字" to """{"type":3}""",
            "版本是文字" to """{"type":"privacy","version":"3"}""",
            "版本是小数" to """{"type":"privacy","version":3.5}""",
            "版本为空" to """{"type":"privacy","version":null}""",
            "不是对象" to "[]",
            "不是 JSON" to "{",
        ).forEach { (name, params) -> assertNull(name, AgreementRequest.of(params)) }
    }

    private fun shows(
        type: String,
        version: Int?,
        online: Int?,
    ) = AgreementRequest(type, version).showsBundled(bundled = 3, online = online)
}
