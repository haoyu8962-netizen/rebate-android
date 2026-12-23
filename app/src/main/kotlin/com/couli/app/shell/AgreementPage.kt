package com.couli.app.shell

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.couli.app.privacy.LegalCopy
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.NavBar
import com.couli.generated.DefaultTexts

/** 包内协议的阅读页。最简占位（只有顶栏标题、版本号与正文），正式界面在另一分支的同名文件，合并时用那一份。 */
@Composable
internal fun AgreementPage(
    copy: LegalCopy,
    onBack: () -> Unit,
    onOpenLink: ((String) -> Unit)?,
) {
    val rows = remember(copy) { consentArticleRows(parseConsentArticle(copy.body).orEmpty()) }
    LazyColumn(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
        item { NavBar(title = copy.title, backLabel = DefaultTexts.text("web_page.back").orEmpty(), onBack = onBack) }
        item {
            Text(
                text = ShellDraftTexts.RENEWAL_VERSION.replace("{version}", copy.version.toString()),
                style = CouliTypography.footnote,
                color = CouliColors.textSecondary,
            )
        }
        consentArticleBody(rows, onOpenLink, onTextDisplayed = {})
    }
}
