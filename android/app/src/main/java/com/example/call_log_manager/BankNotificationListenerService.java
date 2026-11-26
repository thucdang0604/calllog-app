package com.example.call_log_manager;

import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * 100% local, opt-in Android {@link NotificationListenerService} that listens strictly to
 * driver-selected Vietnamese banking & e-wallet push notifications to suggest matches against
 * pending transfer records.
 *
 * <p>Privacy & safety invariants:
 * <ul>
 *   <li>Disabled by default ({@code bank_notif_match_enabled = false}); fast-returns immediately when off.</li>
 *   <li>Zero network calls; zero logging of notification titles, bodies, or account numbers.</li>
 *   <li>Never auto-marks records as {@code received}; only records a 1-tap suggestion.</li>
 *   <li>Bounded 60-second in-memory LRU deduplication cache keyed by SHA-256 digest.</li>
 * </ul>
 */
public final class BankNotificationListenerService extends NotificationListenerService {
    private static final long DEDUP_WINDOW_MS = 60_000L;
    private static final int MAX_DEDUP_ENTRIES = 128;
    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");

    private static final ExecutorService MATCH_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Object DEDUP_LOCK = new Object();
    private static final LinkedHashMap<String, Long> RECENT_DEDUP_CACHE =
        new LinkedHashMap<String, Long>(MAX_DEDUP_ENTRIES + 1, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                return size() > MAX_DEDUP_ENTRIES;
            }
        };

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        Notification notification = sbn.getNotification();
        if (notification == null) return;

        // Ignore ongoing notifications (e.g. foreground services) and stacked group summaries.
        if ((notification.flags & Notification.FLAG_ONGOING_EVENT) != 0) return;
        if ((notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;

        String packageName = sbn.getPackageName();
        if (packageName == null || packageName.isEmpty() || packageName.equals(getPackageName())) {
            return;
        }

        // Strict 100% opt-in check before inspecting any notification content.
        if (!PaymentTrackingStore.isBankNotifMatchEnabled(this)) {
            return;
        }

        // Strict allowlist check against driver-selected banking/e-wallet packages.
        Set<String> allowedPackages = PaymentTrackingStore.getBankNotifMatchPackagesSet(this);
        if (!allowedPackages.contains(packageName)) {
            return;
        }

        Bundle extras = notification.extras;
        if (extras == null) return;

        final String title = readExtraText(extras, Notification.EXTRA_TITLE);
        final String text = readExtraText(extras, Notification.EXTRA_TEXT);
        final String bigText = readExtraText(extras, Notification.EXTRA_BIG_TEXT);
        final String bestBody = !bigText.isEmpty() ? bigText : text;
        if (title.isEmpty() && bestBody.isEmpty()) {
            return;
        }

        if (isDuplicateWithinWindow(packageName, title, bestBody)) {
            return;
        }

        final long postTime = sbn.getPostTime() > 0L ? sbn.getPostTime() : System.currentTimeMillis();
        final Context appContext = getApplicationContext();
        try {
            MATCH_EXECUTOR.execute(() -> {
                try {
                    boolean matched = PaymentTrackingStore.recordBankNotificationSuggestion(
                        appContext,
                        packageName,
                        title,
                        text,
                        bigText,
                        postTime
                    );
                    if (matched) {
                        FloatingWindowService.refreshPaymentQueueIfVisible();
                    }
                } catch (Exception ignored) {
                    // Never crash listener or log sensitive notification content.
                }
            });
        } catch (RuntimeException ignored) {
            // Ignore executor rejection safely without logging notification content.
        }
    }

    static boolean isListenerPermissionGranted(Context context) {
        if (context == null) return false;
        try {
            Context appContext = context.getApplicationContext();
            String enabledListeners = Settings.Secure.getString(
                appContext.getContentResolver(),
                "enabled_notification_listeners"
            );
            if (enabledListeners == null || enabledListeners.trim().isEmpty()) {
                return false;
            }
            ComponentName expected = new ComponentName(
                appContext,
                BankNotificationListenerService.class
            );
            String[] entries = enabledListeners.split(":");
            for (String entry : entries) {
                if (entry == null) continue;
                String trimmed = entry.trim();
                if (trimmed.isEmpty()) continue;
                ComponentName parsed = ComponentName.unflattenFromString(trimmed);
                if (expected.equals(parsed)) {
                    return true;
                }
            }
        } catch (Exception ignored) {
            return false;
        }
        return false;
    }

    private static String readExtraText(Bundle extras, String key) {
        CharSequence seq = extras.getCharSequence(key);
        if (seq == null) return "";
        return seq.toString().trim();
    }

    private static boolean isDuplicateWithinWindow(
        String packageName,
        String title,
        String bestBody
    ) {
        String normalizedTitle = normalizeForDedup(title);
        String normalizedBody = normalizeForDedup(bestBody);
        String key = hashDedupKey(packageName + "\u001f" + normalizedTitle + "\u001f" + normalizedBody);
        long now = SystemClock.elapsedRealtime();

        synchronized (DEDUP_LOCK) {
            Iterator<Map.Entry<String, Long>> it = RECENT_DEDUP_CACHE.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Long> entry = it.next();
                Long ts = entry.getValue();
                if (ts == null || (now - ts) >= DEDUP_WINDOW_MS) {
                    it.remove();
                }
            }
            Long previousTs = RECENT_DEDUP_CACHE.get(key);
            if (previousTs != null && (now - previousTs) < DEDUP_WINDOW_MS) {
                return true;
            }
            RECENT_DEDUP_CACHE.put(key, now);
            return false;
        }
    }

    private static String normalizeForDedup(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return WHITESPACE_PATTERN.matcher(raw.trim()).replaceAll(" ");
    }

    private static String hashDedupKey(String rawKey) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(rawKey.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >>> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ignored) {
            return rawKey;
        }
    }
}
