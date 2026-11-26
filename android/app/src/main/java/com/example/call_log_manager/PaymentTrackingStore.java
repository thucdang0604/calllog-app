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
    private static final int MAX_CUSTOM_BANK_SENDERS = 50;
    private static final int MAX_BANK_SENDER_LENGTH = 32;
    private static final int MAX_BANK_NOTIF_PACKAGES = 50;
    private static final String DATABASE_NAME = "payment_tracking.db";
    private static final int DB_VERSION = 4;
    private static final String TABLE = "records";
    private static final Pattern NON_DIGITS_PATTERN = Pattern.compile("\\D");
    private static final Pattern SHA256_HEX_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
    private static final long MAX_TIMEMARK_POD_BYTES = 20L * 1024L * 1024L;
    private static DatabaseHelper helper;
    private static volatile boolean isMigrated = false;

    private PaymentTrackingStore() {}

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
        try (Cursor cursor = db.query(TABLE, new String[] {"record_json"}, null, null,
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
            "status!=?", new String[] {"done"},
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
        JSONObject record = new JSONObject();
        String id = UUID.randomUUID().toString();
        try {
            record.put("id", id);
            record.put("channel", "sms");
            record.put("phone", phone);
            record.put("amount", amount);
            record.put("message", message);
            record.put("createdAt", System.currentTimeMillis());
            record.put("sentAt", 0L);
            record.put("smsStatus", "sending");
            record.put("deliveryStatus", "sending");
            record.put("status", "pending");
            record.put("receivedAt", JSONObject.NULL);
            record.put("orderCode", "");
            record.put("imagePath", "");
            record.put("capturedAt", 0L);
            return insertRecord(context, record) ? id : "";
        } catch (JSONException ignored) {
            return "";
        }
    }

    static synchronized String createZaloSession(Context context, String phone, String amount, String message) {
        JSONObject record = new JSONObject();
        String id = UUID.randomUUID().toString();
        try {
            record.put("id", id);
            record.put("channel", "zalo");
            record.put("phone", phone == null ? "" : phone);
            record.put("amount", amount == null ? "" : amount);
            record.put("message", message == null ? "" : message);
            record.put("createdAt", System.currentTimeMillis());
            record.put("sentAt", 0L);
            record.put("smsStatus", "not_applicable");
            record.put("deliveryStatus", "awaiting_scan");
            record.put("status", "pending");
            record.put("receivedAt", JSONObject.NULL);
            record.put("orderCode", "");
            record.put("imagePath", "");
            record.put("qrImagePath", "");
            record.put("capturedAt", 0L);
            record.put("customerReplied", false);
            record.put("replyMessage", "");
            return insertRecord(context, record) ? id : "";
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
                        SmsReplyMatcher.parseVndAmountString(record.optString("amount", "")),
                        record.optLong("sentAt", 0L),
                        record.optLong("createdAt", 0L),
                        record.optBoolean("bankMatchSuggested", false)
                    ));
                } catch (JSONException ignored) {
                    // Skip a corrupt row and continue matching the rest.
                }
            }
        }
        if (candidates.isEmpty()) return 0;

        SmsReplyMatcher.PendingCandidate target = SmsReplyMatcher.matchCustomerReplyTarget(message, candidates);
        if (target == null) return 0;
        JSONObject targetRecord = recordsById.get(target.id);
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
        final boolean matched;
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
                            SmsReplyMatcher.parseVndAmountString(record.optString("amount", "")),
                            record.optLong("sentAt", 0L),
                            record.optLong("createdAt", 0L),
                            record.optBoolean("bankMatchSuggested", false)
                        ));
                    } catch (JSONException ignored) {
                        // Skip a corrupt row and continue matching the rest.
                    }
                }
            }

            SmsReplyMatcher.BankMatchResult match = SmsReplyMatcher.matchBankCreditToPending(credit, candidates);
            if (match == null) return false;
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
                targetRecord.put("bankMatchReason", "");
                targetRecord.put("bankMatchAccountMatched", false);
                matched = putRecord(db, targetRecord, false) != -1;
                if (matched) {
                    db.setTransactionSuccessful();
                }
            } catch (JSONException ignored) {
                return false;
            } finally {
                db.endTransaction();
            }
        }
        if (matched) {
            PaymentTrackingEventBus.notifyRecordsChanged();
        }
        return matched;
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

        String driverAccountNumber = PaymentQrShareManager.getBankConfig(context).accountNumber;
        BankNotificationMatcher.ParsedBankNotification parsed =
            BankNotificationMatcher.parseBankNotification(
                packageName,
                title,
                text,
                bigText,
                allowedPackages,
                driverAccountNumber
            );
        if (parsed == null) return false;

        final long effectiveAt = receivedAt > 0L ? receivedAt : System.currentTimeMillis();
        final boolean matched;
        synchronized (PaymentTrackingStore.class) {
            SQLiteDatabase db = database(context);
            List<BankNotificationMatcher.PendingCandidate> candidates = new ArrayList<>();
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
                        candidates.add(new BankNotificationMatcher.PendingCandidate(
                            id,
                            record.optString("orderCode", ""),
                            record.optString("phone", ""),
                            SmsReplyMatcher.parseVndAmountString(record.optString("amount", "")),
                            record.optLong("sentAt", 0L),
                            record.optLong("createdAt", 0L),
                            record.optBoolean("bankMatchSuggested", false)
                        ));
                    } catch (JSONException ignored) {
                        // Skip a corrupt row and continue matching the rest.
                    }
                }
            }

            BankNotificationMatcher.NotificationMatchResult match =
                BankNotificationMatcher.matchNotificationToPending(parsed, candidates);
            if (match == null) return false;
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
                matched = putRecord(db, targetRecord, false) != -1;
                if (matched) {
                    db.setTransactionSuccessful();
                }
            } catch (JSONException ignored) {
                return false;
            } finally {
                db.endTransaction();
            }
        }
        if (matched) {
            PaymentTrackingEventBus.notifyRecordsChanged();
        }
        return matched;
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
        return config;
    }

    static boolean saveBankNotifMatchConfig(Context context, boolean enabled, List<String> packages) {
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
        return prefs.edit()
            .putBoolean(KEY_BANK_NOTIF_MATCH_ENABLED, enabled)
            .putString(KEY_BANK_NOTIF_MATCH_PACKAGES, json.toString())
            .commit();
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
    }

    static synchronized boolean setOrderCapture(Context context, String id, String orderCode, String imagePath, long capturedAt) {
        return updateRecord(context, id, record -> {
            try {
                record.put("orderCode", orderCode);
                record.put("imagePath", imagePath);
                record.put("capturedAt", capturedAt);
            } catch (JSONException ignored) {}
        });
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
                if (!trimmedOrderCode.isEmpty()) {
                    record.put("orderCode", trimmedOrderCode);
                }
                if (!trimmedImagePath.isEmpty()) {
                    record.put("imagePath", trimmedImagePath);
                }
                record.put("capturedAt", effectiveCapturedAt);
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
                    addPath(paths, record.optString("imagePath", ""));
                    addPath(paths, record.optString("qrImagePath", ""));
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
                    addPath(paths, record.optString("imagePath", ""));
                    addPath(paths, record.optString("qrImagePath", ""));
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
            addPath(paths, record.optString("imagePath", ""));
            addPath(paths, record.optString("qrImagePath", ""));
        }
        deleteFiles(paths);
        return true;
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
