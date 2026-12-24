package com.couli.feature.wallet

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow

/**
 * 有输入框的页面用它取控制器状态，不用 `collectAsStateWithLifecycle`。
 *
 * 字符串版 `BasicTextField` 要求业务值尽快回到 value：回写晚一拍，旧值会被写回去，按键互相覆盖（输入 12.34 只剩 4）。`Main.immediate` 让主线程上的改动
 * 不再排队等下一次派发，下一次重组用的就是新值。整页都用它取，金额与估算、收款方式与字段是同一份（提交阶段、限流等另有来源，仍可能晚一拍）。
 *
 * 钱包不用 `CouliBasicTextField`：它自己拿着正在编辑的文字，控制器拒收时屏幕会短暂停在没收下的内容上。这里每次重画显示的都是控制器收下的内容。
 */
@Composable
internal fun <S> StateFlow<S>.liveValue(): S = collectAsState(context = Dispatchers.Main.immediate).value
