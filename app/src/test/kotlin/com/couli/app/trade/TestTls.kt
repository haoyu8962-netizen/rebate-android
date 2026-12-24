package com.couli.app.trade

import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** 本机 HTTPS 测试服务的自签证书（只认 img.example.test）：每次用 JDK 自带的 keytool 现做，仓库里不放私钥。 */
internal object TestTls {
    private const val STORE_PASSWORD = "changeit"
    private const val KEYTOOL_SECONDS = 60L

    private val keyStore: KeyStore = create()

    val trust: X509TrustManager =
        TrustManagerFactory
            .getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(keyStore) }
            .trustManagers
            .filterIsInstance<X509TrustManager>()
            .first()

    val server: SSLContext =
        SSLContext.getInstance("TLS").apply {
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            keys.init(keyStore, STORE_PASSWORD.toCharArray())
            init(keys.keyManagers, null, null)
        }

    val client: SSLContext = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }

    private fun create(): KeyStore {
        val directory = Files.createTempDirectory("couli-test-tls").toFile()
        try {
            val file = File(directory, "server.p12")
            val keytool = File(System.getProperty("java.home"), "bin/keytool").path
            val options =
                "-genkeypair -alias server -keyalg EC -groupname secp256r1 -validity 2 -dname CN=img.example.test " +
                    "-ext san=dns:img.example.test -storetype PKCS12 -storepass $STORE_PASSWORD -keypass $STORE_PASSWORD"
            val process =
                ProcessBuilder(listOf(keytool) + options.split(' ') + listOf("-keystore", file.path))
                    .redirectErrorStream(true)
                    .redirectOutput(File(directory, "keytool.log"))
                    .start()
            check(process.waitFor(KEYTOOL_SECONDS, TimeUnit.SECONDS) && process.exitValue() == 0) { "keytool failed" }
            return KeyStore.getInstance("PKCS12").apply {
                file.inputStream().use { load(it, STORE_PASSWORD.toCharArray()) }
                // 信任根只从证书条目取，私钥条目不算
                setCertificateEntry("root", getCertificate("server"))
            }
        } finally {
            directory.deleteRecursively()
        }
    }
}
