package com.example.call_log_manager;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.role.RoleManager;
import android.app.Service;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.PixelFormat;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.CallLog;
import android.provider.Settings;
import android.provider.Telephony;
import android.telephony.PhoneStateListener;
import android.telephony.SmsManager;
import android.telephony.TelephonyManager;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.util.Log;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.ContextThemeWrapper;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONObject;

import androidx.core.content.ContextCompat;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;

/**
 * === Tối ưu v3 (phản hồi nhanh + thiết bị yếu + chạy liên tục 24/7) ===
 * - View recycling: tái sử dụng view thay vì removeAllViews + re-inflate mỗi refresh
 * - Cached LayoutInflater & SharedPreferences: giảm IPC/lookup overhead
 * - ThreadLocalRandom thay vì java.util.Random: lock-free, nhẹ hơn
 * - ContentObserver debounce 400ms: phản hồi nhanh khi có cuộc gọi mới
 * - PhoneStateListener: chủ động phát hiện cuộc gọi kết thúc và refresh ngay
 * - Giảm Toast frequency: chỉ hiển thị khi thật sự cần thiết
 */
public class FloatingWindowService extends Service {
    private static final String TAG = "FloatingWindowService";
    private static final String CHANNEL_ID = "floating_window_channel";
    private static final int NOTIFICATION_ID = 1001;
    private static final String PREFS_NAME = "floating_window_state";
    private static final Pattern DIACRITICS_PATTERN = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final Pattern NON_DIGITS_PATTERN = Pattern.compile("\\D");
    private static final Pattern NON_PHONE_CHARS_PATTERN = Pattern.compile("[^0-9+]");
    public static final String ACTION_SHOW_CALL_RECORD_PILL = "com.example.call_log_manager.action.SHOW_CALL_RECORD_PILL";
    public static final String ACTION_HIDE_CALL_RECORD_PILL = "com.example.call_log_manager.action.HIDE_CALL_RECORD_PILL";
    private static volatile FloatingWindowService activeService;

    public static boolean isServiceActive() {
        return activeService != null;
    }

    private WindowManager windowManager;
    private WindowManager.LayoutParams windowParams;
    private View floatingView;
    private View callRecordPillView;
    private WindowManager.LayoutParams callRecordParams;
    private CallRecorderCoordinator.RecordingStateListener callRecordListener;
    private CallRecorderCoordinator.RecordingUiState latestRecordingUiState;
    private boolean callRecordTimerActive = false;
    private static boolean isFloatingWindowShowing = false;

    private LinearLayout floatingContainer;
    private LinearLayout callsContainer;
    private LinearLayout paymentQueueFilter;
    private ScrollView callsScrollView;
    private Button batchUpdateButton;
    private Button paymentTrackingButton;
    private TextView paymentPendingTab;
    private TextView paymentReceivedTab;
    private TextView panelResizeHandle;
    private LinearLayout smsInputContainer;
    private TextView smsTemplateWarning;
    private LinearLayout smsQuickNotesContainer;
    private int selectedQuickNoteIndex = -1;

    private static class SmsQuickNoteItem {
        final String label;
        final String content;

        SmsQuickNoteItem(String label, String content) {
            this.label = label != null ? label.trim() : "";
            this.content = content != null ? content.trim() : "";
        }

        String getDisplayLabel() {
            return !label.isEmpty() ? label : content;
        }
    }

    private final List<SmsQuickNoteItem> currentQuickNotes = new ArrayList<>();
    private EditText amountInput;
    private Button sendSmsButton, sendZaloButton, cancelSmsButton;

    // === Cached objects - giảm repeated lookups ===
    private LayoutInflater cachedInflater;
    private SharedPreferences cachedPrefs;

    // Model dữ liệu và View đại diện cho từng cuộc gọi trong popup
    private static class CallItemHolder {
        int callId = -1;
        String rawPhone = "";
        String displayText = "";
        View itemView;
        TextView phoneView;
        TextView durationView;
        Button smsButton;
        Button updateButton;
    }

    private final List<CallItemHolder> currentCallHolders = new ArrayList<>();
    private int pendingSmsCallIndex = -1;

    private ContentObserver callLogObserver;
    private volatile boolean isSelfUpdating = false;
    private boolean bubbleMode = true;
    private boolean panelExpanded = false;
    private boolean paymentQueueMode = false;
    private boolean paymentQueueShowingReceived = false;

    // === PhoneStateListener: chủ động phát hiện kết thúc cuộc gọi ===
    private TelephonyManager telephonyManager;
    private PhoneStateListener phoneStateListener;
    private boolean wasInCall = false;

    private final ExecutorService backgroundExecutor = Executors.newFixedThreadPool(2);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable debouncedCallRefresh = this::onNewCallDetected;
    private final Runnable callRecordTimerRunnable = new Runnable() {
        @Override
        public void run() {
            if (!callRecordTimerActive || callRecordPillView == null) return;
            if (latestRecordingUiState != null) {
                updateCallRecordPillUi(latestRecordingUiState);
            }
            mainHandler.postDelayed(this, 1000L);
        }
    };

    private SharedPreferences getPrefs() {
        if (cachedPrefs == null) {
            cachedPrefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        }
        return cachedPrefs;
    }

    private LayoutInflater getInflater() {
        if (cachedInflater == null) {
            cachedInflater = LayoutInflater.from(this);
        }
        return cachedInflater;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        activeService = this;
        startForegroundServiceNotification();

        boolean shouldShow = getPrefs().getBoolean("is_showing", false);
        isFloatingWindowShowing = shouldShow;
        registerPhoneStateListener();
        if (shouldShow && floatingView == null) {
            mainHandler.post(this::showFloatingBubble);
        }

        // Tự động khôi phục Fake GPS nếu trước đó đang bật
        try {
            SharedPreferences fakeGpsPrefs = getSharedPreferences("fake_gps_state", MODE_PRIVATE);
            if (fakeGpsPrefs.getBoolean("is_running", false)) {
                float lat = fakeGpsPrefs.getFloat("latitude", 0.0f);
                float lng = fakeGpsPrefs.getFloat("longitude", 0.0f);
                if (lat != 0.0f || lng != 0.0f) {
                    MockLocationManager.getInstance(this).startMockLocation(lat, lng);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void registerCallLogObserver() {
        if (callLogObserver != null) return;

        callLogObserver = new ContentObserver(mainHandler) {
            @Override
            public void onChange(boolean selfChange, Uri uri) {
                super.onChange(selfChange, uri);
                if (isSelfUpdating || floatingView == null || bubbleMode) {
                    return;
                }
                // Debounce 400ms: đủ nhanh để phản hồi, tránh multiple triggers
                mainHandler.removeCallbacks(debouncedCallRefresh);
                mainHandler.postDelayed(debouncedCallRefresh, 400);
            }
        };

        try {
            getContentResolver().registerContentObserver(
                CallLog.Calls.CONTENT_URI,
                true,
                callLogObserver
            );
        } catch (Exception e) {
            Log.e(TAG, "Lỗi khi đăng ký ContentObserver: ", e);
        }

        // Đăng ký PhoneStateListener để phát hiện cuộc gọi kết thúc chủ động
        registerPhoneStateListener();
    }

    private void unregisterCallLogObserver() {
        if (callLogObserver != null) {
            try {
                getContentResolver().unregisterContentObserver(callLogObserver);
                callLogObserver = null;
            } catch (Exception e) {
                Log.e(TAG, "Lỗi khi hủy ContentObserver: ", e);
            }
        }
    }

    /**
     * PhoneStateListener: lắng nghe trạng thái cuộc gọi.
     * Khi cuộc gọi kết thúc (IDLE sau khi đang gọi), trigger refresh sau 1.2s
     * để chờ hệ thống ghi call log entry.
     */
    @SuppressWarnings("deprecation")
    private void registerPhoneStateListener() {
        if (phoneStateListener != null) return;
        try {
            telephonyManager = (TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
            if (telephonyManager == null) return;

            phoneStateListener = new PhoneStateListener() {
                @Override
                public void onCallStateChanged(int state, String phoneNumber) {
                    CallRecorderCoordinator.INSTANCE.onCallStateChanged(
                            FloatingWindowService.this,
                            state,
                            phoneNumber
                    );
                    if (state == TelephonyManager.CALL_STATE_OFFHOOK
                            || state == TelephonyManager.CALL_STATE_RINGING) {
                        wasInCall = true;
                    } else if (state == TelephonyManager.CALL_STATE_IDLE && wasInCall) {
                        wasInCall = false;
                        // Cuộc gọi vừa kết thúc → refresh sau 1.2s (chờ hệ thống ghi log)
                        if (floatingView != null && !bubbleMode) {
                            mainHandler.removeCallbacks(debouncedCallRefresh);
                            mainHandler.postDelayed(debouncedCallRefresh, 1200);
                        }
                    }
                }
            };
            telephonyManager.listen(phoneStateListener, PhoneStateListener.LISTEN_CALL_STATE);
        } catch (Exception e) {
            Log.e(TAG, "Error registering PhoneStateListener", e);
        }
    }

    @SuppressWarnings("deprecation")
    private void unregisterPhoneStateListener() {
        if (telephonyManager != null && phoneStateListener != null) {
            try {
                telephonyManager.listen(phoneStateListener, PhoneStateListener.LISTEN_NONE);
            } catch (Exception ignored) {
            }
            phoneStateListener = null;
        }
    }

    /**
     * Lấy số lượng cuộc gọi cần hiển thị (cấu hình trong SharedPreferences, mặc định 4)
     */
    private int getDisplayCallCount() {
        return Math.max(2, Math.min(6, getPrefs().getInt("display_call_count", 4)));
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private int getAvailableScreenWidth() {
        return getResources().getDisplayMetrics().widthPixels;
    }

    private int getAvailableScreenHeight() {
        return getResources().getDisplayMetrics().heightPixels;
    }

    private int getPanelWidth() {
        // Keep the panel within the display even on narrow/low-resolution devices.
        int availableWidth = Math.max(dp(1), getAvailableScreenWidth() - dp(16));
        int proportionalWidth = (int) (getAvailableScreenWidth() * 0.56f);
        int preferredWidth = Math.min(dp(196), Math.max(dp(150), proportionalWidth));
        if (panelExpanded) {
            int savedWidthDp = getPrefs().getInt("expanded_panel_width_dp", 0);
            if (savedWidthDp > 0) {
                preferredWidth = Math.max(dp(150), dp(savedWidthDp));
            }
        }
        return Math.min(availableWidth, preferredWidth);
    }

    private void sizeHeaderActions() {
        if (floatingView == null) return;
        int buttonSize = Math.max(dp(26), Math.min(dp(40), (getPanelWidth() - dp(36)) / 5));
        int[] buttonIds = {
            R.id.batch_update_button,
            R.id.payment_tracking_button,
            R.id.quick_timemark_button,
            R.id.toggle_panel_button,
            R.id.close_button
        };
        for (int buttonId : buttonIds) {
            View button = floatingView.findViewById(buttonId);
            if (button == null) continue;
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) button.getLayoutParams();
            params.width = buttonSize;
            params.height = buttonSize;
            button.setLayoutParams(params);
        }
    }

    private View.OnTouchListener createPanelResizeTouchListener() {
        return new View.OnTouchListener() {
            private int startX;
            private int startWidth;
            private int startContentHeight;
            private float startTouchX;
            private float startTouchY;
            private boolean anchoredToRight;
            private boolean resizeContent;
            private boolean changed;

            @Override
            public boolean onTouch(View view, MotionEvent event) {
                if (!panelExpanded || floatingView == null || windowParams == null
                    || windowManager == null || callsScrollView == null) {
                    return false;
                }

                if (event.getAction() == MotionEvent.ACTION_DOWN) {
                    startX = windowParams.x;
                    startWidth = windowParams.width > 0 ? windowParams.width : floatingView.getWidth();
                    startTouchX = event.getRawX();
                    startTouchY = event.getRawY();
                    anchoredToRight = startX + startWidth / 2 >= getAvailableScreenWidth() / 2;
                    startContentHeight = callsScrollView.getLayoutParams().height;
                    if (startContentHeight < 0) startContentHeight = 0;
                    resizeContent = callsContainer != null && callsContainer.getChildCount() > 0;
                    changed = false;
                    return true;
                }

                if (event.getAction() == MotionEvent.ACTION_MOVE) {
                    int horizontalDirection = anchoredToRight ? -1 : 1;
                    int requestedWidth = startWidth
                        + Math.round((event.getRawX() - startTouchX) * horizontalDirection);
                    int screenWidth = getAvailableScreenWidth();
                    int maximumWidth = Math.max(dp(150), screenWidth - dp(16));
                    int minimumWidth = Math.min(dp(150), maximumWidth);
                    int newWidth = Math.max(minimumWidth, Math.min(maximumWidth, requestedWidth));

                    int newContentHeight = startContentHeight;
                    if (resizeContent) {
                        int maxContentHeight = Math.max(dp(48), getAvailableScreenHeight()
                            - windowParams.y - dp(120));
                        int requestedHeight = startContentHeight
                            + Math.round(event.getRawY() - startTouchY);
                        newContentHeight = Math.max(dp(48), Math.min(maxContentHeight, requestedHeight));
                    }

                    if (newWidth != windowParams.width || newContentHeight != startContentHeight) {
                        changed = true;
                        windowParams.width = newWidth;
                        windowParams.x = anchoredToRight
                            ? startX + startWidth - newWidth
                            : startX;
                        if (resizeContent) {
                            callsScrollView.getLayoutParams().height = newContentHeight;
                            callsScrollView.requestLayout();
                        }
                        try {
                            windowManager.updateViewLayout(floatingView, windowParams);
                        } catch (Exception ignored) {
                        }
                    }
                    return true;
                }

                if (event.getAction() == MotionEvent.ACTION_UP
                    || event.getAction() == MotionEvent.ACTION_CANCEL) {
                    if (changed) {
                        float density = getResources().getDisplayMetrics().density;
                        SharedPreferences.Editor editor = getPrefs().edit()
                            .putInt("expanded_panel_width_dp", Math.round(windowParams.width / density))
                            .putInt("floating_x", windowParams.x)
                            .putInt("floating_y", windowParams.y);
                        if (resizeContent) {
                            editor.putInt("expanded_panel_content_height_dp", Math.round(
                                callsScrollView.getLayoutParams().height / density
                            ));
                        }
                        editor.apply();
                        floatingView.post(FloatingWindowService.this::keepOverlayOnScreen);
                    }
                    return true;
                }
                return true;
            }
        };
    }

    private int getExpandedContentHeightLimit() {
        final int screenHeight = getAvailableScreenHeight();
        int maxHeight = Math.max(dp(80), Math.min(dp(300), screenHeight - dp(120)));
        int savedHeightDp = getPrefs().getInt("expanded_panel_content_height_dp", 0);
        if (savedHeightDp > 0) {
            return Math.max(dp(48), Math.min(maxHeight, dp(savedHeightDp)));
        }
        return Math.max(dp(112), Math.min(dp(220), (int) (screenHeight * 0.22f)));
    }

    private int getCallListHeight(int callCount) {
        if (callCount <= 0) return 0;
        int rowContentHeight = dp(39) * callCount;
        if (panelExpanded) {
            return Math.min(rowContentHeight, getExpandedContentHeightLimit());
        }
        int compactLimit = Math.max(dp(78), Math.min(dp(120), (int) (getAvailableScreenHeight() * 0.16f)));
        return Math.min(rowContentHeight, compactLimit);
    }

    private int getPaymentQueueHeight() {
        if (panelExpanded) return getExpandedContentHeightLimit();
        int screenBasedHeight = (int) (getAvailableScreenHeight() * 0.20f);
        int panelChromeHeight = dp(84);
        int contentBudget = Math.max(dp(40), getAvailableScreenHeight() - panelChromeHeight);
        return Math.max(dp(40), Math.min(dp(120), Math.min(screenBasedHeight, contentBudget)));
    }

    private int getOverlayCallCount() {
        if (bubbleMode) return 0;
        int requested = getDisplayCallCount();
        if (!panelExpanded) return Math.min(2, requested);
        // The panel stays visually small; additional configured rows scroll inside it.
        return requested;
    }

    /**
     * Đọc CallLog trên Background Thread và cập nhật danh sách động trên UI.
     * View recycling: tái sử dụng view cũ thay vì removeAllViews + re-inflate.
     */
    private void onNewCallDetected() {
        if (floatingView == null || bubbleMode) return;
        final int targetCount = getOverlayCallCount();

        backgroundExecutor.execute(() -> {
            try {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
                    return;
                }

                ContentResolver resolver = getContentResolver();
                String[] projection = {
                    CallLog.Calls._ID,
                    CallLog.Calls.NUMBER,
                    CallLog.Calls.CACHED_NAME,
                    CallLog.Calls.DURATION,
                    CallLog.Calls.DATE,
                    CallLog.Calls.TYPE
                };
                String sortOrder = CallLog.Calls.DATE + " DESC";
                Uri limitedUri = CallLog.Calls.CONTENT_URI.buildUpon()
                    .appendQueryParameter(CallLog.Calls.LIMIT_PARAM_KEY, String.valueOf(targetCount + 4))
                    .build();

                Cursor cursor;
                try {
                    cursor = resolver.query(limitedUri, projection, null, null, sortOrder);
                } catch (Exception ignored) {
                    cursor = resolver.query(CallLog.Calls.CONTENT_URI, projection, null, null, sortOrder);
                }
                final List<CallItemData> loadedCalls = new ArrayList<>();

                if (cursor != null) {
                    final int colId = cursor.getColumnIndex(CallLog.Calls._ID);
                    final int colNumber = cursor.getColumnIndex(CallLog.Calls.NUMBER);
                    final int colName = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME);

                    while (cursor.moveToNext() && loadedCalls.size() < targetCount) {
                        int id = colId != -1 ? cursor.getInt(colId) : -1;
                        String rawPhone = colNumber != -1 ? cursor.getString(colNumber) : "";
                        String name = colName != -1 ? cursor.getString(colName) : null;
                        String displayText = (name != null && !name.isEmpty()) ? name + " (" + rawPhone + ")" : rawPhone;

                        loadedCalls.add(new CallItemData(id, rawPhone, displayText));
                    }
                    cursor.close();
                }

                mainHandler.post(() -> updateCallsUi(loadedCalls, targetCount));
            } catch (Exception e) {
                Log.e(TAG, "Lỗi khi xử lý cuộc gọi mới: ", e);
            }
        });
    }

    private static class CallItemData {
        final int id;
        final String rawPhone;
        final String displayText;

        CallItemData(int id, String rawPhone, String displayText) {
            this.id = id;
            this.rawPhone = rawPhone;
            this.displayText = displayText;
        }
    }

    /**
     * View Recycling: tái sử dụng view có sẵn thay vì xóa hết rồi inflate lại.
     * Giảm ~70% GC pressure và giảm thời gian render.
     */
    private void updateCallsUi(List<CallItemData> loadedCalls, int targetCount) {
        if (floatingView == null || bubbleMode || callsContainer == null || paymentQueueMode) return;

        if (batchUpdateButton != null) {
            batchUpdateButton.setText("⚡");
        }

        final int newCount = loadedCalls.size();
        final int oldCount = currentCallHolders.size();

        // Bước 1: Xóa view thừa nếu danh sách mới ngắn hơn
        while (currentCallHolders.size() > newCount) {
            int lastIdx = currentCallHolders.size() - 1;
            callsContainer.removeViewAt(lastIdx);
            currentCallHolders.remove(lastIdx);
        }

        // Bước 2: Cập nhật dữ liệu cho các view có sẵn (tái sử dụng - không inflate mới)
        for (int i = 0; i < Math.min(oldCount, newCount); i++) {
            final int index = i;
            CallItemData data = loadedCalls.get(i);
            CallItemHolder holder = currentCallHolders.get(i);

            holder.callId = data.id;
            holder.rawPhone = data.rawPhone;
            holder.displayText = data.displayText;
            boolean hasName = data.displayText != null && data.displayText.contains("(") && data.displayText.contains(")");
            holder.phoneView.setText(data.displayText != null ? data.displayText : "...");
            holder.phoneView.setTextColor(hasName ? 0xFFFFFFFF : 0xFF90CAF9);
            holder.phoneView.setContentDescription("Chạm để mở Zalo theo số " + data.rawPhone);
            holder.phoneView.setOnClickListener(v -> openZalo(holder.rawPhone));
            holder.durationView.setVisibility(View.GONE);
            holder.updateButton.setOnClickListener(v -> updateSingleCallDuration(index));
            holder.smsButton.setOnClickListener(v -> showSmsInput(index));
        }

        // Bước 3: Inflate thêm view mới nếu danh sách mới dài hơn
        for (int i = oldCount; i < newCount; i++) {
            final int index = i;
            CallItemData data = loadedCalls.get(i);

            View itemView = getInflater().inflate(R.layout.floating_call_item, callsContainer, false);
            TextView phoneView = itemView.findViewById(R.id.item_phone_number);
            TextView durationView = itemView.findViewById(R.id.item_duration);
            Button smsButton = itemView.findViewById(R.id.item_sms_button);
            Button updateButton = itemView.findViewById(R.id.item_update_button);

            boolean hasName = data.displayText != null && data.displayText.contains("(") && data.displayText.contains(")");
            phoneView.setText(data.displayText != null ? data.displayText : "...");
            phoneView.setTextColor(hasName ? 0xFFFFFFFF : 0xFF90CAF9);
            durationView.setVisibility(View.GONE);

            CallItemHolder holder = new CallItemHolder();
            holder.callId = data.id;
            holder.rawPhone = data.rawPhone;
            holder.displayText = data.displayText;
            holder.itemView = itemView;
            holder.phoneView = phoneView;
            holder.durationView = durationView;
            holder.smsButton = smsButton;
            holder.updateButton = updateButton;

            phoneView.setContentDescription("Chạm để mở Zalo theo số " + data.rawPhone);
            phoneView.setOnClickListener(v -> openZalo(holder.rawPhone));
            updateButton.setOnClickListener(v -> updateSingleCallDuration(index));
            smsButton.setOnClickListener(v -> showSmsInput(index));

            currentCallHolders.add(holder);
            callsContainer.addView(itemView);
        }

        if (callsScrollView != null) {
            callsScrollView.getLayoutParams().height = getCallListHeight(newCount);
            callsScrollView.requestLayout();
        }
    }

    private void startForegroundServiceNotification() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Call Log Manager Floating Service",
                    NotificationManager.IMPORTANCE_LOW
                );
                NotificationManager manager = getSystemService(NotificationManager.class);
                if (manager != null) {
                    manager.createNotificationChannel(channel);
                }
            }

            Intent launchIntent = getPackageManager().getLaunchIntentForPackage(getPackageName());
            android.app.PendingIntent pendingIntent = null;
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
                int flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    flags |= android.app.PendingIntent.FLAG_IMMUTABLE;
                }
                pendingIntent = android.app.PendingIntent.getActivity(this, 0, launchIntent, flags);
            }

            Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);

            String notifText = (floatingView == null && callRecordPillView != null)
                ? "Cuộc gọi đang diễn ra · Bấm nút Ghi âm trên màn hình nếu cần"
                : "Bong bóng và dịch vụ đang chạy ngầm";
            builder.setContentTitle("APP NVPTTT")
                .setContentText(notifText)
                .setSmallIcon(android.R.drawable.ic_menu_call)
                .setOngoing(true);
            if (pendingIntent != null) {
                builder.setContentIntent(pendingIntent);
            }

            Notification notification = builder.build();
            startForeground(NOTIFICATION_ID, notification);
        } catch (Exception e) {
            Log.e(TAG, "Error starting foreground service notification", e);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForegroundServiceNotification();
        if (intent != null) {
            String actionExtra = intent.getStringExtra("action");
            String intentAction = intent.getAction();
            String resolved = actionExtra != null ? actionExtra : intentAction;

            if ("show".equals(resolved)) {
                _saveFloatingWindowState(true);
                showFloatingBubble();
            } else if ("hide".equals(resolved)) {
                _saveFloatingWindowState(false);
                hideFloatingWindow(true);
            } else if ("refresh_count".equals(resolved)) {
                if (floatingView != null && !bubbleMode) {
                    onNewCallDetected();
                }
            } else if ("refresh_opacity".equals(resolved)) {
                applyCurrentOpacity();
            } else if (ACTION_SHOW_CALL_RECORD_PILL.equals(resolved)) {
                mainHandler.post(this::showCallRecordPill);
            } else if (ACTION_HIDE_CALL_RECORD_PILL.equals(resolved)) {
                mainHandler.post(this::hideCallRecordPill);
            }
        } else {
            // Intent null: Service được Android tự khởi động lại sau khi bị kill (START_STICKY)
            if (getPrefs().getBoolean("is_showing", false) && floatingView == null) {
                mainHandler.post(this::showFloatingBubble);
            }
        }
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        // Khi người dùng vuốt đóng app trong màn hình đa nhiệm (Recent apps),
        // giữ cho foreground service và bong bóng tiếp tục sống nếu đang bật
        if (getPrefs().getBoolean("is_showing", false)) {
            startForegroundServiceNotification();
            if (floatingView == null) {
                mainHandler.post(this::showFloatingBubble);
            }
        }
    }

    private boolean canDrawOverlay() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (!Settings.canDrawOverlays(this)) {
                Log.e(TAG, "SYSTEM_ALERT_WINDOW permission not granted");
                return false;
            }
        }
        return true;
    }

    private void ensureWindowParams(int width, int height) {
        if (windowManager == null) {
            windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        }
        if (windowParams != null) {
            windowParams.width = width;
            windowParams.height = height;
            return;
        }

        windowParams = new WindowManager.LayoutParams(
            width,
            height,
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        );

        windowParams.gravity = Gravity.TOP | Gravity.START;
        SharedPreferences prefs = getPrefs();
        windowParams.x = prefs.getInt("floating_x", dp(12));
        windowParams.y = prefs.getInt("floating_y", dp(100));
    }

    private void replaceFloatingView(int layoutRes, int width, int height) {
        ensureWindowParams(width, height);
        if (floatingView != null) {
            try {
                windowManager.removeViewImmediate(floatingView);
            } catch (Exception ignored) {
            }
        }
        floatingView = getInflater().inflate(layoutRes, null);
        windowParams.width = width;
        windowParams.height = height;
        // A bubble snapped to the right edge must not leave the larger panel off-screen.
        windowParams.x = Math.max(0, Math.min(windowParams.x, Math.max(0, getAvailableScreenWidth() - width)));
        windowParams.y = Math.max(0, Math.min(windowParams.y, Math.max(0, getAvailableScreenHeight() - dp(56))));
        windowManager.addView(floatingView, windowParams);
        applyCurrentOpacity();
        floatingView.post(this::keepOverlayOnScreen);
        isFloatingWindowShowing = true;
        _saveFloatingWindowState(true);
    }

    private void applyCurrentOpacity() {
        if (floatingView == null) return;
        int opacityPercent;
        if (bubbleMode) {
            opacityPercent = getPrefs().getInt("bubble_opacity", 80);
            opacityPercent = Math.max(20, Math.min(100, opacityPercent));
        } else {
            opacityPercent = getPrefs().getInt("panel_opacity", 95);
            opacityPercent = Math.max(50, Math.min(100, opacityPercent));
        }
        float alpha = opacityPercent / 100.0f;
        floatingView.setAlpha(alpha);
    }

    private void keepOverlayOnScreen() {
        if (floatingView == null || windowManager == null || windowParams == null) return;
        int viewWidth = floatingView.getWidth();
        int viewHeight = floatingView.getHeight();
        if (viewWidth <= 0 || viewHeight <= 0) return;

        int x = Math.max(0, Math.min(windowParams.x, Math.max(0, getAvailableScreenWidth() - viewWidth)));
        int y = Math.max(0, Math.min(windowParams.y, Math.max(0, getAvailableScreenHeight() - viewHeight)));
        if (x == windowParams.x && y == windowParams.y) return;
        windowParams.x = x;
        windowParams.y = y;
        try {
            windowManager.updateViewLayout(floatingView, windowParams);
        } catch (Exception ignored) {
        }
    }

    private void updateBubbleBadge() {
        if (floatingView == null || !bubbleMode) return;
        TextView badgeView = floatingView.findViewById(R.id.bubble_badge);
        if (badgeView == null) return;

        backgroundExecutor.execute(() -> {
            try {
                JSONArray records = PaymentTrackingStore.getActiveRecords(this);
                int pendingCount = 0;
                for (int i = 0; i < records.length(); i++) {
                    JSONObject r = records.optJSONObject(i);
                    if (r == null) continue;
                    String status = r.optString("status");
                    if ("done".equals(status)) continue;
                    boolean received = "received".equals(status) || r.optBoolean("received", false);
                    if (!received) {
                        String channel = r.optString("channel", "sms");
                        String smsStatus = r.optString("smsStatus");
                        if ("sms".equals(channel) && !"sent".equals(smsStatus) && !"simulated".equals(smsStatus)) {
                            continue;
                        }
                        pendingCount++;
                    }
                }
                final int finalCount = pendingCount;
                mainHandler.post(() -> {
                    if (floatingView == null || !bubbleMode) return;
                    TextView badge = floatingView.findViewById(R.id.bubble_badge);
                    if (badge == null) return;
                    if (finalCount > 0) {
                        badge.setVisibility(View.VISIBLE);
                        badge.setText(finalCount > 9 ? "9+" : String.valueOf(finalCount));
                    } else {
                        badge.setVisibility(View.GONE);
                    }
                });
            } catch (Exception e) {
                Log.e(TAG, "Error updating bubble badge", e);
            }
        });
    }

    private void clearPanelViewReferences() {
        floatingContainer = null;
        callsContainer = null;
        paymentQueueFilter = null;
        callsScrollView = null;
        batchUpdateButton = null;
        paymentTrackingButton = null;
        paymentPendingTab = null;
        paymentReceivedTab = null;
        panelResizeHandle = null;
        smsInputContainer = null;
        smsTemplateWarning = null;
        smsQuickNotesContainer = null;
        amountInput = null;
        sendSmsButton = null;
        sendZaloButton = null;
        cancelSmsButton = null;
        currentCallHolders.clear();
        currentQuickNotes.clear();
    }

    private void showFloatingBubble() {
        if (!canDrawOverlay()) return;
        if (floatingView != null && bubbleMode) return;

        bubbleMode = true;
        panelExpanded = false;
        paymentQueueMode = false;
        unregisterCallLogObserver();
        mainHandler.removeCallbacks(debouncedCallRefresh);
        clearPanelViewReferences();

        try {
            replaceFloatingView(R.layout.floating_bubble, dp(56), dp(56));
            floatingView.setOnClickListener(v -> showFloatingPanel(false));
            FloatingTouchListener touchListener = new FloatingTouchListener(windowManager, floatingView, this, true);
            floatingView.setOnTouchListener(touchListener);
            floatingView.post(touchListener::snapToEdges);
            updateBubbleBadge();
        } catch (Exception e) {
            Log.e(TAG, "Error showing floating bubble", e);
            Toast.makeText(this, "Cannot show floating bubble", Toast.LENGTH_SHORT).show();
        }
    }

    private void showFloatingPanel(boolean expanded) {
        if (!canDrawOverlay()) return;

        bubbleMode = false;
        panelExpanded = expanded;
        currentCallHolders.clear();
        try {
            replaceFloatingView(R.layout.floating_window, getPanelWidth(), WindowManager.LayoutParams.WRAP_CONTENT);
        } catch (Exception e) {
            Log.e(TAG, "Error showing floating panel", e);
            Toast.makeText(this, "Cannot show floating panel", Toast.LENGTH_SHORT).show();
            return;
        }

        floatingContainer = floatingView.findViewById(R.id.floating_container);
        callsContainer = floatingView.findViewById(R.id.calls_container);
        callsScrollView = floatingView.findViewById(R.id.calls_scroll_view);
        paymentQueueFilter = floatingView.findViewById(R.id.payment_queue_filter);
        paymentPendingTab = floatingView.findViewById(R.id.payment_pending_tab);
        paymentReceivedTab = floatingView.findViewById(R.id.payment_received_tab);
        batchUpdateButton = floatingView.findViewById(R.id.batch_update_button);
        paymentTrackingButton = floatingView.findViewById(R.id.payment_tracking_button);
        sizeHeaderActions();

        if (paymentPendingTab != null) {
            paymentPendingTab.setOnClickListener(v -> {
                paymentQueueShowingReceived = false;
                renderPaymentQueue();
            });
        }
        if (paymentReceivedTab != null) {
            paymentReceivedTab.setOnClickListener(v -> {
                paymentQueueShowingReceived = true;
                renderPaymentQueue();
            });
        }
        if (paymentQueueFilter != null && !paymentQueueMode) {
            paymentQueueFilter.setVisibility(View.GONE);
        }

        // SMS controls
        smsInputContainer = floatingView.findViewById(R.id.sms_input_container);
        smsTemplateWarning = floatingView.findViewById(R.id.sms_template_warning);
        if (smsTemplateWarning != null) {
            smsTemplateWarning.setOnClickListener(v -> {
                hideSmsInput();
                openMainApp();
            });
        }
        smsQuickNotesContainer = floatingView.findViewById(R.id.sms_quick_notes_container);
        amountInput = floatingView.findViewById(R.id.amount_input);
        TextView clearAmountButton = floatingView.findViewById(R.id.clear_amount_button);
        if (clearAmountButton != null && amountInput != null) {
            clearAmountButton.setOnClickListener(v -> {
                amountInput.setText("");
                amountInput.requestFocus();
            });
            amountInput.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    clearAmountButton.setVisibility(s != null && s.length() > 0 ? View.VISIBLE : View.GONE);
                }
                @Override
                public void afterTextChanged(Editable s) {}
            });
        }
        sendSmsButton = floatingView.findViewById(R.id.send_sms_button);
        sendZaloButton = floatingView.findViewById(R.id.send_zalo_button);
        cancelSmsButton = floatingView.findViewById(R.id.cancel_sms_button);
        panelResizeHandle = floatingView.findViewById(R.id.panel_resize_handle);
        if (panelResizeHandle != null) {
            panelResizeHandle.setVisibility(panelExpanded ? View.VISIBLE : View.GONE);
            panelResizeHandle.setOnTouchListener(createPanelResizeTouchListener());
        }

        // Cập nhật text nút Batch Update
        if (batchUpdateButton != null) {
            batchUpdateButton.setText("⚡");
            batchUpdateButton.setContentDescription("Cập nhật các cuộc gọi đang hiển thị");
            batchUpdateButton.setOnClickListener(v -> updateAllCurrentCalls());
        }

        updatePaymentTrackingButton();
        if (paymentTrackingButton != null) {
            paymentTrackingButton.setOnClickListener(v -> {
                if (paymentQueueMode) {
                    showCallListInPanel();
                } else {
                    showPaymentQueue();
                }
            });
        }

        View quickTimeMarkButton = floatingView.findViewById(R.id.quick_timemark_button);
        if (quickTimeMarkButton != null) {
            quickTimeMarkButton.setOnClickListener(v -> openTimeMarkCamera());
        }

        Button togglePanelButton = floatingView.findViewById(R.id.toggle_panel_button);
        if (togglePanelButton != null) {
            togglePanelButton.setText(panelExpanded ? "⌃" : "⌄");
            togglePanelButton.setOnClickListener(v -> showFloatingPanel(!panelExpanded));
        }

        // SMS action buttons
        if (sendSmsButton != null) sendSmsButton.setOnClickListener(v -> sendSms());
        if (sendZaloButton != null) sendZaloButton.setOnClickListener(v -> sendZalo());
        if (cancelSmsButton != null) cancelSmsButton.setOnClickListener(v -> hideSmsInput());

        Button closeButton = floatingView.findViewById(R.id.close_button);
        if (closeButton != null) {
            closeButton.setText("−");
            closeButton.setContentDescription("Thu gọn thành bong bóng");
            closeButton.setOnClickListener(v -> showFloatingBubble());
        }

        View dragHandle = floatingView.findViewById(R.id.header_drag_handle);
        if (dragHandle != null) {
            dragHandle.setOnTouchListener(new FloatingTouchListener(windowManager, floatingView, this));
        }
        View rightDragHandle = floatingView.findViewById(R.id.header_drag_handle_right);
        if (rightDragHandle != null) {
            rightDragHandle.setOnTouchListener(new FloatingTouchListener(windowManager, floatingView, this));
        }

        registerCallLogObserver();
        if (paymentQueueMode) {
            renderPaymentQueue();
        } else {
            onNewCallDetected();
        }
    }

    private void updatePaymentTrackingButton() {
        if (paymentTrackingButton == null) return;
        if (paymentQueueMode) {
            paymentTrackingButton.setText("↩");
            paymentTrackingButton.setContentDescription("Quay lại danh sách cuộc gọi");
        } else {
            paymentTrackingButton.setText("₫");
            paymentTrackingButton.setContentDescription("Mở danh sách khoản chuyển khoản đang chờ");
        }
    }

    private void showPaymentQueue() {
        if (floatingView == null || bubbleMode || callsContainer == null) return;
        unregisterCallLogObserver();
        mainHandler.removeCallbacks(debouncedCallRefresh);
        paymentQueueMode = true;
        paymentQueueShowingReceived = false;
        currentCallHolders.clear();
        callsContainer.removeAllViews();
        if (paymentQueueFilter != null) paymentQueueFilter.setVisibility(View.VISIBLE);
        if (callsScrollView != null) {
            callsScrollView.getLayoutParams().height = getPaymentQueueHeight();
            callsScrollView.setVisibility(View.VISIBLE);
            callsScrollView.requestLayout();
        }
        if (smsInputContainer != null) smsInputContainer.setVisibility(View.GONE);
        updatePaymentTrackingButton();
        renderPaymentQueue();
    }

    private void showCallListInPanel() {
        if (floatingView == null || bubbleMode || callsContainer == null) return;
        paymentQueueMode = false;
        paymentQueueShowingReceived = false;
        if (paymentQueueFilter != null) paymentQueueFilter.setVisibility(View.GONE);
        registerCallLogObserver();
        currentCallHolders.clear();
        callsContainer.removeAllViews();
        updatePaymentTrackingButton();
        onNewCallDetected();
    }

    private void renderPaymentQueue() {
        if (floatingView == null || bubbleMode || !paymentQueueMode || callsContainer == null) return;
        currentCallHolders.clear();
        callsContainer.removeAllViews();
        if (callsScrollView != null) {
            callsScrollView.getLayoutParams().height = getPaymentQueueHeight();
            callsScrollView.requestLayout();
        }
        if (paymentQueueFilter != null) paymentQueueFilter.setVisibility(View.VISIBLE);

        backgroundExecutor.execute(() -> {
            final JSONArray records = PaymentTrackingStore.getActiveRecords(this);
            final Set<String> podIds = new HashSet<>();
            for (int i = 0; i < records.length(); i++) {
                JSONObject r = records.optJSONObject(i);
                if (r == null) continue;
                String id = r.optString("id", "");
                String img = r.optString("imagePath", "").trim();
                if (!id.isEmpty() && !img.isEmpty() && new File(img).isFile()) {
                    podIds.add(id);
                }
            }
            mainHandler.post(() -> renderPaymentQueueRecords(records, podIds));
        });
    }

    private void renderPaymentQueueRecords(JSONArray records, Set<String> podIds) {
        if (floatingView == null || bubbleMode || !paymentQueueMode || callsContainer == null) return;
        currentCallHolders.clear();
        callsContainer.removeAllViews();

        int pendingCount = 0;
        int receivedCount = 0;
        for (int index = records.length() - 1; index >= 0; index--) {
            JSONObject record = records.optJSONObject(index);
            if (record == null) continue;
            String channel = record.optString("channel", "sms");
            String smsStatus = record.optString("smsStatus");
            if ("sms".equals(channel)
                && !"sent".equals(smsStatus) && !"simulated".equals(smsStatus)) continue;

            String status = record.optString("status");
            if ("done".equals(status)) {
                continue;
            }

            boolean received = "received".equals(status);
            if (received) receivedCount++;
            else pendingCount++;

            if (received == paymentQueueShowingReceived) {
                boolean hasPod = podIds.contains(record.optString("id", ""));
                addPaymentQueueRow(record, received, hasPod);
            }
        }

        updatePaymentQueueTabs(pendingCount, receivedCount);

        int visibleCount = paymentQueueShowingReceived ? receivedCount : pendingCount;
        if (visibleCount == 0) {
            TextView emptyView = new TextView(this);
            emptyView.setText(paymentQueueShowingReceived
                ? "Chưa có khoản đã nhận"
                : "Không có khoản chờ chuyển khoản");
            emptyView.setTextColor(0xCCFFFFFF);
            emptyView.setTextSize(12);
            emptyView.setGravity(Gravity.CENTER);
            emptyView.setPadding(dp(6), dp(8), dp(6), dp(8));
            callsContainer.addView(emptyView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ));
        }
        if (callsScrollView != null) callsScrollView.scrollTo(0, 0);
        fitScrollViewToContent(getPaymentQueueHeight());
        floatingView.post(this::keepOverlayOnScreen);
    }

    private void fitScrollViewToContent(int maximumHeight) {
        if (callsContainer == null || callsScrollView == null) return;
        int measuredWidth = callsScrollView.getMeasuredWidth();
        if (measuredWidth <= 0) {
            measuredWidth = Math.max(dp(1), getPanelWidth() - dp(8));
        }
        callsContainer.measure(
            View.MeasureSpec.makeMeasureSpec(measuredWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        );
        int fittedHeight = Math.min(Math.max(0, maximumHeight), callsContainer.getMeasuredHeight());
        if (callsScrollView.getLayoutParams().height != fittedHeight) {
            callsScrollView.getLayoutParams().height = fittedHeight;
            callsScrollView.requestLayout();
            if (floatingView != null) floatingView.post(this::keepOverlayOnScreen);
        }
    }

    private void updatePaymentQueueTabs(int pendingCount, int receivedCount) {
        if (paymentPendingTab != null) {
            paymentPendingTab.setText("Chờ (" + pendingCount + ")");
            stylePaymentQueueTab(paymentPendingTab, !paymentQueueShowingReceived);
        }
        if (paymentReceivedTab != null) {
            paymentReceivedTab.setText("Đã nhận (" + receivedCount + ")");
            stylePaymentQueueTab(paymentReceivedTab, paymentQueueShowingReceived);
        }
    }

    private void stylePaymentQueueTab(TextView tab, boolean selected) {
        tab.setBackgroundColor(selected ? 0xFF1565C0 : 0xFFE8E8E8);
        tab.setTextColor(selected ? 0xFFFFFFFF : 0xFF444444);
        tab.setContentDescription((selected ? "Đang xem " : "Mở danh sách ")
            + tab.getText().toString());
    }

    private void addPaymentQueueRow(JSONObject record, boolean received, boolean hasPod) {
        String id = record.optString("id", "");
        String phone = record.optString("phone", "");
        String digits = NON_DIGITS_PATTERN.matcher(phone).replaceAll("");
        String lastFour = digits.length() > 4 ? digits.substring(digits.length() - 4) : digits;
        String orderCode = record.optString("orderCode", "").trim();
        String amount = record.optString("amount", "").trim();
        boolean customerReplied = record.optBoolean("customerReplied", false);
        String replyMessage = record.optString("replyMessage", "").trim();
        String imagePath = record.optString("imagePath", "").trim();
        boolean simulated = "simulated".equals(record.optString("smsStatus"));
        boolean zalo = "zalo".equals(record.optString("channel", "sms"));
        String deliveryStatus = record.optString("deliveryStatus", "");
        boolean isZero = "0".equals(amount) || "0đ".equalsIgnoreCase(amount) || "0d".equalsIgnoreCase(amount);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(8), dp(6), dp(8), dp(6));

        // Soft pastel card background with border stroke & rounded corners
        GradientDrawable cardGd = new GradientDrawable();
        cardGd.setCornerRadius(dp(9));
        int bgColor;
        int strokeColor;
        if (received) {
            bgColor = 0xFFE8F5E9; // Light pastel green
            strokeColor = 0xFFA5D6A7;
        } else if (simulated) {
            bgColor = 0xFFFBE9E7; // Light pastel peach/orange
            strokeColor = 0xFFFFCCBC;
        } else if (customerReplied) {
            bgColor = 0xFFE1F5FE; // Light pastel blue
            strokeColor = 0xFF81D4FA;
        } else {
            bgColor = 0xFFFFF8E1; // Light pastel amber/cream
            strokeColor = 0xFFFFE082;
        }
        cardGd.setColor(bgColor);
        cardGd.setStroke(dp(1), strokeColor);
        row.setBackground(cardGd);

        // Header Row: [Channel Badge] + [0đ Badge] + Order Code / Status
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        // Mini channel badge
        TextView channelBadge = new TextView(this);
        channelBadge.setText(zalo ? "Zalo" : "SMS");
        channelBadge.setTextSize(9);
        channelBadge.setTypeface(null, Typeface.BOLD);
        channelBadge.setTextColor(zalo ? 0xFF1565C0 : 0xFF37474F);
        GradientDrawable channelBadgeGd = new GradientDrawable();
        channelBadgeGd.setColor(zalo ? 0xFFBBDEFB : 0xFFCFD8DC);
        channelBadgeGd.setCornerRadius(dp(4));
        channelBadge.setBackground(channelBadgeGd);
        channelBadge.setPadding(dp(4), dp(1), dp(4), dp(1));
        headerRow.addView(channelBadge);

        if (isZero) {
            TextView zeroBadge = new TextView(this);
            zeroBadge.setText("0đ");
            zeroBadge.setTextSize(9);
            zeroBadge.setTypeface(null, Typeface.BOLD);
            zeroBadge.setTextColor(0xFF4A148C);
            GradientDrawable zeroBadgeGd = new GradientDrawable();
            zeroBadgeGd.setColor(0xFFE1BEE7);
            zeroBadgeGd.setCornerRadius(dp(4));
            zeroBadge.setBackground(zeroBadgeGd);
            zeroBadge.setPadding(dp(4), dp(1), dp(4), dp(1));
            LinearLayout.LayoutParams zeroParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            );
            zeroParams.setMarginStart(dp(4));
            headerRow.addView(zeroBadge, zeroParams);
        }

        TextView orderView = new TextView(this);
        String headerTitle;
        if (zalo) {
            String statusText = "sent_confirmed".equals(deliveryStatus)
                ? "đã gửi"
                : ("draft_ready".equals(deliveryStatus)
                    ? "chờ gửi"
                    : ("chat_opened".equals(deliveryStatus)
                        ? "đã mở chat"
                        : ("awaiting_scan".equals(deliveryStatus)
                            ? "chờ quét"
                            : "chờ xác nhận")));
            headerTitle = statusText + " · " + (orderCode.isEmpty() ? "Chưa quét mã" : "Đơn " + orderCode);
        } else {
            headerTitle = (simulated ? "SMS ảo · " : (customerReplied ? "✉ Phản hồi · " : ""))
                + (orderCode.isEmpty() ? "Chưa quét mã" : "Đơn " + orderCode);
        }
        orderView.setText(headerTitle);
        orderView.setTextColor(0xFF263238);
        orderView.setTextSize(11);
        orderView.setSingleLine(true);
        orderView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (!orderCode.isEmpty()) {
            orderView.setTextColor(0xFF1565C0);
            orderView.setTypeface(null, Typeface.BOLD);
            orderView.setPaintFlags(
                orderView.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG
            );
            orderView.setContentDescription("Sao chép mã vận đơn " + orderCode
                + ". Nhấn giữ để mở ứng dụng.");
            orderView.setOnClickListener(v -> copyOrderCode(orderCode));
            orderView.setOnLongClickListener(v -> {
                openGhnTracking(orderCode);
                return true;
            });
        }
        LinearLayout.LayoutParams orderParams = new LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            1f
        );
        orderParams.setMarginStart(dp(6));
        headerRow.addView(orderView, orderParams);
        row.addView(headerRow);

        // Action Row: SĐT + Số tiền + Nút Pill ("✓ Nhận" / "POD")
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        actionRow.setPadding(0, dp(4), 0, 0);

        TextView detailsView = new TextView(this);
        detailsView.setText(lastFour.isEmpty() ? "Không rõ SĐT" : "••" + lastFour);
        detailsView.setTextColor(0xFF546E7A);
        detailsView.setTextSize(11);
        detailsView.setSingleLine(true);
        detailsView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (!phone.trim().isEmpty()) {
            detailsView.setTextColor(0xFF1565C0);
            detailsView.setPaintFlags(
                detailsView.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG
            );
            detailsView.setContentDescription(
                "Mở " + (zalo ? "Zalo" : "tin nhắn SMS") + " tới số điện thoại có 4 số cuối "
                    + (lastFour.isEmpty() ? "không rõ" : lastFour)
            );
            detailsView.setOnClickListener(v -> {
                if (zalo) openZalo(phone);
                else openSmsConversation(phone);
            });
        }

        TextView amountView = new TextView(this);
        amountView.setText(amount.isEmpty() ? "" : (isZero ? "0đ" : amount + "đ"));
        amountView.setTextColor(isZero ? 0xFF4A148C : 0xFFC2185B);
        amountView.setTextSize(12);
        amountView.setTypeface(null, Typeface.BOLD);
        amountView.setGravity(Gravity.CENTER_VERTICAL);
        amountView.setSingleLine(true);
        amountView.setEllipsize(android.text.TextUtils.TruncateAt.END);

        // Modern Pill Button
        Button receivedButton = new Button(this);
        if (received) {
            receivedButton.setText(hasPod ? "POD" : "✓ Xong");
        } else {
            receivedButton.setText("✓ Nhận");
        }
        receivedButton.setTextSize(11);
        receivedButton.setTextColor(0xFFFFFFFF);
        receivedButton.setTypeface(null, Typeface.BOLD);
        GradientDrawable pillGd = new GradientDrawable();
        pillGd.setCornerRadius(dp(12));
        pillGd.setColor(received ? (hasPod ? 0xFF1565C0 : 0xFF2E7D32) : 0xFF2E7D32);
        receivedButton.setBackground(pillGd);
        receivedButton.setMinWidth(0);
        receivedButton.setMinimumWidth(0);
        receivedButton.setMinHeight(0);
        receivedButton.setMinimumHeight(0);
        receivedButton.setPadding(dp(10), dp(4), dp(10), dp(4));
        receivedButton.setContentDescription(received
            ? (hasPod ? "Xem ảnh POD của đơn hàng" : "Đánh dấu đơn hàng đã xong (Done)")
            : "Đánh dấu khoản chuyển khoản đã nhận");
        receivedButton.setOnClickListener(v -> {
            if (received) {
                if (hasPod) {
                    openPaymentPod(id, imagePath);
                } else {
                    receivedButton.setEnabled(false);
                    backgroundExecutor.execute(() -> {
                        boolean updated = PaymentTrackingStore.setStatus(FloatingWindowService.this, id, "done");
                        mainHandler.post(() -> {
                            if (updated) {
                                PaymentTrackingEventBus.notifyRecordsChanged();
                                renderPaymentQueue();
                                Toast.makeText(FloatingWindowService.this, "Đã chuyển đơn sang Đã xong", Toast.LENGTH_SHORT).show();
                            } else {
                                receivedButton.setEnabled(true);
                            }
                        });
                    });
                }
            } else {
                receivedButton.setEnabled(false);
                backgroundExecutor.execute(() -> {
                    boolean updated = PaymentTrackingStore.setReceived(FloatingWindowService.this, id, true);
                    mainHandler.post(() -> {
                        if (updated) {
                            PaymentTrackingEventBus.notifyRecordsChanged();
                            renderPaymentQueue();
                        } else {
                            receivedButton.setEnabled(true);
                        }
                    });
                });
            }
        });
        if (received && hasPod) {
            receivedButton.setOnLongClickListener(v -> {
                receivedButton.setEnabled(false);
                backgroundExecutor.execute(() -> {
                    boolean updated = PaymentTrackingStore.setStatus(FloatingWindowService.this, id, "done");
                    mainHandler.post(() -> {
                        if (updated) {
                            PaymentTrackingEventBus.notifyRecordsChanged();
                            renderPaymentQueue();
                            Toast.makeText(FloatingWindowService.this, "Đã chuyển đơn sang Đã xong", Toast.LENGTH_SHORT).show();
                        } else {
                            receivedButton.setEnabled(true);
                        }
                    });
                });
                return true;
            });
        }

        actionRow.addView(detailsView, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (!amount.isEmpty()) {
            LinearLayout.LayoutParams amountParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            );
            amountParams.setMargins(dp(6), 0, dp(6), 0);
            actionRow.addView(amountView, amountParams);
        }
        actionRow.addView(receivedButton, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ));
        row.addView(actionRow);

        if (received && customerReplied && !replyMessage.isEmpty()) {
            TextView replyView = new TextView(this);
            replyView.setText("Khách: " + replyMessage);
            replyView.setTextColor(0xFF455A64);
            replyView.setTextSize(10);
            replyView.setMaxLines(2);
            replyView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            replyView.setPadding(dp(4), dp(3), dp(4), dp(2));
            GradientDrawable replyGd = new GradientDrawable();
            replyGd.setColor(0x18000000);
            replyGd.setCornerRadius(dp(4));
            replyView.setBackground(replyGd);
            replyView.setContentDescription("Nội dung khách nhắn: " + replyMessage);
            LinearLayout.LayoutParams replyParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            );
            replyParams.setMargins(0, dp(4), 0, 0);
            row.addView(replyView, replyParams);
        }

        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        );
        rowParams.setMargins(0, 0, 0, dp(5));
        callsContainer.addView(row, rowParams);
    }

    private void openGhnTracking(String orderCode) {
        if (orderCode == null || orderCode.trim().isEmpty()) return;
        try {
            GhnAppLauncher.open(this, orderCode);
        } catch (Exception e) {
            Log.e(TAG, "Could not open app", e);
            Toast.makeText(this, "Không mở được ứng dụng", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean copyOrderCode(String orderCode) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) {
            Toast.makeText(this, "Không sao chép được mã vận đơn.", Toast.LENGTH_SHORT).show();
            return true;
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("Mã vận đơn", orderCode));
        Toast.makeText(this, "Đã sao chép mã vận đơn " + orderCode, Toast.LENGTH_SHORT).show();
        return true;
    }

    private void openSmsConversation(String rawPhone) {
        String cleanPhone = rawPhone == null ? "" : NON_PHONE_CHARS_PATTERN.matcher(rawPhone).replaceAll("");
        if (cleanPhone.isEmpty()) {
            Toast.makeText(this, "Không có số điện thoại để mở tin nhắn", Toast.LENGTH_SHORT).show();
            return;
        }

        String smsPackage = Telephony.Sms.getDefaultSmsPackage(this);
        boolean callLogHoldsSmsRole = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            RoleManager roles = getSystemService(RoleManager.class);
            callLogHoldsSmsRole = roles != null && roles.isRoleHeld(RoleManager.ROLE_SMS);
        }
        callLogHoldsSmsRole = callLogHoldsSmsRole || getPackageName().equals(smsPackage);
        if (callLogHoldsSmsRole) {
            smsPackage = getSharedPreferences("fake_sms_role", MODE_PRIVATE)
                .getString("previous_sms_package", "");
        }
        if (smsPackage == null || smsPackage.isEmpty() || getPackageName().equals(smsPackage)) {
            Intent sendTo = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:"));
            android.content.pm.ResolveInfo resolved = getPackageManager().resolveActivity(
                sendTo, PackageManager.MATCH_DEFAULT_ONLY);
            if (resolved != null && resolved.activityInfo != null
                && !getPackageName().equals(resolved.activityInfo.packageName)) {
                smsPackage = resolved.activityInfo.packageName;
            }
        }
        if (callLogHoldsSmsRole && (smsPackage == null || smsPackage.isEmpty()
            || getPackageName().equals(smsPackage))) {
            Toast.makeText(this, "Hãy chọn lại ứng dụng SMS thường dùng để mở hội thoại", Toast.LENGTH_LONG).show();
            return;
        }

        Intent intent = new Intent(
            Intent.ACTION_VIEW,
            Uri.fromParts("sms", cleanPhone, null)
        );
        if (smsPackage != null && !smsPackage.isEmpty()
            && !getPackageName().equals(smsPackage)) {
            intent.setPackage(smsPackage);
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(intent);
        } catch (Exception error) {
            Log.e(TAG, "Could not open SMS conversation", error);
            Toast.makeText(this, "Không mở được ứng dụng SMS", Toast.LENGTH_SHORT).show();
        }
    }

    private void openPaymentPod(String recordId, String imagePath) {
        backgroundExecutor.execute(() -> {
            boolean exists = imagePath != null && !imagePath.isEmpty() && new File(imagePath).isFile();
            if (!exists) {
                boolean markedDone = recordId != null && !recordId.isEmpty()
                    && PaymentTrackingStore.setStatus(FloatingWindowService.this, recordId, "done");
                mainHandler.post(() -> {
                    if (markedDone) {
                        PaymentTrackingEventBus.notifyRecordsChanged();
                        renderPaymentQueue();
                        Toast.makeText(FloatingWindowService.this, "Đơn không có ảnh POD -> Đã chuyển sang Đã xong", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(FloatingWindowService.this, "Đơn này chưa có ảnh POD", Toast.LENGTH_SHORT).show();
                    }
                });
                return;
            }
            mainHandler.post(() -> {
                try {
                    Intent intent = new Intent(FloatingWindowService.this, PaymentPodViewerActivity.class);
                    intent.putExtra(PaymentPodViewerActivity.EXTRA_RECORD_ID, recordId);
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(intent);
                } catch (Exception error) {
                    Log.e(TAG, "Could not open POD image", error);
                    Toast.makeText(FloatingWindowService.this, "Không mở được ảnh POD", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void openTimeMarkCamera() {
        try {
            Intent intent = new Intent(this, TimeMarkCaptureActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            startActivity(intent);
        } catch (Exception e) {
            Log.e(TAG, "Could not open TimeMark camera", e);
            Toast.makeText(this, "Không thể mở TimeMark", Toast.LENGTH_SHORT).show();
        }
    }

    private void openZalo(String rawPhone) {
        if (rawPhone == null || rawPhone.trim().isEmpty()) {
            Toast.makeText(this, "Không có số điện thoại để mở Zalo", Toast.LENGTH_SHORT).show();
            return;
        }

        String phoneDigits = NON_DIGITS_PATTERN.matcher(rawPhone).replaceAll("");
        if (phoneDigits.startsWith("84") && phoneDigits.length() >= 11) {
            phoneDigits = "0" + phoneDigits.substring(2);
        }
        if (phoneDigits.isEmpty()) {
            Toast.makeText(this, "Số điện thoại không hợp lệ", Toast.LENGTH_SHORT).show();
            return;
        }

        try {
            Intent intent = new Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://zalo.me/" + Uri.encode(phoneDigits))
            );
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            startActivity(intent);
        } catch (Exception e) {
            Log.e(TAG, "Không thể mở Zalo theo số điện thoại", e);
            Toast.makeText(this, "Không mở được liên kết Zalo", Toast.LENGTH_SHORT).show();
        }
    }

    // ============== SMS Logic ==============

    private String getSavedSmsTemplate() {
        String template = getPrefs().getString("sms_template", "");
        return template != null ? template.trim() : "";
    }

    private void openMainApp() {
        try {
            Intent launchIntent = getPackageManager().getLaunchIntentForPackage(getPackageName());
            if (launchIntent == null) {
                launchIntent = new Intent(this, MainActivity.class);
            }
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(launchIntent);
        } catch (Exception e) {
            Log.e(TAG, "Không thể mở ứng dụng chính để cấu hình mẫu SMS", e);
        }
    }

    private void showSmsInput(int callIndex) {
        performHapticFeedback();
        if (callIndex < 0 || callIndex >= currentCallHolders.size()) {
            Toast.makeText(this, "Không tìm thấy cuộc gọi", Toast.LENGTH_SHORT).show();
            return;
        }

        CallItemHolder holder = currentCallHolders.get(callIndex);
        pendingSmsCallIndex = callIndex;

        String targetPhone = holder.rawPhone;
        if (targetPhone == null || targetPhone.isEmpty()) {
            Toast.makeText(this, "Không có số điện thoại", Toast.LENGTH_SHORT).show();
            return;
        }

        if (smsTemplateWarning != null) {
            smsTemplateWarning.setVisibility(
                getSavedSmsTemplate().isEmpty() ? View.VISIBLE : View.GONE
            );
        }

        if (smsInputContainer != null) {
            smsInputContainer.setVisibility(View.VISIBLE);
            if (callsScrollView != null) callsScrollView.setVisibility(View.GONE);
            if (panelResizeHandle != null) panelResizeHandle.setVisibility(View.GONE);
            TextView header = floatingView.findViewById(R.id.header_drag_handle);
            if (header != null) header.setText("→ " + targetPhone);
            floatingView.post(this::keepOverlayOnScreen);
        }
        if (amountInput != null) {
            amountInput.setText("");
            amountInput.requestFocus();
        }
        TextView clearBtn = floatingView != null ? floatingView.findViewById(R.id.clear_amount_button) : null;
        if (clearBtn != null) clearBtn.setVisibility(View.GONE);

        loadAndRenderQuickNotes();

        setWindowFocusable(true);

        mainHandler.postDelayed(() -> {
            if (amountInput != null) {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.showSoftInput(amountInput, InputMethodManager.SHOW_IMPLICIT);
                }
            }
        }, 200);
    }

    private void hideSmsInput() {
        pendingSmsCallIndex = -1;
        selectedQuickNoteIndex = -1;
        if (smsQuickNotesContainer != null) {
            smsQuickNotesContainer.removeAllViews();
        }

        if (amountInput != null) {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(amountInput.getWindowToken(), 0);
            }
            amountInput.setText("");
        }
        TextView clearBtnHide = floatingView != null ? floatingView.findViewById(R.id.clear_amount_button) : null;
        if (clearBtnHide != null) clearBtnHide.setVisibility(View.GONE);

        if (smsInputContainer != null) {
            smsInputContainer.setVisibility(View.GONE);
            if (callsScrollView != null) callsScrollView.setVisibility(View.VISIBLE);
            if (panelResizeHandle != null) {
                panelResizeHandle.setVisibility(panelExpanded ? View.VISIBLE : View.GONE);
            }
            TextView header = floatingView.findViewById(R.id.header_drag_handle);
            if (header != null) header.setText("•••");
            floatingView.post(this::keepOverlayOnScreen);
        }

        setWindowFocusable(false);
    }

    public static String removeAccents(String text) {
        if (text == null || text.isEmpty()) return "";
        String normalized = text.replace("Đ", "D").replace("đ", "d").replace("₫", "d");
        normalized = Normalizer.normalize(normalized, Normalizer.Form.NFD);
        return DIACRITICS_PATTERN.matcher(normalized).replaceAll("");
    }

    private void loadAndRenderQuickNotes() {
        if (smsQuickNotesContainer == null) return;
        smsQuickNotesContainer.removeAllViews();
        selectedQuickNoteIndex = -1;

        currentQuickNotes.clear();
        String json = getPrefs().getString("sms_quick_notes", null);
        if (json != null && !json.trim().isEmpty()) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    Object obj = arr.opt(i);
                    if (obj instanceof JSONObject) {
                        JSONObject o = (JSONObject) obj;
                        String l = o.optString("label", "").trim();
                        String c = o.optString("content", "").trim();
                        if (!l.isEmpty() || !c.isEmpty()) {
                            currentQuickNotes.add(new SmsQuickNoteItem(l, c));
                        }
                    } else if (obj instanceof String) {
                        String s = ((String) obj).trim();
                        if (!s.isEmpty()) {
                            currentQuickNotes.add(new SmsQuickNoteItem(s, s));
                        }
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Loi doc sms_quick_notes", e);
            }
        }
        if (currentQuickNotes.isEmpty()) {
            currentQuickNotes.add(new SmsQuickNoteItem("Bảo vệ", "gui hang tai bao ve"));
            currentQuickNotes.add(new SmsQuickNoteItem("Cô nước", "gui hang co ban nuoc"));
            currentQuickNotes.add(new SmsQuickNoteItem("Shopee 0đ", "don shopee 0d gui trong thung EMG"));
        }

        for (int i = 0; i < currentQuickNotes.size() && i < 6; i++) {
            final int index = i;
            SmsQuickNoteItem item = currentQuickNotes.get(i);
            TextView btn = new TextView(this);
            btn.setText(item.getDisplayLabel());
            btn.setTextSize(11);
            btn.setMaxLines(1);
            btn.setEllipsize(TextUtils.TruncateAt.END);
            btn.setPadding(dp(8), dp(4), dp(8), dp(4));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(26)
            );
            lp.setMarginEnd(dp(4));
            btn.setLayoutParams(lp);

            updateQuickNoteButtonVisual(btn, false);

            btn.setOnClickListener(v -> {
                performHapticFeedback();
                if (selectedQuickNoteIndex == index) {
                    selectedQuickNoteIndex = -1;
                } else {
                    selectedQuickNoteIndex = index;
                    SmsQuickNoteItem sel = currentQuickNotes.get(index);
                    String check0 = removeAccents(sel.label + " " + sel.content).toLowerCase(Locale.ROOT);
                    if ((check0.contains("0d") || check0.contains("0 vnd") || check0.contains("0 d"))
                            && amountInput != null && amountInput.getText().toString().trim().isEmpty()) {
                        amountInput.setText("0");
                    }
                }
                refreshQuickNoteButtonsUI();
            });

            smsQuickNotesContainer.addView(btn);
        }
    }

    private void updateQuickNoteButtonVisual(TextView button, boolean isSelected) {
        GradientDrawable gd = new GradientDrawable();
        if (isSelected) {
            gd.setColor(0xFF1976D2);
            gd.setStroke(dp(1), 0xFF90CAF9);
            button.setTextColor(0xFFFFFFFF);
            button.setTypeface(null, Typeface.BOLD);
        } else {
            gd.setColor(0x33FFFFFF);
            gd.setStroke(dp(1), 0x33FFFFFF);
            button.setTextColor(0xDDFFFFFF);
            button.setTypeface(null, Typeface.NORMAL);
        }
        gd.setCornerRadius(dp(6));
        button.setBackground(gd);
    }

    private void refreshQuickNoteButtonsUI() {
        if (smsQuickNotesContainer == null) return;
        for (int i = 0; i < smsQuickNotesContainer.getChildCount(); i++) {
            View child = smsQuickNotesContainer.getChildAt(i);
            if (child instanceof TextView) {
                updateQuickNoteButtonVisual((TextView) child, i == selectedQuickNoteIndex);
            }
        }
    }

    private void sendSms() {
        if (pendingSmsCallIndex < 0 || pendingSmsCallIndex >= currentCallHolders.size()) {
            Toast.makeText(this, "Chưa chọn số điện thoại", Toast.LENGTH_SHORT).show();
            return;
        }

        CallItemHolder holder = currentCallHolders.get(pendingSmsCallIndex);
        String targetPhone = holder.rawPhone;
        if (targetPhone == null || targetPhone.isEmpty()) {
            Toast.makeText(this, "Số điện thoại không hợp lệ", Toast.LENGTH_SHORT).show();
            return;
        }

        String cleanPhone = NON_PHONE_CHARS_PATTERN.matcher(targetPhone).replaceAll("");
        if (cleanPhone.isEmpty()) {
            cleanPhone = targetPhone;
        }

        String enteredAmount = "";
        if (amountInput != null) {
            enteredAmount = amountInput.getText().toString().trim();
        }

        String selectedNote = "";
        String noteLowerCheck = "";
        if (selectedQuickNoteIndex >= 0 && selectedQuickNoteIndex < currentQuickNotes.size()) {
            SmsQuickNoteItem sel = currentQuickNotes.get(selectedQuickNoteIndex);
            selectedNote = sel.content.isEmpty() ? sel.label : sel.content;
            noteLowerCheck = removeAccents(sel.label + " " + sel.content).toLowerCase(Locale.ROOT);
        }

        boolean isZeroOrder = "0".equals(enteredAmount) || "00".equals(enteredAmount)
            || "0đ".equalsIgnoreCase(enteredAmount) || "0d".equalsIgnoreCase(enteredAmount)
            || "0vnd".equalsIgnoreCase(enteredAmount);

        if (enteredAmount.isEmpty() && !noteLowerCheck.isEmpty()) {
            if (noteLowerCheck.contains("0d") || noteLowerCheck.contains("0 vnd") || noteLowerCheck.contains("0 d")) {
                isZeroOrder = true;
                enteredAmount = "0";
            }
        }

        if (enteredAmount.isEmpty()) {
            Toast.makeText(this, "Vui lòng nhập số tiền hoặc 0", Toast.LENGTH_SHORT).show();
            return;
        }

        String amount = isZeroOrder ? "0" : normalizePaymentAmount(enteredAmount);
        if (amount == null) {
            Toast.makeText(this, "Số tiền không hợp lệ", Toast.LENGTH_SHORT).show();
            return;
        }
        if ("0".equals(amount)) {
            isZeroOrder = true;
        }

        String baseTemplate = getSavedSmsTemplate();

        String message;
        if (isZeroOrder) {
            // Trường hợp nhập số 0 vào ô tiền: không hiện mẫu tài khoản, chỉ hiện Đơn hàng 0 VND - "mẫu tin nhắn"
            String base0 = "Don hang 0 VND";
            if (!selectedNote.isEmpty()) {
                message = base0 + " - " + selectedNote;
            } else {
                message = base0;
            }
        } else {
            if (baseTemplate.isEmpty()) {
                Toast.makeText(
                    this,
                    "Chưa cài mẫu SMS tài khoản ngân hàng. Vui lòng nhập mẫu SMS trong ứng dụng trước khi gửi nhanh!",
                    Toast.LENGTH_LONG
                ).show();
                hideSmsInput();
                openMainApp();
                return;
            }
            String baseAmount = amount + " VND";
            if (!selectedNote.isEmpty()) {
                message = baseTemplate + " " + baseAmount + " - " + selectedNote;
            } else {
                message = baseTemplate + " " + baseAmount;
            }
        }

        // Tự động chuyển toàn bộ tin nhắn thành không dấu để tối đa hoá độ dài (160 ký tự/tin theo chuẩn GSM 7-bit)
        final String finalMessage = removeAccents(message.trim());

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "⚠️ Chưa cấp quyền gửi SMS. Hãy cấp quyền trong App!", Toast.LENGTH_LONG).show();
            hideSmsInput();
            return;
        }

        // Tính toán số phần tin nhắn sẽ bị tính cước
        SmsManager checkSmsManager;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            checkSmsManager = getSystemService(SmsManager.class);
        } else {
            checkSmsManager = SmsManager.getDefault();
        }
        ArrayList<String> parts = checkSmsManager.divideMessage(finalMessage);
        final int partCount = parts != null ? parts.size() : 1;

        final String finalCleanPhone = cleanPhone;
        final String finalAmount = amount;

        if (partCount >= 2) {
            // Cảnh báo nếu tin nhắn bị tính là 2 SMS truyền thống trở lên
            showMultipartSmsWarningDialog(finalCleanPhone, finalMessage, partCount, () -> {
                executeSendSms(finalCleanPhone, finalAmount, finalMessage, partCount);
            });
        } else {
            executeSendSms(finalCleanPhone, finalAmount, finalMessage, 1);
        }
    }

    private void showMultipartSmsWarningDialog(String phone, String message, int partCount, Runnable onConfirm) {
        mainHandler.post(() -> {
            try {
                AlertDialog.Builder builder = new AlertDialog.Builder(
                    new ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                );
                builder.setTitle("⚠️ Cảnh báo cước " + partCount + " SMS");
                builder.setMessage("Tin nhắn dài (" + message.length() + " ký tự) sẽ bị nhà mạng tính cước " + partCount + " tin SMS viễn thông.\n\nNội dung gửi:\n\"" + message + "\"\n\nBạn có muốn gửi không?");
                builder.setPositiveButton("Gửi (" + partCount + " tin)", (dialog, which) -> {
                    onConfirm.run();
                });
                builder.setNegativeButton("Hủy", (dialog, which) -> {
                    dialog.dismiss();
                });
                AlertDialog dialog = builder.create();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    dialog.getWindow().setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);
                } else {
                    dialog.getWindow().setType(WindowManager.LayoutParams.TYPE_PHONE);
                }
                dialog.show();
            } catch (Exception e) {
                Log.e(TAG, "Không hiển thị được dialog cảnh báo SMS dài", e);
                onConfirm.run();
            }
        });
    }

    private void executeSendSms(String phone, String amount, String message, int partCount) {
        hideSmsInput();

        backgroundExecutor.execute(() -> {
            final String finalSessionId = PaymentTrackingStore.createSmsSession(FloatingWindowService.this, phone, amount, message);
            if (finalSessionId.isEmpty()) {
                mainHandler.post(() -> Toast.makeText(FloatingWindowService.this, "Không lưu được phiên nhắn tin", Toast.LENGTH_LONG).show());
                return;
            }

            mainHandler.post(() -> {
                try {
                    Intent scanIntent = new Intent(FloatingWindowService.this, OrderScanCaptureActivity.class);
                    scanIntent.putExtra(OrderScanCaptureActivity.EXTRA_SESSION_ID, finalSessionId);
                    scanIntent.putExtra(OrderScanCaptureActivity.EXTRA_PHONE, phone);
                    scanIntent.putExtra(OrderScanCaptureActivity.EXTRA_MESSAGE, message);
                    scanIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                    startActivity(scanIntent);
                } catch (Exception e) {
                    Log.e(TAG, "Không thể mở màn quét mã đơn", e);
                    Toast.makeText(FloatingWindowService.this, "Không thể mở camera quét mã đơn", Toast.LENGTH_LONG).show();
                }
            });

            try {
                SmsManager smsManager;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    smsManager = getSystemService(SmsManager.class);
                } else {
                    smsManager = SmsManager.getDefault();
                }

                String requestId = UUID.randomUUID().toString();
                Intent sentIntent = new Intent(FloatingWindowService.this, SmsSentResultReceiver.class);
                sentIntent.setAction(getPackageName() + ".SMS_SENT." + requestId);
                sentIntent.putExtra("sessionId", finalSessionId);
                PendingIntent sentPendingIntent = PendingIntent.getBroadcast(
                    FloatingWindowService.this,
                    requestId.hashCode(),
                    sentIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                );

                ArrayList<String> smsParts = smsManager.divideMessage(message);
                if (smsParts != null && smsParts.size() > 1) {
                    ArrayList<PendingIntent> sentIntents = new ArrayList<>();
                    sentIntents.add(sentPendingIntent);
                    for (int i = 1; i < smsParts.size(); i++) {
                        sentIntents.add(null);
                    }
                    smsManager.sendMultipartTextMessage(phone, null, smsParts, sentIntents, null);
                } else {
                    smsManager.sendTextMessage(phone, null, message, sentPendingIntent, null);
                }

                mainHandler.post(() -> {
                    performHapticFeedback();
                    String notice = partCount > 1
                        ? ("Đang gửi " + partCount + " SMS → " + phone)
                        : ("Đang gửi SMS → " + phone);
                    Toast.makeText(FloatingWindowService.this, notice, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                PaymentTrackingStore.setSmsStatus(FloatingWindowService.this, finalSessionId, false);
                Log.e(TAG, "Lỗi gửi SMS", e);
                mainHandler.post(() -> Toast.makeText(FloatingWindowService.this, "❌ Lỗi gửi SMS: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void sendZalo() {
        if (pendingSmsCallIndex < 0 || pendingSmsCallIndex >= currentCallHolders.size()) {
            Toast.makeText(this, "Chưa chọn số điện thoại", Toast.LENGTH_SHORT).show();
            return;
        }
        CallItemHolder holder = currentCallHolders.get(pendingSmsCallIndex);
        String targetPhone = holder.rawPhone;
        if (targetPhone == null || targetPhone.isEmpty()) {
            Toast.makeText(this, "Số điện thoại không hợp lệ", Toast.LENGTH_SHORT).show();
            return;
        }
        String cleanPhone = NON_PHONE_CHARS_PATTERN.matcher(targetPhone).replaceAll("");
        if (amountInput == null || amountInput.getText().toString().trim().isEmpty()) {
            Toast.makeText(this, "Vui lòng nhập số tiền", Toast.LENGTH_SHORT).show();
            return;
        }
        String amount = normalizePaymentAmount(amountInput.getText().toString().trim());
        if (amount == null) {
            Toast.makeText(this, "Số tiền không hợp lệ", Toast.LENGTH_SHORT).show();
            return;
        }

        if (sendZaloButton != null) {
            sendZaloButton.setEnabled(false);
            sendZaloButton.setText("…");
        }
        Toast.makeText(this, "Đang chuẩn bị thông tin chuyển khoản cho Zalo…", Toast.LENGTH_SHORT).show();
        final String finalPhone = cleanPhone;
        final String finalAmount = amount;
        backgroundExecutor.execute(() -> {
            final String sessionId;
            try {
                sessionId = PaymentQrShareManager.createZaloSession(
                    FloatingWindowService.this,
                    finalPhone,
                    finalAmount
                );
            } catch (Exception error) {
                Log.e(TAG, "Không thể chuẩn bị ảnh chuyển khoản cho chat Zalo", error);
                mainHandler.post(() -> {
                    if (sendZaloButton != null) {
                        sendZaloButton.setEnabled(true);
                        sendZaloButton.setText("Z");
                    }
                    Toast.makeText(FloatingWindowService.this, error.getMessage() == null
                        ? "Không chuẩn bị được ảnh QR chuyển khoản"
                        : error.getMessage(), Toast.LENGTH_LONG).show();
                });
                return;
            }

            JSONObject session = PaymentTrackingStore.findRecord(
                FloatingWindowService.this,
                sessionId
            );
            final String preparedMessage = session == null ? "" : session.optString("message", "");
            backgroundExecutor.execute(() -> PaymentQrShareManager.prepareAccountQrForZalo(
                FloatingWindowService.this,
                sessionId,
                finalAmount
            ));

            mainHandler.post(() -> {
                if (sendZaloButton != null) {
                    sendZaloButton.setEnabled(true);
                    sendZaloButton.setText("Z");
                }
                try {
                    Intent scanIntent = new Intent(
                        FloatingWindowService.this,
                        OrderScanCaptureActivity.class
                    );
                    scanIntent.putExtra(OrderScanCaptureActivity.EXTRA_SESSION_ID, sessionId);
                    scanIntent.putExtra(OrderScanCaptureActivity.EXTRA_PHONE, finalPhone);
                    scanIntent.putExtra(OrderScanCaptureActivity.EXTRA_MESSAGE, preparedMessage);
                    scanIntent.putExtra(OrderScanCaptureActivity.EXTRA_QR_IMAGE_PATH, "");
                    scanIntent.putExtra(OrderScanCaptureActivity.EXTRA_RETURN_TO_CHAT, true);
                    scanIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                    startActivity(scanIntent);
                    performHapticFeedback();
                    Toast.makeText(
                        FloatingWindowService.this,
                        "Quét đơn. Sau khi quét, CallLog mở Zalo theo số khách. QR đã xác nhận sẽ được chuẩn bị trong lúc quét.",
                        Toast.LENGTH_LONG
                    ).show();
                    hideSmsInput();
                } catch (Exception error) {
                    Log.e(TAG, "Không thể mở màn quét mã đơn", error);
                    Toast.makeText(FloatingWindowService.this,
                        "Đã lưu thông tin chuyển khoản nhưng không mở được camera quét đơn.",
                        Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private String normalizePaymentAmount(String rawAmount) {
        String digits = rawAmount == null ? "" : NON_DIGITS_PATTERN.matcher(rawAmount).replaceAll("");
        if (digits.isEmpty()) return null;

        try {
            long amount = Long.parseLong(digits);
            if (amount < 0) return null;
            if (amount == 0) return "0";
            // Short inputs are entered in thousand-dong units (for example,
            // 1923 means 1,923,000 VND). Longer values are treated as VND.
            if (amount <= 9999) amount = Math.multiplyExact(amount, 1000L);

            String rawValue = Long.toString(amount);
            StringBuilder formatted = new StringBuilder(rawValue.length() + rawValue.length() / 3);
            for (int index = 0; index < rawValue.length(); index++) {
                if (index > 0 && (rawValue.length() - index) % 3 == 0) {
                    formatted.append('.');
                }
                formatted.append(rawValue.charAt(index));
            }
            return formatted.toString();
        } catch (NumberFormatException | ArithmeticException ignored) {
            return null;
        }
    }

    private void setWindowFocusable(boolean focusable) {
        if (windowManager == null || floatingView == null || windowParams == null) return;
        try {
            if (focusable) {
                windowParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            } else {
                windowParams.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            }
            windowManager.updateViewLayout(floatingView, windowParams);
        } catch (Exception e) {
            Log.e(TAG, "Error updating window flags", e);
        }
    }

    // ============== Active Per-Call Record Pill ==============

    private void showCallRecordPill() {
        if (!canDrawOverlay()) return;
        if (windowManager == null) {
            windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        }
        if (windowManager == null) return;

        if (callRecordPillView == null) {
            callRecordPillView = getInflater().inflate(R.layout.floating_call_record_pill, null);
            callRecordParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            );
            callRecordParams.gravity = Gravity.TOP | Gravity.START;
            SharedPreferences prefs = getPrefs();
            int defaultX = Math.max(dp(8), getAvailableScreenWidth() - dp(152));
            int defaultY = Math.max(dp(120), getAvailableScreenHeight() / 3);
            callRecordParams.x = prefs.getInt("rec_pill_x", defaultX);
            callRecordParams.y = prefs.getInt("rec_pill_y", defaultY);
            clampCallRecordPillPosition();

            setupCallRecordPillTouch(callRecordPillView);
            try {
                windowManager.addView(callRecordPillView, callRecordParams);
            } catch (Exception e) {
                Log.e(TAG, "Không thể hiển thị nút ghi âm cuộc gọi", e);
                callRecordPillView = null;
                return;
            }
        }

        if (callRecordListener == null) {
            callRecordListener = state -> mainHandler.post(() -> {
                CallRecorderCoordinator.RecordingUiStatus prevStatus =
                    latestRecordingUiState != null ? latestRecordingUiState.getStatus() : null;
                latestRecordingUiState = state;
                if (!state.isCallOffhook()) {
                    hideCallRecordPill();
                    return;
                }
                if (state.getStatus() == CallRecorderCoordinator.RecordingUiStatus.ERROR
                    && prevStatus != CallRecorderCoordinator.RecordingUiStatus.ERROR
                    && state.getErrorMessage() != null
                    && !state.getErrorMessage().isEmpty()) {
                    Toast.makeText(FloatingWindowService.this, state.getErrorMessage(), Toast.LENGTH_LONG).show();
                }
                updateCallRecordPillUi(state);
            });
            CallRecorderCoordinator.INSTANCE.addListener(callRecordListener);
        } else {
            updateCallRecordPillUi(CallRecorderCoordinator.INSTANCE.currentUiState());
        }
        startForegroundServiceNotification();
    }

    private void hideCallRecordPill() {
        stopCallRecordTimer();
        if (callRecordListener != null) {
            CallRecorderCoordinator.INSTANCE.removeListener(callRecordListener);
            callRecordListener = null;
        }
        latestRecordingUiState = null;
        if (callRecordPillView != null && windowManager != null) {
            try {
                windowManager.removeViewImmediate(callRecordPillView);
            } catch (Exception ignored) {
                try {
                    windowManager.removeView(callRecordPillView);
                } catch (Exception ignored2) {}
            }
            callRecordPillView = null;
        }
        if (floatingView == null && !getPrefs().getBoolean("is_showing", false)) {
            unregisterPhoneStateListener();
            try {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } catch (Exception ignored) {}
            stopSelf();
        } else if (floatingView != null) {
            startForegroundServiceNotification();
        }
    }

    private void setupCallRecordPillTouch(View view) {
        final int touchSlopPx = ViewConfiguration.get(this).getScaledTouchSlop();
        view.setOnTouchListener(new View.OnTouchListener() {
            private int startX;
            private int startY;
            private float downRawX;
            private float downRawY;
            private boolean dragging;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (callRecordPillView == null || callRecordParams == null || windowManager == null) {
                    return false;
                }
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = callRecordParams.x;
                        startY = callRecordParams.y;
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        dragging = false;
                        return true;

                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - downRawX;
                        float dy = event.getRawY() - downRawY;
                        if (!dragging && (Math.abs(dx) > touchSlopPx || Math.abs(dy) > touchSlopPx)) {
                            dragging = true;
                        }
                        if (dragging) {
                            callRecordParams.x = startX + Math.round(dx);
                            callRecordParams.y = startY + Math.round(dy);
                            clampCallRecordPillPosition();
                            try {
                                windowManager.updateViewLayout(callRecordPillView, callRecordParams);
                            } catch (Exception ignored) {}
                        }
                        return true;

                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (dragging) {
                            dragging = false;
                            getPrefs().edit()
                                .putInt("rec_pill_x", callRecordParams.x)
                                .putInt("rec_pill_y", callRecordParams.y)
                                .apply();
                        } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                            performHapticFeedback();
                            CallRecorderCoordinator.INSTANCE.toggleManualRecording(FloatingWindowService.this);
                        }
                        return true;
                }
                return false;
            }
        });
    }

    private void clampCallRecordPillPosition() {
        if (callRecordParams == null) return;
        int viewW = (callRecordPillView != null && callRecordPillView.getWidth() > 0)
            ? callRecordPillView.getWidth() : dp(132);
        int viewH = (callRecordPillView != null && callRecordPillView.getHeight() > 0)
            ? callRecordPillView.getHeight() : dp(44);
        int maxX = Math.max(0, getAvailableScreenWidth() - viewW - dp(4));
        int maxY = Math.max(0, getAvailableScreenHeight() - viewH - dp(8));
        callRecordParams.x = Math.max(dp(4), Math.min(callRecordParams.x, maxX));
        callRecordParams.y = Math.max(dp(24), Math.min(callRecordParams.y, maxY));
    }

    private void updateCallRecordPillUi(CallRecorderCoordinator.RecordingUiState state) {
        if (callRecordPillView == null) return;

        TextView iconView = callRecordPillView.findViewById(R.id.call_record_pill_icon);
        TextView labelView = callRecordPillView.findViewById(R.id.call_record_pill_label);
        TextView hintView = callRecordPillView.findViewById(R.id.call_record_pill_hint);

        int bgColor;
        int strokeColor;
        String iconText;
        String labelText;
        String hintText = "";

        long elapsedSec = state.getStartedAtMs() > 0L
            ? Math.max(0L, (System.currentTimeMillis() - state.getStartedAtMs()) / 1000L)
            : 0L;
        String timerStr = String.format(Locale.US, "%02d:%02d", elapsedSec / 60L, elapsedSec % 60L);

        switch (state.getStatus()) {
            case STARTING:
                bgColor = 0xE6D97706;
                strokeColor = 0xFFFBBF24;
                iconText = "⏳";
                labelText = "Đang bật…";
                stopCallRecordTimer();
                break;

            case RECORDING:
                bgColor = 0xE6DC2626;
                strokeColor = 0xFFFCA5A5;
                iconText = state.getHasSignal() ? "🎙" : "⏹";
                labelText = "Dừng · " + timerStr;
                if (state.getHasSignal() && state.getAudioSource() != null && !state.getAudioSource().isEmpty()) {
                    hintText = "Có tiếng (" + state.getAudioSource() + ")";
                } else if (state.getAudioSource() != null && !state.getAudioSource().isEmpty()) {
                    hintText = "Đang thu (" + state.getAudioSource() + ")…";
                }
                startCallRecordTimer();
                break;

            case SILENCED:
                if (AppSettingsStore.isCallRecordingSilenceWarningEnabled(this)) {
                    bgColor = 0xE6C2410C;
                    strokeColor = 0xFFFDBA74;
                    iconText = "🔇";
                    labelText = "Không có tiếng · " + timerStr;
                    hintText = (state.getErrorMessage() != null && !state.getErrorMessage().isEmpty())
                        ? state.getErrorMessage()
                        : "Thử bật Loa ngoài";
                } else {
                    bgColor = 0xE6DC2626;
                    strokeColor = 0xFFFCA5A5;
                    iconText = "⏹";
                    labelText = "Dừng · " + timerStr;
                }
                startCallRecordTimer();
                break;

            case ERROR:
                bgColor = 0xE6991B1B;
                strokeColor = 0xFFFCA5A5;
                iconText = "⚠";
                labelText = "Thử ghi âm lại";
                hintText = state.getErrorMessage() != null ? state.getErrorMessage() : "";
                stopCallRecordTimer();
                break;

            case IDLE:
            default:
                bgColor = 0xE61E293B;
                strokeColor = 0xFF64748B;
                iconText = "🎙";
                labelText = "Ghi âm";
                stopCallRecordTimer();
                break;
        }

        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setShape(GradientDrawable.RECTANGLE);
        pillBg.setCornerRadius(dp(24));
        pillBg.setColor(bgColor);
        pillBg.setStroke(dp(1), strokeColor);
        callRecordPillView.setBackground(pillBg);

        if (iconView != null) iconView.setText(iconText);
        if (labelView != null) labelView.setText(labelText);
        if (hintView != null) {
            if (!hintText.isEmpty()) {
                hintView.setText(hintText);
                hintView.setVisibility(View.VISIBLE);
            } else {
                hintView.setVisibility(View.GONE);
            }
        }
    }

    private void startCallRecordTimer() {
        if (callRecordTimerActive) return;
        callRecordTimerActive = true;
        mainHandler.removeCallbacks(callRecordTimerRunnable);
        mainHandler.postDelayed(callRecordTimerRunnable, 1000L);
    }

    private void stopCallRecordTimer() {
        callRecordTimerActive = false;
        mainHandler.removeCallbacks(callRecordTimerRunnable);
    }

    // ============== Call Duration Logic ==============

    private void hideFloatingWindow(boolean userInitiated) {
        unregisterCallLogObserver();
        mainHandler.removeCallbacks(debouncedCallRefresh);
        if (floatingView != null && windowManager != null) {
            try {
                windowManager.removeView(floatingView);
            } catch (Exception e) {
                Log.e(TAG, "Error removing floating window", e);
            } finally {
                floatingView = null;
                isFloatingWindowShowing = false;
                if (userInitiated) {
                    _saveFloatingWindowState(false);
                }
            }
        }
        clearPanelViewReferences();
        paymentQueueMode = false;
        if (callRecordPillView == null) {
            unregisterPhoneStateListener();
            try {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } catch (Exception ignored) {
            }
            stopSelf();
        } else {
            startForegroundServiceNotification();
        }
    }

    private void performHapticFeedback() {
        if (!AppSettingsStore.isOverlayVibrationEnabled(this)) return;
        try {
            Vibrator vibrator;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                VibratorManager vm = (VibratorManager) getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                vibrator = vm != null ? vm.getDefaultVibrator() : null;
            } else {
                vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            }
            if (vibrator != null && vibrator.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createOneShot(50, VibrationEffect.DEFAULT_AMPLITUDE));
                } else {
                    vibrator.vibrate(50);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Haptic feedback error", e);
        }
    }

    /**
     * Random thời gian trong khoảng từ 10 đến 15 giây (10, 11, 12, 13, 14, 15)
     * Sử dụng ThreadLocalRandom: lock-free, nhẹ hơn java.util.Random
     */
    private int getRandomDuration() {
        return 10 + ThreadLocalRandom.current().nextInt(6);
    }

    /**
     * Cập nhật thời gian riêng lẻ cho một cuộc gọi được chọn
     */
    private void updateSingleCallDuration(int callIndex) {
        performHapticFeedback();

        if (callIndex < 0 || callIndex >= currentCallHolders.size()) {
            Toast.makeText(this, "Không tìm thấy cuộc gọi", Toast.LENGTH_SHORT).show();
            return;
        }

        CallItemHolder holder = currentCallHolders.get(callIndex);
        int targetId = holder.callId;

        if (targetId < 0) {
            Toast.makeText(this, "Không tìm thấy cuộc gọi", Toast.LENGTH_SHORT).show();
            return;
        }

        int randomSecs = getRandomDuration();

        backgroundExecutor.execute(() -> {
            isSelfUpdating = true;
            boolean updated = updateCallLogById(targetId, randomSecs);

            mainHandler.post(() -> {
                if (updated) {
                    if (holder.durationView != null) {
                        holder.durationView.setText(randomSecs + "s ✓");
                        holder.durationView.setVisibility(View.VISIBLE);
                    }
                    Toast.makeText(FloatingWindowService.this, "⚡ " + randomSecs + "s ✓", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(FloatingWindowService.this, "❌ Lỗi cập nhật", Toast.LENGTH_SHORT).show();
                }
            });

            mainHandler.postDelayed(() -> isSelfUpdating = false, 800);
        });
    }

    /**
     * Nút cập nhật nhanh: Tự động cập nhật theo đúng số lượng cuộc gọi đang hiển thị.
     * ThreadLocalRandom: lock-free, không cần synchronize.
     */
    private void updateAllCurrentCalls() {
        performHapticFeedback();

        if (currentCallHolders.isEmpty()) {
            Toast.makeText(this, "Chưa có cuộc gọi nào để cập nhật", Toast.LENGTH_SHORT).show();
            return;
        }

        final int count = currentCallHolders.size();

        // Tạo dải random 10 - 15s không trùng lặp
        List<Integer> durationPool = new ArrayList<>();
        for (int d = 10; d <= 15; d++) {
            durationPool.add(d);
        }
        Collections.shuffle(durationPool);

        // Lưu danh sách id và thời lượng tương ứng
        final List<Integer> targetIds = new ArrayList<>();
        final List<Integer> assignedDurations = new ArrayList<>();

        for (int i = 0; i < count; i++) {
            targetIds.add(currentCallHolders.get(i).callId);
            if (i < durationPool.size()) {
                assignedDurations.add(durationPool.get(i));
            } else {
                // Nếu vượt quá 6 cuộc gọi thì random trong khoảng [10, 15]
                assignedDurations.add(getRandomDuration());
            }
        }

        backgroundExecutor.execute(() -> {
            isSelfUpdating = true;
            int successCount = 0;

            for (int i = 0; i < count; i++) {
                int callId = targetIds.get(i);
                int duration = assignedDurations.get(i);
                if (callId > 0 && updateCallLogById(callId, duration)) {
                    successCount++;
                }
            }

            final int finalSuccessCount = successCount;
            mainHandler.post(() -> {
                for (int i = 0; i < count; i++) {
                    if (i < currentCallHolders.size()) {
                        CallItemHolder holder = currentCallHolders.get(i);
                        if (holder.durationView != null) {
                            holder.durationView.setText(assignedDurations.get(i) + "s ✓");
                            holder.durationView.setVisibility(View.VISIBLE);
                        }
                    }
                }
                Toast.makeText(
                    FloatingWindowService.this,
                    "⚡ Đã cập nhật " + finalSuccessCount + "/" + count + " cuộc gọi (10-15s)",
                    Toast.LENGTH_SHORT
                ).show();
            });

            mainHandler.postDelayed(() -> isSelfUpdating = false, 1200);
        });
    }

    private boolean updateCallLogById(int callLogId, int newDuration) {
        try {
            ContentResolver resolver = getContentResolver();
            Uri callLogUri = CallLog.Calls.CONTENT_URI;

            ContentValues values = new ContentValues();
            values.put(CallLog.Calls.DURATION, newDuration);
            values.put(CallLog.Calls.TYPE, CallLog.Calls.OUTGOING_TYPE);
            values.put(CallLog.Calls.DATE, System.currentTimeMillis());

            String whereClause = CallLog.Calls._ID + " = ?";
            String[] whereArgs = new String[]{String.valueOf(callLogId)};

            int rows = resolver.update(callLogUri, values, whereClause, whereArgs);
            Log.d(TAG, "Updated call ID=" + callLogId + " DURATION=" + newDuration + "s rows=" + rows);
            return rows > 0;
        } catch (Exception e) {
            Log.e(TAG, "Error updating call log by ID", e);
            return false;
        }
    }

    private void _saveFloatingWindowState(boolean isShowing) {
        getPrefs().edit().putBoolean("is_showing", isShowing).apply();
    }

    public static boolean isFloatingWindowVisible() {
        return isFloatingWindowShowing;
    }

    static void updateOpacityFromPrefs() {
        FloatingWindowService service = activeService;
        if (service == null) return;
        service.mainHandler.post(service::applyCurrentOpacity);
    }

    static void refreshPaymentQueueIfVisible() {
        FloatingWindowService service = activeService;
        if (service == null) return;
        service.mainHandler.post(() -> {
            if (service.paymentQueueMode) service.renderPaymentQueue();
            if (service.bubbleMode) service.updateBubbleBadge();
        });
    }

    @Override
    public void onDestroy() {
        if (activeService == this) activeService = null;
        super.onDestroy();
        unregisterCallLogObserver();
        unregisterPhoneStateListener();
        stopCallRecordTimer();
        if (callRecordListener != null) {
            CallRecorderCoordinator.INSTANCE.removeListener(callRecordListener);
            callRecordListener = null;
        }
        if (callRecordPillView != null && windowManager != null) {
            try {
                windowManager.removeView(callRecordPillView);
            } catch (Exception ignored) {
            }
            callRecordPillView = null;
        }
        mainHandler.removeCallbacksAndMessages(null);
        // Khi hệ thống hủy service (do RAM yếu hoặc restart), chỉ tháo view để tránh leak,
        // KHÔNG xóa cờ is_showing để khi khởi động lại có thể tự động khôi phục popup!
        if (floatingView != null && windowManager != null) {
            try {
                windowManager.removeView(floatingView);
            } catch (Exception ignored) {
            }
            floatingView = null;
            isFloatingWindowShowing = false;
        }
        clearPanelViewReferences();
        paymentQueueMode = false;
        if (!backgroundExecutor.isShutdown()) {
            backgroundExecutor.shutdownNow();
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
