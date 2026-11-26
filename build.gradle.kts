import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
}

// Bundles the freshly built Client APK into Admin app assets so Admin can distribute it offline,
// and exports both verified APKs into Device-Connect/distribution/.
tasks.register("syncClientApkToAdminAssets") {
    dependsOn(":client-app:assembleDebug")
    doLast {
        val clientApk = file("client-app/build/outputs/apk/debug/client-app-debug.apk")
        require(clientApk.exists()) { "Client APK not found at ${clientApk.absolutePath}" }

        val assetsDir = file("admin-app/src/main/assets/distribution")
        assetsDir.mkdirs()
        val bundledApk = File(assetsDir, "Device-Connect-Client.apk")
        clientApk.copyTo(bundledApk, overwrite = true)

        val distDir = file("distribution")
        distDir.mkdirs()
        clientApk.copyTo(File(distDir, "Device-Connect-Client.apk"), overwrite = true)

        val digest = MessageDigest.getInstance("SHA-256")
        bundledApk.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
        val metaJson = """
            {
              "appName": "Device Connect Client",
              "packageName": "com.deviceconnect.client",
              "versionName": "2.1.0",
              "versionCode": 3,
              "fileName": "Device-Connect-Client.apk",
              "sizeBytes": ${bundledApk.length()},
              "sha256": "$sha256",
              "buildType": "debug",
              "builtAt": ${System.currentTimeMillis()}
            }
        """.trimIndent()
        File(assetsDir, "client-apk-meta.json").writeText(metaJson)
        File(distDir, "client-apk-meta.json").writeText(metaJson)
        println("Bundled Client APK (${bundledApk.length()} bytes, sha256=${sha256.take(12)}...) into admin-app assets and distribution/")
    }
}

tasks.register("packageDistributionApks") {
    dependsOn("syncClientApkToAdminAssets")
    finalizedBy(":admin-app:assembleDebug")
    doLast {
        println("Client APK synced. Proceeding to assemble Device-Connect-Admin.apk...")
    }
}
