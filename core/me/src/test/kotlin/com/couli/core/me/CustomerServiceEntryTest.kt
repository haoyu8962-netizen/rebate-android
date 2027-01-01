package com.couli.core.me

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 每个「联系客服」共用的那一个出口（BR-ID-04 细则「未安装微信时」、BR-TEXT-14 表 C「客服入口」、app-contact-cs §1、§2）。 */
class CustomerServiceEntryTest {
    private class Ports : CustomerServicePorts {
        var url: String? = LINK
        var wechat = "unknown"
        var opens = true
        var copies = true
        var blocked = false
        val opened = mutableListOf<String>()
        val copied = mutableListOf<String>()
        var help = 0

        override fun kfUrl(): String? = url

        override fun wechatInstalled(): String = wechat

        override fun openExternal(url: String): Boolean {
            opened += url
            return opens
        }

        override fun copy(text: String): Boolean {
            copied += text
            return copies
        }

        override fun openHelp() {
            help += 1
        }

        override fun helpBlocked(): Boolean = blocked
    }

    private val ports = Ports()
    private var time = 10_000L
    private val entry = CustomerServiceEntry(ports) { time }

    private fun sheet(): CsSheet = checkNotNull(entry.sheet.value)

    private fun buttons(): List<String> = sheet().decision.buttons

    @Test
    fun withWechatInstalledOrUnknownItOpensAtOnceWithoutASheet() {
        listOf("yes", "unknown").forEach { wechat ->
            ports.wechat = wechat
            time += FAR
            assertTrue(wechat, entry.open("Me"))
            assertNull(wechat, entry.sheet.value)
        }
        assertEquals("链接原样", listOf(LINK, LINK), ports.opened)
    }

    @Test
    fun aQuickSecondTapOpensOnlyOnce() {
        entry.open("Me")
        time += 200
        assertTrue("已经打开了", entry.open("Me"))
        assertEquals(1, ports.opened.size)
        assertNull(entry.sheet.value)
        time += FAR
        entry.open("Me")
        assertEquals("回来之后再点照常打开", 2, ports.opened.size)
    }

    @Test
    fun aFailedOpenCanBeTriedAgainRightAway() {
        ports.opens = false
        assertFalse(entry.open("Me"))
        assertEquals(CsEntryDecision.OPEN_FAILED, sheet().decision.sheetRaw)
        entry.openWechat(sheet().serial)
        assertEquals("【重试】不算连点", 2, ports.opened.size)
        assertNotNull("仍打不开：留在半屏", entry.sheet.value)
        ports.opens = true
        entry.openWechat(sheet().serial)
        assertNull("打开了就收起", entry.sheet.value)
    }

    @Test
    fun withoutWechatTheLinkIsNotOpened() {
        ports.wechat = "no"
        assertFalse(entry.open("Me"))
        assertTrue(ports.opened.isEmpty())
        assertTrue(sheet().wechatMissing)
        assertEquals(listOf(CsEntryDecision.COPY_LINK, CsEntryDecision.GO_HELP), buttons())
    }

    @Test
    fun withoutALinkThereIsNothingToCopyOrRetry() {
        listOf(null, "", "http://kf.example.test/a").forEach { url ->
            listOf("unknown" to false, "no" to true).forEach { (wechat, missing) ->
                ports.url = url
                ports.wechat = wechat
                assertFalse(entry.open("Me"))
                assertEquals("$url $wechat", missing, sheet().wechatMissing)
                assertNull(sheet().decision.copyText)
                assertEquals(listOf(CsEntryDecision.GO_HELP), buttons())
            }
        }
        assertTrue(ports.opened.isEmpty())
    }

    /** 从哪来 × 帮助中心能不能开 × 有没有链接 × 有没有微信：只有帮助中心能开、又不是从那里来的，才给【去帮助中心】；别的按钮不受影响。 */
    @Test
    fun goHelpIsOfferedOnlyWhereItLeadsSomewhere() {
        ports.opens = false
        val origins = listOf("Me" to false, "WebPage" to false, "Rules" to false, "Help" to false, "RiskNotice" to true, "Help" to true)
        origins.forEach { (from, blocked) ->
            listOf(LINK, null).forEach { url ->
                listOf("unknown", "no").forEach { wechat ->
                    ports.url = url
                    ports.wechat = wechat
                    ports.blocked = blocked
                    entry.open(from)
                    val case = "$from $blocked $url $wechat"
                    assertEquals(case, from != "Help" && !blocked, CsEntryDecision.GO_HELP in buttons())
                    assertEquals(case, url != null, CsEntryDecision.COPY_LINK in buttons())
                    assertEquals(case, url != null && wechat != "no", CsEntryDecision.RETRY in buttons())
                }
            }
        }
    }

    /** 半屏开着的时候才知道被封禁或必须更新：按钮跟着变，链接和复制失败的次数留着。 */
    @Test
    fun anOpenSheetFollowsWhetherTheHelpCentreOpens() {
        ports.opens = false
        ports.copies = false
        entry.open("Me")
        entry.copyLink(sheet().serial)
        ports.blocked = true
        entry.recheck()
        assertEquals(listOf(CsEntryDecision.RETRY, CsEntryDecision.COPY_LINK), buttons())
        assertEquals(1, sheet().copyFailures)
        ports.blocked = false
        entry.recheck()
        assertEquals(listOf(CsEntryDecision.RETRY, CsEntryDecision.COPY_LINK, CsEntryDecision.GO_HELP), buttons())
    }

    @Test
    fun goHelpPressedAfterItBecameBlockedStaysOnTheSheet() {
        ports.opens = false
        entry.open("Me")
        ports.blocked = true
        entry.goHelp(sheet().serial)
        assertEquals(0, ports.help)
        assertFalse(CsEntryDecision.GO_HELP in buttons())
        ports.blocked = false
        entry.goHelp(sheet().serial)
        assertEquals(1, ports.help)
        assertNull(entry.sheet.value)
    }

    @Test
    fun retryKeepsTheButtonsOfTheSameOrigin() {
        ports.opens = false
        entry.open("Help")
        entry.openWechat(sheet().serial)
        assertEquals(listOf(CsEntryDecision.RETRY, CsEntryDecision.COPY_LINK), buttons())
    }

    @Test
    fun aFailedCopyStaysUntilACopySucceedsOrTheSheetCloses() {
        ports.wechat = "no"
        ports.copies = false
        entry.open("Me")
        val serial = sheet().serial
        entry.copyLink(serial)
        entry.copyLink(serial)
        assertEquals(2, sheet().copyFailures)
        assertNull("失败不出一闪而过的提示", entry.toast.value)

        ports.copies = true
        entry.copyLink(serial)
        assertEquals(0, sheet().copyFailures)
        assertEquals(CustomerServiceEntry.COPIED, entry.toast.value?.key)

        ports.copies = false
        entry.copyLink(serial)
        assertNull("成功提示不和失败同时在", entry.toast.value)
        entry.dismiss(serial)
        entry.open("Me")
        assertEquals("重新打开从头来", 0, sheet().copyFailures)
        assertEquals("每次复制的都是原串", List(4) { LINK }, ports.copied)
    }

    @Test
    fun aFailedRetryKeepsTheManualLink() {
        ports.opens = false
        ports.copies = false
        entry.open("Me")
        entry.copyLink(sheet().serial)
        entry.openWechat(sheet().serial)
        assertEquals(1, sheet().copyFailures)
    }

    @Test
    fun callbacksOfAClosedSheetDoNothing() {
        ports.opens = false
        entry.open("Me")
        val old = sheet().serial
        entry.dismiss(old)
        entry.openWechat(old)
        entry.copyLink(old)
        entry.goHelp(old)
        assertEquals(1, ports.opened.size)
        assertTrue(ports.copied.isEmpty())
        assertEquals(0, ports.help)
    }

    private companion object {
        const val LINK = "https://kf.example.test/couli?source=config"
        const val FAR = 60_000L
    }
}
