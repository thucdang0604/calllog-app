package com.example.call_log_manager;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

final class PaymentBackupManager {
    private static final long MAX_ENTRY_BYTES = 20L * 1024 * 1024;
    // shortcut: backup is capped at 500 MiB; raise only when real payment history exceeds it.
    private static final long MAX_BACKUP_BYTES = 500L * 1024 * 1024;
    private static final long MAX_DECRYPTED_BYTES = BackupCrypto.DEFAULT_MAX_PLAINTEXT_BYTES;
    private static final int MAX_RECORDS = 20_000;
    private static final int MAX_QUICK_NOTES = 6;

    private static final String PREFS_FLOATING = "floating_window_state";
    private static final String KEY_SMS_TEMPLATE = "sms_template";
    private static final String KEY_SMS_QUICK_NOTES = "sms_quick_notes";
    private static final String KEY_BUBBLE_OPACITY = "bubble_opacity";
    private static final String KEY_PANEL_OPACITY = "panel_opacity";
    private static final String KEY_DISPLAY_CALL_COUNT = "display_call_count";
    private static final String KEY_BARCODE_SAVE_PHOTO = "barcode_save_photo_enabled";
    private static final String KEY_AUTO_FAKE_SMS_INTENT = "sms_auto_fake_intent";

    private static final String BARCODE_HISTORY_FILE = "barcode_history.json";
    private static final String BARCODE_PHOTOS_DIR = "barcode_scan_photos";
    private static final String PAYMENT_RECEIPTS_DIR = "payment_receipts";
    private static final String PAYMENT_QR_CACHE_DIR = "payment_qr";

    private static final String ENTRY_MANIFEST = "manifest.json";
    private static final String ENTRY_RECORDS = "records.json";
    private static final String ENTRY_TEMPLATES_AND_ACCOUNT = "config/templates_and_account.json";
    private static final String ENTRY_APP_SETTINGS = "config/app_settings.json";
    private static final String ENTRY_BARCODE_HISTORY = "barcode/barcode_history.json";

    static final Object BARCODE_FILE_LOCK = new Object();

    static final class BackupOptions {
        final boolean includePayments;
        final boolean includeTemplatesAndAccount;
        final boolean includeBarcodeHistory;
        final boolean includeAppSettings;

        BackupOptions(
            boolean includePayments,
            boolean includeTemplatesAndAccount,
            boolean includeBarcodeHistory,
            boolean includeAppSettings
        ) {
            this.includePayments = includePayments;
            this.includeTemplatesAndAccount = includeTemplatesAndAccount;
            this.includeBarcodeHistory = includeBarcodeHistory;
            this.includeAppSettings = includeAppSettings;
        }

        static BackupOptions all() {
            return new BackupOptions(true, true, true, true);
        }

        boolean hasAnyCategory() {
            return includePayments
                || includeTemplatesAndAccount
                || includeBarcodeHistory
                || includeAppSettings;
        }
    }

    private PaymentBackupManager() {}

    static byte[] peekHeaderBytes(Context context, Uri source, int maxBytes) throws Exception {
        if (context == null || source == null || maxBytes <= 0) {
            return new byte[0];
        }
        try (InputStream input = context.getContentResolver().openInputStream(source)) {
            if (input == null) {
                throw new IllegalStateException("Không đọc được tệp sao lưu.");
            }
            byte[] buf = new byte[maxBytes];
            int total = 0;
            while (total < maxBytes) {
                int read = input.read(buf, total, maxBytes - total);
                if (read < 0) break;
                total += read;
            }
            if (total == maxBytes) {
                return buf;
            }
            byte[] trimmed = new byte[total];
            System.arraycopy(buf, 0, trimmed, 0, total);
            return trimmed;
        }
    }

    static String queryDisplayName(Context context, Uri uri) {
        if (context != null && uri != null) {
            try (Cursor cursor = context.getContentResolver().query(
                uri,
                new String[] {OpenableColumns.DISPLAY_NAME},
                null,
                null,
                null
            )) {
                if (cursor != null && cursor.moveToFirst()) {
                    int col = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (col >= 0) {
                        String name = cursor.getString(col);
                        if (name != null && !name.trim().isEmpty()) {
                            return name.trim();
                        }
                    }
                }
            } catch (Exception ignored) {
                // Fall back to URI segment below.
            }
        }
        if (uri != null) {
            String segment = uri.getLastPathSegment();
            if (segment != null && !segment.trim().isEmpty()) {
                int slash = segment.lastIndexOf('/');
                return slash >= 0 && slash + 1 < segment.length()
                    ? segment.substring(slash + 1)
                    : segment;
            }
        }
        return "backup";
    }

    /** Legacy v1 unencrypted payment-only export kept for backward compatibility. */
    static Map<String, Object> exportBackup(Context context, Uri destination) throws Exception {
        JSONArray source = PaymentTrackingStore.getRecords(context);
        if (source.length() > MAX_RECORDS) {
            throw new IllegalStateException("Quá nhiều khoản để sao lưu.");
        }
        JSONArray records = new JSONArray();
        Map<String, File> images = new LinkedHashMap<>();
        int missingImages = 0;
        for (int index = 0; index < source.length(); index++) {
            JSONObject record = new JSONObject(source.getJSONObject(index).toString());
            if (!record.has("channel")) record.put("channel", "sms");
            for (String field : new String[] {"imagePath", "qrImagePath"}) {
                String path = record.optString(field, "");
                if (path.isEmpty()) continue;
                File image = allowedPaymentImage(context, path);
                if (image == null || !image.isFile()) {
                    record.put(field, "");
                    missingImages++;
                    continue;
                }
                String name = "images/" + index + ("imagePath".equals(field) ? "-image.jpg" : "-qr.png");
                record.put(field, name);
                images.put(name, image);
            }
            records.put(record);
        }

        JSONObject manifest = new JSONObject().put("version", 1).put("records", records);
        byte[] manifestBytes = manifest.toString().getBytes(StandardCharsets.UTF_8);
        if (manifestBytes.length > MAX_ENTRY_BYTES) {
            throw new IllegalStateException("Danh sách quá lớn để sao lưu.");
        }
        try (OutputStream output = context.getContentResolver().openOutputStream(destination, "w")) {
            if (output == null) throw new IllegalStateException("Không mở được tệp sao lưu.");
            try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(output))) {
                zip.putNextEntry(new ZipEntry(ENTRY_MANIFEST));
                zip.write(manifestBytes);
                zip.closeEntry();
                long total = manifestBytes.length;
                for (Map.Entry<String, File> entry : images.entrySet()) {
                    zip.putNextEntry(new ZipEntry(entry.getKey()));
                    try (InputStream input = new FileInputStream(entry.getValue())) {
                        total += copyBounded(input, zip, MAX_ENTRY_BYTES);
                    }
                    if (total > MAX_BACKUP_BYTES) {
                        throw new IllegalStateException("Bản sao vượt giới hạn 500 MiB.");
                    }
                    zip.closeEntry();
                }
            }
        }
        Map<String, Object> result = new HashMap<>();
        result.put("version", 1);
        result.put("encrypted", false);
        result.put("records", records.length());
        result.put("images", images.size());
        result.put("missingImages", missingImages);
        return result;
    }

    /** Legacy unencrypted import (supports both v1 and v2 unencrypted ZIPs). */
    static Map<String, Object> importBackup(Context context, Uri source) throws Exception {
        return importFullBackup(context, source, null);
    }

    /**
     * Full Backup v2 export supporting category selection and optional AES-256-GCM encryption.
     * Always wipes {@code password} and deletes any temporary ZIP file in {@code finally}.
     */
    static Map<String, Object> exportFullBackup(
        Context context,
        Uri destination,
        BackupOptions options,
        char[] password
    ) throws Exception {
        BackupOptions effectiveOptions = options != null ? options : BackupOptions.all();
        if (!effectiveOptions.hasAnyCategory()) {
            BackupCrypto.wipe(password);
            throw new IllegalArgumentException("Hãy chọn ít nhất 1 mục để sao lưu.");
        }
        final boolean encrypted = password != null && password.length > 0;
        File tempDir = new File(context.getCacheDir(), "backup_export");
        File tempZip = null;
        try {
            if (!tempDir.isDirectory() && !tempDir.mkdirs()) {
                throw new IllegalStateException("Không tạo được thư mục tạm sao lưu.");
            }
            tempZip = new File(tempDir, "export-" + UUID.randomUUID() + ".zip");

            // 1. Payments (records.json + receipts/)
            byte[] recordsBytes = null;
            Map<String, File> receiptImages = new LinkedHashMap<>();
            int exportedPayments = 0;
            int missingReceiptImages = 0;
            if (effectiveOptions.includePayments) {
                JSONArray source = PaymentTrackingStore.getRecords(context);
                if (source.length() > MAX_RECORDS) {
                    throw new IllegalStateException("Quá nhiều khoản để sao lưu.");
                }
                JSONArray records = new JSONArray();
                for (int index = 0; index < source.length(); index++) {
                    JSONObject record = new JSONObject(source.getJSONObject(index).toString());
                    if (!record.has("channel")) record.put("channel", "sms");
                    Map<String, String> canonicalToEntryName = new HashMap<>();
                    for (String field : new String[] {"imagePath", "qrImagePath"}) {
                        String path = record.optString(field, "");
                        if (path.isEmpty()) continue;
                        File image = allowedPaymentImage(context, path);
                        if (image == null || !image.isFile()) {
                            record.put(field, "");
                            missingReceiptImages++;
                            continue;
                        }
                        String name = "receipts/" + index
                            + ("imagePath".equals(field) ? "-image.jpg" : "-qr.png");
                        record.put(field, name);
                        receiptImages.put(name, image);
                        canonicalToEntryName.put(image.getPath(), name);
                    }
                    JSONArray podItems = record.optJSONArray("podItems");
                    if (podItems != null) {
                        for (int podIdx = 0; podIdx < podItems.length(); podIdx++) {
                            JSONObject podObj = podItems.optJSONObject(podIdx);
                            if (podObj == null) continue;
                            String podPath = podObj.optString("imagePath", "");
                            if (podPath.isEmpty()) continue;
                            File podImage = allowedPaymentImage(context, podPath);
                            if (podImage == null || !podImage.isFile()) {
                                podObj.put("imagePath", "");
                                missingReceiptImages++;
                                continue;
                            }
                            String existingEntry = canonicalToEntryName.get(podImage.getPath());
                            if (existingEntry != null) {
                                podObj.put("imagePath", existingEntry);
                            } else {
                                String podEntryName = "receipts/" + index + "-pod-" + podIdx + ".jpg";
                                podObj.put("imagePath", podEntryName);
                                receiptImages.put(podEntryName, podImage);
                                canonicalToEntryName.put(podImage.getPath(), podEntryName);
                            }
                        }
                    }
                    records.put(record);
                }
                exportedPayments = records.length();
                recordsBytes = records.toString().getBytes(StandardCharsets.UTF_8);
                if (recordsBytes.length > MAX_ENTRY_BYTES) {
                    throw new IllegalStateException("Danh sách đối soát quá lớn để sao lưu.");
                }
            }

            // 2. Templates, Bank Account (VietQR), and opt-in Bank SMS Match config
            byte[] templatesAndAccountBytes = null;
            boolean accountConfigured = false;
            if (effectiveOptions.includeTemplatesAndAccount) {
                TemplatesAndAccountBundle bundle = buildTemplatesAndAccountJson(context);
                accountConfigured = bundle.accountConfigured;
                templatesAndAccountBytes = bundle.json.toString().getBytes(StandardCharsets.UTF_8);
                if (templatesAndAccountBytes.length > MAX_ENTRY_BYTES) {
                    throw new IllegalStateException("Dữ liệu mẫu SMS và tài khoản quá lớn.");
                }
            }

            // 3. Barcode History + canonical photos inside filesDir/barcode_scan_photos/
            byte[] barcodeHistoryBytes = null;
            Map<String, File> barcodePhotos = new LinkedHashMap<>();
            int exportedBarcodes = 0;
            int missingBarcodePhotos = 0;
            if (effectiveOptions.includeBarcodeHistory) {
                BarcodeExportBundle bundle = buildBarcodeHistoryExport(context);
                exportedBarcodes = bundle.barcodeCount;
                missingBarcodePhotos = bundle.missingPhotos;
                barcodePhotos.putAll(bundle.photos);
                barcodeHistoryBytes = bundle.json.toString().getBytes(StandardCharsets.UTF_8);
                if (barcodeHistoryBytes.length > MAX_ENTRY_BYTES) {
                    throw new IllegalStateException("Lịch sử quét mã vạch quá lớn để sao lưu.");
                }
            }

            // 4. App Settings (allowlisted only — never deviceId, licenses, fake_gps, timemark_address, call recordings)
            byte[] appSettingsBytes = null;
            if (effectiveOptions.includeAppSettings) {
                JSONObject appSettingsJson = buildAppSettingsJson(context);
                appSettingsBytes = appSettingsJson.toString().getBytes(StandardCharsets.UTF_8);
                if (appSettingsBytes.length > MAX_ENTRY_BYTES) {
                    throw new IllegalStateException("Cài đặt ứng dụng quá lớn để sao lưu.");
                }
            }

            // 5. Manifest v2
            JSONObject categories = new JSONObject()
                .put("payments", effectiveOptions.includePayments)
                .put("templatesAndAccount", effectiveOptions.includeTemplatesAndAccount)
                .put("barcodeHistory", effectiveOptions.includeBarcodeHistory)
                .put("appSettings", effectiveOptions.includeAppSettings);
            JSONObject counts = new JSONObject()
                .put("payments", exportedPayments)
                .put("receiptImages", receiptImages.size())
                .put("missingReceiptImages", missingReceiptImages)
                .put("barcodes", exportedBarcodes)
                .put("barcodePhotos", barcodePhotos.size())
                .put("missingBarcodePhotos", missingBarcodePhotos);
            JSONObject manifest = new JSONObject()
                .put("version", 2)
                .put("createdAt", System.currentTimeMillis())
                .put("categories", categories)
                .put("counts", counts);
            byte[] manifestBytes = manifest.toString().getBytes(StandardCharsets.UTF_8);
            if (manifestBytes.length > MAX_ENTRY_BYTES) {
                throw new IllegalStateException("Tệp thông tin sao lưu quá lớn.");
            }

            // Write ZIP to private temp file with strict size bounds
            long totalUncompressed = 0L;
            try (ZipOutputStream zip = new ZipOutputStream(
                new BufferedOutputStream(new FileOutputStream(tempZip))
            )) {
                totalUncompressed = writeZipBytes(zip, ENTRY_MANIFEST, manifestBytes, totalUncompressed);
                if (recordsBytes != null) {
                    totalUncompressed = writeZipBytes(zip, ENTRY_RECORDS, recordsBytes, totalUncompressed);
                    for (Map.Entry<String, File> entry : receiptImages.entrySet()) {
                        totalUncompressed = writeZipFile(zip, entry.getKey(), entry.getValue(), totalUncompressed);
                    }
                }
                if (templatesAndAccountBytes != null) {
                    totalUncompressed = writeZipBytes(
                        zip,
                        ENTRY_TEMPLATES_AND_ACCOUNT,
                        templatesAndAccountBytes,
                        totalUncompressed
                    );
                }
                if (barcodeHistoryBytes != null) {
                    totalUncompressed = writeZipBytes(
                        zip,
                        ENTRY_BARCODE_HISTORY,
                        barcodeHistoryBytes,
                        totalUncompressed
                    );
                    for (Map.Entry<String, File> entry : barcodePhotos.entrySet()) {
                        totalUncompressed = writeZipFile(zip, entry.getKey(), entry.getValue(), totalUncompressed);
                    }
                }
                if (appSettingsBytes != null) {
                    totalUncompressed = writeZipBytes(
                        zip,
                        ENTRY_APP_SETTINGS,
                        appSettingsBytes,
                        totalUncompressed
                    );
                }
            }

            // Stream temp ZIP (optionally encrypted via BackupCrypto) into SAF destination
            try (OutputStream safOut = context.getContentResolver().openOutputStream(destination, "w")) {
                if (safOut == null) {
                    throw new IllegalStateException("Không mở được tệp sao lưu để ghi.");
                }
                try (InputStream zipIn = new BufferedInputStream(new FileInputStream(tempZip));
                     OutputStream bufferedSafOut = new BufferedOutputStream(safOut)) {
                    if (encrypted) {
                        BackupCrypto.encryptStream(zipIn, bufferedSafOut, password);
                    } else {
                        copyBounded(zipIn, bufferedSafOut, MAX_DECRYPTED_BYTES);
                        bufferedSafOut.flush();
                    }
                }
            }

            Map<String, Object> result = new HashMap<>();
            result.put("version", 2);
            result.put("encrypted", encrypted);
            result.put("records", exportedPayments);
            result.put("images", receiptImages.size());
            result.put("missingImages", missingReceiptImages);
            result.put("barcodes", exportedBarcodes);
            result.put("barcodePhotos", barcodePhotos.size());
            result.put("missingBarcodePhotos", missingBarcodePhotos);
            result.put("templatesExported", effectiveOptions.includeTemplatesAndAccount);
            result.put("accountExported", effectiveOptions.includeTemplatesAndAccount && accountConfigured);
            result.put("settingsExported", effectiveOptions.includeAppSettings);
            return result;
        } finally {
            BackupCrypto.wipe(password);
            if (tempZip != null && tempZip.exists()) {
                tempZip.delete();
            }
        }
    }

    /**
     * Full Backup v1/v2 restore supporting both encrypted (.nvpttt) and unencrypted (.zip) backups.
     *
     * <p>Safety invariant: encrypted archives are decrypted and completely authenticated into a
     * private temp file under {@code cacheDir/backup_restore/} BEFORE modifying SQLite,
     * SharedPreferences, or barcode history. All temporary files and password buffers are always
     * cleaned up in {@code finally}.
     */
    static Map<String, Object> importFullBackup(
        Context context,
        Uri source,
        char[] password
    ) throws Exception {
        File restoreRoot = new File(context.getCacheDir(), "backup_restore");
        File decryptedTemp = null;
        File staging = null;
        ArrayList<File> createdReceiptImages = new ArrayList<>();
        ArrayList<File> createdBarcodePhotos = new ArrayList<>();
        boolean committedPayments = false;
        boolean committedBarcodes = false;
        try {
            byte[] magicPrefix = peekHeaderBytes(context, source, BackupCrypto.MAGIC.length);
            boolean encrypted = BackupCrypto.isEncryptedMagic(magicPrefix);

            if (encrypted) {
                if (password == null || password.length == 0) {
                    throw new BackupCrypto.WrongPasswordOrCorruptException(
                        "Tệp sao lưu được mã hóa, vui lòng nhập mật khẩu."
                    );
                }
                if (!restoreRoot.isDirectory() && !restoreRoot.mkdirs()) {
                    throw new IllegalStateException("Không tạo được thư mục tạm giải mã.");
                }
                decryptedTemp = new File(restoreRoot, "decrypted-" + UUID.randomUUID() + ".zip");
                try (InputStream safIn = context.getContentResolver().openInputStream(source)) {
                    if (safIn == null) {
                        throw new IllegalStateException("Không đọc được tệp sao lưu.");
                    }
                    try (InputStream bufferedIn = new BufferedInputStream(safIn);
                         OutputStream tempOut = new BufferedOutputStream(new FileOutputStream(decryptedTemp))) {
                        BackupCrypto.decryptStream(bufferedIn, tempOut, password, MAX_DECRYPTED_BYTES);
                    }
                }
                // Verify decrypted payload starts with valid ZIP magic before touching anything.
                byte[] zipPrefix = new byte[BackupCrypto.ZIP_MAGIC.length];
                try (InputStream checkIn = new FileInputStream(decryptedTemp)) {
                    int n = checkIn.read(zipPrefix);
                    if (n < BackupCrypto.ZIP_MAGIC.length || !BackupCrypto.isZipMagic(zipPrefix)) {
                        throw new BackupCrypto.WrongPasswordOrCorruptException(
                            "Dữ liệu sau giải mã không phải bản sao lưu hợp lệ."
                        );
                    }
                }
            } else if (!BackupCrypto.isZipMagic(magicPrefix)) {
                throw new IllegalArgumentException(
                    "Tệp đã chọn không phải bản sao lưu hợp lệ (.nvpttt hoặc .zip)."
                );
            }

            if (!restoreRoot.isDirectory() && !restoreRoot.mkdirs()) {
                throw new IllegalStateException("Không tạo được thư mục tạm khôi phục.");
            }
            staging = new File(restoreRoot, "staging-" + UUID.randomUUID());
            if (!staging.mkdirs()) {
                throw new IllegalStateException("Không tạo được thư mục tạm.");
            }
            File stagingCanonical = staging.getCanonicalFile();

            // Stage and validate all ZIP entries (Zip Slip + allowlist + size bounds)
            byte[] manifestBytes = null;
            byte[] recordsBytes = null;
            byte[] templatesAndAccountBytes = null;
            byte[] appSettingsBytes = null;
            byte[] barcodeHistoryBytes = null;
            Map<String, File> stagedPaymentImages = new HashMap<>();
            Map<String, File> stagedBarcodePhotos = new HashMap<>();
            HashSet<String> seenEntries = new HashSet<>();
            long totalUncompressed = 0L;

            try (InputStream zipSourceStream = encrypted
                ? new BufferedInputStream(new FileInputStream(decryptedTemp))
                : openSafStream(context, source);
                 ZipInputStream zip = new ZipInputStream(zipSourceStream)) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    String name = entry.getName();
                    if (entry.isDirectory()) {
                        // Allow harmless directory entries matching known prefixes, reject unsafe names.
                        if (!isSafeDirectoryEntry(name)) {
                            throw new IllegalArgumentException("Tệp sao lưu có thư mục không hợp lệ.");
                        }
                        zip.closeEntry();
                        continue;
                    }
                    if (!isSafeEntryName(name) || !seenEntries.add(name)) {
                        throw new IllegalArgumentException("Tệp sao lưu có mục không hợp lệ hoặc trùng lặp.");
                    }

                    if (ENTRY_MANIFEST.equals(name)) {
                        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                        totalUncompressed += copyBounded(zip, buffer, MAX_ENTRY_BYTES);
                        manifestBytes = buffer.toByteArray();
                    } else if (ENTRY_RECORDS.equals(name)) {
                        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                        totalUncompressed += copyBounded(zip, buffer, MAX_ENTRY_BYTES);
                        recordsBytes = buffer.toByteArray();
                    } else if (ENTRY_TEMPLATES_AND_ACCOUNT.equals(name)) {
                        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                        totalUncompressed += copyBounded(zip, buffer, MAX_ENTRY_BYTES);
                        templatesAndAccountBytes = buffer.toByteArray();
                    } else if (ENTRY_APP_SETTINGS.equals(name)) {
                        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                        totalUncompressed += copyBounded(zip, buffer, MAX_ENTRY_BYTES);
                        appSettingsBytes = buffer.toByteArray();
                    } else if (ENTRY_BARCODE_HISTORY.equals(name)) {
                        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                        totalUncompressed += copyBounded(zip, buffer, MAX_ENTRY_BYTES);
                        barcodeHistoryBytes = buffer.toByteArray();
                    } else if (validV1ImageName(name) || validV2ReceiptImageName(name)) {
                        if (stagedPaymentImages.size() >= MAX_RECORDS * 20) {
                            throw new IllegalArgumentException("Tệp sao lưu có quá nhiều ảnh đối soát.");
                        }
                        File stagedFile = createStagedFile(stagingCanonical, "pay_" + name.replace('/', '_'));
                        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(stagedFile))) {
                            totalUncompressed += copyBounded(zip, out, MAX_ENTRY_BYTES);
                        }
                        stagedPaymentImages.put(name, stagedFile);
                    } else if (validBarcodePhotoName(name)) {
                        if (stagedBarcodePhotos.size() >= MAX_RECORDS) {
                            throw new IllegalArgumentException("Tệp sao lưu có quá nhiều ảnh mã vạch.");
                        }
                        File stagedFile = createStagedFile(stagingCanonical, "bar_" + name.replace('/', '_'));
                        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(stagedFile))) {
                            totalUncompressed += copyBounded(zip, out, MAX_ENTRY_BYTES);
                        }
                        stagedBarcodePhotos.put(name, stagedFile);
                    } else {
                        throw new IllegalArgumentException("Tệp sao lưu có mục không hợp lệ.");
                    }

                    if (totalUncompressed > MAX_BACKUP_BYTES) {
                        throw new IllegalArgumentException("Tệp sao lưu vượt giới hạn 500 MiB.");
                    }
                    zip.closeEntry();
                }
            }

            if (manifestBytes == null) {
                throw new IllegalArgumentException("Tệp sao lưu thiếu manifest.json.");
            }
            JSONObject manifest = new JSONObject(new String(manifestBytes, StandardCharsets.UTF_8));
            int version = manifest.optInt("version", -1);
            if (version != 1 && version != 2) {
                throw new IllegalArgumentException("Phiên bản sao lưu không hỗ trợ.");
            }

            // Pre-validate all JSON payloads BEFORE modifying device state
            JSONArray paymentRecords = null;
            if (version == 1) {
                if (!manifest.has("records")) {
                    throw new IllegalArgumentException("Bản sao v1 thiếu danh sách khoản.");
                }
                paymentRecords = manifest.getJSONArray("records");
                validatePaymentRecords(paymentRecords, stagedPaymentImages, true);
            } else {
                if (recordsBytes != null) {
                    paymentRecords = parseRecordsArray(new String(recordsBytes, StandardCharsets.UTF_8));
                    validatePaymentRecords(paymentRecords, stagedPaymentImages, false);
                }
            }

            JSONObject templatesAndAccountJson = templatesAndAccountBytes != null
                ? new JSONObject(new String(templatesAndAccountBytes, StandardCharsets.UTF_8))
                : null;
            JSONObject appSettingsJson = appSettingsBytes != null
                ? new JSONObject(new String(appSettingsBytes, StandardCharsets.UTF_8))
                : null;
            JSONArray barcodeItems = barcodeHistoryBytes != null
                ? new JSONArray(new String(barcodeHistoryBytes, StandardCharsets.UTF_8))
                : null;
            if (barcodeItems != null) {
                validateBarcodeItems(barcodeItems);
            }

            // Commit Phase (all validation succeeded!)
            int importedPayments = 0;
            int skippedPayments = 0;
            int missingImageCount = 0;

            if (paymentRecords != null) {
                PaymentRestoreResult paymentResult = restorePaymentRecords(
                    context,
                    paymentRecords,
                    stagedPaymentImages,
                    version == 1,
                    createdReceiptImages
                );
                importedPayments = paymentResult.imported;
                skippedPayments = paymentResult.skipped;
                missingImageCount += paymentResult.missingImages;
                committedPayments = true;
            }

            int barcodesImported = 0;
            int barcodesSkipped = 0;
            if (barcodeItems != null) {
                BarcodeRestoreResult barcodeResult = restoreBarcodeHistory(
                    context,
                    barcodeItems,
                    stagedBarcodePhotos,
                    createdBarcodePhotos
                );
                barcodesImported = barcodeResult.imported;
                barcodesSkipped = barcodeResult.skipped;
                missingImageCount += barcodeResult.missingPhotos;
                committedBarcodes = true;
            }

            boolean templatesRestored = false;
            boolean accountRestored = false;
            if (templatesAndAccountJson != null) {
                TemplatesRestoreResult tplResult = restoreTemplatesAndAccount(context, templatesAndAccountJson);
                templatesRestored = tplResult.templatesRestored;
                accountRestored = tplResult.accountRestored;
            }

            boolean settingsRestored = false;
            if (appSettingsJson != null) {
                settingsRestored = restoreAppSettings(context, appSettingsJson);
            }

            if (importedPayments > 0 || templatesRestored || accountRestored || settingsRestored) {
                PaymentTrackingEventBus.notifyRecordsChanged();
                FloatingWindowService.refreshPaymentQueueIfVisible();
            }

            Map<String, Object> result = new HashMap<>();
            result.put("version", version);
            result.put("encrypted", encrypted);
            result.put("importedCount", importedPayments);
            result.put("skippedCount", skippedPayments);
            result.put("missingImageCount", missingImageCount);
            result.put("barcodesImported", barcodesImported);
            result.put("barcodesSkipped", barcodesSkipped);
            result.put("templatesRestored", templatesRestored);
            result.put("accountRestored", accountRestored);
            result.put("settingsRestored", settingsRestored);
            // v1 backward-compatible aliases
            result.put("records", importedPayments);
            result.put("skipped", skippedPayments);
            return result;
        } finally {
            BackupCrypto.wipe(password);
            if (!committedPayments) {
                for (File file : createdReceiptImages) {
                    file.delete();
                }
            }
            if (!committedBarcodes) {
                for (File file : createdBarcodePhotos) {
                    file.delete();
                }
            }
            if (decryptedTemp != null && decryptedTemp.exists()) {
                decryptedTemp.delete();
            }
            deleteRecursive(staging);
        }
    }

    // ================= Category Builders (Export) =================

    private static final class TemplatesAndAccountBundle {
        final JSONObject json;
        final boolean accountConfigured;

        TemplatesAndAccountBundle(JSONObject json, boolean accountConfigured) {
            this.json = json;
            this.accountConfigured = accountConfigured;
        }
    }

    private static TemplatesAndAccountBundle buildTemplatesAndAccountJson(Context context)
        throws JSONException {
        SharedPreferences prefs = context.getApplicationContext()
            .getSharedPreferences(PREFS_FLOATING, Context.MODE_PRIVATE);
        JSONObject root = new JSONObject();

        // Allowlist ONLY sms_template and sms_quick_notes from floating_window_state
        String smsTemplate = prefs.getString(KEY_SMS_TEMPLATE, "");
        root.put("smsTemplate", smsTemplate != null ? smsTemplate : "");

        String quickNotesRaw = prefs.getString(KEY_SMS_QUICK_NOTES, null);
        JSONArray quickNotesArray = new JSONArray();
        if (quickNotesRaw != null && !quickNotesRaw.trim().isEmpty()) {
            try {
                JSONArray parsed = new JSONArray(quickNotesRaw);
                for (int i = 0; i < parsed.length() && quickNotesArray.length() < MAX_QUICK_NOTES; i++) {
                    Object item = parsed.opt(i);
                    if (item instanceof JSONObject) {
                        JSONObject note = (JSONObject) item;
                        String label = note.optString("label", "").trim();
                        String content = note.optString("content", "").trim();
                        if (!label.isEmpty() || !content.isEmpty()) {
                            quickNotesArray.put(new JSONObject()
                                .put("label", label.isEmpty() ? content : label)
                                .put("content", content.isEmpty() ? label : content));
                        }
                    } else if (item instanceof String) {
                        String text = ((String) item).trim();
                        if (!text.isEmpty()) {
                            quickNotesArray.put(new JSONObject()
                                .put("label", text)
                                .put("content", text));
                        }
                    }
                }
            } catch (JSONException ignored) {
                // Ignore corrupt local quick notes.
            }
        }
        root.put("hasQuickNotes", quickNotesRaw != null);
        root.put("smsQuickNotes", quickNotesArray);

        // Allowlist ONLY VietQR payment_account fields
        Map<String, Object> accountSettings = PaymentQrShareManager.getSettings(context);
        String bankName = stringValue(accountSettings.get("bankName"));
        String bankBin = stringValue(accountSettings.get("bankBin"));
        String bankId = stringValue(accountSettings.get("bankId"));
        String accountNumber = stringValue(accountSettings.get("accountNumber"));
        String accountName = stringValue(accountSettings.get("accountName"));
        boolean verified = Boolean.TRUE.equals(accountSettings.get("verified"));
        boolean useOfflineDynamicVietQr = !accountSettings.containsKey("useOfflineDynamicVietQr")
            || Boolean.TRUE.equals(accountSettings.get("useOfflineDynamicVietQr"));
        boolean prefillQrAmount = !accountSettings.containsKey("prefillQrAmount")
            || Boolean.TRUE.equals(accountSettings.get("prefillQrAmount"));
        boolean configured = !bankBin.isEmpty() && !accountNumber.isEmpty() && !accountName.isEmpty();

        JSONObject accountJson = new JSONObject()
            .put("configured", configured)
            .put("bankName", bankName)
            .put("bankBin", bankBin)
            .put("bankId", bankId)
            .put("accountNumber", accountNumber)
            .put("accountName", accountName)
            .put("verified", verified)
            .put("useOfflineDynamicVietQr", useOfflineDynamicVietQr)
            .put("prefillQrAmount", prefillQrAmount);
        root.put("paymentAccount", accountJson);

        // Allowlist ONLY opt-in Bank SMS Match settings
        JSONArray sendersArray = new JSONArray();
        for (String sender : PaymentTrackingStore.getBankSmsMatchSenders(context)) {
            sendersArray.put(sender);
        }
        JSONObject bankSmsMatch = new JSONObject()
            .put("bank_sms_match_enabled", PaymentTrackingStore.isBankSmsMatchEnabled(context))
            .put("bank_sms_match_senders", sendersArray);
        root.put("bankSmsMatch", bankSmsMatch);

        // Allowlist ONLY opt-in Bank Notification Match settings (packages + extra receiving STKs)
        JSONArray notifPackagesArray = new JSONArray();
        for (String pkg : PaymentTrackingStore.getBankNotifMatchPackages(context)) {
            notifPackagesArray.put(pkg);
        }
        JSONArray extraAccountsArray = new JSONArray();
        for (String acct : PaymentTrackingStore.getBankNotifExtraAccounts(context)) {
            extraAccountsArray.put(acct);
        }
        JSONObject bankNotifMatch = new JSONObject()
            .put("enabled", PaymentTrackingStore.isBankNotifMatchEnabled(context))
            .put("packages", notifPackagesArray)
            .put("extraAccounts", extraAccountsArray);
        root.put("bankNotifMatch", bankNotifMatch);

        // Optional H3.3 multi-carrier profile & route SMS presets (backward compatible with older backups)
        root.put("carrierProfile", CarrierAppLauncher.exportForBackup(context));
        root.put("smsRoutePresets", SmsRoutePresetStore.exportForBackup(context));

        return new TemplatesAndAccountBundle(root, configured);
    }

    private static final class BarcodeExportBundle {
        final JSONArray json;
        final Map<String, File> photos;
        final int barcodeCount;
        final int missingPhotos;

        BarcodeExportBundle(
            JSONArray json,
            Map<String, File> photos,
            int barcodeCount,
            int missingPhotos
        ) {
            this.json = json;
            this.photos = photos;
            this.barcodeCount = barcodeCount;
            this.missingPhotos = missingPhotos;
        }
    }

    private static BarcodeExportBundle buildBarcodeHistoryExport(Context context) throws Exception {
        String rawJson = null;
        synchronized (BARCODE_FILE_LOCK) {
            File file = new File(context.getFilesDir(), BARCODE_HISTORY_FILE);
            if (file.isFile() && file.length() > 0) {
                if (file.length() > MAX_ENTRY_BYTES) {
                    throw new IllegalStateException("Tệp lịch sử mã vạch quá lớn để sao lưu.");
                }
                rawJson = readFileUtf8(file, MAX_ENTRY_BYTES);
            }
        }
        JSONArray exported = new JSONArray();
        Map<String, File> photos = new LinkedHashMap<>();
        int missingPhotos = 0;

        if (rawJson != null && !rawJson.trim().isEmpty()) {
            JSONArray source = new JSONArray(rawJson);
            if (source.length() > MAX_RECORDS) {
                throw new IllegalStateException("Quá nhiều lịch sử mã vạch để sao lưu.");
            }
            for (int index = 0; index < source.length(); index++) {
                JSONObject itemObj = source.optJSONObject(index);
                if (itemObj == null) continue;
                JSONObject clone = new JSONObject(itemObj.toString());
                String imagePath = clone.optString("imagePath", "").trim();
                if (!imagePath.isEmpty()) {
                    File photoFile = allowedBarcodePhoto(context, imagePath);
                    if (photoFile == null || !photoFile.isFile()) {
                        clone.remove("imagePath");
                        missingPhotos++;
                    } else {
                        String ext = safePhotoExtension(photoFile.getName());
                        String archiveName = "barcode/photos/" + index + ext;
                        clone.put("imagePath", archiveName);
                        photos.put(archiveName, photoFile);
                    }
                }
                exported.put(clone);
            }
        }
        return new BarcodeExportBundle(exported, photos, exported.length(), missingPhotos);
    }

    private static JSONObject buildAppSettingsJson(Context context) throws JSONException {
        JSONObject root = new JSONObject();
        Map<String, Object> appSettings = AppSettingsStore.getAllAsMap(context);
        JSONObject appSettingsObj = new JSONObject();
        for (Map.Entry<String, Object> entry : appSettings.entrySet()) {
            appSettingsObj.put(entry.getKey(), entry.getValue());
        }
        root.put("appSettings", appSettingsObj);

        SharedPreferences prefs = context.getApplicationContext()
            .getSharedPreferences(PREFS_FLOATING, Context.MODE_PRIVATE);
        root.put("bubbleOpacity", prefs.getInt(KEY_BUBBLE_OPACITY, 80));
        root.put("panelOpacity", prefs.getInt(KEY_PANEL_OPACITY, 95));
        root.put("displayCallCount", prefs.getInt(KEY_DISPLAY_CALL_COUNT, 4));
        root.put("barcodeSavePhotoEnabled", prefs.getBoolean(KEY_BARCODE_SAVE_PHOTO, true));
        root.put("autoFakeSmsIntent", prefs.getBoolean(KEY_AUTO_FAKE_SMS_INTENT, false));
        return root;
    }

    // ================= Category Validators & Restorers (Import) =================

    private static JSONArray parseRecordsArray(String raw) throws JSONException {
        String trimmed = raw.trim();
        if (trimmed.startsWith("{")) {
            return new JSONObject(trimmed).getJSONArray("records");
        }
        return new JSONArray(trimmed);
    }

    private static void validatePaymentRecords(
        JSONArray records,
        Map<String, File> stagedImages,
        boolean strictImages
    ) throws JSONException {
        if (records.length() > MAX_RECORDS) {
            throw new IllegalArgumentException("Bản sao có quá nhiều khoản đối soát.");
        }
        HashSet<String> seenIds = new HashSet<>();
        for (int index = 0; index < records.length(); index++) {
            JSONObject record = records.getJSONObject(index);
            String id = record.optString("id", "");
            try {
                UUID.fromString(id);
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException("Mã khoản trong bản sao không hợp lệ.");
            }
            String channel = record.has("channel") ? record.optString("channel", "") : "sms";
            if (!seenIds.add(id)
                || record.optLong("createdAt", 0) <= 0
                || !("sms".equals(channel) || "zalo".equals(channel))) {
                throw new IllegalArgumentException("Dữ liệu khoản trong bản sao không hợp lệ.");
            }
            for (String field : new String[] {"imagePath", "qrImagePath"}) {
                String name = record.optString(field, "");
                if (name.isEmpty()) continue;
                boolean validName = strictImages
                    ? validV1ImageName(name)
                    : (validV2ReceiptImageName(name) || validV1ImageName(name));
                if (!validName) {
                    throw new IllegalArgumentException("Đường dẫn ảnh trong bản sao không hợp lệ.");
                }
                if (strictImages && !stagedImages.containsKey(name)) {
                    throw new IllegalArgumentException("Bản sao thiếu ảnh của một khoản.");
                }
            }
            JSONArray podItems = record.optJSONArray("podItems");
            if (podItems != null) {
                for (int podIdx = 0; podIdx < podItems.length(); podIdx++) {
                    JSONObject podObj = podItems.optJSONObject(podIdx);
                    if (podObj == null) continue;
                    String podName = podObj.optString("imagePath", "");
                    if (podName.isEmpty()) continue;
                    boolean validPodName = strictImages
                        ? validV1ImageName(podName)
                        : (validV2ReceiptImageName(podName) || validV1ImageName(podName));
                    if (!validPodName) {
                        throw new IllegalArgumentException("Đường dẫn ảnh POD trong bản sao không hợp lệ.");
                    }
                    if (strictImages && !stagedImages.containsKey(podName)) {
                        throw new IllegalArgumentException("Bản sao thiếu ảnh POD của một khoản.");
                    }
                }
            }
        }
    }

    private static void validateBarcodeItems(JSONArray items) throws JSONException {
        if (items.length() > MAX_RECORDS) {
            throw new IllegalArgumentException("Bản sao có quá nhiều lịch sử mã vạch.");
        }
        for (int index = 0; index < items.length(); index++) {
            JSONObject item = items.optJSONObject(index);
            if (item == null) {
                throw new IllegalArgumentException("Dữ liệu mã vạch trong bản sao không hợp lệ.");
            }
            String imagePath = item.optString("imagePath", "").trim();
            if (!imagePath.isEmpty() && !validBarcodePhotoName(imagePath)) {
                throw new IllegalArgumentException("Đường dẫn ảnh mã vạch trong bản sao không hợp lệ.");
            }
        }
    }

    private static final class PaymentRestoreResult {
        final int imported;
        final int skipped;
        final int missingImages;

        PaymentRestoreResult(int imported, int skipped, int missingImages) {
            this.imported = imported;
            this.skipped = skipped;
            this.missingImages = missingImages;
        }
    }

    private static PaymentRestoreResult restorePaymentRecords(
        Context context,
        JSONArray records,
        Map<String, File> stagedImages,
        boolean strictImages,
        List<File> createdImages
    ) throws Exception {
        JSONArray additions = new JSONArray();
        int missingImages = 0;
        File restoredFolder = new File(context.getFilesDir(), PAYMENT_RECEIPTS_DIR);
        if (!restoredFolder.isDirectory() && !restoredFolder.mkdirs()) {
            throw new IllegalStateException("Không tạo được thư mục ảnh đối soát.");
        }
        File restoredCanonical = restoredFolder.getCanonicalFile();

        for (int index = 0; index < records.length(); index++) {
            JSONObject record = new JSONObject(records.getJSONObject(index).toString());
            if (!record.has("channel")) record.put("channel", "sms");
            String id = record.optString("id", "");
            if (PaymentTrackingStore.findRecord(context, id) != null) {
                continue;
            }
            Map<String, String> restoredEntryToPath = new HashMap<>();
            for (String field : new String[] {"imagePath", "qrImagePath"}) {
                String name = record.optString(field, "");
                if (name.isEmpty()) continue;
                File staged = stagedImages.get(name);
                if (staged == null || !staged.isFile()) {
                    if (strictImages) {
                        throw new IllegalArgumentException("Bản sao thiếu ảnh của một khoản.");
                    }
                    record.put(field, "");
                    missingImages++;
                    continue;
                }
                File target = new File(
                    restoredCanonical,
                    "backup-" + UUID.randomUUID() + ("imagePath".equals(field) ? ".jpg" : ".png")
                );
                ensureInsideDir(restoredCanonical, target);
                createdImages.add(target);
                try (InputStream imageInput = new BufferedInputStream(new FileInputStream(staged));
                     OutputStream imageOutput = new BufferedOutputStream(new FileOutputStream(target))) {
                    copyBounded(imageInput, imageOutput, MAX_ENTRY_BYTES);
                }
                String restoredPath = target.getAbsolutePath();
                record.put(field, restoredPath);
                restoredEntryToPath.put(name, restoredPath);
            }
            JSONArray podItems = record.optJSONArray("podItems");
            if (podItems != null) {
                for (int podIdx = 0; podIdx < podItems.length(); podIdx++) {
                    JSONObject podObj = podItems.optJSONObject(podIdx);
                    if (podObj == null) continue;
                    String podName = podObj.optString("imagePath", "");
                    if (podName.isEmpty()) continue;
                    String reused = restoredEntryToPath.get(podName);
                    if (reused != null) {
                        podObj.put("imagePath", reused);
                        continue;
                    }
                    File staged = stagedImages.get(podName);
                    if (staged == null || !staged.isFile()) {
                        if (strictImages) {
                            throw new IllegalArgumentException("Bản sao thiếu ảnh POD của một khoản.");
                        }
                        podObj.put("imagePath", "");
                        missingImages++;
                        continue;
                    }
                    File target = new File(restoredCanonical, "backup-" + UUID.randomUUID() + ".jpg");
                    ensureInsideDir(restoredCanonical, target);
                    createdImages.add(target);
                    try (InputStream imageInput = new BufferedInputStream(new FileInputStream(staged));
                         OutputStream imageOutput = new BufferedOutputStream(new FileOutputStream(target))) {
                        copyBounded(imageInput, imageOutput, MAX_ENTRY_BYTES);
                    }
                    String restoredPath = target.getAbsolutePath();
                    podObj.put("imagePath", restoredPath);
                    restoredEntryToPath.put(podName, restoredPath);
                }
            }
            additions.put(record);
        }

        int imported = additions.length() > 0
            ? PaymentTrackingStore.importRecords(context, additions)
            : 0;
        return new PaymentRestoreResult(imported, records.length() - imported, missingImages);
    }

    private static final class BarcodeRestoreResult {
        final int imported;
        final int skipped;
        final int missingPhotos;

        BarcodeRestoreResult(int imported, int skipped, int missingPhotos) {
            this.imported = imported;
            this.skipped = skipped;
            this.missingPhotos = missingPhotos;
        }
    }

    private static BarcodeRestoreResult restoreBarcodeHistory(
        Context context,
        JSONArray incomingItems,
        Map<String, File> stagedPhotos,
        List<File> createdPhotos
    ) throws Exception {
        synchronized (BARCODE_FILE_LOCK) {
            List<JSONObject> merged = new ArrayList<>();
            HashSet<String> existingIds = new HashSet<>();

            File historyFile = new File(context.getFilesDir(), BARCODE_HISTORY_FILE);
            if (historyFile.isFile() && historyFile.length() > 0 && historyFile.length() <= MAX_ENTRY_BYTES) {
                try {
                    JSONArray existing = new JSONArray(readFileUtf8(historyFile, MAX_ENTRY_BYTES));
                    for (int i = 0; i < existing.length(); i++) {
                        JSONObject item = existing.optJSONObject(i);
                        if (item == null) continue;
                        String id = resolveBarcodeId(item);
                        if (!id.isEmpty()) {
                            existingIds.add(id);
                        }
                        merged.add(item);
                    }
                } catch (JSONException ignored) {
                    // Existing file corrupt; treat as empty.
                }
            }

            File photoDir = new File(context.getFilesDir(), BARCODE_PHOTOS_DIR);
            if (!photoDir.isDirectory() && !photoDir.mkdirs()) {
                throw new IllegalStateException("Không tạo được thư mục ảnh mã vạch.");
            }
            File photoDirCanonical = photoDir.getCanonicalFile();

            int imported = 0;
            int skipped = 0;
            int missingPhotos = 0;

            for (int index = 0; index < incomingItems.length(); index++) {
                JSONObject rawItem = incomingItems.optJSONObject(index);
                if (rawItem == null) continue;
                String code = rawItem.optString("code", "").trim();
                if (code.isEmpty()) continue;

                JSONObject clone = new JSONObject(rawItem.toString());
                String id = resolveBarcodeId(clone);
                if (id.isEmpty()) continue;
                clone.put("id", id);

                if (!existingIds.add(id)) {
                    skipped++;
                    continue;
                }

                String photoEntryName = clone.optString("imagePath", "").trim();
                if (!photoEntryName.isEmpty()) {
                    File stagedPhoto = validBarcodePhotoName(photoEntryName)
                        ? stagedPhotos.get(photoEntryName)
                        : null;
                    if (stagedPhoto != null && stagedPhoto.isFile()) {
                        String ext = safePhotoExtension(photoEntryName);
                        File targetPhoto = new File(
                            photoDirCanonical,
                            "restored_" + UUID.randomUUID() + ext
                        );
                        ensureInsideDir(photoDirCanonical, targetPhoto);
                        createdPhotos.add(targetPhoto);
                        try (InputStream in = new BufferedInputStream(new FileInputStream(stagedPhoto));
                             OutputStream out = new BufferedOutputStream(new FileOutputStream(targetPhoto))) {
                            copyBounded(in, out, MAX_ENTRY_BYTES);
                        }
                        clone.put("imagePath", targetPhoto.getAbsolutePath());
                    } else {
                        clone.remove("imagePath");
                        missingPhotos++;
                    }
                }
                merged.add(clone);
                imported++;
            }

            if (imported > 0) {
                Collections.sort(merged, new Comparator<JSONObject>() {
                    @Override
                    public int compare(JSONObject a, JSONObject b) {
                        return Long.compare(b.optLong("timestamp", 0L), a.optLong("timestamp", 0L));
                    }
                });
                JSONArray outputArray = new JSONArray();
                for (JSONObject item : merged) {
                    outputArray.put(item);
                }
                writeFileAtomically(historyFile, outputArray.toString().getBytes(StandardCharsets.UTF_8));
            }

            return new BarcodeRestoreResult(imported, skipped, missingPhotos);
        }
    }

    private static final class TemplatesRestoreResult {
        final boolean templatesRestored;
        final boolean accountRestored;

        TemplatesRestoreResult(boolean templatesRestored, boolean accountRestored) {
            this.templatesRestored = templatesRestored;
            this.accountRestored = accountRestored;
        }
    }

    private static TemplatesRestoreResult restoreTemplatesAndAccount(
        Context context,
        JSONObject data
    ) {
        boolean templatesRestored = false;
        boolean accountRestored = false;

        SharedPreferences prefs = context.getApplicationContext()
            .getSharedPreferences(PREFS_FLOATING, Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit();
        boolean floatingDirty = false;

        String restoredSmsTemplate = null;
        if (data.has("smsTemplate") && !data.isNull("smsTemplate")) {
            restoredSmsTemplate = data.optString("smsTemplate", "");
            editor.putString(KEY_SMS_TEMPLATE, restoredSmsTemplate);
            floatingDirty = true;
            templatesRestored = true;
        }

        JSONArray restoredQuickNotes = null;
        if (data.has("smsQuickNotes") && data.optJSONArray("smsQuickNotes") != null) {
            boolean hasQuickNotes = data.optBoolean("hasQuickNotes", true);
            JSONArray rawNotes = data.optJSONArray("smsQuickNotes");
            if (hasQuickNotes && rawNotes != null) {
                JSONArray sanitized = new JSONArray();
                for (int i = 0; i < rawNotes.length() && sanitized.length() < MAX_QUICK_NOTES; i++) {
                    JSONObject note = rawNotes.optJSONObject(i);
                    if (note == null) continue;
                    String label = note.optString("label", "").trim();
                    String content = note.optString("content", "").trim();
                    if (!label.isEmpty() || !content.isEmpty()) {
                        try {
                            sanitized.put(new JSONObject()
                                .put("label", label.isEmpty() ? content : label)
                                .put("content", content.isEmpty() ? label : content));
                        } catch (JSONException ignored) {}
                    }
                }
                restoredQuickNotes = sanitized;
                editor.putString(KEY_SMS_QUICK_NOTES, sanitized.toString());
                floatingDirty = true;
                templatesRestored = true;
            }
        }

        if (floatingDirty) {
            editor.commit();
        }

        JSONObject routePresetsJson = data.optJSONObject("smsRoutePresets");
        if (routePresetsJson != null) {
            if (SmsRoutePresetStore.restoreFromBackup(context, routePresetsJson)) {
                templatesRestored = true;
            }
        } else {
            if (restoredSmsTemplate != null) {
                SmsRoutePresetStore.syncActiveTemplate(context, restoredSmsTemplate);
            }
            if (restoredQuickNotes != null) {
                SmsRoutePresetStore.syncActiveQuickNotes(context, restoredQuickNotes);
            }
        }

        JSONObject carrierProfileJson = data.optJSONObject("carrierProfile");
        if (carrierProfileJson != null) {
            if (CarrierAppLauncher.restoreFromBackup(context, carrierProfileJson)) {
                templatesRestored = true;
            }
        }

        JSONObject account = data.optJSONObject("paymentAccount");
        if (account != null) {
            String bankName = account.optString("bankName", "").trim();
            String bankBin = account.optString("bankBin", "").trim();
            String bankId = account.optString("bankId", "").trim();
            if (bankId.isEmpty()) {
                bankId = bankBin;
            }
            String accountNumber = account.optString("accountNumber", "").trim();
            String accountName = account.optString("accountName", "").trim();
            boolean verified = account.optBoolean("verified", false);
            boolean useOfflineDynamicVietQr = account.optBoolean("useOfflineDynamicVietQr", true);
            boolean prefillQrAmount = account.optBoolean("prefillQrAmount", true);
            if (!bankBin.isEmpty() && !accountNumber.isEmpty() && !accountName.isEmpty()) {
                accountRestored = PaymentQrShareManager.saveSettings(
                    context,
                    bankName,
                    bankBin,
                    bankId,
                    accountNumber,
                    accountName,
                    verified,
                    useOfflineDynamicVietQr,
                    prefillQrAmount
                );
            }
        }

        JSONObject bankSmsMatch = data.optJSONObject("bankSmsMatch");
        if (bankSmsMatch != null) {
            boolean enabled = bankSmsMatch.optBoolean("bank_sms_match_enabled", false);
            List<String> senders = null;
            JSONArray rawSenders = bankSmsMatch.optJSONArray("bank_sms_match_senders");
            if (rawSenders != null) {
                senders = new ArrayList<>(rawSenders.length());
                for (int i = 0; i < rawSenders.length(); i++) {
                    String s = rawSenders.optString(i, "").trim();
                    if (!s.isEmpty()) {
                        senders.add(s);
                    }
                }
            }
            PaymentTrackingStore.saveBankSmsMatchConfig(context, enabled, senders);
            templatesRestored = true;
        }

        JSONObject bankNotifMatch = data.optJSONObject("bankNotifMatch");
        if (bankNotifMatch != null) {
            boolean enabled = bankNotifMatch.optBoolean("enabled", false);
            List<String> packages = null;
            JSONArray rawPackages = bankNotifMatch.optJSONArray("packages");
            if (rawPackages != null) {
                packages = new ArrayList<>(rawPackages.length());
                for (int i = 0; i < rawPackages.length(); i++) {
                    String p = rawPackages.optString(i, "").trim();
                    if (!p.isEmpty()) {
                        packages.add(p);
                    }
                }
            }
            List<String> extraAccounts = null;
            JSONArray rawExtra = bankNotifMatch.optJSONArray("extraAccounts");
            if (rawExtra != null) {
                extraAccounts = new ArrayList<>(rawExtra.length());
                for (int i = 0; i < rawExtra.length(); i++) {
                    String a = rawExtra.optString(i, "").trim();
                    if (!a.isEmpty()) {
                        extraAccounts.add(a);
                    }
                }
            }
            PaymentTrackingStore.saveBankNotifMatchConfig(context, enabled, packages, extraAccounts);
            templatesRestored = true;
        }

        return new TemplatesRestoreResult(templatesRestored, accountRestored);
    }

    private static boolean restoreAppSettings(Context context, JSONObject data) {
        boolean restored = false;

        JSONObject appSettingsObj = data.optJSONObject("appSettings");
        if (appSettingsObj != null) {
            Map<String, Object> values = new HashMap<>();
            Iterator<String> keys = appSettingsObj.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                Object val = appSettingsObj.opt(key);
                if (val instanceof Boolean || val instanceof Number) {
                    values.put(key, val);
                }
            }
            if (!values.isEmpty()) {
                AppSettingsStore.saveFromMap(context, values);
                FloatingWindowService.refreshOverlayConfigIfVisible();
                restored = true;
            }
        }

        SharedPreferences prefs = context.getApplicationContext()
            .getSharedPreferences(PREFS_FLOATING, Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit();
        boolean floatingDirty = false;

        if (data.has("bubbleOpacity")) {
            int val = data.optInt("bubbleOpacity", -1);
            if (val >= 20 && val <= 100) {
                editor.putInt(KEY_BUBBLE_OPACITY, val);
                floatingDirty = true;
            }
        }
        if (data.has("panelOpacity")) {
            int val = data.optInt("panelOpacity", -1);
            if (val >= 50 && val <= 100) {
                editor.putInt(KEY_PANEL_OPACITY, val);
                floatingDirty = true;
            }
        }
        if (data.has("displayCallCount")) {
            int val = data.optInt("displayCallCount", -1);
            if (val >= 1 && val <= 10) {
                editor.putInt(KEY_DISPLAY_CALL_COUNT, val);
                floatingDirty = true;
            }
        }
        if (data.has("barcodeSavePhotoEnabled") && data.opt("barcodeSavePhotoEnabled") instanceof Boolean) {
            editor.putBoolean(KEY_BARCODE_SAVE_PHOTO, data.optBoolean("barcodeSavePhotoEnabled", true));
            floatingDirty = true;
        }
        if (data.has("autoFakeSmsIntent") && data.opt("autoFakeSmsIntent") instanceof Boolean) {
            editor.putBoolean(KEY_AUTO_FAKE_SMS_INTENT, data.optBoolean("autoFakeSmsIntent", false));
            floatingDirty = true;
        }

        if (floatingDirty) {
            editor.commit();
            FloatingWindowService.updateOpacityFromPrefs();
            restored = true;
        }
        return restored;
    }

    // ================= Validation & File Utilities =================

    private static InputStream openSafStream(Context context, Uri source) throws Exception {
        InputStream input = context.getContentResolver().openInputStream(source);
        if (input == null) {
            throw new IllegalStateException("Không đọc được tệp sao lưu.");
        }
        return new BufferedInputStream(input);
    }

    private static long writeZipBytes(
        ZipOutputStream zip,
        String entryName,
        byte[] bytes,
        long currentTotal
    ) throws IOException {
        long nextTotal = currentTotal + bytes.length;
        if (nextTotal > MAX_BACKUP_BYTES) {
            throw new IllegalStateException("Bản sao vượt giới hạn 500 MiB.");
        }
        zip.putNextEntry(new ZipEntry(entryName));
        zip.write(bytes);
        zip.closeEntry();
        return nextTotal;
    }

    private static long writeZipFile(
        ZipOutputStream zip,
        String entryName,
        File file,
        long currentTotal
    ) throws Exception {
        zip.putNextEntry(new ZipEntry(entryName));
        long copied;
        try (InputStream input = new BufferedInputStream(new FileInputStream(file))) {
            copied = copyBounded(input, zip, MAX_ENTRY_BYTES);
        }
        long nextTotal = currentTotal + copied;
        if (nextTotal > MAX_BACKUP_BYTES) {
            throw new IllegalStateException("Bản sao vượt giới hạn 500 MiB.");
        }
        zip.closeEntry();
        return nextTotal;
    }

    private static boolean isSafeEntryName(String name) {
        return name != null
            && !name.isEmpty()
            && !name.startsWith("/")
            && !name.startsWith("\\")
            && !name.contains("\\")
            && !name.contains("..");
    }

    private static boolean isSafeDirectoryEntry(String name) {
        return "images/".equals(name)
            || "receipts/".equals(name)
            || "config/".equals(name)
            || "barcode/".equals(name)
            || "barcode/photos/".equals(name);
    }

    private static boolean validV1ImageName(String name) {
        return name != null && name.matches("images/[0-9]+-(?:image\\.jpg|qr\\.png)");
    }

    private static boolean validV2ReceiptImageName(String name) {
        return name != null && name.matches("receipts/[0-9]+-(?:image\\.jpg|qr\\.png|pod-[0-9]+\\.jpg)");
    }

    private static boolean validBarcodePhotoName(String name) {
        return name != null && name.matches("barcode/photos/[0-9]+\\.(?:webp|jpg|jpeg|png)");
    }

    private static String safePhotoExtension(String fileName) {
        if (fileName == null) return ".webp";
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jpg")) return ".jpg";
        if (lower.endsWith(".jpeg")) return ".jpeg";
        if (lower.endsWith(".png")) return ".png";
        return ".webp";
    }

    private static String resolveBarcodeId(JSONObject item) {
        String id = item.optString("id", "").trim();
        if (!id.isEmpty()) return id;
        String code = item.optString("code", "").trim();
        long ts = item.optLong("timestamp", 0L);
        return code.isEmpty() ? "" : (code + "_" + ts);
    }

    private static File allowedPaymentImage(Context context, String path) throws Exception {
        File image = new File(path).getCanonicalFile();
        File receipts = new File(context.getFilesDir(), PAYMENT_RECEIPTS_DIR).getCanonicalFile();
        File qr = new File(context.getCacheDir(), PAYMENT_QR_CACHE_DIR).getCanonicalFile();
        String imagePath = image.getPath();
        return (imagePath.startsWith(receipts.getPath() + File.separator)
            || imagePath.startsWith(qr.getPath() + File.separator))
            ? image
            : null;
    }

    private static File allowedBarcodePhoto(Context context, String path) throws Exception {
        File photo = new File(path).getCanonicalFile();
        File photosDir = new File(context.getFilesDir(), BARCODE_PHOTOS_DIR).getCanonicalFile();
        return photo.getPath().startsWith(photosDir.getPath() + File.separator) ? photo : null;
    }

    private static File createStagedFile(File stagingCanonical, String safeName) throws IOException {
        File target = new File(stagingCanonical, safeName);
        ensureInsideDir(stagingCanonical, target);
        return target;
    }

    private static void ensureInsideDir(File dirCanonical, File candidate) throws IOException {
        File candidateCanonical = candidate.getCanonicalFile();
        if (!candidateCanonical.getPath().startsWith(dirCanonical.getPath() + File.separator)) {
            throw new SecurityException("Đường dẫn tệp không hợp lệ.");
        }
    }

    private static String readFileUtf8(File file, long maxBytes) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            copyBounded(in, out, maxBytes);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void writeFileAtomically(File target, byte[] bytes) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory()) {
            parent.mkdirs();
        }
        File tmp = new File(parent, target.getName() + ".tmp." + UUID.randomUUID());
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp, false)) {
                fos.write(bytes);
                fos.getFD().sync();
            }
            if (!tmp.renameTo(target)) {
                try (FileOutputStream fallback = new FileOutputStream(target, false)) {
                    fallback.write(bytes);
                    fallback.getFD().sync();
                }
            }
        } finally {
            if (tmp.exists()) {
                tmp.delete();
            }
        }
    }

    private static void deleteRecursive(File target) {
        if (target == null || !target.exists()) return;
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        target.delete();
    }

    private static String stringValue(Object val) {
        return val == null ? "" : val.toString().trim();
    }

    private static long copyBounded(InputStream input, OutputStream output, long limit) throws Exception {
        byte[] buffer = new byte[8192];
        long copied = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            copied += count;
            if (copied > limit) {
                throw new IllegalArgumentException("Ảnh hoặc danh sách trong bản sao quá lớn.");
            }
            output.write(buffer, 0, count);
        }
        return copied;
    }
}
