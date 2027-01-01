package com.couli.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.couli.app.privacy.LegalCopy
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.NavBar
import com.couli.core.designsystem.couliCard
import com.couli.generated.DefaultTexts
import java.time.OffsetDateTime
import java.time.ZoneId

@Composable
internal fun AgreementPage(
    copy: LegalCopy,
    onBack: () -> Unit,
    onOpenLink: ((String) -> Unit)?,
) {
    val rows = remember(copy) { consentArticleRows(parseConsentArticle(copy.body).orEmpty()) }
    val date = remember(copy.publishedAt) { agreementDate(copy.publishedAt) }
    Column(
        modifier = Modifier.fillMaxSize().background(CouliColors.backgroundCanvas).safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        NavBar(title = copy.title, backLabel = DefaultTexts.text("web_page.back").orEmpty(), onBack = onBack)
        key(copy.type, copy.version) {
            LazyColumn(
                // 白卡贴着正文：短文只有正文那么高，长文占满余下高度、在卡里滚动（仍逐段加载）
                modifier =
                    Modifier
                        .weight(1f, fill = false)
                        .widthIn(max = CONTENT_MAX_WIDTH.dp)
                        .fillMaxWidth()
                        .padding(
                            start = CouliSpacing.space4,
                            end = CouliSpacing.space4,
                            top = CouliSpacing.space2,
                            bottom = CouliSpacing.space4,
                        ).couliCard(),
                contentPadding = PaddingValues(CouliSpacing.space4),
            ) {
                item("version") {
                    AgreementLabel(ShellDraftTexts.RENEWAL_VERSION.replace("{version}", copy.version.toString()))
                }
                if (date != null) {
                    item("date") {
                        AgreementLabel(
                            ShellDraftTexts.AGREEMENT_UPDATED_DATE.replace("{date}", date),
                            Modifier.padding(top = CouliSpacing.space2),
                        )
                    }
                }
                consentArticleBody(rows, onOpenLink, onTextDisplayed = {})
            }
        }
    }
}

@Composable
private fun AgreementLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        modifier =
            modifier
                .background(CouliColors.backgroundMuted, RoundedCornerShape(CouliRadius.pill))
                .padding(horizontal = CouliSpacing.space2, vertical = CouliSpacing.space1),
        color = CouliColors.textSecondary,
        style = CouliTypography.caption,
    )
}

internal fun agreementDate(publishedAt: String): String? =
    runCatching {
        OffsetDateTime
            .parse(publishedAt)
            .atZoneSameInstant(ZoneId.of("Asia/Shanghai"))
            .toLocalDate()
            .toString()
    }.getOrNull()

private const val CONTENT_MAX_WIDTH = 600
