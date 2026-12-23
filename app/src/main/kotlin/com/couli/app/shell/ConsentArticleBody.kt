package com.couli.app.shell

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.LocalProductImageLoader

/** Keep every leaf lazy, including paragraphs deep inside list items and quotations. */
internal fun consentArticleRows(blocks: List<ArticleBlock>): List<ConsentArticleRow> = buildList { addArticleRows(blocks, emptyList()) }

internal data class ConsentArticleRow(
    val block: ArticleBlock,
    val insets: List<ArticleInset>,
) {
    val quote: ArticleInset.Quote? = insets.firstNotNullOfOrNull { it as? ArticleInset.Quote }
}

internal sealed interface ArticleInset {
    class Quote : ArticleInset

    data class ListItem(
        val marker: String?,
    ) : ArticleInset
}

private fun MutableList<ConsentArticleRow>.addArticleRows(
    blocks: List<ArticleBlock>,
    insets: List<ArticleInset>,
) {
    blocks.forEachIndexed { index, block ->
        // Subsequent paragraphs keep the list indentation but do not repeat the marker.
        val current = if (index == 0) insets else insets.withoutMarkers()
        when (block) {
            is ArticleBlock.Quote -> {
                addArticleRows(block.blocks, current + ArticleInset.Quote())
            }

            is ArticleBlock.ListBlock -> {
                block.items.forEachIndexed { itemIndex, item ->
                    val parent = if (itemIndex == 0) current else current.withoutMarkers()
                    val marker = if (block.ordered) "${block.start.toLong() + itemIndex}." else "•"
                    addArticleRows(item, parent + ArticleInset.ListItem(marker))
                }
            }

            else -> {
                add(ConsentArticleRow(block, current))
            }
        }
    }
}

private fun List<ArticleInset>.withoutMarkers(): List<ArticleInset> =
    map { if (it is ArticleInset.ListItem) ArticleInset.ListItem(null) else it }

internal fun LazyListScope.consentArticleBody(
    rows: List<ConsentArticleRow>,
    onOpenLink: ((String) -> Unit)?,
    onTextDisplayed: () -> Unit,
) {
    items(rows.size, key = { "article-$it" }) { index ->
        val row = rows[index]
        val startsQuote = row.quote !== rows.getOrNull(index - 1)?.quote
        val endsQuote = row.quote !== rows.getOrNull(index + 1)?.quote
        ArticleRow(row, startsQuote, endsQuote, onOpenLink, onTextDisplayed)
    }
}

@Composable
private fun ArticleRow(
    row: ConsentArticleRow,
    startsQuote: Boolean,
    endsQuote: Boolean,
    onOpenLink: ((String) -> Unit)?,
    onTextDisplayed: () -> Unit,
) {
    val quotes = row.insets.count { it is ArticleInset.Quote }
    val markers = row.insets.filterIsInstance<ArticleInset.ListItem>()
    // Match the nesting in the document while keeping a readable text column at large font scales.
    val indent = ((markers.size - 1).coerceAtLeast(0) + quotes).coerceAtMost(MAX_VISUAL_INDENT)
    val style =
        if (row.quote != null) {
            val top = if (startsQuote) CouliRadius.button else CouliSpacing.space0
            val bottom = if (endsQuote) CouliRadius.button else CouliSpacing.space0
            Modifier
                .padding(top = if (startsQuote) CouliSpacing.space4 else CouliSpacing.space0)
                .background(CouliColors.backgroundMuted, RoundedCornerShape(top, top, bottom, bottom))
                .padding(
                    start = CouliSpacing.space2,
                    end = CouliSpacing.space2,
                    top = CouliSpacing.space2,
                    bottom = if (endsQuote) CouliSpacing.space2 else CouliSpacing.space0,
                )
        } else {
            Modifier.padding(top = CouliSpacing.space4)
        }
    Row(
        modifier = Modifier.fillMaxWidth().then(style).padding(start = CouliSpacing.space4 * indent),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        if (markers.isNotEmpty()) {
            Text(
                text = markers.mapNotNull { it.marker }.joinToString(" ").ifEmpty { " " },
                modifier = Modifier.widthIn(min = CouliSpacing.space6, max = CouliSpacing.space16).alignByBaseline(),
                color = CouliColors.textSecondary,
                style = CouliTextStyles.captionSemibold,
            )
        }
        val content = Modifier.weight(1f)
        when (val block = row.block) {
            is ArticleBlock.Text -> ArticleText(block, onOpenLink, content.alignByBaseline(), onTextDisplayed)
            is ArticleBlock.Image -> ArticleImage(block.image, content.heightIn(max = CouliSpacing.space16 * 3))
            ArticleBlock.Rule -> HorizontalDivider(modifier = content, color = CouliColors.borderSubtle)
            is ArticleBlock.Quote, is ArticleBlock.ListBlock -> Unit
        }
    }
}

@Composable
private fun ArticleText(
    block: ArticleBlock.Text,
    onOpenLink: ((String) -> Unit)?,
    modifier: Modifier,
    onTextDisplayed: () -> Unit,
) {
    val linkStyle = TextLinkStyles(style = SpanStyle(color = CouliColors.textLink, textDecoration = TextDecoration.Underline))
    val imageSize = with(LocalDensity.current) { CouliSizes.iconLarge.toSp() }
    val images = mutableMapOf<String, InlineTextContent>()
    val text =
        buildAnnotatedString {
            block.content.forEachIndexed { index, inline ->
                when (inline) {
                    ArticleInline.Break -> {
                        append('\n')
                    }

                    is ArticleInline.Image -> {
                        val id = index.toString()
                        appendInlineContent(id, inline.alt.ifBlank { " " })
                        images[id] =
                            InlineTextContent(Placeholder(imageSize, imageSize, PlaceholderVerticalAlign.TextCenter)) {
                                ArticleImage(inline, Modifier.size(CouliSizes.iconLarge))
                            }
                    }

                    is ArticleInline.Text -> {
                        val start = length
                        if (inline.href != null && onOpenLink != null) {
                            withLink(LinkAnnotation.Clickable(inline.href, linkStyle) { onOpenLink(inline.href) }) {
                                append(inline.text)
                            }
                        } else {
                            append(inline.text)
                        }
                        addStyle(
                            SpanStyle(
                                fontWeight = FontWeight.SemiBold.takeIf { inline.bold },
                                fontStyle = FontStyle.Italic.takeIf { inline.italic },
                            ),
                            start,
                            length,
                        )
                    }
                }
            }
        }
    val heading = if (block.heading != null) Modifier.semantics { heading() } else Modifier
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null, referentialEqualityPolicy()) }
    Text(
        text = text,
        inlineContent = images,
        style = articleStyle(block.heading),
        color = CouliColors.textPrimary,
        onTextLayout = { textLayout = it },
        modifier =
            modifier.then(heading).onGloballyPositioned { coordinates ->
                val layout = textLayout ?: return@onGloballyPositioned
                val visible = coordinates.boundsInRoot()
                val origin = coordinates.positionInRoot().y
                if (visible.width > 0 && layout.hasVisibleTextLine(visible.top - origin, visible.bottom - origin)) onTextDisplayed()
            },
    )
}

@Composable
private fun articleStyle(heading: ArticleHeading?): TextStyle =
    when (heading) {
        ArticleHeading.PRIMARY -> CouliTypography.title
        ArticleHeading.SECONDARY -> CouliTextStyles.bodySemibold
        ArticleHeading.TERTIARY -> CouliTextStyles.footnoteSemibold
        null -> CouliTypography.footnote
    }

private fun TextLayoutResult.hasVisibleTextLine(
    top: Float,
    bottom: Float,
): Boolean {
    val text = layoutInput.text.text
    return (getLineForVerticalPosition(top)..getLineForVerticalPosition(bottom)).any { line ->
        getLineTop(line) >= top && getLineBottom(line) <= bottom &&
            text.substring(getLineStart(line), getLineEnd(line, visibleEnd = true)).isNotBlank()
    }
}

@Composable
private fun ArticleImage(
    image: ArticleInline.Image,
    modifier: Modifier,
) {
    val loader = LocalProductImageLoader.current
    val bitmap by produceState<ImageBitmap?>(null, image.url, loader) {
        value = loader?.load(image.url)
    }
    val loaded = bitmap
    if (loaded != null) {
        Image(
            bitmap = loaded,
            contentDescription = image.alt.ifEmpty { null },
            modifier = modifier.clip(RoundedCornerShape(CouliRadius.small)),
            contentScale = ContentScale.Fit,
        )
    } else if (image.alt.isNotEmpty()) {
        Text(text = image.alt, modifier = modifier, style = CouliTypography.footnote, color = CouliColors.textSecondary)
    }
}

private const val MAX_VISUAL_INDENT = 3
