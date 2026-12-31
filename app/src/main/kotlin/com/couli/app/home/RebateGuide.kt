package com.couli.app.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.RebateLookup
import com.couli.app.clipboard.RebatePage
import com.couli.core.clipboard.ClipboardRules
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliDivider
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.PlatformIcon
import com.couli.core.designsystem.PlatformIconSize
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.couliFocusTarget

private const val EXPANDED_ANGLE = 180f
private const val COVER_WARMTH = 0.2f
private const val LARGE_GUIDE_TEXT = 1.3f

/** 大字号下插图让位，行尾的状态换到标题下面。 */
@Composable
private fun largeGuideText() = LocalDensity.current.fontScale > LARGE_GUIDE_TEXT

// ---------------------------------------------------------------- 目录

@Composable
internal fun RebateGuide(
    board: AppClipboard,
    onHelp: () -> Unit,
) {
    val desk = board.rebateLookup
    val progress = desk.progress
    val total = RebateLessons.chapters.size
    val next = progress.recent ?: (0 until total).firstOrNull { it !in progress.read }
    GuideCover(
        read = progress.read,
        label =
            when {
                next == null -> RebateCopy.REVIEW
                progress.recent == null && progress.read.isEmpty() -> RebateCopy.START
                else -> RebateCopy.resume(next + 1)
            },
    ) { desk.openChapter(next ?: 0) }
    val focus = rememberLanding(desk)
    GuideCard {
        GuideHeading(RebateCopy.CONTENTS)
        RebateLessons.chapters.forEachIndexed { index, lesson ->
            if (index > 0) CouliDivider()
            ChapterRow(
                index = index,
                lesson = lesson,
                status =
                    when (index) {
                        in progress.read -> RebateCopy.READ
                        progress.recent -> RebateCopy.RECENT
                        else -> null
                    },
                landing = focus.takeIf { index == desk.chapter },
            ) { desk.openChapter(index) }
        }
    }
    GuideCard {
        GuideHeading(RebateCopy.FAQ)
        RebateLessons.questions.forEachIndexed { index, lesson ->
            if (index > 0) CouliDivider()
            GuideQuestion(lesson.question, lesson.answer)
        }
    }
    val version by board.purchaseStatusVersion.collectAsStateWithLifecycle()
    if (remember(board, version) { desk.platforms().isNotEmpty() }) {
        GuideHeading(RebateCopy.TUTORIALS)
        PlatformRail(board)
    }
    MoreQuestions(onHelp)
}

/** 只在从课时页回来时，把焦点还给刚才那一课。 */
@Composable
private fun rememberLanding(desk: RebateLookup): FocusRequester {
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { if (desk.takeLanding()) focus.requestFocus() }
    return focus
}

@Composable
private fun GuideCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4), content = content)
}

@Composable
private fun GuideCover(
    read: Set<Int>,
    label: String,
    start: () -> Unit,
) {
    val tint = CouliColors.brandSubtle
    val fill = Brush.linearGradient(listOf(tint, lerp(tint, CouliColors.brandPrimary, COVER_WARMTH)))
    val total = RebateLessons.chapters.size
    Column(
        Modifier
            .fillMaxWidth()
            .background(fill, RoundedCornerShape(CouliRadius.card))
            .padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                GuideHeading(if (read.size == total) RebateCopy.GUIDE_DONE else RebateCopy.GUIDE_INTRO)
                Text(RebateCopy.GUIDE_SAMPLE, style = CouliTypography.footnote, color = CouliColors.textPrimary)
                CouliButton(label, start, Modifier.testTag("rebate.guide.start"), size = CouliButtonSize.COMPACT)
            }
            if (!largeGuideText()) GuideBagArt(Modifier.size(96.dp, 88.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            Text(RebateCopy.progress(read.size), style = CouliTextStyles.captionMedium, color = CouliColors.textPrimary)
            repeat(total) { index ->
                val bar = if (index in read) CouliColors.brandEmphasis else CouliColors.backgroundSurface
                Box(Modifier.weight(1f).height(CouliSpacing.space1).background(bar, CircleShape))
            }
        }
    }
}

@Composable
private fun GuideHeading(
    label: String,
    modifier: Modifier = Modifier,
) {
    Text(label, modifier.semantics { heading() }, color = CouliColors.textPrimary, style = CouliTextStyles.sheetTitle)
}

@Composable
private fun ChapterRow(
    index: Int,
    lesson: GuideLesson,
    status: String?,
    landing: FocusRequester?,
    open: () -> Unit,
) {
    val large = largeGuideText()
    // 从课时页回来，焦点落在这一课的标题上；放在标题而不是整行，触摸返回时不会留一块按下的底色
    val anchor = if (landing == null) Modifier else Modifier.couliFocusTarget(landing).focusable()
    Row(
        Modifier
            .fillMaxWidth()
            .testTag("rebate.chapter.$index")
            .clickable(role = Role.Button, onClick = open)
            .padding(vertical = CouliSpacing.space3),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        StepNumber(index, CouliSpacing.space10, RoundedCornerShape(CouliRadius.button))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            Text(lesson.title, anchor, style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
            Text(lesson.summary, style = CouliTypography.caption, color = CouliColors.textSecondary)
            if (large) ChapterStatus(status)
        }
        if (!large) ChapterStatus(status)
        RowArrow()
    }
}

@Composable
private fun ChapterStatus(status: String?) {
    if (status == null) return
    val ink = if (status == RebateCopy.READ) CouliColors.statusSuccessText else CouliColors.brandEmphasis
    Text(status, style = CouliTextStyles.captionMedium, color = ink)
}

@Composable
private fun RowArrow() {
    Icon(CouliIcons.chevron, null, Modifier.size(CouliSizes.iconSmall), tint = CouliColors.textSecondary)
}

@Composable
private fun GuideQuestion(
    title: String,
    answer: String,
) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = if (open) RebateCopy.COLLAPSE else RebateCopy.EXPAND) {
                open = !open
            }.heightIn(min = CouliSizes.touchTarget)
            .padding(vertical = CouliSpacing.space3),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = CouliTextStyles.footnoteSemibold, color = CouliColors.textPrimary)
            Icon(
                CouliIcons.chevronDown,
                null,
                Modifier.size(CouliSizes.iconSmall).graphicsLayer { rotationZ = if (open) EXPANDED_ANGLE else 0f },
                tint = CouliColors.textSecondary,
            )
        }
        if (open) {
            Text(answer, Modifier.padding(top = CouliSpacing.space2), style = CouliTypography.footnote, color = CouliColors.textSecondary)
        }
    }
}

@Composable
private fun MoreQuestions(onHelp: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .couliCard()
            .clip(RoundedCornerShape(CouliRadius.card))
            .testTag("rebate.guide.help")
            .clickable(role = Role.Button, onClick = onHelp)
            .heightIn(min = CouliSizes.touchTarget)
            .padding(CouliSpacing.space4),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Text(RebateCopy.MORE_QUESTIONS, style = CouliTextStyles.footnoteMedium, color = CouliColors.textPrimary)
        Text(RebateCopy.MORE, Modifier.weight(1f), style = CouliTypography.caption, color = CouliColors.textSecondary)
        RowArrow()
    }
}

// ---------------------------------------------------------------- 课时页

/** [onOrders]、[onLedger] 打开订单列表和余额流水；没接时只写怎么走过去，不给点了没用的按钮。 */
@Composable
internal fun RebateChapter(
    board: AppClipboard,
    onOrders: (() -> Unit)?,
    onLedger: (() -> Unit)?,
) {
    val desk = board.rebateLookup
    val index = desk.chapter ?: return
    val lesson = RebateLessons.chapters[index]
    val total = RebateLessons.chapters.size
    val read = index in desk.progress.read
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    GuideCard {
        GuideHeading(lesson.title, Modifier.couliFocusTarget(focus).focusable())
        Text(
            if (read) RebateCopy.READ else RebateCopy.UNREAD,
            Modifier.padding(top = CouliSpacing.space1),
            style = CouliTypography.caption,
            color = CouliColors.textSecondary,
        )
        Column(Modifier.padding(vertical = CouliSpacing.space4), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space4)) {
            if (index == 0) SearchExample(desk.platforms().firstOrNull())
            lesson.steps.forEachIndexed { step, text -> LessonStepRow(step, text) }
        }
        ChapterPractice(index, desk, onOrders, onLedger)
    }
    Column(Modifier.fillMaxWidth().couliCard().padding(horizontal = CouliSpacing.space4)) {
        GuideQuestion(lesson.question, lesson.answer)
    }
    val ends = desk.endsGuide(total)
    if (!(ends && read)) {
        val label =
            when {
                ends -> RebateCopy.MARK_FINISH
                read -> RebateCopy.NEXT
                else -> RebateCopy.MARK_NEXT
            }
        CouliButton(label, { desk.advance(total) }, Modifier.fillMaxWidth().testTag("rebate.chapter.done"))
    }
    CouliButton(RebateCopy.TO_CONTENTS, desk::back, Modifier.fillMaxWidth(), variant = CouliButtonVariant.TEXT)
}

@Composable
internal fun ChapterPractice(
    index: Int,
    desk: RebateLookup,
    onOrders: (() -> Unit)?,
    onLedger: (() -> Unit)?,
) {
    when (index) {
        RebateLessons.ORDERS -> {
            PracticeButton(RebateCopy.SEE_ORDERS, RebateCopy.ORDERS_PATH, desk.leaving(onOrders))
        }

        RebateLessons.LEDGER -> {
            PracticeButton(RebateCopy.SEE_LEDGER, RebateCopy.LEDGER_PATH, desk.leaving(onLedger))
        }

        else -> {
            val query = RebateLessons.SAMPLE_QUERY
            PracticeButton(RebateCopy.trySearch(query), RebateCopy.searchPath(query), { desk.trySearch(query, null) })
        }
    }
}

private fun RebateLookup.leaving(go: (() -> Unit)?): (() -> Boolean)? =
    go?.let {
        {
            practice {
                it()
                true
            }
        }
    }

/** 练习按钮：打不开时停在这一课，下面补一句自己怎么走过去。 */
@Composable
private fun PracticeButton(
    label: String,
    path: String,
    open: (() -> Boolean)?,
) {
    var manual by remember { mutableStateOf(false) }
    if (open != null) {
        CouliButton(
            label,
            { manual = !open() },
            Modifier.fillMaxWidth().testTag("rebate.practice"),
            variant = CouliButtonVariant.SECONDARY,
        )
    }
    if (open == null || manual) PracticePath(path)
}

@Composable
private fun PracticePath(path: String) {
    Text(
        path,
        Modifier.padding(top = CouliSpacing.space2).semantics { liveRegion = LiveRegionMode.Polite },
        style = CouliTypography.footnote,
        color = CouliColors.textSecondary,
    )
}

@Composable
private fun LessonStepRow(
    index: Int,
    step: LessonStep,
) {
    Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
        StepNumber(index, CouliSpacing.space6, CircleShape)
        StepText(step)
    }
}

@Composable
private fun StepText(
    step: LessonStep,
    modifier: Modifier = Modifier,
    linked: Boolean = false,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
        val ink = if (linked) CouliColors.textLink else CouliColors.textPrimary
        Text(step.title, style = CouliTextStyles.bodySemibold, color = ink)
        Text(step.body, style = CouliTypography.footnote, color = CouliColors.textSecondary)
    }
}

/** 只是示意，不能点；读屏读成一段。 */
@Composable
private fun SearchExample(shop: String?) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(CouliColors.backgroundMuted, RoundedCornerShape(CouliRadius.button))
            .semantics(mergeDescendants = true) {}
            .padding(CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        Text(RebateCopy.EXAMPLE, style = CouliTextStyles.captionMedium, color = CouliColors.textSecondary)
        Row(
            Modifier
                .fillMaxWidth()
                .background(CouliColors.backgroundSurface, CircleShape)
                .padding(horizontal = CouliSpacing.space3, vertical = CouliSpacing.space2),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        ) {
            Icon(CouliIcons.search, null, Modifier.size(CouliSizes.iconSmall), tint = CouliColors.textSecondary)
            Text(RebateLessons.SAMPLE_QUERY, Modifier.weight(1f), style = CouliTypography.footnote, color = CouliColors.textPrimary)
            shop?.let {
                Text(ClipboardRules.displayNameOf(it), style = CouliTextStyles.footnoteSemibold, color = CouliColors.brandEmphasis)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
            MilkArt(Modifier.size(56.dp).clip(RoundedCornerShape(CouliRadius.small)))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                Text(RebateCopy.EXAMPLE_TITLE, style = CouliTextStyles.footnoteSemibold, color = CouliColors.textPrimary)
                Text(RebateCopy.EXAMPLE_NOTE, style = CouliTypography.caption, color = CouliColors.statusSuccessText)
            }
        }
    }
}

// ---------------------------------------------------------------- 平台教程

@Composable
internal fun ShoppingSteps(
    desk: RebateLookup,
    shop: String,
) {
    val guide = RebateLessons.platform(shop) ?: return
    val name = ClipboardRules.displayNameOf(shop)
    PlatformIcon(shop, Modifier.size(54.dp).clip(CircleShape), size = PlatformIconSize.HOME)
    val accent = CouliColors.brandEmphasis
    Text(
        buildAnnotatedString {
            append(RebateCopy.SHOP_TITLE_START)
            withStyle(SpanStyle(color = accent)) { append(name) }
            append(RebateCopy.SHOP_TITLE_END)
        },
        Modifier.semantics { heading() },
        style = CouliTypography.heading,
        color = CouliColors.textPrimary,
    )
    Text(RebateCopy.shopNote(shop, name), style = CouliTypography.footnote, color = CouliColors.textSecondary)
    GuideCard {
        GuideHeading(guide.title)
        PlatformSteps(desk, shop, guide)
    }
    GuideCard {
        Text(
            guide.question,
            Modifier.semantics { heading() },
            style = CouliTextStyles.bodySemibold,
            color = CouliColors.textPrimary,
        )
        Text(
            guide.answer,
            Modifier.padding(top = CouliSpacing.space2),
            style = CouliTypography.footnote,
            color = CouliColors.textSecondary,
        )
    }
    CouliButton(
        RebateCopy.checkShop(name),
        { desk.show(RebatePage.LOOKUP) },
        Modifier.fillMaxWidth().testTag("rebate.lesson.check"),
    )
}

private val platformStepIcons: List<ImageVector> get() = listOf(CouliIcons.search, CouliIcons.info, CouliIcons.orders)

/** 第一步点了直接去这个平台搜示例词；搜索打不开时，下面补一句自己怎么走过去。 */
@Composable
private fun PlatformSteps(
    desk: RebateLookup,
    shop: String,
    guide: PlatformGuide,
) {
    var manual by remember { mutableStateOf(false) }
    guide.steps.forEachIndexed { index, step ->
        val linked = index == 0
        val action =
            if (linked) {
                Modifier
                    .testTag("rebate.practice")
                    .clickable(role = Role.Button, onClickLabel = RebateCopy.trySearch(guide.query)) {
                        manual = !desk.trySearch(guide.query, shop)
                    }
            } else {
                Modifier.semantics(mergeDescendants = true) {}
            }
        Row(
            Modifier.fillMaxWidth().then(action).padding(vertical = CouliSpacing.space3),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            val ink = if (linked) CouliColors.textLink else CouliColors.textPrimary
            Icon(platformStepIcons[index], null, Modifier.size(CouliSizes.iconMedium), tint = ink)
            StepText(step, Modifier.weight(1f), linked)
            if (linked) RowArrow()
        }
        if (linked && manual) PracticePath(RebateCopy.searchPath(guide.query))
    }
}

/** 序号只给眼睛看，读屏按顺序读标题就够了。 */
@Composable
private fun StepNumber(
    index: Int,
    size: Dp,
    shape: Shape,
) {
    Box(
        Modifier
            .defaultMinSize(size, size)
            .background(CouliColors.brandSubtle, shape)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text((index + 1).toString(), style = CouliTextStyles.footnoteSemibold, color = CouliColors.brandEmphasis)
    }
}
