package com.example.call_log_manager;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.Uri;
import android.util.Log;

import androidx.core.content.FileProvider;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

final class PaymentQrShareManager {
    private static final String TAG = "PaymentQrShareManager";
    private static final String PREFS = "payment_account";
    private static final String KEY_USE_OFFLINE_DYNAMIC_VIETQR = "use_offline_dynamic_vietqr";
    private static final String KEY_PREFILL_QR_AMOUNT = "prefill_qr_amount";
    private static final ConcurrentHashMap<String, CountDownLatch> QR_PREPARATIONS = new ConcurrentHashMap<>();
    private static final String ZALO_PACKAGE = "com.zing.zalo";
    private static final long MAX_QR_IMAGE_BYTES = 5L * 1024 * 1024;
    private static final int QR_QUIET_ZONE_MODULES = 4;

    static final class BankConfig {
        final String bankName;
        final String bankBin;
        final String bankId;
        final String accountNumber;
        final String accountName;
        final boolean verified;
        final boolean useOfflineDynamicVietQr;
        final boolean prefillQrAmount;

        BankConfig(
            String bankName,
            String bankBin,
            String bankId,
            String accountNumber,
            String accountName,
            boolean verified,
            boolean useOfflineDynamicVietQr
        ) {
            this(
                bankName,
                bankBin,
                bankId,
                accountNumber,
                accountName,
                verified,
                useOfflineDynamicVietQr,
                true
            );
        }

        BankConfig(
            String bankName,
            String bankBin,
            String bankId,
            String accountNumber,
            String accountName,
            boolean verified,
            boolean useOfflineDynamicVietQr,
            boolean prefillQrAmount
        ) {
            this.bankName = bankName == null ? "" : bankName.trim();
            this.bankBin = VietQrEmvGenerator.sanitizeBankBin(bankBin);
            this.bankId = bankId == null ? "" : bankId.trim();
            this.accountNumber = accountNumber == null ? "" : accountNumber.trim();
            this.accountName = accountName == null ? "" : accountName.trim();
            this.verified = verified;
            this.useOfflineDynamicVietQr = useOfflineDynamicVietQr;
            this.prefillQrAmount = prefillQrAmount;
        }

        boolean canGenerateOfflineVietQr() {
            return bankBin.length() == 6 && !accountNumber.isEmpty();
        }

        boolean isOnlineConfigured() {
            return verified && !bankId.isEmpty() && !accountNumber.isEmpty() && !accountName.isEmpty();
        }

        boolean isVerifiedForZalo() {
            return verified && !accountNumber.isEmpty() && !accountName.isEmpty()
                && (canGenerateOfflineVietQr() || !bankId.isEmpty());
        }
    }

    static final class OfflineQrPreviewResult {
        final byte[] pngBytes;
        final String payload;
        final boolean isDynamic;

        OfflineQrPreviewResult(byte[] pngBytes, String payload, boolean isDynamic) {
            this.pngBytes = pngBytes;
            this.payload = payload;
            this.isDynamic = isDynamic;
        }
    }

    private PaymentQrShareManager() {}

    static Map<String, Object> getSettings(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String bankName = prefs.getString("bank_name", "");
        String bankBin = prefs.getString("bank_bin", "");
        String bankId = prefs.getString("bank_id", "");
        String accountNumber = prefs.getString("account_number", "");
        String accountName = prefs.getString("account_name", "");
        boolean verified = prefs.getBoolean("verified", false);
        boolean useOfflineDynamicVietQr = prefs.getBoolean(KEY_USE_OFFLINE_DYNAMIC_VIETQR, true);
        boolean prefillQrAmount = prefs.getBoolean(KEY_PREFILL_QR_AMOUNT, true);

        Map<String, Object> settings = new HashMap<>();
        settings.put("bankName", bankName);
        settings.put("bankBin", bankBin);
        settings.put("bankId", bankId);
        settings.put("accountNumber", accountNumber);
        settings.put("accountName", accountName);
        settings.put("verified", verified);
        settings.put("useOfflineDynamicVietQr", useOfflineDynamicVietQr);
        settings.put("prefillQrAmount", prefillQrAmount);
        return settings;
    }

    static BankConfig getBankConfig(Context context) {
        Map<String, Object> settings = getSettings(context);
        boolean prefillQrAmount = !settings.containsKey("prefillQrAmount")
            || Boolean.TRUE.equals(settings.get("prefillQrAmount"));
        return new BankConfig(
            String.valueOf(settings.get("bankName")),
            String.valueOf(settings.get("bankBin")),
            String.valueOf(settings.get("bankId")),
            String.valueOf(settings.get("accountNumber")),
            String.valueOf(settings.get("accountName")),
            Boolean.TRUE.equals(settings.get("verified")),
            Boolean.TRUE.equals(settings.get("useOfflineDynamicVietQr")),
            prefillQrAmount
        );
    }

    static boolean saveSettings(
        Context context,
        String bankName,
        String bankBin,
        String bankId,
        String accountNumber,
        String accountName,
        boolean verified
    ) {
        return saveSettings(
            context,
            bankName,
            bankBin,
            bankId,
            accountNumber,
            accountName,
            verified,
            true,
            true
        );
    }

    static boolean saveSettings(
        Context context,
        String bankName,
        String bankBin,
        String bankId,
        String accountNumber,
        String accountName,
        boolean verified,
        boolean useOfflineDynamicVietQr
    ) {
        return saveSettings(
            context,
            bankName,
            bankBin,
            bankId,
            accountNumber,
            accountName,
            verified,
            useOfflineDynamicVietQr,
            true
        );
    }

    static boolean saveSettings(
        Context context,
        String bankName,
        String bankBin,
        String bankId,
        String accountNumber,
        String accountName,
        boolean verified,
        boolean useOfflineDynamicVietQr,
        boolean prefillQrAmount
    ) {
        String cleanBin = bankBin == null ? "" : bankBin.replaceAll("\\D", "");
        String cleanAccount = accountNumber == null ? "" : accountNumber.trim();
        String cleanName = accountName == null ? "" : accountName.trim();
        String effectiveBankId = (bankId == null || bankId.trim().isEmpty()) ? cleanBin : bankId.trim();
        if (cleanBin.length() != 6 || !cleanAccount.matches("[A-Za-z0-9]{4,19}")
            || cleanName.isEmpty() || effectiveBankId.isEmpty()) {
            return false;
        }

        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("bank_name", bankName == null ? "" : bankName.trim())
            .putString("bank_bin", cleanBin)
            .putString("bank_id", effectiveBankId)
            .putString("account_number", cleanAccount)
            .putString("account_name", cleanName)
            .putBoolean("verified", verified)
            .putBoolean(KEY_USE_OFFLINE_DYNAMIC_VIETQR, useOfflineDynamicVietQr)
            .putBoolean(KEY_PREFILL_QR_AMOUNT, prefillQrAmount)
            .apply();
        return true;
    }

    static String createAccountOnlyQrUrl(
        String bankId,
        String accountNumber,
        String accountName
    ) throws Exception {
        String cleanBank = bankId == null ? "" : bankId.trim();
        String cleanAccount = accountNumber == null ? "" : accountNumber.trim();
        String cleanName = accountName == null ? "" : accountName.trim();
        if (cleanBank.isEmpty() || cleanAccount.isEmpty() || cleanName.isEmpty()) {
            throw new IllegalArgumentException("Thiếu ngân hàng hoặc thông tin tài khoản.");
        }

        // No amount or transfer-memo query parameter is added: the QR only identifies
        // the configured destination account.
        String encodedName = URLEncoder.encode(cleanName, StandardCharsets.UTF_8.name());
        return "https://img.vietqr.io/image/" + Uri.encode(cleanBank) + "-"
            + Uri.encode(cleanAccount) + "-qr_only.png?accountName=" + encodedName;
    }

    /**
     * Generates a crisp pixel-aligned square VietQR PNG (quiet zone >= 4 modules) in memory
     * for instant offline preview in PaymentAccountSettingsScreen.
     */
    static OfflineQrPreviewResult renderOfflineVietQrPreviewBytes(
        BankConfig bankConfig,
        long amountVnd,
        String orderCode
    ) throws Exception {
        if (bankConfig == null || !bankConfig.canGenerateOfflineVietQr()) {
            throw new IllegalArgumentException("Thiếu mã BIN ngân hàng hoặc số tài khoản.");
        }
        String payload = VietQrEmvGenerator.buildPayload(
            bankConfig.bankBin,
            bankConfig.accountNumber,
            amountVnd,
            orderCode
        );
        boolean[][] matrix = QrCodeMatrixEncoder.encode(payload);
        Bitmap qrBitmap = renderQrMatrixBitmap(matrix, 560, QR_QUIET_ZONE_MODULES);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
            if (!qrBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw new IllegalStateException("Không tạo được ảnh xem trước VietQR.");
            }
            return new OfflineQrPreviewResult(out.toByteArray(), payload, amountVnd > 0L);
        } finally {
            qrBitmap.recycle();
        }
    }

    /**
     * Renders a crisp, high-contrast offline VietQR transfer card (quiet zone >= 4 modules,
     * sharp pixel-aligned QR, bank/account header, bold VND amount when > 0, and transfer memo)
     * and saves it into {@code cacheDir/payment_qr/}.
     */
    static File renderOfflineVietQrCard(
        Context context,
        BankConfig bankConfig,
        long amountVnd,
        String transferMemo
    ) throws Exception {
        return renderOfflineVietQrCard(
            context,
            bankConfig,
            amountVnd,
            transferMemo,
            bankConfig == null || bankConfig.prefillQrAmount
        );
    }

    /**
     * Renders an offline VietQR card where {@code displayAmountVnd} is always printed on the card
     * header for customer reference when {@code > 0}, while {@code embedAmountInQr} controls whether
     * Tag 54 (transaction amount) is encoded into the QR payload itself.
     */
    static File renderOfflineVietQrCard(
        Context context,
        BankConfig bankConfig,
        long displayAmountVnd,
        String transferMemo,
        boolean embedAmountInQr
    ) throws Exception {
        return renderOfflineVietQrCard(
            context,
            bankConfig,
            displayAmountVnd,
            transferMemo,
            embedAmountInQr,
            1
        );
    }

    static File renderOfflineVietQrCard(
        Context context,
        BankConfig bankConfig,
        long displayAmountVnd,
        String transferMemo,
        boolean embedAmountInQr,
        int orderCount
    ) throws Exception {
        if (context == null) {
            throw new IllegalArgumentException("Context không hợp lệ.");
        }
        if (bankConfig == null || !bankConfig.canGenerateOfflineVietQr()) {
            throw new IllegalArgumentException("Thiếu mã BIN ngân hàng hoặc số tài khoản.");
        }

        File directory = prepareQrCacheDirectory(context);
        long qrPayloadAmountVnd = (embedAmountInQr && displayAmountVnd > 0L) ? displayAmountVnd : 0L;
        String payload = VietQrEmvGenerator.buildPayload(
            bankConfig.bankBin,
            bankConfig.accountNumber,
            qrPayloadAmountVnd,
            transferMemo
        );
        String sanitizedMemo = VietQrEmvGenerator.sanitizeMemo(transferMemo);
        boolean[][] matrix = QrCodeMatrixEncoder.encode(payload);

        File outputFile = new File(directory, "offline-vietqr-" + UUID.randomUUID() + ".png");
        final int width = 900;
        final int height = 1280;
        Bitmap card = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(card);
            canvas.drawColor(Color.WHITE);

            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
            paint.setColor(Color.rgb(28, 43, 58));
            paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            paint.setTextSize(40f);
            String title = qrPayloadAmountVnd > 0L ? "VietQR Chuyển khoản nhanh" : "Thông tin chuyển khoản";
            drawCenteredText(canvas, paint, title, width / 2f, 76f, width - 96f);

            float nextY = 122f;
            if (displayAmountVnd > 0L) {
                paint.setColor(Color.rgb(90, 102, 115));
                paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
                paint.setTextSize(28f);
                String amountLabel = orderCount >= 2
                    ? ("Số tiền cần chuyển (" + orderCount + " đơn)")
                    : "Số tiền cần chuyển";
                drawCenteredText(canvas, paint, amountLabel, width / 2f, nextY, width - 96f);

                paint.setColor(Color.rgb(21, 101, 192));
                paint.setTypeface(Typeface.create("sans-serif-bold", Typeface.NORMAL));
                paint.setTextSize(62f);
                String formattedAmount = SmsReplyMatcher.formatVndDots(displayAmountVnd) + " đ";
                drawCenteredText(canvas, paint, formattedAmount, width / 2f, nextY + 72f, width - 96f);
                nextY += 126f;
            }

            paint.setColor(Color.rgb(45, 55, 66));
            paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            paint.setTextSize(29f);
            String displayBank = bankConfig.bankName.isEmpty()
                ? ("Ngân hàng BIN " + bankConfig.bankBin)
                : bankConfig.bankName;
            drawCenteredText(canvas, paint, displayBank, width / 2f, nextY, width - 96f);
            nextY += 42f;

            paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            paint.setTextSize(27f);
            if (!bankConfig.accountName.isEmpty()) {
                drawCenteredText(canvas, paint, bankConfig.accountName, width / 2f, nextY, width - 96f);
                nextY += 40f;
            }
            paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            drawCenteredText(canvas, paint, bankConfig.accountNumber, width / 2f, nextY, width - 96f);
            nextY += 38f;

            if (!sanitizedMemo.isEmpty()) {
                paint.setColor(Color.rgb(0, 105, 92));
                paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                paint.setTextSize(26f);
                drawCenteredText(
                    canvas,
                    paint,
                    "Nội dung CK: " + sanitizedMemo,
                    width / 2f,
                    nextY,
                    width - 96f
                );
                nextY += 24f;
            }

            // Crisp pixel-aligned QR container box with >= 4 module quiet zone
            float boxTop = Math.max(404f, nextY + 14f);
            float boxSize = 716f;
            float boxLeft = (width - boxSize) / 2f;
            float boxRight = boxLeft + boxSize;
            float boxBottom = boxTop + boxSize;

            Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            borderPaint.setColor(Color.rgb(220, 228, 236));
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(3f);
            canvas.drawRoundRect(new RectF(boxLeft, boxTop, boxRight, boxBottom), 20f, 20f, borderPaint);

            int qrSize = matrix.length;
            int totalModules = qrSize + QR_QUIET_ZONE_MODULES * 2;
            int innerAvailablePx = (int) (boxSize - 24f);
            int modulePx = Math.max(4, innerAvailablePx / totalModules);
            int drawnQrTotalPx = totalModules * modulePx;
            int originX = Math.round(boxLeft + (boxSize - drawnQrTotalPx) / 2f);
            int originY = Math.round(boxTop + (boxSize - drawnQrTotalPx) / 2f);

            Paint whitePaint = new Paint(0);
            whitePaint.setColor(Color.WHITE);
            whitePaint.setStyle(Paint.Style.FILL);
            canvas.drawRect(
                originX,
                originY,
                originX + drawnQrTotalPx,
                originY + drawnQrTotalPx,
                whitePaint
            );

            Paint darkPaint = new Paint(0);
            darkPaint.setColor(Color.BLACK);
            darkPaint.setStyle(Paint.Style.FILL);
            int matrixOriginX = originX + QR_QUIET_ZONE_MODULES * modulePx;
            int matrixOriginY = originY + QR_QUIET_ZONE_MODULES * modulePx;
            for (int r = 0; r < qrSize; r++) {
                int top = matrixOriginY + r * modulePx;
                int bottom = top + modulePx;
                for (int c = 0; c < qrSize; c++) {
                    if (matrix[r][c]) {
                        int left = matrixOriginX + c * modulePx;
                        canvas.drawRect(left, top, left + modulePx, bottom, darkPaint);
                    }
                }
            }

            paint.setColor(Color.rgb(90, 102, 115));
            paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            paint.setTextSize(23f);
            String footerText;
            if (qrPayloadAmountVnd > 0L) {
                footerText = sanitizedMemo.isEmpty()
                    ? "Mã VietQR động (offline) · tự điền sẵn số tiền"
                    : "Mã VietQR động (offline) · tự điền sẵn số tiền & nội dung";
            } else {
                footerText = sanitizedMemo.isEmpty()
                    ? "Mã VietQR tài khoản (offline) · khách tự nhập số tiền"
                    : "Mã VietQR offline · tự điền nội dung, khách tự nhập số tiền";
            }
            drawCenteredText(canvas, paint, footerText, width / 2f, Math.min(height - 36f, boxBottom + 56f), width - 64f);

            try (FileOutputStream output = new FileOutputStream(outputFile)) {
                if (!card.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    throw new IllegalStateException("Không tạo được ảnh chuyển khoản.");
                }
                output.flush();
            }
            return outputFile;
        } catch (Exception error) {
            outputFile.delete();
            throw error;
        } finally {
            card.recycle();
        }
    }

    private static Bitmap renderQrMatrixBitmap(
        boolean[][] matrix,
        int targetSizePx,
        int quietZoneModules
    ) {
        int qrSize = matrix.length;
        int totalModules = qrSize + quietZoneModules * 2;
        int modulePx = Math.max(4, targetSizePx / totalModules);
        int bitmapSize = totalModules * modulePx;
        Bitmap bitmap = Bitmap.createBitmap(bitmapSize, bitmapSize, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(Color.WHITE);

        Paint darkPaint = new Paint(0);
        darkPaint.setColor(Color.BLACK);
        darkPaint.setStyle(Paint.Style.FILL);
        int offset = quietZoneModules * modulePx;
        for (int r = 0; r < qrSize; r++) {
            int top = offset + r * modulePx;
            int bottom = top + modulePx;
            for (int c = 0; c < qrSize; c++) {
                if (matrix[r][c]) {
                    int left = offset + c * modulePx;
                    canvas.drawRect(left, top, left + modulePx, bottom, darkPaint);
                }
            }
        }
        return bitmap;
    }

    static String createZaloSession(
        Context context,
        String phone,
        String amount
    ) throws Exception {
        BankConfig config = getBankConfig(context);
        boolean qrConfigured = config.isVerifiedForZalo();
        String trackingMessage = "Số tiền cần chuyển: " + amount + " VND. ";
        if (qrConfigured) {
            if (config.useOfflineDynamicVietQr && config.canGenerateOfflineVietQr()) {
                if (config.prefillQrAmount) {
                    trackingMessage += "Quét mã VietQR động để chuyển tới " + config.bankName
                        + " · " + config.accountNumber + ".";
                } else {
                    trackingMessage += "Quét mã VietQR offline (tự điền nội dung CK, khách tự nhập số tiền) để chuyển tới "
                        + config.bankName + " · " + config.accountNumber + ".";
                }
            } else {
                trackingMessage += "Quét QR tĩnh để nhận " + config.bankName
                    + " · " + config.accountNumber + ". Khách tự nhập số tiền khi quét.";
            }
        } else {
            trackingMessage += "Chưa có QR tài khoản đã xác nhận trên thiết bị này.";
        }
        String id = PaymentTrackingStore.createZaloSession(
            context,
            phone,
            amount,
            trackingMessage
        );
        if (id.isEmpty()) {
            throw new IllegalStateException("Không lưu được khoản theo dõi Zalo.");
        }
        if (qrConfigured) QR_PREPARATIONS.put(id, new CountDownLatch(1));
        PaymentTrackingEventBus.notifyRecordsChanged();
        FloatingWindowService.refreshPaymentQueueIfVisible();
        return id;
    }

    private static String resolveRecordTransferMemo(org.json.JSONObject record) {
        if (record == null) return "";
        String stored = record.optString("transferMemo", "").trim();
        if (!stored.isEmpty()) {
            return stored;
        }
        return VietQrEmvGenerator.buildTransferMemo(
            record.optString("phone", ""),
            record.optString("orderCode", ""),
            record.optLong("createdAt", System.currentTimeMillis())
        );
    }

    static void prepareAccountQrForZalo(Context context, String id, String amount) {
        CountDownLatch preparation = QR_PREPARATIONS.get(id);
        try {
            BankConfig config = getBankConfig(context);
            if (config.isVerifiedForZalo()) {
                org.json.JSONObject record = PaymentTrackingStore.findRecord(context, id);
                String transferMemo = resolveRecordTransferMemo(record);
                long amountVnd = SmsReplyMatcher.parseVndAmountString(amount);

                if (config.useOfflineDynamicVietQr && config.canGenerateOfflineVietQr()) {
                    File offlineCard = renderOfflineVietQrCard(
                        context,
                        config,
                        amountVnd,
                        transferMemo,
                        config.prefillQrAmount
                    );
                    if (!PaymentTrackingStore.setZaloQrImagePath(
                        context,
                        id,
                        offlineCard.getAbsolutePath()
                    )) {
                        offlineCard.delete();
                        throw new IllegalStateException("Không lưu được ảnh QR chuyển khoản.");
                    }
                } else {
                    File directory = prepareQrCacheDirectory(context);
                    String qrUrl = createAccountOnlyQrUrl(
                        config.bankId,
                        config.accountNumber,
                        config.accountName
                    );
                    File sourceQrFile = new File(directory, "account-" + sha256(qrUrl) + ".png");
                    String fileToken = UUID.randomUUID().toString();
                    File transferCardFile = new File(directory, "zalo-transfer-" + fileToken + ".png");
                    try {
                        boolean cachedQr = sourceQrFile.isFile() && sourceQrFile.length() > 0;
                        if (!cachedQr) {
                            downloadImage(qrUrl, sourceQrFile);
                        }
                        try {
                            createTransferCard(
                                sourceQrFile,
                                transferCardFile,
                                config.bankName,
                                config.accountNumber,
                                config.accountName,
                                amount
                            );
                        } catch (Exception cachedImageError) {
                            if (!cachedQr) throw cachedImageError;
                            sourceQrFile.delete();
                            downloadImage(qrUrl, sourceQrFile);
                            createTransferCard(
                                sourceQrFile,
                                transferCardFile,
                                config.bankName,
                                config.accountNumber,
                                config.accountName,
                                amount
                            );
                        }
                        if (!PaymentTrackingStore.setZaloQrImagePath(
                            context,
                            id,
                            transferCardFile.getAbsolutePath()
                        )) {
                            throw new IllegalStateException("Không lưu được ảnh QR chuyển khoản.");
                        }
                    } catch (Exception onlineError) {
                        transferCardFile.delete();
                        // Automatic offline fallback whenever img.vietqr.io download fails!
                        if (config.canGenerateOfflineVietQr()) {
                            Log.w(TAG, "Online VietQR failed; falling back to offline VietQR", onlineError);
                            File fallbackCard = renderOfflineVietQrCard(
                                context,
                                config,
                                amountVnd,
                                transferMemo,
                                config.prefillQrAmount
                            );
                            if (!PaymentTrackingStore.setZaloQrImagePath(
                                context,
                                id,
                                fallbackCard.getAbsolutePath()
                            )) {
                                fallbackCard.delete();
                            }
                        } else {
                            Log.w(TAG, "QR was not prepared; continue opening the customer's Zalo chat", onlineError);
                        }
                    }
                }
            }
        } catch (Exception error) {
            Log.w(TAG, "QR was not prepared; continue opening the customer's Zalo chat", error);
        } finally {
            if (preparation != null) {
                preparation.countDown();
                QR_PREPARATIONS.remove(id, preparation);
            }
        }
        PaymentTrackingEventBus.notifyRecordsChanged();
        FloatingWindowService.refreshPaymentQueueIfVisible();
    }

    static String awaitZaloQrImage(Context context, String id, long timeoutMillis) {
        CountDownLatch preparation = QR_PREPARATIONS.remove(id);
        if (preparation != null) {
            try {
                preparation.await(timeoutMillis, TimeUnit.MILLISECONDS);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        }
        org.json.JSONObject record = PaymentTrackingStore.findRecord(context, id);
        if (record == null) return "";

        String existingPath = record.optString("qrImagePath", "");
        BankConfig config = getBankConfig(context);
        String orderCode = record.optString("orderCode", "").trim();
        int orderCount = PaymentTrackingStore.getEffectiveOrderCount(record);
        String transferMemo = resolveRecordTransferMemo(record);
        long amountVnd = SmsReplyMatcher.parseVndAmountString(record.optString("amount", ""));

        // If offline VietQR is active and an orderCode/multi-POD was just scanned (or card missing),
        // regenerate locally in < 50ms so Tag 62/08 carries the latest transferMemo
        // ("4sdt - orderCode - HH-mm-ss"), header reflects orderCount, and Tag 54 follows prefillQrAmount!
        if (config.verified && config.useOfflineDynamicVietQr && config.canGenerateOfflineVietQr()
            && (!orderCode.isEmpty() || orderCount > 1 || existingPath.isEmpty())) {
            try {
                File dynamicCard = renderOfflineVietQrCard(
                    context,
                    config,
                    amountVnd,
                    transferMemo,
                    config.prefillQrAmount,
                    orderCount
                );
                if (PaymentTrackingStore.setZaloQrImagePath(context, id, dynamicCard.getAbsolutePath())) {
                    if (!existingPath.isEmpty() && !existingPath.equals(dynamicCard.getAbsolutePath())) {
                        new File(existingPath).delete();
                    }
                    PaymentTrackingEventBus.notifyRecordsChanged();
                    return dynamicCard.getAbsolutePath();
                } else {
                    dynamicCard.delete();
                }
            } catch (Exception error) {
                Log.w(TAG, "Could not refresh offline VietQR with updated transferMemo", error);
            }
        } else if (config.isOnlineConfigured() && orderCount > 1) {
            try {
                File directory = prepareQrCacheDirectory(context);
                String qrUrl = createAccountOnlyQrUrl(
                    config.bankId,
                    config.accountNumber,
                    config.accountName
                );
                File sourceQrFile = new File(directory, "account-" + sha256(qrUrl) + ".png");
                if (sourceQrFile.isFile() && sourceQrFile.length() > 0) {
                    File refreshedCard = new File(directory, "zalo-transfer-" + UUID.randomUUID() + ".png");
                    createTransferCard(
                        sourceQrFile,
                        refreshedCard,
                        config.bankName,
                        config.accountNumber,
                        config.accountName,
                        record.optString("amount", ""),
                        orderCount
                    );
                    if (PaymentTrackingStore.setZaloQrImagePath(context, id, refreshedCard.getAbsolutePath())) {
                        if (!existingPath.isEmpty() && !existingPath.equals(refreshedCard.getAbsolutePath())) {
                            new File(existingPath).delete();
                        }
                        PaymentTrackingEventBus.notifyRecordsChanged();
                        return refreshedCard.getAbsolutePath();
                    } else {
                        refreshedCard.delete();
                    }
                }
            } catch (Exception error) {
                Log.w(TAG, "Could not refresh online QR card with multi-order label", error);
            }
        }
        return existingPath;
    }

    static void copyTransferCardToZaloClipboard(Context context, String imagePath) throws Exception {
        if (imagePath == null || imagePath.trim().isEmpty()) {
            throw new IllegalArgumentException("Không có ảnh QR để sao chép.");
        }
        File imageFile = new File(imagePath);
        if (!imageFile.isFile()) throw new IllegalStateException("Ảnh QR không còn trên thiết bị.");
        ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) throw new IllegalStateException("Không truy cập được bộ nhớ tạm.");

        Uri imageUri = FileProvider.getUriForFile(
            context,
            context.getPackageName() + ".timemark.fileprovider",
            imageFile
        );
        context.grantUriPermission(
            ZALO_PACKAGE,
            imageUri,
            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
        );
        clipboard.setPrimaryClip(ClipData.newUri(
            context.getContentResolver(),
            "QR và số tiền chuyển khoản",
            imageUri
        ));
    }

    private static File prepareQrCacheDirectory(Context context) {
        File directory = new File(context.getCacheDir(), "payment_qr");
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IllegalStateException("Không tạo được thư mục đệm mã QR.");
        }
        File[] cachedImages = directory.listFiles();
        if (cachedImages != null) {
            long staleBefore = System.currentTimeMillis() - 24L * 60L * 60L * 1000L;
            for (File cachedImage : cachedImages) {
                if (cachedImage.isFile() && cachedImage.lastModified() < staleBefore) {
                    cachedImage.delete();
                }
            }
        }
        return directory;
    }

    private static void createTransferCard(
        File qrFile,
        File outputFile,
        String bankName,
        String accountNumber,
        String accountName,
        String amount
    ) throws Exception {
        createTransferCard(qrFile, outputFile, bankName, accountNumber, accountName, amount, 1);
    }

    private static void createTransferCard(
        File qrFile,
        File outputFile,
        String bankName,
        String accountNumber,
        String accountName,
        String amount,
        int orderCount
    ) throws Exception {
        Bitmap qrBitmap = BitmapFactory.decodeFile(qrFile.getAbsolutePath());
        if (qrBitmap == null) throw new IllegalStateException("Không đọc được mã QR ngân hàng.");

        final int width = 900;
        final int height = 1240;
        Bitmap card = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(card);
            canvas.drawColor(Color.WHITE);

            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
            paint.setColor(Color.rgb(28, 43, 58));
            paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            paint.setTextSize(42f);
            drawCenteredText(canvas, paint, "Thông tin chuyển khoản", width / 2f, 82f, width - 96f);

            paint.setColor(Color.rgb(90, 102, 115));
            paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            paint.setTextSize(30f);
            String amountLabel = orderCount >= 2
                ? ("Số tiền cần chuyển (" + orderCount + " đơn)")
                : "Số tiền cần chuyển";
            drawCenteredText(canvas, paint, amountLabel, width / 2f, 145f, width - 96f);

            paint.setColor(Color.rgb(21, 101, 192));
            paint.setTypeface(Typeface.create("sans-serif-bold", Typeface.NORMAL));
            paint.setTextSize(62f);
            drawCenteredText(canvas, paint, amount + " đ", width / 2f, 220f, width - 96f);

            paint.setColor(Color.rgb(45, 55, 66));
            paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            paint.setTextSize(29f);
            drawCenteredText(canvas, paint, bankName, width / 2f, 278f, width - 96f);

            paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            paint.setTextSize(27f);
            drawCenteredText(canvas, paint, accountName, width / 2f, 322f, width - 96f);
            drawCenteredText(canvas, paint, accountNumber, width / 2f, 363f, width - 96f);

            Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            borderPaint.setColor(Color.rgb(232, 236, 240));
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(3f);
            canvas.drawRoundRect(new RectF(82f, 390f, 818f, 1126f), 20f, 20f, borderPaint);
            canvas.drawBitmap(qrBitmap, null, new RectF(92f, 400f, 808f, 1116f), null);

            paint.setColor(Color.rgb(90, 102, 115));
            paint.setTextSize(23f);
            drawCenteredText(
                canvas,
                paint,
                "QR không cài sẵn số tiền · khách tự nhập khi quét",
                width / 2f,
                1184f,
                width - 64f
            );

            try (FileOutputStream output = new FileOutputStream(outputFile)) {
                if (!card.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    throw new IllegalStateException("Không tạo được ảnh chuyển khoản.");
                }
                output.flush();
            }
        } finally {
            qrBitmap.recycle();
            card.recycle();
        }
    }

    private static void drawCenteredText(
        Canvas canvas,
        Paint paint,
        String text,
        float centerX,
        float baselineY,
        float maximumWidth
    ) {
        String value = text == null ? "" : text;
        float originalSize = paint.getTextSize();
        while (paint.measureText(value) > maximumWidth && paint.getTextSize() > 18f) {
            paint.setTextSize(paint.getTextSize() - 1f);
        }
        canvas.drawText(value, centerX - paint.measureText(value) / 2f, baselineY, paint);
        paint.setTextSize(originalSize);
    }

    private static void downloadImage(String imageUrl, File destination) throws Exception {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(imageUrl);
            if (!"https".equalsIgnoreCase(url.getProtocol())) {
                throw new SecurityException("Liên kết tải ảnh QR bắt buộc dùng HTTPS.");
            }
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(4_000);
            connection.setReadTimeout(6_000);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Accept", "image/png,image/*;q=0.9,*/*;q=0.5");
            int status = connection.getResponseCode();
            String contentType = connection.getContentType();
            if (status != HttpURLConnection.HTTP_OK || contentType == null
                || !contentType.toLowerCase(Locale.ROOT).startsWith("image/")) {
                throw new IllegalStateException("Không tải được ảnh mã QR.");
            }
            long contentLength = connection.getContentLengthLong();
            if (contentLength > MAX_QR_IMAGE_BYTES) {
                throw new IllegalStateException("Ảnh QR vượt quá giới hạn 5 MiB.");
            }
            try (InputStream input = connection.getInputStream();
                 FileOutputStream output = new FileOutputStream(destination)) {
                byte[] buffer = new byte[8192];
                long totalBytes = 0L;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    totalBytes += count;
                    if (totalBytes > MAX_QR_IMAGE_BYTES) {
                        throw new IllegalStateException("Ảnh QR vượt quá giới hạn 5 MiB.");
                    }
                    output.write(buffer, 0, count);
                }
            }
            if (destination.length() == 0) throw new IllegalStateException("Ảnh QR tải về bị trống.");
        } catch (Exception error) {
            Log.e(TAG, "Could not download VietQR image", error);
            destination.delete();
            throw error;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String sha256(String value) throws Exception {
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder output = new StringBuilder(digest.length * 2);
        for (byte item : digest) output.append(String.format(Locale.ROOT, "%02x", item & 0xff));
        return output.toString();
    }
}
