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
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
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
import com.couli.core.clientcore.ClientEvent
import com.couli.core.clientcore.ClientEvents
import com.couli.core.clientcore.ShareCopyKind
import com.couli.core.clientcore.ShareHandoffHandoffChannel
import com.couli.core.clientcore.ShareHandoffResult
import com.couli.core.designsystem.CouliAlertDialog
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSnackbarHost
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliToast
import com.couli.core.designsystem.NavBar
import com.couli.core.designsystem.SnackbarAnchor
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.couliFocusTarget
import com.couli.core.designsystem.rememberSkeletonVisible
import com.couli.core.designsystem.snackbarAnchor
import com.couli.core.network.PageApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    /** 返回（导航栏返回、失败页的【返回商品】【返回】【知道了】；页面本身的系统返回由导航出栈处理，结果相同）。 */
    val onBack: () -> Unit = {},
    /** 分享规则半屏的尾句：去帮助中心看完整规则；没配这篇文章为 null。 */
    val onRules: (() -> Unit)? = null,
    val onFailure: (Int) -> Unit = {},
    /** 统一客服出口；没有为 null。 */
    val onContact: (() -> Unit)? = null,
    /** 【查看分享订单】；此刻去不了为 null。 */
    val onOrders: (() -> Unit)? = null,
    /** 授权说明关掉后焦点回到的【去授权】。 */
    val authorizeFocus: FocusRequester? = null,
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
    /** 同一次登录、同一平台的返利停用时（不管哪一页问出来的），App 调交出来的这个入口。 */
    val bindStop: (stop: () -> Unit) -> Unit = {},
    /** 存幂等键时一起存下的记号；[keyUsable] 凭它判断存着的键是不是得知停用之前的，是就不再用。 */
    val keyMark: () -> String = { "" },
    val keyUsable: (mark: String?) -> Boolean = { true },
    /** 服务端对这个平台返利的明确答复，口径同 [ProductShareController] 的 onRebate。 */
    val onRebate: (stopped: Boolean) -> Unit = {},
    val clock: () -> Long = System::currentTimeMillis,
    /** 进程被回收后自动恢复本页：先等本轮版本检查结果再生成（同详情页）；没有给时不等。 */
    val restoreGate: (suspend () -> Unit)? = null,
    /** 存图到系统相册；本机存不了（Android 8、9）为 null，不显示【保存图片】。 */
    val saver: ShareImageSaver? = null,
    /** 此刻是第几次登录；[sameSession] 为 false：这一页属于上一次登录，不再继续，点什么都回到来路。 */
    val session: () -> Any? = { null },
    val sameSession: () -> Boolean = { true },
    /** 【去授权】的执行；没有给时不能在本页授权。 */
    val authorizer: ShareAuthorizer? = null,
    /** 从商品详情进来的（出路写「返回商品」）；从分享赚进来、进程被回收后不知道来路的写「返回」。 */
    val fromProduct: Boolean = false,
    /** 分步埋点（03 §4.7 RA-06）；是否同意隐私由 App 的埋点队列把关。 */
    val track: (ClientEvent) -> Unit = {},
)

/** 页面提示（轻提示）。[id] 递增：同一句再次提示也重新播报。 */
data class ShareNotice(
    val key: String,
    val id: Long,
    val vars: Map<String, String> = emptyMap(),
)

/** 分享页的分步埋点（03 §4.7 RA-06；events.json share_*）：只记动作与结果，不带链接、口令与文案。 */
internal object ShareEvents {
    private const val PAGE = "ProductShare"
    const val STAGE_GENERATE = "generate"
    const val STAGE_SAVE = "save_images"
    const val STAGE_HANDOFF = "handoff"

    fun generated(ok: Boolean): ClientEvent = ClientEvents.shareGenerate(PAGE, if (ok) "success" else "failed")

    fun copied(kind: ShareCopyKind): ClientEvent = ClientEvents.shareCopy(PAGE, kind)

    fun saved(count: ShareSaveCount): ClientEvent =
        ClientEvents.shareSaveImages(
            PAGE,
            total = count.total.toLong(),
            succeeded = count.succeeded.toLong(),
            failed = count.failed.toLong(),
            cancelled = count.cancelled.toLong(),
        )

    /** 系统分享面板：拉起即已交出；用户在面板里取消系统不回传，记不到。没有发起交接的（编辑中、重复点击）不记。 */
    fun handedOff(outcome: ShareHandoffOutcome): ClientEvent? =
        when (outcome) {
            ShareHandoffOutcome.HANDED_OFF -> ShareHandoffResult.HANDED_OFF
            ShareHandoffOutcome.UNAVAILABLE, ShareHandoffOutcome.IMAGES_NOT_READY -> ShareHandoffResult.FAILED
            ShareHandoffOutcome.NOT_READY, ShareHandoffOutcome.BUSY -> null
        }?.let { ClientEvents.shareHandoff(PAGE, ShareHandoffHandoffChannel.SYSTEM, it) }

    fun cancelled(stage: String): ClientEvent = ClientEvents.shareCancel(PAGE, stage)
}

/** 存在回退栈条目里的幂等键，进程被回收后凭它接着问同一次请求；键和记号一起写、一起删。 */
private class SavedShareKey(
    private val saved: SavedStateHandle,
    private val mark: () -> String,
    private val usable: (mark: String?) -> Boolean,
) {
    /** 存着的键；已经不能用的当场删掉。 */
    fun restore(): String? = saved.get<String>(KEY)?.takeIf { usable(saved[MARK]) } ?: null.also { store(null) }

    fun store(key: String?) {
        if (key == null) {
            saved.remove<String>(KEY)
            saved.remove<String>(MARK)
        } else {
            saved[KEY] = key
            saved[MARK] = mark()
        }
    }

    private companion object {
        const val KEY = "share_idempotency_key"
        const val MARK = "share_idempotency_key_mark"
    }
}

/** 分享页 ViewModel：执行器、素材缓存随回退栈条目；出栈的同步出口由 App 经 [ProductShareConfig.bindLeave] 先调，清理只是兜底。 */
@Suppress("TooManyFunctions") // 页面上每个动作一个入口
class ProductShareViewModel(
    initial: ProductShareConfig,
    saved: SavedStateHandle,
) : ViewModel() {
    var config: ProductShareConfig = initial
        private set

    private val savedKey = SavedShareKey(saved, initial.keyMark, initial.keyUsable)
    val images = ShareImageStore(initial.images, { bytes -> decodeForDisplay(bytes) }, viewModelScope)
    val controller =
        ProductShareController(
            api = initial.api,
            scope = viewModelScope,
            request = initial.request,
            account = initial.account,
            session = initial.session,
            restoredKey = savedKey.restore(),
            onKey = savedKey::store,
            onGenerated = { config.track(ShareEvents.generated(it)) },
            authorizer = { config.authorizer },
            onNotAuthorized = ::notAuthorized,
            imageReady = images::isReady,
            onRebate = { config.onRebate(it) },
            clock = initial.clock,
        )
    private val runner = ShareHandoffRunner(controller, images) { config.handoff }
    private val saves =
        ShareSaveRunner(
            scope = viewModelScope,
            saver = { config.saver },
            bytes = images::bytes,
            notify = ::notify,
            onFinished = { config.track(ShareEvents.saved(it)) },
        )

    /** 正在保存图片（按钮显示「保存中」）。 */
    val saving: StateFlow<Boolean> = saves.saving
    private val mutableNotice = MutableStateFlow<ShareNotice?>(null)
    val notice: StateFlow<ShareNotice?> = mutableNotice.asStateFlow()
    private var noticeSeq = 0L
    private var sharing: Job? = null
    private var gone = false
    private var sentBack = false

    init {
        val restored = saved.contains(K_CREATED)
        saved[K_CREATED] = true
        initial.bindLeave(::leave)
        initial.bindStop(::stop)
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
        viewModelScope.launch { images.entries.collect { controller.imagesChanged() } }
    }

    fun update(next: ProductShareConfig) {
        config = next
    }

    /** 【重试】。 */
    fun retry() = ifSameSession { controller.retry() }

    /** 【去授权】。 */
    fun authorize() = ifSameSession { controller.authorize() }

    /** 这一页属于上一次登录时不再继续，只回到来路；连点也只回一次。 */
    private fun ifSameSession(action: () -> Unit) {
        if (config.sameSession()) {
            action()
        } else if (!sentBack) {
            sentBack = true
            config.actions.onBack()
        }
    }

    /** 授权没有完成：停在本页；用户自己取消的不提示，再授权也没用的已经写在页面上。 */
    private fun notAuthorized(outcome: ShareAuthOutcome) {
        when (outcome) {
            ShareAuthOutcome.Failed -> notify(ShareKeys.AUTH_FAILED)
            ShareAuthOutcome.Unknown -> notify(ShareKeys.AUTH_UNKNOWN)
            is ShareAuthOutcome.RateLimited -> notify(ShareKeys.RATE_LIMITED)
            ShareAuthOutcome.Authorized, ShareAuthOutcome.Cancelled, is ShareAuthOutcome.Refused -> Unit
        }
    }

    /** 复制（完整文案 / 只复制口令 / 只复制链接）：经 App 写剪贴板的唯一入口，成功提示「已复制」。 */
    fun copy(
        text: String?,
        kind: ShareCopyKind,
    ) {
        if (gone || text.isNullOrEmpty()) return
        val copied = config.copy(text)
        if (copied) config.track(ShareEvents.copied(kind))
        notifyCopied(copied, ShareKeys.COPIED)
    }

    private fun notifyCopied(
        copied: Boolean,
        done: String,
    ) {
        notify(if (copied) done else ShareKeys.COPY_FAILED)
    }

    /** 【只复制淘口令 / 只复制链接】。 */
    fun copyToken(materials: ShareMaterialsModel) {
        val tpwd = materials.tpwd
        copy(tpwd ?: materials.shareUrl, if (tpwd != null) ShareCopyKind.TPWD_ONLY else ShareCopyKind.LINK_ONLY)
    }

    /** 【保存图片】：把勾选的图存进系统相册；只有这里写相册，【分享】只用临时文件。 */
    fun saveImages() {
        if (!gone) saves.save(controller.selectedUrls())
    }

    /** 大图里的【保存这张】。 */
    fun saveImage(index: Int) {
        val url =
            controller.state.value.materials
                ?.tiles
                ?.getOrNull(index)
                ?.url ?: return
        if (!gone) saves.save(listOf(url), one = true)
    }

    fun retryImage(index: Int) {
        controller.state.value.materials
            ?.tiles
            ?.getOrNull(index)
            ?.let { images.retry(it.url) }
    }

    /** 【分享】：先把完整文案复制好，再交给系统分享（F6、D-06）；没选图也一样，用户在面板里取消不提示。 */
    fun share(basis: String) {
        val text = controller.fullText(basis)
        if (gone || runner.busy || text == null) return
        notifyCopied(config.copy(text), ShareKeys.SHARE_COPIED)
        sharing =
            viewModelScope.launch {
                val outcome = runner.run(basis)
                // 准备途中已经离开的记过 share_cancel，不再记交接结果
                if (!gone) ShareEvents.handedOff(outcome)?.let(config.track)
                when (outcome) {
                    ShareHandoffOutcome.IMAGES_NOT_READY -> notify(ShareKeys.IMAGES_NOT_READY)
                    ShareHandoffOutcome.UNAVAILABLE -> notify(ShareKeys.SHARE_UNAVAILABLE)
                    else -> Unit
                }
            }
    }

    fun consumeNotice(id: Long) {
        if (mutableNotice.value?.id == id) mutableNotice.value = null
    }

    private fun notify(
        key: String,
        vars: Map<String, String> = emptyMap(),
    ) {
        noticeSeq += 1
        mutableNotice.value = ShareNotice(key, noticeSeq, vars)
    }

    /** 这个平台的返利停用：正在存的图、正在准备的系统分享都停下，页面换成停用的说明。 */
    private fun stop() {
        saves.cancel()
        sharing?.cancel()
        controller.stop()
    }

    private fun leave() {
        if (!gone) trackCancelled()
        gone = true
        saves.cancel()
        sharing?.cancel()
        controller.leave()
        images.close()
    }

    /** 离开时还在进行的那一步记为中途取消。 */
    private fun trackCancelled() {
        if (controller.state.value.phase == SharePhase.GENERATING) config.track(ShareEvents.cancelled(ShareEvents.STAGE_GENERATE))
        if (saving.value) config.track(ShareEvents.cancelled(ShareEvents.STAGE_SAVE))
        if (runner.busy) config.track(ShareEvents.cancelled(ShareEvents.STAGE_HANDOFF))
    }

    override fun onCleared() {
        leave()
        super.onCleared()
    }

    private companion object {
        const val K_CREATED = "share_vm_created"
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
    const val FAILED = "share_failed"
    const val RETRY = "share_retry"
    const val AUTHORIZE = "share_authorize"
    const val CONTACT = "share_contact"
    const val LEAVE = "share_leave"
    const val DISMISS = "share_dismiss"
    const val CONTENT = "share_content"
    const val EST_PROMO = "share_est_promo"
    const val SELECT_ALL = "share_select_all"
    const val SELECTED_COUNT = "share_selected_count"
    const val COPY_BOX = "share_copy_box"
    const val EDIT = "share_edit"
    const val EDIT_CONTINUE = "share_edit_continue"
    const val EDIT_DONE = "share_edit_done"
    const val EDIT_CANCEL = "share_edit_cancel"
    const val EDIT_FIELD = "share_edit_field"
    const val RULES = "share_rules"
    const val RULE_MORE = "share_rule_more"
    const val ORDERS = "share_orders"
    const val COPY_ONLY = "share_copy_only"
    const val COPY_TEXT = "share_copy_text"
    const val SAVE_IMAGES = "share_save_images"
    const val SHARE = "share_system_share"
    const val NOTICE = "share_notice"

    fun part(part: SharePart): String = "share_part_${part.wire}"
}

/**
 * 分享商品页（设计稿 ProductShare-v2、ProductShareEdited / EditOverwriteConfirm-v2、ProductShareNoImage-v2；APP-13s）。生成中是本页的骨架，
 * 返回即放弃；失败写在页面里，按原因给出路（[ShareFailed]）。本切片不显示微信直达（未接入，不放空按钮）；
 * 【保存图片】只在本机不用申请权限就能写相册时出现（Android 10 起）。
 */
@Composable
fun ProductShareScreen(config: ProductShareConfig) {
    val model: ProductShareViewModel = viewModel { ProductShareViewModel(config, createSavedStateHandle()) }
    model.update(config)
    val state by model.controller.state.collectAsStateWithLifecycle()
    val texts = config.texts
    val skeleton = rememberSkeletonVisible(state.phase == SharePhase.GENERATING)
    val bottomBar = remember { SnackbarAnchor() }
    LaunchedEffect(state.failure) {
        state.failure?.let { config.actions.onFailure(it.code) }
    }
    // 系统返回 / 预测性返回交给导航（出栈即离开本页，与【返回】同一结果），本页不常开 BackHandler（android.md §1「返回」）；
    // 编辑窗口、规则半屏、改勾选确认、大图预览是系统窗口，返回先关它们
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
        val failure = state.failure
        when {
            skeleton || state.phase == SharePhase.GENERATING -> ShareGenerating(skeleton, texts)
            failure != null -> ShareFailed(failure, model, texts)
            else -> ReadyContent(state, model, texts, bottomBar)
        }
    }
    // 大图是另一个窗口，它开着时提示画在大图里
    if (state.preview == null) CouliSnackbarHost(anchor = bottomBar) { ShareNoticeToast(model, texts) }
}

@Composable
private fun ColumnScope.ReadyContent(
    state: ShareSnapshot,
    model: ProductShareViewModel,
    texts: ProductTexts,
    bottomBar: SnackbarAnchor,
) {
    val materials = state.materials ?: return
    val copy = state.copyState ?: return
    val basis = texts.text(if (materials.hasCoupon) ShareKeys.PRICE_BASIS else ShareKeys.PRICE_BASIS_GENERAL)
    val entries by model.images.entries.collectAsStateWithLifecycle()
    val saving by model.saving.collectAsStateWithLifecycle()
    val tiles = shareTiles(materials, entries, texts)
    val canSave = model.config.saver != null
    val actions = model.config.actions
    var rulesShown by remember { mutableStateOf(false) }
    val rulesFocus = remember { FocusRequester() }
    val editFocus = remember { FocusRequester() }
    val tileFocus = remember(tiles.size) { List(tiles.size) { FocusRequester() } }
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
                EstPromoBanner(materials.estPromo, texts, Modifier.couliFocusTarget(rulesFocus)) { rulesShown = true }
            }
            ShareCopyCard(materials, copy, model.controller, texts, basis, Modifier.couliFocusTarget(editFocus))
            ShareImagesCard(tiles, state.selection, model.controller, texts, canSave, model::retryImage) { index ->
                Modifier.couliFocusTarget(tileFocus[index])
            }
            model.controller.fullText(basis)?.let { body ->
                RecipientPreview(tiles, state.selection, body, texts, model.controller::moveImage)
            }
            actions.onOrders?.let { open ->
                CouliButton(
                    text = texts.text(ShareKeys.ORDERS),
                    onClick = open,
                    variant = CouliButtonVariant.TEXT,
                    size = CouliButtonSize.COMPACT,
                    modifier = Modifier.align(Alignment.CenterHorizontally).testTag(ShareTags.ORDERS),
                )
            }
        }
    }
    Box(Modifier.snackbarAnchor(bottomBar)) {
        ShareBottomBar(
            materials = materials,
            copy = copy,
            texts = texts,
            save = ShareSaveAction(saving, enabled = state.selection.isNotEmpty(), onClick = model::saveImages).takeIf { canSave },
            onCopyOnly = { model.copyToken(materials) },
            onCopyText = { model.copy(model.controller.fullText(basis), ShareCopyKind.FULL_TEXT) },
            onShare = { model.share(basis) },
            onContinueEdit = model.controller::startEdit,
        )
    }
    if (copy.editorShown) ShareCopyEditor(materials, copy, model.controller, texts, basis, editFocus)
    if (rulesShown) ShareRulesSheet(texts, actions.onRules, { rulesShown = false }, rulesFocus)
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
            onRetry = model::retryImage,
            onClose = model.controller::closePreview,
            texts = viewerTexts(texts),
            save = ShareViewerSave(saving, model::saveImage).takeIf { canSave },
            restoreFocusTo = tileFocus.getOrNull(index),
            notice = { ShareNoticeToast(model, texts) },
        )
    }
}

/** 轻提示（已复制、复制失败、已保存几张、图片没取到、拉不起系统分享、授权没完成）：约 2 秒后收起。只有办成了的才打勾。 */
@Composable
private fun ShareNoticeToast(
    model: ProductShareViewModel,
    texts: ProductTexts,
) {
    val notice by model.notice.collectAsStateWithLifecycle()
    val current = notice ?: return
    LaunchedEffect(current.id) {
        delay(NOTICE_MILLIS)
        model.consumeNotice(current.id)
    }
    val done = current.key in ShareKeys.DONE
    CouliToast(
        message = texts.format(current.key, current.vars),
        icon = if (done) CouliIcons.check else CouliIcons.alert,
        iconTint = if (done) CouliColors.statusSuccessText else CouliColors.statusWarningText,
        announcementId = current.id,
        modifier = Modifier.testTag(ShareTags.NOTICE),
    )
}

private const val NOTICE_MILLIS = 2_000L
