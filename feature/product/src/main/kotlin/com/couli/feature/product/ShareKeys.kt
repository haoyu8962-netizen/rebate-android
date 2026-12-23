package com.couli.feature.product

/**
 * 分享页的文案键。契约字典有的直接用（share.*、share_hub.rule_note、price_basis*、state.*、error.*）；没有的由 App 的草稿表给
 * （TODO(N-27) 待定稿：App 侧 ShareDraftTexts）。本模块不写中文（BR-TEXT-12）。
 */
object ShareKeys {
    const val TITLE = "share.page.title"
    const val BACK = "share.page.back"
    const val GENERATING = "share.generating"
    const val GENERATING_CANCEL = "share.generating.cancel"
    const val GENERATE_FAILED = ProductShareController.GENERATE_FAILED_KEY
    const val FAILED_DISMISS = "share.failed.dismiss"
    const val RETRY = "share.retry"
    const val AUTHORIZE = "share.authorize"
    const val EST_PROMO = "share.est_promo"
    const val EST_PROMO_NOTE = "share.est_promo.note"
    const val IMAGES_TITLE = "share.images.title"
    const val IMAGES_SELECTED = "share.images.selected"
    const val SELECT_ALL = "share.images.select_all"
    const val SELECT_NONE = "share.images.select_none"
    const val IMAGES_NOTE = "share.images.note"
    const val IMAGES_NONE_NOTE = "share.images.none_selected"

    /** 没有【保存图片】（Android 8、9）或没有素材时：不提保存。 */
    const val IMAGES_NONE_TEXT_ONLY = "share.images.none_selected.text_only"
    const val POSTER_BADGE = "share.images.poster"
    const val POSTER_LABEL = "share.images.poster_label"
    const val IMAGE_LABEL = "share.images.item"
    const val CHECK_SELECTED = "share.images.check.selected"
    const val CHECK_UNSELECTED = "share.images.check.unselected"
    const val OPEN_IMAGE = "share.images.open"
    const val IMAGES_NOT_READY = "share.images.not_ready"
    const val COPY_TITLE = "share.copy.title"
    const val EDIT = "share.copy.edit"
    const val EDIT_DONE = "share.copy.edit_done"
    const val EDIT_CANCEL = "share.copy.edit_cancel"
    const val EDITED = "share.copy.edited"
    const val EDITING = "share.copy.editing"
    const val INCLUDES = "share.copy.includes"
    const val REQUIRED_SUFFIX = "share.copy.required"
    const val FIXED_NOTE = "share.copy.fixed_note"
    const val LOCKED_NOTE = "share.copy.locked_note"
    const val COPY_DISCLAIMER = "share.copy.disclaimer"
    const val REGEN_CONFIRM = "share.copy_text.regen_confirm"
    const val CONFIRM_OK = "share.copy.confirm_ok"
    const val CONFIRM_CANCEL = "share.copy.confirm_cancel"
    const val TPWD_LABEL = "share.tpwd.label"
    const val LINK_LABEL = "share.link.label"
    const val COPY_SHORT = "share.copy_short"
    const val COPY_TEXT = "share.copy_text"
    const val COPY_TPWD_ONLY = "share.copy_tpwd_only"
    const val COPY_LINK_ONLY = "share.copy_link_only"
    const val SYSTEM_SHARE = "share.system_share"
    const val SHARE_UNAVAILABLE = "share.system_share.unavailable"
    const val SAVE_IMAGES = "share.save_images"
    const val SAVING = "share.saving"
    const val SAVED = "share.saved"
    const val SAVE_PARTIAL = "share.save_images.partial"
    const val SAVE_FAILED = "share.save_images.failed"
    const val SAVE_DEDUP_ALL = "share.save_images.dedup_all"
    const val COPIED = "share.copied"
    const val COPY_FAILED = "share.copy_failed"
    const val EDITING_BLOCKED = "share.editing_blocked"
    const val RULE_NOTE = "share_hub.rule_note"
    const val PREVIEW_CLOSE = "share.preview.close"
    const val PREVIEW_POSITION = "share.preview.position"
    const val PREVIEW_FAILED = "share.preview.failed"
    const val STATE_RETRY = "state.retry"
    const val LOADING = "state.loading"
    const val PRICE_BASIS = "price_basis"
    const val PRICE_BASIS_GENERAL = "price_basis.general"
    const val IMAGE_PLACEHOLDER = "card.image_placeholder"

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
