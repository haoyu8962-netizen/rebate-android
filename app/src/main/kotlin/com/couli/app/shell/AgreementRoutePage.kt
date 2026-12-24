package com.couli.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withStarted
import com.couli.app.privacy.LegalCopy
import com.couli.app.routing.ROUTE_PAGE_TAG_PREFIX
import com.couli.app.routing.RouteDestination
import com.couli.app.web.AppWeb
import com.couli.core.designsystem.CouliColors

/** Agreement 路由（所有入口共用）：包内副本能用就显示包内，不依赖网络；其余原样走 [online]（线上 H5 页）。 */
@Composable
internal fun AgreementRoutePage(
    page: RouteDestination,
    web: AppWeb,
    onBack: () -> Unit,
    online: @Composable () -> Unit,
) {
    val request = remember(page.paramsJson) { AgreementRequest.of(page.paramsJson) }
    if (request == null) online() else BundledAgreement(page, request, web, onBack, online)
}

@Composable
private fun BundledAgreement(
    page: RouteDestination,
    request: AgreementRequest,
    web: AppWeb,
    onBack: () -> Unit,
    online: @Composable () -> Unit,
) {
    // 来源进页时定下，之后配置更新、旋转屏幕、从别的页面返回都不变；正数为包内的那一版（装了新包、版本对不上时重新判断）
    var source by rememberSaveable { mutableIntStateOf(UNDECIDED) }
    var asked by rememberSaveable { mutableStateOf(false) }
    var copy by remember { mutableStateOf<LegalCopy?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(request, web, lifecycle) {
        if (source == ONLINE) return@LaunchedEffect
        val bundled = web.legalCopy(request.type)
        if (source == UNDECIDED || source != bundled?.version) {
            val local = request.showsBundled(bundled?.version, web.legalVersion(request.type))
            source = if (bundled != null && local) bundled.version else ONLINE
        }
        copy = bundled
        if (source == ONLINE || asked || !request.asksOnline) return@LaunchedEffect
        val latest = web.currentAgreementVersion(request.type)
        // 页面已出栈（退场过渡中）时等不到 STARTED，迟到的结果不生效；只是切到后台的，回来再换
        lifecycle.withStarted {
            asked = true
            if (latest != null && latest > source) source = ONLINE
        }
    }
    val shown = copy
    val context = LocalContext.current
    when {
        source == ONLINE -> {
            online()
        }

        shown != null -> {
            Box(modifier = Modifier.fillMaxSize().testTag(ROUTE_PAGE_TAG_PREFIX + page.name)) {
                AgreementPage(shown, onBack) { url -> openArticleLink(context, web, url) }
            }
        }

        // 第一次读包内文件的几毫秒
        else -> {
            Box(modifier = Modifier.fillMaxSize().background(CouliColors.backgroundCanvas))
        }
    }
}

private const val UNDECIDED = 0
private const val ONLINE = -1
