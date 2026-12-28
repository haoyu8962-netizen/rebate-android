package com.couli.app.discovery

import com.couli.app.routing.AppRouting
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorActionMapper
import com.couli.core.network.PageApi
import com.couli.core.network.ResultSignals
import com.couli.core.router.PrivacyState
import com.couli.core.router.RouteCatalog
import com.couli.core.router.RouteParams
import com.couli.core.router.SessionState
import com.couli.core.router.UpdateCheck
import com.couli.core.router.UpdateState
import com.couli.feature.product.FavoriteNotice as DetailNotice
import com.couli.generated.DefaultTexts
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

internal const val ADD_FAVORITE_ACTION = "add_favorite"
internal const val FAVORITE_ERROR = "error.50001"

internal fun FavoriteKey.params(): JsonObject =
    JsonObject(mapOf("platform" to JsonPrimitive(platform), "product_key" to JsonPrimitive(productKey)))

internal fun JsonObject.detailFavoriteKey(): FavoriteKey? {
    val platform = stringField("platform")
    val key = stringField("product_key")
    return if (platform.isNullOrBlank() || key.isNullOrBlank()) null else FavoriteKey(platform, key)
}

/** 路由校验平台、长度等约束。待办只接受两个业务字段，不能携带详情、口令、item_ref 等附加内容。 */
internal fun JsonObject.pendingFavoriteKey(): FavoriteKey? {
    val spec = RouteCatalog.spec("ProductDetail", includeDebugRoutes = false) ?: return null
    return detailFavoriteKey()?.takeIf { this == it.params() && RouteParams.isValid(spec, this) }
}

private fun JsonObject.stringField(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.savedStatus(): Boolean? = (get("favorited") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

internal fun detailFavoriteError(result: ApiResult): DetailNotice =
    when (result) {
        is ApiResult.Failure -> {
            val key =
                ErrorActionMapper
                    .resolveTextKey(result.code, result.data.stringField("reason")) { DefaultTexts.text(it) != null }
                    ?.takeUnless { ResultSignals.nonForcedUpdate(result) } ?: FAVORITE_ERROR
            DetailNotice(key, traceId = result.traceId.takeIf { key == FAVORITE_ERROR })
        }

        is ApiResult.TransportFailure -> {
            DetailNotice("state.timeout")
        }

        else -> {
            DetailNotice(FAVORITE_ERROR)
        }
    }

internal data class FavoriteOwner(
    val account: String,
    val login: Long,
    val generation: Long,
    val epochs: CallEpochs,
)

/** 主线程核对当前账号、环境和写权限。发包前的同步回调不再读凭据，ApiClient 另按 expectedAccount 把关。 */
internal class DetailFavoriteAccess(
    private val client: ApiClient,
    private val routing: AppRouting,
    private val loginEpoch: () -> Long,
    val api: PageApi,
) {
    val router = routing.router
    val savedMessage: String get() = if (FAVORITES in routing.availableRoutes()) "favorite.added.hint" else "favorite.added"
    val member: Boolean get() = routing.session.value in FULL_SESSIONS
    val basic: Boolean get() = routing.privacy.value == PrivacyState.BASIC_MODE

    /** 03 §4.1：原生手动操作只拦已确定的强更，自动恢复另由 Router 按 §4.4 收紧。 */
    val canLogin: Boolean
        get() {
            val state = routing.guardState()
            val guest = state.sessionState == SessionState.GUEST && routing.session.value == SessionState.GUEST
            return state.environmentSettled && (basic || guest) && state.updateState != UpdateState.BELOW_MIN
        }

    fun login(key: FavoriteKey): Boolean {
        val params = key.params()
        return canLogin && params.pendingFavoriteKey() != null && router.loginForAction(ADD_FAVORITE_ACTION, params)
    }

    fun owner(): FavoriteOwner? {
        val state = routing.guardState()
        val full = state.sessionState in FULL_SESSIONS && state.privacyState == PrivacyState.CONSENTED
        if (!full || !state.environmentSettled || state.updateState == UpdateState.BELOW_MIN) return null
        val id = client.sessionIdentity()
        val account = id.account?.takeIf { it.isNotBlank() && id.known }
        val valid = account != null && client.activeSessionScope() == "full" && id.loginEpoch == loginEpoch()
        return if (valid) FavoriteOwner(requireNotNull(account), id.loginEpoch, router.generation, api.epochs()) else null
    }

    fun owns(who: FavoriteOwner): Boolean {
        val consent = routing.privacy.value == PrivacyState.CONSENTED && member
        val allowed = consent && routing.update.value != UpdateCheck.BELOW_MIN
        return allowed && router.generation == who.generation && loginEpoch() == who.login
    }

    fun ticket(who: FavoriteOwner): CallOwnership = CallOwnership(who.epochs) { owns(who) && !router.pendingHeld }

    private companion object {
        val FULL_SESSIONS = setOf(SessionState.PHONE_BOUND, SessionState.LOGGED_IN)
    }
}
