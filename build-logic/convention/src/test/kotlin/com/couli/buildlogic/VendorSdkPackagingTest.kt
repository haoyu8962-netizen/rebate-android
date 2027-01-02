package com.couli.buildlogic

import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Paths
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TB-APP-AUTH-AND 提交 4b（D10-3793 / D10-3799 / D10-3805）：带 SDK 的 staging 排除 jsengine 一族，打完包再断言 APK 里确实没有。
 * - p01 / p02：排除只在 SDK 启用的 staging 加；debug、release、构建类型缺失、无包、配错（Rejected）一律不加；
 * - p03：排除用的 glob 能盖住 SDK 里那 3 个库、3 种 ABI 的真实路径（java.nio 的 glob 语义，带不带前导斜杠都试），盖不到别的 so；
 * - p04：构建期断言只在 SDK 启用的 staging 注册；spec 里没写禁用文件名就不注册；
 * - p05：断言的文件名判定：任何目录、不分大小写都算命中，别的 so 和非 so 不算；
 * - p08：必须有的条目（安全图片在原路径、V1 签名），缺一项报一项，并说清去哪里改；
 * - p06 / p07：断言读真实的 zip：有命中报出 APK 名和条目；没命中通过；一个 APK 都没有、APK 不存在、不是 zip 都算失败（fail-closed）。
 * 接线（AGP variant API、任务挂在 assemble / package 上）在 VendorSdkWiring.kt，build-logic 单测编不到 AGP，由锁内带 SDK 的 staging 构建确认。
 */
class VendorSdkPackagingTest {
    private val root: File = Files.createTempDirectory("tb-app-auth-packaging").toFile()
    private val spec = BAICHUAN_ANDROID_SDK
    private val verified = VendorPackage.Verified(dir = root, binaries = emptyList(), manifestSha256 = "0".repeat(64))
    private val absent = VendorPackage.Absent("没有配置")
    private val rejected = VendorPackage.Rejected("/sdk", listOf("缺文件 aar/a.aar"))
    private val buildTypes = listOf(CouliBuildTypes.DEBUG, CouliBuildTypes.STAGING, CouliBuildTypes.RELEASE, null)

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun zip(
        name: String,
        vararg entries: String,
    ): File {
        val file = File(root, name)
        ZipOutputStream(file.outputStream()).use { out ->
            entries.forEach { entry ->
                out.putNextEntry(ZipEntry(entry))
                out.write(entry.toByteArray())
                out.closeEntry()
            }
        }
        return file
    }

    @Test
    fun p01_jniExcludeIsAddedOnlyForTheSdkEnabledStaging() {
        assertEquals(listOf("**/libjsengine*.so"), spec.stagingJniExcludes)
        assertEquals(listOf("**/libjsengine*.so"), VendorApkGuard.jniExcludesFor(spec, CouliBuildTypes.STAGING, verified))
        buildTypes.filter { it != CouliBuildTypes.STAGING }.forEach { type ->
            assertEquals("有包时 $type 也不加排除", emptyList<String>(), VendorApkGuard.jniExcludesFor(spec, type, verified))
        }
    }

    @Test
    fun p02_noPackageOrARejectedPackageAddsNoExcludeForAnyBuildType() {
        buildTypes.forEach { type ->
            assertEquals("无包时 $type 不加排除", emptyList<String>(), VendorApkGuard.jniExcludesFor(spec, type, absent))
            assertEquals("配错时 $type 不加排除", emptyList<String>(), VendorApkGuard.jniExcludesFor(spec, type, rejected))
        }
    }

    @Test
    fun p03_theExcludeGlobCoversEveryJsengineLibraryAndNothingElse() {
        val matcher = FileSystems.getDefault().getPathMatcher("glob:" + spec.stagingJniExcludes.single())
        val abis = listOf("armeabi", "armeabi-v7a", "arm64-v8a")
        val jsengine = abis.flatMap { abi -> JSENGINE_LIBS.map { "lib/$abi/$it" } }
        val others = abis.flatMap { abi -> OTHER_LIBS.map { "lib/$abi/$it" } }
        for (path in jsengine) {
            assertTrue("排除要盖住 $path", matcher.matches(Paths.get(path)))
            assertTrue("排除要盖住 /$path", matcher.matches(Paths.get("/$path")))
        }
        for (path in others) {
            assertFalse("不得排除 $path", matcher.matches(Paths.get(path)) || matcher.matches(Paths.get("/$path")))
        }
    }

    @Test
    fun p04_theApkCheckIsRegisteredOnlyForTheSdkEnabledStaging() {
        assertTrue(VendorApkGuard.apkCheckRequired(spec, CouliBuildTypes.STAGING, verified))
        buildTypes.forEach { type ->
            if (type != CouliBuildTypes.STAGING) assertFalse("有包时 $type 不注册", VendorApkGuard.apkCheckRequired(spec, type, verified))
            assertFalse("无包时 $type 不注册", VendorApkGuard.apkCheckRequired(spec, type, absent))
            assertFalse("配错时 $type 不注册", VendorApkGuard.apkCheckRequired(spec, type, rejected))
        }
        val onlyRequired = spec.copy(forbiddenApkFileNames = emptyList())
        assertTrue("只写了必须有的条目也要注册", VendorApkGuard.apkCheckRequired(onlyRequired, CouliBuildTypes.STAGING, verified))
        val nothingForbidden = onlyRequired.copy(stagingJniExcludes = emptyList(), requiredApkEntries = emptyMap())
        assertFalse("什么都没写就不注册", VendorApkGuard.apkCheckRequired(nothingForbidden, CouliBuildTypes.STAGING, verified))
        assertEquals(emptyList<String>(), VendorApkGuard.jniExcludesFor(nothingForbidden, CouliBuildTypes.STAGING, verified))
    }

    @Test
    fun p05_theCheckMatchesJsengineFileNamesAnywhereIgnoringCase() {
        val forbidden = spec.forbiddenApkFileNames
        assertEquals(listOf("libjsengine*.so"), forbidden)
        val hits =
            listOf(
                "lib/armeabi-v7a/libjsengine-api.so",
                "lib/arm64-v8a/libjsengine-loadso.so",
                "lib/armeabi/libjsengine-platform.so",
                "lib/x86_64/libjsengine.so",
                "lib/arm64-v8a/LIBJSENGINE-API.SO",
                "assets/nested/dir/libjsengine-api.so",
                "libjsengine-api.so",
            )
        val misses =
            listOf(
                "lib/arm64-v8a/libv8worker-native.so",
                "lib/arm64-v8a/libosmss3rd-0.0.4.so",
                "lib/arm64-v8a/liblocaljscruntime.so",
                "lib/arm64-v8a/libjsengine-api.so.txt",
                "assets/libjsengine-api.json",
                "lib/arm64-v8a/jsengine-api.so",
                "lib/arm64-v8a/libjsengine-api.so/",
            )
        assertEquals(hits.sorted(), VendorApkGuard.forbiddenEntries(hits + misses, forbidden))
        assertEquals(emptyList<String>(), VendorApkGuard.forbiddenEntries(misses, forbidden))
    }

    @Test
    fun p06_theCheckReadsTheRealZipAndReportsEveryHit() {
        val bad = zip("app-staging.apk", "classes.dex", "lib/armeabi-v7a/libjsengine-api.so", "lib/arm64-v8a/libc++_shared.so")
        val good = zip("app-staging-split.apk", "classes.dex", "lib/arm64-v8a/libv8worker-native.so")
        assertEquals(
            listOf("app-staging.apk 里有不允许的原生库 lib/armeabi-v7a/libjsengine-api.so"),
            VendorApkGuard.apkCheckFailures(listOf(good, bad), spec.forbiddenApkFileNames),
        )
        assertEquals(emptyList<String>(), VendorApkGuard.apkCheckFailures(listOf(good), spec.forbiddenApkFileNames))
    }

    @Test
    fun p07_theCheckFailsClosed() {
        assertEquals(listOf("没有找到要检查的 APK"), VendorApkGuard.apkCheckFailures(emptyList(), spec.forbiddenApkFileNames))
        val missing = File(root, "nowhere.apk")
        assertEquals(listOf("APK 不存在：${missing.path}"), VendorApkGuard.apkCheckFailures(listOf(missing), spec.forbiddenApkFileNames))
        val notZip = File(root, "broken.apk").apply { writeText("not a zip") }
        val threw = runCatching { VendorApkGuard.apkCheckFailures(listOf(notZip), spec.forbiddenApkFileNames) }.exceptionOrNull()
        assertTrue("不是 zip 要抛异常（构建失败），不能当作通过：$threw", threw != null)
    }

    @Test
    fun p08_theSecurityImageAndTheV1SignatureMustBeInTheApk() {
        fun failures(vararg entries: String): List<String> {
            val apk = zip("app-${entries.hashCode()}.apk", "classes.dex", *entries)
            return VendorApkGuard.apkCheckFailures(listOf(apk), spec.forbiddenApkFileNames, spec.requiredApkEntries)
        }
        val image = "res/drawable/yw_1222_baichuan.jpg"
        assertEquals(emptyList<String>(), failures(image, "META-INF/CERT.RSA"))
        assertEquals("按密度放的目录也认", emptyList<String>(), failures("res/drawable-nodpi-v4/yw_1222_baichuan.jpg", "META-INF/COULI.EC"))
        val shortened = failures("res/P_.jpg", "META-INF/CERT.RSA").single()
        assertTrue("图片路径被改短：$shortened", "yw_1222_baichuan" in shortened && "enableResourceOptimizations" in shortened)
        val unsigned = failures(image, "META-INF/MANIFEST.MF", "META-INF/services/x.RSA").single()
        assertTrue("没有 V1 签名：$unsigned", "enableV1Signing" in unsigned)
    }

    private companion object {
        val JSENGINE_LIBS = listOf("libjsengine-api.so", "libjsengine-loadso.so", "libjsengine-platform.so")
        val OTHER_LIBS =
            listOf(
                "libv8worker-native.so",
                "liblocaljscruntime.so",
                "libbcmarsxlog.so",
                "libc++_shared.so",
                "libosmss3rd-0.0.4.so",
                "libosmss3rdc-0.0.1.so",
                "libandroidx.graphics.path.so",
            )
    }
}
