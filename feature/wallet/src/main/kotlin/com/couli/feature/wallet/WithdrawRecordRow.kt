package com.couli.feature.wallet

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTag
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.Skeleton
import com.couli.core.designsystem.couliCard

/** 一段（一个 Lazy 项）：月份标题（12 次文字、缩进 4）+ 每笔一张卡（W19 / W20，G-W08）。 */
@Composable
internal fun RecordSectionItem(
    section: RecordSection,
    ctx: RecordRenderContext,
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
        if (section.showMonth) {
            Box(modifier = Modifier.padding(horizontal = CouliSpacing.space1)) {
                Text(
                    text =
                        ctx.texts.format(
                            "withdraw_records.month",
                            mapOf("year" to section.year.toString(), "month" to section.month.toString()),
                        ),
                    style = CouliTypography.caption,
                    color = CouliColors.textSecondary,
                    modifier = Modifier.semantics { heading() },
                )
            }
        }
        section.items.forEach { RecordCard(RecordRowView(it, ctx), ctx) }
    }
}

/** 状态胶囊（W21）：色调与图标由 [withdrawalStatusTone] / [withdrawalStatusIcon] 决定，文字取字典。 */
@Composable
internal fun RecordStatusPill(view: RecordRowView) {
    val status = view.shown.status
    CouliTag(text = view.status, tone = withdrawalStatusTone(status), icon = withdrawalStatusIcon(status))
}

/** 展开箭头（W22）：20、次文字色；收起朝右，展开朝下。装饰图标，只挂测试标签、不单独播报。 */
@Composable
internal fun RecordArrow(
    id: String,
    expanded: Boolean,
) {
    Icon(
        imageVector = if (expanded) CouliIcons.chevronDown else CouliIcons.chevron,
        contentDescription = null,
        tint = CouliColors.textSecondary,
        modifier = Modifier.size(CouliSizes.iconMedium).testTag(RECORD_ARROW_PREFIX + id),
    )
}

/**
 * 记录骨架（W35）：白卡内 [rows] 行，每行与收起行同结构——金额块与状态块、时间账号块、副文案块；行高 98、左右内边距 16，
 * 行间分隔线画在行底（不占高度）。整卡读屏「加载中」。
 */
@Composable
internal fun RecordSkeletonCard(
    rows: Int,
    tag: String,
    description: String,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .couliCard()
                .semantics { contentDescription = description }
                .testTag(tag),
    ) {
        val line = CouliColors.borderSubtle
        repeat(rows) { row ->
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(SKELETON_ROW_HEIGHT.dp)
                        .drawBehind {
                            if (row < rows - 1) {
                                val y = size.height - CouliSizes.hairline.toPx() / 2
                                val inset = CouliSpacing.space4.toPx()
                                drawLine(line, Offset(inset, y), Offset(size.width - inset, y), CouliSizes.hairline.toPx())
                            }
                        }.padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space3),
            ) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    Skeleton(Modifier.size(SKELETON_AMOUNT_WIDTH.dp, SKELETON_TALL.dp))
                    Spacer(Modifier.weight(1f))
                    Skeleton(Modifier.size(SKELETON_STATUS_WIDTH.dp, SKELETON_TALL.dp))
                }
                Spacer(Modifier.height(CouliSpacing.space2))
                Skeleton(Modifier.size(SKELETON_CHANNEL_WIDTH.dp, SKELETON_SHORT.dp))
                Spacer(Modifier.height(CouliSpacing.space2))
                Skeleton(Modifier.size(SKELETON_HINT_WIDTH.dp, SKELETON_SHORT.dp))
            }
        }
    }
}

/** 测试标签：展开箭头（`record_arrow_<id>`）、首次加载骨架、加载更多骨架（测试交回 §2 约定）。 */
internal const val RECORD_ARROW_PREFIX = "record_arrow_"
internal const val RECORDS_LOADING_TAG = "records_loading"
internal const val RECORDS_LOADING_MORE_TAG = "records_loading_more"

// 骨架尺寸（dp）：行高 98 = 12 + 22 + 8 + 18 + 8 + 18 + 12；无画板精确尺寸，按收起行结构推导
private const val SKELETON_ROW_HEIGHT = 98
private const val SKELETON_TALL = 22
private const val SKELETON_SHORT = 18
private const val SKELETON_AMOUNT_WIDTH = 92
private const val SKELETON_STATUS_WIDTH = 70
private const val SKELETON_CHANNEL_WIDTH = 200
private const val SKELETON_HINT_WIDTH = 240
