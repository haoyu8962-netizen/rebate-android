package com.couli.core.clipboard

import com.couli.core.clipboard.ClipboardCandidates.EntryState

/**
 * 把原文切成用户眼里的一条一条。每个链接或口令算一条，连同它的「」标题和前后的说明。没有链接也没有标题的行分两种：
 * - 像断掉的链接或口令，或每一行本来都是单独的链接时夹着的一行 → 认不出的一条；
 * - 其余是分享文案里的说明（「点击链接直接打开」）→ 并进相邻那一条，不单独算。
 * 标题归哪一条见 [BatchTitles]。
 */
@Suppress("TooManyFunctions") // 切行、认链接、认标题各一步，共用同一段原文
internal class BatchLines(
    private val text: String,
    private val active: List<ClipboardCandidate>,
    private val off: List<ClipboardSpan>,
    private val limit: Int,
) {
    /** 一行（去掉两头空白）；[block] 是第几段，空行隔开两段。 */
    class Line(
        val start: Int,
        val end: Int,
        val block: Int,
    )

    /** 一个链接、口令，或认不出的一整行（[wholeLine]）。 */
    class Mark(
        val start: Int,
        val end: Int,
        val line: Line,
        val state: EntryState,
        val candidate: ClipboardCandidate? = null,
        val wholeLine: Boolean = false,
    )

    /** 一个「」标题；同一行里挨着的几个算一个。 */
    class Title(
        val start: Int,
        val end: Int,
        val line: Line,
    )

    private val lines = lines()
    private val links = links()
    private val titles = lines.flatMap(::titlesIn)

    /** 一行一个链接、没有别的字的写法：夹在中间的文字也是用户当成一条贴进来的。 */
    private val listed =
        active.size > 1 && titles.isEmpty() &&
            links.groupBy { it.line }.all { (line, marks) ->
                marks.fold(slice(line)) { rest, mark -> rest.replace(text.substring(mark.start, mark.end), "") }.isBlank()
            }
    private val marks = (links + lines.filter(::broken).map(::unknown)).sortedBy { it.start }

    fun entries(): List<ClipboardCandidates.Entry> {
        val owners = BatchTitles(titles, marks).owners()
        val own = marks.indices.map { index -> titles.filterIndexed { at, _ -> owners[at] == index } }
        // 每一条自己的链接和标题到哪里为止；说明文字不算
        val ends = marks.mapIndexed { index, mark -> maxOf(mark.end, own[index].maxOfOrNull { it.end } ?: 0) }
        val starts = marks.mapIndexed { index, mark -> startOf(mark, own[index].firstOrNull(), index, ends) }
        return marks.mapIndexed { index, mark ->
            val stop = if (mark.wholeLine) ends[index] else starts.getOrNull(index + 1) ?: text.length
            val end = starts[index] + text.substring(starts[index], stop).trimEnd().length
            ClipboardCandidates.Entry(text.substring(starts[index], end), starts[index], end, mark.state, mark.candidate)
        }
    }

    /** 只发 [sent]（链接或口令的原文）时能带的标题：第一个确定是它们的；没有为 null。 */
    fun titleOf(sent: Set<String>): String? {
        val at = BatchTitles(titles, marks).sure { it.candidate?.raw in sent }.firstOrNull() ?: return null
        return ClipboardText.quotedTitle(text.substring(titles[at].start, titles[at].end))
    }

    /** 从自己的标题或链接那一行开头算起，不越过前一条；前面没有能并进去的条目时，中间的说明也归这一条。 */
    private fun startOf(
        mark: Mark,
        title: Title?,
        index: Int,
        ends: List<Int>,
    ): Int {
        val before = ends.getOrElse(index - 1) { 0 }
        val above = title?.takeIf { it.start < mark.start }
        val line = above?.line ?: mark.line
        return when {
            !mark.wholeLine && (index == 0 || marks[index - 1].wholeLine) -> openingAfter(before)
            line.start < before -> above?.start ?: mark.start
            else -> line.start
        }
    }

    /** 前一条到 [before] 为止，之后第一个有字的位置：那一行前半截归了前一条时，从剩下的字算起。 */
    private fun openingAfter(before: Int): Int {
        val line = lines.first { it.end > before }
        return (maxOf(line.start, before)..line.end).first { !text[it].isWhitespace() }
    }

    private fun slice(line: Line) = text.substring(line.start, line.end)

    private fun unknown(line: Line) = Mark(line.start, line.end, line, EntryState.UNRECOGNIZED, wholeLine = true)

    private fun broken(line: Line): Boolean {
        if (links.any { it.line === line } || titles.any { it.line === line }) return false
        val words = slice(line)
        return listed || (CODE.matches(words) && words.any(Char::isLetter)) || ClipboardTitlePolicy.unsafe(words)
    }

    private fun links(): List<Mark> {
        val seen = mutableSetOf<String>()
        val good =
            active.map { candidate ->
                val state =
                    when {
                        !seen.add(candidate.raw) -> EntryState.DUPLICATE
                        seen.size > limit -> EntryState.OVER_LIMIT
                        else -> EntryState.READY
                    }
                mark(ClipboardSpan(candidate.raw, candidate.index), state, candidate)
            }
        val known = active.map { ClipboardSpan(it.raw, it.index) } + off
        val strange = ClipboardText.linkSpans(text).filter { link -> known.none { ClipboardCandidates.overlaps(it, link) } }
        val rest = off.map { mark(it, EntryState.UNSUPPORTED) } + strange.map { mark(it, EntryState.UNRECOGNIZED) }
        return (good + rest).sortedBy { it.start }
    }

    private fun mark(
        span: ClipboardSpan,
        state: EntryState,
        candidate: ClipboardCandidate? = null,
    ) = Mark(span.index, span.index + span.raw.length, lines.first { span.index < it.end }, state, candidate)

    private fun titlesIn(line: Line): List<Title> {
        val marks = links.filter { it.line === line }
        return ClipboardText.TITLE
            .findAll(slice(line))
            .filter { it.groupValues[1].isNotBlank() }
            .map { Title(line.start + it.range.first, line.start + it.range.last + 1, line) }
            .groupBy { title -> marks.count { it.start < title.start } }
            .values
            .map { Title(it.first().start, it.last().end, line) }
    }

    private fun lines(): List<Line> {
        val out = mutableListOf<Line>()
        var from = 0
        var block = 0
        for (raw in text.split('\n')) {
            val start = from + (raw.length - raw.trimStart().length)
            val end = from + raw.trimEnd().length
            if (start < end) out += Line(start, end, block) else block++
            from += raw.length + 1
        }
        return out
    }

    private companion object {
        /** 一整行都是字母、数字和符号，中间没有空格：多半是没复制全的链接或口令。 */
        val CODE = Regex("[\\x21-\\x7E]{6,}")
    }
}

/**
 * 几条一起贴时，每个标题归哪个链接。和链接同一行的先定下来；其余的先看同一段（空行隔开），都没有才看前后，
 * 让开同一行已经有标题的链接。
 * 上下都有链接时看整段的写法：都说得通按标题在链接上面算；那样会有标题落空、或两个标题抢一个链接，就按标题在链接下面算；
 * 两种混着写的从后往前逐个就近配。
 */
private class BatchTitles(
    private val titles: List<BatchLines.Title>,
    private val marks: List<BatchLines.Mark>,
) {
    /** 标题能归的前一条和后一条，至少有一个。 */
    private class Sides(
        val before: Int?,
        val after: Int?,
    )

    /** 有链接、又以标题开头的行：这一行里标题写在链接前面。 */
    private val titleLed =
        titles
            .filter { title -> marks.any { it.line === title.line } }
            .filter { title -> title.start < marks.first { it.line === title.line }.start }
            .map { it.line }
            .toSet()

    /** 和链接同一行的标题（第几个）归第几条。 */
    private val sameLine: Map<Int, Int> =
        titles.indices.mapNotNull { at -> sameLine(titles[at])?.let { at to it } }.toMap()
    private val settled = sameLine.values.toSet()

    /** 第一个标题写在所有链接前面：标题在上的写法已经明确。 */
    private val titleFirst = titles.isNotEmpty() && marks.isNotEmpty() && titles.first().start < marks.first().start

    /** 每个标题归第几条。 */
    fun owners(): List<Int> {
        val rest = titles.indices.filter { it !in sameLine }
        val owners = sameLine + rest.zip(spread(rest.map { sides(titles[it]) }))
        return titles.indices.map(owners::getValue)
    }

    /**
     * 确定是 [sent] 那几条的标题。归给了它们、但紧挨着的没发的那一条一样近或更近，自己又没有别的标题：可能是那一条的，不算。
     */
    fun sure(sent: (BatchLines.Mark) -> Boolean): List<Int> {
        val owners = owners()
        return titles.indices.filter { at ->
            val near = around(titles[at]).let { listOfNotNull(it.before, it.after) }
            sent(marks[owners[at]]) &&
                near.none { !sent(marks[it]) && distance(at, it) <= distance(at, owners[at]) && !titledElsewhere(it, at, owners) }
        }
    }

    /** 第 [at] 个标题离第 [mark] 条多远：同一行、同一段、隔着空行。 */
    private fun distance(
        at: Int,
        mark: Int,
    ): Int =
        when {
            marks[mark].line === titles[at].line -> 0
            marks[mark].line.block == titles[at].line.block -> 1
            else -> 2
        }

    /**
     * 第 [mark] 条自己有标题：和它同一行，或者不和第 [at] 个标题挤在同两条之间。那个标题也得没有别的读法才算数：
     * 另一边没有链接或者更远，或者写法已经明确标题在上。
     */
    private fun titledElsewhere(
        mark: Int,
        at: Int,
        owners: List<Int>,
    ): Boolean {
        val gap = around(titles[at]).after
        return titles.indices.any { other ->
            val side = around(titles[other])
            val rest = if (side.after == mark) side.before else side.after
            val far = distance(other, mark)
            val led = if (far == 0) titles[other].line in titleLed else titleFirst
            val clear = rest == null || distance(other, rest) > far || (led && side.after == mark)
            owners[other] == mark && (far == 0 || side.after != gap) && clear
        }
    }

    private fun spread(sides: List<Sides>): List<Int> {
        val above = sides.mapNotNull { it.after }
        val below = sides.mapNotNull { it.before }
        return when {
            above.size == sides.size && (titleFirst || above.distinct().size == above.size) -> above
            below.size == sides.size && below.distinct().size == below.size -> below
            else -> nearest(sides)
        }
    }

    private fun nearest(sides: List<Sides>): List<Int> {
        val taken = mutableSetOf<Int>()
        return sides
            .asReversed()
            .map { side ->
                val both = listOfNotNull(side.after, side.before)
                (both.firstOrNull { it !in taken } ?: both.last()).also(taken::add)
            }.asReversed()
    }

    /** 标题后面第一条、前面最后一条；没有为 null。 */
    private fun around(title: BatchLines.Title): Sides {
        val after = marks.indexOfFirst { it.start > title.start }.takeIf { it >= 0 }
        return Sides(((after ?: marks.size) - 1).takeIf { it >= 0 }, after)
    }

    private fun sides(title: BatchLines.Title): Sides {
        val all = around(title)
        // 先认同一段的链接，再让开同一行已经有标题的；都有了还是就近归一条，不让标题落空，也不越过空行去找
        val near = all.keep { marks[it].line.block == title.line.block } ?: all
        val side = near.keep { it !in settled } ?: near
        // 下面那条认不出、上面那条认得出时，只有写法明确才给下面
        val unsure = !titleFirst && side.after?.let { marks[it].state } == EntryState.UNRECOGNIZED
        return if (unsure && side.before != null) Sides(side.before, null) else side
    }

    /** 同一行有链接时归哪条；前后都有的，这一行以标题开头就归后一个，否则归前一个。 */
    private fun sameLine(title: BatchLines.Title): Int? {
        val side = around(title).keep { marks[it].line === title.line } ?: return null
        return if (title.line in titleLed) side.after ?: side.before else side.before ?: side.after
    }

    private fun Sides.keep(wanted: (Int) -> Boolean): Sides? =
        Sides(before?.takeIf(wanted), after?.takeIf(wanted)).takeIf { it.before != null || it.after != null }
}
