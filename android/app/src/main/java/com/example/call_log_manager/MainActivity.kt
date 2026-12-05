package com.example.call_log_manager

import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.provider.Telephony
import android.util.Log
import androidx.core.content.FileProvider
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity: FlutterActivity() {
    private lateinit var eventChannel: MethodChannel
    private val updateVerifyExecutor = Executors.newSingleThreadExecutor()

    companion object {
        const val EXTRA_POPUP_SHORTCUT = "popup_shortcut"
        const val PREFS_POPUP_SHORTCUT = "popup_shortcut_nav"
        const val KEY_PENDING_POPUP_SHORTCUT = "pending"
        private const val TAG = "MainActivity"
        private val SHA256_HEX_REGEX = Regex("^[0-9a-f]{64}$")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleSharedBillIntent(intent)
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        eventChannel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "call_log_manager_events")

        MethodChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            "call_log_manager_updates"
        ).setMethodCallHandler { call, result ->
            when (call.method) {
                "getAppVersion" -> {
                    try {
                        result.success(packageManager.getPackageInfo(packageName, 0).versionName)
                    } catch (error: Exception) {
                        result.error("VERSION_READ_FAILED", error.message, null)
                    }
                }
                "getUpdateApkPath" -> {
                    val version = call.argument<String>("version")
                        ?.filter { it.isLetterOrDigit() || it == '.' || it == '_' }
                        .orEmpty()
                    if (version.isBlank()) {
                        result.error("INVALID_UPDATE_VERSION", "Phiên bản không hợp lệ.", null)
                    } else {
                        val updateDirectory = File(cacheDir, "updates")
                        if (!updateDirectory.exists() && !updateDirectory.mkdirs()) {
                            result.error("UPDATE_CACHE_FAILED", "Không tạo được thư mục tải.", null)
                        } else {
                            result.success(File(updateDirectory, "calllog-$version.apk").absolutePath)
                        }
                    }
                }
                "canInstallApk" -> {
                    result.success(
                        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                            packageManager.canRequestPackageInstalls()
                    )
                }
                "installUpdateApk" -> {
                    val rawPath = when (val args = call.arguments) {
                        is String -> args
                        else -> call.argument<String>("filePath")?.takeIf { it.isNotBlank() }
                            ?: call.argument<String>("path")?.takeIf { it.isNotBlank() }
                    }
                    if (rawPath.isNullOrBlank()) {
                        result.error("APK_INSTALL_FAILED", "Thiếu đường dẫn APK.", null)
                        return@setMethodCallHandler
                    }
                    val expectedSha256 = if (call.arguments is Map<*, *>) {
                        call.argument<String>("expectedSha256")?.trim().orEmpty()
                    } else {
                        ""
                    }

                    updateVerifyExecutor.execute {
                        try {
                            val apkFile = verifyUpdateApk(rawPath, expectedSha256)
                            runOnUiThread {
                                if (isFinishing || isDestroyed) {
                                    result.success(false)
                                    return@runOnUiThread
                                }
                                try {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                                        !packageManager.canRequestPackageInstalls()
                                    ) {
                                        startActivity(
                                            Intent(
                                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                                Uri.parse("package:$packageName")
                                            )
                                        )
                                        result.success(false)
                                        return@runOnUiThread
                                    }

                                    val apkUri = FileProvider.getUriForFile(
                                        this,
                                        "$packageName.timemark.fileprovider",
                                        apkFile
                                    )
                                    startActivity(
                                        Intent(Intent.ACTION_VIEW).apply {
                                            setDataAndType(apkUri, "application/vnd.android.package-archive")
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                    )
                                    result.success(true)
                                } catch (error: Exception) {
                                    result.error("APK_INSTALL_FAILED", error.message, null)
                                }
                            }
                        } catch (error: Exception) {
                            runOnUiThread {
                                result.error("APK_INSTALL_FAILED", error.message, null)
                            }
                        }
                    }
                }
                else -> result.notImplemented()
            }
        }
        
        // Đăng ký custom plugin
        flutterEngine.plugins.add(CallLogManagerPlugin())
        dispatchTimeMarkRequest(intent)
        dispatchPopupShortcut(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dispatchTimeMarkRequest(intent)
        dispatchPopupShortcut(intent)
        handleSharedBillIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        val prefs = getSharedPreferences("fake_sms_role", MODE_PRIVATE)
        if (!prefs.getBoolean("restore_required", false)) return

        val stillDefault = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_SMS) == true
        } else {
            packageName == Telephony.Sms.getDefaultSmsPackage(this)
        }
        if (stillDefault) {
            startActivity(Intent(this, FakeSmsRoleActivity::class.java).apply {
                putExtra(FakeSmsRoleActivity.EXTRA_RESTORE_ONLY, true)
            })
        } else {
            prefs.edit().putBoolean("restore_required", false).apply()
        }
    }

    private fun verifyUpdateApk(rawPath: String, rawExpectedSha256: String): File {
        val updateDirectory = File(cacheDir, "updates").canonicalFile
        val apkFile = File(rawPath).canonicalFile
        if (!apkFile.path.startsWith(updateDirectory.path + File.separator) ||
            !apkFile.name.lowercase(Locale.ROOT).endsWith(".apk") ||
            !apkFile.isFile ||
            apkFile.length() <= 0L
        ) {
            throw IllegalArgumentException("Tệp APK cập nhật không hợp lệ.")
        }

        if (rawExpectedSha256.isNotBlank()) {
            val normalizedExpected = rawExpectedSha256
                .trim()
                .removePrefix("sha256:")
                .removePrefix("SHA256:")
                .lowercase(Locale.ROOT)
            if (!SHA256_HEX_REGEX.matches(normalizedExpected)) {
                throw SecurityException("Mã kiểm tra SHA-256 của bản cập nhật không hợp lệ.")
            }
            val actualFileSha256 = sha256FileHex(apkFile)
            if (!MessageDigest.isEqual(
                    actualFileSha256.toByteArray(Charsets.US_ASCII),
                    normalizedExpected.toByteArray(Charsets.US_ASCII)
                )
            ) {
                throw SecurityException("Mã kiểm tra SHA-256 của tệp APK không khớp.")
            }
        }

        val archiveInfo = getArchivePackageInfoWithSigners(apkFile.path)
            ?: throw SecurityException("Không đọc được thông tin gói APK cập nhật.")
        if (archiveInfo.packageName != this.packageName) {
            throw SecurityException("Tên gói APK cập nhật không khớp với ứng dụng đang cài.")
        }

        val installedInfo = getInstalledPackageInfoWithSigners()
        val archiveVersionCode = getVersionCodeCompat(archiveInfo)
        val currentVersionCode = getVersionCodeCompat(installedInfo)
        if (archiveVersionCode <= currentVersionCode) {
            throw SecurityException("Phiên bản APK cập nhật không mới hơn phiên bản hiện tại.")
        }

        val archiveSigners = extractSignerSha256Set(archiveInfo)
        val installedSigners = extractSignerSha256Set(installedInfo)
        if (archiveSigners.isEmpty() || installedSigners.isEmpty() || archiveSigners != installedSigners) {
            throw SecurityException("Chứng chỉ ký APK không khớp với ứng dụng hiện tại.")
        }

        return apkFile
    }

    private fun getVersionCodeCompat(info: PackageInfo): Long {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
    }

    private fun getArchivePackageInfoWithSigners(apkPath: String): PackageInfo? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val info = packageManager.getPackageArchiveInfo(
                apkPath,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
            if (info != null && extractSignerSha256Set(info).isNotEmpty()) return info
            @Suppress("DEPRECATION")
            return packageManager.getPackageArchiveInfo(
                apkPath,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNATURES.toLong())
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            val info = packageManager.getPackageArchiveInfo(
                apkPath,
                PackageManager.GET_SIGNING_CERTIFICATES
            )
            if (info != null && extractSignerSha256Set(info).isNotEmpty()) return info
        }
        @Suppress("DEPRECATION")
        return packageManager.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES)
    }

    private fun getInstalledPackageInfoWithSigners(): PackageInfo {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val info = packageManager.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
            if (extractSignerSha256Set(info).isNotEmpty()) return info
            @Suppress("DEPRECATION")
            return packageManager.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNATURES.toLong())
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            val info = packageManager.getPackageInfo(
                packageName,
                PackageManager.GET_SIGNING_CERTIFICATES
            )
            if (extractSignerSha256Set(info).isNotEmpty()) return info
        }
        @Suppress("DEPRECATION")
        return packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
    }

    private fun extractSignerSha256Set(info: PackageInfo): Set<String> {
        val digests = HashSet<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
            if (signingInfo != null) {
                val signers: Array<Signature>? = if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.apkContentsSigners ?: signingInfo.signingCertificateHistory
                }
                signers?.forEach { sig ->
                    digests.add(sha256BytesHex(sig.toByteArray()))
                }
            }
        }
        if (digests.isEmpty()) {
            @Suppress("DEPRECATION")
            info.signatures?.forEach { sig ->
                digests.add(sha256BytesHex(sig.toByteArray()))
            }
        }
        return digests
    }

    private fun sha256FileHex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256BytesHex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun dispatchTimeMarkRequest(intent: Intent?) {
        if (intent?.getBooleanExtra("capture_timemark", false) != true) return
        getSharedPreferences("timemark_capture", MODE_PRIVATE)
            .edit()
            .putBoolean("pending", true)
            .apply()
        eventChannel.invokeMethod("captureTimeMark", null)
    }

    private fun dispatchPopupShortcut(intent: Intent?) {
        val shortcut = intent?.getStringExtra(EXTRA_POPUP_SHORTCUT)?.trim().orEmpty()
        if (shortcut.isEmpty()) return
        intent?.removeExtra(EXTRA_POPUP_SHORTCUT)
        getSharedPreferences(PREFS_POPUP_SHORTCUT, MODE_PRIVATE)
            .edit()
            .putString(KEY_PENDING_POPUP_SHORTCUT, shortcut)
            .apply()
        if (::eventChannel.isInitialized) {
            try {
                eventChannel.invokeMethod("popupShortcut", shortcut)
            } catch (_: Exception) {
                // Flutter handler not ready yet; SimpleHomeScreen consumes pending shortcut on init/resume.
            }
        }
    }

    private fun handleSharedBillIntent(intent: Intent?) {
        if (intent == null || intent.action != Intent.ACTION_SEND) return
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return
        val mimeType = intent.type?.lowercase(Locale.ROOT).orEmpty()
        if (!mimeType.startsWith("image/")) return

        val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        } ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri

        if (streamUri == null || !"content".equals(streamUri.scheme, ignoreCase = true)) {
            return
        }

        // Consume intent action so configuration changes do not re-trigger the same share.
        intent.action = null
        intent.removeExtra(Intent.EXTRA_STREAM)

        updateVerifyExecutor.execute {
            try {
                val stagedPath = BillOcrScanner.stageSharedBillUri(this, streamUri)
                BillOcrScanner.setPendingSharedBillPath(stagedPath)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (::eventChannel.isInitialized) {
                        try {
                            eventChannel.invokeMethod("sharedBillImageReady", null)
                        } catch (_: Exception) {
                            // Flutter listener not attached yet; SimpleHomeScreen will consumePendingSharedBill on init.
                        }
                    }
                }
            } catch (error: Exception) {
                Log.w(TAG, "Failed to stage shared bill image URI", error)
            }
        }
    }

    override fun onDestroy() {
        updateVerifyExecutor.shutdown()
        super.onDestroy()
    }
}
