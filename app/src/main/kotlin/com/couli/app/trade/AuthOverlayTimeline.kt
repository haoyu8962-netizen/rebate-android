package com.couli.app.trade

/**
 * 百川授权浮层的透明中转页（`app/src/baichuanSdk` 的 BaichuanAuthActivity，只在启用了 SDK 的 staging 编译）的时序。纯逻辑，放在 main 里由
 * debug 单测覆盖；中转页只照 [onFocus] / [beforeShow] / [onStop] / [onWatchdog] 返回的 [Step] 做，自己不判断：
 * - 本页窗口第一次拿到焦点 → [Step.SHOW]（调起 TopAuth 浮层）；浮层盖上、本页失焦 → 记下「已盖上」；本页焦点再回来（浮层已消失：取消，或授权后
 *   SDK 自己关掉）→ [Step.FINISH]；
 * - 看门狗（D10-3889 F9）：拉起后 [WATCHDOG_MILLIS] 内浮层没盖上来（一直没拿到焦点，或调了 show 却没盖上，比如 SDK 内部提前 return）→
 *   [Step.GIVE_UP]：中转页回报「本端没调起」（BaichuanSdkPort.CODE_NOT_LAUNCHED，适配层按 NotLaunched，不排除 sdk_token）并结束，不让一个
 *   全屏透明窗口一直吞掉点击。浮层已经盖上之后看门狗不再管（用户可能在浮层上看很久）；
 * - 浮层还没弹出就进了后台（[onStop] 时一直没拿到焦点），或拿到焦点、要弹之前发起页的许可已不在（[beforeShow]；中转页还没建起来就进了后台、
 *   回来才建起来的走这里）→ [Step.REVOKED]：许可已作废，不弹，中转页按 BaichuanSdkPort.CODE_NOT_PERMITTED 交回并结束（D10-3946 Z1，共性
 *   第 31 条）。已经调起浮层之后的 onStop（跳淘宝、登录页）一律不动；
 * - 调浮层抛了异常：[onShowFailed] 之后一切不再动作（中转页自己回报 -104 并结束）。
 * 看门狗从拉起中转页时开始计（评审 r2 N1，中转页没建起来也算），挂和摘在 [AuthOverlayHandoff]；中转页决定结束时（onPause 时已 finishing，
 * onDestroy 兜底，评审 r2 N4）经 AuthActivityHolder.overlayGone 通知适配层开始取消判定的计时（F1），这两步都不在本类。
 */
internal class AuthOverlayTimeline {
    /** 中转页要做的事。 */
    enum class Step { NONE, SHOW, FINISH, GIVE_UP, REVOKED }

    private enum class Stage { WAITING_FOCUS, SHOWN, COVERED, DONE }

    private var stage = Stage.WAITING_FOCUS

    /** 本页窗口焦点变化。 */
    fun onFocus(hasFocus: Boolean): Step =
        when {
            hasFocus && stage == Stage.WAITING_FOCUS -> {
                stage = Stage.SHOWN
                Step.SHOW
            }

            !hasFocus && stage == Stage.SHOWN -> {
                stage = Stage.COVERED
                Step.NONE
            }

            hasFocus && stage == Stage.COVERED -> {
                stage = Stage.DONE
                Step.FINISH
            }

            else -> {
                Step.NONE
            }
        }

    /** 要弹浮层的那一刻（[onFocus] 给了 [Step.SHOW]）：发起页的许可还在就弹，已作废就不弹（[Step.REVOKED]），之后不再动作。 */
    fun beforeShow(permitted: Boolean): Step {
        if (permitted) return Step.SHOW
        stage = Stage.DONE
        return Step.REVOKED
    }

    /** 本页 onStop（不是配置变化重建）：还没拿到过焦点、浮层没弹出就是许可作废（[Step.REVOKED]）；已调起、已盖上、已结束都不管。 */
    fun onStop(): Step =
        if (stage == Stage.WAITING_FOCUS) {
            stage = Stage.DONE
            Step.REVOKED
        } else {
            Step.NONE
        }

    /** 调起浮层时抛了异常：之后不再动作。 */
    fun onShowFailed() {
        stage = Stage.DONE
    }

    /** 看门狗到时：浮层还没盖上来就放弃（[Step.GIVE_UP]），已盖上或已结束不管。 */
    fun onWatchdog(): Step =
        if (stage == Stage.WAITING_FOCUS || stage == Stage.SHOWN) {
            stage = Stage.DONE
            Step.GIVE_UP
        } else {
            Step.NONE
        }

    companion object {
        /** 看门狗时长（D10-3889 F9：10 秒没调起浮层就结束，回报本地失败）。 */
        const val WATCHDOG_MILLIS = 10_000L
    }
}
