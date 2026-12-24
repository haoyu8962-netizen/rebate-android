package com.couli.app.shell

import com.couli.core.router.RouteParams
import com.couli.generated.Routes
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 首启弹窗与二次说明的四个链接各自打开自己的那份文档；《个人信息收集清单》不再落到隐私政策。 */
class PrivacyPromptLinksTest {
    @Test
    fun everyLinkOpensItsOwnDocument() {
        assertEquals(
            listOf("privacy", "agreement", "collect_list", "sdk_list"),
            AgreementLink.entries.map { it.type },
        )
        val spec = checkNotNull(Routes.spec(AGREEMENT_ROUTE))
        AgreementLink.entries.forEach { link ->
            assertTrue("${link.name} 的 type 在路由契约里", RouteParams.isValid(spec, JsonObject(mapOf("type" to JsonPrimitive(link.type)))))
        }
    }
}
