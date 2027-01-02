package com.couli.core.clipboard

import com.couli.core.clipboard.ClipboardCandidates.EntryState.DUPLICATE
import com.couli.core.clipboard.ClipboardCandidates.EntryState.OVER_LIMIT
import com.couli.core.clipboard.ClipboardCandidates.EntryState.READY
import com.couli.core.clipboard.ClipboardCandidates.EntryState.UNRECOGNIZED
import com.couli.core.clipboard.ClipboardCandidates.EntryState.UNSUPPORTED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用户一次贴进来的内容切成一条一条：哪条能查、哪条重复、哪条认不出；每条都指得回原文的那一段。 */
class ClipboardBatchEntriesTest {
    private fun entries(
        text: String,
        rules: ClipboardRules = ClipboardRules.defaults,
    ) = ClipboardCandidates.batch(text, rules, listOf("share.example.test")).entries.onEach {
        assertEquals("位置和文字要对得上", it.text, text.substring(it.start, it.end))
    }

    private fun states(text: String) = entries(text).map { it.state }

    @Test fun everyLineOfAListHasItsOwnState() {
        val list = entries("$A\n$A\n这一条不是链接\n$B\n$C")
        assertEquals(listOf(READY, DUPLICATE, UNRECOGNIZED, READY, READY), list.map { it.state })
        assertEquals("这一条不是链接", list[2].text)
    }

    @Test fun linksOnOneLineAreSeparateEntries() {
        val list = entries("$A  $B")
        assertEquals(listOf(A, B), list.map { it.text })
        assertEquals(listOf(READY, READY), list.map { it.state })
    }

    @Test fun linksBeyondTheLimitAreMarked() = assertEquals(listOf(READY, READY, READY, OVER_LIMIT), states("$A\n$B\n$C\n$D"))

    /** 件数：重复的算一件；淘宝分享文案里的链接和口令是同一件，只有口令时一条口令一件，别的平台的链接不和口令合。 */
    @Test fun aTokenIsNotOneMoreProductThanItsLink() {
        fun count(text: String) = ClipboardCandidates.productCount(ClipboardCandidates.extract(text, ClipboardRules.defaults, emptyList()))
        assertEquals(1, count("$A $TOKEN"))
        assertEquals(1, count("$TOKEN\n$A"))
        assertEquals(1, count("$A\n$A"))
        assertEquals(2, count("$A $TOKEN\n$B"))
        assertEquals(2, count("$TOKEN\n$OTHER_TOKEN"))
        assertEquals(2, count("$JD\n$TOKEN"))
        assertEquals(3, count("$A\n$B\n$C"))
    }

    /** 一件商品的分享文案常有好几行，仍然只是一条。 */
    @Test fun theLinesOfOneShareTextAreOneEntry() {
        val share = "【淘宝】假一赔四 $A\n「儿童保温杯」\n点击链接直接打开"
        assertEquals(share, entries(share).single().text)
        val titleFirst = "儿童保温杯\n$A"
        assertEquals(titleFirst, entries(titleFirst).single().text)
    }

    @Test fun twoShareTextsAreTwoEntriesWithTheirOwnTitles() {
        val list = entries("看看这个 $A\n「甲」\n点击链接直接打开\n还有这个 $B\n「乙」")
        assertEquals(listOf(READY, READY), list.map { it.state })
        assertEquals(listOf("甲", "乙"), list.map { ClipboardText.quotedTitle(it.text) })
    }

    @Test fun brokenLinksAndForeignLinksAreNotSwallowed() {
        assertEquals(listOf(READY, UNRECOGNIZED), states("$A\nabc123xyz"))
        assertEquals(listOf(READY, UNRECOGNIZED), states("$A\nhttps://shop.example.test/1"))
        assertEquals(listOf(READY, UNRECOGNIZED), states("看看 $A\nwww.example.test/1"))
    }

    @Test fun aClosedPlatformIsUnsupportedNotBroken() {
        val rules = ClipboardRules.defaults.tightened(ClipboardLimits(platforms = listOf("taobao")))
        assertEquals(listOf(READY, UNSUPPORTED), entries("$A\nhttps://u.jd.com/AbC123", rules).map { it.state })
    }

    @Test fun nothingRecognisedMeansNoEntries() = assertTrue(entries("晚上回家吃饭\n记得带钥匙").isEmpty())

    // ---------------------------------------------------------------- 标题归哪一条、改一条动哪一段

    private fun titles(
        text: String,
        rules: ClipboardRules = ClipboardRules.defaults,
    ) = entries(text, rules).map { ClipboardText.quotedTitle(it.text) }

    /** 标题单独一行、链接在下一行的分享文案连着贴：每条从自己的标题开始，到自己的链接为止。 */
    @Test fun aTitleAboveItsLinkBelongsToThatLink() {
        val shares = listOf("「甲」\n$A", "「乙」\n$B", "「丙」\n$C")
        assertEquals(shares.take(2), entries(shares.take(2).joinToString("\n")).map { it.text })
        val three = entries(shares.joinToString("\n"))
        assertEquals(shares, three.map { it.text })
        assertEquals(listOf(A, B, C), three.map { it.candidate?.raw })
        assertEquals(List(3) { READY }, three.map { it.state })
    }

    /** 标题在上面时，文案末尾的说明跟着前一条，不把下一条的标题一起带走。 */
    @Test fun theClosingLineOfAShareDoesNotTakeTheNextTitle() =
        assertEquals(
            listOf("甲", "乙"),
            titles("「甲」\n$A\n点击链接直接打开\n「乙」\n$B\n点击链接直接打开"),
        )

    @Test fun chatBetweenTitledSharesDoesNotMoveTheTitles() {
        assertEquals(listOf("甲", "乙"), titles("帮我看看\n「甲」\n$A\n还有这个\n「乙」\n$B"))
        assertEquals(listOf("甲", "乙"), titles("「甲」\n帮我看看\n$A\n「乙」\n还有这个\n$B"))
    }

    @Test fun titlesBelowTheirLinksStayWithTheLinkAbove() {
        assertEquals(listOf("甲", "乙"), titles("$A\n「甲」\n$B\n「乙」"))
        assertEquals(listOf("甲", "乙", "丙"), titles("$A\n「甲」\n$B\n「乙」\n$C\n「丙」"))
    }

    @Test fun titlesOnTheLineOfTheirLinkStayOnThatLine() {
        assertEquals(listOf("甲", "乙"), titles("$A 「甲」\n$B 「乙」"))
        assertEquals(listOf("甲", "乙"), titles("「甲」 $A\n「乙」 $B"))
        assertEquals(listOf(null, "乙"), titles("$A\n$B 「乙」"))
        assertEquals(listOf("甲", null), titles("「甲」 $A\n$B"))
    }

    /** 几条都写在一行里、用空格隔开，标题在链接前面还是后面都归自己的链接。 */
    @Test fun titlesOfSeveralSharesOnOneLineGoWithTheirOwnLinks() {
        assertEquals(listOf("甲", "乙"), titles("$A 「甲」 $B 「乙」"))
        assertEquals(listOf("甲", "乙"), titles("「甲」 $A 「乙」 $B"))
    }

    @Test fun bareLinksHaveNoTitle() = assertEquals(listOf(null, null), titles("$A\n$B"))

    /** 空行把两条隔开：标题跟着同一段里的链接，不跨过空行。 */
    @Test fun aBlankLineSeparatesShares() {
        assertEquals(listOf("甲", "乙"), titles("「甲」\n$A\n\n「乙」\n$B"))
        assertEquals(listOf("甲", "乙"), titles("$A\n「甲」\n\n$B\n「乙」"))
        assertEquals(listOf("甲", null), titles("$A\n「甲」\n\n$B"))
        assertEquals(listOf(null, "乙"), titles("$A\n\n「乙」\n$B"))
    }

    /** 两个链接中间只有一个标题、没有空行，哪边都说得通：按标题在前算，归下面的链接。 */
    @Test fun aLoneTitleBetweenTwoLinksGoesWithTheLinkBelow() = assertEquals(listOf(null, "乙"), titles("$A\n「乙」\n$B"))

    /** 口令、重复的、平台关着的和别家网站的链接也各有自己的标题。 */
    @Test fun everyKindOfEntryKeepsTheTitleAboveIt() {
        val rules = ClipboardRules.defaults.tightened(ClipboardLimits(platforms = listOf("taobao")))
        val text = "「甲」\n$A\n「甲」\n$A\n「乙」\n$JD\n「丙」\nhttps://shop.example.test/1\n「丁」\n￥AbCdEfGh12￥"
        val list = entries(text, rules)
        assertEquals(listOf(READY, DUPLICATE, UNSUPPORTED, UNRECOGNIZED, READY), list.map { it.state })
        assertEquals(listOf("甲", "甲", "乙", "丙", "丁"), list.map { ClipboardText.quotedTitle(it.text) })
    }

    /** 平台关着的那一条，标题在链接下面时也归它。 */
    @Test fun aClosedPlatformKeepsTheTitleBelowIt() {
        val rules = ClipboardRules.defaults.tightened(ClipboardLimits(platforms = listOf("taobao")))
        assertEquals(listOf("甲", "乙"), titles("$A\n「甲」\n$JD\n「乙」", rules))
        assertEquals(listOf("乙", "甲"), titles("$JD\n「乙」\n$A\n「甲」", rules))
    }

    /** 有的标题在链接上面、有的在下面：各归离自己近的那个链接。 */
    @Test fun titlesOnBothSidesGoWithTheNearestLink() {
        assertEquals(listOf("甲", "乙"), titles("「甲」\n$A\n$B\n「乙」"))
        assertEquals(listOf("甲", "乙"), titles("$A\n「甲」\n「乙」\n$B"))
        assertEquals(listOf("甲", null, "丙"), titles("$A\n「甲」\n$B\n$C\n「丙」"))
    }

    /** 一条分享写了两个「」（店铺名和商品名）：都跟着这一条，不分给前一条。 */
    @Test fun twoQuotedPartsOfOneShareStayTogether() {
        val sameLine = listOf("「店甲」「甲」\n$A", "「店乙」「乙」\n$B")
        assertEquals(sameLine, entries(sameLine.joinToString("\n")).map { it.text })
        val ownLines = listOf("「店甲」\n「甲」\n$A", "「店乙」\n「乙」\n$B")
        assertEquals(ownLines, entries(ownLines.joinToString("\n")).map { it.text })
    }

    /** 分享文案后面跟着一个认不出的链接：标题仍归认得出的那条。 */
    @Test fun anUnknownLinkBelowDoesNotTakeTheTitle() {
        assertEquals(listOf("甲", null), titles("$A\n「甲」\nhttps://shop.example.test/1"))
        assertEquals(listOf("甲", null), titles("$A\n「甲」\nabc123xyz"))
    }

    /** 贴进来的全是平台关着的链接：照样一条一条列，标题各归各的。 */
    @Test fun closedPlatformsAloneAreStillEntries() {
        val rules = ClipboardRules.defaults.tightened(ClipboardLimits(platforms = listOf("taobao")))
        val list = entries("「甲」\n$JD\n「乙」\nhttps://u.jd.com/AbC124", rules)
        assertEquals(listOf(UNSUPPORTED, UNSUPPORTED), list.map { it.state })
        assertEquals(listOf("甲", "乙"), list.map { ClipboardText.quotedTitle(it.text) })
    }

    /** 换掉或删掉一条：自己的标题和链接一起走，别的条目一字不动。 */
    @Test fun changingOneEntryLeavesTheOthersAlone() {
        val layouts =
            listOf(
                "「甲」\n$A\n「乙」\n$B\n「丙」\n$C",
                "$A\n「甲」\n$B\n「乙」\n$C\n「丙」",
                "$A 「甲」\n$B 「乙」\n$C 「丙」",
                "「甲」\n$A\n\n「乙」\n$B\n\n「丙」\n$C",
            )
        for (text in layouts) {
            val list = entries(text)
            assertEquals(text, 3, list.size)
            list.indices.forEach { index -> listOf(D, "").forEach { assertOnlyOneChanged(text, list, index, it) } }
        }
    }

    /** 前一条没复制全、标题在链接下面、标题后面还有字：各条的范围不重叠，标题仍归上面那条。 */
    @Test fun entriesNeverOverlapAfterABrokenLink() {
        val text = "m.tb.cn/h.abc\n「甲」点击链接打开\n$A\n「乙」点击链接打开"
        val list = entries(text)
        assertEquals(2, list.size)
        assertEquals("m.tb.cn/h.abc\n「甲」", list[0].text)
        assertTrue("不重叠：${list.map { it.start to it.end }}", list[0].end <= list[1].start)
        assertTrue(list[1].text, A in list[1].text && "「乙」" in list[1].text && "「甲」" !in list[1].text)
    }

    /** 链接同一行已经有自己的标题：上一行单独的标题不归它，归还没有标题的那条。 */
    @Test fun aLinkWithATitleOnItsOwnLineTakesNoOther() {
        val cases =
            mapOf(
                "「甲」\n$A\n$B\n「乙」\n「丙」 $C" to listOf("甲", "乙", "丙"),
                "$A 「甲」\n「乙」\n$B" to listOf("甲", "乙"),
                "「甲」 $A\n「乙」\n$B\n「丙」 $C" to listOf("甲", "乙", "丙"),
            )
        for ((text, titles) in cases) {
            val list = entries(text)
            assertEquals(text, titles, list.map { ClipboardText.quotedTitle(it.text) })
            list.zipWithNext().forEach { (one, next) -> assertTrue("不重叠：$text", one.end <= next.start) }
        }
    }

    /** 同一段里的链接都有自己的标题了：多出来的标题仍归这一段，不越过空行给别的链接。 */
    @Test fun aSpareTitleStaysInItsOwnParagraph() {
        for (text in listOf("$A\n\n「店乙」\n「乙」 $B", "$A 「甲」\n「店甲」\n\n$B")) {
            val spare = if (text.contains("店乙")) "「店乙」" else "「店甲」"
            val owner = if (text.contains("店乙")) B else A
            val list = entries(text)
            assertEquals(text, listOf(A, B), list.map { if (it.text.contains(A)) A else B })
            list.forEach { assertEquals("$text → ${it.text}", it.text.contains(owner), it.text.contains(spare)) }
        }
    }

    private fun assertOnlyOneChanged(
        text: String,
        list: List<ClipboardCandidates.Entry>,
        index: Int,
        value: String,
    ) {
        val changed = text.replaceRange(list[index].start, list[index].end, value)
        val label = "第 ${index + 1} 条改成「$value」：$text"
        listOf("「甲」" to A, "「乙」" to B, "「丙」" to C).forEachIndexed { other, (title, link) ->
            assertEquals(label, other != index, title in changed)
            assertEquals(label, other != index, link in changed)
        }
        (list - list[index]).forEach { assertTrue(label, it.text in changed) }
    }

    private companion object {
        const val A = "https://e.tb.cn/h.AbCdEf?tk=Xy12"
        const val B = "https://e.tb.cn/h.Other1"
        const val C = "https://e.tb.cn/h.Other2"
        const val D = "https://e.tb.cn/h.Other3"
        const val TOKEN = "￥Zx8Cv7Bn6Mq￥"
        const val OTHER_TOKEN = "￥AbCdEfGh12￥"
        const val JD = "https://u.jd.com/AbC123"
    }
}
