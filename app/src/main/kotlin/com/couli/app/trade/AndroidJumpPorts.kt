package com.couli.app.trade

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.net.toUri
import com.couli.app.clipboard.AppClipboard
import com.couli.app.web.BrowserExit
import com.couli.core.clipboard.AndroidSystemClipboard
import com.couli.core.clipboard.ClipboardFingerprint
import com.couli.core.clipboard.ClipboardWriteLedger
import com.couli.core.clipboard.ClipboardWriter
import com.couli.feature.trade.JumpPorts
import com.couli.feature.trade.JumpTypes
import com.couli.generated.AndroidAppPackages

/**
 * 外跳的 Android 实现（03 §4.5、BR-ATTR-27）：
 * - 安装状态只查生成的 [AndroidAppPackages]（apps.json apps.<平台>.android.packages，只收 status=verified 的平台；core:generated 清单的
 *   `<queries>` 由 gen.py 从同一张表生成，不手写）。没有包名的平台（candidate）报 unknown——不臆造包名；有包名时查到 true、查不到 false，
 *   检测出错也按 unknown，不当 false（TODO(N-28) G05）；
 * - scheme：ACTION_VIEW 交给声明了该 scheme 的 App，没有能处理的 App 即失败；
 * - universal_link：只交给非浏览器 App（API 30+ FLAG_ACTIVITY_REQUIRE_NON_BROWSER；更低版本解析到浏览器即按失败），浏览器的落点由 h5 步骤负责；
 * - h5：只交系统浏览器（[BrowserExit]：限定在浏览器包内解析，App Links 认领该域名的其他 App 收不到，APP-04 共性第 9 条）；
 * - copy_tpwd：写系统剪贴板，经 App 写剪贴板的唯一入口 [ClipboardWriter]（写入前先记 hash，剪贴板识别不再提示；03 §4.6，APP-07）。
 *   生产由 AppModule 给 AppClipboard 的写入口；没给时（单测）用一份只在内存里记加盐指纹的写入口。
 */
class AndroidJumpPorts(
    context: Context,
    private val packages: Map<String, List<String>> = AndroidAppPackages.byPlatform,
    writer: ClipboardWriter? = null,
) : JumpPorts {
    private val app = context.applicationContext

    // 没给写入口（单测）：内存里只记本次进程随机盐的指纹（FU-CLIP C3：不留未加盐 hash）
    private val writer: ClipboardWriter =
        writer ?: ClipboardWriter(
            AndroidSystemClipboard(app),
            ClipboardWriteLedger(hash = ClipboardFingerprint(AppClipboard.secureSalt())::hash),
        )
    private val manager: PackageManager = app.packageManager

    override fun installed(platform: String): String {
        val candidates = packages[platform].orEmpty()
        if (candidates.isEmpty()) return UNKNOWN
        return runCatching { if (candidates.any(::present)) "true" else "false" }.getOrDefault(UNKNOWN)
    }

    /** 只有「没有这个包」算没装；其他异常抛给 [installed] 按 unknown（03 §4.5：检测失败报 unknown）。 */
    private fun present(name: String): Boolean =
        try {
            manager.getPackageInfo(name, 0)
            true
        } catch (
            @Suppress("SwallowedException") missing: PackageManager.NameNotFoundException,
        ) {
            false
        }

    @Suppress("ReturnCount") // 地址不合法、只给浏览器、启动三个出口
    override fun launchApp(
        type: String,
        value: String,
    ): Boolean {
        val uri = runCatching { value.toUri() }.getOrNull() ?: return false
        val intent = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (type == JumpTypes.UNIVERSAL_LINK) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                intent.addFlags(Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER)
            } else if (resolvesToBrowser(intent)) {
                return false
            }
        }
        return start(intent)
    }

    override fun openBrowser(url: String): Boolean {
        val intent = BrowserExit.intentFor(manager, url) ?: return false
        return start(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun copy(text: String): Boolean = writer.write(text, CLIP_LABEL)

    private fun resolvesToBrowser(intent: Intent): Boolean {
        val target = manager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName ?: return true
        val browsers =
            manager
                .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER), 0)
                .mapNotNull { it.activityInfo?.packageName }
        return target in browsers
    }

    private fun start(intent: Intent): Boolean =
        try {
            app.startActivity(intent)
            true
        } catch (
            @Suppress("SwallowedException") missing: ActivityNotFoundException,
        ) {
            false
        } catch (
            @Suppress("SwallowedException") denied: SecurityException,
        ) {
            false
        }

    companion object {
        const val UNKNOWN = "unknown"
        private const val CLIP_LABEL = "tpwd"
    }
}
