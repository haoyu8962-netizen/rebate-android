package com.couli.app.wallet.visual

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * FU-AND-0730 零改动护栏（只读源码扫描，底版 c1b3c29 应为绿；风格同 [WithdrawVisualFundsGuardTest]，不改该已合并守卫与其基线）。
 * - 资金逻辑整文件不变：WithdrawController（onAmountChange / setAmount 去抖与估算发起 / submit）、WithdrawAmountInput.accept 的规则
 *   （WithdrawLogic.kt）、WithdrawalText、WithdrawRecordsController、SensitiveFlow。
 * - 不新增文案键（WalletTexts.kt 不变）；组件库 core/designsystem/src/main 整目录不变。
 * - 提现页金额框仍只经 `model.onAmountChange(…, owner)` 一处进控制器；【全部提现】/ 档位 / 【提交】回调行逐字不变。
 * - 记录展开卡回调（收起 / 修改账号 / 复制 / 联系客服）各一处、逐字不变；明细金额各取服务端字段（不推算）。
 */
class Fu0730FundsGuardTest {
    private val root = WithdrawVisualFixtures.root

    @Test fun fundsLogicFilesAreByteIdenticalToC1b3c29() {
        val expected =
            mapOf(
                // 重钉（负责人 2026-12-24 同意改提现提交）：submit 多收一个「画按钮时屏幕上的金额」，与此刻的金额不同就不发；
                // 金额规则、估算、请求内容没有改。【提交】回调行同时多带 shownFen。旧值 e54e41fb…30ae
                "feature/wallet/src/main/kotlin/com/couli/feature/wallet/WithdrawController.kt" to
                    "0b92a82b2879d3f86708479a831e11fbb84a88e412e8b809ee6262b11a4a568d",
                "core/wallet/src/main/kotlin/com/couli/core/wallet/WithdrawLogic.kt" to
                    "633e202fb0f5b0a60ef41b70eeb266dd99a34e11da11dca45c1496fa4a14bb8d",
                "feature/wallet/src/main/kotlin/com/couli/feature/wallet/WithdrawRecordsController.kt" to
                    "3a5186491f9da46544d25822ad36569bf389dfcaa0fa19cdcc3c321cf20e8661",
                "core/wallet/src/main/kotlin/com/couli/core/wallet/WithdrawalText.kt" to
                    "d21a60f5a84c2757ddc8607db9e3fa376d16e476a7622fd5bfd0aea6aad88f7e",
                // modify_existing（#24）re-pin ruling D10-1670：FU-AND-STEPUP-SUMMARY 改收款令牌按业务摘要绑定（提现回到改前行为，WithdrawController 未变）
                // re-pin（负责人 2026-12-24 同意改提现提交步骤）：10002 / 10402 自动重发用完后改了金额再提交，结束旧键、用新键发新内容（BR-WDR-07）
                "feature/wallet/src/main/kotlin/com/couli/feature/wallet/SensitiveFlow.kt" to
                    "c4637889fedb2cb506c778cf481257a32c8243f4a129da84b9ccf159a2e94ea0",
                "core/wallet/src/main/kotlin/com/couli/core/wallet/WalletTexts.kt" to
                    "acba4a6c6183795189f800f87c70ba46b0f2d903c195913f4079558db0c87cba",
            )
        expected.forEach { (path, sha) -> assertEquals("零改动：$path", sha, sha256(File(root, path).readBytes())) }
    }

    @Test fun designSystemSourcesAreUnchanged() {
        val dir = File(root, "core/designsystem/src/main")
        val files =
            dir
                .walkTopDown()
                .filter { it.isFile }
                .map { it.relativeTo(dir).invariantSeparatorsPath }
                .sorted()
                .toList()
        val digest = MessageDigest.getInstance("SHA-256")
        files.forEach { path ->
            digest.update(path.toByteArray())
            digest.update(0)
            digest.update(File(dir, path).readBytes())
        }
        assertEquals("组件库文件数", 48, files.size)
        assertEquals("组件库 core/designsystem/src/main 不改", DESIGN_SYSTEM_DIGEST, hex(digest.digest()))
    }

    @Test fun withdrawScreenCallbacksStillRouteThroughTheSameEntries() {
        val s = source("feature/wallet/src/main/kotlin/com/couli/feature/wallet/WithdrawScreen.kt")
        val routed = AMOUNT_ENTRY.findAll(s).count()
        assertEquals("金额框只经一处 model.onAmountChange(…, owner) 进控制器", 1, routed)
        assertEquals("页面里 model.onAmountChange( 只此一处", 1, count(s, "model.onAmountChange("))
        assertEquals("ViewModel 进控制器的金额入口仍是两处（草稿恢复 + 输入）", 2, count(s, "controller.onAmountChange("))
        listOf(
            "{ model.fillAll(version, owner) }.tapped(WalletTags.WITHDRAW_ALL)",
            "{ model.fillQuick(version, fen, owner) }.tapped(WalletTags.WITHDRAW_QUICK_PREFIX + fen)",
            "{ controller.submit(version, owner, shownFen) }.tapped(WalletTags.WITHDRAW_SUBMIT)",
        ).forEach { assertEquals("回调逐字不变：$it", 1, count(s, it)) }
        assertEquals("不新增 controller.setAmount / 直写金额", 0, count(s, "amountText ="))
    }

    @Test fun recordCardCallbacksAndMoneyFieldsUnchanged() {
        val s = source("feature/wallet/src/main/kotlin/com/couli/feature/wallet/WithdrawRecordDetail.kt")
        listOf(
            "ctx.controller.toggle(version, id)",
            "ctx.controller.changeAccount(version, id)",
            "ctx.controller.copy(version, id)",
            "ctx.controller::contact",
        ).forEach { assertEquals("展开卡回调逐字不变、各一处：$it", 1, count(s, it)) }
        listOf("item.amountFen", "item.feeFen", "item.netFen").forEach { assertEquals("明细金额取服务端字段：$it", 1, count(s, it)) }
        assertEquals("不推算金额（明细里不出现分的加减）", 0, Regex("""Fen\s*[-+]\s*\w""").findAll(s).count())
    }

    private fun source(path: String) = File(root, path).readText()

    private fun count(
        s: String,
        needle: String,
    ) = s.windowed(needle.length).count { it == needle }

    private fun sha256(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private companion object {
        // 第 4 批（B4 第三部分）重钉。组件库这次改了四份文件，新参数都带默认值、默认关，钱包页和提现页不传，画面不变：
        // CouliButtons.kt 加胶囊圆角 pill；CouliIcons.kt 加礼物图标、设置图标换成齿轮（用到设置图标的地方跟着变）；
        // WalletComponents.kt 的余额主卡加 decorated（弧线、分隔线、【提现】用胶囊）和宫格图标着色 iconTint；
        // DeckSurface.kt 加「我的」页头底色 memberCanvas 与主卡弧线 walletRings。旧值 0002ad4f…155e
        // 第 4 批（B4 第四部分）重钉。组件库这次改了三份文件，钱包页和提现页都不用，画面不变：
        // CouliIcons.kt 加分享图标；ProductCard.kt 加可选的 detailOnly（默认关，收藏、榜单的整卡进详情不画下单按钮）；
        // DeckSurface.kt 加分享赚页横幅底色 shareBanner。旧值 65c84794…7806
        // 去掉「预估返后」重钉（BR-PRICE-09：界面任何情况都不显示）。组件库这次改了五份文件，钱包页和提现页都不用，画面不变：
        // PriceComponents.kt 删 EstNetLine、副行去掉 estNet 参数；PriceModels.kt 删 EstNetModel；PriceTerms.kt 删 EST_NET；
        // ProductCard.kt 去掉 estNet / visibleEstNet；ProductCardMapper.kt 不再读 est_net_price_fen。文件数不变。旧值 9391b857…96dc
        // 快速输入错位修正后重钉：只改 CouliInputs.kt，输入框自己拿着正在编辑的文字，外部值晚到不再覆盖新输入。钱包二次验证的六格
        // 验证码用同一个 CodeInput，随之修正；金额输入框、请求和提交都不经过这里。文件数不变。旧值 a4280738…d58b
        // APP-16 榜单展示重钉：只为 ProductCard.kt 加可选 rank，为 NavigationComponents.kt 的顶部标签加可选平台图。
        // 默认都为空，钱包和提现不使用这两处功能。仍核对全部 48 个文件。旧值 bfa86921…8f0a
        // 共用组件重钉：平台文字标签、列表商品卡、底部轻提示和骨架微光。组件库这次改了九份文件，文件数不变：
        // CouliButtons.kt 加浅色次级 TONAL；CouliColors.kt、CouliDimens.kt 取平台标签的颜色与圆角令牌；
        // FeedbackComponents.kt 加 CouliSnackbar 和骨架微光、骨架显示时机；NavigationComponents.kt 的 TopTabs 加 enabled（默认可用）；
        // PriceComponents.kt、ProductCard.kt、ProductCardMapper.kt 改平台标签和列表卡版式；
        // CouliFoundation.kt 的 CouliTag 加可选 wholeNumber（券额整段不断开，默认不变）。
        // 钱包、提现、提现记录、收款账户和实名页加载时用的 Skeleton 现在有微光（系统关闭动画时不动）；
        // 金额、提交和确认路径没有改。旧值 f51d3112…0b50
        // 「更多服务」下发图标与徽标（BR-TEXT-29 / 30）重钉：只改 WalletComponents.kt，宫格的 EntryItem 加可选的 image、badge，默认都为空；
        // 钱包和提现不传，画面不变。文件数不变。旧值 f51d3112…0b50
        const val DESIGN_SYSTEM_DIGEST = "24eea810fb79a1661eafd2be6d883d9c7c33c71259c1de8dafadd5310c3b09a7"
        val AMOUNT_ENTRY = Regex("""model\.onAmountChange\([^()]*, owner\)""")
    }
}
