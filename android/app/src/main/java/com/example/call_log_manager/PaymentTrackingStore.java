package com.example.call_log_manager;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

final class PaymentTrackingStore {
    static final String STATUS_PENDING = "pending";
    static final String STATUS_RECEIVED = "received";
    static final String STATUS_DONE = "done";

    private static final String PREFS_NAME = "payment_tracking";
    private static final String KEY_RECORDS = "records";
    private static final String KEY_MIGRATED = "records_migrated_to_sqlite";
    private static final String KEY_BANK_SMS_MATCH_ENABLED = "bank_sms_match_enabled";
    private static final String KEY_BANK_SMS_MATCH_SENDERS = "bank_sms_match_senders";
    private static final String KEY_BANK_NOTIF_MATCH_ENABLED = "bank_notif_match_enabled";
    private static final String KEY_BANK_NOTIF_MATCH_PACKAGES = "bank_notif_match_packages";
    private static final String KEY_BANK_NOTIF_EXTRA_ACCOUNTS = "bank_notif_extra_accounts";
    private static final int MAX_CUSTOM_BANK_SENDERS = 50;
    private static final int MAX_BANK_SENDER_LENGTH = 32;
    private static final int MAX_BANK_NOTIF_PACKAGES = 50;
    private static final int MAX_EXTRA_BANK_ACCOUNTS = 10;
    private static final int MAX_PREVIOUS_TRANSFER_MEMOS = 5;
    private static final int MAX_OPEN_UNMATCHED_CREDITS = 50;
    private static final long CROSS_CHANNEL_DEDUP_WINDOW_MS = 3L * 60L * 1000L;
    private static final long REVERSE_MATCH_WINDOW_MS = 45L * 60L * 1000L;
    private static final long UNMATCHED_CREDIT_TTL_MS = 24L * 60L * 60L * 1000L;
    private static final String DATABASE_NAME = "payment_tracking.db";
    private static final int DB_VERSION = 5;
    private static final String TABLE = "records";
    private static final String TABLE_UNMATCHED_CREDITS = "unmatched_bank_credits";
    private static final String CREDIT_STATUS_OPEN = "open";
    private static final String CREDIT_STATUS_LINKED = "linked";
    private static final String CREDIT_STATUS_DISMISSED = "dismissed";
    private static final String CREDIT_STATUS_MATCHED_DEDUP = "matched_dedup";
    private static final Pattern EXTRA_ACCOUNT_PATTERN = Pattern.compile("^[A-Za-z0-9]{4,19}$");
    private static final Pattern NON_DIGITS_PATTERN = Pattern.compile("\\D");
    private static final Pattern SHA256_HEX_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
    private static final long MAX_TIMEMARK_POD_BYTES = 20L * 1024L * 1024L;
    private static DatabaseHelper helper;
    private static volatile boolean isMigrated = false;

    private PaymentTrackingStore() {}

    static final class PodItem {
        final String orderCode;
        final String imagePath;
        final long capturedAt;

        PodItem(String orderCode, String imagePath, long capturedAt) {
            this.orderCode = orderCode == null ? "" : orderCode.trim();
            this.imagePath = imagePath == null ? "" : imagePath.trim();
            this.capturedAt = Math.max(0L, capturedAt);
        }
    }

    static List<PodItem> getPodItemsList(JSONObject record) {
        List<PodItem> items = new ArrayList<>();
        if (record == null) return items;
        JSONArray rawArray = record.optJSONArray("podItems");
        if (rawArray != null && rawArray.length() > 0) {
            for (int i = 0; i < rawArray.length(); i++) {
                JSONObject obj = rawArray.optJSONObject(i);
                if (obj == null) continue;
                String code = obj.optString("orderCode", "").trim();
                String path = obj.optString("imagePath", "").trim();
                long ts = obj.optLong("capturedAt", 0L);
                if (!code.isEmpty() || !path.isEmpty()) {
                    items.add(new PodItem(code, path, ts));
                }
            }
        }
        if (items.isEmpty()) {
            String legacyCode = record.optString("orderCode", "").trim();
            String legacyPath = record.optString("imagePath", "").trim();
            long legacyTs = record.optLong("capturedAt", 0L);
            if (!legacyCode.isEmpty() || !legacyPath.isEmpty()) {
                items.add(new PodItem(legacyCode, legacyPath, legacyTs));
            }
        }
        return items;
    }

    static List<String> getAllOrderCodes(JSONObject record) {
        LinkedHashSet<String> codes = new LinkedHashSet<>();
        if (record == null) return new ArrayList<>();
        String primary = record.optString("orderCode", "").trim();
        if (!primary.isEmpty()) {
            codes.add(primary);
        }
        for (PodItem item : getPodItemsList(record)) {
            if (!item.orderCode.isEmpty()) {
                codes.add(item.orderCode);
            }
        }
        return new ArrayList<>(codes);
    }

    static List<String> getAllTransferMemos(JSONObject record) {
        LinkedHashSet<String> memos = new LinkedHashSet<>();
        if (record == null) return new ArrayList<>();
        String primary = record.optString("transferMemo", "").trim();
        if (!primary.isEmpty()) {
            memos.add(primary);
        }
        JSONArray prev = record.optJSONArray("previousTransferMemos");
        if (prev != null) {
            for (int i = 0; i < prev.length(); i++) {
                String m = prev.optString(i, "").trim();
                if (!m.isEmpty()) {
                    memos.add(m);
                }
            }
        }
        return new ArrayList<>(memos);
    }

    static int getEffectiveOrderCount(JSONObject record) {
        if (record == null) return 1;
        int explicitCount = record.optInt("orderCount", 0);
        int podCount = getPodItemsList(record).size();
        return Math.max(1, Math.max(explicitCount, podCount));
    }

    private static final class DatabaseHelper extends SQLiteOpenHelper {
        DatabaseHelper(Context context) {
            super(context, DATABASE_NAME, null, DB_VERSION);
            setWriteAheadLoggingEnabled(true);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE " + TABLE + " ("
                + "id TEXT PRIMARY KEY NOT NULL, "
                + "created_at INTEGER NOT NULL DEFAULT 0, "
                + "phone_norm TEXT NOT NULL DEFAULT '', "
                + "channel TEXT NOT NULL DEFAULT 'sms', "
                + "status TEXT NOT NULL DEFAULT 'pending', "
                + "sent_at INTEGER NOT NULL DEFAULT 0, "
                + "sms_status TEXT NOT NULL DEFAULT '', "
                + "bank_match_suggested INTEGER NOT NULL DEFAULT 0, "
                + "bank_match_sender TEXT NOT NULL DEFAULT '', "
                + "bank_match_amount TEXT NOT NULL DEFAULT '', "
                + "bank_match_snippet TEXT NOT NULL DEFAULT '', "
                + "bank_match_at INTEGER NOT NULL DEFAULT 0, "
                + "bank_match_ambiguous INTEGER NOT NULL DEFAULT 0, "
                + "bank_match_source TEXT NOT NULL DEFAULT '', "
                + "bank_match_reason TEXT NOT NULL DEFAULT '', "
                + "bank_match_account_matched INTEGER NOT NULL DEFAULT 0, "
                + "bill_sha256 TEXT NOT NULL DEFAULT '', "
                + "bill_verified_at INTEGER NOT NULL DEFAULT 0, "
                + "record_json TEXT NOT NULL)");
            db.execSQL("CREATE INDEX records_phone_status_idx ON " + TABLE
                + " (phone_norm, status, channel, sent_at)");
            db.execSQL("CREATE INDEX records_bill_sha256_idx ON " + TABLE
                + " (bill_sha256)");
            createUnmatchedCreditsTable(db);
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            Set<String> existingColumns = readExistingColumns(db);
            if (oldVersion < 2) {
                addColumnIfMissing(db, existingColumns, "bank_match_suggested", "INTEGER NOT NULL DEFAULT 0");
                addColumnIfMissing(db, existingColumns, "bank_match_sender", "TEXT NOT NULL DEFAULT ''");
                addColumnIfMissing(db, existingColumns, "bank_match_amount", "TEXT NOT NULL DEFAULT ''");
                addColumnIfMissing(db, existingColumns, "bank_match_snippet", "TEXT NOT NULL DEFAULT ''");
                addColumnIfMissing(db, existingColumns, "bank_match_at", "INTEGER NOT NULL DEFAULT 0");
                addColumnIfMissing(db, existingColumns, "bank_match_ambiguous", "INTEGER NOT NULL DEFAULT 0");
            }
            if (oldVersion < 3) {
                addColumnIfMissing(db, existingColumns, "bill_sha256", "TEXT NOT NULL DEFAULT ''");
                addColumnIfMissing(db, existingColumns, "bill_verified_at", "INTEGER NOT NULL DEFAULT 0");
                db.execSQL("CREATE INDEX IF NOT EXISTS records_bill_sha256_idx ON " + TABLE
                    + " (bill_sha256)");
            }
            if (oldVersion < 4) {
                addColumnIfMissing(db, existingColumns, "bank_match_source", "TEXT NOT NULL DEFAULT ''");
                addColumnIfMissing(db, existingColumns, "bank_match_reason", "TEXT NOT NULL DEFAULT ''");
                addColumnIfMissing(db, existingColumns, "bank_match_account_matched", "INTEGER NOT NULL DEFAULT 0");
            }
            if (oldVersion < 5) {
                createUnmatchedCreditsTable(db);
            }
        }

        private static void createUnmatchedCreditsTable(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_UNMATCHED_CREDITS + " ("
                + "id TEXT PRIMARY KEY NOT NULL, "
                + "source TEXT NOT NULL DEFAULT 'notification', "
                + "bank_name TEXT NOT NULL DEFAULT '', "
                + "amount_vnd INTEGER NOT NULL DEFAULT 0, "
                + "formatted_amount TEXT NOT NULL DEFAULT '', "
                + "snippet TEXT NOT NULL DEFAULT '', "
                + "raw_text TEXT NOT NULL DEFAULT '', "
                + "account_matched INTEGER NOT NULL DEFAULT 0, "
                + "received_at INTEGER NOT NULL DEFAULT 0, "
                + "status TEXT NOT NULL DEFAULT 'open', "
                + "linked_record_ids TEXT NOT NULL DEFAULT '', "
                + "cross_paired INTEGER NOT NULL DEFAULT 0)");
            db.execSQL("CREATE INDEX IF NOT EXISTS unmatched_credits_status_time_idx ON "
                + TABLE_UNMATCHED_CREDITS + " (status, received_at DESC)");
            db.execSQL("CREATE INDEX IF NOT EXISTS unmatched_credits_dedup_idx ON "
                + TABLE_UNMATCHED_CREDITS + " (amount_vnd, cross_paired, received_at)");
        }

        private static Set<String> readExistingColumns(SQLiteDatabase db) {
            Set<String> existingColumns = new HashSet<>();
            try (Cursor cursor = db.rawQuery("PRAGMA table_info(" + TABLE + ")", null)) {
                int nameIdx = cursor.getColumnIndex("name");
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0) {
                        existingColumns.add(cursor.getString(nameIdx));
                    }
                }
            }
            return existingColumns;
        }

        private static void addColumnIfMissing(
            SQLiteDatabase db,
            Set<String> existingColumns,
            String columnName,
            String definition
        ) {
            if (!existingColumns.contains(columnName)) {
                db.execSQL("ALTER TABLE " + TABLE + " ADD COLUMN " + columnName + " " + definition);
                existingColumns.add(columnName);
            }
        }
    }

    private static SQLiteDatabase database(Context context) {
        if (helper == null) helper = new DatabaseHelper(context.getApplicationContext());
        SQLiteDatabase db = helper.getWritableDatabase();
        if (!isMigrated) {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            if (!prefs.getBoolean(KEY_MIGRATED, false)) {
                String legacyJson = prefs.getString(KEY_RECORDS, "[]");
                db.beginTransaction();
                try {
                    JSONArray legacyRecords = new JSONArray(legacyJson);
                    for (int index = 0; index < legacyRecords.length(); index++) {
                        JSONObject record = legacyRecords.optJSONObject(index);
                        if (record != null && !record.optString("id").isEmpty()) {
                            putRecord(db, record, true);
                        }
                    }
                    db.setTransactionSuccessful();
                } catch (JSONException | RuntimeException error) {
                    android.util.Log.e("PaymentTrackingStore", "Could not migrate payment history", error);
                    return db;
                } finally {
                    db.endTransaction();
                }
                prefs.edit().remove(KEY_RECORDS).putBoolean(KEY_MIGRATED, true).commit();
            }
            isMigrated = true;
        }
        return db;
    }

    static synchronized JSONArray getRecords(Context context) {
        SQLiteDatabase db = database(context);
        JSONArray records = new JSONArray();
        try (Cursor cursor = db.query(TABLE, new String[] {"record_json"},
            "sms_status!=?", new String[] {"draft_scanning"},
            null, null, "created_at ASC, rowid ASC")) {
            while (cursor.moveToNext()) {
                try {
                    records.put(new JSONObject(cursor.getString(0)));
                } catch (JSONException ignored) {
                    // Skip a corrupt row without hiding the rest of the history.
                }
            }
        }
        return records;
    }

    static synchronized JSONArray getActiveRecords(Context context) {
        SQLiteDatabase db = database(context);
        JSONArray records = new JSONArray();
        try (Cursor cursor = db.query(TABLE, new String[] {"record_json"},
            "status!=? AND sms_status!=?", new String[] {"done", "draft_scanning"},
            null, null, "created_at ASC, rowid ASC")) {
            while (cursor.moveToNext()) {
                try {
                    records.put(new JSONObject(cursor.getString(0)));
                } catch (JSONException ignored) {
                    // Skip a corrupt row without hiding the rest of the history.
                }
            }
        }
        return records;
    }

    /** Returns int[]{pendingCount, bankMatchedPendingCount, openUnmatchedCreditsCount}, excluding unsent draft_scanning sessions. */
    static synchronized int[] getPendingBadgeCounts(Context context) {
        int pending = 0;
        int bankMatched = 0;
        int openUnmatched = 0;
        SQLiteDatabase db = database(context);
        try (Cursor cursor = db.rawQuery(
            "SELECT COUNT(*), SUM(CASE WHEN bank_match_suggested=1 THEN 1 ELSE 0 END) "
                + "FROM " + TABLE + " WHERE status=? AND sms_status!=?",
            new String[] {STATUS_PENDING, "draft_scanning"}
        )) {
            if (cursor.moveToFirst()) {
                pending = cursor.getInt(0);
                bankMatched = cursor.isNull(1) ? 0 : cursor.getInt(1);
            }
        } catch (RuntimeException ignored) {
            // Fall back to zeros on unexpected SQLite error.
        }
        long cutoff = System.currentTimeMillis() - UNMATCHED_CREDIT_TTL_MS;
        try (Cursor cursor = db.rawQuery(
            "SELECT COUNT(*) FROM " + TABLE_UNMATCHED_CREDITS
                + " WHERE status=? AND received_at>=?",
            new String[] {CREDIT_STATUS_OPEN, String.valueOf(cutoff)}
        )) {
            if (cursor.moveToFirst()) {
                openUnmatched = cursor.getInt(0);
            }
        } catch (RuntimeException ignored) {
            // Fall back to zero.
        }
        return new int[] {pending, bankMatched, openUnmatched};
    }

    static synchronized int importRecords(Context context, JSONArray records) throws JSONException {
        SQLiteDatabase db = database(context);
        int imported = 0;
        db.beginTransaction();
        try {
            for (int index = 0; index < records.length(); index++) {
                JSONObject record = records.getJSONObject(index);
                if (putRecord(db, record, true) == -1) {
                    throw new IllegalStateException("Một khoản đã tồn tại trong lúc khôi phục. Hãy thử lại.");
                }
                imported++;
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return imported;
    }

    static synchronized String createSmsSession(Context context, String phone, String amount, String message) {
        String id = createSmsSessionWithInitialStatus(context, phone, amount, message, "sending");
        if (!id.isEmpty()) {
            tryReverseMatchUnmatchedCreditsLocked(database(context), id);
        }
        return id;
    }

    static synchronized String createDraftSmsSession(Context context, String phone, String amount, String message) {
        purgeStaleDraftSmsSessions(context, 2L * 60L * 60L * 1000L);
        return createSmsSessionWithInitialStatus(context, phone, amount, message, "draft_scanning");
    }

    private static void purgeStaleDraftSmsSessions(Context context, long maxAgeMs) {
        if (context == null) return;
        long cutoff = System.currentTimeMillis() - Math.max(0L, maxAgeMs);
        ArrayList<String> stalePaths = new ArrayList<>();
        SQLiteDatabase db = database(context);
        try (Cursor cursor = db.query(
            TABLE,
            new String[] {"record_json"},
            "sms_status=? AND created_at<?",
            new String[] {"draft_scanning", String.valueOf(cutoff)},
            null,
            null,
            null
        )) {
            while (cursor.moveToNext()) {
                try {
                    JSONObject record = new JSONObject(cursor.getString(0));
                    collectRecordImagePaths(record, stalePaths);
                } catch (JSONException ignored) {}
            }
        } catch (RuntimeException ignored) {
            return;
        }
        db.delete(TABLE, "sms_status=? AND created_at<?",
            new String[] {"draft_scanning", String.valueOf(cutoff)});
        deleteFiles(stalePaths);
    }

    private static String createSmsSessionWithInitialStatus(
        Context context,
        String phone,
        String amount,
        String message,
        String initialStatus
    ) {
        JSONObject record = new JSONObject();
        String id = UUID.randomUUID().toString();
        try {
            record.put("id", id);
            record.put("channel", "sms");
            record.put("phone", phone == null ? "" : phone);
            record.put("amount", amount == null ? "" : amount);
            record.put("message", message == null ? "" : message);
            record.put("createdAt", System.currentTimeMillis());
            record.put("sentAt", 0L);
            record.put("smsStatus", initialStatus);
            record.put("deliveryStatus", initialStatus);
            record.put("status", "pending");
            record.put("receivedAt", JSONObject.NULL);
            record.put("orderCode", "");
            record.put("orderCount", 1);
            record.put("podItems", new JSONArray());
            record.put("imagePath", "");
            record.put("capturedAt", 0L);
            return insertRecord(context, record) ? id : "";
        } catch (JSONException ignored) {
            return "";
        }
    }

    static synchronized boolean finalizeDraftSmsSession(
        Context context,
        String id,
        String finalMessage,
        int orderCount
    ) {
        if (context == null || id == null || id.trim().isEmpty()) return false;
        final int effectiveCount = Math.max(1, orderCount);
        boolean updated = updateRecord(context, id.trim(), record -> {
            try {
                if (finalMessage != null) {
                    record.put("message", finalMessage);
                }
                int podCount = getPodItemsList(record).size();
                record.put("orderCount", Math.max(effectiveCount, podCount));
                record.put("smsStatus", "sending");
                record.put("deliveryStatus", "sending");
            } catch (JSONException ignored) {}
        });
        if (updated) {
            tryReverseMatchUnmatchedCreditsLocked(database(context), id.trim());
            PaymentTrackingEventBus.notifyRecordsChanged();
            FloatingWindowService.refreshPaymentQueueIfVisible();
        }
        return updated;
    }

    static boolean discardDraftSmsSession(Context context, String id) {
        if (context == null || id == null || id.trim().isEmpty()) return false;
        String trimmedId = id.trim();
        ArrayList<String> paths = new ArrayList<>();
        synchronized (PaymentTrackingStore.class) {
            JSONObject record = findRecord(context, trimmedId);
            if (record == null) return false;
            if (!"draft_scanning".equals(record.optString("smsStatus", ""))) {
                return false;
            }
            database(context).delete(TABLE, "id=?", new String[] {trimmedId});
            collectRecordImagePaths(record, paths);
        }
        deleteFiles(paths);
        return true;
    }

    static synchronized String createZaloSession(Context context, String phone, String amount, String message) {
        JSONObject record = new JSONObject();
        String id = UUID.randomUUID().toString();
        long createdAt = System.currentTimeMillis();
        String cleanPhone = phone == null ? "" : phone;
        String transferMemo = VietQrEmvGenerator.buildTransferMemo(cleanPhone, "", createdAt);
        try {
            record.put("id", id);
            record.put("channel", "zalo");
            record.put("phone", cleanPhone);
            record.put("amount", amount == null ? "" : amount);
            record.put("message", message == null ? "" : message);
            record.put("createdAt", createdAt);
            record.put("sentAt", 0L);
            record.put("smsStatus", "not_applicable");
            record.put("deliveryStatus", "awaiting_scan");
            record.put("status", "pending");
            record.put("receivedAt", JSONObject.NULL);
            record.put("orderCode", "");
            record.put("orderCount", 1);
            record.put("podItems", new JSONArray());
            record.put("transferMemo", transferMemo);
            record.put("imagePath", "");
            record.put("qrImagePath", "");
            record.put("capturedAt", 0L);
            record.put("customerReplied", false);
            record.put("replyMessage", "");
            if (insertRecord(context, record)) {
                tryReverseMatchUnmatchedCreditsLocked(database(context), id);
                return id;
            }
            return "";
        } catch (JSONException ignored) {
            return "";
        }
    }

    static synchronized boolean setZaloDeliveryStatus(Context context, String id, String status) {
        if (id == null || id.isEmpty()
            || (!"sent_confirmed".equals(status) && !"draft_ready".equals(status)
                && !"chat_opened".equals(status))) return false;
        JSONObject existing = findRecord(context, id);
        if (existing == null || !"zalo".equals(existing.optString("channel", ""))) return false;
        return updateRecord(context, id, record -> {
            try {
                record.put("deliveryStatus", status);
                if ("sent_confirmed".equals(status)) record.put("sentAt", System.currentTimeMillis());
                if ("draft_ready".equals(status)) record.put("qrCopiedAt", System.currentTimeMillis());
                if ("chat_opened".equals(status)) record.put("chatOpenedAt", System.currentTimeMillis());
            } catch (JSONException ignored) {}
        });
    }

    static synchronized boolean setZaloQrImagePath(Context context, String id, String imagePath) {
        if (id == null || id.isEmpty() || imagePath == null || imagePath.trim().isEmpty()) return false;
        JSONObject existing = findRecord(context, id);
        if (existing == null || !"zalo".equals(existing.optString("channel", ""))) return false;
        return updateRecord(context, id, record -> {
            try { record.put("qrImagePath", imagePath); }
            catch (JSONException ignored) {}
        });
    }

    static synchronized boolean setZaloReply(Context context, String id, String message) {
        if (id == null || id.isEmpty() || message == null || message.trim().isEmpty()) return false;
        JSONObject existing = findRecord(context, id);
        if (existing == null || !"zalo".equals(existing.optString("channel", ""))) return false;
        return updateRecord(context, id, record -> {
            try {
                record.put("customerReplied", true);
                record.put("replyPhone", record.optString("phone", ""));
                record.put("replyMessage", message.trim());
                record.put("replyReceivedAt", System.currentTimeMillis());
                record.put("zaloReplyManuallyRecorded", true);
            } catch (JSONException ignored) {}
        });
    }

    static synchronized void setSmsStatus(Context context, String id, boolean sent) {
        updateRecord(context, id, record -> {
            try {
                record.put("smsStatus", sent ? "sent" : "failed");
                record.put("deliveryStatus", sent ? "sent" : "failed");
                if (sent) record.put("sentAt", System.currentTimeMillis());
            } catch (JSONException ignored) {}
        });
    }

    static synchronized boolean prepareRetrySmsSession(Context context, String id) {
        if (context == null || id == null || id.trim().isEmpty()) return false;
        JSONObject existing = findRecord(context, id.trim());
        if (existing == null) return false;
        if (!"sms".equals(existing.optString("channel", ""))
            || !STATUS_PENDING.equals(existing.optString("status", ""))) {
            return false;
        }
        boolean updated = updateRecord(context, id.trim(), record -> {
            try {
                record.put("smsStatus", "sending");
                record.put("deliveryStatus", "sending");
            } catch (JSONException ignored) {}
        });
        if (updated) {
            PaymentTrackingEventBus.notifyRecordsChanged();
            FloatingWindowService.refreshPaymentQueueIfVisible();
        }
        return updated;
    }

    static synchronized boolean setSmsSimulated(Context context, String id) {
        return updateRecord(context, id, record -> {
            try {
                record.put("smsStatus", "simulated");
                record.put("deliveryStatus", "simulated");
                record.put("sentAt", System.currentTimeMillis());
            } catch (JSONException ignored) {}
        });
    }

    static synchronized int recordCustomerReply(Context context, String senderPhone, String message, long receivedAt) {
        String normalizedSender = normalizePhone(senderPhone);
        if (normalizedSender.isEmpty() || message == null || message.trim().isEmpty()) return 0;

        SQLiteDatabase db = database(context);
        List<SmsReplyMatcher.PendingCandidate> candidates = new ArrayList<>();
        Map<String, JSONObject> recordsById = new LinkedHashMap<>();
        try (Cursor cursor = db.query(TABLE, new String[] {"record_json"},
            "phone_norm=? AND status=? AND channel=? AND sent_at<=? AND (sms_status=? OR sms_status=?)",
            new String[] {normalizedSender, STATUS_PENDING, "sms", String.valueOf(receivedAt), "sent", ""},
            null, null, "created_at ASC")) {
            while (cursor.moveToNext()) {
                try {
                    JSONObject record = new JSONObject(cursor.getString(0));
                    String id = record.optString("id", "");
                    if (id.isEmpty()) continue;
                    recordsById.put(id, record);
                    candidates.add(new SmsReplyMatcher.PendingCandidate(
                        id,
                        record.optString("orderCode", ""),
                        record.optString("phone", ""),
                        SmsReplyMatcher.parseVndAmountString(record.optString("amount", "")),
                        record.optLong("sentAt", 0L),
                        record.optLong("createdAt", 0L),
                        record.optBoolean("bankMatchSuggested", false),
                        record.optString("transferMemo", ""),
                        getAllOrderCodes(record),
                        getAllTransferMemos(record)
                    ));
                } catch (JSONException ignored) {
                    // Skip a corrupt row and continue matching the rest.
                }
            }
        }

        JSONObject targetRecord = null;
        if (!candidates.isEmpty()) {
            SmsReplyMatcher.PendingCandidate target = SmsReplyMatcher.matchCustomerReplyTarget(message, candidates);
            if (target != null) {
                targetRecord = recordsById.get(target.id);
            }
        } else {
            // Fallback (#17): customer replied from a different phone (e.g. family member / SIM 2)
            // mentioning the exact full orderCode (>= 6 alnum with letter+digit). Only match when unique!
            List<JSONObject> exactCodeMatches = new ArrayList<>();
            try (Cursor cursor = db.query(TABLE, new String[] {"record_json"},
                "status=? AND channel=? AND sent_at<=? AND (sms_status=? OR sms_status=?)",
                new String[] {STATUS_PENDING, "sms", String.valueOf(receivedAt), "sent", ""},
                null, null, "created_at ASC")) {
                while (cursor.moveToNext()) {
                    try {
                        JSONObject record = new JSONObject(cursor.getString(0));
                        boolean matchedCode = false;
                        for (String code : getAllOrderCodes(record)) {
                            if (SmsReplyMatcher.containsStrongExactOrderCode(message, code)) {
                                matchedCode = true;
                                break;
                            }
                        }
                        if (matchedCode) {
                            exactCodeMatches.add(record);
                        }
                    } catch (JSONException ignored) {}
                }
            }
            if (exactCodeMatches.size() == 1) {
                targetRecord = exactCodeMatches.get(0);
            }
        }
        if (targetRecord == null) return 0;

        db.beginTransaction();
        try {
            targetRecord.put("customerReplied", true);
            targetRecord.put("replyPhone", senderPhone);
            targetRecord.put("replyMessage", message.trim());
            targetRecord.put("replyReceivedAt", receivedAt);
            putRecord(db, targetRecord, false);
            db.setTransactionSuccessful();
        } catch (JSONException ignored) {
            return 0;
        } finally {
            db.endTransaction();
        }
        return 1;
    }

    static boolean recordBankCreditSuggestion(Context context, String sender, String body, long receivedAt) {
        if (context == null || !isBankSmsMatchEnabled(context)) return false;
        Set<String> allowedSenders = getBankSmsMatchSendersSet(context);
        SmsReplyMatcher.ParsedBankCredit credit = SmsReplyMatcher.parseBankCreditSms(sender, body, allowedSenders);
        if (credit == null) return false;

        final long effectiveAt = receivedAt > 0L ? receivedAt : System.currentTimeMillis();
        final boolean changed;
        synchronized (PaymentTrackingStore.class) {
            SQLiteDatabase db = database(context);
            List<SmsReplyMatcher.PendingCandidate> candidates = new ArrayList<>();
            Map<String, JSONObject> recordsById = new LinkedHashMap<>();
            try (Cursor cursor = db.query(
                TABLE,
                new String[] {"record_json"},
                "status=? AND (channel=? OR sms_status=? OR sms_status=? OR sms_status=?)",
                new String[] {STATUS_PENDING, "zalo", "sent", "simulated", ""},
                null,
                null,
                "created_at ASC"
            )) {
                while (cursor.moveToNext()) {
                    try {
                        JSONObject record = new JSONObject(cursor.getString(0));
                        String id = record.optString("id", "");
                        if (id.isEmpty()) continue;
                        recordsById.put(id, record);
                        candidates.add(new SmsReplyMatcher.PendingCandidate(
                            id,
                            record.optString("orderCode", ""),
                            record.optString("phone", ""),
                            SmsReplyMatcher.parseVndAmountString(record.optString("amount", "")),
                            record.optLong("sentAt", 0L),
                            record.optLong("createdAt", 0L),
                            record.optBoolean("bankMatchSuggested", false),
                            record.optString("transferMemo", ""),
                            getAllOrderCodes(record),
                            getAllTransferMemos(record)
                        ));
                    } catch (JSONException ignored) {
                        // Skip a corrupt row and continue matching the rest.
                    }
                }
            }

            SmsReplyMatcher.BankMatchResult match = SmsReplyMatcher.matchBankCreditToPending(credit, candidates);
            String matchedId = match != null ? match.candidate.id : "";
            String matchReason = match != null ? match.matchReason : "";

            // Cross-channel 1-to-1 dedup (C11): prevent 1 incoming transfer delivered on BOTH
            // Bank Push Notification and Bank SMS from double-suggesting 2 orders or creating a duplicate tray row.
            if (isCrossChannelDuplicateAndPairLocked(
                db,
                credit.amountVnd,
                "sms",
                effectiveAt,
                matchedId,
                matchReason
            )) {
                return false;
            }

            if (match == null) {
                // Save unmatched incoming credit to SQLite v5 tray for 1-tap linking / reverse-match.
                changed = insertUnmatchedCreditLocked(
                    db,
                    "sms",
                    credit.sender,
                    credit.amountVnd,
                    credit.formattedAmount,
                    credit.snippet,
                    credit.rawBody,
                    false,
                    effectiveAt,
                    CREDIT_STATUS_OPEN,
                    ""
                );
            } else {
                JSONObject targetRecord = recordsById.get(match.candidate.id);
                if (targetRecord == null) return false;

                db.beginTransaction();
                try {
                    // Only set bank suggestion metadata; NEVER auto-mark status as received.
                    targetRecord.put("bankMatchSuggested", true);
                    targetRecord.put("bankMatchSender", credit.sender);
                    targetRecord.put("bankMatchAmount", credit.formattedAmount);
                    targetRecord.put("bankMatchSnippet", credit.snippet);
                    targetRecord.put("bankMatchAt", effectiveAt);
                    targetRecord.put("bankMatchAmbiguous", match.multipleSameAmount);
                    targetRecord.put("bankMatchSource", "sms");
                    targetRecord.put("bankMatchReason", match.matchReason);
                    targetRecord.put("bankMatchAccountMatched", false);
                    targetRecord.put("bankMatchAmountDiff", match.amountDiffVnd);
                    boolean savedRecord = putRecord(db, targetRecord, false) != -1;
                    if (savedRecord) {
                        insertUnmatchedCreditLocked(
                            db,
                            "sms",
                            credit.sender,
                            credit.amountVnd,
                            credit.formattedAmount,
                            credit.snippet,
                            credit.rawBody,
                            false,
                            effectiveAt,
                            CREDIT_STATUS_MATCHED_DEDUP,
                            match.candidate.id
                        );
                        db.setTransactionSuccessful();
                    }
                    changed = savedRecord;
                } catch (JSONException ignored) {
                    return false;
                } finally {
                    db.endTransaction();
                }
            }
        }
        if (changed) {
            PaymentTrackingEventBus.notifyRecordsChanged();
        }
        return changed;
    }

    static boolean recordBankNotificationSuggestion(
        Context context,
        String packageName,
        String title,
        String text,
        String bigText,
        long receivedAt
    ) {
        if (context == null || !isBankNotifMatchEnabled(context)) return false;
        Set<String> allowedPackages = getBankNotifMatchPackagesSet(context);
        if (allowedPackages.isEmpty()) return false;

        Set<String> allowedDriverAccounts = getAllAllowedDriverAccounts(context);
        BankNotificationMatcher.ParsedBankNotification parsed =
            BankNotificationMatcher.parseBankNotification(
                packageName,
                title,
                text,
                bigText,
                allowedPackages,
                allowedDriverAccounts
            );
        if (parsed == null) return false;

        final long effectiveAt = receivedAt > 0L ? receivedAt : System.currentTimeMillis();
        final boolean changed;
        synchronized (PaymentTrackingStore.class) {
            SQLiteDatabase db = database(context);
            Map<String, JSONObject> recordsById = new LinkedHashMap<>();
            List<BankNotificationMatcher.PendingCandidate> candidates =
                loadPendingBankNotificationCandidatesLocked(db, recordsById);

            BankNotificationMatcher.NotificationMatchResult match =
                BankNotificationMatcher.matchNotificationToPending(parsed, candidates);
            String matchedId = match != null ? match.candidate.id : "";
            String matchReason = match != null ? match.matchReason : "";

            // Cross-channel 1-to-1 dedup (C11) against Bank SMS.
            if (isCrossChannelDuplicateAndPairLocked(
                db,
                parsed.amountVnd,
                BankNotificationMatcher.SOURCE_NOTIFICATION,
                effectiveAt,
                matchedId,
                matchReason
            )) {
                return false;
            }

            if (match == null) {
                changed = insertUnmatchedCreditLocked(
                    db,
                    BankNotificationMatcher.SOURCE_NOTIFICATION,
                    parsed.bankName,
                    parsed.amountVnd,
                    parsed.formattedAmount,
                    parsed.snippet,
                    parsed.rawCombinedText,
                    parsed.accountMatched,
                    effectiveAt,
                    CREDIT_STATUS_OPEN,
                    ""
                );
            } else {
                JSONObject targetRecord = recordsById.get(match.candidate.id);
                if (targetRecord == null) return false;

                db.beginTransaction();
                try {
                    // Only set bank suggestion metadata; NEVER auto-mark status as received.
                    targetRecord.put("bankMatchSuggested", true);
                    targetRecord.put("bankMatchSender", parsed.bankName);
                    targetRecord.put("bankMatchAmount", parsed.formattedAmount);
                    targetRecord.put("bankMatchSnippet", parsed.snippet);
                    targetRecord.put("bankMatchAt", effectiveAt);
                    targetRecord.put("bankMatchAmbiguous", match.multipleSameAmount);
                    targetRecord.put("bankMatchSource", BankNotificationMatcher.SOURCE_NOTIFICATION);
                    targetRecord.put("bankMatchReason", match.matchReason);
                    targetRecord.put("bankMatchAccountMatched", match.accountMatched);
                    targetRecord.put("bankMatchAmountDiff", match.amountDiffVnd);
                    boolean savedRecord = putRecord(db, targetRecord, false) != -1;
                    if (savedRecord) {
                        insertUnmatchedCreditLocked(
                            db,
                            BankNotificationMatcher.SOURCE_NOTIFICATION,
                            parsed.bankName,
                            parsed.amountVnd,
                            parsed.formattedAmount,
                            parsed.snippet,
                            parsed.rawCombinedText,
                            parsed.accountMatched,
                            effectiveAt,
                            CREDIT_STATUS_MATCHED_DEDUP,
                            match.candidate.id
                        );
                        db.setTransactionSuccessful();
                    }
                    changed = savedRecord;
                } catch (JSONException ignored) {
                    return false;
                } finally {
                    db.endTransaction();
                }
            }
        }
        if (changed) {
            PaymentTrackingEventBus.notifyRecordsChanged();
        }
        return changed;
    }

    private static List<BankNotificationMatcher.PendingCandidate> loadPendingBankNotificationCandidatesLocked(
        SQLiteDatabase db,
        Map<String, JSONObject> outRecordsById
    ) {
        List<BankNotificationMatcher.PendingCandidate> candidates = new ArrayList<>();
        try (Cursor cursor = db.query(
            TABLE,
            new String[] {"record_json"},
            "status=? AND (channel=? OR sms_status=? OR sms_status=? OR sms_status=?)",
            new String[] {STATUS_PENDING, "zalo", "sent", "simulated", ""},
            null,
            null,
            "created_at ASC"
        )) {
            while (cursor.moveToNext()) {
                try {
                    JSONObject record = new JSONObject(cursor.getString(0));
                    String id = record.optString("id", "");
                    if (id.isEmpty()) continue;
                    if (outRecordsById != null) {
                        outRecordsById.put(id, record);
                    }
                    candidates.add(new BankNotificationMatcher.PendingCandidate(
                        id,
                        record.optString("orderCode", ""),
                        record.optString("phone", ""),
                        SmsReplyMatcher.parseVndAmountString(record.optString("amount", "")),
                        record.optLong("sentAt", 0L),
                        record.optLong("createdAt", 0L),
                        record.optBoolean("bankMatchSuggested", false),
                        record.optString("transferMemo", ""),
                        getAllOrderCodes(record),
                        getAllTransferMemos(record)
                    ));
                } catch (JSONException ignored) {
                    // Skip corrupt row.
                }
            }
        }
        return candidates;
    }

    private static boolean isStrongMatchReason(String reason) {
        if (reason == null || reason.isEmpty()) return false;
        return BankNotificationMatcher.REASON_MEMO_AND_AMOUNT.equals(reason)
            || BankNotificationMatcher.REASON_MEMO_AMOUNT_DIFF.equals(reason)
            || BankNotificationMatcher.REASON_AMOUNT_AND_ORDER_CODE.equals(reason)
            || BankNotificationMatcher.REASON_ORDER_CODE_AMOUNT_DIFF.equals(reason)
            || BankNotificationMatcher.REASON_AMOUNT_AND_PHONE.equals(reason)
            || BankNotificationMatcher.REASON_PHONE_AMOUNT_DIFF.equals(reason);
    }

    private static boolean containsCsvId(String csv, String targetId) {
        if (csv == null || csv.isEmpty() || targetId == null || targetId.isEmpty()) return false;
        for (String part : csv.split(",")) {
            if (targetId.equals(part.trim())) return true;
        }
        return false;
    }

    /**
     * 1-to-1 cross-channel dedup between Bank Push Notification ("notification") and Bank SMS ("sms").
     * If the opposite channel already recorded the exact same amount within 3 minutes (and is unpaired),
     * pairs it (cross_paired=1) and returns true so the duplicate channel does not double-match a second
     * pending order or add a duplicate unmatched-credit row.
     */
    private static boolean isCrossChannelDuplicateAndPairLocked(
        SQLiteDatabase db,
        long amountVnd,
        String incomingSource,
        long effectiveAt,
        String incomingMatchedRecordId,
        String incomingMatchReason
    ) {
        if (amountVnd <= 0L || incomingSource == null || incomingSource.isEmpty()) return false;
        long minTs = effectiveAt - CROSS_CHANNEL_DEDUP_WINDOW_MS;
        long maxTs = effectiveAt + CROSS_CHANNEL_DEDUP_WINDOW_MS;

        String existingId = null;
        String existingLinkedIds = "";
        try (Cursor cursor = db.query(
            TABLE_UNMATCHED_CREDITS,
            new String[] {"id", "linked_record_ids"},
            "source!=? AND amount_vnd=? AND cross_paired=0 AND received_at>=? AND received_at<=?",
            new String[] {incomingSource, String.valueOf(amountVnd), String.valueOf(minTs), String.valueOf(maxTs)},
            null,
            null,
            "received_at ASC",
            "1"
        )) {
            if (cursor.moveToFirst()) {
                existingId = cursor.getString(0);
                existingLinkedIds = cursor.getString(1) == null ? "" : cursor.getString(1);
            }
        } catch (RuntimeException ignored) {
            return false;
        }

        if (existingId == null || existingId.isEmpty()) {
            return false;
        }

        // If the incoming credit carries a strong identifier pointing to a DIFFERENT record than the
        // earlier credit, treat them as two genuinely distinct transfers.
        if (incomingMatchedRecordId != null && !incomingMatchedRecordId.isEmpty()
            && isStrongMatchReason(incomingMatchReason)
            && !existingLinkedIds.isEmpty()
            && !containsCsvId(existingLinkedIds, incomingMatchedRecordId)) {
            return false;
        }

        ContentValues pairUpdate = new ContentValues();
        pairUpdate.put("cross_paired", 1);
        db.update(TABLE_UNMATCHED_CREDITS, pairUpdate, "id=?", new String[] {existingId});
        return true;
    }

    private static boolean insertUnmatchedCreditLocked(
        SQLiteDatabase db,
        String source,
        String bankName,
        long amountVnd,
        String formattedAmount,
        String snippet,
        String rawText,
        boolean accountMatched,
        long receivedAt,
        String status,
        String linkedRecordIds
    ) {
        pruneOldUnmatchedCreditsLocked(db);
        ContentValues values = new ContentValues();
        values.put("id", UUID.randomUUID().toString());
        values.put("source", source == null ? "notification" : source);
        values.put("bank_name", bankName == null ? "" : bankName);
        values.put("amount_vnd", amountVnd);
        values.put("formatted_amount", formattedAmount == null ? "" : formattedAmount);
        values.put("snippet", snippet == null ? "" : snippet);
        values.put("raw_text", rawText == null ? "" : rawText);
        values.put("account_matched", accountMatched ? 1 : 0);
        values.put("received_at", receivedAt);
        values.put("status", status == null ? CREDIT_STATUS_OPEN : status);
        values.put("linked_record_ids", linkedRecordIds == null ? "" : linkedRecordIds);
        values.put("cross_paired", 0);
        boolean inserted = db.insertWithOnConflict(
            TABLE_UNMATCHED_CREDITS,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        ) != -1;
        if (inserted && CREDIT_STATUS_OPEN.equals(status)) {
            trimExcessOpenUnmatchedCreditsLocked(db);
        }
        return inserted;
    }

    private static void pruneOldUnmatchedCreditsLocked(SQLiteDatabase db) {
        long cutoff = System.currentTimeMillis() - UNMATCHED_CREDIT_TTL_MS;
        try {
            db.delete(TABLE_UNMATCHED_CREDITS, "received_at<?", new String[] {String.valueOf(cutoff)});
        } catch (RuntimeException ignored) {}
    }

    private static void trimExcessOpenUnmatchedCreditsLocked(SQLiteDatabase db) {
        try {
            db.execSQL(
                "UPDATE " + TABLE_UNMATCHED_CREDITS + " SET status='" + CREDIT_STATUS_DISMISSED + "' "
                    + "WHERE status='" + CREDIT_STATUS_OPEN + "' AND id NOT IN ("
                    + "SELECT id FROM " + TABLE_UNMATCHED_CREDITS
                    + " WHERE status='" + CREDIT_STATUS_OPEN + "' "
                    + "ORDER BY received_at DESC LIMIT " + MAX_OPEN_UNMATCHED_CREDITS + ")"
            );
        } catch (RuntimeException ignored) {}
    }

    /**
     * Reverse-matching (#7): when a pending order is newly created or its orderCode is scanned,
     * checks open unmatched bank credits from the last 45 minutes. If one matches this order,
     * attaches the bank suggestion to the order and marks the credit 'linked'.
     */
    private static boolean tryReverseMatchUnmatchedCreditsLocked(SQLiteDatabase db, String recordId) {
        if (db == null || recordId == null || recordId.trim().isEmpty()) return false;
        String cleanId = recordId.trim();
        JSONObject targetRecord = findRecordLocked(db, cleanId);
        if (targetRecord == null) return false;
        if (!STATUS_PENDING.equals(targetRecord.optString("status", ""))) return false;
        if ("draft_scanning".equals(targetRecord.optString("smsStatus", ""))) return false;
        if (targetRecord.optBoolean("bankMatchSuggested", false)) return false;
        long amountVnd = SmsReplyMatcher.parseVndAmountString(targetRecord.optString("amount", ""));
        if (amountVnd <= 0L) return false;

        long cutoff = System.currentTimeMillis() - REVERSE_MATCH_WINDOW_MS;
        List<BankNotificationMatcher.PendingCandidate> allPending =
            loadPendingBankNotificationCandidatesLocked(db, null);
        // Ensure newly created record (even if sms_status='sending') is included in matching pool.
        boolean included = false;
        for (BankNotificationMatcher.PendingCandidate c : allPending) {
            if (cleanId.equals(c.id)) {
                included = true;
                break;
            }
        }
        if (!included) {
            allPending.add(new BankNotificationMatcher.PendingCandidate(
                cleanId,
                targetRecord.optString("orderCode", ""),
                targetRecord.optString("phone", ""),
                amountVnd,
                targetRecord.optLong("sentAt", 0L),
                targetRecord.optLong("createdAt", 0L),
                false,
                targetRecord.optString("transferMemo", ""),
                getAllOrderCodes(targetRecord),
                getAllTransferMemos(targetRecord)
            ));
        }

        String matchedCreditId = null;
        String creditSource = "";
        String creditBankName = "";
        String creditFormattedAmount = "";
        String creditSnippet = "";
        boolean creditAccountMatched = false;
        long creditReceivedAt = 0L;
        BankNotificationMatcher.NotificationMatchResult matchedResult = null;

        try (Cursor cursor = db.query(
            TABLE_UNMATCHED_CREDITS,
            new String[] {
                "id", "source", "bank_name", "amount_vnd", "formatted_amount",
                "snippet", "raw_text", "account_matched", "received_at"
            },
            "status=? AND received_at>=?",
            new String[] {CREDIT_STATUS_OPEN, String.valueOf(cutoff)},
            null,
            null,
            "received_at DESC",
            "20"
        )) {
            while (cursor.moveToNext()) {
                String cId = cursor.getString(0);
                String cSource = cursor.getString(1);
                String cBank = cursor.getString(2);
                long cAmt = cursor.getLong(3);
                String cFmt = cursor.getString(4);
                String cSnip = cursor.getString(5);
                String cRaw = cursor.getString(6);
                boolean cAcct = cursor.getInt(7) == 1;
                long cTs = cursor.getLong(8);

                BankNotificationMatcher.ParsedBankNotification synthetic =
                    new BankNotificationMatcher.ParsedBankNotification(
                        cSource, cBank, cAmt, cFmt, cSnip, cRaw, "", cAcct
                    );
                BankNotificationMatcher.NotificationMatchResult match =
                    BankNotificationMatcher.matchNotificationToPending(synthetic, allPending);
                if (match != null && cleanId.equals(match.candidate.id)) {
                    matchedCreditId = cId;
                    creditSource = cSource;
                    creditBankName = cBank;
                    creditFormattedAmount = cFmt;
                    creditSnippet = cSnip;
                    creditAccountMatched = cAcct;
                    creditReceivedAt = cTs;
                    matchedResult = match;
                    break;
                }
            }
        } catch (RuntimeException ignored) {
            return false;
        }

        if (matchedCreditId == null || matchedResult == null) {
            return false;
        }

        try {
            targetRecord.put("bankMatchSuggested", true);
            targetRecord.put("bankMatchSender", creditBankName);
            targetRecord.put("bankMatchAmount", creditFormattedAmount);
            targetRecord.put("bankMatchSnippet", creditSnippet);
            targetRecord.put("bankMatchAt", creditReceivedAt);
            targetRecord.put("bankMatchAmbiguous", matchedResult.multipleSameAmount);
            targetRecord.put("bankMatchSource", creditSource);
            targetRecord.put("bankMatchReason", matchedResult.matchReason);
            targetRecord.put("bankMatchAccountMatched", creditAccountMatched);
            targetRecord.put("bankMatchAmountDiff", matchedResult.amountDiffVnd);
            if (putRecord(db, targetRecord, false) == -1) {
                return false;
            }
            ContentValues creditUpdate = new ContentValues();
            creditUpdate.put("status", CREDIT_STATUS_LINKED);
            creditUpdate.put("linked_record_ids", cleanId);
            db.update(TABLE_UNMATCHED_CREDITS, creditUpdate, "id=?", new String[] {matchedCreditId});
            return true;
        } catch (JSONException ignored) {
            return false;
        }
    }

    static synchronized JSONArray getOpenUnmatchedCredits(Context context) {
        JSONArray result = new JSONArray();
        if (context == null) return result;
        SQLiteDatabase db = database(context);
        pruneOldUnmatchedCreditsLocked(db);
        List<BankNotificationMatcher.PendingCandidate> pendingOrders =
            loadPendingBankNotificationCandidatesLocked(db, null);

        try (Cursor cursor = db.query(
            TABLE_UNMATCHED_CREDITS,
            new String[] {
                "id", "source", "bank_name", "amount_vnd", "formatted_amount",
                "snippet", "raw_text", "account_matched", "received_at", "status"
            },
            "status=?",
            new String[] {CREDIT_STATUS_OPEN},
            null,
            null,
            "received_at DESC",
            String.valueOf(MAX_OPEN_UNMATCHED_CREDITS)
        )) {
            while (cursor.moveToNext()) {
                try {
                    long amountVnd = cursor.getLong(3);
                    String rawText = cursor.getString(6);
                    JSONObject obj = new JSONObject();
                    obj.put("id", cursor.getString(0));
                    obj.put("source", cursor.getString(1));
                    obj.put("bankName", cursor.getString(2));
                    obj.put("amountVnd", amountVnd);
                    obj.put("formattedAmount", cursor.getString(4));
                    obj.put("snippet", cursor.getString(5));
                    obj.put("accountMatched", cursor.getInt(7) == 1);
                    obj.put("receivedAt", cursor.getLong(8));
                    obj.put("status", cursor.getString(9));

                    BankNotificationMatcher.UnmatchedCreditSuggestion suggestion =
                        BankNotificationMatcher.findSuggestedOrdersForUnmatchedCredit(
                            amountVnd,
                            rawText,
                            pendingOrders
                        );
                    if (suggestion != null && !suggestion.recordIds.isEmpty()) {
                        JSONArray idsArr = new JSONArray();
                        for (String rid : suggestion.recordIds) {
                            idsArr.put(rid);
                        }
                        obj.put("suggestedKind", suggestion.kind);
                        obj.put("suggestedRecordIds", idsArr);
                        obj.put("suggestedLabel", suggestion.label);
                        obj.put("suggestedDiffVnd", suggestion.amountDiffVnd);
                    }
                    result.put(obj);
                } catch (JSONException ignored) {}
            }
        } catch (RuntimeException ignored) {}
        return result;
    }

    /**
     * Links an open unmatched bank credit to 1 or multiple pending orders (C07 overpay/tip,
     * C12 combined multi-order transfer, C13 partial split payment).
     */
    static boolean linkUnmatchedCreditToRecords(
        Context context,
        String creditId,
        List<String> recordIds,
        boolean markReceived
    ) {
        if (context == null || creditId == null || creditId.trim().isEmpty()
            || recordIds == null || recordIds.isEmpty()) {
            return false;
        }
        String cleanCreditId = creditId.trim();
        LinkedHashSet<String> uniqueRecordIds = new LinkedHashSet<>();
        for (String raw : recordIds) {
            if (raw != null && !raw.trim().isEmpty()) {
                uniqueRecordIds.add(raw.trim());
            }
        }
        if (uniqueRecordIds.isEmpty()) return false;

        final boolean updated;
        synchronized (PaymentTrackingStore.class) {
            SQLiteDatabase db = database(context);
            db.beginTransaction();
            try {
                String source = "notification";
                String bankName = "";
                long creditAmountVnd = 0L;
                String formattedAmount = "";
                String snippet = "";
                boolean accountMatched = false;
                long receivedAt = 0L;
                boolean foundCredit = false;

                try (Cursor cursor = db.query(
                    TABLE_UNMATCHED_CREDITS,
                    new String[] {
                        "source", "bank_name", "amount_vnd", "formatted_amount",
                        "snippet", "account_matched", "received_at"
                    },
                    "id=? AND status=?",
                    new String[] {cleanCreditId, CREDIT_STATUS_OPEN},
                    null,
                    null,
                    null,
                    "1"
                )) {
                    if (cursor.moveToFirst()) {
                        foundCredit = true;
                        source = cursor.getString(0);
                        bankName = cursor.getString(1);
                        creditAmountVnd = cursor.getLong(2);
                        formattedAmount = cursor.getString(3);
                        snippet = cursor.getString(4);
                        accountMatched = cursor.getInt(5) == 1;
                        receivedAt = cursor.getLong(6);
                    }
                }
                if (!foundCredit) {
                    return false;
                }

                List<JSONObject> targetRecords = new ArrayList<>();
                long totalExpectedVnd = 0L;
                for (String recId : uniqueRecordIds) {
                    JSONObject rec = findRecordLocked(db, recId);
                    if (rec == null) continue;
                    if (!STATUS_PENDING.equals(rec.optString("status", ""))) continue;
                    targetRecords.add(rec);
                    totalExpectedVnd += SmsReplyMatcher.parseVndAmountString(rec.optString("amount", ""));
                }
                if (targetRecords.isEmpty()) {
                    return false;
                }

                long now = System.currentTimeMillis();
                long diffVnd = creditAmountVnd - totalExpectedVnd;
                StringBuilder linkedIdsCsv = new StringBuilder();
                for (JSONObject rec : targetRecords) {
                    if (linkedIdsCsv.length() > 0) linkedIdsCsv.append(',');
                    linkedIdsCsv.append(rec.optString("id", ""));

                    if (markReceived) {
                        rec.put("status", STATUS_RECEIVED);
                        rec.put("receivedAt", now);
                        clearBankSuggestionFields(rec);
                        rec.put("linkedBankCreditId", cleanCreditId);
                        rec.put("linkedBankSender", bankName);
                        rec.put("linkedBankAmount", formattedAmount);
                        rec.put("linkedBankSnippet", snippet);
                        rec.put("linkedBankAt", receivedAt);
                    } else {
                        // Partial / split transfer: keep pending and attach bank note + diff!
                        rec.put("bankMatchSuggested", true);
                        rec.put("bankMatchSender", bankName);
                        rec.put("bankMatchAmount", formattedAmount);
                        rec.put("bankMatchSnippet", snippet);
                        rec.put("bankMatchAt", receivedAt);
                        rec.put("bankMatchAmbiguous", false);
                        rec.put("bankMatchSource", source);
                        rec.put("bankMatchReason", "manual_link");
                        rec.put("bankMatchAccountMatched", accountMatched);
                        rec.put("bankMatchAmountDiff", diffVnd);
                    }
                    putRecord(db, rec, false);
                }

                ContentValues creditUpdate = new ContentValues();
                creditUpdate.put("status", CREDIT_STATUS_LINKED);
                creditUpdate.put("linked_record_ids", linkedIdsCsv.toString());
                db.update(TABLE_UNMATCHED_CREDITS, creditUpdate, "id=?", new String[] {cleanCreditId});
                db.setTransactionSuccessful();
                updated = true;
            } catch (JSONException | RuntimeException ignored) {
                return false;
            } finally {
                db.endTransaction();
            }
        }
        if (updated) {
            PaymentTrackingEventBus.notifyRecordsChanged();
            FloatingWindowService.refreshPaymentQueueIfVisible();
        }
        return updated;
    }

    static boolean dismissUnmatchedCredit(Context context, String creditId) {
        if (context == null || creditId == null || creditId.trim().isEmpty()) return false;
        final boolean updated;
        synchronized (PaymentTrackingStore.class) {
            SQLiteDatabase db = database(context);
            ContentValues values = new ContentValues();
            values.put("status", CREDIT_STATUS_DISMISSED);
            updated = db.update(
                TABLE_UNMATCHED_CREDITS,
                values,
                "id=? AND status=?",
                new String[] {creditId.trim(), CREDIT_STATUS_OPEN}
            ) > 0;
        }
        if (updated) {
            PaymentTrackingEventBus.notifyRecordsChanged();
            FloatingWindowService.refreshPaymentQueueIfVisible();
        }
        return updated;
    }

    static int clearOpenUnmatchedCredits(Context context) {
        if (context == null) return 0;
        final int removed;
        synchronized (PaymentTrackingStore.class) {
            SQLiteDatabase db = database(context);
            ContentValues values = new ContentValues();
            values.put("status", CREDIT_STATUS_DISMISSED);
            removed = db.update(
                TABLE_UNMATCHED_CREDITS,
                values,
                "status=?",
                new String[] {CREDIT_STATUS_OPEN}
            );
        }
        if (removed > 0) {
            PaymentTrackingEventBus.notifyRecordsChanged();
            FloatingWindowService.refreshPaymentQueueIfVisible();
        }
        return removed;
    }

    static boolean reassignCustomerReply(Context context, String fromId, String toId) {
        if (context == null || fromId == null || toId == null) return false;
        final String trimmedFrom = fromId.trim();
        final String trimmedTo = toId.trim();
        if (trimmedFrom.isEmpty() || trimmedTo.isEmpty() || trimmedFrom.equals(trimmedTo)) {
            return false;
        }

        final boolean reassigned;
        synchronized (PaymentTrackingStore.class) {
            SQLiteDatabase db = database(context);
            db.beginTransaction();
            try {
                JSONObject fromRecord = findRecordLocked(db, trimmedFrom);
                JSONObject toRecord = findRecordLocked(db, trimmedTo);
                if (fromRecord == null || toRecord == null) {
                    return false;
                }
                String fromPhone = normalizePhone(fromRecord.optString("phone", ""));
                String toPhone = normalizePhone(toRecord.optString("phone", ""));
                if (fromPhone.isEmpty() || !fromPhone.equals(toPhone)) {
                    return false;
                }
                if (!fromRecord.optBoolean("customerReplied", false)) {
                    return false;
                }

                String replyPhone = fromRecord.optString("replyPhone", fromRecord.optString("phone", ""));
                String replyMessage = fromRecord.optString("replyMessage", "");
                long replyReceivedAt = fromRecord.optLong("replyReceivedAt", 0L);
                boolean manualZalo = fromRecord.optBoolean("zaloReplyManuallyRecorded", false);

                toRecord.put("customerReplied", true);
                toRecord.put("replyPhone", replyPhone);
                toRecord.put("replyMessage", replyMessage);
                toRecord.put("replyReceivedAt", replyReceivedAt);
                if (manualZalo) {
                    toRecord.put("zaloReplyManuallyRecorded", true);
                } else {
                    toRecord.remove("zaloReplyManuallyRecorded");
                }

                fromRecord.put("customerReplied", false);
                fromRecord.put("replyPhone", "");
                fromRecord.put("replyMessage", "");
                fromRecord.put("replyReceivedAt", 0L);
                fromRecord.remove("zaloReplyManuallyRecorded");

                boolean fromSaved = putRecord(db, fromRecord, false) != -1;
                boolean toSaved = putRecord(db, toRecord, false) != -1;
                reassigned = fromSaved && toSaved;
                if (reassigned) {
                    db.setTransactionSuccessful();
                }
            } catch (JSONException ignored) {
                return false;
            } finally {
                db.endTransaction();
            }
        }
        if (reassigned) {
            PaymentTrackingEventBus.notifyRecordsChanged();
        }
        return reassigned;
    }

    static boolean dismissBankSuggestion(Context context, String id) {
        if (context == null || id == null || id.trim().isEmpty()) return false;
        final String trimmedId = id.trim();
        final boolean updated;
        synchronized (PaymentTrackingStore.class) {
            SQLiteDatabase db = database(context);
            JSONObject record = findRecordLocked(db, trimmedId);
            if (record == null) return false;
            try {
                clearBankSuggestionFields(record);
            } catch (JSONException ignored) {
                return false;
            }
            updated = putRecord(db, record, false) != -1;
        }
        if (updated) {
            PaymentTrackingEventBus.notifyRecordsChanged();
        }
        return updated;
    }

    static boolean isBankSmsMatchEnabled(Context context) {
        if (context == null) return false;
        SharedPreferences prefs = context.getApplicationContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return prefs.getBoolean(KEY_BANK_SMS_MATCH_ENABLED, false);
    }

    static List<String> getBankSmsMatchSenders(Context context) {
        if (context == null) {
            return new ArrayList<>(SmsReplyMatcher.DEFAULT_BANK_SENDERS);
        }
        SharedPreferences prefs = context.getApplicationContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String raw = prefs.getString(KEY_BANK_SMS_MATCH_SENDERS, null);
        if (raw == null) {
            return new ArrayList<>(SmsReplyMatcher.DEFAULT_BANK_SENDERS);
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return new ArrayList<>();
        }
        List<String> parsed = new ArrayList<>();
        if (trimmed.startsWith("[")) {
            try {
                JSONArray array = new JSONArray(trimmed);
                for (int i = 0; i < array.length(); i++) {
                    String item = array.optString(i, "").trim();
                    if (!item.isEmpty()) {
                        parsed.add(item);
                    }
                }
                return sanitizeBankSenders(parsed);
            } catch (JSONException ignored) {
                // Fall back to CSV split below.
            }
        }
        for (String part : trimmed.split(",")) {
            String item = part.trim();
            if (!item.isEmpty()) {
                parsed.add(item);
            }
        }
        return sanitizeBankSenders(parsed);
    }

    static Set<String> getBankSmsMatchSendersSet(Context context) {
        return new LinkedHashSet<>(getBankSmsMatchSenders(context));
    }

    static Map<String, Object> getBankSmsMatchConfig(Context context) {
        Map<String, Object> config = new HashMap<>(4);
        config.put("enabled", isBankSmsMatchEnabled(context));
        config.put("senders", getBankSmsMatchSenders(context));
        config.put("presets", new ArrayList<>(SmsReplyMatcher.DEFAULT_BANK_SENDERS));
        return config;
    }

    static boolean saveBankSmsMatchConfig(Context context, boolean enabled, List<String> senders) {
        if (context == null) return false;
        List<String> sanitized = senders == null
            ? new ArrayList<>(SmsReplyMatcher.DEFAULT_BANK_SENDERS)
            : sanitizeBankSenders(senders);
        JSONArray json = new JSONArray();
        for (String sender : sanitized) {
            json.put(sender);
        }
        SharedPreferences prefs = context.getApplicationContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return prefs.edit()
            .putBoolean(KEY_BANK_SMS_MATCH_ENABLED, enabled)
            .putString(KEY_BANK_SMS_MATCH_SENDERS, json.toString())
            .commit();
    }

    private static List<String> sanitizeBankSenders(List<String> rawSenders) {
        List<String> result = new ArrayList<>();
        Set<String> seenNormalized = new HashSet<>();
        if (rawSenders == null) return result;
        for (String raw : rawSenders) {
            if (result.size() >= MAX_CUSTOM_BANK_SENDERS) break;
            if (raw == null) continue;
            String trimmed = raw.trim();
            if (trimmed.isEmpty() || trimmed.length() > MAX_BANK_SENDER_LENGTH) continue;
            if (SmsReplyMatcher.isPersonalPhoneNumber(trimmed)) continue;
            String normalized = SmsReplyMatcher.normalizeSenderId(trimmed);
            if (normalized.isEmpty() || !seenNormalized.add(normalized)) continue;
            result.add(trimmed);
        }
        return result;
    }

    static boolean isBankNotifMatchEnabled(Context context) {
        if (context == null) return false;
        SharedPreferences prefs = context.getApplicationContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return prefs.getBoolean(KEY_BANK_NOTIF_MATCH_ENABLED, false);
    }

    static List<String> getBankNotifMatchPackages(Context context) {
        if (context == null) {
            return new ArrayList<>(BankNotificationMatcher.BANK_APP_CATALOG.keySet());
        }
        SharedPreferences prefs = context.getApplicationContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String raw = prefs.getString(KEY_BANK_NOTIF_MATCH_PACKAGES, null);
        if (raw == null) {
            return new ArrayList<>(BankNotificationMatcher.BANK_APP_CATALOG.keySet());
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return new ArrayList<>();
        }
        List<String> parsed = new ArrayList<>();
        if (trimmed.startsWith("[")) {
            try {
                JSONArray array = new JSONArray(trimmed);
                for (int i = 0; i < array.length(); i++) {
                    String item = array.optString(i, "").trim();
                    if (!item.isEmpty()) {
                        parsed.add(item);
                    }
                }
                return sanitizeBankNotifPackages(context, parsed);
            } catch (JSONException ignored) {
                // Fall back to CSV split below.
            }
        }
        for (String part : trimmed.split(",")) {
            String item = part.trim();
            if (!item.isEmpty()) {
                parsed.add(item);
            }
        }
        return sanitizeBankNotifPackages(context, parsed);
    }

    static Set<String> getBankNotifMatchPackagesSet(Context context) {
        return new LinkedHashSet<>(getBankNotifMatchPackages(context));
    }

    static Map<String, Object> getBankNotifMatchConfig(Context context) {
        Map<String, Object> config = new HashMap<>(8);
        config.put("enabled", isBankNotifMatchEnabled(context));
        config.put("listenerGranted", BankNotificationListenerService.isListenerPermissionGranted(context));
        config.put("packages", getBankNotifMatchPackages(context));

        PackageManager pm = context != null ? context.getApplicationContext().getPackageManager() : null;
        List<Map<String, Object>> installedPresets = new ArrayList<>();
        List<Map<String, Object>> uninstalledPresets = new ArrayList<>();
        for (String pkg : BankNotificationMatcher.BANK_APP_CATALOG.keySet()) {
            boolean installed = isPackageInstalled(pm, pkg);
            Map<String, Object> item = new HashMap<>(4);
            item.put("packageName", pkg);
            item.put("name", BankNotificationMatcher.getPresetLabel(pkg));
            item.put("installed", installed);
            if (installed) {
                installedPresets.add(item);
            } else {
                uninstalledPresets.add(item);
            }
        }
        List<Map<String, Object>> presets = new ArrayList<>(installedPresets.size() + uninstalledPresets.size());
        presets.addAll(installedPresets);
        presets.addAll(uninstalledPresets);
        config.put("presets", presets);

        String configuredAccountNumber = context != null
            ? PaymentQrShareManager.getBankConfig(context).accountNumber
            : "";
        config.put("configuredAccountNumber", configuredAccountNumber);
        config.put("extraAccounts", getBankNotifExtraAccounts(context));
        return config;
    }

    static List<String> getBankNotifExtraAccounts(Context context) {
        if (context == null) return new ArrayList<>();
        SharedPreferences prefs = context.getApplicationContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String raw = prefs.getString(KEY_BANK_NOTIF_EXTRA_ACCOUNTS, null);
        if (raw == null || raw.trim().isEmpty()) {
            return new ArrayList<>();
        }
        String trimmed = raw.trim();
        List<String> parsed = new ArrayList<>();
        if (trimmed.startsWith("[")) {
            try {
                JSONArray array = new JSONArray(trimmed);
                for (int i = 0; i < array.length(); i++) {
                    String item = array.optString(i, "").trim();
                    if (!item.isEmpty()) parsed.add(item);
                }
                return sanitizeExtraBankAccounts(parsed);
            } catch (JSONException ignored) {}
        }
        for (String part : trimmed.split(",")) {
            String item = part.trim();
            if (!item.isEmpty()) parsed.add(item);
        }
        return sanitizeExtraBankAccounts(parsed);
    }

    static Set<String> getAllAllowedDriverAccounts(Context context) {
        LinkedHashSet<String> accounts = new LinkedHashSet<>();
        if (context == null) return accounts;
        String primary = PaymentQrShareManager.getBankConfig(context).accountNumber;
        if (primary != null && !primary.trim().isEmpty()) {
            accounts.add(primary.trim());
        }
        for (String extra : getBankNotifExtraAccounts(context)) {
            if (!extra.isEmpty()) {
                accounts.add(extra);
            }
        }
        return accounts;
    }

    static boolean saveBankNotifMatchConfig(Context context, boolean enabled, List<String> packages) {
        return saveBankNotifMatchConfig(context, enabled, packages, null);
    }

    static boolean saveBankNotifMatchConfig(
        Context context,
        boolean enabled,
        List<String> packages,
        List<String> extraAccounts
    ) {
        if (context == null) return false;
        List<String> sanitized = packages == null
            ? new ArrayList<>(BankNotificationMatcher.BANK_APP_CATALOG.keySet())
            : sanitizeBankNotifPackages(context, packages);
        JSONArray json = new JSONArray();
        for (String pkg : sanitized) {
            json.put(pkg);
        }
        SharedPreferences prefs = context.getApplicationContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit()
            .putBoolean(KEY_BANK_NOTIF_MATCH_ENABLED, enabled)
            .putString(KEY_BANK_NOTIF_MATCH_PACKAGES, json.toString());
        if (extraAccounts != null) {
            List<String> cleanExtras = sanitizeExtraBankAccounts(extraAccounts);
            JSONArray extraJson = new JSONArray();
            for (String acct : cleanExtras) {
                extraJson.put(acct);
            }
            editor.putString(KEY_BANK_NOTIF_EXTRA_ACCOUNTS, extraJson.toString());
        }
        return editor.commit();
    }

    private static List<String> sanitizeExtraBankAccounts(List<String> rawAccounts) {
        List<String> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (rawAccounts == null) return result;
        for (String raw : rawAccounts) {
            if (result.size() >= MAX_EXTRA_BANK_ACCOUNTS) break;
            if (raw == null) continue;
            String clean = raw.replaceAll("[\\s\\-.]", "").trim();
            if (!EXTRA_ACCOUNT_PATTERN.matcher(clean).matches()) continue;
            String dedupKey = clean.toUpperCase(java.util.Locale.ROOT);
            if (!seen.add(dedupKey)) continue;
            result.add(clean);
        }
        return result;
    }

    private static List<String> sanitizeBankNotifPackages(Context context, List<String> rawPackages) {
        List<String> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String ownPackage = context != null ? context.getPackageName() : "";
        if (rawPackages == null) return result;
        for (String raw : rawPackages) {
            if (result.size() >= MAX_BANK_NOTIF_PACKAGES) break;
            if (raw == null) continue;
            String trimmed = raw.trim();
            if (!BankNotificationMatcher.isValidPackageName(trimmed)) continue;
            if (!ownPackage.isEmpty() && ownPackage.equals(trimmed)) continue;
            if (!seen.add(trimmed)) continue;
            result.add(trimmed);
        }
        return result;
    }

    private static boolean isPackageInstalled(PackageManager pm, String packageName) {
        if (pm == null || packageName == null || packageName.isEmpty()) return false;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0));
            } else {
                pm.getPackageInfo(packageName, 0);
            }
            return true;
        } catch (PackageManager.NameNotFoundException ignored) {
            return false;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static void clearBankSuggestionFields(JSONObject record) throws JSONException {
        record.put("bankMatchSuggested", false);
        record.put("bankMatchSender", "");
        record.put("bankMatchAmount", "");
        record.put("bankMatchSnippet", "");
        record.put("bankMatchAt", 0L);
        record.put("bankMatchAmbiguous", false);
        record.put("bankMatchSource", "");
        record.put("bankMatchReason", "");
        record.put("bankMatchAccountMatched", false);
        record.put("bankMatchAmountDiff", 0L);
    }

    static synchronized boolean setOrderCapture(Context context, String id, String orderCode, String imagePath, long capturedAt) {
        boolean updated = updateRecord(context, id, record -> {
            try {
                String cleanCode = orderCode == null ? "" : orderCode.trim();
                String cleanPath = imagePath == null ? "" : imagePath.trim();
                record.put("orderCode", cleanCode);
                record.put("imagePath", cleanPath);
                record.put("capturedAt", capturedAt);
                JSONArray podItems = new JSONArray();
                if (!cleanCode.isEmpty() || !cleanPath.isEmpty()) {
                    podItems.put(new JSONObject()
                        .put("orderCode", cleanCode)
                        .put("imagePath", cleanPath)
                        .put("capturedAt", capturedAt));
                }
                record.put("podItems", podItems);
                record.put("orderCount", Math.max(1, podItems.length()));
                refreshZaloTransferMemoLocked(record, cleanCode, capturedAt);
            } catch (JSONException ignored) {}
        });
        if (updated && id != null && !id.trim().isEmpty()) {
            tryReverseMatchUnmatchedCreditsLocked(database(context), id.trim());
        }
        return updated;
    }

    static boolean appendOrderCapture(
        Context context,
        String id,
        String orderCode,
        String imagePath,
        long capturedAt
    ) {
        if (context == null || id == null || id.trim().isEmpty()) return false;
        final String trimmedId = id.trim();
        final String cleanCode = orderCode == null ? "" : orderCode.trim();
        final String cleanPath = imagePath == null ? "" : imagePath.trim();
        if (cleanCode.isEmpty() && cleanPath.isEmpty()) return false;
        final long effectiveTs = capturedAt > 0L ? capturedAt : System.currentTimeMillis();

        final boolean updated;
        synchronized (PaymentTrackingStore.class) {
            JSONObject record = findRecord(context, trimmedId);
            if (record == null) return false;
            try {
                JSONArray podItems = ensurePodItemsArrayLocked(record);
                podItems.put(new JSONObject()
                    .put("orderCode", cleanCode)
                    .put("imagePath", cleanPath)
                    .put("capturedAt", effectiveTs));
                record.put("podItems", podItems);
                syncPrimaryFieldsFromPodItemsLocked(record, podItems, effectiveTs);
            } catch (JSONException ignored) {
                return false;
            }
            updated = putRecord(database(context), record, false) != -1;
            if (updated) {
                tryReverseMatchUnmatchedCreditsLocked(database(context), trimmedId);
            }
        }
        if (updated) {
            PaymentTrackingEventBus.notifyRecordsChanged();
        }
        return updated;
    }

    static boolean replaceLastOrderCapture(
        Context context,
        String id,
        String orderCode,
        String imagePath,
        long capturedAt
    ) {
        if (context == null || id == null || id.trim().isEmpty()) return false;
        final String trimmedId = id.trim();
        final String cleanCode = orderCode == null ? "" : orderCode.trim();
        final String cleanPath = imagePath == null ? "" : imagePath.trim();
        if (cleanCode.isEmpty() && cleanPath.isEmpty()) return false;
        final long effectiveTs = capturedAt > 0L ? capturedAt : System.currentTimeMillis();

        String replacedPath = "";
        final boolean updated;
        synchronized (PaymentTrackingStore.class) {
            JSONObject record = findRecord(context, trimmedId);
            if (record == null) return false;
            try {
                JSONArray podItems = ensurePodItemsArrayLocked(record);
                JSONObject replacement = new JSONObject()
                    .put("orderCode", cleanCode)
                    .put("imagePath", cleanPath)
                    .put("capturedAt", effectiveTs);
                if (podItems.length() > 0) {
                    JSONObject last = podItems.optJSONObject(podItems.length() - 1);
                    if (last != null) {
                        replacedPath = last.optString("imagePath", "");
                    }
                    podItems.put(podItems.length() - 1, replacement);
                } else {
                    podItems.put(replacement);
                }
                record.put("podItems", podItems);
                syncPrimaryFieldsFromPodItemsLocked(record, podItems, effectiveTs);
            } catch (JSONException ignored) {
                return false;
            }
            updated = putRecord(database(context), record, false) != -1;
        }
        if (!updated) return false;
        if (!replacedPath.isEmpty() && !replacedPath.equals(cleanPath)) {
            deleteOldReceiptIfSafe(context, replacedPath, cleanPath);
        }
        PaymentTrackingEventBus.notifyRecordsChanged();
        return true;
    }

    private static JSONArray ensurePodItemsArrayLocked(JSONObject record) throws JSONException {
        JSONArray existing = record.optJSONArray("podItems");
        JSONArray out = new JSONArray();
        if (existing != null && existing.length() > 0) {
            for (int i = 0; i < existing.length(); i++) {
                JSONObject obj = existing.optJSONObject(i);
                if (obj != null) out.put(obj);
            }
            return out;
        }
        String legacyCode = record.optString("orderCode", "").trim();
        String legacyPath = record.optString("imagePath", "").trim();
        long legacyTs = record.optLong("capturedAt", 0L);
        if (!legacyCode.isEmpty() || !legacyPath.isEmpty()) {
            out.put(new JSONObject()
                .put("orderCode", legacyCode)
                .put("imagePath", legacyPath)
                .put("capturedAt", legacyTs));
        }
        return out;
    }

    private static void syncPrimaryFieldsFromPodItemsLocked(
        JSONObject record,
        JSONArray podItems,
        long fallbackTs
    ) throws JSONException {
        String firstNonEmptyCode = "";
        String firstNonEmptyPath = "";
        long latestTs = fallbackTs;
        for (int i = 0; i < podItems.length(); i++) {
            JSONObject item = podItems.optJSONObject(i);
            if (item == null) continue;
            String code = item.optString("orderCode", "").trim();
            String path = item.optString("imagePath", "").trim();
            long ts = item.optLong("capturedAt", 0L);
            if (firstNonEmptyCode.isEmpty() && !code.isEmpty()) {
                firstNonEmptyCode = code;
            }
            if (firstNonEmptyPath.isEmpty() && !path.isEmpty()) {
                firstNonEmptyPath = path;
            }
            if (ts > latestTs) {
                latestTs = ts;
            }
        }
        record.put("orderCode", firstNonEmptyCode);
        record.put("imagePath", firstNonEmptyPath);
        record.put("capturedAt", latestTs);
        record.put("orderCount", Math.max(1, podItems.length()));
        refreshZaloTransferMemoLocked(record, firstNonEmptyCode, latestTs);
    }

    private static void refreshZaloTransferMemoLocked(
        JSONObject record,
        String primaryOrderCode,
        long fallbackTs
    ) throws JSONException {
        if ("zalo".equals(record.optString("channel", ""))
            || !record.optString("transferMemo", "").trim().isEmpty()) {
            String previousMemo = record.optString("transferMemo", "").trim();
            long memoTimestamp = record.optLong("createdAt", fallbackTs);
            String nextMemo = VietQrEmvGenerator.buildTransferMemo(
                record.optString("phone", ""),
                primaryOrderCode == null ? "" : primaryOrderCode.trim(),
                memoTimestamp
            );
            // Preserve previous QR memo (#12) if driver recaptured POD after already sending QR to customer.
            if (!previousMemo.isEmpty() && !previousMemo.equals(nextMemo)) {
                JSONArray existingPrev = record.optJSONArray("previousTransferMemos");
                LinkedHashSet<String> prevSet = new LinkedHashSet<>();
                if (existingPrev != null) {
                    for (int i = 0; i < existingPrev.length(); i++) {
                        String m = existingPrev.optString(i, "").trim();
                        if (!m.isEmpty() && !m.equals(nextMemo)) {
                            prevSet.add(m);
                        }
                    }
                }
                prevSet.add(previousMemo);
                JSONArray updatedPrev = new JSONArray();
                int skip = Math.max(0, prevSet.size() - MAX_PREVIOUS_TRANSFER_MEMOS);
                int idx = 0;
                for (String m : prevSet) {
                    if (idx++ >= skip) {
                        updatedPrev.put(m);
                    }
                }
                record.put("previousTransferMemos", updatedPrev);
            }
            record.put("transferMemo", nextMemo);
        }
    }

    static boolean updateOrderCapture(Context context, String id, String orderCode, String imagePath) {
        return updateOrderCapture(context, id, orderCode, imagePath, System.currentTimeMillis());
    }

    static boolean updateOrderCapture(Context context, String id, String orderCode, String imagePath, long capturedAt) {
        if (context == null || id == null || id.trim().isEmpty()) return false;
        final String trimmedId = id.trim();
        final String trimmedOrderCode = orderCode == null ? "" : orderCode.trim();
        final String trimmedImagePath = imagePath == null ? "" : imagePath.trim();
        if (trimmedOrderCode.isEmpty() && trimmedImagePath.isEmpty()) return false;
        final long effectiveCapturedAt = capturedAt > 0 ? capturedAt : System.currentTimeMillis();

        final String previousImagePath;
        final boolean updated;
        synchronized (PaymentTrackingStore.class) {
            JSONObject record = findRecord(context, trimmedId);
            if (record == null) return false;
            previousImagePath = record.optString("imagePath", "");
            try {
                JSONArray podItems = ensurePodItemsArrayLocked(record);
                if (podItems.length() == 0) {
                    podItems.put(new JSONObject()
                        .put("orderCode", trimmedOrderCode)
                        .put("imagePath", trimmedImagePath)
                        .put("capturedAt", effectiveCapturedAt));
                } else {
                    JSONObject first = podItems.optJSONObject(0);
                    if (first == null) first = new JSONObject();
                    if (!trimmedOrderCode.isEmpty()) {
                        first.put("orderCode", trimmedOrderCode);
                    }
                    if (!trimmedImagePath.isEmpty()) {
                        first.put("imagePath", trimmedImagePath);
                    }
                    first.put("capturedAt", effectiveCapturedAt);
                    podItems.put(0, first);
                }
                record.put("podItems", podItems);
                syncPrimaryFieldsFromPodItemsLocked(record, podItems, effectiveCapturedAt);
            } catch (JSONException ignored) {
                return false;
            }
            updated = putRecord(database(context), record, false) != -1;
        }
        if (!updated) return false;

        if (!trimmedImagePath.isEmpty() && !previousImagePath.isEmpty()) {
            deleteOldReceiptIfSafe(context, previousImagePath, trimmedImagePath);
        }
        PaymentTrackingEventBus.notifyRecordsChanged();
        return true;
    }

    static String attachTimeMarkPhotoIfMissingPod(
        Context context,
        String orderCode,
        String sourcePhotoPath
    ) {
        if (context == null || orderCode == null || sourcePhotoPath == null) return null;
        final String normalizedCode = orderCode.trim();
        if (normalizedCode.length() < 4) return null;
        final String trimmedSource = sourcePhotoPath.trim();
        if (trimmedSource.isEmpty()) return null;

        final File sourceFile = new File(trimmedSource);
        if (!sourceFile.isFile() || !sourceFile.canRead()) return null;
        final long sourceLen = sourceFile.length();
        if (sourceLen <= 0L || sourceLen > MAX_TIMEMARK_POD_BYTES) return null;

        final Context appContext = context.getApplicationContext();
        String matchedRecordId = null;
        String matchedOrderCode = null;
        synchronized (PaymentTrackingStore.class) {
            SQLiteDatabase db = database(appContext);
            try (Cursor cursor = db.query(
                TABLE,
                new String[] {"record_json"},
                "status=? OR status=?",
                new String[] {STATUS_PENDING, STATUS_RECEIVED},
                null,
                null,
                "created_at DESC, rowid DESC"
            )) {
                while (cursor.moveToNext()) {
                    try {
                        JSONObject record = new JSONObject(cursor.getString(0));
                        String candidateCode = record.optString("orderCode", "").trim();
                        if (candidateCode.isEmpty() || !candidateCode.equalsIgnoreCase(normalizedCode)) {
                            continue;
                        }
                        String existingImagePath = record.optString("imagePath", "").trim();
                        boolean missingPod = existingImagePath.isEmpty()
                            || !new File(existingImagePath).isFile();
                        if (!missingPod) {
                            continue;
                        }
                        String id = record.optString("id", "").trim();
                        if (!id.isEmpty()) {
                            matchedRecordId = id;
                            matchedOrderCode = candidateCode;
                            break;
                        }
                    } catch (JSONException ignored) {
                        // Skip corrupt row without blocking valid matches.
                    }
                }
            }
        }

        if (matchedRecordId == null) {
            return null;
        }

        final File destFile;
        try {
            File receiptsDir = new File(appContext.getFilesDir(), "payment_receipts");
            if (!receiptsDir.exists() && !receiptsDir.mkdirs()) {
                return null;
            }
            File canonicalReceiptsDir = receiptsDir.getCanonicalFile();
            String canonicalPrefix = canonicalReceiptsDir.getPath() + File.separator;
            long ts = System.currentTimeMillis();
            File candidateDest = new File(
                canonicalReceiptsDir,
                "timemark_pod_" + ts + ".jpg"
            ).getCanonicalFile();
            int collisionSuffix = 1;
            while (candidateDest.exists() && collisionSuffix < 100) {
                candidateDest = new File(
                    canonicalReceiptsDir,
                    "timemark_pod_" + ts + "_" + collisionSuffix + ".jpg"
                ).getCanonicalFile();
                collisionSuffix++;
            }
            if (!candidateDest.getPath().startsWith(canonicalPrefix)) {
                return null;
            }
            if (!copyFileBounded(sourceFile, candidateDest, MAX_TIMEMARK_POD_BYTES)) {
                try { candidateDest.delete(); } catch (Exception ignored) {}
                return null;
            }
            destFile = candidateDest;
        } catch (IOException | RuntimeException error) {
            android.util.Log.w("PaymentTrackingStore", "Failed to copy TimeMark POD photo", error);
            return null;
        }

        final boolean updated;
        synchronized (PaymentTrackingStore.class) {
            JSONObject latest = findRecordLocked(database(appContext), matchedRecordId);
            if (latest == null) {
                updated = false;
            } else {
                String latestStatus = latest.optString("status", "");
                String latestCode = latest.optString("orderCode", "").trim();
                String latestImagePath = latest.optString("imagePath", "").trim();
                boolean stillEligible = (STATUS_PENDING.equals(latestStatus) || STATUS_RECEIVED.equals(latestStatus))
                    && latestCode.equalsIgnoreCase(normalizedCode)
                    && (latestImagePath.isEmpty() || !new File(latestImagePath).isFile());
                if (stillEligible) {
                    updated = updateOrderCapture(
                        appContext,
                        matchedRecordId,
                        matchedOrderCode,
                        destFile.getAbsolutePath()
                    );
                } else {
                    updated = false;
                }
            }
        }

        if (!updated) {
            try { destFile.delete(); } catch (Exception ignored) {}
            return null;
        }

        FloatingWindowService.refreshPaymentQueueIfVisible();
        return matchedOrderCode;
    }

    private static boolean copyFileBounded(File source, File dest, long maxBytes) {
        long copied = 0L;
        byte[] buffer = new byte[8192];
        try (FileInputStream in = new FileInputStream(source);
             FileOutputStream out = new FileOutputStream(dest, false)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                copied += read;
                if (copied > maxBytes) {
                    return false;
                }
                out.write(buffer, 0, read);
            }
            out.flush();
            return copied > 0L;
        } catch (IOException error) {
            return false;
        }
    }

    static synchronized boolean setReceived(Context context, String id, boolean received) {
        return updateRecord(context, id, record -> {
            try {
                record.put("status", received ? "received" : "pending");
                record.put("receivedAt", received ? System.currentTimeMillis() : JSONObject.NULL);
                if (received) {
                    clearBankSuggestionFields(record);
                }
            } catch (JSONException ignored) {}
        });
    }

    static synchronized boolean setStatus(Context context, String id, String status) {
        if (id == null || id.isEmpty() || status == null || status.isEmpty()) return false;
        return updateRecord(context, id, record -> {
            try {
                record.put("status", status);
                if (STATUS_RECEIVED.equals(status)) {
                    if (record.optLong("receivedAt", 0L) <= 0) {
                        record.put("receivedAt", System.currentTimeMillis());
                    }
                    clearBankSuggestionFields(record);
                } else if (STATUS_DONE.equals(status)) {
                    if (record.optLong("doneAt", 0L) <= 0) {
                        record.put("doneAt", System.currentTimeMillis());
                    }
                    record.put("podDownloaded", true);
                    clearBankSuggestionFields(record);
                } else if (STATUS_PENDING.equals(status)) {
                    record.put("receivedAt", JSONObject.NULL);
                }
            } catch (JSONException ignored) {}
        });
    }

    static int markDoneBatch(Context context, List<String> ids) {
        if (context == null || ids == null || ids.isEmpty()) return 0;
        LinkedHashSet<String> uniqueIds = new LinkedHashSet<>();
        for (String rawId : ids) {
            if (rawId == null) continue;
            String trimmed = rawId.trim();
            if (!trimmed.isEmpty()) {
                uniqueIds.add(trimmed);
            }
        }
        if (uniqueIds.isEmpty()) return 0;

        int updatedCount = 0;
        long now = System.currentTimeMillis();
        synchronized (PaymentTrackingStore.class) {
            SQLiteDatabase db = database(context);
            db.beginTransaction();
            try {
                for (String id : uniqueIds) {
                    JSONObject record = findRecordLocked(db, id);
                    if (record == null) continue;
                    boolean alreadyDone = STATUS_DONE.equals(record.optString("status", ""));
                    if (alreadyDone
                        && record.optLong("doneAt", 0L) > 0L
                        && record.optBoolean("podDownloaded", false)
                        && !record.optBoolean("bankMatchSuggested", false)) {
                        continue;
                    }
                    try {
                        record.put("status", STATUS_DONE);
                        if (record.optLong("doneAt", 0L) <= 0L) {
                            record.put("doneAt", now);
                        }
                        record.put("podDownloaded", true);
                        clearBankSuggestionFields(record);
                    } catch (JSONException ignored) {
                        continue;
                    }
                    if (putRecord(db, record, false) != -1) {
                        updatedCount++;
                    }
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
        if (updatedCount > 0) {
            PaymentTrackingEventBus.notifyRecordsChanged();
        }
        return updatedCount;
    }

    static int clearReceived(Context context) {
        java.util.ArrayList<String> paths = new java.util.ArrayList<>();
        int removed = 0;
        synchronized (PaymentTrackingStore.class) {
            SQLiteDatabase db = database(context);
            try (Cursor cursor = db.query(TABLE, new String[] {"record_json"}, "status=?",
                new String[] {"received"}, null, null, null)) {
                while (cursor.moveToNext()) {
                    JSONObject record = new JSONObject(cursor.getString(0));
                    collectRecordImagePaths(record, paths);
                    removed++;
                }
            } catch (JSONException ignored) {}
            if (removed == 0) return 0;
            db.delete(TABLE, "status=?", new String[] {"received"});
        }
        deleteFiles(paths);
        return removed;
    }

    static int clearDone(Context context) {
        java.util.ArrayList<String> paths = new java.util.ArrayList<>();
        int removed = 0;
        synchronized (PaymentTrackingStore.class) {
            SQLiteDatabase db = database(context);
            try (Cursor cursor = db.query(TABLE, new String[] {"record_json"}, "status=?",
                new String[] {"done"}, null, null, null)) {
                while (cursor.moveToNext()) {
                    JSONObject record = new JSONObject(cursor.getString(0));
                    collectRecordImagePaths(record, paths);
                    removed++;
                }
            } catch (JSONException ignored) {}
            if (removed == 0) return 0;
            db.delete(TABLE, "status=?", new String[] {"done"});
        }
        deleteFiles(paths);
        return removed;
    }

    static boolean deleteRecord(Context context, String id) {
        if (id == null || id.isEmpty()) return false;
        java.util.ArrayList<String> paths = new java.util.ArrayList<>();
        synchronized (PaymentTrackingStore.class) {
            JSONObject record = findRecord(context, id);
            if (record == null) return false;
            database(context).delete(TABLE, "id=?", new String[] {id});
            collectRecordImagePaths(record, paths);
        }
        deleteFiles(paths);
        return true;
    }

    private static void collectRecordImagePaths(JSONObject record, List<String> paths) {
        if (record == null || paths == null) return;
        addPath(paths, record.optString("imagePath", ""));
        addPath(paths, record.optString("qrImagePath", ""));
        for (PodItem item : getPodItemsList(record)) {
            addPath(paths, item.imagePath);
        }
    }

    static synchronized JSONObject findRecord(Context context, String id) {
        if (context == null || id == null || id.isEmpty()) return null;
        return findRecordLocked(database(context), id);
    }

    static synchronized JSONObject findRecordByBillSha256(Context context, String sha256) {
        String cleanSha = normalizeBillSha256(sha256);
        if (context == null || cleanSha.isEmpty()) return null;
        SQLiteDatabase db = database(context);
        try (Cursor cursor = db.query(
            TABLE,
            new String[] {"record_json"},
            "bill_sha256=?",
            new String[] {cleanSha},
            null,
            null,
            "bill_verified_at DESC, created_at DESC",
            "1"
        )) {
            if (cursor.moveToFirst()) {
                return new JSONObject(cursor.getString(0));
            }
        } catch (JSONException ignored) {}
        return null;
    }

    static boolean confirmPaymentWithBillHash(
        Context context,
        String recordId,
        String billSha256,
        long verifiedAt
    ) {
        if (context == null || recordId == null || recordId.trim().isEmpty()) return false;
        final String trimmedId = recordId.trim();
        final String cleanSha = normalizeBillSha256(billSha256);
        final long effectiveAt = verifiedAt > 0L ? verifiedAt : System.currentTimeMillis();

        final boolean updated;
        synchronized (PaymentTrackingStore.class) {
            SQLiteDatabase db = database(context);
            db.beginTransaction();
            try {
                JSONObject record = findRecordLocked(db, trimmedId);
                if (record == null) {
                    return false;
                }
                record.put("status", STATUS_RECEIVED);
                record.put("receivedAt", effectiveAt);
                clearBankSuggestionFields(record);
                record.put("billSha256", cleanSha);
                record.put("billVerifiedAt", effectiveAt);
                updated = putRecord(db, record, false) != -1;
                if (updated) {
                    db.setTransactionSuccessful();
                }
            } catch (JSONException ignored) {
                return false;
            } finally {
                db.endTransaction();
            }
        }
        if (updated) {
            PaymentTrackingEventBus.notifyRecordsChanged();
            FloatingWindowService.refreshPaymentQueueIfVisible();
        }
        return updated;
    }

    private static JSONObject findRecordLocked(SQLiteDatabase db, String id) {
        if (id == null || id.isEmpty()) return null;
        try (Cursor cursor = db.query(TABLE, new String[] {"record_json"},
            "id=?", new String[] {id}, null, null, null, "1")) {
            if (cursor.moveToFirst()) return new JSONObject(cursor.getString(0));
        } catch (JSONException ignored) {}
        return null;
    }

    private static boolean insertRecord(Context context, JSONObject record) {
        return putRecord(database(context), record, true) != -1;
    }

    private static boolean updateRecord(Context context, String id, RecordUpdater updater) {
        JSONObject record = findRecord(context, id);
        if (record == null) return false;
        updater.update(record);
        return putRecord(database(context), record, false) != -1;
    }

    private static long putRecord(SQLiteDatabase db, JSONObject record, boolean ignoreDuplicate) {
        ContentValues values = new ContentValues();
        values.put("id", record.optString("id", ""));
        values.put("created_at", record.optLong("createdAt", 0L));
        values.put("phone_norm", normalizePhone(record.optString("phone", "")));
        values.put("channel", record.optString("channel", "sms"));
        values.put("status", record.optString("status", "pending"));
        values.put("sent_at", record.optLong("sentAt", 0L));
        values.put("sms_status", record.optString("smsStatus", ""));
        values.put("bank_match_suggested", record.optBoolean("bankMatchSuggested", false) ? 1 : 0);
        values.put("bank_match_sender", record.optString("bankMatchSender", ""));
        values.put("bank_match_amount", record.optString("bankMatchAmount", ""));
        values.put("bank_match_snippet", record.optString("bankMatchSnippet", ""));
        values.put("bank_match_at", record.optLong("bankMatchAt", 0L));
        values.put("bank_match_ambiguous", record.optBoolean("bankMatchAmbiguous", false) ? 1 : 0);
        values.put("bank_match_source", record.optString("bankMatchSource", ""));
        values.put("bank_match_reason", record.optString("bankMatchReason", ""));
        values.put("bank_match_account_matched", record.optBoolean("bankMatchAccountMatched", false) ? 1 : 0);
        values.put("bill_sha256", normalizeBillSha256(record.optString("billSha256", "")));
        values.put("bill_verified_at", record.optLong("billVerifiedAt", 0L));
        values.put("record_json", record.toString());
        return db.insertWithOnConflict(TABLE, null, values,
            ignoreDuplicate ? SQLiteDatabase.CONFLICT_IGNORE : SQLiteDatabase.CONFLICT_REPLACE);
    }

    private static String normalizeBillSha256(String sha256) {
        if (sha256 == null) return "";
        String normalized = sha256.trim().toLowerCase(java.util.Locale.ROOT);
        return SHA256_HEX_PATTERN.matcher(normalized).matches() ? normalized : "";
    }

    private static void addPath(java.util.List<String> paths, String path) {
        if (path != null && !path.isEmpty()) paths.add(path);
    }

    private static void deleteFiles(java.util.List<String> paths) {
        for (String path : paths) {
            try { new File(path).delete(); }
            catch (Exception ignored) {}
        }
    }

    private static void deleteOldReceiptIfSafe(Context context, String oldPath, String newPath) {
        if (oldPath == null || oldPath.trim().isEmpty()) return;
        if (oldPath.equals(newPath)) return;
        try {
            File receiptsDir = new File(context.getFilesDir(), "payment_receipts").getCanonicalFile();
            File oldFile = new File(oldPath).getCanonicalFile();
            if (newPath != null && !newPath.trim().isEmpty()) {
                File newFile = new File(newPath).getCanonicalFile();
                if (oldFile.equals(newFile)) return;
            }
            String receiptsPrefix = receiptsDir.getPath() + File.separator;
            if (oldFile.getPath().startsWith(receiptsPrefix) && oldFile.isFile()) {
                oldFile.delete();
            }
        } catch (Exception ignored) {}
    }

    private static String normalizePhone(String phone) {
        if (phone == null) return "";
        String digits = NON_DIGITS_PATTERN.matcher(phone).replaceAll("");
        return digits.startsWith("84") && digits.length() >= 11
            ? "0" + digits.substring(2) : digits;
    }

    private interface RecordUpdater {
        void update(JSONObject record);
    }
}
