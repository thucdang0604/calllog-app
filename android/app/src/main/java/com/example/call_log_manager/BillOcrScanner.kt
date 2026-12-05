package com.example.call_log_manager

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * On-device bank transfer bill OCR scanner & 3-factor verifier.
 * Runs 100% offline via ML Kit Latin Text Recognition, enforces <= 15 MiB bounded copy,
 * scaled Bitmap decoding (<= 1920px), canonical path confinement, and guaranteed temp cleanup.
 */
object BillOcrScanner {
    private const val TAG = "BillOcrScanner"
    private const val SHARED_BILLS_DIR = "shared_bills"
    private const val MAX_BILL_IMAGE_BYTES = 15L * 1024L * 1024L
    private const val MAX_OCR_DIMENSION_PX = 1920
    private const val OCR_TIMEOUT_SECONDS = 20L
    private const val STALE_TEMP_AGE_MS = 60L * 60L * 1000L

    private val pendingSharedBillPath = AtomicReference<String?>(null)

    fun setPendingSharedBillPath(stagedPath: String?) {
        val clean = stagedPath?.trim()?.takeIf { it.isNotEmpty() }
        val previous = pendingSharedBillPath.getAndSet(clean)
        if (previous != null && previous != clean) {
            try {
                File(previous).delete()
            } catch (_: Exception) {}
        }
    }

    fun consumePendingSharedBillPath(): String? {
        return pendingSharedBillPath.getAndSet(null)
    }

    /**
     * Copies a {@code content://} image URI (bounded <= 15 MiB) into private
     * {@code cacheDir/shared_bills/} while transient URI permissions are valid.
     */
    @Throws(Exception::class)
    fun stageSharedBillUri(context: Context, uri: Uri): String {
        val appContext = context.applicationContext
        if (!"content".equals(uri.scheme, ignoreCase = true)) {
            throw SecurityException("Chỉ chấp nhận ảnh bill chia sẻ qua content:// URI.")
        }
        val dir = prepareSharedBillsDir(appContext)
        val tempFile = File(dir, "bill-${UUID.randomUUID()}.img")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Không đọc được ảnh bill đã chọn.")
            var totalBytes = 0L
            input.use { rawIn ->
                BufferedInputStream(rawIn).use { bufferedIn ->
                    BufferedOutputStream(FileOutputStream(tempFile)).use { out ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val count = bufferedIn.read(buffer)
                            if (count == -1) break
                            totalBytes += count
                            if (totalBytes > MAX_BILL_IMAGE_BYTES) {
                                throw IllegalArgumentException("Ảnh bill vượt quá giới hạn 15 MiB.")
                            }
                            out.write(buffer, 0, count)
                        }
                        out.flush()
                    }
                }
            }
            if (totalBytes <= 0L) {
                throw IllegalArgumentException("Tệp ảnh bill bị trống.")
            }
            return tempFile.canonicalPath
        } catch (error: Exception) {
            tempFile.delete()
            throw error
        }
    }

    /**
     * Copies a picked SAF {@code content://} image URI to temp storage, runs OCR + 3-factor
     * verification, and always deletes the temporary copy in {@code finally}.
     */
    @Throws(Exception::class)
    fun verifyFromContentUri(context: Context, uri: Uri): Map<String, Any?> {
        val appContext = context.applicationContext
        val stagedPath = stageSharedBillUri(appContext, uri)
        val tempFile = File(stagedPath)
        return try {
            verifyStagedFile(appContext, tempFile)
        } finally {
            tempFile.delete()
        }
    }

    /**
     * Validates that {@code rawPath} stays strictly inside {@code cacheDir/shared_bills/},
     * runs OCR + 3-factor verification, and deletes the staged temp file in {@code finally}.
     */
    @Throws(Exception::class)
    fun verifyFromSharedFilePath(context: Context, rawPath: String?): Map<String, Any?> {
        val appContext = context.applicationContext
        val trimmed = rawPath?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("Thiếu đường dẫn ảnh bill chia sẻ.")
        }
        val allowedDir = File(appContext.cacheDir, SHARED_BILLS_DIR).canonicalFile
        val targetFile = File(trimmed).canonicalFile
        if (!targetFile.path.startsWith(allowedDir.path + File.separator)) {
            throw SecurityException("Đường dẫn ảnh bill không hợp lệ.")
        }
        if (!targetFile.isFile || targetFile.length() <= 0L) {
            throw IllegalStateException("Ảnh bill tạm không còn tồn tại trên thiết bị.")
        }
        if (targetFile.length() > MAX_BILL_IMAGE_BYTES) {
            targetFile.delete()
            throw IllegalArgumentException("Ảnh bill vượt quá giới hạn 15 MiB.")
        }
        return try {
            verifyStagedFile(appContext, targetFile)
        } finally {
            targetFile.delete()
        }
    }

    @Throws(Exception::class)
    private fun verifyStagedFile(appContext: Context, file: File): Map<String, Any?> {
        val billSha256 = computeSha256Hex(file)
        val bitmap = decodeScaledBitmap(file)
        val ocrText: String
        try {
            ocrText = runMlKitTextRecognition(bitmap)
        } finally {
            bitmap.recycle()
        }

        val bankConfig = PaymentQrShareManager.getBankConfig(appContext)
        val extraAccounts = PaymentTrackingStore.getBankNotifExtraAccounts(appContext)
        val driverBankInfo = BillReceiptVerifier.DriverBankInfo(
            bankConfig.bankName,
            bankConfig.bankBin,
            bankConfig.accountNumber,
            bankConfig.accountName,
            extraAccounts,
        )

        val pendingCandidates = ArrayList<BillReceiptVerifier.PendingOrderCandidate>()
        val pendingOrderMaps = ArrayList<Map<String, Any?>>()
        val activeRecords = PaymentTrackingStore.getActiveRecords(appContext)
        for (i in 0 until activeRecords.length()) {
            val rec = activeRecords.optJSONObject(i) ?: continue
            val status = rec.optString("status", "")
            if (status != PaymentTrackingStore.STATUS_PENDING) continue
            val channel = rec.optString("channel", "sms")
            val smsStatus = rec.optString("smsStatus", "")
            val trackable = channel == "zalo" || smsStatus == "sent" || smsStatus == "simulated" || smsStatus.isEmpty()
            if (!trackable) continue

            val id = rec.optString("id", "").trim()
            if (id.isEmpty()) continue
            val orderCode = rec.optString("orderCode", "").trim()
            val phone = rec.optString("phone", "").trim()
            val amountRaw = rec.optString("amount", "").trim()
            val amountVnd = SmsReplyMatcher.parseVndAmountString(amountRaw)
            val sentAt = rec.optLong("sentAt", 0L)
            val createdAt = rec.optLong("createdAt", 0L)

            val allOrderCodes = PaymentTrackingStore.getAllOrderCodes(rec)
            val allTransferMemos = PaymentTrackingStore.getAllTransferMemos(rec)

            pendingCandidates.add(
                BillReceiptVerifier.PendingOrderCandidate(
                    id,
                    orderCode,
                    phone,
                    amountVnd,
                    amountRaw,
                    channel,
                    sentAt,
                    createdAt,
                    allOrderCodes,
                    allTransferMemos,
                )
            )
            val itemMap = HashMap<String, Any?>()
            itemMap["id"] = id
            itemMap["orderCode"] = orderCode
            itemMap["phone"] = phone
            itemMap["amount"] = amountRaw
            itemMap["amountVnd"] = amountVnd
            itemMap["channel"] = channel
            itemMap["sentAt"] = sentAt
            itemMap["createdAt"] = createdAt
            pendingOrderMaps.add(itemMap)
        }
        // Sort newest first for convenient selection in UI
        pendingOrderMaps.sortByDescending { item ->
            val sentAt = (item["sentAt"] as? Long) ?: 0L
            val createdAt = (item["createdAt"] as? Long) ?: 0L
            if (sentAt > 0L) sentAt else createdAt
        }

        val duplicateRecord = PaymentTrackingStore.findRecordByBillSha256(appContext, billSha256)
        val duplicateMatch = if (duplicateRecord != null) {
            BillReceiptVerifier.DuplicateBillMatch(
                duplicateRecord.optString("id", ""),
                duplicateRecord.optString("orderCode", ""),
                duplicateRecord.optString("phone", ""),
                duplicateRecord.optString("amount", ""),
                duplicateRecord.optLong("billVerifiedAt", 0L),
            )
        } else {
            null
        }

        val verification = BillReceiptVerifier.verifyBillText(
            ocrText,
            billSha256,
            driverBankInfo,
            pendingCandidates,
            duplicateMatch,
        )

        val resultMap = HashMap<String, Any?>(verification.toMap())
        resultMap["pendingOrders"] = pendingOrderMaps
        return resultMap
    }

    @Throws(Exception::class)
    private fun runMlKitTextRecognition(bitmap: Bitmap): String {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val visionText = Tasks.await(
                recognizer.process(image),
                OCR_TIMEOUT_SECONDS,
                TimeUnit.SECONDS,
            )
            visionText?.text.orEmpty()
        } catch (error: Exception) {
            Log.e(TAG, "ML Kit OCR failed on bill image", error)
            throw IllegalStateException("Không thể đọc chữ từ ảnh bill: ${error.message}", error)
        } finally {
            try {
                recognizer.close()
            } catch (_: Exception) {}
        }
    }

    @Throws(Exception::class)
    private fun decodeScaledBitmap(file: File): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalArgumentException("Tệp đã chọn không phải ảnh hợp lệ.")
        }

        var sampleSize = 1
        while (maxOf(bounds.outWidth / sampleSize, bounds.outHeight / sampleSize) > MAX_OCR_DIMENSION_PX) {
            sampleSize *= 2
        }

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bitmap = BitmapFactory.decodeFile(file.absolutePath, options)
            ?: throw IllegalStateException("Không giải mã được ảnh bill.")

        try {
            val rotation = try {
                ExifInterface(file).rotationDegrees
            } catch (_: Exception) {
                0
            }
            if (rotation != 0) {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                if (rotated !== bitmap) {
                    bitmap.recycle()
                    bitmap = rotated
                }
            }
            val longest = maxOf(bitmap.width, bitmap.height)
            if (longest > MAX_OCR_DIMENSION_PX) {
                val scale = MAX_OCR_DIMENSION_PX.toFloat() / longest.toFloat()
                val scaled = Bitmap.createScaledBitmap(
                    bitmap,
                    maxOf(1, (bitmap.width * scale).toInt()),
                    maxOf(1, (bitmap.height * scale).toInt()),
                    true,
                )
                if (scaled !== bitmap) {
                    bitmap.recycle()
                    bitmap = scaled
                }
            }
            return bitmap
        } catch (error: Exception) {
            bitmap.recycle()
            throw error
        }
    }

    @Throws(Exception::class)
    private fun computeSha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
    }

    private fun prepareSharedBillsDir(appContext: Context): File {
        val dir = File(appContext.cacheDir, SHARED_BILLS_DIR)
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IllegalStateException("Không tạo được thư mục đệm ảnh bill.")
        }
        val activePending = pendingSharedBillPath.get()
        val staleBefore = System.currentTimeMillis() - STALE_TEMP_AGE_MS
        dir.listFiles()?.forEach { child ->
            if (child.isFile && child.lastModified() < staleBefore && child.canonicalPath != activePending) {
                child.delete()
            }
        }
        return dir
    }
}
