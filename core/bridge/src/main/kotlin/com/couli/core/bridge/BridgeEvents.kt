package com.couli.core.bridge

import com.couli.core.clientcore.AgentStreamLimitKind
import com.couli.core.clientcore.ClientEvent
import com.couli.core.clientcore.ClientEvents
import com.couli.core.clientcore.ExternalPageBlockedNavFrame
import com.couli.core.clientcore.ExternalPageBlockedNavKind
import com.couli.core.clientcore.ExternalPageNavHostFrame
import com.couli.core.clientcore.ExternalPageUnionHostCategory
import com.couli.core.clientcore.ExternalPageUnionHostFrame
import com.couli.core.clientcore.ExternalPageUnionHostOutcome
import com.couli.core.clientcore.ExternalPageUnionHostUnionPlatform
import com.couli.core.clientcore.LinkJumpFailureReason
import com.couli.core.clientcore.LinkJumpInstalled
import com.couli.core.clientcore.LinkJumpPhase
import com.couli.core.clientcore.LinkJumpResult
import com.couli.core.clientcore.LinkJumpSdkOpenBy
import com.couli.core.clientcore.LinkJumpStep
import com.couli.core.clientcore.LinkJumpUnionPlatform
import com.couli.core.clientcore.RouteEntryBlockedEntry
import com.couli.core.clientcore.RouteParamsDroppedRoute
import com.couli.core.clientcore.ShareCopyKind
import com.couli.core.clientcore.ShareHandoffHandoffChannel
import com.couli.core.clientcore.ShareHandoffResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 桥 track.event 的参数约束（04 §9）：名字在事件表里，属性只收该事件声明过的标量字段，整条不超过 4 KiB。事件只经生成的 [ClientEvents] 构造，
 * 必填、枚举与条件必填都由它和字段类型把关；自由字符串只收短标识或注册域；事件表加了事件或字段而这里没跟上时，BridgeEventsTest 报红。
 */
object BridgeEvents {
    private const val MAX_BYTES = 4 * 1024
    private const val BRIDGE_VERSION = "bridge_version"
    private const val CONFIG_VERSION = "config_version"

    /** 契约里的编号最长 64（Id），帧类型名也只取前 64；错误码可以是负数，所以允许以 - 开头。 */
    private val ID = Regex("[A-Za-z0-9._-]{1,64}")

    /** H5 版本号：取值由发布方定，契约只要求非空，所以比编号多收构建号用的 +，也更长；链接、空格、文案仍不收。 */
    private val RELEASE = Regex("[A-Za-z0-9._+-]{1,128}")

    /** 小写主机名，至少两段；最后一段以字母开头，排除 IP。 */
    private val HOST = Regex("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?")

    /**
     * 网页报的一条事件；不合规为 null。[page] 是容器打开的路由名。诊断字段里的 bridge_version、config_version 一律用原生给的
     * [bridgeVersion]、[configVersion]（03 §4.7），网页带了也不采用；schema_version、h5_release 由网页自己填。
     */
    fun of(
        name: String,
        props: JsonObject,
        page: String,
        bridgeVersion: String,
        configVersion: String,
    ): ClientEvent? {
        val reported = JsonObject(mapOf("name" to JsonPrimitive(name), "props" to props))
        if (reported.toString().encodeToByteArray().size > MAX_BYTES) return null
        return try {
            val fields = Fields(props, page, bridgeVersion, configVersion)
            fields.event(name)?.also { require(fields.allDeclared) }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun Fields.event(name: String): ClientEvent? = pageEvent(name) ?: shareEvent(name) ?: agentEvent(name) ?: containerEvent(name)

    private fun Fields.pageEvent(name: String): ClientEvent? =
        when (name) {
            "app_launch" -> ClientEvents.appLaunch(page)
            "page_view" -> ClientEvents.pageView(page)
            "exposure" -> ClientEvents.exposure(page)
            "click" -> ClientEvents.click(page)
            "search" -> ClientEvents.search(page)
            "convert" -> ClientEvents.convert(page)
            "h5_white_screen" -> ClientEvents.h5WhiteScreen(page)
            "sdui_card_error" -> sduiCardError()
            else -> null
        }

    private fun Fields.sduiCardError() =
        ClientEvents.sduiCardError(
            page = page,
            type = id("type"),
            reason = id("reason"),
            schemaVersion = id("schema_version"),
            bridgeVersion = native(BRIDGE_VERSION, bridgeVersion),
            configVersion = native(CONFIG_VERSION, configVersion),
            h5Release = id("h5_release", RELEASE),
            version = integerOrNull("version"),
            pageVersion = integerOrNull("page_version"),
        )

    private fun Fields.shareEvent(name: String): ClientEvent? =
        when (name) {
            "share_generate" -> {
                ClientEvents.shareGenerate(page, result = id("result"))
            }

            "share_copy" -> {
                ClientEvents.shareCopy(page, kind = choice("kind", ShareCopyKind::raw))
            }

            "share_save_images" -> {
                ClientEvents.shareSaveImages(
                    page = page,
                    total = integer("total"),
                    succeeded = integer("succeeded"),
                    failed = integer("failed"),
                    cancelled = integer("cancelled"),
                )
            }

            "share_handoff" -> {
                ClientEvents.shareHandoff(
                    page = page,
                    handoffChannel = choice("handoff_channel", ShareHandoffHandoffChannel::raw),
                    result = choice("result", ShareHandoffResult::raw),
                )
            }

            "share_cancel" -> {
                ClientEvents.shareCancel(page, stage = id("stage"))
            }

            else -> {
                null
            }
        }

    @Suppress("LongMethod") // 四个事件各自的字段逐项列出
    private fun Fields.agentEvent(name: String): ClientEvent? =
        when (name) {
            "agent_stream_seq_gap" -> {
                ClientEvents.agentStreamSeqGap(
                    page = page,
                    schemaVersion = id("schema_version"),
                    bridgeVersion = native(BRIDGE_VERSION, bridgeVersion),
                    configVersion = native(CONFIG_VERSION, configVersion),
                    h5Release = id("h5_release", RELEASE),
                    expected = integer("expected"),
                    received = integer("received"),
                    runId = idOrNull("run_id"),
                    messageId = idOrNull("message_id"),
                )
            }

            "agent_stream_frame_too_large" -> {
                ClientEvents.agentStreamFrameTooLarge(
                    page = page,
                    schemaVersion = id("schema_version"),
                    bridgeVersion = native(BRIDGE_VERSION, bridgeVersion),
                    configVersion = native(CONFIG_VERSION, configVersion),
                    h5Release = id("h5_release", RELEASE),
                    runId = idOrNull("run_id"),
                    messageId = idOrNull("message_id"),
                )
            }

            "agent_stream_limit" -> {
                ClientEvents.agentStreamLimit(
                    page = page,
                    schemaVersion = id("schema_version"),
                    bridgeVersion = native(BRIDGE_VERSION, bridgeVersion),
                    configVersion = native(CONFIG_VERSION, configVersion),
                    h5Release = id("h5_release", RELEASE),
                    kind = choice("kind", AgentStreamLimitKind::raw),
                    runId = idOrNull("run_id"),
                    messageId = idOrNull("message_id"),
                )
            }

            "agent_stream_unknown_event" -> {
                ClientEvents.agentStreamUnknownEvent(
                    page = page,
                    schemaVersion = id("schema_version"),
                    bridgeVersion = native(BRIDGE_VERSION, bridgeVersion),
                    configVersion = native(CONFIG_VERSION, configVersion),
                    h5Release = id("h5_release", RELEASE),
                    type = id("type"),
                    runId = idOrNull("run_id"),
                    messageId = idOrNull("message_id"),
                )
            }

            else -> {
                null
            }
        }

    @Suppress("LongMethod") // 七个事件各自的字段逐项列出
    private fun Fields.containerEvent(name: String): ClientEvent? =
        when (name) {
            "link_jump" -> {
                linkJump()
            }

            "external_page_union_host" -> {
                ClientEvents.externalPageUnionHost(
                    page = page,
                    unionPlatform = choice("union_platform", ExternalPageUnionHostUnionPlatform::raw),
                    category = choice("category", ExternalPageUnionHostCategory::raw),
                    frame = choice("frame", ExternalPageUnionHostFrame::raw),
                    outcome = choice("outcome", ExternalPageUnionHostOutcome::raw),
                )
            }

            "external_page_nav_host" -> {
                ClientEvents.externalPageNavHost(
                    page = page,
                    registeredDomain = domain("registered_domain"),
                    frame = choice("frame", ExternalPageNavHostFrame::raw),
                    hit = flag("hit"),
                )
            }

            "external_page_blocked_nav" -> {
                ClientEvents.externalPageBlockedNav(
                    page = page,
                    kind = choice("kind", ExternalPageBlockedNavKind::raw),
                    frame = choice("frame", ExternalPageBlockedNavFrame::raw),
                )
            }

            "route_entry_blocked" -> {
                ClientEvents.routeEntryBlocked(page, route = id("route"), entry = choice("entry", RouteEntryBlockedEntry::raw))
            }

            "route_params_dropped" -> {
                ClientEvents.routeParamsDropped(
                    page = page,
                    route = choice("route", RouteParamsDroppedRoute::raw),
                    droppedCount = integer("dropped_count"),
                )
            }

            "bridge_call" -> {
                ClientEvents.bridgeCall(
                    page = page,
                    method = id("method"),
                    code = integer("code"),
                    schemaVersion = id("schema_version"),
                    bridgeVersion = native(BRIDGE_VERSION, bridgeVersion),
                    configVersion = native(CONFIG_VERSION, configVersion),
                    h5Release = id("h5_release", RELEASE),
                )
            }

            else -> {
                null
            }
        }

    private fun Fields.linkJump() =
        ClientEvents.linkJump(
            page = page,
            phase = choice("phase", LinkJumpPhase::raw),
            unionPlatform = choice("union_platform", LinkJumpUnionPlatform::raw),
            step = choice("step", LinkJumpStep::raw),
            result = choice("result", LinkJumpResult::raw),
            attemptId = idOrNull("attempt_id"),
            linkId = idOrNull("link_id"),
            failureReason = choiceOrNull("failure_reason", LinkJumpFailureReason::raw),
            sdkOpenBy = choiceOrNull("sdk_open_by", LinkJumpSdkOpenBy::raw),
            sdkErrorCode = idOrNull("sdk_error_code"),
            durationMs = integerOrNull("duration_ms"),
            installed = choiceOrNull("installed", LinkJumpInstalled::raw),
        )

    /** 按声明的类型读网页给的属性：缺必填、类型不对、不在取值里都抛 [IllegalArgumentException]；读过哪些键记下来，剩下的就是没声明的。 */
    private class Fields(
        private val props: JsonObject,
        val page: String,
        val bridgeVersion: String,
        val configVersion: String,
    ) {
        private val declared = mutableSetOf<String>()

        /** 网页给的键都读过了，没有剩下没声明的。 */
        val allDeclared: Boolean get() = declared.containsAll(props.keys)

        /** 短标识：编号、结果名、步骤名、类型名、路由名、方法名、版本、错误码。链接、带符号的口令、文案都不符合。 */
        fun id(
            key: String,
            shape: Regex = ID,
        ): String = requireNotNull(scalar(key, quoted = true)).also { require(shape.matches(it)) }

        fun idOrNull(key: String): String? = scalar(key, quoted = true)?.also { require(ID.matches(it)) }

        /** 注册域本身：小写主机名，不带协议、端口、路径，不是 IP，也不是更深的子域。 */
        fun domain(key: String): String =
            requireNotNull(scalar(key, quoted = true)).also {
                require(HOST.matches(it) && NavHostSample.registeredDomain(it) == it)
            }

        fun integer(key: String): Long = requireNotNull(integerOrNull(key))

        fun integerOrNull(key: String): Long? = scalar(key, quoted = false)?.let { requireNotNull(it.toLongOrNull()) }

        fun flag(key: String): Boolean = requireNotNull(scalar(key, quoted = false)?.toBooleanStrictOrNull())

        inline fun <reified T : Enum<T>> choice(
            key: String,
            raw: (T) -> String,
        ): T = requireNotNull(choiceOrNull(key, raw))

        inline fun <reified T : Enum<T>> choiceOrNull(
            key: String,
            raw: (T) -> String,
        ): T? = scalar(key, quoted = true)?.let { given -> requireNotNull(enumValues<T>().firstOrNull { raw(it) == given }) }

        /** 原生补的字段：是声明过的，但值只用 [value]。 */
        fun native(
            key: String,
            value: String,
        ): String {
            scalar(key, quoted = true)
            return value
        }

        /**
         * 网页给的原文，没校验内容：自由字符串字段一律经 [id] 或 [domain]。[quoted]：要字符串还是数字、布尔；null 算后一种，由调用方按类型拒绝。
         */
        private fun scalar(
            key: String,
            quoted: Boolean,
        ): String? {
            declared += key
            return props[key]?.let { requireNotNull(it as? JsonPrimitive) }?.also { require(it.isString == quoted) }?.content
        }
    }
}
