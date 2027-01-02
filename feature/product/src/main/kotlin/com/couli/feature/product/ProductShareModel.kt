package com.couli.feature.product

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 分享文案的可勾选段（契约 ShareCopyPart；BR-TEXT-20 细则「分享页文案」）。声明顺序就是拼接顺序（契约 ShareCopyParts：客户端按这个顺序逐行拼）。
 * [lock] 为口令 / 链接行：固定接在可编辑正文之后，与价格口径句一起不能编辑（编辑态锁定）；哪一项必选见 [ShareCopy.required]。
 */
enum class SharePart(
    val wire: String,
    val lock: Boolean = false,
) {
    TITLE("title"),
    PRICE_LINE("price_line"),
    PRE_COUPON_LINE("pre_coupon_line"),
    COUPON_LINE("coupon_line"),
    TPWD_LINE("tpwd_line", lock = true),
    LINK_LINE("link_line", lock = true),
    ;

    companion object {
        fun ofWire(wire: String): SharePart? = entries.firstOrNull { it.wire == wire }
    }
}

/** 本人分享的预估推广收益（契约 ShareEstPromo；只在本页提示，不进文案，BR-PRICE-06）。 */
data class ShareEstPromo(
    val minFen: Long,
    val maxFen: Long,
    val basis: String,
)

/**
 * 一次 createShare 的物料（契约 ShareMaterials，手写解析，不是生成物）：本页复制、预览、系统分享都只用这一份（同一个 [linkId]）。
 * [parts] 只含接口实际返回、非空的段（缺省与 null 一样不出现，也没有勾选项）；[basisLine] 是 default_text 末尾的价格口径句（不设勾选、不能删改）。
 */
data class ShareMaterialsModel(
    val linkId: String,
    val shareUrl: String,
    val tpwd: String?,
    val posterUrl: String?,
    val images: List<String>,
    val parts: Map<SharePart, String>,
    val includeDefault: Set<SharePart>,
    val defaultText: String,
    val basisLine: String?,
    val estPromo: ShareEstPromo?,
    val quotedAt: String?,
    /** 分享的是哪个平台的商品；没给为空串。 */
    val platform: String = "",
) {
    /** 网格与预览的全部素材（同序）：海报在前（「含二维码」，有 poster_url 时），之后是商品图。 */
    val tiles: List<ShareTileSource>
        get() = listOfNotNull(posterUrl?.let { ShareTileSource(it, poster = true) }) + images.map { ShareTileSource(it, poster = false) }

    /** 有券（返回了券面额段）：勾选项「券后价」，否则「售价」（BR-TEXT-14 表 C share.include.*）。 */
    val hasCoupon: Boolean get() = SharePart.COUPON_LINE in parts

    companion object {
        /**
         * 解析 createShare 的 data；下面任何一样缺失、为空或只有空白，整份不收（null，按生成失败处理，BR-ATTR-10「不出半份结果」）：
         * - 契约必填的 link_id、share_url、copy.default_text；
         * - 这个平台下单靠的那一段文案（[orderPart]）：契约里各段都可以没有，按 BR-TEXT-20 细则「分享页文案」必选；
         * - 淘宝的 tpwd（契约：淘宝一定有；BR-ATTR-10 细则「淘宝分享实现」）。京东、拼多多没有口令，带了也不用。
         */
        @Suppress("ReturnCount") // 必填的几样逐个短路
        fun parse(
            data: JsonObject,
            platform: String = "",
        ): ShareMaterialsModel? {
            val linkId = data.filled("link_id") ?: return null
            val shareUrl = data.filled("share_url") ?: return null
            val tpwd = data.filled("tpwd").takeIf { ShareCopy.orderPart(platform) != SharePart.LINK_LINE }
            if (tpwd == null && ShareCopy.orderPart(platform) == SharePart.TPWD_LINE) return null
            val copy = data["copy"] as? JsonObject
            val defaultText = copy?.filled("default_text") ?: return null
            val partsJson = copy["parts"] as? JsonObject ?: JsonObject(emptyMap())
            val parts =
                SharePart.entries
                    .mapNotNull { part -> partsJson.filled(part.wire)?.let { part to it } }
                    .toMap()
            if (ShareCopy.orderPart(platform)?.let { it !in parts } == true) return null
            val include =
                (copy["include_default"] as? JsonArray)
                    ?.mapNotNull { element ->
                        (element as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content?.let { SharePart.ofWire(it) }
                    }?.filter { it in parts }
                    ?.toSet()
                    ?: parts.keys
            val images =
                (data["images"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonObject)?.text("url")?.takeIf(String::isNotEmpty) }
                    .orEmpty()
            return ShareMaterialsModel(
                linkId = linkId,
                shareUrl = shareUrl,
                tpwd = tpwd,
                posterUrl = data.text("poster_url")?.takeIf(String::isNotEmpty),
                images = images,
                parts = parts,
                includeDefault = include,
                defaultText = defaultText,
                basisLine = basisLine(defaultText, parts.values),
                estPromo = (data["est_promo"] as? JsonObject)?.let(::estPromo),
                quotedAt = data.text("quoted_at"),
                platform = platform,
            )
        }

        /**
         * 价格口径句：契约 default_text =「返回的各段按序 + 固定口径句」，取它的最后一行；最后一行恰是某一段（服务端没有附口径句）时为 null，
         * 由页面按有券 / 无券取 price_basis / price_basis.general（BR-PRICE-17）。
         */
        private fun basisLine(
            defaultText: String,
            parts: Collection<String>,
        ): String? = defaultText.lines().lastOrNull { it.isNotBlank() }?.takeIf { it !in parts }

        private fun estPromo(json: JsonObject): ShareEstPromo? {
            val min = json.fen("rebate_min_fen")
            val max = json.fen("rebate_max_fen")
            val basis = json.text("rebate_basis")
            return if (min != null && max != null && basis != null) ShareEstPromo(min, max, basis) else null
        }

        private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content

        /** 有内容的文字；缺失、为空、只有空白都是 null。 */
        private fun JsonObject.filled(key: String): String? = text(key)?.takeIf(String::isNotBlank)

        private fun JsonObject.fen(key: String): Long? = (get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
    }
}

/** 网格的一格来源：图片地址 + 是否海报（「含二维码」角标）。 */
data class ShareTileSource(
    val url: String,
    val poster: Boolean,
)

/**
 * 分享素材的选择与序号（APP-13s F5，未定稿的推荐默认，集中在这里便于改口）：交给系统的图片顺序 = 勾选先后；取消某张后，排在它后面的序号前移；
 * 【全选】按网格顺序把没选的补到后面。[order] 是被选格子在网格里的下标，按勾选先后排列。
 */
object ShareSelection {
    /** 进页默认选中：第 1 格（有海报时是海报 + 第 1 张商品图，同画板 ProductShare-v2「已选 2 / N」）；一张素材都没有为空。 */
    fun initial(
        count: Int,
        hasPoster: Boolean,
    ): List<Int> = (0 until minOf(count, if (hasPoster) 2 else 1)).toList()

    fun move(
        order: List<Int>,
        index: Int,
        direction: Int,
    ): List<Int> {
        val position = order.indexOf(index)
        val next = position + direction
        if (position < 0 || next !in order.indices || direction !in setOf(-1, 1)) return order
        return order.toMutableList().apply { add(next, removeAt(position)) }
    }

    /** 勾选 / 取消第 [index] 格。 */
    fun toggle(
        order: List<Int>,
        index: Int,
        count: Int,
    ): List<Int> =
        when {
            index !in 0 until count -> order
            index in order -> order - index
            else -> order + index
        }

    /** 【全选】：按网格顺序补上没选、又能选的（[selectable]：已经加载好的）；能选的都选上时清空（按钮变为「取消全选」）。 */
    fun selectAll(
        order: List<Int>,
        count: Int,
        selectable: (Int) -> Boolean = { true },
    ): List<Int> =
        if (allSelected(order, count, selectable)) {
            emptyList()
        } else {
            order + (0 until count).filter { it !in order && selectable(it) }
        }

    fun allSelected(
        order: List<Int>,
        count: Int,
        selectable: (Int) -> Boolean = { true },
    ): Boolean = (0 until count).filter(selectable).let { can -> can.isNotEmpty() && can.all { it in order } }

    /** 第 [index] 格的分享序号（从 1 起）；没选为 null。 */
    fun ordinal(
        order: List<Int>,
        index: Int,
    ): Int? = order.indexOf(index).takeIf { it >= 0 }?.plus(1)
}

/**
 * 分享文案的本机状态（BR-TEXT-20 细则「分享页文案」）：[ticked] 勾选的段；[edited] 已完成编辑的正文（null = 未编辑，正文按勾选生成）；
 * [draft] 编辑中的草稿（非 null = 编辑态，勾选与复制、分享都暂停）；[editorShown] 编辑窗口开着（收起时草稿还在）；[pendingToggle] 编辑过之后又点的勾选（等「会重新生成文案」确认）。
 * 只在本机，不上传；离开页面即丢弃。
 */
data class ShareCopyState(
    val ticked: Set<SharePart>,
    val edited: String? = null,
    val draft: String? = null,
    val pendingToggle: SharePart? = null,
    val editorShown: Boolean = false,
) {
    val editing: Boolean get() = draft != null
}

/** 分享文案的规则（纯函数）：勾选拼文案、口令 / 链接行固定在末尾、编辑与覆盖确认。 */
@Suppress("TooManyFunctions") // 拼接、勾选、编辑、确认各一个入口
object ShareCopy {
    /** 默认全部勾选（include_default，只含返回的段）；平台的必选项总是勾上，没有必选项时口令与链接里至少勾一项。 */
    fun initial(materials: ShareMaterialsModel): ShareCopyState {
        val ticked = materials.includeDefault.filter { it in materials.parts }.toMutableSet()
        val locks = lockParts(materials)
        orderPart(materials.platform)?.takeIf { it in materials.parts }?.let { ticked += it }
        if (locks.isNotEmpty() && locks.none { it in ticked }) ticked += locks.first()
        return ShareCopyState(ticked = ticked)
    }

    /** 页面显示的勾选项（只按返回的段，顺序同拼接顺序）。 */
    fun visibleParts(materials: ShareMaterialsModel): List<SharePart> = SharePart.entries.filter { it in materials.parts }

    /** 返回的口令 / 链接段。 */
    fun lockParts(materials: ShareMaterialsModel): List<SharePart> = visibleParts(materials).filter { it.lock }

    /**
     * 这一段是不是必选（显示为置灰勾选的「必选」，不能取消）：淘宝是口令，京东、拼多多是链接（BR-TEXT-20 细则「分享页文案」）。
     * 不认识的平台没有必选的一段，口令或链接里最后一个勾着的不能取消。
     */
    fun required(
        materials: ShareMaterialsModel,
        state: ShareCopyState,
        part: SharePart,
    ): Boolean =
        part == orderPart(materials.platform) ||
            (part.lock && part in state.ticked && lockParts(materials).count { it in state.ticked } <= 1)

    /** 这个平台下单靠哪一段（BR-TEXT-20 细则「分享页文案」）；不认识的平台为 null。 */
    fun orderPart(platform: String): SharePart? =
        when (platform) {
            "taobao" -> SharePart.TPWD_LINE
            "jd", "pdd" -> SharePart.LINK_LINE
            else -> null
        }

    /** 按勾选生成的可编辑正文（口令 / 链接以外的段）。 */
    fun generatedBody(
        materials: ShareMaterialsModel,
        ticked: Set<SharePart>,
    ): String =
        visibleParts(materials)
            .filter { !it.lock && it in ticked }
            .mapNotNull(materials.parts::get)
            .joinToString(LINE)

    /** 当前正文：编辑过用编辑结果，否则按勾选生成。 */
    fun body(
        materials: ShareMaterialsModel,
        state: ShareCopyState,
    ): String = state.edited ?: generatedBody(materials, state.ticked)

    /** 固定的末尾：勾选的口令 / 链接行 + 价格口径句（[basis] 为页面按有券 / 无券取的口径句，服务端给了以服务端为准）。 */
    fun tail(
        materials: ShareMaterialsModel,
        state: ShareCopyState,
        basis: String,
    ): List<String> =
        lockParts(materials).filter { it in state.ticked }.mapNotNull(materials.parts::get) +
            listOfNotNull((materials.basisLine ?: basis).takeIf(String::isNotEmpty))

    /** 完整文案（复制与系统分享用）：正文 + 固定末尾，逐行拼。 */
    fun fullText(
        materials: ShareMaterialsModel,
        state: ShareCopyState,
        basis: String,
    ): String = (listOf(body(materials, state)) + tail(materials, state, basis)).filter(String::isNotEmpty).joinToString(LINE)

    /** 能不能复制文案 / 分享：不在编辑中，且口令 / 链接至少勾了一项。 */
    fun canUse(
        materials: ShareMaterialsModel,
        state: ShareCopyState,
    ): Boolean = !state.editing && lockParts(materials).any { it in state.ticked }

    /**
     * 点勾选：编辑中不响应；必选项不响应；编辑过的先挂起等确认（[pendingToggle]，确认框「会重新生成文案，你的修改不保留」）；否则直接改。
     */
    fun toggle(
        materials: ShareMaterialsModel,
        state: ShareCopyState,
        part: SharePart,
    ): ShareCopyState =
        when {
            state.editing || part !in materials.parts || required(materials, state, part) -> state
            state.edited != null -> state.copy(pendingToggle = part)
            else -> state.copy(ticked = flip(state.ticked, part))
        }

    /** 确认覆盖：应用挂起的勾选，丢弃编辑结果（正文按新勾选重新生成）。 */
    fun confirmOverwrite(state: ShareCopyState): ShareCopyState {
        val part = state.pendingToggle ?: return state
        return state.copy(ticked = flip(state.ticked, part), edited = null, pendingToggle = null)
    }

    /** 取消覆盖：保留原编辑与原勾选。 */
    fun cancelOverwrite(state: ShareCopyState): ShareCopyState = state.copy(pendingToggle = null)

    /** 【编辑文案】【继续编辑文案】：打开编辑窗口；没有草稿时从当前正文开始。 */
    fun startEdit(
        materials: ShareMaterialsModel,
        state: ShareCopyState,
    ): ShareCopyState =
        if (state.editing) {
            state.copy(editorShown = true)
        } else {
            state.copy(draft = body(materials, state), pendingToggle = null, editorShown = true)
        }

    /** 收起编辑窗口：改过的草稿留着；一个字都没改就当没有编辑。 */
    fun collapseEditor(
        materials: ShareMaterialsModel,
        state: ShareCopyState,
    ): ShareCopyState = state.copy(draft = state.draft?.takeIf { it != body(materials, state) }, editorShown = false)

    fun updateDraft(
        state: ShareCopyState,
        text: String,
    ): ShareCopyState = if (state.editing) state.copy(draft = text) else state

    /** 【完成】：草稿与按勾选生成的正文相同时不算编辑过。 */
    fun commitEdit(
        materials: ShareMaterialsModel,
        state: ShareCopyState,
    ): ShareCopyState {
        val draft = state.draft ?: return state
        val edited = draft.takeIf { it != generatedBody(materials, state.ticked) }
        return state.copy(edited = edited, draft = null, editorShown = false)
    }

    /** 【放弃修改】：丢弃草稿，回到上一次完成的文案。 */
    fun cancelEdit(state: ShareCopyState): ShareCopyState = state.copy(draft = null, editorShown = false)

    private fun flip(
        ticked: Set<SharePart>,
        part: SharePart,
    ): Set<SharePart> = if (part in ticked) ticked - part else ticked + part

    private const val LINE = "\n"
}

/** createShare 的请求（路由参数 + 进程内种子里的 item_ref）。 */
data class ShareRequest(
    val platform: String,
    val productKey: String,
    val itemRef: String? = null,
    val sourceLinkId: String? = null,
) {
    /** 请求体（字段顺序固定：同一个幂等键每次发出同样的字节）。 */
    fun body(): String =
        JsonObject(
            linkedMapOf<String, JsonElement>(
                "platform" to JsonPrimitive(platform),
                "product_key" to JsonPrimitive(productKey),
            ).apply {
                itemRef?.let { put("item_ref", JsonPrimitive(it)) }
                sourceLinkId?.let { put("source_link_id", JsonPrimitive(it)) }
            },
        ).toString()
}
