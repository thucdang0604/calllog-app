import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import org.gradle.api.GradleException

plugins {
    id("com.android.application")
    id("kotlin-android")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

val licenseApiBaseUrl = providers.gradleProperty("LICENSE_API_BASE_URL")
    .orElse(providers.environmentVariable("LICENSE_API_BASE_URL"))
    .orElse("https://mylove-2026-sms-admin.web.app/api")
    .get()
    .trimEnd('/')
val customReleaseKeystoreProperty = providers.gradleProperty("CALLLOG_RELEASE_KEYSTORE")
    .orNull
    ?.trim()
    .orEmpty()
val customReleaseCertSha256Property = providers.gradleProperty("CALLLOG_RELEASE_CERT_SHA256")
    .orNull
    ?.trim()
    .orEmpty()
val legacyCompatibleKeystore = customReleaseKeystoreProperty.ifEmpty {
    "${System.getProperty("user.home")}/.android/debug.keystore"
}
val releaseStorePassword = providers.gradleProperty("CALLLOG_RELEASE_STORE_PASSWORD").orElse("android").get()
val releaseKeyAlias = providers.gradleProperty("CALLLOG_RELEASE_KEY_ALIAS").orElse("androiddebugkey").get()
val releaseKeyPassword = providers.gradleProperty("CALLLOG_RELEASE_KEY_PASSWORD").orElse("android").get()

// Expected fingerprints for the production-compatible signing key (see docs/backup-and-device-checks.md).
val expectedDefaultKeystoreFileSha256 = "4B9A925CBD2CD7F18BC67D08D23C3DE025231B364A28A5298384DDA968952EE5"
val expectedDefaultReleaseCertSha256 = "C7746696C1E8513D57BFD4F82C7925FDCD6DB1FBF0BAF30BABC477F6E74BBAA3"

android {
    namespace = "com.example.call_log_manager"
    // ML Kit barcode processing compiles against API 36; min/target remain unchanged.
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
        isCoreLibraryDesugaringEnabled = true
    }

    defaultConfig {
        // TODO: Specify your own unique Application ID (https://developer.android.com/studio/build/application-id.html).
        applicationId = "com.example.call_log_manager"
        // You can update the following values to match your application needs.
        // For more information, see: https://flutter.dev/to/review-gradle-config.
        minSdk = 24
        targetSdk = 34
        versionCode = flutter.versionCode
        versionName = flutter.versionName
        buildConfigField("String", "LICENSE_API_BASE_URL", "\"$licenseApiBaseUrl\"")

        // Chỉ giữ 2 kiến trúc ARM dùng trên thiết bị Android thật (bỏ x86/x86_64 máy ảo PC)
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("releaseCompatible") {
            // Keep the existing sideloaded app updatable; changing this key breaks APK upgrades.
            storeFile = file(legacyCompatibleKeystore)
            storePassword = releaseStorePassword
            keyAlias = releaseKeyAlias
            keyPassword = releaseKeyPassword
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("releaseCompatible")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11
    }
}

flutter {
    source = "../.."
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")

    // CameraX for instant in-app capture without system confirmation dialog
    val cameraxVersion = "1.3.4"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")
    implementation("androidx.appcompat:appcompat:1.6.1")
}

fun normalizeSha256(value: String): String =
    value.replace(":", "").replace(" ", "").trim().uppercase()

fun formatSha256WithColons(hex: String): String =
    hex.chunked(2).joinToString(":")

fun computeFileSha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02X".format(it) }
}

fun computeBytesSha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02X".format(it) }

val verifyReleaseKeystore = tasks.register("verifyReleaseKeystore") {
    group = "verification"
    description = "Verifies the release signing keystore exists and matches the expected SHA-256 fingerprint."

    val keystoreFile = file(legacyCompatibleKeystore)
    val storePass = releaseStorePassword
    val alias = releaseKeyAlias
    val usingDefaultKeystore =
        customReleaseKeystoreProperty.isEmpty() && customReleaseCertSha256Property.isEmpty()
    val expectedCertSha256Raw =
        customReleaseCertSha256Property.ifEmpty { expectedDefaultReleaseCertSha256 }

    doLast {
        if (!keystoreFile.exists() || !keystoreFile.isFile) {
            throw GradleException(
                "Khóa ký release không tồn tại / Release keystore missing: ${keystoreFile.absolutePath}\n" +
                    "Đổi hoặc tạo mới khóa ký sẽ làm hỏng bản quyền gắn ANDROID_ID và chặn nâng cấp APK trên máy khách " +
                    "(changing the signing key breaks ANDROID_ID licenses and APK upgrades).\n" +
                    "Khôi phục đúng tệp keystore đã sao lưu theo docs/backup-and-device-checks.md " +
                    "hoặc truyền -PCALLLOG_RELEASE_KEYSTORE=<path>."
            )
        }

        val expectedCertSha256 = normalizeSha256(expectedCertSha256Raw)
        if (!expectedCertSha256.matches(Regex("^[0-9A-F]{64}$"))) {
            throw GradleException(
                "Giá trị CALLLOG_RELEASE_CERT_SHA256 không hợp lệ / Invalid CALLLOG_RELEASE_CERT_SHA256 " +
                    "(phải là 64 ký tự hex SHA-256, có thể có dấu ':')."
            )
        }

        if (usingDefaultKeystore) {
            val actualFileSha256 = computeFileSha256Hex(keystoreFile)
            if (actualFileSha256 != expectedDefaultKeystoreFileSha256) {
                throw GradleException(
                    "SHA-256 tệp khóa ký mặc định không khớp / Default release keystore file SHA-256 mismatch!\n" +
                        "  Keystore: ${keystoreFile.absolutePath}\n" +
                        "  Expected: $expectedDefaultKeystoreFileSha256\n" +
                        "  Actual:   $actualFileSha256\n" +
                        "Đổi khóa ký sẽ làm hỏng bản quyền gắn ANDROID_ID và lỗi không nâng cấp đè được APK trên máy khách " +
                        "(changing the signing key breaks ANDROID_ID licenses and APK upgrades).\n" +
                        "Hãy khôi phục đúng ~/.android/debug.keystore theo docs/backup-and-device-checks.md " +
                        "hoặc truyền -PCALLLOG_RELEASE_KEYSTORE và -PCALLLOG_RELEASE_CERT_SHA256 nếu chủ động xoay khóa v3."
                )
            }
        }

        val certificate = try {
            val keyStore = KeyStore.getInstance(keystoreFile, storePass.toCharArray())
            keyStore.getCertificate(alias)
        } catch (e: Exception) {
            throw GradleException(
                "Không đọc được chứng chỉ ký từ keystore / Failed to read release signing keystore: " +
                    "${keystoreFile.absolutePath} (alias=$alias): ${e.message}",
                e
            )
        } ?: throw GradleException(
            "Không tìm thấy alias '$alias' trong keystore / Signing key alias '$alias' not found in ${keystoreFile.absolutePath}."
        )

        val actualCertSha256 = computeBytesSha256Hex(certificate.encoded)
        if (actualCertSha256 != expectedCertSha256) {
            throw GradleException(
                "Dấu vân tay SHA-256 chứng chỉ ký release không khớp / Release signing certificate SHA-256 mismatch!\n" +
                    "  Keystore: ${keystoreFile.absolutePath} (alias=$alias)\n" +
                    "  Expected: ${formatSha256WithColons(expectedCertSha256)}\n" +
                    "  Actual:   ${formatSha256WithColons(actualCertSha256)}\n" +
                    "Đổi khóa ký sẽ làm hỏng bản quyền gắn ANDROID_ID và không thể nâng cấp APK hiện có trên máy khách " +
                    "(changing the signing key breaks ANDROID_ID licenses and APK upgrades).\n" +
                    "Khôi phục đúng keystore theo docs/backup-and-device-checks.md hoặc truyền " +
                    "-PCALLLOG_RELEASE_CERT_SHA256=<sha256> nếu thực hiện xoay khóa v3 có kế hoạch."
            )
        }

        logger.lifecycle(
            "verifyReleaseKeystore OK: alias=$alias, certSHA256=${formatSha256WithColons(actualCertSha256)}"
        )
    }
}

val releaseKeystoreGuardedTasks = setOf(
    "validateSigningRelease",
    "packageRelease",
    "packageReleaseBundle",
    "signReleaseBundle",
    "bundleRelease",
    "assembleRelease",
)
tasks.matching { it.name in releaseKeystoreGuardedTasks }.configureEach {
    dependsOn(verifyReleaseKeystore)
}
