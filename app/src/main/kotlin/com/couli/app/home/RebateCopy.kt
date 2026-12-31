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
    const val PLATFORM_LINK = "商品链接"
    const val GUIDE_INTRO = "第一单，怎么拿返利？"
    const val GUIDE_DONE = "全部课程已读完"
    const val GUIDE_SAMPLE = "用一箱牛奶，讲清从搜索到结算的每一步。"
    const val START = "开始第 1 课"
    const val REVIEW = "从头复习"
    const val CONTENTS = "课程目录"
    const val FAQ = "常见问题"
    const val TUTORIALS = "按平台看教程"
    const val MORE_QUESTIONS = "更多问题"
    const val READ = "已读"
    const val UNREAD = "未读"
    const val RECENT = "上次阅读"
    const val NEXT = "下一课"
    const val MARK_NEXT = "标为已读，下一课"
    const val MARK_FINISH = "标为已读，返回目录"
    const val TO_CONTENTS = "返回目录"
    const val COLLAPSE = "收起"
    const val EXPAND = "展开"
    const val EXAMPLE = "搜索示例"
    const val EXAMPLE_TITLE = "全脂纯牛奶 250 ml × 24 盒 整箱装 早餐奶 学生奶"
    const val EXAMPLE_NOTE = "看清每盒容量和整箱数量"
    const val SEE_ORDERS = "查看我的订单"
    const val ORDERS_PATH = "回到首页，点底部「订单」，查看自己的订单。"
    const val SEE_LEDGER = "查看余额流水"
    const val LEDGER_PATH = "回到首页，从「我的」进入钱包，核对余额流水。"

    fun progress(count: Int) = "已读 $count / ${RebateLessons.chapters.size} 课"

    fun resume(number: Int) = "继续第 $number 课"

    fun chapterTitle(number: Int) = "$GUIDE · 第 $number 课"

    fun trySearch(query: String) = "试搜「$query」"

    fun searchPath(query: String) = "回到首页，在搜索框输入「$query」。"

    /** 平台教程的大标题，平台名单独着色，所以分成前后两段。 */
    const val SHOP_TITLE_START = "在"
    const val SHOP_TITLE_END = "查返利"

    fun checkShop(name: String) = "查${name}返利"

    fun shopNote(
        shop: String,
        name: String,
    ) = "在凑狸粘贴${name}商品链接${if (shop == "taobao") "或淘口令" else ""}，查看这件商品的预估返利。"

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
}
