package com.couli.app.home

/** B4 暂用的界面文案。金额、平台可用性、活动比例均不由此处提供。 */
internal object RebateCopy {
    const val HOME_ACCENT = "先查返利"
    const val HOME = "购物，$HOME_ACCENT"
    const val GUIDE = "新手指南"
    const val CHECK = "查返利"
    const val ORDERS = "我的订单"
    const val SHOP = "查商品返利"
    const val BACK = "返回"
    const val CLEAR = "清空输入"
    const val MORE = "帮助中心"
    const val CHECK_NOTE = "复制商品链接或口令来查"
    const val PASTE = "粘贴"
    const val EMPTY_CLIP = "未读到内容，请复制商品链接后再试"
    const val SOURCE = "商品链接或口令"
    const val LESSON_TITLE = "怎么查返利？"
    const val PLATFORM_LINK = "商品链接"
    const val GUIDE_INTRO = "第一单，怎么拿返利？"
    const val GUIDE_SAMPLE = "以买牛奶为例，从找商品讲到核对到账。"
    const val START = "开始第 1 课"
    const val REVIEW = "复习第 1 课"
    const val CONTENTS = "课程目录"
    const val FAQ = "常见问题"
    const val TUTORIALS = "按平台看教程"
    const val DISCOUNT = "预估返利可以直接抵扣吗？"
    const val DISCOUNT_ANSWER = "结账时只扣除实际生效的优惠。返利要等平台结算后再到钱包核对。"
    const val PRICE_Q = "付款金额怎么和券后价不同？"
    const val PRICE_A = "核对所选规格、用券门槛和运费。会员价或其他折扣也可能影响实付金额。"
    const val ORDER_Q = "订单还没显示怎么办？"
    const val ORDER_A = "先到购物平台确认付款成功，再到凑狸「订单」切换到自购，清除筛选后稍后再看。"
    val lessons =
        listOf("搜名称，或粘贴已有的商品链接", "付款看券后价，返利看结算结果", "从凑狸跳转，在购物平台付款", "区分平台已付款和凑狸已同步", "看懂结算进度和退款影响")

    fun progress(count: Int) = "已查看 $count / ${chapters.size} 课"

    const val COLLAPSE = "收起"
    const val EXPAND = "展开"
    val stepTitles = listOf("复制商品信息", "核对返利", "去平台下单")
    val chapters =
        listOf(
            "在凑狸找商品" to "在首页搜「牛奶」，或从购物平台的分享菜单复制商品链接，回到凑狸点「查返利」。如果链接无法识别，可以改用商品名搜索。",
            "看懂优惠券和预估返利" to "券后价是用券后的商品价格。预估返利要等订单结算，不会在付款时直接抵扣。换规格时，记得再看一次价格和返利。",
            "从凑狸去平台下单" to "在商品详情核对店铺和规格，从凑狸前往购物平台。遇到授权提示，先看清用途。领券后在平台确认付款金额并下单。",
            "付款后查看订单" to "在凑狸的「订单」查看已同步的订单。刚付款时可能还没同步，先到购物平台核对付款状态，稍后再看。无需重复下单。",
            "收货后核对结算" to "确认收货后，打开订单详情查看结算进度。平台结算后再到钱包核对入账。退款或取消订单可能影响返利金额。",
        )
    const val LESSON = "购物教程"
    const val INPUT = "粘贴商品链接或口令，多条可换行"
    const val PROGRESS = "正在查询"
    const val AGAIN = "重新查询"
    const val DETAIL = "查看商品"
    const val CHECK_TITLE = "这件能返多少？"
    const val MANUAL = "手动输入链接"
    const val ORDER_TITLE = "买过的商品，返了多少？"
    const val ORDER_NOTE = "查看已同步的订单和结算进度"
    const val GUIDE_TITLE = "第一次用凑狸？"
    const val GUIDE_NOTE = "从复制商品链接到查看返利"
    const val FAILED = "未能获取商品，请检查链接后重试"
    const val LOOKUP_HELP = "在商品页点分享，复制链接或口令。粘贴后点「查返利」。"
    const val RESULT_HELP = "有多件商品时，请逐件核对商品和规格。修改输入后需要重新查询。"
    const val ORDER_HELP = "从凑狸的商品详情前往平台下单。下单后，在「订单」查看同步和结算进度。"

    fun resultNumber(index: Int) = "第 $index 条"

    fun cardIndex(
        position: Int,
        size: Int,
    ) = "第 $position 张，共 $size 张"

    fun summary(
        count: Int,
        returned: Int,
        duplicates: Int,
    ) = buildString {
        append("已查 $count 条，返回 $returned 条")
        if (duplicates > 0) append("，已合并 $duplicates 条重复内容")
    }

    fun steps(shop: String?) =
        when (shop) {
            "taobao" -> {
                listOf(
                    "打开淘宝商品页，点分享，复制商品链接或淘口令。",
                    "回到凑狸粘贴查询，核对店铺、商品和优惠券。",
                    "从凑狸商品详情前往淘宝，按页面提示领券，再确认规格并下单。",
                )
            }

            "jd" -> {
                listOf(
                    "在京东选好型号和规格，从分享菜单复制商品链接。",
                    "回到凑狸查询，核对型号、店铺和预估返利。",
                    "从凑狸商品详情前往京东，核对所选规格和结算金额后下单。",
                )
            }

            "pdd" -> {
                listOf(
                    "在拼多多商品页点分享，选择复制链接。",
                    "回到凑狸查询，确认商品名称、拼单价格和返利。",
                    "从凑狸商品详情前往拼多多，按平台提示完成拼单，再到订单页看进度。",
                )
            }

            else -> {
                listOf(LOOKUP_HELP, RESULT_HELP, ORDER_HELP)
            }
        }
}
