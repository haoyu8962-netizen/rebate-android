package com.couli.app.me

import com.couli.core.me.MeJson
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeVisualFixtureTest {
    @Test fun completeVisualReportsParseAndNeverInventWalletFields() {
        val profiles = MeVisualFixtures.visual.getValue("profiles").jsonObject
        assertEquals(8, profiles.size)
        profiles.forEach { (name, raw) ->
            assertNotNull(name, MeJson.me(raw))
            assertEquals(
                setOf("available_fen", "withdrawable_fen", "estimated_total_fen"),
                raw.jsonObject
                    .getValue("balance")
                    .jsonObject.keys,
            )
        }
        assertEquals(16, MeJson.me(MeVisualFixtures.profile("me_long"))!!.nickname.length)
        assertEquals(1234L, MeJson.me(MeVisualFixtures.profile("me_no_sum"))!!.withdrawableFen)
        assertEquals(5678L, MeJson.me(MeVisualFixtures.profile("me_no_sum"))!!.estimatedTotalFen)
    }

    /**
     * 第 4 批（B4 第三部分）在执行器这一段加了 7 行，所以冻结范围从前 192 行顺延到前 199 行，截止位置还是原来那一行：
     * 两条 import、「更多服务」的读取件 moreServices（随身份新建，leave 时关闭）、view() 里把提现记录格排进宫格（app-me D-21）。
     * 其余各行没有变。旧值 7a9675eb…381d。
     *
     * 第 4 批（B4 第四部分）在这一段又加了 16 行、改了 3 行，冻结范围顺延到前 215 行，截止位置还是原来那一行：
     * 两条 import；view() 里推广入口（分享赚、邀请好友、收益看板、补填邀请码）改成按本人资料重算，收藏排在「更多服务」那几格之前，
     * 服务端说本人不能邀请（30413）时不显示本人邀请码；复制邀请码多核对一项「没有被 30413 限制」；点推广入口时按最新资格再判一次。
     * 其中「未成年本人不显示【邀请好友】和本人邀请码」在正式包里也生效（BR-INV-19、BR-INV-18）。
     * 刷新、身份隔离、【提现】和其余入口的去处没有变。旧值 be1d2daa…e38e。
     * 第 5 批只改第 119 行的宫格顺序注释，冻结范围不变。
     * 第 6 批加了铃铛的未读请求，进入、回前台和下拉时独立读取。冻结范围仍截止到切换金额显隐的同一行。
     * 通知引导看服务类推送开关（BR-ID-13）：加了 4 行，截止位置不变；刷新、身份隔离、【提现】和各入口的去处没有变。旧值 4f1ee152…b49c。
     * 余额卡（BR-TEXT-10 细则「金额缺失」、BR-TEXT-01、BR-WDR-05）：读到资料后再取一次钱包摘要，余额与预估各自重试，打开提现页没走成时可以再点，真正跳转前再核对一次余额卡还让不让提现；
     * 会话受限或强更时先丢掉手上的摘要，提现前置读取在网络线程只核对本次点击与已发布的身份。
     * 截止位置还是原来那一行，冻结范围顺延到前 342 行；刷新、身份隔离和宫格入口的去处没有变。旧值 fd08158f…bf54。
     */
    @Test fun gm18ExecutorFirst342LinesAreExactlyFrozen() {
        val source = File(MeVisualFixtures.root, "feature/me/src/main/kotlin/com/couli/feature/me/MeTabController.kt").readText()
        val prefix = source.lineSequence().take(342).joinToString("\n") + "\n"
        assertEquals("a5751f6beb4f1646000e7d9d7adf291644ad754c20e880fe9c3bbb416f520341", sha(prefix.toByteArray()))
    }

    @Test fun protectedRuntimeAndSharedWalletDefaultHaveZeroChanges() {
        val frozen =
            mapOf(
                // 第 4 批（B4 第四部分）：加了 hidePromotionForSession——分享、邀请或补填接口回 30413 后记下这个身份，缓存里的和之后每次取到的资料都标成「不显示推广入口」（BR-INV-19），
                // 换号、退出（reset）时清掉；读取、限流、身份隔离没有变。类里的函数数到了 detekt 的上限，类上加了一行 @Suppress 并写了原因。
                // 旧值 c2c17ef3…6d8d
                // 第 6 批保留同一身份的上次未读结果，换代时与资料一起清空，避免跨账号显示。
                // 换代时一并丢掉旧账号的服务类推送开关（BR-ID-13）。旧值 93cb7d78…6eb8
                // 资料里的余额字段允许缺失（MeJson.page），任何页面读到资料都让旧摘要作废、再通知本页取新的，整页失败的标题与说明按原因分；
                // 换代时摘要一起清空。限流、身份隔离没有变。旧值 9f2b714d…410f
                // 限流时的加载失败改由共用的说法给出，显示不变。旧值 adb80535…2367
                // 加 adopt：登录流程刚替同一个账号、同一次登录读到的资料，还没有快照时直接用，不再取一次（BR-INV-03 细则「登录成功后的新号步骤」）；
                // 读取、限流、身份隔离没有变。旧值 adb80535…2367
                // 加 rereadInviter：绑定邀请人成功后，快照里有没有邀请人、能不能补填不再作数，重新取一次（BR-INV-07、BR-INV-18）；
                // 这一次不随页面离开而取消，取到后通知最近来读过、仍可读的页面取对应的钱包摘要；其余读取、限流、身份隔离没有变。旧值 ceb45328…b2be
                "feature/me/src/main/kotlin/com/couli/feature/me/MeRepository.kt" to
                    "47878eb07426650b17328f0b444716173af88c1218196555b70d3093bbc854ec",
                // 第 5 批删去 FindOrder 宫格，其他入口不变。
                // 通知引导条加一个条件：服务类推送开着（BR-ID-13）。旧值 14eba263…dc6e
                // 「更多服务」的本机缓存加进会话级数据名单 SESSION_ITEMS；别的没有变。旧值 e6b2fe52…20fb
                // 隐私中心：撤回确认框与卡片说明按情形取句（BR-TEXT-14 表 D），「系统权限」没有条目时整节不显示（BR-ID-13 细则）；「我的」与设置没有变。旧值 28b8a4ed…a971
                // 余额取不到时为空，由页面按「取不到」显示；多给一个「余额卡可以画」；宫格和入口规则没有变。旧值 28b8a4ed…a971
                // 隐私中心权限一行多给名字键与用途键；「我的」与设置没有变。旧值 2da3f1bb…7d57
                // 资料里没有「有没有邀请人」时不写那一行（BR-INV-18）；其余没有变。旧值 2da3f1bb…7d57
                "core/me/src/main/kotlin/com/couli/core/me/MePresentation.kt" to
                    "3fd8ccf340e224c918427c94a7df4d42b9a3d1b557d54f4a216719276e2e6062",
                // modify_existing（#24）re-pin ruling D10-1670：FU-AND-STEPUP-SUMMARY Me 加 masked_phone（B1-02zzza）
                // 第 4 批（B4 第四部分）：Me 多读一个字段 hidePromotion（getMe 的 invite_blocked_reason 是 self_minor 时为真，BR-INV-19），
                // 默认 false；其余字段的解析没有变。 旧值 af5f873d…009f
                // 加 page：余额字段缺失按「取不到」读，类型不对仍是坏数据；parse 的严格口径没有变。旧值 4d78c450…41a5
                "core/me/src/main/kotlin/com/couli/core/me/MeJson.kt" to "51e93be0221c5d1d1bf03ed7c35b175b085e3844e1d657da5ab32bbfc0d1c3e0",
                // 钉值随锁升级更新：FU-X-CTA-KEY-DRIFT 锁 a89c1ec3a（D10-857，#24）
                // modify_existing（#24）re-pin ruling D10-1670：锁 d47f660e5（FU-AND-STEPUP-SUMMARY）
                // modify_existing（#24）re-pin：锁 6c97062（FU-AND-CONTRACT-LOCK-6c97062，D10-2888；旧 0ef8f287…2b75）
                // modify_existing（#24）re-pin：令牌锁 c404003（FU-ANDROID-TOKENS-V053，D10-3141 / D10-3147；旧 cce3b365…427c）
                // re-pin：令牌锁 07d8543（v0.5.4，加首页叠卡底色 color.deck.*，负责人 2026-12-18 同意加进令牌；旧 2d3f8c2c…64b2）
                // re-pin：契约锁 f0fd67dd6（第七批升锁；旧 42cc5f80…99cf）
                // re-pin：契约锁 6cfc8055f（第 4 批界面开工前升锁；旧 ee21f191…6a70）
                // 首页契约 contracts/home-schema.json 加进快照，锁定的提交没有变。旧值 8ade2aac…1401
                // 平台链接形态表与三端共用样例加进快照（BR-ATTR-29；规划/05 DSX-141），锁定的提交和原有文件的摘要没有变。旧值 672f7559…bdb6
                "contract.lock" to "81c1fad916c6e5aacf97a762e45c6ce81980e568ab788606d2470e56e03b6e0b",
                // 钉值随主干合法变更更新：APP-08v-b AmountGrid valueSizes（7db97ce）
                // 第 4 批（B4 第三部分）：余额主卡加可选的弧线、分隔线和胶囊形【提现】（decorated，默认关）、宫格图标可选着色（iconTint，默认不着色）；
                // 钱包页等其他用处不传这两个参数，画面不变。旧值 c05adc8a…532b
                // 「更多服务」：宫格一格加可选的下发图 image 和徽标 badge，默认都没有；钱包页等不传，画面不变。旧值 0a5cf654…6983
                // 余额主卡加【提现】的等待状态（withdrawLoading，默认关），「我的」页不传，画面不变。旧值 0a5cf654…6983
                // 数字格加「取不到」取值，余额主卡加可选的加载失败（failure），问号加可选的焦点目标（helpFocus）；「我的」页都不传，画面不变。
                // 旧值 5233247a…e798
                // 余额主卡右侧的按钮放不下一行时换行，「我的」页只有【提现】一个按钮，画面不变。旧值 2a6d7c78…fd54
                // 余额主卡加可选的不能提现原因（withdrawReason）和失败时保留下半块（bottomOnFailure），默认都不变；加预估几行 WalletEstimateLines 与一块取不到的说法
                // WalletBlockFailure，钱包页预估卡改用前者，画面不变。旧值 a985844f…76fb
                "core/designsystem/src/main/kotlin/com/couli/core/designsystem/WalletComponents.kt" to
                    "bb79ffc9176d995ed4f6aa926a77747c9c011e02c3f0010cfe85608175df6b8c",
                // modify_existing（#24）re-pin ruling D10-1709：FU-AND-STEPUP-SUMMARY 身份未知补单，隐私撤回按请求体声明照发（03 §4.2）
                // 第 4 批（B4 第三部分）：只加了一个端口 moreServicesEnabled（「更多服务」读运营配置的开关）。旧值 bbdac05c…eb72
                // 第 4 批（B4 第四部分）：分享赚、补填邀请码、分享商品三个页面加进「退出登录时要关掉」的名单 LOGIN_ONLY；别的没有变。 旧值 5921b469…99fb
                // 首启同意上报（BR-ID-12）：撤回确认的同步入口多调一次 AppPrivacy.withdrawConfirmed，埋点与待上报标记当场停下；撤回的请求、清理与停报顺序没有变。旧值 12dccb41…eaca
                // 第 6 批在会话受限或强更生效时撤销未读请求，避免同一账号的旧红点留在界面上。
                // 撤回同意：发撤回请求出错或被取消，本地撤回照样做完；请求内容与先后没有变。旧值 c041eb01…ec27
                // 只加了 connectOrders：待跟单卡与引导条共用一份服务类推送开关（BR-ID-13）。旧值 28f1821e…661f
                // 首页「我的返利」：多持有一个只读的订单读取（HomeOrderFeed），身份变化时跟着清掉；其余没有变。旧值 28f1821e…661f
                // 「更多服务」：接上缓存归属、站内网页的可信来源核对、取图和不合格上报；换代时删掉它的本机缓存，图标下载在换代、撤回、退出登录、切环境时取消。
                // 撤回、退出的顺序没有变。旧值 f1249f04…fddf
                // 客服出口多一个「帮助中心现在打不开」的判断（封禁、强更）；10006 的落点条件和顺序没有变，只多记封禁结论（不管哪里读到的），身份、封禁、强更变了客服半屏跟着收起或换按钮。旧值 4db93bd6…0eee
                // 【提现】交给钱包打开时带上余额卡此刻让不让提现（openWhile），等实名查询的那次据此作废；会话受限、强更、收到 10006 时
                // 丢掉余额卡的钱包摘要（BR-ID-01、BR-ID-31）。落到 RiskNotice 的条件和其他入口没有变。旧值 4db93bd6…0eee
                // 设置里看已签的劳务协议（BR-WDR-31）：构造参数多一个带默认值的取协议全文的端口 laborText，原样交给 MeDeps；其余没有变。旧值 7dd247e1…9f25
                "app/src/main/kotlin/com/couli/app/me/AppMe.kt" to "51ada6c53be397f259bf54e86338cdd7f92d5f688825535b5719a09d994c6633",
                // 第 6 批订单申诉：Appeal 路由读可选的 order_id，没有时仍是账户申诉（BR-ID-36）。
                // 设置页的剪贴板一行不显示时整行不进分组（BR-ID-16「设置项」）：meRoutePages 多一个带默认值的参数 clipboardRowShown；其他页面没有变。旧值 feb28489…f672
                // 申诉页「当前状态」胶囊多给一个图标种类，跟订单状态走（OrderStatusMark）；路由、参数和其他页面没有变。旧值 080cb0a7…1433
                // 【撤回 AI 服务同意】该不该出由 agentRow 现给，不出时整组不画（BR-AI-13 细则），结果提示由 settingsNotice 交给设置页的页面级提示；其他页面没有变。
                // 旧值 cb129171…50e1
                // 停在「我的」再点一次「我的」的信号交给页面回到顶部；路由、参数和其他页面没有变。旧值 d7d0533d…7e4b
                "app/src/main/kotlin/com/couli/app/me/MeRoutes.kt" to "a9b77e47cf64f7a35c2400b1679ab4a86ea16ec206279a7c3dfb6d3871dc22b5",
                // 第 6 批商品图存本机：清除缓存时图片目录交给图片缓存自己清，清完还能继续写。
                // 「更多服务」：多一个取图端口，转给商品图加载器并核对摘要；清除缓存没有变。旧值 784c786d…352c
                "app/src/main/kotlin/com/couli/app/me/AndroidMeSystem.kt" to
                    "d08aa22664ea1f3afc6d9e77b6d12c2173e2aae7075bd0d02ada06e58ef7b4fa",
                "app/src/main/kotlin/com/couli/app/me/AppMeTexts.kt" to "b49f72964fd4e27a8a6ff3fab7dc578b65ecd0a9909cb2bbde88db25e6b0029b",
            )
        frozen.forEach { (path, expected) -> assertEquals(path, expected, sha(File(MeVisualFixtures.root, path).readBytes())) }
    }

    /** B4 定稿把收益看板的图标定成走势线（原来是柱状图）；仍然用组件库已有的图标，不新画。 */
    @Test fun m14EarningsUsesTheExistingTrendIcon() {
        val dir = File(MeVisualFixtures.root, "feature/me/src/main/kotlin/com/couli/feature/me")
        val source = dir.listFiles()!!.filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        assertTrue("收益看板使用已有trend", Regex("\"me\\.grid\\.earnings\"\\s*->\\s*CouliIcons\\.trend").containsMatchIn(source))
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
