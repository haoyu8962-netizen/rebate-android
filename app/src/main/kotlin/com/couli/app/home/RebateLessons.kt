package com.couli.app.home

internal data class LessonStep(
    val title: String,
    val body: String,
)

internal data class GuideLesson(
    val title: String,
    val summary: String,
    val steps: List<LessonStep>,
    val question: String,
    val answer: String,
)

internal data class PlatformGuide(
    val title: String,
    val query: String,
    val steps: List<LessonStep>,
    val question: String,
    val answer: String,
)

/**
 * 新手课程和分平台练习的文字，与 H5 帮助中心（平台仓库 apps/h5/src/texts/guide.ts）同一套，改一边要同步另一边。
 * 规格、版本只说标题里写的，或到平台下单页核对：凑狸的商品详情没有规格可选（BR-PROD-04）。
 */
internal object RebateLessons {
    const val SAMPLE_QUERY = "牛奶"

    /** 讲订单、讲余额流水的那两课，从 0 数；练习去的地方与别的课不同。 */
    const val ORDERS = 3
    const val LEDGER = 4

    val chapters =
        listOf(
            GuideLesson(
                "在凑狸找商品",
                "搜名称，或粘贴已有的商品链接",
                listOf(
                    LessonStep("输入商品名称", "在首页搜索框输入「牛奶」并搜索。已有商品链接时，也可以手动粘贴链接。"),
                    LessonStep("选购物平台", "按商品名搜索后，在结果页切换到准备下单的平台。"),
                    LessonStep("对照商品规格", "先看平台和店铺。同样是牛奶，250 ml × 24 盒和 250 ml × 12 盒的整箱价格不能直接比较。"),
                ),
                "粘贴的链接无法识别怎么办？",
                "回到商品页核对链接是否完整。也可以改搜商品名，再对照店铺和规格选择。",
            ),
            GuideLesson(
                "看懂优惠券和预估返利",
                "付款看券后价，返利看结算结果",
                listOf(
                    LessonStep("先看优惠", "点开牛奶的商品详情，有券时查看优惠券金额和券后价。"),
                    LessonStep("再看预估返利", "返利要等订单结算。别把预估金额从券后价里再减一次。"),
                    LessonStep("核对实付", "到购物平台下单页核对所选规格、数量、用券门槛和用券结果，再看实际要付多少钱。"),
                ),
                "为什么实付金额和券后价不同？",
                "先核对所选规格、优惠券是否生效，再看运费和会员优惠。发现不一致时，先核对再决定是否付款。",
            ),
            GuideLesson(
                "从凑狸去平台下单",
                "了解授权，在购物平台确认付款",
                listOf(
                    LessonStep("从商品详情出发", "确认商品和预估返利，再点详情页的购买按钮。如需登录，确认使用自己的凑狸账号。"),
                    LessonStep("按提示确认授权", "若出现授权提示，先读用途和范围。愿意授权时按提示前往平台，回来后查看结果。"),
                    LessonStep("在购物平台确认订单", "核对收货地址、牛奶规格、数量、优惠和实付金额。付款在购物平台完成。"),
                ),
                "暂时不想授权怎么办？",
                "这笔购买如需授权，不授权就拿不到这笔返利。你可以重试授权或先不买。如果页面提供「仍去购买（无返利）」，也可以选择无返利购买。",
            ),
            GuideLesson(
                "付款后查看订单",
                "区分平台已付款和凑狸已同步",
                listOf(
                    LessonStep("确认付款结果", "到购物平台查看付款状态。付款成功后，凑狸的订单列表可能还没有更新。"),
                    LessonStep("回到「我的订单」", "用下单前的凑狸账号登录。订单同步后，按商品和付款时间辨认这笔订单。"),
                    LessonStep("点开订单看进度", "查看当前状态和返利说明。若有退款或订单失效，先看这笔订单给出的原因。"),
                ),
                "订单还没有显示怎么办？",
                "确认付款成功、登录账号无误后，稍后再看「我的订单」。暂时没有记录时，无法在凑狸判断该笔返利结果。",
            ),
            GuideLesson(
                "收货后核对结算",
                "了解结算进度、退款和余额流水",
                listOf(
                    LessonStep("收货后查看订单状态", "收到牛奶后，打开对应订单。若仍在等待联盟结算，预估返利还未入账。"),
                    LessonStep("核对余额流水", "从「我的」进入钱包，对照订单和入账记录，核对实际收到的返利。"),
                    LessonStep("留意退款", "结算前退款可能改变实际返利。结算后发生退款，可在余额流水里查看是否有相应扣回。"),
                ),
                "已结算的金额都可以提现吗？",
                "请以钱包中的可提现余额和当前提现条件为准。余额流水用于核对资金变动。",
            ),
        )

    /** 目录页常见问题的顺序（设计稿 lessons.guide）：最常被问的排前面。 */
    val questions = listOf(ORDERS, 1, 2, 0, LEDGER).map(chapters::get)

    private val platforms =
        mapOf(
            "taobao" to
                PlatformGuide(
                    "怎么用券？",
                    "牛奶",
                    listOf(
                        LessonStep("选有券商品", "搜「牛奶」，挑选带优惠券的淘宝或天猫商品。"),
                        LessonStep("核对优惠", "在商品详情查看优惠券金额和券后价。"),
                        LessonStep("确认用券", "到淘宝下单页核对用券门槛、用券结果与实付金额，再下单。"),
                    ),
                    "预估返利也能抵扣吗？",
                    "结账时只看实际生效的优惠。预估返利不能抵扣本次付款，最终金额要等平台结算。",
                ),
            "jd" to
                PlatformGuide(
                    "怎么比较同款？",
                    "耳机",
                    listOf(
                        LessonStep("找同款", "搜「耳机」，先对照标题里的品牌和型号。"),
                        LessonStep("看价格", "在凑狸商品详情查看价格和预估返利。"),
                        LessonStep("核对实付", "到京东下单页，确认所选版本、配件、送货地址和实付金额。"),
                    ),
                    "为什么结账时价格变了？",
                    "先在京东下单页核对型号和数量，再看运费、优惠券和会员优惠，确认结账时的最终金额。",
                ),
            "pdd" to
                PlatformGuide(
                    "怎么看拼单价？",
                    "抽纸",
                    listOf(
                        LessonStep("对照规格", "搜「抽纸」，核对标题里的每包抽数和整箱包数。"),
                        LessonStep("看拼单价", "在凑狸商品详情查看拼单价，有券时查看拼单券后价。"),
                        LessonStep("确认拼单", "到拼多多下单页核对所选规格、用券门槛和实付金额。如有单买选项，再对照单买价。"),
                    ),
                    "单独购买也能用拼单价吗？",
                    "单独购买和拼单的价格可能不同。请以平台下单页显示的价格为准。",
                ),
        )

    fun platform(code: String): PlatformGuide? = platforms[code]
}
