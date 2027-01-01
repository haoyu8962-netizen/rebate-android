package com.couli.app.home

/** B4 暂用的界面文案。金额、平台可用性、活动比例均不由此处提供。 */
internal object RebateCopy {
    const val HOME = "平台返利"
    const val GUIDE = "新手指南"
    const val CHECK = "查返利"
    const val SHOP = "查商品返利"
    const val BACK = "返回"
    const val CLEAR = "清空输入"
    const val MORE = "帮助中心"
    const val CHECK_NOTE = "复制商品链接或口令来查"
    const val PASTE = "粘贴"
    const val SOURCE = "商品链接或口令"
    const val PASTE_HERE = "粘贴商品链接或口令"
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

    const val INPUT = "多条链接可用空格或换行分开"
    const val PROGRESS = "正在查询"
    const val AGAIN = "重新查询"
    const val DETAIL = "查看商品与购买方式"
    const val BY_NAME = "按商品名搜索"
    const val HOW_TO_READ = "怎么看优惠券和预估返利？"
    const val SHOW_SOURCE = "查看原文并修改"
    const val FIX = "修改"
    const val CONFIRM = "确定"
    const val CANCEL = "取消"
    const val PICK_ONE = "选一件查看返利和购买方式"
    const val DUPLICATE = "重复，已合并"
    const val UNKNOWN = "无法识别"
    const val CHECK_TITLE = "这件能返多少？"
    const val GUIDE_TITLE = "第一次用凑狸？"
    const val GUIDE_NOTE = "从复制商品链接到查看返利"

    fun resultNumber(index: Int) = "第 $index 条"

    fun cardIndex(
        position: Int,
        size: Int,
    ) = "第 $position 张，共 $size 张"
}

/** 查返利页核对多条时按条数、条号拼的字。 */
internal object RebateEntryCopy {
    fun submitted(count: Int) = "已提交 $count 条"

    fun found(count: Int) = "识别到 $count 件商品"

    fun entryState(
        number: Int,
        state: String,
    ) = "${RebateCopy.resultNumber(number)} · $state"

    fun fixTitle(number: Int) = "${RebateCopy.FIX}${RebateCopy.resultNumber(number)}"
}
