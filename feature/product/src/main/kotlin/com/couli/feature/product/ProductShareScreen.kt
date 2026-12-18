package com.couli.feature.product

import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.couli.core.designsystem.CouliAlertDialog
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliToast
import com.couli.core.designsystem.NavBar
import com.couli.core.designsystem.ProductCardKeys
import com.couli.core.designsystem.couliCard
import com.couli.core.network.PageApi
import com.couli.core.network.ResultSignals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** 分享页的出口（App 给）。 */
class ProductShareActions(
    /** 返回（导航栏返回、生成中的【取消】、失败弹窗的【知道了】与返回键；页面本身的系统返回由导航出栈处理，结果相同）。 */
    val onBack: () -> Unit = {},
    /** 30101 / 30111 的【去授权】：经 Router 打开授权管理（参数为路由的平台）。 */
    val onAuthorize: (platform: String) -> Unit = {},
    val onRules: (() -> Unit)? = null,
    val onFailure: (Int) -> Unit = {},
)

/**
 * 分享页配置（路由 ProductShare：platform、product_key 必填，可带来源 link_id；item_ref 来自详情的进程内种子，路由里没有这一项）。
 * [product] 是进入时详情页的那张卡（进程内种子，只用于商品摘要；进程被回收后为 null，摘要改用文案段里的标题与价格行）。
 */
@Suppress("LongParameterList") // 执行器依赖、文案、请求、出口逐项给
class ProductShareConfig(
    val api: PageApi,
    val texts: ProductTexts,
    val request: ShareRequest,
    val product: JsonObject?,
    /** 此刻的会员账号（只接受发起时账号的回包）。 */
    val account: () -> String?,
    val images: ShareImageFetcher,
    /** 写剪贴板（App 写剪贴板的唯一入口，先记自写 hash）；返回是否写成。 */
    val copy: (String) -> Boolean,
    /** 系统分享交接（随宿主 Activity 给，每次组合更新）。 */
    val handoff: ShareHandoff,
    val actions: ProductShareActions = ProductShareActions(),
    val bindLeave: (leave: () -> Unit) -> Unit = {},
    val clock: () -> Long = System::currentTimeMillis,
    /** 进程被回收后自动恢复本页：先等本轮版本检查结果再生成（同详情页）；没有给时不等。 */
    val restoreGate: (suspend () -> Unit)? = null,
)

/** 页面提示（轻提示）。[id] 递增：同一句再次提示也重新播报。 */
data class ShareNotice(
    val key: String,
    val id: Long,
)

/** 分享页 ViewModel：执行器、素材缓存随回退栈条目；出栈的同步出口由 App 经 [ProductShareConfig.bindLeave] 先调，清理只是兜底。 */
class ProductShareViewModel(
    initial: ProductShareConfig,
    saved: SavedStateHandle,
) : ViewModel() {
    var config: ProductShareConfig = initial
        private set

    val controller =
        ProductShareController(
            api = initial.api,
            scope = viewModelScope,
            request = initial.request,
            account = initial.account,
            restoredKey = saved[K_KEY],
            onKey = { saved[K_KEY] = it },
            clock = initial.clock,
        )
    val images = ShareImageStore(initial.images, { bytes -> decodeForDisplay(bytes) }, viewModelScope)
    private val runner = ShareHandoffRunner(controller, images) { config.handoff }
    private val mutableNotice = MutableStateFlow<ShareNotice?>(null)
    val notice: StateFlow<ShareNotice?> = mutableNotice.asStateFlow()
    private var noticeSeq = 0L
    private var gone = false

    init {
        val restored = saved.contains(K_CREATED)
        saved[K_CREATED] = true
        initial.bindLeave(::leave)
        val gate = initial.restoreGate
        if (restored && gate != null) {
            viewModelScope.launch {
                gate()
                if (!gone) controller.start()
            }
        } else {
            controller.start()
        }
        // 物料到手即加载全部素材（网格与预览同一份字节）
        viewModelScope.launch {
            controller.state
                .map { it.materials }
                .distinctUntilChanged()
                .collect { materials -> materials?.let { images.request(it.tiles.map(ShareTileSource::url)) } }
        }
    }

    fun update(next: ProductShareConfig) {
        config = next
    }

    /** 复制（完整文案 / 只复制口令 / 只复制链接）：经 App 写剪贴板的唯一入口，成功提示「已复制」。 */
    fun copy(text: String?) {
        if (gone || text.isNullOrEmpty()) return
        notify(if (config.copy(text)) ShareKeys.COPIED else ShareKeys.COPY_FAILED)
    }

    /** 【分享】：只在用户点它时交给系统分享（F6）；不自动复制文案。 */
    fun share(basis: String) {
        if (gone) return
        viewModelScope.launch {
            when (runner.run(basis)) {
                ShareHandoffOutcome.IMAGES_NOT_READY -> notify(ShareKeys.IMAGES_NOT_READY)
                ShareHandoffOutcome.UNAVAILABLE -> notify(ShareKeys.SHARE_UNAVAILABLE)
                else -> Unit
            }
        }
    }

    fun consumeNotice(id: Long) {
        if (mutableNotice.value?.id == id) mutableNotice.value = null
    }

    private fun notify(key: String) {
        noticeSeq += 1
        mutableNotice.value = ShareNotice(key, noticeSeq)
    }

    private fun leave() {
        gone = true
        controller.leave()
        images.close()
    }

    override fun onCleared() {
        leave()
        super.onCleared()
    }

    private companion object {
        const val K_CREATED = "share_vm_created"
        const val K_KEY = "share_idempotency_key"
        const val MAX_EDGE = 1600

        /** 按显示需要降采样解码（在 Default 上）；交给系统分享的仍是原始字节。 */
        suspend fun decodeForDisplay(bytes: ByteArray): ImageBitmap? =
            withContext(Dispatchers.Default) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= MAX_EDGE || bounds.outHeight / (sample * 2) >= MAX_EDGE) sample *= 2
                BitmapFactory
                    .decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                    ?.asImageBitmap()
            }
    }
}

/** 测试与冒烟用的标记。 */
object ShareTags {
    const val PAGE = "share_page"
    const val GENERATING = "share_generating"
    const val CANCEL = "share_cancel"
    const val FAILED = "share_failed"
    const val CONTENT = "share_content"
    const val EST_PROMO = "share_est_promo"
    const val SELECT_ALL = "share_select_all"
    const val SELECTED_COUNT = "share_selected_count"
    const val COPY_BOX = "share_copy_box"
    const val EDIT = "share_edit"
    const val EDIT_DONE = "share_edit_done"
    const val EDIT_CANCEL = "share_edit_cancel"
    const val EDIT_FIELD = "share_edit_field"
    const val TOKEN_COPY = "share_token_copy"
    const val COPY_ONLY = "share_copy_only"
    const val COPY_TEXT = "share_copy_text"
    const val SHARE = "share_system_share"
    const val NOTICE = "share_notice"

    fun part(part: SharePart): String = "share_part_${part.wire}"
}

/**
 * 分享商品页（设计稿 ProductShare-v2、ProductShareConverting-v2、ProductShareUnavailable-v2、ProductShareEdit / Edited / EditOverwriteConfirm-v2、
 * ProductShareNoImage-v2；APP-13s）。生成中用本页整页加载（居中加载卡 +【取消】，画板 Converting 的同款卡片放在分享页自身，不压在详情上）；
 * 失败为系统确认框【知道了】【重试】（授权类为【去授权】，回来后【重试】）。本切片不显示微信直达、保存图片、查看分享订单（未接入，不放空按钮）。
 */
@Composable
fun ProductShareScreen(config: ProductShareConfig) {
    val model: ProductShareViewModel = viewModel { ProductShareViewModel(config, createSavedStateHandle()) }
    model.update(config)
    val state by model.controller.state.collectAsStateWithLifecycle()
    val texts = config.texts
    LaunchedEffect(state.failure) {
        state.failure?.let { config.actions.onFailure(it.code) }
    }
    // 系统返回 / 预测性返回交给导航（出栈即离开本页，与【返回】同一结果），本页不常开 BackHandler（android.md §1「返回」）；
    // 失败弹窗、改勾选确认、大图预览是系统窗口，返回先关它们
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(CouliColors.backgroundCanvas)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .testTag(ShareTags.PAGE),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        NavBar(
            title = texts.text(ShareKeys.TITLE),
            backLabel = texts.text(ShareKeys.BACK),
            onBack = config.actions.onBack,
            handleSystemBack = false,
            modifier = Modifier.widthIn(max = CONTENT_MAX_WIDTH.dp).windowInsetsPadding(horizontalSafeArea),
        )
        when (state.phase) {
            SharePhase.READY -> ReadyContent(state, model, texts)
            SharePhase.FAILED -> Box(Modifier.weight(1f).fillMaxWidth().testTag(ShareTags.FAILED))
            else -> GeneratingContent(texts, config.actions.onBack)
        }
    }
    state.failure?.takeIf { state.phase == SharePhase.FAILED }?.let { failure -> FailureDialog(failure, model, texts) }
    NoticeHost(model, texts)
}

/** 生成中（ProductShareConverting-v2 的居中加载卡 +【取消】：取消即离开本页，在途请求随页面作废）。 */
@Composable
private fun ColumnScope.GeneratingContent(
    texts: ProductTexts,
    onCancel: () -> Unit,
) {
    Box(modifier = Modifier.weight(1f).fillMaxWidth().testTag(ShareTags.GENERATING), contentAlignment = Alignment.Center) {
        ShareGeneratingCard(
            message = texts.text(ShareKeys.GENERATING),
            cancel = texts.text(ShareKeys.GENERATING_CANCEL),
            onCancel = onCancel,
        )
    }
}

/** 生成失败（ProductShareUnavailable-v2）：系统确认框；返回 / 点外部按【知道了】处理（离开本页）。 */
@Composable
private fun FailureDialog(
    failure: ShareFailure,
    model: ProductShareViewModel,
    texts: ProductTexts,
) {
    val config = model.config
    val vars =
        mapOf(
            "platform_name" to texts.text(ProductCardKeys.platform(config.request.platform)),
            "trace6" to ResultSignals.trace6(failure.traceId),
        )
    val message = texts.format(failure.textKey, vars).ifEmpty { texts.text(ShareKeys.GENERATE_FAILED) }
    val authorize = failure.kind == ShareFailureKind.AUTH && !failure.authVisited
    val confirm =
        when {
            failure.kind == ShareFailureKind.FINAL -> texts.text(ShareKeys.FAILED_DISMISS)
            authorize -> texts.text(ShareKeys.AUTHORIZE)
            else -> texts.text(ShareKeys.RETRY)
        }
    val onConfirm: () -> Unit = {
        when {
            failure.kind == ShareFailureKind.FINAL -> {
                config.actions.onBack()
            }

            authorize -> {
                model.controller.markAuthVisited()
                config.actions.onAuthorize(config.request.platform)
            }

            // 42901 限时禁用期间不重试（执行器同样拒绝）
            else -> {
                model.controller.retry()
            }
        }
    }
    CouliAlertDialog(
        title = message,
        confirmText = confirm,
        onConfirm = onConfirm,
        onDismissRequest = config.actions.onBack,
        dismissText = texts.text(ShareKeys.FAILED_DISMISS).takeIf { failure.kind != ShareFailureKind.FINAL },
        modifier = Modifier.testTag(ShareTags.FAILED),
    )
}

@Composable
private fun ColumnScope.ReadyContent(
    state: ShareSnapshot,
    model: ProductShareViewModel,
    texts: ProductTexts,
) {
    val materials = state.materials ?: return
    val copy = state.copyState ?: return
    val basis = texts.text(if (materials.hasCoupon) ShareKeys.PRICE_BASIS else ShareKeys.PRICE_BASIS_GENERAL)
    val entries by model.images.entries.collectAsStateWithLifecycle()
    val tiles = shareTiles(materials, entries, texts)
    Column(
        modifier =
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .testTag(ShareTags.CONTENT),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier =
                Modifier
                    .widthIn(max = CONTENT_MAX_WIDTH.dp)
                    .fillMaxWidth()
                    .windowInsetsPadding(horizontalSafeArea)
                    .detailContentPadding(),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            Column(Modifier.fillMaxWidth().couliCard()) {
                ShareSummary(materials, model.config, texts)
                EstPromoBanner(materials.estPromo, texts, model.config.actions.onRules)
            }
            ShareCopyCard(materials, copy, model.controller, texts, basis)
            ShareImagesCard(tiles, state.selection, model.controller, texts)
            ShareTokenCard(materials, texts) { model.copy(it) }
            model.controller.fullText(basis)?.let { body ->
                RecipientPreview(tiles, state.selection, body, texts, model.controller::moveImage)
            }
            ShareRuleNote(texts)
        }
    }
    ShareBottomBar(materials, copy, texts, onCopyOnly = model::copy, onCopyText = { model.copy(model.controller.fullText(basis)) }) {
        model.share(basis)
    }
    copy.pendingToggle?.let {
        CouliAlertDialog(
            title = texts.text(ShareKeys.REGEN_CONFIRM),
            confirmText = texts.text(ShareKeys.CONFIRM_OK),
            onConfirm = model.controller::confirmOverwrite,
            onDismissRequest = model.controller::cancelOverwrite,
            dismissText = texts.text(ShareKeys.CONFIRM_CANCEL),
        )
    }
    state.preview?.let { index ->
        ShareImageViewer(
            tiles = tiles,
            initialIndex = index,
            order = state.selection,
            onToggle = model.controller::toggleImage,
            onRetry = { page -> materials.tiles.getOrNull(page)?.let { model.images.retry(it.url) } },
            onClose = model.controller::closePreview,
            texts = viewerTexts(texts),
        )
    }
}

/** 轻提示（已复制、复制失败、图片没取到、拉不起系统分享）：页顶，约 2 秒后收起。 */
@Composable
private fun NoticeHost(
    model: ProductShareViewModel,
    texts: ProductTexts,
) {
    val notice by model.notice.collectAsStateWithLifecycle()
    val current = notice ?: return
    LaunchedEffect(current.id) {
        delay(NOTICE_MILLIS)
        model.consumeNotice(current.id)
    }
    Box(modifier = Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        CouliToast(
            message = texts.text(current.key),
            announcementId = current.id,
            modifier = Modifier.padding(top = CouliSpacing.space12).testTag(ShareTags.NOTICE),
        )
    }
}

private const val NOTICE_MILLIS = 2_000L
