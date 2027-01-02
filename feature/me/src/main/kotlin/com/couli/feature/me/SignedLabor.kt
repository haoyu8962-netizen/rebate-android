package com.couli.feature.me

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.Skeleton
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.rememberSkeletonVisible
import com.couli.core.me.MeJson
import com.couli.core.me.MeTexts
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * 本人签过的劳务协议（getLaborAgreement；BR-WDR-31：签过的版本可在设置的协议里查看）。接口只给现行版本的全文地址：签的就是现行版本（[current]）
 * 才有全文可看，更早的版本只知道版本号和签署时间。
 */
data class SignedLabor(
    val signedVersion: Int,
    val signedAt: Long,
    val version: Int,
    val textUrl: String,
    val textSha256: String,
) {
    val current: Boolean get() = signedVersion == version

    companion object {
        /** 没签过、缺字段或类型不对都为 null（不显示入口）。 */
        @Suppress("ReturnCount") // 逐字段校验
        fun parse(value: JsonElement?): SignedLabor? {
            val data = value as? JsonObject ?: return null
            val signed = data.integer("signed_version") ?: return null
            val at = data.string("signed_at")?.let(MeJson::instant) ?: return null
            val version = data.integer("version") ?: return null
            val url = data.string("text_url") ?: return null
            val sha = data.string("text_sha256") ?: return null
            return SignedLabor(signed, at, version, url, sha)
        }

        private fun JsonObject.string(key: String): String? =
            (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

        private fun JsonObject.integer(key: String): Int? =
            (get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf {
                it >
                    0
            }
    }
}

/**
 * 设置页查一次本人签过的劳务协议：只在已实名时查（[verified]，没实名接口不给），查不到、没签过、出错都不显示入口也不提示；限流与强更照常按共用的
 * 读取处理。一次进入查到结果后不再查，没查到的回到本页时再查。
 */
internal class SignedLaborLookup(
    private val deps: MeDeps,
    private val identity: MeIdentity,
    private val alive: () -> Boolean,
    private val onFound: (SignedLabor) -> Unit,
) {
    private var wanted = false
    private var found = false
    private var owner: CallOwnership? = null

    /** 进入、回到设置页。 */
    fun want() {
        wanted = !found
        check()
    }

    /** 资料到了也调一次：还没确认实名时先等资料。 */
    @Suppress("ReturnCount") // 没接、不用查、没实名、限流逐项拦截
    fun check() {
        if (!wanted || owner != null || !alive()) return
        if (deps.laborText == null || !verified()) return
        val gate = deps.gates.read
        if (gate.active) return
        wanted = false
        val probe = gate.probe()
        val mine = CallOwnership(deps.api.epochs(), sendAllowed = probe::allowed) { alive() }
        owner = mine
        deps.service.launch {
            val result = deps.api.send(ApiCall(OPERATION, ownership = mine, expectedAccount = identity.account))
            if (owner === mine) owner = null
            if (!alive()) return@launch
            val data = (result as? ApiResult.Success)?.data
            if (result !is ApiResult.Success) {
                MeReadFailure.load(result, probe, gate, deps.env) { 0 }
                return@launch
            }
            SignedLabor.parse(data)?.let {
                found = true
                onFound(it)
            }
        }
    }

    fun leave() {
        owner?.let(deps.api::cancelOwned)
        owner = null
    }

    private fun verified(): Boolean =
        (
            deps.repo
                .meOf(identity)
                ?.raw
                ?.get("realname_status") as? JsonPrimitive
        )?.content == VERIFIED

    private companion object {
        const val OPERATION = "getLaborAgreement"
        const val VERIFIED = "verified"
    }
}

/** 已签劳务协议的全文：[text] 为 null 且 [failed] 为假是还在取。 */
data class SignedLaborState(
    val text: String? = null,
    val failed: Boolean = false,
)

/** 设置的页内子页「劳务协议」：只读，不签署、不改提现流程的任何状态。 */
class SignedLaborController(
    private val deps: MeDeps,
    private val identity: MeIdentity,
    val labor: SignedLabor,
) {
    private var left = false
    private var download: Job? = null
    private val mutable = MutableStateFlow(SignedLaborState())
    val state: StateFlow<SignedLaborState> = mutable.asStateFlow()

    /** 取全文（也是失败后的【重试】）；签的不是现行版本时不取，现行正文不是他签的那一份。 */
    @Suppress("TooGenericExceptionCaught", "SwallowedException") // 取文失败一律按没有加载出来
    fun load() {
        val fetch = deps.laborText ?: return
        if (left || !labor.current) return
        download?.cancel()
        mutable.value = SignedLaborState()
        download =
            deps.service.launch {
                val text =
                    try {
                        fetch(labor.textUrl, labor.textSha256)?.takeIf { it.isNotBlank() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                if (isActive && identity.current(deps.env)) mutable.value = SignedLaborState(text, failed = text == null)
            }
    }

    /** 离开、换账号、退出：没下完的不再下载。 */
    fun leave() {
        left = true
        download?.cancel()
    }
}

@Composable
internal fun SignedLaborPage(
    texts: MeTexts,
    controller: SignedLaborController,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val state by controller.state.collectAsStateWithLifecycle()
    val labor = controller.labor
    val loading = rememberSkeletonVisible(labor.current && state.text == null && !state.failed)
    MeSubPage(tag = MeTags.LABOR_PAGE, title = texts.text("labor.name"), texts = texts, onBack = onBack) {
        Column(
            modifier = Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space4),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3), verticalAlignment = Alignment.CenterVertically) {
                Icon(CouliIcons.document, null, Modifier.size(CouliSizes.iconLarge), tint = CouliColors.textSecondary)
                Column {
                    Text(
                        text = texts.format("labor.version", mapOf("version" to labor.signedVersion.toString())),
                        style = CouliTextStyles.bodySemibold,
                        color = CouliColors.textPrimary,
                    )
                    Text(
                        text = texts.format("settings.agreement.labor_signed_at", mapOf("time" to CouliFormat.timeMinute(labor.signedAt))),
                        style = CouliTypography.footnote,
                        color = CouliColors.textSecondary,
                    )
                }
            }
            val text = state.text
            when {
                !labor.current -> {
                    Text(
                        text = texts.text("settings.agreement.labor_replaced"),
                        style = CouliTypography.body,
                        color = CouliColors.textPrimary,
                    )
                }

                text != null -> {
                    Text(
                        text = text,
                        style = CouliTypography.footnote,
                        color = CouliColors.textPrimary,
                        modifier = Modifier.testTag(MeTags.LABOR_TEXT),
                    )
                }

                state.failed -> {
                    MeLoadError(null, texts, MeTags.LABOR_ERROR, enabled = true, onRetry = controller::load)
                }

                loading -> {
                    val label = texts.text(LOADING_KEY)
                    Column(
                        modifier = Modifier.semantics { contentDescription = label },
                        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
                    ) {
                        repeat(SKELETON_LINES) { Skeleton(Modifier.fillMaxWidth().height(CouliSpacing.space4)) }
                    }
                }
            }
        }
    }
}

private const val SKELETON_LINES = 6
