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
                // 重钉（提现页新版式）：收款账号没读到结论时不能提交（BR-WDR-02 细则），条件只加严；不能提时的去处按钮；提交成功的「已提交」改由提现记录页说一次。
                // 请求内容、幂等键、待确认的判定没有改。旧值 0b92a82b…568d
                // 重钉（钱包收尾）：回到前台补做的提交成功跳转先核对还是不是同一次登录；读取失败的说法改用钱包包里统一的一处。
                // 请求内容、幂等键、待确认的判定没有改。旧值 35627135…d561
                // 重钉（BR-TEXT-10 细则「金额缺失」、规格 app-withdraw「局部取不到」）：余额卡的【重试】只重取提现规则、等待中不重复发。
                // 提交、幂等键、估算归属、待确认的判定没有改。旧值 b4f1dea4…fcf2
                "feature/wallet/src/main/kotlin/com/couli/feature/wallet/WithdrawController.kt" to
                    "70e6bbfa16bdfad2af5986e5c2cd8ee752137d63386c18506a7c55f591949c7c",
                // 重钉：只在 WalletRoutes 加一个路由名 HOME（钱包页新用户【去首页逛逛】用），金额规则一行没改。旧值 633e202f…bb8d
                // 重钉（提现页新版式）：只改 WithdrawBlockGuide 的按钮文案键和去处（BR-TEXT-14 表 B、表 C），金额输入与估算规则没有改。旧值 633e202f…bb8d
                // 重钉（BR-TEXT-10 细则「金额缺失」）：没取到可提现余额时金额框、【全部提现】、【提交】不可用，上限、档位、估算都没有，条件只加严；
                // 有余额（含 0）时的结论、金额输入规则没有改。旧值 d1312fd2…d6f8
                "core/wallet/src/main/kotlin/com/couli/core/wallet/WithdrawLogic.kt" to
                    "ff99d4ec9e67cd8f530848aa0b4b5e8b2398ba2f7f21c126ad36393898221a3c",
                // 重钉（提现页新版式）：取走一次性的「已提交」、报告本页是不是空的；读取与展开没有改。旧值 3a518649…8661
                // 重钉（提现记录规格 §3）：记下断网与最近一次取到列表的时间，空记录可以去提现；请求、归属和收款账号判断没有改。旧值 3a518649…8661
                // 重钉（提现记录规格 §1、§4）：四个金额都取不到的那一笔可以单独重取详情；读取超时说网络不稳定。列表、翻页、归属没有改。旧值 8cbbb2aa…2168
                // 重钉（钱包收尾）：读取失败的说法和断网判断改用钱包包里统一的一处。列表、翻页、归属、详情重取没有改。旧值 aa79cae8…6723
                "feature/wallet/src/main/kotlin/com/couli/feature/wallet/WithdrawRecordsController.kt" to
                    "ff17a653329bb250d8d8b01054d6cdfdf5fa3ff9feca2369b5281fa327942ea6",
                // 重钉（BR-WDR-25）：说明句按服务端给的 sub_text_branch 选，客户端不判断条件；金额仍只取服务端字段。旧值 d21a60f5…8f7e
                // 重钉（BR-TEXT-10 细则「金额缺失」、BR-WDR-25）：金额或冻结天数取不到时整句不出；加金额位的「—」写法。金额仍只取服务端字段。旧值 5f3902d2…5028
                "core/wallet/src/main/kotlin/com/couli/core/wallet/WithdrawalText.kt" to
                    "a9ed21346b6fb137cc69d80482fd4af15d956b9fc0bce0c0092deb67a40569ab",
                // modify_existing（#24）re-pin ruling D10-1670：FU-AND-STEPUP-SUMMARY 改收款令牌按业务摘要绑定（提现回到改前行为，WithdrawController 未变）
                // re-pin（负责人 2026-12-24 同意改提现提交步骤）：10002 / 10402 自动重发用完后改了金额再提交，结束旧键、用新键发新内容（BR-WDR-07）
                "feature/wallet/src/main/kotlin/com/couli/feature/wallet/SensitiveFlow.kt" to
                    "c4637889fedb2cb506c778cf481257a32c8243f4a129da84b9ccf159a2e94ea0",
                // 重钉（提现页新版式）：契约里已有的键改读契约，草稿删掉；新增 withdraw.go_real_name、withdraw_detail.submitted 两个草稿键。旧值 acba4a6c…7cba
                // 重钉：说明句改用契约字典，去掉不再用的草稿句，加到账时间与三步进度的说法。旧值 acba4a6c…7cba
                // 重钉：钱包首页的草稿键增删（暂停原因与到期时间、新用户说明），提现页的键没有变。旧值 acba4a6c…7cba
                // 重钉：实名单独同意、收款账号风控说明、二次验证号码句改读契约字典的键，对应草稿与不再显示的几句草稿一并删除；提现文案没有改
                // 重钉（BR-TEXT-12 后台改的文字下发到 App）：取字和填变量改走统一入口 TextTable，缺变量又没有备用句时整句不显示；
                // 草稿的键和句子一个没动，金额格式化也没有改。旧值 bbc6fb95…8db0
                "core/wallet/src/main/kotlin/com/couli/core/wallet/WalletTexts.kt" to
                    "ee97588a74d552deb5b58334db881a1d76c8ea02ff5ee24c7ad2e968da6c7e8a",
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
        assertEquals("组件库文件数", 49, files.size)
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
        listOf("item.feeFen", "item.netFen").forEach { assertEquals("明细金额取服务端字段：$it", 1, count(s, it)) }
        // 申请金额只在卡头「提现 ¥x」（提现记录规格 §2 字段表），明细不再写一行
        assertEquals("明细不重复申请金额", 0, count(s, "item.amountFen"))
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
        // 钱包首页重钉：只给 WalletComponents.kt 的余额主卡加【提现】的等待状态（withdrawLoading，默认关），提现页不用。文件数不变。旧值 f51d3112…0b50
        // 钱包首页重钉（BR-TEXT-10 细则「金额缺失」、规格 app-wallet §6 V-3）：只改 WalletComponents.kt——数字格加「取不到」一种取值，余额主卡加可选的
        // 加载失败（failure，默认无），问号加可选的焦点目标（helpFocus，默认无）；提现页都不用。文件数不变。旧值 0344a955…952f
        // 钱包首页重钉（规格 app-wallet §6 大字号与窄屏）：只改 WalletComponents.kt——余额主卡右侧的按钮放不下一行时换行；放得下时版式不变，
        // 提现页不用主卡。文件数不变。旧值 d57949de…70cf
        // 网页看大图（media.previewImage）重钉：新增 ImageViewer.kt（全屏看图的外壳，从分享素材大图预览提出来共用），已有的文件一份没改；
        // 钱包和提现不用它，画面不变。文件数 48 → 49。旧值 e86c08e0…1849
        // 「我的」余额卡重钉（BR-TEXT-10 细则「金额缺失」、BR-TEXT-01，规格 app-me §1）：只改 WalletComponents.kt——余额主卡加可选的不能提现原因
        // （withdrawReason）和失败时保留下半块（bottomOnFailure），默认都不变；钱包页预估几行提成共用的 WalletEstimateLines，画面不变；加 WalletBlockFailure。
        // 提现页都不用，金额规则没有改。文件数不变。旧值 e01e704c…321e
        // 平台图标后台替换重钉（BR-TEXT-24）：只改 PlatformIcons.kt、PriceComponents.kt 平台标签的取图判断和 assets/platform/README.md，
        // 没有替换图时画面不变，金额规则没有改。文件数不变。旧值 51ac5930…9f7e
        // 购买前的三个出口（BR-TEXT-14 buy.not_now、app-auth-sheet §3）重钉：只改 FeedbackComponents.kt——弹窗加可选的第三个按钮（leaveText，默认无）
        // 和次按钮可点开关（dismissEnabled，默认可点），新增半屏暂时不收返回的 HoldSheetBack；钱包和提现不用，画面不变。文件数不变。旧值 c1dfbf75…c7e0
        // 同一次还改了 CouliButtons.kt：购买流程对按钮的覆盖 BuyButtonOverride 加可选的自有点击动作（onClick，默认无，仍是购买），给商品卡的
        // 【复制淘口令】用；浅橙小胶囊按钮折成几行时圆角停在 24，一行时不变。钱包和提现没有购买按钮，也不用浅橙小胶囊，画面与点击不变。
        // 后台改的文字下发到 App（BR-TEXT-12）重钉：只改 PriceComponents.kt 一行——给「天猫」标签选颜色时，后台改过的字和包内那一句都认；
        // 没有下发时颜色不变，钱包和提现不用这个标签。文件数不变。旧值 51ac5930…9f7e
        // 取价提示（BR-PRICE-11）重钉：只改 ProductCardMapper.kt 取「价格可能已变化」那一行字的办法——没有取价时间时直接用不带时间的那一句；
        // 价格、券、返利怎么取、怎么格式化都没有动。文件数不变。旧值 65231ec5…064d
        // 分享商品页看大图重钉：只改 ImageViewer.kt——看图外壳加可选的缩放、底栏和关闭后焦点回到哪里，缩放组件从商品详情搬进来；网页看大图不传，
        // 画面不变。钱包和提现不用它，金额、格式化和提现组件没有改。文件数不变。旧值 e7be1de1…c59d
        // 看大图的顶栏重钉：只改 ImageViewer.kt——顶栏从叠在图上改成自己占一行，图片从它下面开始，白底图不再垫在关闭、页码下面；网页看大图跟着
        // 往下挪一个顶栏。钱包和提现不用它，金额、格式化和提现组件没有改。文件数不变。旧值 b3ab873f…035e
        // 首页识别半屏重钉：只改 ProductCard.kt——商品卡加两个可选项：半屏里只有一张卡时按钮通宽（hero，默认关），「稍后再试」可以点了再查一次
        // （retryLater，默认无，仍是置灰）。钱包和提现没有商品卡，金额怎么取、怎么格式化都没有动。文件数不变。旧值 f0d400d1…6b6f
        const val DESIGN_SYSTEM_DIGEST = "adb2056144d373b0720f3638bc673c746402445f0b0c815cba87e6e7e0b05239"
        val AMOUNT_ENTRY = Regex("""model\.onAmountChange\([^()]*, owner\)""")
    }
}
