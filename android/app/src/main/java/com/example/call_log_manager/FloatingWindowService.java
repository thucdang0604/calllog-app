package com.example.call_log_manager;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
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
import android.telephony.TelephonyManager;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.util.Log;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONObject;

import androidx.core.content.ContextCompat;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
    private static volatile FloatingWindowService activeService;

    public static boolean isServiceActive() {
        return activeService != null;
    }

    private WindowManager windowManager;
    private WindowManager.LayoutParams windowParams;
    private View floatingView;
    private static boolean isFloatingWindowShowing = false;

    private LinearLayout floatingContainer;
    private LinearLayout callsContainer;
    private LinearLayout paymentQueueFilter;
    private ScrollView callsScrollView;
    private Button batchUpdateButton;
    private Button paymentTrackingButton;
    private View quickTimeMarkButton;
    private Button pinBarcodeButton;
    private Button pinBillVerifyButton;
    private Button pinShiftSummaryButton;
    private Button pinRecordingsButton;
    private TextView paymentPendingTab;
    private TextView paymentReceivedTab;
    private TextView panelResizeHandle;
    private LinearLayout smsInputContainer;
    private TextView smsTemplateWarning;
    private HorizontalScrollView smsRoutePresetsScroll;
    private LinearLayout smsRoutePresetsContainer;
    private final List<SmsRoutePresetStore.PresetEntry> currentRoutePresets = new ArrayList<>();
    private String activeRoutePresetId = "";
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
                    PhoneStateReceiver.onCallStateChanged(
                            FloatingWindowService.this,
                            state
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

    private int countVisibleHeaderButtons() {
        if (floatingView == null) return 5;
        int[] buttonIds = {
            R.id.batch_update_button,
            R.id.payment_tracking_button,
            R.id.quick_timemark_button,
            R.id.pin_barcode_button,
            R.id.pin_bill_verify_button,
            R.id.pin_shift_summary_button,
            R.id.pin_recordings_button,
            R.id.toggle_panel_button,
            R.id.close_button
        };
        int visible = 0;
        for (int buttonId : buttonIds) {
            View button = floatingView.findViewById(buttonId);
            if (button != null && button.getVisibility() == View.VISIBLE) {
                visible++;
            }
        }
        return Math.max(2, visible);
    }

    private int getEffectivePanelWidthForHeader() {
        int baseWidth = getPanelWidth();
        int visibleButtons = countVisibleHeaderButtons();
        int minWidthForButtons = visibleButtons * dp(30) + dp(28);
        int maxAllowed = Math.max(dp(1), getAvailableScreenWidth() - dp(16));
        return Math.min(maxAllowed, Math.max(baseWidth, minWidthForButtons));
    }

    private void sizeHeaderActions() {
        if (floatingView == null) return;
        int[] buttonIds = {
            R.id.batch_update_button,
            R.id.payment_tracking_button,
            R.id.quick_timemark_button,
            R.id.pin_barcode_button,
            R.id.pin_bill_verify_button,
            R.id.pin_shift_summary_button,
            R.id.pin_recordings_button,
            R.id.toggle_panel_button,
            R.id.close_button
        };
        int visibleCount = countVisibleHeaderButtons();
        int targetPanelWidth = getEffectivePanelWidthForHeader();
        if (windowManager != null && windowParams != null && !bubbleMode && windowParams.width != targetPanelWidth) {
            windowParams.width = targetPanelWidth;
            try {
                windowManager.updateViewLayout(floatingView, windowParams);
            } catch (Exception ignored) {
            }
        }
        int usableWidth = Math.max(dp(60), targetPanelWidth - dp(24) - visibleCount * dp(2));
        int buttonSize = Math.max(dp(24), Math.min(dp(38), usableWidth / visibleCount));
        for (int buttonId : buttonIds) {
            View button = floatingView.findViewById(buttonId);
            if (button == null) continue;
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) button.getLayoutParams();
            params.width = buttonSize;
            params.height = buttonSize;
            button.setLayoutParams(params);
        }
    }

    private void applyPopupFeatureVisibility() {
        if (floatingView == null || bubbleMode) return;
        boolean showCallUpdate = AppSettingsStore.isPopupShowCallUpdate(this);
        boolean showQuickMessage = AppSettingsStore.isPopupShowQuickMessage(this);
        boolean showPaymentQueue = AppSettingsStore.isPopupShowPaymentQueue(this);
        boolean showTimeMark = AppSettingsStore.isPopupShowTimeMark(this);
        boolean pinBarcode = AppSettingsStore.isPopupPinBarcodeScan(this);
        boolean pinBillVerify = AppSettingsStore.isPopupPinBillVerify(this);
        boolean pinShiftSummary = AppSettingsStore.isPopupPinShiftSummary(this);
        boolean pinRecordings = AppSettingsStore.isPopupPinCallRecordings(this);

        if (batchUpdateButton != null) {
            batchUpdateButton.setVisibility(showCallUpdate ? View.VISIBLE : View.GONE);
        }
        if (paymentTrackingButton != null) {
            paymentTrackingButton.setVisibility(showPaymentQueue ? View.VISIBLE : View.GONE);
        }
        if (quickTimeMarkButton != null) {
            quickTimeMarkButton.setVisibility(showTimeMark ? View.VISIBLE : View.GONE);
        }
        if (pinBarcodeButton != null) {
            pinBarcodeButton.setVisibility(pinBarcode ? View.VISIBLE : View.GONE);
        }
        if (pinBillVerifyButton != null) {
            pinBillVerifyButton.setVisibility(pinBillVerify ? View.VISIBLE : View.GONE);
        }
        if (pinShiftSummaryButton != null) {
            pinShiftSummaryButton.setVisibility(pinShiftSummary ? View.VISIBLE : View.GONE);
        }
        if (pinRecordingsButton != null) {
            pinRecordingsButton.setVisibility(pinRecordings ? View.VISIBLE : View.GONE);
        }

        for (CallItemHolder holder : currentCallHolders) {
            if (holder.updateButton != null) {
                holder.updateButton.setVisibility(showCallUpdate ? View.VISIBLE : View.GONE);
            }
            if (holder.smsButton != null) {
                holder.smsButton.setVisibility(showQuickMessage ? View.VISIBLE : View.GONE);
            }
        }

        if (!showQuickMessage && smsInputContainer != null
            && smsInputContainer.getVisibility() == View.VISIBLE) {
            hideSmsInput();
        }
        if (!showPaymentQueue && paymentQueueMode) {
            showCallListInPanel();
        }

        sizeHeaderActions();
        floatingView.post(this::keepOverlayOnScreen);
    }

    private void openPopupShortcut(String shortcut) {
        performHapticFeedback();
        try {
            Intent intent = new Intent(this, MainActivity.class);
            intent.putExtra(MainActivity.EXTRA_POPUP_SHORTCUT, shortcut);
            intent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
            );
            startActivity(intent);
        } catch (Exception e) {
            Log.e(TAG, "Không thể mở lối tắt popup: " + shortcut, e);
            Toast.makeText(this, "Không mở được tính năng đã ghim", Toast.LENGTH_SHORT).show();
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

        final boolean showCallUpdate = AppSettingsStore.isPopupShowCallUpdate(this);
        final boolean showQuickMessage = AppSettingsStore.isPopupShowQuickMessage(this);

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
            holder.updateButton.setVisibility(showCallUpdate ? View.VISIBLE : View.GONE);
            holder.smsButton.setVisibility(showQuickMessage ? View.VISIBLE : View.GONE);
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
            updateButton.setVisibility(showCallUpdate ? View.VISIBLE : View.GONE);
            smsButton.setVisibility(showQuickMessage ? View.VISIBLE : View.GONE);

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

            builder.setContentTitle("APP NVPTTT")
                .setContentText("Bong bóng và dịch vụ đang chạy ngầm")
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
                int bankMatchedCount = 0;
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
                        if (r.optBoolean("bankMatchSuggested", false)) {
                            bankMatchedCount++;
                        }
                    }
                }
                int[] badgeCounts = PaymentTrackingStore.getPendingBadgeCounts(this);
                final int finalCount = pendingCount;
                final int finalBankMatched = bankMatchedCount;
                final int finalUnmatched = badgeCounts.length > 2 ? badgeCounts[2] : 0;
                mainHandler.post(() -> {
                    if (floatingView == null || !bubbleMode) return;
                    TextView badge = floatingView.findViewById(R.id.bubble_badge);
                    if (badge == null) return;
                    if (finalCount > 0 || finalUnmatched > 0) {
                        badge.setVisibility(View.VISIBLE);
                        android.view.ViewGroup.LayoutParams lp = badge.getLayoutParams();
                        if (finalBankMatched > 0) {
                            GradientDrawable greenBadge = new GradientDrawable();
                            greenBadge.setShape(GradientDrawable.RECTANGLE);
                            greenBadge.setCornerRadius(dp(10));
                            greenBadge.setColor(0xFF2E7D32);
                            greenBadge.setStroke(dp(1), 0xFFFFFFFF);
                            badge.setBackground(greenBadge);
                            badge.setPadding(dp(4), 0, dp(4), 0);
                            badge.setTextSize(9.5f);
                            badge.setText((finalCount > 9 ? "9+" : String.valueOf(finalCount)) + "✓");
                            if (lp != null) {
                                lp.width = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
                                lp.height = dp(20);
                                badge.setLayoutParams(lp);
                            }
                            badge.setMinWidth(dp(22));
                        } else if (finalUnmatched > 0) {
                            GradientDrawable amberBadge = new GradientDrawable();
                            amberBadge.setShape(GradientDrawable.RECTANGLE);
                            amberBadge.setCornerRadius(dp(10));
                            amberBadge.setColor(0xFFE65100);
                            amberBadge.setStroke(dp(1), 0xFFFFFFFF);
                            badge.setBackground(amberBadge);
                            badge.setPadding(dp(4), 0, dp(4), 0);
                            badge.setTextSize(9.5f);
                            String numText = finalCount > 0
                                ? (finalCount > 9 ? "9+" : String.valueOf(finalCount))
                                : (finalUnmatched > 9 ? "9+" : String.valueOf(finalUnmatched));
                            badge.setText(numText + "?");
                            if (lp != null) {
                                lp.width = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
                                lp.height = dp(20);
                                badge.setLayoutParams(lp);
                            }
                            badge.setMinWidth(dp(22));
                        } else {
                            badge.setBackgroundResource(R.drawable.bubble_badge_background);
                            badge.setPadding(0, 0, 0, 0);
                            badge.setTextSize(10f);
                            badge.setText(finalCount > 9 ? "9+" : String.valueOf(finalCount));
                            if (lp != null) {
                                lp.width = dp(20);
                                lp.height = dp(20);
                                badge.setLayoutParams(lp);
                            }
                            badge.setMinWidth(dp(20));
                        }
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
        quickTimeMarkButton = null;
        pinBarcodeButton = null;
        pinBillVerifyButton = null;
        pinShiftSummaryButton = null;
        pinRecordingsButton = null;
        paymentPendingTab = null;
        paymentReceivedTab = null;
        panelResizeHandle = null;
        smsInputContainer = null;
        smsTemplateWarning = null;
        smsRoutePresetsScroll = null;
        smsRoutePresetsContainer = null;
        smsQuickNotesContainer = null;
        amountInput = null;
        sendSmsButton = null;
        sendZaloButton = null;
        cancelSmsButton = null;
        currentCallHolders.clear();
        currentRoutePresets.clear();
        activeRoutePresetId = "";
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
        quickTimeMarkButton = floatingView.findViewById(R.id.quick_timemark_button);
        pinBarcodeButton = floatingView.findViewById(R.id.pin_barcode_button);
        pinBillVerifyButton = floatingView.findViewById(R.id.pin_bill_verify_button);
        pinShiftSummaryButton = floatingView.findViewById(R.id.pin_shift_summary_button);
        pinRecordingsButton = floatingView.findViewById(R.id.pin_recordings_button);
        applyPopupFeatureVisibility();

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
        smsRoutePresetsScroll = floatingView.findViewById(R.id.sms_route_presets_scroll);
        smsRoutePresetsContainer = floatingView.findViewById(R.id.sms_route_presets_container);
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

        if (quickTimeMarkButton != null) {
            quickTimeMarkButton.setOnClickListener(v -> openTimeMarkCamera());
        }
        if (pinBarcodeButton != null) {
            pinBarcodeButton.setOnClickListener(v -> openPopupShortcut("barcode_scanner"));
        }
        if (pinBillVerifyButton != null) {
            pinBillVerifyButton.setOnClickListener(v -> openPopupShortcut("bill_verify"));
        }
        if (pinShiftSummaryButton != null) {
            pinShiftSummaryButton.setOnClickListener(v -> openPopupShortcut("shift_summary"));
        }
        if (pinRecordingsButton != null) {
            pinRecordingsButton.setOnClickListener(v -> openPopupShortcut("call_recordings"));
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
            paymentTrackingButton.setBackgroundResource(R.drawable.update_button_background);
            paymentTrackingButton.setText("↩");
            paymentTrackingButton.setTextSize(14);
            paymentTrackingButton.setContentDescription("Quay lại danh sách cuộc gọi");
        } else {
            paymentTrackingButton.setBackgroundResource(R.drawable.update_button_background);
            paymentTrackingButton.setText("₫");
            paymentTrackingButton.setTextSize(14);
            paymentTrackingButton.setContentDescription("Mở danh sách khoản chuyển khoản đang chờ");
            refreshPaymentButtonBankBadge();
        }
    }

    private void refreshPaymentButtonBankBadge() {
        if (floatingView == null || bubbleMode || paymentQueueMode || paymentTrackingButton == null) return;
        backgroundExecutor.execute(() -> {
            try {
                int[] counts = PaymentTrackingStore.getPendingBadgeCounts(FloatingWindowService.this);
                final int bankMatched = counts.length > 1 ? counts[1] : 0;
                final int openUnmatched = counts.length > 2 ? counts[2] : 0;
                mainHandler.post(() -> {
                    if (floatingView == null || bubbleMode || paymentQueueMode || paymentTrackingButton == null) return;
                    if (bankMatched > 0) {
                        GradientDrawable matchedBg = new GradientDrawable();
                        matchedBg.setColor(0xFF2E7D32);
                        matchedBg.setCornerRadius(dp(6));
                        matchedBg.setStroke(dp(1), 0xFFA5D6A7);
                        paymentTrackingButton.setBackground(matchedBg);
                        paymentTrackingButton.setText("₫✓");
                        paymentTrackingButton.setTextSize(12);
                        paymentTrackingButton.setContentDescription(
                            "Có " + bankMatched + " khoản khớp thông báo ngân hàng"
                        );
                    } else if (openUnmatched > 0) {
                        GradientDrawable unmatchedBg = new GradientDrawable();
                        unmatchedBg.setColor(0xFFE65100);
                        unmatchedBg.setCornerRadius(dp(6));
                        unmatchedBg.setStroke(dp(1), 0xFFFFCC80);
                        paymentTrackingButton.setBackground(unmatchedBg);
                        paymentTrackingButton.setText("₫?");
                        paymentTrackingButton.setTextSize(12);
                        paymentTrackingButton.setContentDescription(
                            "Có " + openUnmatched + " khoản tiền về chưa khớp"
                        );
                    } else {
                        paymentTrackingButton.setBackgroundResource(R.drawable.update_button_background);
                        paymentTrackingButton.setText("₫");
                        paymentTrackingButton.setTextSize(14);
                        paymentTrackingButton.setContentDescription("Mở danh sách khoản chuyển khoản đang chờ");
                    }
                });
            } catch (Exception e) {
                Log.w(TAG, "Error refreshing payment header button bank badge", e);
            }
        });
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
            final JSONArray unmatchedCredits = PaymentTrackingStore.getOpenUnmatchedCredits(this);
            final Map<String, Integer> podCountById = new HashMap<>();
            for (int i = 0; i < records.length(); i++) {
                JSONObject r = records.optJSONObject(i);
                if (r == null) continue;
                String id = r.optString("id", "");
                if (id.isEmpty()) continue;
                int validPodPhotos = 0;
                for (PaymentTrackingStore.PodItem pod : PaymentTrackingStore.getPodItemsList(r)) {
                    if (!pod.imagePath.isEmpty() && new File(pod.imagePath).isFile()) {
                        validPodPhotos++;
                    }
                }
                if (validPodPhotos == 0) {
                    String img = r.optString("imagePath", "").trim();
                    if (!img.isEmpty() && new File(img).isFile()) {
                        validPodPhotos = 1;
                    }
                }
                if (validPodPhotos > 0) {
                    podCountById.put(id, validPodPhotos);
                }
            }
            mainHandler.post(() -> renderPaymentQueueRecords(records, podCountById, unmatchedCredits));
        });
    }

    private void renderPaymentQueueRecords(
        JSONArray records,
        Map<String, Integer> podCountById,
        JSONArray unmatchedCredits
    ) {
        if (floatingView == null || bubbleMode || !paymentQueueMode || callsContainer == null) return;
        currentCallHolders.clear();
        callsContainer.removeAllViews();

        List<JSONObject> bankMatchedPending = new ArrayList<>();
        List<JSONObject> regularPending = new ArrayList<>();
        List<JSONObject> receivedList = new ArrayList<>();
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
            if (received) {
                receivedList.add(record);
            } else if (record.optBoolean("bankMatchSuggested", false)) {
                bankMatchedPending.add(record);
            } else {
                regularPending.add(record);
            }
        }

        int pendingCount = bankMatchedPending.size() + regularPending.size();
        int receivedCount = receivedList.size();
        int bankMatchedPendingCount = bankMatchedPending.size();
        int unmatchedCount = unmatchedCredits == null ? 0 : unmatchedCredits.length();

        if (paymentQueueShowingReceived) {
            for (JSONObject record : receivedList) {
                int podCount = podCountById.getOrDefault(record.optString("id", ""), 0);
                addPaymentQueueRow(record, true, podCount);
            }
        } else {
            if (unmatchedCount > 0) {
                int previewLimit = Math.min(unmatchedCount, 3);
                for (int i = 0; i < previewLimit; i++) {
                    JSONObject credit = unmatchedCredits.optJSONObject(i);
                    if (credit != null) {
                        addUnmatchedCreditRow(credit);
                    }
                }
                if (unmatchedCount > previewLimit) {
                    TextView moreView = new TextView(this);
                    moreView.setText("Xem thêm " + (unmatchedCount - previewLimit) + " khoản tiền về chưa khớp →");
                    moreView.setTextColor(0xFFFFE0B2);
                    moreView.setTextSize(10.5f);
                    moreView.setTypeface(null, Typeface.BOLD);
                    moreView.setGravity(Gravity.CENTER);
                    moreView.setPadding(dp(6), dp(3), dp(6), dp(5));
                    moreView.setOnClickListener(v -> openPopupShortcut("payment_reconciliation"));
                    callsContainer.addView(moreView, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ));
                }
            }
            for (JSONObject record : bankMatchedPending) {
                int podCount = podCountById.getOrDefault(record.optString("id", ""), 0);
                addPaymentQueueRow(record, false, podCount);
            }
            for (JSONObject record : regularPending) {
                int podCount = podCountById.getOrDefault(record.optString("id", ""), 0);
                addPaymentQueueRow(record, false, podCount);
            }
        }

        updatePaymentQueueTabs(pendingCount, receivedCount, bankMatchedPendingCount, unmatchedCount);

        int visibleCount = paymentQueueShowingReceived ? receivedCount : (pendingCount + unmatchedCount);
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

    private void addUnmatchedCreditRow(JSONObject credit) {
        final String creditId = credit.optString("id", "").trim();
        final String bankName = credit.optString("bankName", "").trim();
        final String formattedAmount = credit.optString("formattedAmount", "").trim();
        final String snippet = credit.optString("snippet", "").trim();
        final String suggestedLabel = credit.optString("suggestedLabel", "").trim();

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(8), dp(6), dp(6), dp(6));
        GradientDrawable cardGd = new GradientDrawable();
        cardGd.setCornerRadius(dp(9));
        cardGd.setColor(0xFFFFF3E0);
        cardGd.setStroke(dp(2), 0xFFFB8C00);
        card.setBackground(cardGd);

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleView = new TextView(this);
        String headerText = "💰 Chưa khớp · "
            + (bankName.isEmpty() ? "Ngân hàng" : bankName)
            + (formattedAmount.isEmpty() ? "" : (" +" + formattedAmount + "đ"));
        titleView.setText(headerText);
        titleView.setTextColor(0xFFE65100);
        titleView.setTextSize(11f);
        titleView.setTypeface(null, Typeface.BOLD);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (!snippet.isEmpty()) {
            titleView.setOnClickListener(v -> Toast.makeText(
                FloatingWindowService.this,
                snippet,
                Toast.LENGTH_LONG
            ).show());
        }
        topRow.addView(titleView, new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ));

        TextView dismissBtn = new TextView(this);
        dismissBtn.setText("✕");
        dismissBtn.setTextColor(0xFFE65100);
        dismissBtn.setTextSize(11f);
        dismissBtn.setTypeface(null, Typeface.BOLD);
        dismissBtn.setGravity(Gravity.CENTER);
        dismissBtn.setContentDescription("Bỏ qua khoản tiền chưa khớp này");
        dismissBtn.setOnClickListener(v -> {
            dismissBtn.setEnabled(false);
            backgroundExecutor.execute(() -> {
                boolean dismissed = PaymentTrackingStore.dismissUnmatchedCredit(FloatingWindowService.this, creditId);
                mainHandler.post(() -> {
                    if (dismissed) {
                        renderPaymentQueue();
                        refreshPaymentButtonBankBadge();
                    } else {
                        dismissBtn.setEnabled(true);
                    }
                });
            });
        });
        topRow.addView(dismissBtn, new LinearLayout.LayoutParams(dp(22), dp(22)));
        card.addView(topRow);

        LinearLayout bottomRow = new LinearLayout(this);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setGravity(Gravity.CENTER_VERTICAL);
        bottomRow.setPadding(0, dp(3), 0, 0);

        TextView detailView = new TextView(this);
        detailView.setText(!suggestedLabel.isEmpty() ? suggestedLabel : (!snippet.isEmpty() ? snippet : "Chạm Ghép để gắn đơn"));
        detailView.setTextColor(!suggestedLabel.isEmpty() ? 0xFFBF360C : 0xFF5D4037);
        detailView.setTextSize(10f);
        if (!suggestedLabel.isEmpty()) {
            detailView.setTypeface(null, Typeface.BOLD);
        }
        detailView.setMaxLines(2);
        detailView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (!snippet.isEmpty()) {
            detailView.setOnClickListener(v -> Toast.makeText(
                FloatingWindowService.this,
                snippet,
                Toast.LENGTH_LONG
            ).show());
        }
        bottomRow.addView(detailView, new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ));

        Button linkBtn = new Button(this);
        linkBtn.setText("Ghép");
        linkBtn.setTextSize(10.5f);
        linkBtn.setTextColor(0xFFFFFFFF);
        linkBtn.setTypeface(null, Typeface.BOLD);
        GradientDrawable btnGd = new GradientDrawable();
        btnGd.setCornerRadius(dp(11));
        btnGd.setColor(0xFFE65100);
        linkBtn.setBackground(btnGd);
        linkBtn.setMinWidth(0);
        linkBtn.setMinimumWidth(0);
        linkBtn.setMinHeight(0);
        linkBtn.setMinimumHeight(0);
        linkBtn.setPadding(dp(9), dp(3), dp(9), dp(3));
        linkBtn.setContentDescription("Mở màn Đối soát để ghép khoản tiền chưa khớp");
        linkBtn.setOnClickListener(v -> openPopupShortcut("payment_reconciliation"));
        LinearLayout.LayoutParams btnParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        );
        btnParams.setMarginStart(dp(6));
        bottomRow.addView(linkBtn, btnParams);
        card.addView(bottomRow);

        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        );
        cardParams.setMargins(0, 0, 0, dp(5));
        callsContainer.addView(card, cardParams);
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

    private void updatePaymentQueueTabs(
        int pendingCount,
        int receivedCount,
        int bankMatchedPendingCount,
        int unmatchedCount
    ) {
        if (paymentPendingTab != null) {
            String label;
            if (bankMatchedPendingCount > 0) {
                label = "Chờ (" + pendingCount + " · " + bankMatchedPendingCount + "✓)";
            } else if (unmatchedCount > 0) {
                label = "Chờ (" + pendingCount + " · " + unmatchedCount + "?)";
            } else {
                label = "Chờ (" + pendingCount + ")";
            }
            paymentPendingTab.setText(label);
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

    private void addPaymentQueueRow(JSONObject record, boolean received, int podCount) {
        boolean hasPod = podCount > 0;
        String id = record.optString("id", "");
        String phone = record.optString("phone", "");
        String digits = NON_DIGITS_PATTERN.matcher(phone).replaceAll("");
        String lastFour = digits.length() > 4 ? digits.substring(digits.length() - 4) : digits;
        String orderCode = record.optString("orderCode", "").trim();
        int effectiveOrderCount = Math.max(podCount, PaymentTrackingStore.getEffectiveOrderCount(record));
        String amount = record.optString("amount", "").trim();
        boolean customerReplied = record.optBoolean("customerReplied", false);
        String replyMessage = record.optString("replyMessage", "").trim();
        String imagePath = record.optString("imagePath", "").trim();
        boolean simulated = "simulated".equals(record.optString("smsStatus"));
        boolean zalo = "zalo".equals(record.optString("channel", "sms"));
        String deliveryStatus = record.optString("deliveryStatus", "");
        boolean isZero = "0".equals(amount) || "0đ".equalsIgnoreCase(amount) || "0d".equalsIgnoreCase(amount);
        boolean bankMatchSuggested = !received && record.optBoolean("bankMatchSuggested", false);
        String bankMatchSender = record.optString("bankMatchSender", "").trim();
        String bankMatchAmount = record.optString("bankMatchAmount", "").trim();
        String bankMatchSnippet = record.optString("bankMatchSnippet", "").trim();
        String bankMatchReason = record.optString("bankMatchReason", "").trim();
        boolean bankMatchAccountMatched = record.optBoolean("bankMatchAccountMatched", false);
        boolean bankMatchAmbiguous = record.optBoolean("bankMatchAmbiguous", false);
        long bankMatchAmountDiff = record.optLong("bankMatchAmountDiff", 0L);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(8), dp(6), dp(8), dp(6));

        // Soft pastel card background with border stroke & rounded corners
        GradientDrawable cardGd = new GradientDrawable();
        cardGd.setCornerRadius(dp(9));
        int bgColor;
        int strokeColor;
        int strokeWidthPx = dp(1);
        if (received) {
            bgColor = 0xFFE8F5E9; // Light pastel green
            strokeColor = 0xFFA5D6A7;
        } else if (bankMatchSuggested) {
            strokeWidthPx = dp(2);
            if (bankMatchAmountDiff > 0L) {
                bgColor = 0xFFFFF3E0; // Light orange (overpaid)
                strokeColor = 0xFFFF9800;
            } else if (bankMatchAmountDiff < 0L) {
                bgColor = 0xFFFFEBEE; // Light red (underpaid)
                strokeColor = 0xFFE57373;
            } else {
                bgColor = 0xFFE8F5E9; // Vibrant green (exact bank match)
                strokeColor = 0xFF43A047;
            }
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
        cardGd.setStroke(strokeWidthPx, strokeColor);
        row.setBackground(cardGd);

        // Header Row: [Channel Badge] + [N đơn Badge] + [0đ Badge] + Order Code / Status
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

        if (effectiveOrderCount >= 2) {
            TextView multiBadge = new TextView(this);
            multiBadge.setText(effectiveOrderCount + " đơn");
            multiBadge.setTextSize(9);
            multiBadge.setTypeface(null, Typeface.BOLD);
            multiBadge.setTextColor(0xFF283593);
            GradientDrawable multiBadgeGd = new GradientDrawable();
            multiBadgeGd.setColor(0xFFC5CAE9);
            multiBadgeGd.setCornerRadius(dp(4));
            multiBadge.setBackground(multiBadgeGd);
            multiBadge.setPadding(dp(4), dp(1), dp(4), dp(1));
            LinearLayout.LayoutParams multiParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            );
            multiParams.setMarginStart(dp(4));
            headerRow.addView(multiBadge, multiParams);
        }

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
            receivedButton.setText(hasPod ? (podCount >= 2 ? ("POD(" + podCount + ")") : "POD") : "✓ Xong");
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

        if (bankMatchSuggested) {
            LinearLayout bankStrip = new LinearLayout(this);
            bankStrip.setOrientation(LinearLayout.HORIZONTAL);
            bankStrip.setGravity(Gravity.CENTER_VERTICAL);
            bankStrip.setPadding(dp(5), dp(3), dp(3), dp(3));
            GradientDrawable stripGd = new GradientDrawable();
            stripGd.setCornerRadius(dp(6));
            int stripBg;
            int stripTextColor;
            if (bankMatchAmountDiff > 0L) {
                stripBg = 0x33FF9800;
                stripTextColor = 0xFFE65100;
            } else if (bankMatchAmountDiff < 0L) {
                stripBg = 0x33E53935;
                stripTextColor = 0xFFB71C1C;
            } else {
                stripBg = 0x332E7D32;
                stripTextColor = 0xFF1B5E20;
            }
            stripGd.setColor(stripBg);
            bankStrip.setBackground(stripGd);

            StringBuilder summary = new StringBuilder("🔔 ");
            summary.append(bankMatchSender.isEmpty() ? "Ngân hàng" : bankMatchSender);
            if (!bankMatchAmount.isEmpty()) {
                summary.append(" +").append(bankMatchAmount).append("đ");
            }
            if (bankMatchAmountDiff > 0L) {
                summary.append(" · ⚠ Dư +").append(SmsReplyMatcher.formatVndDots(bankMatchAmountDiff)).append("đ");
                if (BankNotificationMatcher.REASON_ORDER_CODE_AMOUNT_DIFF.equals(bankMatchReason)) {
                    summary.append(" (Mã đơn)");
                } else if (BankNotificationMatcher.REASON_PHONE_AMOUNT_DIFF.equals(bankMatchReason)) {
                    summary.append(" (SĐT)");
                }
            } else if (bankMatchAmountDiff < 0L) {
                summary.append(" · ⚠ Thiếu ").append(SmsReplyMatcher.formatVndDots(-bankMatchAmountDiff)).append("đ");
                if (BankNotificationMatcher.REASON_ORDER_CODE_AMOUNT_DIFF.equals(bankMatchReason)) {
                    summary.append(" (Mã đơn)");
                } else if (BankNotificationMatcher.REASON_PHONE_AMOUNT_DIFF.equals(bankMatchReason)) {
                    summary.append(" (SĐT)");
                } else if ("manual_link".equals(bankMatchReason)) {
                    summary.append(" (Trả 1 phần)");
                }
            } else if (BankNotificationMatcher.REASON_MEMO_AND_AMOUNT.equals(bankMatchReason)) {
                summary.append(" · ✓ Nội dung");
            } else if (BankNotificationMatcher.REASON_AMOUNT_AND_ORDER_CODE.equals(bankMatchReason)
                || "order_code".equals(bankMatchReason)) {
                summary.append(" · ✓ Mã đơn");
            } else if (BankNotificationMatcher.REASON_AMOUNT_AND_PHONE.equals(bankMatchReason)) {
                summary.append(" · ✓ SĐT");
            } else if (bankMatchAmbiguous) {
                summary.append(" · Trùng tiền");
            }
            if (bankMatchAccountMatched) {
                summary.append(" · ✓ STK");
            }

            TextView bankInfoView = new TextView(this);
            bankInfoView.setText(summary.toString());
            bankInfoView.setTextColor(stripTextColor);
            bankInfoView.setTextSize(10);
            bankInfoView.setTypeface(null, Typeface.BOLD);
            bankInfoView.setMaxLines(2);
            bankInfoView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if (!bankMatchSnippet.isEmpty()) {
                bankInfoView.setOnClickListener(v -> Toast.makeText(
                    FloatingWindowService.this,
                    bankMatchSnippet,
                    Toast.LENGTH_LONG
                ).show());
            }
            bankStrip.addView(bankInfoView, new LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ));

            TextView dismissBtn = new TextView(this);
            dismissBtn.setText("✕");
            dismissBtn.setTextColor(stripTextColor);
            dismissBtn.setTextSize(11);
            dismissBtn.setTypeface(null, Typeface.BOLD);
            dismissBtn.setGravity(Gravity.CENTER);
            dismissBtn.setContentDescription("Bỏ gợi ý nhận tiền từ ngân hàng");
            dismissBtn.setOnClickListener(v -> {
                dismissBtn.setEnabled(false);
                backgroundExecutor.execute(() -> {
                    boolean dismissed = PaymentTrackingStore.dismissBankSuggestion(FloatingWindowService.this, id);
                    mainHandler.post(() -> {
                        if (dismissed) {
                            PaymentTrackingEventBus.notifyRecordsChanged();
                            renderPaymentQueue();
                            refreshPaymentButtonBankBadge();
                        } else {
                            dismissBtn.setEnabled(true);
                        }
                    });
                });
            });
            LinearLayout.LayoutParams dismissParams = new LinearLayout.LayoutParams(dp(22), dp(22));
            dismissParams.setMarginStart(dp(4));
            bankStrip.addView(dismissBtn, dismissParams);

            LinearLayout.LayoutParams stripParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            );
            stripParams.setMargins(0, dp(4), 0, 0);
            row.addView(bankStrip, stripParams);
        }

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
            if (!exists && recordId != null && !recordId.isEmpty()) {
                JSONObject record = PaymentTrackingStore.findRecord(FloatingWindowService.this, recordId);
                if (record != null) {
                    for (PaymentTrackingStore.PodItem pod : PaymentTrackingStore.getPodItemsList(record)) {
                        if (!pod.imagePath.isEmpty() && new File(pod.imagePath).isFile()) {
                            exists = true;
                            break;
                        }
                    }
                }
            }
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

        loadAndRenderRoutePresets();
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
        if (smsRoutePresetsContainer != null) {
            smsRoutePresetsContainer.removeAllViews();
        }
        currentRoutePresets.clear();
        activeRoutePresetId = "";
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

    private void loadAndRenderRoutePresets() {
        if (smsRoutePresetsContainer == null) return;
        smsRoutePresetsContainer.removeAllViews();
        currentRoutePresets.clear();

        SmsRoutePresetStore.PresetSnapshot snapshot = SmsRoutePresetStore.getSnapshot(this);
        activeRoutePresetId = snapshot.activeId;
        currentRoutePresets.addAll(snapshot.presets);

        if (currentRoutePresets.isEmpty()) {
            if (smsRoutePresetsScroll != null) {
                smsRoutePresetsScroll.setVisibility(View.GONE);
            }
            return;
        }
        if (smsRoutePresetsScroll != null) {
            smsRoutePresetsScroll.setVisibility(View.VISIBLE);
        }

        View activeChipView = null;
        for (int i = 0; i < currentRoutePresets.size(); i++) {
            final SmsRoutePresetStore.PresetEntry preset = currentRoutePresets.get(i);
            final boolean isActive = preset.id.equals(activeRoutePresetId);

            TextView chip = new TextView(this);
            chip.setTextSize(10.5f);
            chip.setMaxLines(1);
            chip.setEllipsize(TextUtils.TruncateAt.END);
            chip.setMaxWidth(dp(132));
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setPadding(dp(9), dp(3), dp(9), dp(3));
            chip.setContentDescription("Chuyển bộ mẫu tuyến " + preset.name);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(26)
            );
            lp.setMarginEnd(dp(4));
            chip.setLayoutParams(lp);

            updateRoutePresetChipVisual(chip, preset, isActive);
            chip.setOnClickListener(v -> onRoutePresetChipTapped(preset));
            smsRoutePresetsContainer.addView(chip);
            if (isActive) {
                activeChipView = chip;
            }
        }

        if (smsRoutePresetsScroll != null && activeChipView != null) {
            final View targetChip = activeChipView;
            smsRoutePresetsScroll.post(() -> {
                if (smsRoutePresetsScroll != null && targetChip.getParent() == smsRoutePresetsContainer) {
                    int scrollX = Math.max(0, targetChip.getLeft() - dp(12));
                    smsRoutePresetsScroll.scrollTo(scrollX, 0);
                }
            });
        }
    }

    private void onRoutePresetChipTapped(SmsRoutePresetStore.PresetEntry preset) {
        if (preset == null || preset.id.isEmpty()) return;
        performHapticFeedback();
        if (preset.id.equals(activeRoutePresetId)) return;

        boolean switched = SmsRoutePresetStore.switchActivePreset(this, preset.id);
        if (!switched) return;

        activeRoutePresetId = preset.id;
        refreshRoutePresetChipsUI();
        if (smsTemplateWarning != null) {
            smsTemplateWarning.setVisibility(
                getSavedSmsTemplate().isEmpty() ? View.VISIBLE : View.GONE
            );
        }
        loadAndRenderQuickNotes();
        if (smsQuickNotesContainer != null
            && smsQuickNotesContainer.getParent() instanceof HorizontalScrollView) {
            ((HorizontalScrollView) smsQuickNotesContainer.getParent()).scrollTo(0, 0);
        }
        if (floatingView != null) {
            floatingView.post(this::keepOverlayOnScreen);
        }
    }

    private void updateRoutePresetChipVisual(
        TextView chip,
        SmsRoutePresetStore.PresetEntry preset,
        boolean isActive
    ) {
        GradientDrawable gd = new GradientDrawable();
        if (isActive) {
            gd.setColor(0xFF00897B);
            gd.setStroke(dp(1), 0xFF80CBC4);
            chip.setText("✓ " + preset.name);
            chip.setTextColor(0xFFFFFFFF);
            chip.setTypeface(null, Typeface.BOLD);
        } else {
            gd.setColor(0x24FFFFFF);
            gd.setStroke(dp(1), 0x44FFFFFF);
            chip.setText(preset.name);
            chip.setTextColor(0xCCFFFFFF);
            chip.setTypeface(null, Typeface.NORMAL);
        }
        gd.setCornerRadius(dp(13));
        chip.setBackground(gd);
    }

    private void refreshRoutePresetChipsUI() {
        if (smsRoutePresetsContainer == null) return;
        int count = Math.min(smsRoutePresetsContainer.getChildCount(), currentRoutePresets.size());
        for (int i = 0; i < count; i++) {
            View child = smsRoutePresetsContainer.getChildAt(i);
            if (child instanceof TextView) {
                SmsRoutePresetStore.PresetEntry preset = currentRoutePresets.get(i);
                updateRoutePresetChipVisual((TextView) child, preset, preset.id.equals(activeRoutePresetId));
            }
        }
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

        if (!isZeroOrder && baseTemplate.isEmpty()) {
            Toast.makeText(
                this,
                "Chưa cài mẫu SMS tài khoản ngân hàng. Vui lòng nhập mẫu SMS trong ứng dụng trước khi gửi nhanh!",
                Toast.LENGTH_LONG
            ).show();
            hideSmsInput();
            openMainApp();
            return;
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "⚠️ Chưa cấp quyền gửi SMS. Hãy cấp quyền trong App!", Toast.LENGTH_LONG).show();
            hideSmsInput();
            return;
        }

        // Gửi SMS SAU khi quét/chụp 1 hoặc nhiều ảnh POD để tự động đếm số đơn và gắn "(N don)" khi >= 2 đơn.
        final String previewMessage = SmsReplyMatcher.formatSmsPaymentMessage(
            baseTemplate,
            amount,
            selectedNote,
            isZeroOrder,
            1
        );
        final String finalCleanPhone = cleanPhone;
        final String finalAmount = amount;
        final String finalBaseTemplate = baseTemplate;
        final String finalQuickNote = selectedNote;
        final boolean finalIsZeroOrder = isZeroOrder;

        hideSmsInput();
        backgroundExecutor.execute(() -> {
            final String draftSessionId = PaymentTrackingStore.createDraftSmsSession(
                FloatingWindowService.this,
                finalCleanPhone,
                finalAmount,
                previewMessage
            );
            if (draftSessionId.isEmpty()) {
                mainHandler.post(() -> Toast.makeText(
                    FloatingWindowService.this,
                    "Không lưu được phiên nhắn tin",
                    Toast.LENGTH_LONG
                ).show());
                return;
            }
            mainHandler.post(() -> {
                try {
                    performHapticFeedback();
                    Intent scanIntent = new Intent(FloatingWindowService.this, OrderScanCaptureActivity.class);
                    scanIntent.putExtra(OrderScanCaptureActivity.EXTRA_SESSION_ID, draftSessionId);
                    scanIntent.putExtra(OrderScanCaptureActivity.EXTRA_PHONE, finalCleanPhone);
                    scanIntent.putExtra(OrderScanCaptureActivity.EXTRA_AMOUNT, finalAmount);
                    scanIntent.putExtra(OrderScanCaptureActivity.EXTRA_MESSAGE, previewMessage);
                    scanIntent.putExtra(OrderScanCaptureActivity.EXTRA_SEND_SMS_AFTER_SCAN, true);
                    scanIntent.putExtra(OrderScanCaptureActivity.EXTRA_SMS_BASE_TEMPLATE, finalBaseTemplate);
                    scanIntent.putExtra(OrderScanCaptureActivity.EXTRA_SMS_QUICK_NOTE, finalQuickNote);
                    scanIntent.putExtra(OrderScanCaptureActivity.EXTRA_IS_ZERO_ORDER, finalIsZeroOrder);
                    scanIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                    startActivity(scanIntent);
                } catch (Exception e) {
                    PaymentTrackingStore.discardDraftSmsSession(FloatingWindowService.this, draftSessionId);
                    Log.e(TAG, "Không thể mở màn quét mã đơn", e);
                    Toast.makeText(
                        FloatingWindowService.this,
                        "Không thể mở camera quét mã đơn",
                        Toast.LENGTH_LONG
                    ).show();
                }
            });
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
                    scanIntent.putExtra(OrderScanCaptureActivity.EXTRA_AMOUNT, finalAmount);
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
        unregisterPhoneStateListener();
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Exception ignored) {
        }
        stopSelf();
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
            if (service.paymentQueueMode) {
                service.renderPaymentQueue();
            } else if (!service.bubbleMode) {
                service.refreshPaymentButtonBankBadge();
            }
            if (service.bubbleMode) service.updateBubbleBadge();
        });
    }

    static void refreshOverlayConfigIfVisible() {
        FloatingWindowService service = activeService;
        if (service == null) return;
        service.mainHandler.post(() -> {
            if (!service.bubbleMode && service.floatingView != null) {
                service.applyPopupFeatureVisibility();
                service.refreshPaymentButtonBankBadge();
            } else if (service.bubbleMode) {
                service.updateBubbleBadge();
            }
        });
    }

    @Override
    public void onDestroy() {
        if (activeService == this) activeService = null;
        super.onDestroy();
        unregisterCallLogObserver();
        unregisterPhoneStateListener();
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
