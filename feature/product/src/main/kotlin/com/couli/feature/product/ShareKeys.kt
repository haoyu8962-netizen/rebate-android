package com.couli.feature.product

/**
 * 分享页的文案键。契约字典有的直接用（share.*、share_hub.rule_note、price_basis*、state.*、error.*）；没有的由 App 的草稿表给
 * （TODO(N-27) 待定稿：App 侧 ShareDraftTexts）。本模块不写中文（BR-TEXT-12）。
 */
object ShareKeys {
    const val TITLE = "share.page.title"
    const val BACK = "share.page.back"
    const val GENERATING = "share.generating"
    const val GENERATE_FAILED = ProductShareController.GENERATE_FAILED_KEY
    const val FAILED_DISMISS = "share.failed.dismiss"
    const val RETRY = "share.retry"
    const val AUTHORIZE = "share.authorize"
    const val CONTACT = "share.contact"
    const val BACK_TO_PRODUCT = "btn.back_to_product"
    const val GO_BACK = "web_page.back"

    /** 授权没有成功、查不到授权结果时的轻提示。 */
    const val AUTH_FAILED = "error.30104.credential_invalid"
    const val AUTH_UNKNOWN = "share.auth_unknown"
    const val RATE_LIMITED = "error.42901"
    const val EST_PROMO = "share.est_promo"
    const val EST_PROMO_NOTE = "share.est_promo.note"
    const val IMAGES_TITLE = "share.images.title"
    const val IMAGES_SELECTED = "share.images.selected"
    const val SELECT_ALL = "share.images.select_all"
    const val SELECT_NONE = "share.images.deselect_all"
    const val IMAGES_HINT = "share.images.hint"
    const val IMAGES_HINT_NOT_READY = "share.images.hint_not_ready"
    const val IMAGES_NONE_NOTE = "share.images.none_selected"

    /** 没有【保存图片】（Android 8、9）或没有素材时：不提保存。 */
    const val IMAGES_NONE_TEXT_ONLY = "share.images.none_selected.text_only"
    const val POSTER_LABEL = "share.images.poster_label"
    const val IMAGE_LABEL = "share.images.item"
    const val CHECK_SELECTED = "share.images.check.selected"
    const val CHECK_UNSELECTED = "share.images.check.unselected"
    const val CHECK_NOT_READY = "share.images.check.not_ready"
    const val NAME_POSTER = "image.name.poster"
    const val NAME_MAIN = "image.name.main"
    const val NAME_OTHER = "image.name.other"
    const val LOAD_FAILED = "state.load_failed.title"
    const val TAP_RETRY = "image.tap_retry"
    const val OPEN_IMAGE = "share.images.open"
    const val IMAGES_NOT_READY = "share.images.not_ready"
    const val COPY_TITLE = "share.copy.title"
    const val EDIT = "share.copy.edit"
    const val EDIT_DONE = "share.copy.edit_done"
    const val EDIT_DISCARD = "share.copy.edit_discard"
    const val EDIT_CONTINUE = "share.copy.edit_continue"
    const val EDIT_CLOSE = "share.copy.edit_close"
    const val EDITED = "share.copy_text.edited"
    const val EDITING = "share.copy.editing"
    const val INCLUDES = "share.copy.includes"
    const val REQUIRED_SUFFIX = "share.copy.required"
    const val FIXED_NOTE = "share.copy_text.fixed_note"
    const val LOCKED_NOTE = "share.copy.locked_note"
    const val COPY_DISCLAIMER = "share.copy.disclaimer"
    const val REGEN_CONFIRM = "share.copy_text.regen_confirm"
    const val CONFIRM_OK = "share.copy.confirm_ok"
    const val CONFIRM_CANCEL = "share.copy.confirm_cancel"
    const val COPY_TEXT = "share.copy_text"
    const val COPY_TPWD_ONLY = "share.copy_tpwd_only"
    const val COPY_LINK_ONLY = "share.copy_link_only"
    const val SYSTEM_SHARE = "share.system_share"
    const val SHARE_COPIED = "share.system_share.copied"
    const val SHARE_UNAVAILABLE = "share.system_share.unavailable"
    const val SAVE_IMAGES = "share.save_images"
    const val SAVING = "share.saving"
    const val SAVED = "share.saved"
    const val SAVE_PARTIAL = "share.save_images.partial"
    const val SAVE_FAILED = "share.save_images.failed"
    const val SAVE_DEDUP_ALL = "share.save_images.dedup_all"
    const val SAVE_DEDUP_ONE = "share.save_images.dedup_one"
    const val COPIED = "share.copied"
    const val COPY_FAILED = "share.copy_failed"
    const val EDITING_BLOCKED = "share.editing_blocked"
    const val RULES = "hub.rules"
    const val RULES_CLOSE = "share.rule.close"
    const val RULE_NOTE = "share_hub.rule_note"
    const val RULE_MORE = "share.rule.more"
    const val ORDERS = "share.orders"
    const val PREVIEW_CLOSE = "share.preview.close"
    const val PREVIEW_POSITION = "share.preview.position"
    const val PREVIEW_FAILED = "image.load_failed"
    const val PREVIEW_CAPTION = "image_viewer.caption"
    const val PREVIEW_ORDER = "image_viewer.order"
    const val PREVIEW_UNSELECTED = "image_viewer.unselected"
    const val PREVIEW_NOT_LOADED = "image_viewer.not_loaded"
    const val PREVIEW_SAVE = "image_viewer.save_one"
    const val PREVIEW_DONE = "image_viewer.done"
    const val PREVIEW_SELECTED = "image_viewer.selected"
    const val PREVIEW_SELECT = "image_viewer.select"
    const val STATE_RETRY = "state.retry"
    const val LOADING = "state.loading"
    const val PRICE_BASIS = "price_basis"
    const val PRICE_BASIS_GENERAL = "price_basis.general"
    const val SPEC_NOTE = "spec_min_price_note"
    const val IMAGE_PLACEHOLDER = "card.image_placeholder"

    /** 办成了的轻提示；其余的（没成功、只成了一部分、要等一会儿）用警示图标。 */
    val DONE = setOf(COPIED, SHARE_COPIED, SAVED, SAVE_DEDUP_ALL, SAVE_DEDUP_ONE)

    /** 固定尾注里那一段的叫法（{code_name}）：淘宝「淘口令」，京东、拼多多「链接」。 */
    fun codeName(platform: String): String = if (platform == "taobao") "share.code_name.tpwd" else "share.code_name.link"

    /** 勾选项名（BR-TEXT-14 表 C share.include.*）：价格行有券为「券后价」、无券为「售价」。 */
    fun include(
        part: SharePart,
        hasCoupon: Boolean,
    ): String =
        when (part) {
            SharePart.TITLE -> "share.include.title"
            SharePart.PRICE_LINE -> if (hasCoupon) "share.include.price" else "share.include.sale_price"
            SharePart.PRE_COUPON_LINE -> "share.include.pre_coupon"
            SharePart.COUPON_LINE -> "share.include.coupon"
            SharePart.TPWD_LINE -> "share.include.tpwd"
            SharePart.LINK_LINE -> "share.include.link"
        }
}
