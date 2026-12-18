package com.couli.app.search

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.couli.app.home.AppHome
import com.couli.feature.home.HomeController
import com.couli.feature.home.SearchTopContent
import com.couli.feature.search.SearchResultHeader

/** 身份变化或出栈即撤下。旧页面不能带着上一个账号的内容继续点击。 */
internal class SearchTopHeader(
    home: AppHome,
    private val controller: HomeController,
) : SearchResultHeader {
    private var active by mutableStateOf(true)
    private val detach = home.addIdentityListener { close() }

    @Composable
    override fun Content() {
        if (!active) return
        LaunchedEffect(controller) { controller.loadSearchTop() }
        SearchTopContent(controller)
    }

    override fun close() {
        if (!active) return
        active = false
        detach()
        controller.invalidate()
    }
}
