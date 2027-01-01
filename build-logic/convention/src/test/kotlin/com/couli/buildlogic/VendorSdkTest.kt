package com.couli.buildlogic

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TB-APP-AUTH-AND 提交 1（D10-3709 / D10-3711 / D10-3717）：供应商 SDK 注入的判定。
 * - 无包 → off，三个构建类型都编桩；
 * - 配了目录但缺文件、摘要不对、多出清单外的文件、清单还是 pending → 失败（不退回桩），报出是哪个文件；
 * - 有包并通过校验 → 只有 staging 是 on，debug、release 都是 off。
 */
class VendorSdkTest {
    private val root: File = Files.createTempDirectory("tb-app-auth-vendor").toFile()
    private val spec = BAICHUAN_ANDROID_SDK
    private val home = "/home/builder"

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun write(
        relative: String,
        bytes: ByteArray,
    ): File =
        File(root, relative).apply {
            parentFile.mkdirs()
            writeBytes(bytes)
        }

    /** 在临时 SDK 目录放两个 aar 和一张图，返回对得上的清单。 */
    private fun packageWithManifest(): String {
        val a = write("sdk/aar/alibcad-5.0.2.6.aar", "aar-a".toByteArray())
        val b = write("sdk/aar/cpp_shared-0.0.3.aar", "aar-b".toByteArray())
        write("sdk/res/drawable/yw_1222_baichuan.jpg", "jpg".toByteArray())
        return listOf(
            "# 注释行",
            "${VendorSdk.sha256(a)}  aar/alibcad-5.0.2.6.aar",
            "",
            "${VendorSdk.sha256(b)}  aar/cpp_shared-0.0.3.aar",
        ).joinToString("\n")
    }

    private fun sdkDir() = File(root, "sdk").path

    private fun rejected(pkg: VendorPackage): VendorPackage.Rejected {
        assertTrue("应当失败：$pkg", pkg is VendorPackage.Rejected)
        return pkg as VendorPackage.Rejected
    }

    @Test
    fun locateTakesLocalPropertiesFirstThenEnvironmentAndTreatsBlankAsUnset() {
        assertEquals("/a", VendorSdk.locate("/a", "/b"))
        assertEquals("/b", VendorSdk.locate("  ", "/b"))
        assertEquals("/b", VendorSdk.locate(null, "/b"))
        assertNull(VendorSdk.locate(null, null))
        assertNull(VendorSdk.locate("", " "))
    }

    @Test
    fun noPackageIsOffForEveryBuildType() {
        val pkg = VendorSdk.inspect(spec, configuredDir = null, manifestText = packageWithManifest(), home = home)
        assertTrue(pkg is VendorPackage.Absent)
        listOf(CouliBuildTypes.DEBUG, CouliBuildTypes.STAGING, CouliBuildTypes.RELEASE).forEach {
            assertFalse("无包时 $it 不得启用", VendorSdk.enabledFor(it, pkg))
        }
        val line = VendorSdk.statusLine(spec, pkg)
        assertTrue(line, line.startsWith("COULI baichuan sdk: off ("))
        assertTrue("off 要写原因（哪两个键都没配）", line.contains(spec.dirProperty) && line.contains(spec.dirEnvironment))
    }

    @Test
    fun verifiedPackageIsOnOnlyForStaging() {
        val manifest = packageWithManifest()
        val pkg = VendorSdk.inspect(spec, configuredDir = sdkDir(), manifestText = manifest, home = home)
        assertTrue("应当通过：$pkg", pkg is VendorPackage.Verified)
        assertTrue(VendorSdk.enabledFor(CouliBuildTypes.STAGING, pkg))
        assertFalse(VendorSdk.enabledFor(CouliBuildTypes.DEBUG, pkg))
        assertFalse(VendorSdk.enabledFor(CouliBuildTypes.RELEASE, pkg))
        assertFalse(VendorSdk.enabledFor(null, pkg))
        val verified = pkg as VendorPackage.Verified
        assertEquals(
            "只有清单里的 aar 进 stagingImplementation（资源不算）",
            listOf("aar/alibcad-5.0.2.6.aar", "aar/cpp_shared-0.0.3.aar"),
            verified.binaries.map { it.relativeTo(File(sdkDir())).invariantSeparatorsPath },
        )
        val shortDigest = VendorSdk.sha256(manifest.toByteArray()).take(12)
        assertEquals("COULI baichuan sdk: on (5.0.2.6, manifest $shortDigest; 只用于 staging)", VendorSdk.statusLine(spec, pkg))
    }

    @Test
    fun homeRelativeDirectoryIsExpanded() {
        val manifest = packageWithManifest()
        val pkg = VendorSdk.inspect(spec, configuredDir = "~/sdk", manifestText = manifest, home = root.path)
        assertTrue("~/ 按 home 展开：$pkg", pkg is VendorPackage.Verified)
        assertEquals("/x/y", VendorSdk.expandHome("/x/y", home))
        assertEquals("$home/y", VendorSdk.expandHome("~/y", home))
    }

    @Test
    fun configuredDirectoryThatDoesNotExistFails() {
        val manifest = packageWithManifest()
        val pkg = rejected(VendorSdk.inspect(spec, configuredDir = File(root, "nowhere").path, manifestText = manifest, home = home))
        assertTrue(pkg.problems.toString(), pkg.problems.single().contains("不存在"))
    }

    @Test
    fun missingFileFailsAndNamesIt() {
        val manifest = packageWithManifest()
        File(root, "sdk/aar/cpp_shared-0.0.3.aar").delete()
        val pkg = rejected(VendorSdk.inspect(spec, configuredDir = sdkDir(), manifestText = manifest, home = home))
        assertEquals(listOf("缺文件 aar/cpp_shared-0.0.3.aar"), pkg.problems)
    }

    @Test
    fun digestMismatchFailsAndNamesIt() {
        val manifest = packageWithManifest()
        write("sdk/aar/alibcad-5.0.2.6.aar", "tampered".toByteArray())
        val pkg = rejected(VendorSdk.inspect(spec, configuredDir = sdkDir(), manifestText = manifest, home = home))
        assertEquals(listOf("aar/alibcad-5.0.2.6.aar 的 SHA-256 和清单不符"), pkg.problems)
    }

    @Test
    fun unlistedBinaryInTheAarDirectoryFails() {
        val manifest = packageWithManifest()
        write("sdk/aar/alibctriver_live-5.0.2.6.aar", "live".toByteArray())
        val pkg = rejected(VendorSdk.inspect(spec, configuredDir = sdkDir(), manifestText = manifest, home = home))
        assertEquals(listOf("清单外的文件 aar/alibctriver_live-5.0.2.6.aar"), pkg.problems)
    }

    @Test
    fun pendingDigestFailsEvenWhenFilesArePresent() {
        packageWithManifest()
        val manifest = "pending  aar/alibcad-5.0.2.6.aar\npending  aar/cpp_shared-0.0.3.aar\n"
        val pkg = rejected(VendorSdk.inspect(spec, configuredDir = sdkDir(), manifestText = manifest, home = home))
        assertEquals(2, pkg.problems.size)
        assertTrue(pkg.problems.toString(), pkg.problems.all { it.contains("pending") })
    }

    @Test
    fun missingOrMalformedManifestFails() {
        packageWithManifest()
        assertEquals(listOf("仓库里缺清单文件"), rejected(VendorSdk.verify(File(sdkDir()), null)).problems)
        assertEquals(listOf("清单里没有任何文件"), rejected(VendorSdk.verify(File(sdkDir()), "# 只有注释\n")).problems)
        val bad = VendorSdk.parseManifest("abc  aar/x.aar\n${"0".repeat(64)}  ../x.aar\n${"0".repeat(64)}  /abs.aar\nonlydigest\n")
        assertTrue(bad.entries.isEmpty())
        assertEquals(4, bad.problems.size)
    }

    @Test
    fun aPackageInsideTheRepositoryIsRejectedEvenWhenEveryDigestMatches() {
        val manifest = packageWithManifest()
        val pkg = rejected(VendorSdk.inspect(spec, sdkDir(), manifest, home, repoRoot = root))
        assertEquals(listOf("SDK 目录在仓库里，必须放在仓库外面"), pkg.problems)
        val sibling = File(root, "repo").apply { mkdirs() }
        assertTrue("放在仓库外面照常通过", VendorSdk.inspect(spec, sdkDir(), manifest, home, repoRoot = sibling) is VendorPackage.Verified)
    }

    @Test
    fun aLinkThatLeadsBackIntoTheRepositoryIsRejected() {
        val manifest = packageWithManifest()
        val repo = File(root, "repo").apply { mkdirs() }
        File(root, "sdk").renameTo(File(repo, "hidden"))
        Files.createSymbolicLink(File(root, "linked").toPath(), File(repo, "hidden").toPath())
        val whole = rejected(VendorSdk.inspect(spec, File(root, "linked").path, manifest, home, repoRoot = repo))
        assertEquals(listOf("SDK 目录在仓库里，必须放在仓库外面"), whole.problems)
        val outside = File(root, "outside").apply { mkdirs() }
        Files.createSymbolicLink(File(outside, "aar").toPath(), File(repo, "hidden/aar").toPath())
        val parts = rejected(VendorSdk.inspect(spec, outside.path, manifest, home, repoRoot = repo))
        assertEquals(2, parts.problems.size)
        assertTrue(parts.problems.toString(), parts.problems.all { it.contains("指回了仓库里") })
    }

    @Test
    fun pointingAtTheAarDirectoryInsteadOfTheVersionDirectoryGetsAHint() {
        val manifest = packageWithManifest()
        val pkg = rejected(VendorSdk.inspect(spec, configuredDir = File(root, "sdk/aar").path, manifestText = manifest, home = home))
        assertEquals(3, pkg.problems.size)
        assertTrue(pkg.problems.toString(), pkg.problems.last().contains("上一级"))
    }

    @Test
    fun failureMessageListsEveryProblemAndHowToFallBackToTheStub() {
        val message = VendorSdk.failureMessage(spec, VendorPackage.Rejected("/sdk", listOf("缺文件 aar/a.aar", "aar/b.aar 的 SHA-256 和清单不符")))
        assertTrue(message, message.contains("/sdk") && message.contains(spec.manifestPath))
        assertTrue(message, message.contains("缺文件 aar/a.aar") && message.contains("aar/b.aar 的 SHA-256 和清单不符"))
        assertTrue(message, message.contains(spec.dirProperty) && message.contains(spec.dirEnvironment))
    }

    /** 仓库里的清单：计划 §1.1 的 13 个 aar，不含 triver_live；摘要等锁内实算前都是 pending（配了目录就失败）。 */
    @Test
    fun repositoryManifestListsTheThirteenAarsAndNoTriverLive() {
        val repo =
            generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
                .first { File(it, "contract.lock").isFile }
        val parsed = VendorSdk.parseManifest(File(repo, spec.manifestPath).readText())
        val named =
            Regex("(aar/[A-Za-z0-9_.-]+\\.aar)")
                .findAll(File(repo, spec.manifestPath).readLines().filterNot { it.startsWith("#") }.joinToString("\n"))
                .map { it.value }
                .toList()
        assertEquals(13, named.size)
        assertEquals(13, (parsed.entries.map { it.path } + parsed.problems).size)
        assertTrue(named.all { it.startsWith("aar/") && it.endsWith(".aar") })
        assertFalse(named.any { it.contains("triver_live") })
        assertTrue(named.contains("aar/alibcextend-5.0.2.6.aar") && named.contains("aar/osmss3rd-core-android-0.0.1.aar"))
    }
}
