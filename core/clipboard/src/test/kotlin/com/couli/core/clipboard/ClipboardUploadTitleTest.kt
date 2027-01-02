package com.couli.core.clipboard

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 上传时带哪一个「」标题（FU-CLIP G04、BR-ID-16 细则「服务端开关」）：商品都发了，带原文第一个；有的平台关着，只带确定是所发商品的，分不清就不带。
 */
class ClipboardUploadTitleTest {
    private fun upload(
        text: String,
        rules: ClipboardRules = JD_CLOSED,
    ) = ClipboardCandidates.uploadText(text, rules, SHARES)

    @Test fun aClosedProductBeforeTheOpenOneKeepsItsTitleToItself() {
        for (text in listOf("「甲」$JD\n「乙」$A", "「甲」\n$JD\n「乙」\n$A", "$JD 「甲」\n$A 「乙」", "$JD\n「甲」\n$A\n「乙」", "「甲」$JD 「乙」$A")) {
            assertEquals(text, "$A\n乙", upload(text))
        }
    }

    @Test fun aClosedProductAfterTheOpenOneChangesNothing() {
        for (text in listOf("「乙」$A\n「甲」$JD", "$A\n「乙」\n$JD\n「甲」", "$A 「乙」\n\n$JD 「甲」")) {
            assertEquals(text, "$A\n乙", upload(text))
        }
    }

    /** 只有一个标题：写在关着的那一条旁边，或者两条中间说不清是谁的，都不带；紧挨着所发的那一条就带。 */
    @Test fun aLonelyTitleIsSentOnlyWhenItIsClear() {
        for (text in listOf("「甲」$JD\n$A", "$JD 「甲」\n$A", "$JD\n「甲」\n$A", "$JD 「甲」 $A", "$A\n$B\n「甲」\n$JD")) {
            assertEquals(text, upload(text.replace(TITLE, "")), upload(text))
        }
        for (text in listOf("$JD\n$A 「乙」", "「乙」$A\n$JD", "$JD\n\n「乙」\n$A")) {
            assertEquals(text, "$A\n乙", upload(text))
        }
    }

    /** 标题夹在链接中间，写在上面、写在下面都读得通：关着的那一条可能正是它的，不带；写几行、写一行都一样。 */
    @Test fun aTitleThatReadsBothWaysIsNotSent() {
        for (text in listOf("$A\n「甲」\n$JD\n「乙」\n$B", "$JD\n「甲」\n$JD2\n「乙」\n$B", "$A 「甲」 $JD 「乙」 $B")) {
            assertEquals(text, upload(text.replace(TITLE, "")), upload(text))
        }
    }

    /** 同样夹在链接中间，但开头或结尾的标题已经说明写在上面还是下面：照样带所发那一件的。 */
    @Test fun aTitleBetweenLinksIsSentWhenTheLayoutIsClear() {
        val above = listOf("「甲」\n$JD\n「丙」\n$JD2\n「乙」\n$A", "「甲」$JD 「丙」$JD2 「乙」$A")
        val below = listOf("$JD\n「甲」\n$JD2\n「丙」\n$A\n「乙」", "$JD 「甲」 $JD2 「丙」 $A 「乙」")
        for (text in above + below) assertEquals(text, "$A\n乙", upload(text))
    }

    /** 平台都开着：带原文第一个，不管是哪一件的，也不管有没有超过条数。 */
    @Test fun withEveryPlatformOpenTheFirstTitleIsSent() {
        val open = ClipboardRules.defaults
        assertEquals("$JD\n$A\n甲", upload("「甲」$JD\n「乙」$A", open))
        assertEquals("$JD\n$A\n甲", upload("$JD\n$A 「甲」", open))
        assertEquals("$A\n$B\n$C\n甲", upload("$A\n$B\n$C\n$D 「甲」", open))
    }

    @Test fun withoutATitleOnlyTheLinksAreSent() {
        assertEquals(A, upload("$JD\n$A"))
        assertEquals("$JD\n$A", upload("$JD\n$A", ClipboardRules.defaults))
    }

    /** 单件不受影响：标题写在哪一行都带。 */
    @Test fun aSingleProductKeepsItsTitle() {
        for (text in listOf("「乙」$A", "$A\n「乙」\n点击链接直接打开", "「乙」\n$A $TOKEN")) {
            assertEquals(text, "乙", upload(text)?.lines()?.last())
        }
    }

    /** 平台又开了，也只按这一次真正发的几条取（关过的那一条不再发）。 */
    @Test fun theTitleFollowsWhatIsSentNotWhatIsAllowed() {
        val text = "「甲」$JD\n「乙」$A"
        val sent = ClipboardCandidates.extract(text, JD_CLOSED, SHARES)
        assertEquals("乙", ClipboardCandidates.titleOf(sent, text, ClipboardRules.defaults, SHARES))
        assertEquals("$A\n乙", ClipboardCandidates.uploadOf(sent, text, ClipboardRules.defaults, SHARES))
    }

    /** 已经发满三条，关着的那一件的标题写在最前面：不带它；那个平台又开了、还是发这三条时也一样。 */
    @Test fun aFullBatchLeavesOutTheTitleOfTheClosedOne() {
        for ((text, expected) in listOf(
            "「甲」$JD\n$A\n$B\n$C" to "$A\n$B\n$C",
            "「甲」$JD\n$A\n$B\n「乙」$C" to "$A\n$B\n$C\n乙",
        )) {
            assertEquals(text, expected, upload(text))
            val sent = ClipboardCandidates.extract(text, JD_CLOSED, SHARES)
            assertEquals(text, expected, ClipboardCandidates.uploadOf(sent, text, ClipboardRules.defaults, SHARES, withheld = true))
        }
    }

    /** 自己的标题里夹着别的网址：整段不带，也不退回别人的标题。 */
    @Test fun aTitleWithAForeignAddressIsNotReplacedByAnother() = assertEquals(A, upload("「甲」$JD\n$A 「乙 www.example.test」"))

    private companion object {
        const val A = "https://e.tb.cn/h.AbCdEf?tk=Xy12"
        const val B = "https://e.tb.cn/h.Other1"
        const val C = "https://e.tb.cn/h.Other2"
        const val D = "https://e.tb.cn/h.Other3"
        const val JD = "https://u.jd.com/AbC123"
        const val JD2 = "https://u.jd.com/AbC124"
        const val TOKEN = "￥Zx8Cv7Bn6Mq￥"
        val SHARES = listOf("share.example.test")
        val TITLE = Regex("「[^」]*」")
        val JD_CLOSED = ClipboardRules.defaults.tightened(ClipboardLimits(platforms = listOf("taobao", "pdd")))
    }
}
