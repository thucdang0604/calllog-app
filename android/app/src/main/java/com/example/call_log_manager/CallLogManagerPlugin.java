package com.example.call_log_manager;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.app.role.RoleManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.provider.CallLog;
import android.provider.Settings;
import android.provider.Telephony;
import android.telephony.SmsManager;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.flutter.embedding.engine.plugins.FlutterPlugin;
import io.flutter.embedding.engine.plugins.activity.ActivityAware;
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding;
import io.flutter.plugin.common.MethodCall;
import io.flutter.plugin.common.EventChannel;
import io.flutter.plugin.common.MethodChannel;
import io.flutter.plugin.common.MethodChannel.MethodCallHandler;
import io.flutter.plugin.common.MethodChannel.Result;
import io.flutter.plugin.common.PluginRegistry;

public class CallLogManagerPlugin implements FlutterPlugin, MethodCallHandler, ActivityAware,
    PluginRegistry.RequestPermissionsResultListener, PluginRegistry.ActivityResultListener {
    private static final String CHANNEL = "call_log_manager";
    private static final int PERMISSION_REQUEST_CODE = 1001;
    private static final int SAVE_PAYMENT_IMAGE_PERMISSION_REQUEST_CODE = 1002;
    private static final int RECEIVE_SMS_PERMISSION_REQUEST_CODE = 1003;
    private static final int EXPORT_PAYMENT_BACKUP_REQUEST_CODE = 1004;
    private static final int IMPORT_PAYMENT_BACKUP_REQUEST_CODE = 1005;
    private static final int CALL_REC_PERMISSION_REQUEST_CODE = 1006;
    private static final int SYSTEM_CALL_REC_FOLDER_REQUEST_CODE = 1007;
    private static final int SYSTEM_CALL_REC_MEDIA_PERMISSION_REQUEST_CODE = 1008;
    private static final int BATCH_EXPORT_PAYMENT_PODS_PERMISSION_REQUEST_CODE = 1009;
    private static final int EXPORT_FULL_BACKUP_REQUEST_CODE = 1010;
    private static final int IMPORT_FULL_BACKUP_REQUEST_CODE = 1011;
    private static final int PICK_BILL_IMAGE_REQUEST_CODE = 1012;

    private MethodChannel channel;
    private EventChannel paymentTrackingEvents;
    private EventChannel callRecordingEvents;
    private final android.os.Handler callRecMainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private Result pendingCallRecPermissionResult;
    private Result pendingSystemCallRecFolderResult;
    private Result pendingSystemCallRecMediaPermResult;
    private Context context;
    private Activity activity;
    private ActivityPluginBinding activityBinding;
    private Result pendingPaymentBackupResult;
    private Result pendingFullBackupResult;
    private Result pendingPickBillImageResult;
    private PaymentBackupManager.BackupOptions pendingFullExportOptions;
    private char[] pendingFullExportPassword;
    private Result pendingPermissionResult;
    private Result pendingIncomingSmsPermissionResult;
    private Result pendingPaymentImagePermissionResult;
    private String pendingPaymentImageRecordId;
    private Result pendingBatchPodPermissionResult;
    private List<String> pendingBatchPodIds;
    private boolean pendingBatchPodMarkDone = true;
    private final ExecutorService backgroundExecutor = Executors.newFixedThreadPool(3);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object barcodeFileLock = PaymentBackupManager.BARCODE_FILE_LOCK;
    private BarcodeScanSoundPlayer scanSoundPlayer;

    @Override
    public void onAttachedToEngine(FlutterPluginBinding flutterPluginBinding) {
        channel = new MethodChannel(flutterPluginBinding.getBinaryMessenger(), CHANNEL);
        channel.setMethodCallHandler(this);
        paymentTrackingEvents = new EventChannel(
            flutterPluginBinding.getBinaryMessenger(),
            "call_log_manager/payment_tracking_events"
        );
        paymentTrackingEvents.setStreamHandler(new EventChannel.StreamHandler() {
            @Override
            public void onListen(Object arguments, EventChannel.EventSink events) {
                PaymentTrackingEventBus.setEventSink(events);
            }

            @Override
            public void onCancel(Object arguments) {
                PaymentTrackingEventBus.setEventSink(null);
            }
        });
        callRecordingEvents = new EventChannel(
            flutterPluginBinding.getBinaryMessenger(),
            "call_log_manager/call_recording_events"
        );
        callRecordingEvents.setStreamHandler(new EventChannel.StreamHandler() {
            @Override
            public void onListen(Object arguments, EventChannel.EventSink events) {
                CallRecordingEventBus.INSTANCE.setEventSink(events);
            }

            @Override
            public void onCancel(Object arguments) {
                CallRecordingEventBus.INSTANCE.setEventSink(null);
            }
        });
        context = flutterPluginBinding.getApplicationContext();
    }

    @Override
    public void onAttachedToActivity(ActivityPluginBinding binding) {
        this.activity = binding.getActivity();
        this.activityBinding = binding;
        binding.addRequestPermissionsResultListener(this);
        binding.addActivityResultListener(this);
    }

    @Override
    public void onDetachedFromActivityForConfigChanges() {
        if (activityBinding != null) {
            activityBinding.removeRequestPermissionsResultListener(this);
            activityBinding.removeActivityResultListener(this);
        }
        this.activityBinding = null;
        this.activity = null;
    }

    @Override
    public void onReattachedToActivityForConfigChanges(ActivityPluginBinding binding) {
        this.activity = binding.getActivity();
        this.activityBinding = binding;
        binding.addRequestPermissionsResultListener(this);
        binding.addActivityResultListener(this);
    }

    @Override
    public void onDetachedFromActivity() {
        if (activityBinding != null) {
            activityBinding.removeRequestPermissionsResultListener(this);
            activityBinding.removeActivityResultListener(this);
        }
        clearDanglingActivityResults();
        this.activityBinding = null;
        this.activity = null;
    }

    private void clearDanglingActivityResults() {
        if (pendingPermissionResult != null) {
            pendingPermissionResult.success(false);
            pendingPermissionResult = null;
        }
        if (pendingCallRecPermissionResult != null) {
            pendingCallRecPermissionResult.success(false);
            pendingCallRecPermissionResult = null;
        }
        if (pendingSystemCallRecFolderResult != null) {
            pendingSystemCallRecFolderResult.success(null);
            pendingSystemCallRecFolderResult = null;
        }
        if (pendingSystemCallRecMediaPermResult != null) {
            pendingSystemCallRecMediaPermResult.success(false);
            pendingSystemCallRecMediaPermResult = null;
        }
        if (pendingIncomingSmsPermissionResult != null) {
            pendingIncomingSmsPermissionResult.success(false);
            pendingIncomingSmsPermissionResult = null;
        }
        if (pendingPaymentImagePermissionResult != null) {
            pendingPaymentImagePermissionResult.error("DETACHED", "Activity đã đóng khi chờ quyền lưu ảnh", null);
            pendingPaymentImagePermissionResult = null;
            pendingPaymentImageRecordId = null;
        }
        if (pendingBatchPodPermissionResult != null) {
            pendingBatchPodPermissionResult.error("DETACHED", "Activity đã đóng khi chờ quyền lưu ảnh", null);
            pendingBatchPodPermissionResult = null;
            pendingBatchPodIds = null;
            pendingBatchPodMarkDone = true;
        }
        if (pendingPaymentBackupResult != null) {
            pendingPaymentBackupResult.success(null);
            pendingPaymentBackupResult = null;
        }
        if (pendingFullBackupResult != null) {
            pendingFullBackupResult.success(null);
            pendingFullBackupResult = null;
        }
        if (pendingPickBillImageResult != null) {
            pendingPickBillImageResult.success(null);
            pendingPickBillImageResult = null;
        }
        pendingFullExportOptions = null;
        if (pendingFullExportPassword != null) {
            BackupCrypto.wipe(pendingFullExportPassword);
            pendingFullExportPassword = null;
        }
    }

    @Override
    public void onMethodCall(MethodCall call, Result result) {
        switch (call.method) {
            case "hasPermission":
                hasPermission(result);
                break;
            case "requestPermission":
                requestPermission(result);
                break;
            case "getCallLogs":
                getCallLogs(call, result);
                break;
            case "showFloatingWindow":
                showFloatingWindow(call, result);
                break;
            case "hideFloatingWindow":
                hideFloatingWindow(call, result);
                break;
            case "isFloatingWindowVisible":
                isFloatingWindowVisible(call, result);
                break;
            case "openOverlaySettings":
                openOverlaySettings(call, result);
                break;
            case "getSmsTemplate":
                getSmsTemplate(result);
                break;
            case "saveSmsTemplate":
                saveSmsTemplate(call, result);
                break;
            case "getSmsQuickNotes":
                getSmsQuickNotes(result);
                break;
            case "saveSmsQuickNotes":
                saveSmsQuickNotes(call, result);
                break;
            case "getCarrierProfileConfig":
                getCarrierProfileConfig(result);
                break;
            case "saveCarrierProfileConfig":
                saveCarrierProfileConfig(call, result);
                break;
            case "getSmsRoutePresets":
                getSmsRoutePresets(result);
                break;
            case "saveSmsRoutePresets":
                saveSmsRoutePresets(call, result);
                break;
            case "switchSmsRoutePreset":
                switchSmsRoutePreset(call, result);
                break;
            case "getPaymentTrackingRecords":
                getPaymentTrackingRecords(result);
                break;
            case "exportPaymentBackup":
                openPaymentBackupPicker(false, result);
                break;
            case "importPaymentBackup":
                openPaymentBackupPicker(true, result);
                break;
            case "exportFullBackup":
                exportFullBackup(call, result);
                break;
            case "importFullBackup":
                importFullBackup(result);
                break;
            case "restoreEncryptedBackup":
                restoreEncryptedBackup(call, result);
                break;
            case "getPaymentAccountSettings":
                result.success(PaymentQrShareManager.getSettings(context));
                break;
            case "savePaymentAccountSettings":
                savePaymentAccountSettings(call, result);
                break;
            case "generateOfflineVietQrPreview":
                generateOfflineVietQrPreview(call, result);
                break;
            case "pickAndVerifyBillImage":
                pickAndVerifyBillImage(result);
                break;
            case "verifySharedBillFile":
                verifySharedBillFile(call, result);
                break;
            case "consumePendingSharedBill":
                result.success(BillOcrScanner.INSTANCE.consumePendingSharedBillPath());
                break;
            case "confirmPaymentWithBillHash":
                confirmPaymentWithBillHash(call, result);
                break;
            case "setPaymentTrackingReceived":
                setPaymentTrackingReceived(call, result);
                break;
            case "setPaymentTrackingZaloStatus":
                setPaymentTrackingZaloStatus(call, result);
                break;
            case "setPaymentTrackingZaloReply":
                setPaymentTrackingZaloReply(call, result);
                break;
            case "deletePaymentTrackingRecord":
                deletePaymentTrackingRecord(call, result);
                break;
            case "clearReceivedPaymentRecords":
                clearReceivedPaymentRecords(result);
                break;
            case "clearDonePaymentRecords":
                clearDonePaymentRecords(result);
                break;
            case "savePaymentTrackingImage":
                savePaymentTrackingImage(call, result);
                break;
            case "batchExportPaymentPods":
                batchExportPaymentPods(call, result);
                break;
            case "recapturePaymentOrder":
                recapturePaymentOrder(call, result);
                break;
            case "setPaymentTrackingStatus":
                setPaymentTrackingStatus(call, result);
                break;
            case "reassignPaymentCustomerReply":
                reassignPaymentCustomerReply(call, result);
                break;
            case "dismissPaymentBankSuggestion":
                dismissPaymentBankSuggestion(call, result);
                break;
            case "getBankSmsMatchConfig":
                getBankSmsMatchConfig(result);
                break;
            case "saveBankSmsMatchConfig":
                saveBankSmsMatchConfig(call, result);
                break;
            case "isBankNotificationListenerEnabled":
                isBankNotificationListenerEnabled(result);
                break;
            case "openNotificationListenerSettings":
                openNotificationListenerSettings(result);
                break;
            case "getBankNotifMatchConfig":
                getBankNotifMatchConfig(result);
                break;
            case "saveBankNotifMatchConfig":
                saveBankNotifMatchConfig(call, result);
                break;
            case "getUnmatchedBankCredits":
                getUnmatchedBankCredits(result);
                break;
            case "linkUnmatchedBankCredit":
                linkUnmatchedBankCredit(call, result);
                break;
            case "dismissUnmatchedBankCredit":
                dismissUnmatchedBankCredit(call, result);
                break;
            case "clearUnmatchedBankCredits":
                clearUnmatchedBankCredits(result);
                break;
            case "retryFailedSmsSession":
                retryFailedSmsSession(call, result);
                break;
            case "getFloatingOpacity":
                getFloatingOpacity(result);
                break;
            case "setFloatingOpacity":
                setFloatingOpacity(call, result);
                break;
            case "openSmsConversation":
                openSmsConversation(call, result);
                break;
            case "openZaloConversation":
                openZaloConversation(call, result);
                break;
            case "isCallLogDefaultSmsApp":
                result.success(isCallLogDefaultSmsApp());
                break;
            case "openSmsDefaultSettings":
                openSmsDefaultSettings(result);
                break;
            case "hasSmsPermission":
                hasSmsPermission(result);
                break;
            case "requestSmsPermission":
                requestSmsPermission(result);
                break;
            case "hasIncomingSmsPermission":
                hasIncomingSmsPermission(result);
                break;
            case "requestIncomingSmsPermission":
                requestIncomingSmsPermission(result);
                break;
            case "getDisplayCallCount":
                getDisplayCallCount(result);
                break;
            case "setDisplayCallCount":
                setDisplayCallCount(call, result);
                break;
            case "isIgnoringBatteryOptimizations":
                isIgnoringBatteryOptimizations(result);
                break;
            case "openBatteryOptimizationSettings":
                openBatteryOptimizationSettings(result);
                break;

            // Fake GPS methods
            case "isMockLocationEnabled":
                isMockLocationEnabled(result);
                break;
            case "openDeveloperSettings":
                openDeveloperSettings(result);
                break;
            case "startFakeGps":
                startFakeGps(call, result);
                break;
            case "stopFakeGps":
                stopFakeGps(result);
                break;
            case "isFakeGpsRunning":
                isFakeGpsRunning(result);
                break;
            case "getFakeGpsLocation":
                getFakeGpsLocation(result);
                break;
            case "getCurrentDeviceLocation":
                getCurrentDeviceLocation(result);
                break;
            case "openQuickCamera":
                openQuickCamera(result);
                break;
            case "openBarcodeScanner":
                openBarcodeScanner(call, result);
                break;

            case "getAutoFakeSmsIntent":
                getAutoFakeSmsIntent(result);
                break;
            case "setAutoFakeSmsIntent":
                setAutoFakeSmsIntent(call, result);
                break;

            case "getSmsLicenseDetails":
                getSmsLicenseDetails(result);
                break;
            case "applyServerLicenseToken":
                applyServerLicenseToken(call, result);
                break;
            case "getDeviceId":
                getDeviceId(result);
                break;
            case "shareText":
                shareText(call, result);
                break;
            case "hasCallRecordingPermissions":
                hasCallRecordingPermissions(result);
                break;
            case "requestCallRecordingPermissions":
                requestCallRecordingPermissions(result);
                break;
            case "hasOverlayPermission":
                result.success(Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context));
                break;
            case "loadBarcodeHistoryJson":
                loadBarcodeHistoryJson(result);
                break;
            case "saveBarcodeHistoryJson":
                saveBarcodeHistoryJson(call, result);
                break;
            case "openAppDetailsSettings":
                openAppDetailsSettings(result);
                break;
            case "getCallRecordings":
                getCallRecordings(result);
                break;
            case "deleteCallRecordings":
                deleteCallRecordings(call, result);
                break;
            case "deleteCallRecordingsByDate":
                deleteCallRecordingsByDate(call, result);
                break;
            case "setCallRecordingPinned":
                setCallRecordingPinned(call, result);
                break;
            case "setCallRecordingNote":
                setCallRecordingNote(call, result);
                break;
            case "shareCallRecording":
                shareCallRecording(call, result);
                break;
            case "getCallRecordingAudioSource":
                result.success(CallRecordingStore.INSTANCE.getAudioSourcePref(context));
                break;
            case "setCallRecordingAudioSource":
                result.success(false);
                break;
            case "getCallRecordingStatus":
                getCallRecordingStatus(result);
                break;
            case "setAutoCallRecordingEnabled":
            case "startManualCallRecording":
                result.success(false);
                break;
            case "playCallRecording":
                playCallRecording(call, result);
                break;
            case "pauseCallRecording":
                pauseCallRecording(result);
                break;
            case "resumeCallRecording":
                resumeCallRecording(result);
                break;
            case "seekCallRecording":
                seekCallRecording(call, result);
                break;
            case "stopCallRecording":
                stopCallRecording(result);
                break;
            case "getCallRecordingPlaybackState":
                getCallRecordingPlaybackState(result);
                break;
            case "getCallRecordingDiagnostic":
                getCallRecordingDiagnostic(result);
                break;
            case "getSystemCallRecSyncStatus":
                getSystemCallRecSyncStatus(result);
                break;
            case "pickSystemCallRecFolder":
                pickSystemCallRecFolder(result);
                break;
            case "requestSystemCallRecMediaPermission":
                requestSystemCallRecMediaPermission(result);
                break;
            case "syncSystemCallRecordings":
                syncSystemCallRecordings(result);
                break;
            case "clearSystemCallRecFolder":
                clearSystemCallRecFolder(result);
                break;
            case "getAppSettings":
                result.success(AppSettingsStore.getAllAsMap(context));
                break;
            case "saveAppSettings": {
                Map<String, Object> settings = call.argument("settings");
                Map<String, Object> saved = AppSettingsStore.saveFromMap(context, settings);
                FloatingWindowService.refreshOverlayConfigIfVisible();
                result.success(saved);
                break;
            }
            case "resetAppSettings": {
                Map<String, Object> reset = AppSettingsStore.resetDefaults(context);
                FloatingWindowService.refreshOverlayConfigIfVisible();
                result.success(reset);
                break;
            }
            case "consumePendingPopupShortcut": {
                SharedPreferences shortcutPrefs = context.getSharedPreferences(
                    MainActivity.PREFS_POPUP_SHORTCUT,
                    Context.MODE_PRIVATE
                );
                String pending = shortcutPrefs.getString(MainActivity.KEY_PENDING_POPUP_SHORTCUT, "");
                if (pending != null && !pending.isEmpty()) {
                    shortcutPrefs.edit().remove(MainActivity.KEY_PENDING_POPUP_SHORTCUT).apply();
                }
                result.success(pending == null ? "" : pending);
                break;
            }
            case "previewScanTone":
                previewScanTone(call, result);
                break;

            default:
                result.notImplemented();
                break;
        }
    }

    // ================= Fake GPS Handlers =================

    private void isMockLocationEnabled(Result result) {
        boolean enabled = MockLocationManager.getInstance(context).isMockLocationEnabled();
        result.success(enabled);
    }

    private void openDeveloperSettings(Result result) {
        MockLocationManager.getInstance(context).openDeveloperSettings();
        result.success(true);
    }

    private void startFakeGps(MethodCall call, Result result) {
        Double lat = call.argument("latitude");
        Double lng = call.argument("longitude");
        if (lat == null || lng == null) {
            result.error("INVALID_ARGUMENTS", "Latitude and Longitude cannot be null", null);
            return;
        }
        boolean started = MockLocationManager.getInstance(context).startMockLocation(lat, lng);
        result.success(started);
    }

    private void stopFakeGps(Result result) {
        boolean stopped = MockLocationManager.getInstance(context).stopMockLocation();
        result.success(stopped);
    }

    private void isFakeGpsRunning(Result result) {
        boolean running = MockLocationManager.getInstance(context).isRunning();
        result.success(running);
    }

    private void getFakeGpsLocation(Result result) {
        MockLocationManager mlm = MockLocationManager.getInstance(context);
        Map<String, Object> data = new HashMap<>();
        data.put("isRunning", mlm.isRunning());
        data.put("latitude", mlm.getCurrentLatitude());
        data.put("longitude", mlm.getCurrentLongitude());
        result.success(data);
    }

    private void getCurrentDeviceLocation(Result result) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                && ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            result.error("PERMISSION_DENIED", "Chưa cấp quyền định vị vị trí (Location permission)", null);
            return;
        }

        try {
            LocationManager locationManager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
            if (locationManager == null) {
                result.error("UNAVAILABLE", "Không tìm thấy dịch vụ định vị", null);
                return;
            }

            Location bestLocation = null;
            List<String> providers = locationManager.getProviders(true);
            for (String provider : providers) {
                try {
                    Location l = locationManager.getLastKnownLocation(provider);
                    if (l == null) continue;
                    if (bestLocation == null || l.getAccuracy() < bestLocation.getAccuracy()) {
                        bestLocation = l;
                    }
                } catch (SecurityException ignored) {}
            }

            if (bestLocation != null) {
                Map<String, Object> data = new HashMap<>();
                data.put("latitude", bestLocation.getLatitude());
                data.put("longitude", bestLocation.getLongitude());
                data.put("accuracy", (double) bestLocation.getAccuracy());
                result.success(data);
                return;
            }

            boolean isGps = locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER);
            boolean isNet = locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
            String targetProvider = isGps ? LocationManager.GPS_PROVIDER : (isNet ? LocationManager.NETWORK_PROVIDER : null);

            if (targetProvider == null) {
                result.error("LOCATION_DISABLED", "Dịch vụ định vị GPS trên thiết bị đang tắt", null);
                return;
            }

            final boolean[] responded = {false};
            LocationListener listener = new LocationListener() {
                @Override
                public void onLocationChanged(Location location) {
                    if (responded[0]) return;
                    responded[0] = true;
                    try {
                        locationManager.removeUpdates(this);
                    } catch (Exception ignored) {}
                    Map<String, Object> data = new HashMap<>();
                    data.put("latitude", location.getLatitude());
                    data.put("longitude", location.getLongitude());
                    data.put("accuracy", (double) location.getAccuracy());
                    mainHandler.post(() -> result.success(data));
                }
                @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
                @Override public void onProviderEnabled(String provider) {}
                @Override public void onProviderDisabled(String provider) {}
            };

            locationManager.requestSingleUpdate(targetProvider, listener, Looper.getMainLooper());

            mainHandler.postDelayed(() -> {
                if (!responded[0]) {
                    responded[0] = true;
                    try {
                        locationManager.removeUpdates(listener);
                    } catch (Exception ignored) {}
                    result.error("TIMEOUT", "Không thể lấy tọa độ GPS kịp thời", null);
                }
            }, 4000);

        } catch (SecurityException se) {
            result.error("PERMISSION_DENIED", se.getMessage(), null);
        } catch (Exception e) {
            result.error("LOCATION_ERROR", e.getMessage(), null);
        }
    }

    private void openQuickCamera(Result result) {
        try {
            Intent intent = new Intent(context, TimeMarkCaptureActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            context.startActivity(intent);
            result.success(true);
        } catch (Exception e) {
            Log.e("CallLogManager", "Error opening quick camera", e);
            result.error("CAMERA_ERROR", e.getMessage(), null);
        }
    }

    private static final int BARCODE_SCAN_REQUEST_CODE = 4501;
    private Result pendingBarcodeScanResult = null;

    private void openBarcodeScanner(MethodCall call, Result result) {
        if (activity == null) {
            result.error("NO_ACTIVITY", "Cannot open scanner without foreground activity", null);
            return;
        }
        try {
            pendingBarcodeScanResult = result;
            Intent intent = new Intent(activity, BarcodeScanActivity.class);
            List<String> pendingCodes = call.argument("existingPendingCodes");
            if (pendingCodes != null && !pendingCodes.isEmpty()) {
                intent.putStringArrayListExtra(
                        BarcodeScanActivity.EXTRA_EXISTING_PENDING_CODES,
                        new java.util.ArrayList<>(pendingCodes)
                );
            }
            List<String> sharedCodes = call.argument("existingSharedCodes");
            if (sharedCodes != null && !sharedCodes.isEmpty()) {
                intent.putStringArrayListExtra(
                        BarcodeScanActivity.EXTRA_EXISTING_SHARED_CODES,
                        new java.util.ArrayList<>(sharedCodes)
                );
            }
            activity.startActivityForResult(intent, BARCODE_SCAN_REQUEST_CODE);
        } catch (Exception e) {
            pendingBarcodeScanResult = null;
            result.error("SCANNER_ERROR", e.getMessage(), null);
        }
    }

    // ================= SMS & Overlay Handlers =================

    private void getSmsTemplate(Result result) {
        android.content.SharedPreferences prefs = context.getSharedPreferences("floating_window_state", Context.MODE_PRIVATE);
        String template = prefs.getString("sms_template", "");
        result.success(template != null ? template : "");
    }

    private void saveSmsTemplate(MethodCall call, Result result) {
        String template = call.argument("template");
        if (template != null) {
            android.content.SharedPreferences prefs = context.getSharedPreferences("floating_window_state", Context.MODE_PRIVATE);
            prefs.edit().putString("sms_template", template).apply();
            SmsRoutePresetStore.syncActiveTemplate(context, template);
            result.success(true);
        } else {
            result.success(false);
        }
    }

    private void getSmsQuickNotes(Result result) {
        android.content.SharedPreferences prefs = context.getSharedPreferences("floating_window_state", Context.MODE_PRIVATE);
        String json = prefs.getString("sms_quick_notes", null);
        List<Map<String, String>> list = new ArrayList<>();
        if (json != null && !json.trim().isEmpty()) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    Object obj = arr.opt(i);
                    if (obj instanceof JSONObject) {
                        JSONObject o = (JSONObject) obj;
                        Map<String, String> item = new HashMap<>();
                        item.put("label", o.optString("label", ""));
                        item.put("content", o.optString("content", ""));
                        list.add(item);
                    } else if (obj instanceof String) {
                        String s = ((String) obj).trim();
                        if (!s.isEmpty()) {
                            Map<String, String> item = new HashMap<>();
                            item.put("label", s);
                            item.put("content", s);
                            list.add(item);
                        }
                    }
                }
            } catch (Exception e) {
                Log.e("CallLogManager", "Loi doc sms_quick_notes", e);
            }
        }
        if (list.isEmpty()) {
            Map<String, String> m1 = new HashMap<>();
            m1.put("label", "Bảo vệ");
            m1.put("content", "gui hang tai bao ve");
            list.add(m1);

            Map<String, String> m2 = new HashMap<>();
            m2.put("label", "Cô nước");
            m2.put("content", "gui hang co ban nuoc");
            list.add(m2);

            Map<String, String> m3 = new HashMap<>();
            m3.put("label", "Shopee 0đ");
            m3.put("content", "don shopee 0d gui trong thung EMG");
            list.add(m3);
        }
        result.success(list);
    }

    private void saveSmsQuickNotes(MethodCall call, Result result) {
        List<?> notes = call.argument("notes");
        if (notes != null) {
            JSONArray arr = new JSONArray();
            for (Object item : notes) {
                if (arr.length() >= 6) break;
                if (item instanceof Map) {
                    Map<?, ?> map = (Map<?, ?>) item;
                    String label = map.get("label") != null ? map.get("label").toString().trim() : "";
                    String content = map.get("content") != null ? map.get("content").toString().trim() : "";
                    if (!content.isEmpty() || !label.isEmpty()) {
                        JSONObject obj = new JSONObject();
                        try {
                            obj.put("label", label.isEmpty() ? content : label);
                            obj.put("content", content.isEmpty() ? label : content);
                            arr.put(obj);
                        } catch (JSONException ignored) {}
                    }
                } else if (item instanceof String) {
                    String str = ((String) item).trim();
                    if (!str.isEmpty()) {
                        JSONObject obj = new JSONObject();
                        try {
                            obj.put("label", str);
                            obj.put("content", str);
                            arr.put(obj);
                        } catch (JSONException ignored) {}
                    }
                }
            }
            android.content.SharedPreferences prefs = context.getSharedPreferences("floating_window_state", Context.MODE_PRIVATE);
            prefs.edit().putString("sms_quick_notes", arr.toString()).apply();
            SmsRoutePresetStore.syncActiveQuickNotes(context, arr);
            result.success(true);
        } else {
            result.success(false);
        }
    }

    private void getCarrierProfileConfig(Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.error("NO_CONTEXT", "Ứng dụng chưa sẵn sàng", null);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                Map<String, Object> config = CarrierAppLauncher.getConfigMap(appContext);
                mainHandler.post(() -> result.success(config));
            } catch (Exception e) {
                Log.e("CallLogManager", "getCarrierProfileConfig failed", e);
                mainHandler.post(() -> result.error("CARRIER_CONFIG_ERROR", e.getMessage(), null));
            }
        });
    }

    private void saveCarrierProfileConfig(MethodCall call, Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.success(false);
            return;
        }
        final String primaryId = call.argument("primaryId");
        final Object rawSecondary = call.argument("secondaryIds");
        final String customPackage = call.argument("customPackage");
        final List<String> secondaryIds = new ArrayList<>();
        if (rawSecondary instanceof List) {
            for (Object item : (List<?>) rawSecondary) {
                if (item != null) {
                    secondaryIds.add(item.toString());
                }
            }
        }
        backgroundExecutor.execute(() -> {
            try {
                boolean saved = CarrierAppLauncher.saveConfig(
                    appContext,
                    primaryId,
                    secondaryIds,
                    customPackage
                );
                mainHandler.post(() -> result.success(saved));
            } catch (Exception e) {
                Log.e("CallLogManager", "saveCarrierProfileConfig failed", e);
                mainHandler.post(() -> result.error("CARRIER_SAVE_ERROR", e.getMessage(), null));
            }
        });
    }

    private void getSmsRoutePresets(Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.error("NO_CONTEXT", "Ứng dụng chưa sẵn sàng", null);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                Map<String, Object> payload = SmsRoutePresetStore.getPresetsPayload(appContext);
                mainHandler.post(() -> result.success(payload));
            } catch (Exception e) {
                Log.e("CallLogManager", "getSmsRoutePresets failed", e);
                mainHandler.post(() -> result.error("ROUTE_PRESETS_ERROR", e.getMessage(), null));
            }
        });
    }

    private void saveSmsRoutePresets(MethodCall call, Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.success(false);
            return;
        }
        final List<?> presets = call.argument("presets");
        final String activeId = call.argument("activeId");
        backgroundExecutor.execute(() -> {
            try {
                boolean saved = SmsRoutePresetStore.savePresets(appContext, presets, activeId);
                mainHandler.post(() -> result.success(saved));
            } catch (Exception e) {
                Log.e("CallLogManager", "saveSmsRoutePresets failed", e);
                mainHandler.post(() -> result.error("ROUTE_PRESETS_SAVE_ERROR", e.getMessage(), null));
            }
        });
    }

    private void switchSmsRoutePreset(MethodCall call, Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.error("NO_CONTEXT", "Ứng dụng chưa sẵn sàng", null);
            return;
        }
        final String presetId = call.argument("presetId");
        backgroundExecutor.execute(() -> {
            try {
                Map<String, Object> payload = SmsRoutePresetStore.switchPreset(appContext, presetId);
                if (payload == null) {
                    mainHandler.post(() -> result.error(
                        "PRESET_NOT_FOUND",
                        "Không tìm thấy bộ mẫu tuyến đã chọn.",
                        null
                    ));
                    return;
                }
                mainHandler.post(() -> result.success(payload));
            } catch (Exception e) {
                Log.e("CallLogManager", "switchSmsRoutePreset failed", e);
                mainHandler.post(() -> result.error("ROUTE_PRESET_SWITCH_ERROR", e.getMessage(), null));
            }
        });
    }

    private void getPaymentTrackingRecords(Result result) {
        final Context appContext = context;
        backgroundExecutor.execute(() -> {
            JSONArray records = PaymentTrackingStore.getRecords(appContext);
            List<Map<String, Object>> output = new ArrayList<>(records.length());
            for (int index = 0; index < records.length(); index++) {
                JSONObject record = records.optJSONObject(index);
                if (record == null) continue;

                Map<String, Object> item = new HashMap<>(32);
                item.put("id", record.optString("id", ""));
                item.put("phone", record.optString("phone", ""));
                item.put("channel", record.optString("channel", "sms"));
                item.put("amount", record.optString("amount", ""));
                item.put("message", record.optString("message", ""));
                item.put("createdAt", record.optLong("createdAt", 0L));
                item.put("sentAt", record.optLong("sentAt", 0L));
                item.put("status", record.optString("status", "pending"));
                item.put("receivedAt", record.isNull("receivedAt") ? null : record.optLong("receivedAt", 0L));
                item.put("doneAt", record.isNull("doneAt") ? 0L : record.optLong("doneAt", 0L));
                item.put("smsStatus", record.optString("smsStatus", ""));
                item.put("deliveryStatus", record.optString("deliveryStatus", ""));
                item.put("orderCode", record.optString("orderCode", ""));
                item.put("imagePath", record.optString("imagePath", ""));
                item.put("capturedAt", record.optLong("capturedAt", 0L));
                item.put("customerReplied", record.optBoolean("customerReplied", false));
                item.put("replyPhone", record.optString("replyPhone", ""));
                item.put("replyMessage", record.optString("replyMessage", ""));
                item.put("replyReceivedAt", record.optLong("replyReceivedAt", 0L));
                item.put("bankMatchSuggested", record.optBoolean("bankMatchSuggested", false));
                item.put("bankMatchSender", record.optString("bankMatchSender", ""));
                item.put("bankMatchAmount", record.optString("bankMatchAmount", ""));
                item.put("bankMatchSnippet", record.optString("bankMatchSnippet", ""));
                item.put("bankMatchAt", record.optLong("bankMatchAt", 0L));
                item.put("bankMatchAmbiguous", record.optBoolean("bankMatchAmbiguous", false));
                item.put("bankMatchSource", record.optString("bankMatchSource", ""));
                item.put("bankMatchReason", record.optString("bankMatchReason", ""));
                item.put("bankMatchAccountMatched", record.optBoolean("bankMatchAccountMatched", false));
                output.add(item);
            }
            mainHandler.post(() -> result.success(output));
        });
    }

    private void openPaymentBackupPicker(boolean importing, Result result) {
        if (activity == null) {
            result.error("NO_ACTIVITY", "Không mở được màn chọn tệp.", null);
            return;
        }
        if (pendingPaymentBackupResult != null || pendingFullBackupResult != null) {
            result.error("BACKUP_BUSY", "Đang chọn một tệp sao lưu khác.", null);
            return;
        }
        Intent intent = new Intent(importing ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(importing ? "*/*" : "application/zip");
        if (!importing) {
            intent.putExtra(Intent.EXTRA_TITLE, "sms-payment-backup-" + System.currentTimeMillis() + ".zip");
        }
        try {
            pendingPaymentBackupResult = result;
            activity.startActivityForResult(intent, importing
                ? IMPORT_PAYMENT_BACKUP_REQUEST_CODE : EXPORT_PAYMENT_BACKUP_REQUEST_CODE);
        } catch (Exception error) {
            pendingPaymentBackupResult = null;
            result.error("BACKUP_PICKER_FAILED", "Không mở được màn chọn tệp: " + error.getMessage(), null);
        }
    }

    private static boolean readBoolArg(MethodCall call, String key, boolean defaultValue) {
        Boolean value = call.argument(key);
        return value != null ? value : defaultValue;
    }

    private void exportFullBackup(MethodCall call, Result result) {
        if (activity == null) {
            result.error("NO_ACTIVITY", "Không mở được màn chọn tệp.", null);
            return;
        }
        if (pendingPaymentBackupResult != null || pendingFullBackupResult != null) {
            result.error("BACKUP_BUSY", "Đang chọn một tệp sao lưu khác.", null);
            return;
        }

        PaymentBackupManager.BackupOptions options = new PaymentBackupManager.BackupOptions(
            readBoolArg(call, "includePayments", true),
            readBoolArg(call, "includeTemplatesAndAccount", true),
            readBoolArg(call, "includeBarcodeHistory", true),
            readBoolArg(call, "includeAppSettings", true)
        );
        if (!options.hasAnyCategory()) {
            result.error("INVALID_ARGUMENTS", "Hãy chọn ít nhất 1 mục để sao lưu.", null);
            return;
        }

        String passwordArg = call.argument("password");
        boolean encrypted = passwordArg != null && !passwordArg.isEmpty();
        char[] passwordChars = encrypted ? passwordArg.toCharArray() : null;

        String timestamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US)
            .format(new java.util.Date());
        String fileName = "nvpttt-backup-" + timestamp + (encrypted ? ".nvpttt" : ".zip");
        String mimeType = encrypted ? "application/octet-stream" : "application/zip";

        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(mimeType);
        intent.putExtra(Intent.EXTRA_TITLE, fileName);

        try {
            pendingFullBackupResult = result;
            pendingFullExportOptions = options;
            pendingFullExportPassword = passwordChars;
            activity.startActivityForResult(intent, EXPORT_FULL_BACKUP_REQUEST_CODE);
        } catch (Exception error) {
            pendingFullBackupResult = null;
            pendingFullExportOptions = null;
            pendingFullExportPassword = null;
            BackupCrypto.wipe(passwordChars);
            result.error("BACKUP_PICKER_FAILED", "Không mở được màn chọn nơi lưu: " + error.getMessage(), null);
        }
    }

    private void importFullBackup(Result result) {
        if (activity == null) {
            result.error("NO_ACTIVITY", "Không mở được màn chọn tệp.", null);
            return;
        }
        if (pendingPaymentBackupResult != null || pendingFullBackupResult != null) {
            result.error("BACKUP_BUSY", "Đang chọn một tệp sao lưu khác.", null);
            return;
        }

        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

        try {
            pendingFullBackupResult = result;
            activity.startActivityForResult(intent, IMPORT_FULL_BACKUP_REQUEST_CODE);
        } catch (Exception error) {
            pendingFullBackupResult = null;
            result.error("BACKUP_PICKER_FAILED", "Không mở được màn chọn tệp: " + error.getMessage(), null);
        }
    }

    private void restoreEncryptedBackup(MethodCall call, Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.error("NO_CONTEXT", "Application context is null", null);
            return;
        }
        String uriStr = call.argument("uri");
        String passwordArg = call.argument("password");
        if (uriStr == null || uriStr.trim().isEmpty()) {
            result.error("INVALID_ARGUMENTS", "Thiếu đường dẫn tệp sao lưu.", null);
            return;
        }
        if (passwordArg == null || passwordArg.isEmpty()) {
            Map<String, Object> missingPwd = new HashMap<>(4);
            missingPwd.put("wrongPassword", true);
            missingPwd.put("error", "Sai mật khẩu hoặc tệp sao lưu đã bị hỏng");
            result.success(missingPwd);
            return;
        }
        final Uri uri = Uri.parse(uriStr.trim());
        if (!"content".equalsIgnoreCase(uri.getScheme())) {
            result.error("INVALID_ARGUMENTS", "Đường dẫn tệp sao lưu không hợp lệ.", null);
            return;
        }

        final char[] passwordChars = passwordArg.toCharArray();
        backgroundExecutor.execute(() -> {
            try {
                Map<String, Object> summary = PaymentBackupManager.importFullBackup(
                    appContext,
                    uri,
                    passwordChars
                );
                summary.put("needsPassword", false);
                summary.put("wrongPassword", false);
                summary.put("displayName", PaymentBackupManager.queryDisplayName(appContext, uri));
                mainHandler.post(() -> result.success(summary));
            } catch (BackupCrypto.WrongPasswordOrCorruptException authError) {
                Map<String, Object> failed = new HashMap<>(4);
                failed.put("wrongPassword", true);
                failed.put("error", "Sai mật khẩu hoặc tệp sao lưu đã bị hỏng");
                mainHandler.post(() -> result.success(failed));
            } catch (Exception error) {
                Log.e("CallLogManager", "Encrypted full backup restore failed", error);
                mainHandler.post(() -> result.error(
                    "FULL_BACKUP_IMPORT_FAILED",
                    error.getMessage(),
                    null
                ));
            } finally {
                BackupCrypto.wipe(passwordChars);
            }
        });
    }

    @Override
    public boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == BARCODE_SCAN_REQUEST_CODE) {
            Result result = pendingBarcodeScanResult;
            pendingBarcodeScanResult = null;
            if (result != null) {
                if (data != null && data.hasExtra("scanned_codes_json")) {
                    result.success(data.getStringExtra("scanned_codes_json"));
                } else {
                    result.success("[]");
                }
            }
            return true;
        }
        if (requestCode == SYSTEM_CALL_REC_FOLDER_REQUEST_CODE) {
            Result folderResult = pendingSystemCallRecFolderResult;
            pendingSystemCallRecFolderResult = null;
            if (folderResult == null) return true;
            if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null || context == null) {
                folderResult.success(null);
                return true;
            }
            Uri treeUri = data.getData();
            int flags = data.getFlags();
            backgroundExecutor.execute(() -> {
                try {
                    Map<String, Object> summary = SystemCallRecordingSync.INSTANCE.onTreeUriPicked(
                        context, treeUri, flags
                    );
                    callRecMainHandler.post(() -> folderResult.success(summary));
                } catch (Exception e) {
                    callRecMainHandler.post(() -> folderResult.error("PICK_FOLDER_FAILED", e.getMessage(), null));
                }
            });
            return true;
        }
        if (requestCode == EXPORT_FULL_BACKUP_REQUEST_CODE) {
            Result result = pendingFullBackupResult;
            PaymentBackupManager.BackupOptions options = pendingFullExportOptions;
            char[] passwordChars = pendingFullExportPassword;
            pendingFullBackupResult = null;
            pendingFullExportOptions = null;
            pendingFullExportPassword = null;
            if (result == null) {
                BackupCrypto.wipe(passwordChars);
                return true;
            }
            if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null || context == null) {
                BackupCrypto.wipe(passwordChars);
                result.success(null);
                return true;
            }
            final Context appContext = context;
            final Uri uri = data.getData();
            backgroundExecutor.execute(() -> {
                try {
                    Map<String, Object> summary = PaymentBackupManager.exportFullBackup(
                        appContext,
                        uri,
                        options,
                        passwordChars
                    );
                    summary.put("displayName", PaymentBackupManager.queryDisplayName(appContext, uri));
                    mainHandler.post(() -> result.success(summary));
                } catch (Exception error) {
                    Log.e("CallLogManager", "Full backup export failed", error);
                    mainHandler.post(() -> result.error(
                        "FULL_BACKUP_EXPORT_FAILED",
                        error.getMessage(),
                        null
                    ));
                } finally {
                    BackupCrypto.wipe(passwordChars);
                }
            });
            return true;
        }
        if (requestCode == IMPORT_FULL_BACKUP_REQUEST_CODE) {
            Result result = pendingFullBackupResult;
            pendingFullBackupResult = null;
            if (result == null) return true;
            if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null || context == null) {
                result.success(null);
                return true;
            }
            final Context appContext = context;
            final Uri uri = data.getData();
            backgroundExecutor.execute(() -> {
                try {
                    byte[] prefix = PaymentBackupManager.peekHeaderBytes(
                        appContext,
                        uri,
                        BackupCrypto.MAGIC.length
                    );
                    String displayName = PaymentBackupManager.queryDisplayName(appContext, uri);
                    if (BackupCrypto.isEncryptedMagic(prefix)) {
                        Map<String, Object> prompt = new HashMap<>(4);
                        prompt.put("needsPassword", true);
                        prompt.put("uri", uri.toString());
                        prompt.put("displayName", displayName);
                        mainHandler.post(() -> result.success(prompt));
                        return;
                    }
                    if (!BackupCrypto.isZipMagic(prefix)) {
                        mainHandler.post(() -> result.error(
                            "INVALID_BACKUP_FILE",
                            "Tệp đã chọn không phải bản sao lưu hợp lệ (.nvpttt hoặc .zip).",
                            null
                        ));
                        return;
                    }
                    Map<String, Object> summary = PaymentBackupManager.importFullBackup(
                        appContext,
                        uri,
                        null
                    );
                    summary.put("needsPassword", false);
                    summary.put("wrongPassword", false);
                    summary.put("displayName", displayName);
                    mainHandler.post(() -> result.success(summary));
                } catch (Exception error) {
                    Log.e("CallLogManager", "Full backup import failed", error);
                    mainHandler.post(() -> result.error(
                        "FULL_BACKUP_IMPORT_FAILED",
                        error.getMessage(),
                        null
                    ));
                }
            });
            return true;
        }
        if (requestCode == PICK_BILL_IMAGE_REQUEST_CODE) {
            Result result = pendingPickBillImageResult;
            pendingPickBillImageResult = null;
            if (result == null) return true;
            if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null || context == null) {
                result.success(null);
                return true;
            }
            final Context appContext = context;
            final Uri uri = data.getData();
            backgroundExecutor.execute(() -> {
                try {
                    Map<String, Object> verification = BillOcrScanner.INSTANCE.verifyFromContentUri(
                        appContext,
                        uri
                    );
                    mainHandler.post(() -> result.success(verification));
                } catch (Exception error) {
                    Log.e("CallLogManager", "Bill image OCR verification failed", error);
                    mainHandler.post(() -> result.error(
                        "BILL_OCR_FAILED",
                        error.getMessage() != null ? error.getMessage() : "Không thể kiểm tra ảnh bill.",
                        null
                    ));
                }
            });
            return true;
        }
        if (requestCode != EXPORT_PAYMENT_BACKUP_REQUEST_CODE
            && requestCode != IMPORT_PAYMENT_BACKUP_REQUEST_CODE) return false;
        Result result = pendingPaymentBackupResult;
        pendingPaymentBackupResult = null;
        if (result == null) return true;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            result.success(null);
            return true;
        }
        Uri uri = data.getData();
        boolean importing = requestCode == IMPORT_PAYMENT_BACKUP_REQUEST_CODE;
        backgroundExecutor.execute(() -> {
            try {
                Map<String, Object> summary = importing
                    ? PaymentBackupManager.importBackup(context, uri)
                    : PaymentBackupManager.exportBackup(context, uri);
                mainHandler.post(() -> result.success(summary));
            } catch (Exception error) {
                Log.e("CallLogManager", "Payment backup failed", error);
                mainHandler.post(() -> result.error("PAYMENT_BACKUP_FAILED", error.getMessage(), null));
            }
        });
        return true;
    }

    private void savePaymentAccountSettings(MethodCall call, Result result) {
        String bankName = call.argument("bankName");
        String bankBin = call.argument("bankBin");
        String bankId = call.argument("bankId");
        String accountNumber = call.argument("accountNumber");
        String accountName = call.argument("accountName");
        Boolean verified = call.argument("verified");
        Boolean useOfflineDynamicVietQr = call.argument("useOfflineDynamicVietQr");
        Boolean prefillQrAmount = call.argument("prefillQrAmount");
        boolean saved = PaymentQrShareManager.saveSettings(
            context,
            bankName,
            bankBin,
            bankId,
            accountNumber,
            accountName,
            Boolean.TRUE.equals(verified),
            useOfflineDynamicVietQr == null ? true : useOfflineDynamicVietQr,
            prefillQrAmount == null ? true : prefillQrAmount
        );
        if (saved) result.success(true);
        else result.error("INVALID_PAYMENT_ACCOUNT", "Thông tin ngân hàng hoặc tài khoản chưa hợp lệ", null);
    }

    private void generateOfflineVietQrPreview(MethodCall call, Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.error("NO_CONTEXT", "Application context is null", null);
            return;
        }
        final String argBankName = call.argument("bankName");
        final String argBankBin = call.argument("bankBin");
        final String argAccountNumber = call.argument("accountNumber");
        final String argAccountName = call.argument("accountName");
        final String argTransferMemo = call.argument("transferMemo");
        final String argOrderCode = call.argument("orderCode");
        final Boolean argPrefillQrAmount = call.argument("prefillQrAmount");
        final Object rawAmount = call.argument("amountVnd");
        final long parsedAmount = parseOptionalLong(rawAmount);
        final long effectiveAmountVnd = Boolean.FALSE.equals(argPrefillQrAmount) ? 0L : parsedAmount;
        final String effectiveMemo = !isBlank(argTransferMemo)
            ? argTransferMemo.trim()
            : (argOrderCode == null ? "" : argOrderCode.trim());

        backgroundExecutor.execute(() -> {
            try {
                PaymentQrShareManager.BankConfig saved = PaymentQrShareManager.getBankConfig(appContext);
                String bankName = isBlank(argBankName) ? saved.bankName : argBankName.trim();
                String bankBin = isBlank(argBankBin) ? saved.bankBin : argBankBin.trim();
                String accountNumber = isBlank(argAccountNumber) ? saved.accountNumber : argAccountNumber.trim();
                String accountName = isBlank(argAccountName) ? saved.accountName : argAccountName.trim();
                PaymentQrShareManager.BankConfig effective = new PaymentQrShareManager.BankConfig(
                    bankName,
                    bankBin,
                    bankBin,
                    accountNumber,
                    accountName,
                    saved.verified,
                    true,
                    !Boolean.FALSE.equals(argPrefillQrAmount)
                );
                PaymentQrShareManager.OfflineQrPreviewResult preview =
                    PaymentQrShareManager.renderOfflineVietQrPreviewBytes(
                        effective,
                        effectiveAmountVnd,
                        effectiveMemo
                    );
                Map<String, Object> response = new HashMap<>(6);
                response.put("pngBase64", Base64.encodeToString(preview.pngBytes, Base64.NO_WRAP));
                response.put("payload", preview.payload);
                response.put("isDynamic", preview.isDynamic);
                response.put("amountVnd", effectiveAmountVnd);
                response.put("memo", VietQrEmvGenerator.sanitizeMemo(effectiveMemo));
                mainHandler.post(() -> result.success(response));
            } catch (Exception error) {
                Log.w("CallLogManager", "Failed to generate offline VietQR preview", error);
                mainHandler.post(() -> result.error(
                    "OFFLINE_VIETQR_PREVIEW_FAILED",
                    error.getMessage() != null ? error.getMessage() : "Không thể tạo xem trước VietQR offline.",
                    null
                ));
            }
        });
    }

    private void pickAndVerifyBillImage(Result result) {
        if (activity == null) {
            result.error("NO_ACTIVITY", "Không mở được màn chọn ảnh bill.", null);
            return;
        }
        if (pendingPickBillImageResult != null) {
            result.error("BILL_PICKER_BUSY", "Đang chọn một ảnh bill khác.", null);
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            pendingPickBillImageResult = result;
            activity.startActivityForResult(intent, PICK_BILL_IMAGE_REQUEST_CODE);
        } catch (Exception error) {
            pendingPickBillImageResult = null;
            result.error(
                "BILL_PICKER_FAILED",
                "Không mở được thư viện ảnh: " + error.getMessage(),
                null
            );
        }
    }

    private void verifySharedBillFile(MethodCall call, Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.error("NO_CONTEXT", "Application context is null", null);
            return;
        }
        final String filePath = call.argument("filePath");
        if (isBlank(filePath)) {
            result.error("INVALID_ARGUMENTS", "Thiếu đường dẫn ảnh bill chia sẻ.", null);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                Map<String, Object> verification = BillOcrScanner.INSTANCE.verifyFromSharedFilePath(
                    appContext,
                    filePath
                );
                mainHandler.post(() -> result.success(verification));
            } catch (Exception error) {
                Log.e("CallLogManager", "Shared bill file verification failed", error);
                mainHandler.post(() -> result.error(
                    "BILL_OCR_FAILED",
                    error.getMessage() != null ? error.getMessage() : "Không thể kiểm tra ảnh bill.",
                    null
                ));
            }
        });
    }

    private void confirmPaymentWithBillHash(MethodCall call, Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.success(false);
            return;
        }
        final String id = call.argument("id");
        final String billSha256 = call.argument("billSha256");
        if (isBlank(id)) {
            result.error("INVALID_ARGUMENT", "Thiếu mã khoản cần xác nhận.", null);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                boolean confirmed = PaymentTrackingStore.confirmPaymentWithBillHash(
                    appContext,
                    id,
                    billSha256 == null ? "" : billSha256,
                    System.currentTimeMillis()
                );
                mainHandler.post(() -> result.success(confirmed));
            } catch (Exception error) {
                Log.e("CallLogManager", "confirmPaymentWithBillHash failed", error);
                mainHandler.post(() -> result.error(
                    "CONFIRM_BILL_HASH_FAILED",
                    error.getMessage(),
                    null
                ));
            }
        });
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static long parseOptionalLong(Object raw) {
        if (raw == null) return 0L;
        if (raw instanceof Number) {
            return Math.max(0L, ((Number) raw).longValue());
        }
        return SmsReplyMatcher.parseVndAmountString(raw.toString());
    }

    private void setPaymentTrackingZaloStatus(MethodCall call, Result result) {
        final String id = call.argument("id");
        final String status = call.argument("deliveryStatus");
        final Context appContext = context;
        if (appContext == null) {
            result.success(false);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                boolean updated = PaymentTrackingStore.setZaloDeliveryStatus(appContext, id, status);
                if (updated) {
                    PaymentTrackingEventBus.notifyRecordsChanged();
                    FloatingWindowService.refreshPaymentQueueIfVisible();
                }
                mainHandler.post(() -> result.success(updated));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("ZALO_STATUS_FAILED", e.getMessage(), null));
            }
        });
    }

    private void setPaymentTrackingZaloReply(MethodCall call, Result result) {
        final String id = call.argument("id");
        final String message = call.argument("message");
        final Context appContext = context;
        if (appContext == null) {
            result.success(false);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                boolean updated = PaymentTrackingStore.setZaloReply(appContext, id, message);
                if (updated) {
                    PaymentTrackingEventBus.notifyRecordsChanged();
                    FloatingWindowService.refreshPaymentQueueIfVisible();
                }
                mainHandler.post(() -> result.success(updated));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("ZALO_REPLY_FAILED", e.getMessage(), null));
            }
        });
    }

    private void setPaymentTrackingReceived(MethodCall call, Result result) {
        final String id = call.argument("id");
        final Boolean received = call.argument("received");
        if (id == null || received == null) {
            result.error("INVALID_ARGUMENT", "Thiếu mã khoản hoặc trạng thái", null);
            return;
        }
        final Context appContext = context;
        if (appContext == null) {
            result.success(false);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                boolean updated = PaymentTrackingStore.setReceived(appContext, id, received);
                if (updated) {
                    FloatingWindowService.refreshPaymentQueueIfVisible();
                }
                mainHandler.post(() -> result.success(updated));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("SET_RECEIVED_FAILED", e.getMessage(), null));
            }
        });
    }

    private void deletePaymentTrackingRecord(MethodCall call, Result result) {
        final String id = call.argument("id");
        if (id == null || id.isEmpty()) {
            result.error("INVALID_ARGUMENT", "Thiếu mã khoản cần xóa", null);
            return;
        }
        final Context appContext = context;
        if (appContext == null) {
            result.success(false);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                boolean deleted = PaymentTrackingStore.deleteRecord(appContext, id);
                if (deleted) {
                    FloatingWindowService.refreshPaymentQueueIfVisible();
                }
                mainHandler.post(() -> result.success(deleted));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("DELETE_RECORD_FAILED", e.getMessage(), null));
            }
        });
    }

    private void clearReceivedPaymentRecords(Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.success(0);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                int removed = PaymentTrackingStore.clearReceived(appContext);
                if (removed > 0) {
                    FloatingWindowService.refreshPaymentQueueIfVisible();
                }
                mainHandler.post(() -> result.success(removed));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("CLEAR_RECEIVED_FAILED", e.getMessage(), null));
            }
        });
    }

    private void clearDonePaymentRecords(Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.success(0);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                int removed = PaymentTrackingStore.clearDone(appContext);
                if (removed > 0) {
                    FloatingWindowService.refreshPaymentQueueIfVisible();
                }
                mainHandler.post(() -> result.success(removed));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("CLEAR_DONE_FAILED", e.getMessage(), null));
            }
        });
    }

    private void openSmsConversation(MethodCall call, Result result) {
        String phone = call.argument("phone");
        if (phone == null || phone.trim().isEmpty()) {
            result.error("INVALID_ARGUMENT", "Thiếu số điện thoại khách hàng", null);
            return;
        }

        String cleanPhone = phone.replaceAll("[^0-9+]", "");
        if (cleanPhone.isEmpty()) {
            result.error("INVALID_ARGUMENT", "Số điện thoại không hợp lệ", null);
            return;
        }

        Intent intent = new Intent(
            Intent.ACTION_VIEW,
            Uri.fromParts("sms", cleanPhone, null)
        );
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
            result.success(true);
        } catch (Exception e) {
            result.error("OPEN_SMS_ERROR", "Không mở được hội thoại SMS trên thiết bị", e.getMessage());
        }
    }

    private void openZaloConversation(MethodCall call, Result result) {
        String phone = call.argument("phone");
        if (phone == null || phone.trim().isEmpty()) {
            result.error("INVALID_ARGUMENT", "Thiếu số điện thoại khách hàng", null);
            return;
        }
        String cleanPhone = phone.replaceAll("[^0-9]", "");
        if (cleanPhone.startsWith("84") && cleanPhone.length() >= 11) {
            cleanPhone = "0" + cleanPhone.substring(2);
        }
        if (cleanPhone.isEmpty()) {
            result.error("INVALID_ARGUMENT", "Số điện thoại không hợp lệ", null);
            return;
        }
        try {
            Intent intent = new Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://zalo.me/" + Uri.encode(cleanPhone))
            );
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            result.success(true);
        } catch (Exception error) {
            result.error("OPEN_ZALO_ERROR", "Không mở được liên kết Zalo theo số điện thoại", error.getMessage());
        }
    }

    private boolean isCallLogDefaultSmsApp() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            RoleManager roleManager = context.getSystemService(RoleManager.class);
            return roleManager != null && roleManager.isRoleHeld(RoleManager.ROLE_SMS);
        }
        return context.getPackageName().equals(Telephony.Sms.getDefaultSmsPackage(context));
    }

    private void openSmsDefaultSettings(Result result) {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS);
            if (activity != null) {
                activity.startActivity(intent);
            } else {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(intent);
            }
            result.success(true);
        } catch (Exception error) {
            Log.e("CallLogManagerPlugin", "Could not open default SMS settings", error);
            result.error("OPEN_SMS_SETTINGS_ERROR", "Không mở được cài đặt ứng dụng mặc định", null);
        }
    }

    private void savePaymentTrackingImage(MethodCall call, Result result) {
        String id = call.argument("id");
        if (id == null || id.isEmpty()) {
            result.error("INVALID_ARGUMENT", "Thiếu mã khoản cần lưu ảnh", null);
            return;
        }

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
            && ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            if (activity == null) {
                result.error("PERMISSION_DENIED", "Cần quyền lưu ảnh vào thiết bị", null);
                return;
            }
            pendingPaymentImagePermissionResult = result;
            pendingPaymentImageRecordId = id;
            ActivityCompat.requestPermissions(
                activity,
                new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                SAVE_PAYMENT_IMAGE_PERMISSION_REQUEST_CODE
            );
            return;
        }

        savePaymentTrackingImageToGallery(id, result);
    }

    private void savePaymentTrackingImageToGallery(String id, Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.error("NO_CONTEXT", "Application context is null", null);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                JSONObject record = PaymentTrackingStore.findRecord(appContext, id);
                if (record == null) {
                    mainHandler.post(() -> result.error("RECORD_NOT_FOUND", "Không tìm thấy khoản chuyển khoản", null));
                    return;
                }
                List<PaymentTrackingStore.PodItem> pods = PaymentTrackingStore.getPodItemsList(record);
                List<PaymentTrackingStore.PodItem> exportablePods = new ArrayList<>();
                for (PaymentTrackingStore.PodItem pod : pods) {
                    if (!pod.imagePath.isEmpty() && new File(pod.imagePath).isFile()) {
                        exportablePods.add(pod);
                    }
                }
                if (exportablePods.isEmpty()) {
                    String fallbackPath = record.optString("imagePath", "");
                    String fallbackCode = record.optString("orderCode", "");
                    if (!fallbackPath.isEmpty() && new File(fallbackPath).isFile()) {
                        exportablePods.add(new PaymentTrackingStore.PodItem(fallbackCode, fallbackPath, 0L));
                    }
                }
                if (exportablePods.isEmpty()) {
                    mainHandler.post(() -> result.error("IMAGE_NOT_FOUND", "Khoản này chưa có ảnh", null));
                    return;
                }
                String firstUriText = "";
                for (PaymentTrackingStore.PodItem pod : exportablePods) {
                    String label = !pod.orderCode.isEmpty()
                        ? pod.orderCode
                        : record.optString("orderCode", "");
                    Uri outputUri = PaymentReceiptImageExporter.save(appContext, pod.imagePath, label);
                    if (firstUriText.isEmpty() && outputUri != null) {
                        firstUriText = outputUri.toString();
                    }
                }
                final String uriText = firstUriText;

                if ("received".equals(record.optString("status"))) {
                    PaymentTrackingStore.setStatus(appContext, id, "done");
                    PaymentTrackingEventBus.notifyRecordsChanged();
                    FloatingWindowService.refreshPaymentQueueIfVisible();
                }

                mainHandler.post(() -> result.success(uriText));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("SAVE_PAYMENT_IMAGE_ERROR", e.getMessage(), null));
            }
        });
    }

    private void batchExportPaymentPods(MethodCall call, Result result) {
        Object rawIds = call.argument("ids");
        List<String> uniqueIds = new ArrayList<>();
        if (rawIds instanceof List<?>) {
            LinkedHashSet<String> seen = new LinkedHashSet<>();
            for (Object item : (List<?>) rawIds) {
                if (item instanceof String) {
                    String trimmed = ((String) item).trim();
                    if (!trimmed.isEmpty() && seen.add(trimmed)) {
                        uniqueIds.add(trimmed);
                    }
                }
            }
        }
        Boolean markDoneArg = call.argument("markDone");
        final boolean markDone = markDoneArg == null || markDoneArg;

        if (uniqueIds.isEmpty()) {
            Map<String, Object> emptySummary = new HashMap<>(8);
            emptySummary.put("requested", 0);
            emptySummary.put("exported", 0);
            emptySummary.put("markedDone", 0);
            emptySummary.put("failed", 0);
            emptySummary.put("missing", 0);
            result.success(emptySummary);
            return;
        }

        if (context == null) {
            result.error("NO_CONTEXT", "Application context is null", null);
            return;
        }

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
            && ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            if (activity == null) {
                result.error("PERMISSION_DENIED", "Cần quyền lưu ảnh vào thiết bị", null);
                return;
            }
            if (pendingBatchPodPermissionResult != null) {
                result.error("PERMISSION_IN_PROGRESS", "Đang chờ cấp quyền lưu ảnh", null);
                return;
            }
            pendingBatchPodPermissionResult = result;
            pendingBatchPodIds = uniqueIds;
            pendingBatchPodMarkDone = markDone;
            ActivityCompat.requestPermissions(
                activity,
                new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                BATCH_EXPORT_PAYMENT_PODS_PERMISSION_REQUEST_CODE
            );
            return;
        }

        executeBatchExportPaymentPods(uniqueIds, markDone, result);
    }

    private void executeBatchExportPaymentPods(List<String> uniqueIds, boolean markDone, Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.error("NO_CONTEXT", "Application context is null", null);
            return;
        }
        final List<String> idsCopy = new ArrayList<>(uniqueIds);
        backgroundExecutor.execute(() -> {
            try {
                final int requestedCount = idsCopy.size();
                final List<String> exportedIds = new ArrayList<>(requestedCount);
                int failedCount = 0;
                int missingCount = 0;

                for (String id : idsCopy) {
                    JSONObject record = PaymentTrackingStore.findRecord(appContext, id);
                    if (record == null) {
                        missingCount++;
                        continue;
                    }
                    List<PaymentTrackingStore.PodItem> validPods = new ArrayList<>();
                    for (PaymentTrackingStore.PodItem pod : PaymentTrackingStore.getPodItemsList(record)) {
                        if (!pod.imagePath.isEmpty() && new File(pod.imagePath).isFile()) {
                            validPods.add(pod);
                        }
                    }
                    if (validPods.isEmpty()) {
                        String fallbackPath = record.optString("imagePath", "").trim();
                        if (!fallbackPath.isEmpty() && new File(fallbackPath).isFile()) {
                            validPods.add(new PaymentTrackingStore.PodItem(
                                record.optString("orderCode", "").trim(),
                                fallbackPath,
                                0L
                            ));
                        }
                    }
                    if (validPods.isEmpty()) {
                        missingCount++;
                        continue;
                    }
                    String fallbackLabel = record.optString("orderCode", "").trim();
                    if (fallbackLabel.isEmpty()) {
                        fallbackLabel = record.optString("phone", "").trim();
                    }
                    try {
                        for (PaymentTrackingStore.PodItem pod : validPods) {
                            String label = !pod.orderCode.isEmpty() ? pod.orderCode : fallbackLabel;
                            PaymentReceiptImageExporter.save(appContext, pod.imagePath, label);
                        }
                        exportedIds.add(id);
                    } catch (Exception exportError) {
                        Log.w("CallLogManagerPlugin", "Batch POD export failed for record " + id, exportError);
                        failedCount++;
                    }
                }

                int markedDoneCount = 0;
                if (markDone && !exportedIds.isEmpty()) {
                    markedDoneCount = PaymentTrackingStore.markDoneBatch(appContext, exportedIds);
                    if (markedDoneCount > 0) {
                        FloatingWindowService.refreshPaymentQueueIfVisible();
                    }
                }

                final Map<String, Object> summary = new HashMap<>(8);
                summary.put("requested", requestedCount);
                summary.put("exported", exportedIds.size());
                summary.put("markedDone", markedDoneCount);
                summary.put("failed", failedCount);
                summary.put("missing", missingCount);
                mainHandler.post(() -> result.success(summary));
            } catch (Exception error) {
                Log.e("CallLogManagerPlugin", "Batch POD export failed unexpectedly", error);
                mainHandler.post(() -> result.error("BATCH_EXPORT_POD_FAILED", error.getMessage(), null));
            }
        });
    }

    private void recapturePaymentOrder(MethodCall call, Result result) {
        final String rawId = call.argument("id");
        final String id = rawId == null ? "" : rawId.trim();
        final Boolean appendPodArg = call.argument("appendPod");
        final boolean appendPod = Boolean.TRUE.equals(appendPodArg);
        if (id.isEmpty()) {
            result.error("INVALID_ARGUMENT", "Thiếu mã khoản cần chụp lại POD", null);
            return;
        }
        final Context appContext = context;
        if (appContext == null) {
            result.success(false);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                final JSONObject record = PaymentTrackingStore.findRecord(appContext, id);
                if (record == null) {
                    mainHandler.post(() -> result.success(false));
                    return;
                }
                final String phone = record.optString("phone", "");
                final String amount = record.optString("amount", "");
                final String message = record.optString("message", "");
                mainHandler.post(() -> {
                    try {
                        Context launcher = activity != null ? activity : appContext;
                        Intent intent = new Intent(launcher, OrderScanCaptureActivity.class);
                        intent.putExtra(OrderScanCaptureActivity.EXTRA_SESSION_ID, id);
                        intent.putExtra(OrderScanCaptureActivity.EXTRA_RECAPTURE_ONLY, !appendPod);
                        intent.putExtra(OrderScanCaptureActivity.EXTRA_APPEND_POD, appendPod);
                        intent.putExtra(OrderScanCaptureActivity.EXTRA_PHONE, phone);
                        intent.putExtra(OrderScanCaptureActivity.EXTRA_AMOUNT, amount);
                        intent.putExtra(OrderScanCaptureActivity.EXTRA_MESSAGE, message);
                        if (activity == null) {
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        }
                        launcher.startActivity(intent);
                        result.success(true);
                    } catch (Exception error) {
                        Log.e("CallLogManagerPlugin", "Không thể mở camera chụp lại POD", error);
                        result.error(
                            "RECAPTURE_ERROR",
                            "Không thể mở camera chụp lại POD: " + error.getMessage(),
                            null
                        );
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> result.error("RECAPTURE_ERROR", e.getMessage(), null));
            }
        });
    }

    private void setPaymentTrackingStatus(MethodCall call, Result result) {
        final String id = call.argument("id");
        final String status = call.argument("status");
        if (id == null || id.isEmpty() || status == null || status.isEmpty()) {
            result.success(false);
            return;
        }
        final Context appContext = context;
        if (appContext == null) {
            result.success(false);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                boolean success = PaymentTrackingStore.setStatus(appContext, id, status);
                if (success) {
                    PaymentTrackingEventBus.notifyRecordsChanged();
                    FloatingWindowService.refreshPaymentQueueIfVisible();
                }
                mainHandler.post(() -> result.success(success));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("SET_STATUS_FAILED", e.getMessage(), null));
            }
        });
    }

    private void reassignPaymentCustomerReply(MethodCall call, Result result) {
        final String fromId = call.argument("fromId");
        final String toId = call.argument("toId");
        if (fromId == null || fromId.trim().isEmpty() || toId == null || toId.trim().isEmpty()) {
            result.success(false);
            return;
        }
        final Context appContext = context;
        if (appContext == null) {
            result.success(false);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                boolean reassigned = PaymentTrackingStore.reassignCustomerReply(appContext, fromId, toId);
                if (reassigned) {
                    FloatingWindowService.refreshPaymentQueueIfVisible();
                }
                mainHandler.post(() -> result.success(reassigned));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("REASSIGN_REPLY_FAILED", e.getMessage(), null));
            }
        });
    }

    private void dismissPaymentBankSuggestion(MethodCall call, Result result) {
        final String id = call.argument("id");
        if (id == null || id.trim().isEmpty()) {
            result.success(false);
            return;
        }
        final Context appContext = context;
        if (appContext == null) {
            result.success(false);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                boolean dismissed = PaymentTrackingStore.dismissBankSuggestion(appContext, id);
                if (dismissed) {
                    FloatingWindowService.refreshPaymentQueueIfVisible();
                }
                mainHandler.post(() -> result.success(dismissed));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("DISMISS_BANK_SUGGESTION_FAILED", e.getMessage(), null));
            }
        });
    }

    private void getBankSmsMatchConfig(Result result) {
        final Context appContext = context;
        if (appContext == null) {
            Map<String, Object> fallback = new HashMap<>(4);
            fallback.put("enabled", false);
            fallback.put("senders", new ArrayList<>(SmsReplyMatcher.DEFAULT_BANK_SENDERS));
            fallback.put("presets", new ArrayList<>(SmsReplyMatcher.DEFAULT_BANK_SENDERS));
            result.success(fallback);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                Map<String, Object> config = PaymentTrackingStore.getBankSmsMatchConfig(appContext);
                mainHandler.post(() -> result.success(config));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("GET_BANK_SMS_CONFIG_FAILED", e.getMessage(), null));
            }
        });
    }

    private void saveBankSmsMatchConfig(MethodCall call, Result result) {
        final Boolean enabledArg = call.argument("enabled");
        final boolean enabled = Boolean.TRUE.equals(enabledArg);
        final Object rawSenders = call.argument("senders");
        final List<String> senders = new ArrayList<>();
        if (rawSenders instanceof List<?>) {
            for (Object item : (List<?>) rawSenders) {
                if (item != null) {
                    senders.add(item.toString());
                }
            }
        }
        final Context appContext = context;
        if (appContext == null) {
            result.success(false);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                boolean saved = PaymentTrackingStore.saveBankSmsMatchConfig(
                    appContext,
                    enabled,
                    rawSenders instanceof List<?> ? senders : null
                );
                mainHandler.post(() -> result.success(saved));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("SAVE_BANK_SMS_CONFIG_FAILED", e.getMessage(), null));
            }
        });
    }

    private void isBankNotificationListenerEnabled(Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.success(false);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                boolean enabled = BankNotificationListenerService.isListenerPermissionGranted(appContext);
                mainHandler.post(() -> result.success(enabled));
            } catch (Exception e) {
                mainHandler.post(() -> result.success(false));
            }
        });
    }

    private void openNotificationListenerSettings(Result result) {
        try {
            Intent intent = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            if (activity != null) {
                activity.startActivity(intent);
            } else if (context != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(intent);
            } else {
                result.success(false);
                return;
            }
            result.success(true);
        } catch (Exception error) {
            Log.e("CallLogManagerPlugin", "Could not open notification listener settings", error);
            result.success(false);
        }
    }

    private void getBankNotifMatchConfig(Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.success(PaymentTrackingStore.getBankNotifMatchConfig(null));
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                Map<String, Object> config = PaymentTrackingStore.getBankNotifMatchConfig(appContext);
                mainHandler.post(() -> result.success(config));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("GET_BANK_NOTIF_CONFIG_FAILED", e.getMessage(), null));
            }
        });
    }

    private void saveBankNotifMatchConfig(MethodCall call, Result result) {
        final Boolean enabledArg = call.argument("enabled");
        final boolean enabled = Boolean.TRUE.equals(enabledArg);
        final Object rawPackages = call.argument("packages");
        final List<String> packages = new ArrayList<>();
        if (rawPackages instanceof List<?>) {
            for (Object item : (List<?>) rawPackages) {
                if (item != null) {
                    packages.add(item.toString());
                }
            }
        }
        final Object rawExtraAccounts = call.argument("extraAccounts");
        final List<String> extraAccounts = new ArrayList<>();
        if (rawExtraAccounts instanceof List<?>) {
            for (Object item : (List<?>) rawExtraAccounts) {
                if (item != null) {
                    extraAccounts.add(item.toString());
                }
            }
        }
        final Context appContext = context;
        if (appContext == null) {
            result.success(false);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                boolean saved = PaymentTrackingStore.saveBankNotifMatchConfig(
                    appContext,
                    enabled,
                    rawPackages instanceof List<?> ? packages : null,
                    rawExtraAccounts instanceof List<?> ? extraAccounts : null
                );
                mainHandler.post(() -> result.success(saved));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("SAVE_BANK_NOTIF_CONFIG_FAILED", e.getMessage(), null));
            }
        });
    }

    private void getUnmatchedBankCredits(Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.success(new ArrayList<Map<String, Object>>());
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                JSONArray array = PaymentTrackingStore.getOpenUnmatchedCredits(appContext);
                List<Map<String, Object>> items = new ArrayList<>(array.length());
                for (int i = 0; i < array.length(); i++) {
                    JSONObject obj = array.optJSONObject(i);
                    if (obj == null) continue;
                    Map<String, Object> map = new HashMap<>();
                    map.put("id", obj.optString("id", ""));
                    map.put("source", obj.optString("source", "notification"));
                    map.put("bankName", obj.optString("bankName", ""));
                    map.put("amountVnd", obj.optLong("amountVnd", 0L));
                    map.put("formattedAmount", obj.optString("formattedAmount", ""));
                    map.put("snippet", obj.optString("snippet", ""));
                    map.put("accountMatched", obj.optBoolean("accountMatched", false));
                    map.put("receivedAt", obj.optLong("receivedAt", 0L));
                    map.put("status", obj.optString("status", "open"));
                    if (obj.has("suggestedKind")) {
                        map.put("suggestedKind", obj.optString("suggestedKind", ""));
                    }
                    if (obj.has("suggestedLabel")) {
                        map.put("suggestedLabel", obj.optString("suggestedLabel", ""));
                    }
                    if (obj.has("suggestedDiffVnd")) {
                        map.put("suggestedDiffVnd", obj.optLong("suggestedDiffVnd", 0L));
                    }
                    JSONArray idsJson = obj.optJSONArray("suggestedRecordIds");
                    if (idsJson != null) {
                        List<String> ids = new ArrayList<>(idsJson.length());
                        for (int j = 0; j < idsJson.length(); j++) {
                            String rid = idsJson.optString(j, "").trim();
                            if (!rid.isEmpty()) ids.add(rid);
                        }
                        map.put("suggestedRecordIds", ids);
                    }
                    items.add(map);
                }
                mainHandler.post(() -> result.success(items));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("GET_UNMATCHED_CREDITS_FAILED", e.getMessage(), null));
            }
        });
    }

    private void linkUnmatchedBankCredit(MethodCall call, Result result) {
        final String creditId = call.argument("creditId");
        final Object rawRecordIds = call.argument("recordIds");
        final Boolean markReceivedArg = call.argument("markReceived");
        final boolean markReceived = markReceivedArg == null || Boolean.TRUE.equals(markReceivedArg);
        final List<String> recordIds = new ArrayList<>();
        if (rawRecordIds instanceof List<?>) {
            for (Object item : (List<?>) rawRecordIds) {
                if (item != null && !item.toString().trim().isEmpty()) {
                    recordIds.add(item.toString().trim());
                }
            }
        }
        final Context appContext = context;
        if (appContext == null || creditId == null || creditId.trim().isEmpty() || recordIds.isEmpty()) {
            result.success(false);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                boolean linked = PaymentTrackingStore.linkUnmatchedCreditToRecords(
                    appContext,
                    creditId.trim(),
                    recordIds,
                    markReceived
                );
                mainHandler.post(() -> result.success(linked));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("LINK_UNMATCHED_CREDIT_FAILED", e.getMessage(), null));
            }
        });
    }

    private void dismissUnmatchedBankCredit(MethodCall call, Result result) {
        final String creditId = call.argument("creditId");
        final Context appContext = context;
        if (appContext == null || creditId == null || creditId.trim().isEmpty()) {
            result.success(false);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                boolean dismissed = PaymentTrackingStore.dismissUnmatchedCredit(appContext, creditId.trim());
                mainHandler.post(() -> result.success(dismissed));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("DISMISS_UNMATCHED_CREDIT_FAILED", e.getMessage(), null));
            }
        });
    }

    private void clearUnmatchedBankCredits(Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.success(0);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                int removed = PaymentTrackingStore.clearOpenUnmatchedCredits(appContext);
                mainHandler.post(() -> result.success(removed));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("CLEAR_UNMATCHED_CREDITS_FAILED", e.getMessage(), null));
            }
        });
    }

    private void retryFailedSmsSession(MethodCall call, Result result) {
        final String id = call.argument("id");
        final Context appContext = context;
        if (appContext == null || id == null || id.trim().isEmpty()) {
            result.error("INVALID_ARGUMENT", "Thiếu mã khoản cần gửi lại SMS.", null);
            return;
        }
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.SEND_SMS)
            != PackageManager.PERMISSION_GRANTED) {
            result.error("SMS_PERMISSION_DENIED", "Chưa cấp quyền gửi SMS.", null);
            return;
        }
        final String cleanId = id.trim();
        backgroundExecutor.execute(() -> {
            try {
                JSONObject record = PaymentTrackingStore.findRecord(appContext, cleanId);
                if (record == null) {
                    mainHandler.post(() -> result.error("NOT_FOUND", "Không tìm thấy khoản cần gửi lại.", null));
                    return;
                }
                if (!"sms".equals(record.optString("channel", ""))) {
                    mainHandler.post(() -> result.error("INVALID_CHANNEL", "Khoản này không phải kênh SMS.", null));
                    return;
                }
                String phone = record.optString("phone", "").trim();
                String message = record.optString("message", "").trim();
                if (phone.isEmpty() || message.isEmpty()) {
                    mainHandler.post(() -> result.error("INVALID_DATA", "Thiếu SĐT hoặc nội dung SMS.", null));
                    return;
                }
                if (!PaymentTrackingStore.prepareRetrySmsSession(appContext, cleanId)) {
                    mainHandler.post(() -> result.success(false));
                    return;
                }

                SmsManager smsManager = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    ? appContext.getSystemService(SmsManager.class)
                    : SmsManager.getDefault();
                if (smsManager == null) {
                    PaymentTrackingStore.setSmsStatus(appContext, cleanId, false);
                    PaymentTrackingEventBus.notifyRecordsChanged();
                    FloatingWindowService.refreshPaymentQueueIfVisible();
                    mainHandler.post(() -> result.error("SMS_MANAGER_UNAVAILABLE", "Không truy cập được SmsManager.", null));
                    return;
                }

                String requestId = UUID.randomUUID().toString();
                Intent sentIntent = new Intent(appContext, SmsSentResultReceiver.class);
                sentIntent.setAction(appContext.getPackageName() + ".SMS_SENT." + requestId);
                sentIntent.putExtra("sessionId", cleanId);
                PendingIntent sentPendingIntent = PendingIntent.getBroadcast(
                    appContext,
                    requestId.hashCode(),
                    sentIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                );

                ArrayList<String> parts = smsManager.divideMessage(message);
                if (parts != null && parts.size() > 1) {
                    ArrayList<PendingIntent> sentIntents = new ArrayList<>(parts.size());
                    sentIntents.add(sentPendingIntent);
                    for (int i = 1; i < parts.size(); i++) {
                        sentIntents.add(null);
                    }
                    smsManager.sendMultipartTextMessage(phone, null, parts, sentIntents, null);
                } else {
                    smsManager.sendTextMessage(phone, null, message, sentPendingIntent, null);
                }
                mainHandler.post(() -> result.success(true));
            } catch (Exception e) {
                PaymentTrackingStore.setSmsStatus(appContext, cleanId, false);
                PaymentTrackingEventBus.notifyRecordsChanged();
                FloatingWindowService.refreshPaymentQueueIfVisible();
                mainHandler.post(() -> result.error("RETRY_SMS_FAILED", e.getMessage(), null));
            }
        });
    }

    private void getFloatingOpacity(Result result) {
        android.content.SharedPreferences prefs = context.getSharedPreferences("floating_window_state", Context.MODE_PRIVATE);
        int bubbleOpacity = prefs.getInt("bubble_opacity", 80);
        int panelOpacity = prefs.getInt("panel_opacity", 95);
        Map<String, Object> map = new HashMap<>();
        map.put("bubbleOpacity", bubbleOpacity);
        map.put("panelOpacity", panelOpacity);
        result.success(map);
    }

    private void setFloatingOpacity(MethodCall call, Result result) {
        android.content.SharedPreferences prefs = context.getSharedPreferences("floating_window_state", Context.MODE_PRIVATE);
        android.content.SharedPreferences.Editor editor = prefs.edit();
        Integer bubbleOpacity = call.argument("bubbleOpacity");
        Integer panelOpacity = call.argument("panelOpacity");

        if (bubbleOpacity != null && bubbleOpacity >= 20 && bubbleOpacity <= 100) {
            editor.putInt("bubble_opacity", bubbleOpacity);
        }
        if (panelOpacity != null && panelOpacity >= 50 && panelOpacity <= 100) {
            editor.putInt("panel_opacity", panelOpacity);
        }
        editor.apply();

        FloatingWindowService.updateOpacityFromPrefs();
        try {
            Intent intent = new Intent(context, FloatingWindowService.class);
            intent.putExtra("action", "refresh_opacity");
            context.startService(intent);
        } catch (Exception ignored) {}

        result.success(true);
    }

    private void getDisplayCallCount(Result result) {
        android.content.SharedPreferences prefs = context.getSharedPreferences("floating_window_state", Context.MODE_PRIVATE);
        int count = prefs.getInt("display_call_count", 4);
        result.success(count);
    }

    private void setDisplayCallCount(MethodCall call, Result result) {
        Integer count = call.argument("count");
        if (count != null && count >= 1 && count <= 10) {
            android.content.SharedPreferences prefs = context.getSharedPreferences("floating_window_state", Context.MODE_PRIVATE);
            prefs.edit().putInt("display_call_count", count).apply();

            // Nếu FloatingWindowService đang chạy, gửi broadcast intent để reload giao diện tức thì
            try {
                Intent intent = new Intent(context, FloatingWindowService.class);
                intent.putExtra("action", "refresh_count");
                context.startService(intent);
            } catch (Exception ignored) {}

            result.success(true);
        } else {
            result.success(false);
        }
    }

    private void getAutoFakeSmsIntent(Result result) {
        android.content.SharedPreferences prefs = context.getSharedPreferences("floating_window_state", Context.MODE_PRIVATE);
        boolean autoFake = prefs.getBoolean("sms_auto_fake_intent", false);
        result.success(autoFake);
    }

    private void setAutoFakeSmsIntent(MethodCall call, Result result) {
        Boolean enabled = call.argument("enabled");
        if (enabled != null) {
            android.content.SharedPreferences prefs = context.getSharedPreferences("floating_window_state", Context.MODE_PRIVATE);
            prefs.edit().putBoolean("sms_auto_fake_intent", enabled).apply();
            result.success(true);
        } else {
            result.success(false);
        }
    }

    private void getSmsLicenseDetails(Result result) {
        final Context appContext = context;
        backgroundExecutor.execute(() -> {
            try {
                org.json.JSONObject details = LicenseManager.getLicenseDetails(appContext);
                final String json = details.toString();
                mainHandler.post(() -> result.success(json));
            } catch (Exception e) {
                mainHandler.post(() -> result.error("LICENSE_ERROR", e.getMessage(), null));
            }
        });
    }

    private void applyServerLicenseToken(MethodCall call, Result result) {
        String token = call.argument("token");
        result.success(LicenseManager.saveServerLicenseToken(context, token));
    }

    private void getDeviceId(Result result) {
        String deviceId = LicenseManager.getDeviceId(context);
        result.success(deviceId);
    }

    private void shareText(MethodCall call, Result result) {
        String text = call.argument("text");
        if (text == null || text.trim().isEmpty()) {
            result.error("INVALID_ARGUMENTS", "Nội dung chia sẻ đang trống.", null);
            return;
        }
        try {
            Intent shareIntent = new Intent(Intent.ACTION_SEND);
            shareIntent.setType("text/plain");
            shareIntent.putExtra(Intent.EXTRA_TEXT, text);
            Intent chooser = Intent.createChooser(shareIntent, "Gửi thông tin đơn qua Telegram");
            if (activity != null) {
                activity.startActivity(chooser);
            } else {
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(chooser);
            }
            result.success(true);
        } catch (Exception e) {
            Log.e("CallLogManagerPlugin", "Could not open text share sheet", e);
            result.error("SHARE_FAILED", "Không mở được ứng dụng chia sẻ.", null);
        }
    }

    private void hasSmsPermission(Result result) {
        boolean smsPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED;
        result.success(smsPermission);
    }

    private void requestSmsPermission(Result result) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
            result.success(true);
            return;
        }
        if (activity == null) {
            result.success(false);
            return;
        }
        if (pendingPermissionResult != null) {
            result.success(false);
            return;
        }
        pendingPermissionResult = result;
        ActivityCompat.requestPermissions(activity, new String[]{
            Manifest.permission.SEND_SMS
        }, PERMISSION_REQUEST_CODE);
    }

    private void hasIncomingSmsPermission(Result result) {
        boolean granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED;
        result.success(granted);
    }

    private void requestIncomingSmsPermission(Result result) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS)
            == PackageManager.PERMISSION_GRANTED) {
            result.success(true);
            return;
        }
        if (activity == null) {
            result.success(false);
            return;
        }
        pendingIncomingSmsPermissionResult = result;
        ActivityCompat.requestPermissions(
            activity,
            new String[]{Manifest.permission.RECEIVE_SMS},
            RECEIVE_SMS_PERMISSION_REQUEST_CODE
        );
    }

    private void hasPermission(Result result) {
        boolean readPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED;
        boolean writePermission = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALL_LOG) == PackageManager.PERMISSION_GRANTED;
        result.success(readPermission && writePermission);
    }

    private void requestPermission(Result result) {
        boolean readPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED;
        boolean writePermission = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALL_LOG) == PackageManager.PERMISSION_GRANTED;

        if (readPermission && writePermission) {
            result.success(true);
            return;
        }

        if (activity == null) {
            result.success(false);
            return;
        }

        if (pendingPermissionResult != null) {
            result.success(false);
            return;
        }
        pendingPermissionResult = result;
        ActivityCompat.requestPermissions(activity, new String[]{
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.WRITE_CALL_LOG
        }, PERMISSION_REQUEST_CODE);
    }

    @Override
    public boolean onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == CALL_REC_PERMISSION_REQUEST_CODE) {
            boolean granted = hasCallRecordingPermissionsInternal();
            if (pendingCallRecPermissionResult != null) {
                pendingCallRecPermissionResult.success(granted);
                pendingCallRecPermissionResult = null;
            }
            return true;
        }
        if (requestCode == SYSTEM_CALL_REC_MEDIA_PERMISSION_REQUEST_CODE) {
            boolean granted = context != null && SystemCallRecordingSync.INSTANCE.hasMediaAudioPermission(context);
            Result permResult = pendingSystemCallRecMediaPermResult;
            pendingSystemCallRecMediaPermResult = null;
            if (granted && context != null) {
                backgroundExecutor.execute(() -> {
                    SystemCallRecordingSync.INSTANCE.syncNow(context, "media_perm");
                    if (permResult != null) {
                        callRecMainHandler.post(() -> permResult.success(true));
                    }
                });
            } else if (permResult != null) {
                permResult.success(false);
            }
            return true;
        }
        if (requestCode == RECEIVE_SMS_PERMISSION_REQUEST_CODE) {
            boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            Result permissionResult = pendingIncomingSmsPermissionResult;
            pendingIncomingSmsPermissionResult = null;
            if (permissionResult != null) permissionResult.success(granted);
            return true;
        }
        if (requestCode == SAVE_PAYMENT_IMAGE_PERMISSION_REQUEST_CODE) {
            boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            Result saveResult = pendingPaymentImagePermissionResult;
            String recordId = pendingPaymentImageRecordId;
            pendingPaymentImagePermissionResult = null;
            pendingPaymentImageRecordId = null;
            if (saveResult != null) {
                if (granted && recordId != null) {
                    savePaymentTrackingImageToGallery(recordId, saveResult);
                } else {
                    saveResult.error("PERMISSION_DENIED", "Chưa được cấp quyền lưu ảnh", null);
                }
            }
            return true;
        }
        if (requestCode == BATCH_EXPORT_PAYMENT_PODS_PERMISSION_REQUEST_CODE) {
            boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            Result batchResult = pendingBatchPodPermissionResult;
            List<String> batchIds = pendingBatchPodIds;
            boolean markDone = pendingBatchPodMarkDone;
            pendingBatchPodPermissionResult = null;
            pendingBatchPodIds = null;
            pendingBatchPodMarkDone = true;
            if (batchResult != null) {
                if (granted && batchIds != null) {
                    executeBatchExportPaymentPods(batchIds, markDone, batchResult);
                } else {
                    batchResult.error("PERMISSION_DENIED", "Chưa được cấp quyền lưu ảnh", null);
                }
            }
            return true;
        }
        if (requestCode == PERMISSION_REQUEST_CODE) {
            boolean allGranted = grantResults.length > 0;
            for (int grantResult : grantResults) {
                if (grantResult != PackageManager.PERMISSION_GRANTED) {
                    allGranted = false;
                    break;
                }
            }
            if (pendingPermissionResult != null) {
                pendingPermissionResult.success(allGranted);
                pendingPermissionResult = null;
            }
            return true;
        }
        return false;
    }

    private void openOverlaySettings(MethodCall call, Result result) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + context.getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(intent);
                result.success(true);
            } else {
                result.success(true);
            }
        } catch (Exception e) {
            Log.e("CallLogManager", "Error opening overlay settings", e);
            result.error("SETTINGS_ERROR", "Failed to open overlay settings: " + e.getMessage(), null);
        }
    }

    private void isIgnoringBatteryOptimizations(Result result) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            android.os.PowerManager pm = (android.os.PowerManager) context.getSystemService(Context.POWER_SERVICE);
            boolean isIgnoring = pm != null && pm.isIgnoringBatteryOptimizations(context.getPackageName());
            result.success(isIgnoring);
        } else {
            result.success(true);
        }
    }

    private void openBatteryOptimizationSettings(Result result) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Intent intent = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(intent);
                result.success(true);
                return;
            }
            result.success(true);
        } catch (Exception e) {
            try {
                Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                intent.setData(Uri.parse("package:" + context.getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(intent);
                result.success(true);
            } catch (Exception ex) {
                result.error("BATTERY_ERROR", ex.getMessage(), null);
            }
        }
    }


    /**
     * Tối ưu hiệu năng: Đọc CallLog trên Background Thread để không làm giật/đơ UI Main Thread.
     * Column indices cached trước vòng lặp, HashMap pre-sized để giảm rehash.
     */
    private void getCallLogs(MethodCall call, Result result) {
        Integer limitArg = call.argument("limit");
        final int maxCount = (limitArg != null && limitArg > 0) ? limitArg : 10;

        backgroundExecutor.execute(() -> {
            try {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
                    mainHandler.post(() -> result.error("PERMISSION_DENIED", "Quyền READ_CALL_LOG chưa được cấp", null));
                    return;
                }

                ContentResolver resolver = context.getContentResolver();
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
                    .appendQueryParameter(CallLog.Calls.LIMIT_PARAM_KEY, String.valueOf(maxCount))
                    .build();

                Cursor cursor;
                try {
                    cursor = resolver.query(limitedUri, projection, null, null, sortOrder);
                } catch (Exception ignored) {
                    cursor = resolver.query(CallLog.Calls.CONTENT_URI, projection, null, null, sortOrder);
                }

                if (cursor != null) {
                    List<Map<String, Object>> callLogs = new ArrayList<>();

                    // Safe column indices lookup
                    final int colId = cursor.getColumnIndex(CallLog.Calls._ID);
                    final int colNumber = cursor.getColumnIndex(CallLog.Calls.NUMBER);
                    final int colName = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME);
                    final int colDuration = cursor.getColumnIndex(CallLog.Calls.DURATION);
                    final int colDate = cursor.getColumnIndex(CallLog.Calls.DATE);
                    final int colType = cursor.getColumnIndex(CallLog.Calls.TYPE);

                    while (cursor.moveToNext() && callLogs.size() < maxCount) {
                        Map<String, Object> callLog = new HashMap<>(8);
                        callLog.put("id", colId != -1 ? cursor.getInt(colId) : 0);
                        callLog.put("number", colNumber != -1 ? cursor.getString(colNumber) : "");
                        callLog.put("name", colName != -1 ? cursor.getString(colName) : "");
                        callLog.put("duration", colDuration != -1 ? cursor.getInt(colDuration) : 0);
                        callLog.put("timestamp", colDate != -1 ? cursor.getLong(colDate) : 0L);
                        callLog.put("callType", colType != -1 ? cursor.getInt(colType) : 1);

                        callLogs.add(callLog);
                    }

                    cursor.close();
                    mainHandler.post(() -> result.success(callLogs));
                } else {
                    mainHandler.post(() -> result.error("QUERY_ERROR", "Failed to query call logs", null));
                }
            } catch (Exception e) {
                Log.e("CallLogManager", "Error getting call logs", e);
                mainHandler.post(() -> result.error("QUERY_ERROR", "Failed to get call logs: " + e.getMessage(), null));
            }
        });
    }

    private void showFloatingWindow(MethodCall call, Result result) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                if (!Settings.canDrawOverlays(context)) {
                    result.error("PERMISSION_DENIED", "SYSTEM_ALERT_WINDOW permission not granted", null);
                    return;
                }
            }

            Intent intent = new Intent(context, FloatingWindowService.class);
            intent.putExtra("action", "show");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
            result.success(true);
        } catch (Exception e) {
            Log.e("CallLogManager", "Error showing floating window", e);
            result.error("FLOATING_WINDOW_ERROR", "Failed to show floating window: " + e.getMessage(), null);
        }
    }

    private void hideFloatingWindow(MethodCall call, Result result) {
        try {
            Intent intent = new Intent(context, FloatingWindowService.class);
            intent.putExtra("action", "hide");
            context.startService(intent);
            result.success(true);
        } catch (Exception e) {
            Log.e("CallLogManager", "Error hiding floating window", e);
            result.error("FLOATING_WINDOW_ERROR", "Failed to hide floating window: " + e.getMessage(), null);
        }
    }

    private void isFloatingWindowVisible(MethodCall call, Result result) {
        try {
            boolean isVisible = FloatingWindowService.isFloatingWindowVisible();
            result.success(isVisible);
        } catch (Exception e) {
            Log.e("CallLogManager", "Error checking floating window visibility", e);
            result.error("FLOATING_WINDOW_ERROR", "Failed to check floating window visibility: " + e.getMessage(), null);
        }
    }

    private boolean hasCallRecordingPermissionsInternal() {
        if (context == null) return false;
        boolean hasPhone = androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.READ_PHONE_STATE
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED;
        boolean hasCallLog = androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.READ_CALL_LOG
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED;
        return hasPhone && hasCallLog;
    }

    private void hasCallRecordingPermissions(Result result) {
        result.success(hasCallRecordingPermissionsInternal());
    }

    private void requestCallRecordingPermissions(Result result) {
        if (context == null) {
            result.success(false);
            return;
        }
        java.util.List<String> missing = new java.util.ArrayList<>();
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.READ_PHONE_STATE)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            missing.add(android.Manifest.permission.READ_PHONE_STATE);
        }
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.READ_CALL_LOG)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            missing.add(android.Manifest.permission.READ_CALL_LOG);
        }

        if (missing.isEmpty()) {
            result.success(true);
            return;
        }
        if (activity == null) {
            result.success(hasCallRecordingPermissionsInternal());
            return;
        }
        if (pendingCallRecPermissionResult != null) {
            result.error("PERMISSION_IN_PROGRESS", "Call recording permission request already in progress", null);
            return;
        }
        pendingCallRecPermissionResult = result;
        androidx.core.app.ActivityCompat.requestPermissions(
                activity,
                missing.toArray(new String[0]),
                CALL_REC_PERMISSION_REQUEST_CODE
        );
    }

    private File getBarcodeHistoryFile(Context appContext) {
        return new File(appContext.getFilesDir(), "barcode_history.json");
    }

    private void loadBarcodeHistoryJson(Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.success(null);
            return;
        }
        backgroundExecutor.execute(() -> {
            String content = null;
            synchronized (barcodeFileLock) {
                File file = getBarcodeHistoryFile(appContext);
                if (file.exists() && file.length() > 0) {
                    try (FileInputStream fis = new FileInputStream(file)) {
                        byte[] bytes = new byte[(int) file.length()];
                        int offset = 0;
                        while (offset < bytes.length) {
                            int read = fis.read(bytes, offset, bytes.length - offset);
                            if (read < 0) break;
                            offset += read;
                        }
                        content = new String(bytes, 0, offset, StandardCharsets.UTF_8);
                    } catch (Exception e) {
                        Log.w("CallLogManagerPlugin", "Lỗi đọc barcode_history.json", e);
                    }
                }
            }
            final String finalContent = content;
            mainHandler.post(() -> result.success(finalContent));
        });
    }

    private void saveBarcodeHistoryJson(MethodCall call, Result result) {
        final Context appContext = context;
        final String json = call.argument("json");
        if (appContext == null || json == null) {
            result.success(false);
            return;
        }
        backgroundExecutor.execute(() -> {
            boolean saved = false;
            synchronized (barcodeFileLock) {
                File target = getBarcodeHistoryFile(appContext);
                File tmp = new File(appContext.getFilesDir(), "barcode_history.json.tmp");
                try (FileOutputStream fos = new FileOutputStream(tmp, false)) {
                    fos.write(json.getBytes(StandardCharsets.UTF_8));
                    fos.getFD().sync();
                    if (tmp.renameTo(target)) {
                        saved = true;
                    } else {
                        try (FileOutputStream fallback = new FileOutputStream(target, false)) {
                            fallback.write(json.getBytes(StandardCharsets.UTF_8));
                            saved = true;
                        }
                    }
                } catch (Exception e) {
                    Log.w("CallLogManagerPlugin", "Lỗi ghi barcode_history.json", e);
                } finally {
                    if (tmp.exists()) tmp.delete();
                }
            }
            final boolean finalSaved = saved;
            mainHandler.post(() -> result.success(finalSaved));
        });
    }

    private void openAppDetailsSettings(Result result) {
        if (context == null) {
            result.success(false);
            return;
        }
        try {
            android.content.Intent intent = new android.content.Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", context.getPackageName(), null)
            );
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            result.success(true);
        } catch (Exception e) {
            result.success(false);
        }
    }

    private void getCallRecordings(Result result) {
        if (context == null) {
            result.success(new java.util.ArrayList<>());
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                java.util.List<java.util.Map<String, Object>> items =
                        CallRecordingStore.INSTANCE.listRecordings(context);
                callRecMainHandler.post(() -> result.success(items));
            } catch (Exception e) {
                callRecMainHandler.post(() -> result.error("LIST_FAILED", e.getMessage(), null));
            }
        });
    }

    private void stopPlaybackIfFileMissing() {
        try {
            java.util.Map<String, Object> state = CallAudioPlayerManager.INSTANCE.getState();
            Object pathObj = state.get("filePath");
            if (pathObj instanceof String) {
                String path = (String) pathObj;
                if (!path.isEmpty() && !new java.io.File(path).exists()) {
                    callRecMainHandler.post(() -> CallAudioPlayerManager.INSTANCE.stop());
                }
            }
        } catch (Exception ignored) {}
    }

    private void deleteCallRecordings(MethodCall call, Result result) {
        if (context == null) {
            result.success(0);
            return;
        }
        java.util.List<String> ids = call.argument("ids");
        if (ids == null || ids.isEmpty()) {
            result.success(0);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                int removed = CallRecordingStore.INSTANCE.deleteByIds(context, ids);
                stopPlaybackIfFileMissing();
                callRecMainHandler.post(() -> result.success(removed));
            } catch (Exception e) {
                callRecMainHandler.post(() -> result.error("DELETE_FAILED", e.getMessage(), null));
            }
        });
    }

    private void deleteCallRecordingsByDate(MethodCall call, Result result) {
        if (context == null) {
            result.success(0);
            return;
        }
        String mode = call.argument("mode");
        Number startNum = call.argument("startMs");
        Number endNum = call.argument("endMs");
        if (mode == null || endNum == null) {
            result.error("INVALID_ARGS", "Missing mode or timestamp bounds", null);
            return;
        }
        long startMs = startNum != null ? startNum.longValue() : 0L;
        long endMs = endNum.longValue();
        backgroundExecutor.execute(() -> {
            try {
                int removed = CallRecordingStore.INSTANCE.deleteByTimeRange(context, mode, startMs, endMs);
                stopPlaybackIfFileMissing();
                callRecMainHandler.post(() -> result.success(removed));
            } catch (Exception e) {
                callRecMainHandler.post(() -> result.error("DELETE_FAILED", e.getMessage(), null));
            }
        });
    }

    private void setCallRecordingPinned(MethodCall call, Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.success(false);
            return;
        }
        final String id = call.argument("id");
        final Boolean isPinned = call.argument("isPinned");
        if (id == null || id.trim().isEmpty() || isPinned == null) {
            result.error("INVALID_ARGS", "Missing id or isPinned", null);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                boolean updated = CallRecordingStore.INSTANCE.setRecordingPinned(
                        appContext,
                        id.trim(),
                        isPinned
                );
                callRecMainHandler.post(() -> result.success(updated));
            } catch (Exception e) {
                callRecMainHandler.post(() -> result.error("PIN_FAILED", e.getMessage(), null));
            }
        });
    }

    private void setCallRecordingNote(MethodCall call, Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.success(false);
            return;
        }
        final String id = call.argument("id");
        final String note = call.argument("note");
        if (id == null || id.trim().isEmpty() || note == null) {
            result.error("INVALID_ARGS", "Missing id or note", null);
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                boolean updated = CallRecordingStore.INSTANCE.setRecordingNote(
                        appContext,
                        id.trim(),
                        note
                );
                callRecMainHandler.post(() -> result.success(updated));
            } catch (Exception e) {
                callRecMainHandler.post(() -> result.error("NOTE_FAILED", e.getMessage(), null));
            }
        });
    }

    private void shareCallRecording(MethodCall call, Result result) {
        if (context == null) {
            result.error("NO_CONTEXT", "Application context is null", null);
            return;
        }
        String filePath = call.argument("filePath");
        String title = call.argument("title");
        if (filePath == null || filePath.trim().isEmpty()) {
            result.error("INVALID_ARGS", "Missing filePath", null);
            return;
        }
        try {
            java.io.File recordingsDir = CallRecordingStore.INSTANCE.getRecordingsDir(context).getCanonicalFile();
            java.io.File canonicalFile = new java.io.File(filePath).getCanonicalFile();
            if (!canonicalFile.getPath().startsWith(recordingsDir.getPath() + java.io.File.separator)
                || !isAllowedAudioFileName(canonicalFile.getName())) {
                result.error("INVALID_PATH", "Đường dẫn hoặc định dạng file ghi âm không hợp lệ", null);
                return;
            }
            if (!canonicalFile.isFile()) {
                result.error("NOT_FOUND", "File ghi âm không tồn tại", null);
                return;
            }
            String authority = context.getPackageName() + ".timemark.fileprovider";
            android.net.Uri uri = androidx.core.content.FileProvider.getUriForFile(context, authority, canonicalFile);
            android.content.Intent sendIntent = new android.content.Intent(android.content.Intent.ACTION_SEND);
            sendIntent.setType(resolveAudioMimeType(canonicalFile.getName()));
            sendIntent.putExtra(android.content.Intent.EXTRA_STREAM, uri);
            if (title != null && !title.trim().isEmpty()) {
                sendIntent.putExtra(android.content.Intent.EXTRA_SUBJECT, title);
                sendIntent.putExtra(android.content.Intent.EXTRA_TEXT, title);
            }
            sendIntent.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            android.content.Intent chooser = android.content.Intent.createChooser(
                    sendIntent,
                    (title != null && !title.trim().isEmpty()) ? title : "Chia sẻ file ghi âm"
            );
            chooser.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            context.startActivity(chooser);
            result.success(true);
        } catch (Exception e) {
            result.error("SHARE_FAILED", e.getMessage(), null);
        }
    }

    private boolean isAllowedAudioFileName(String fileName) {
        if (fileName == null || fileName.isEmpty()) return false;
        String lower = fileName.toLowerCase(java.util.Locale.US);
        return lower.endsWith(".m4a")
            || lower.endsWith(".mp3")
            || lower.endsWith(".aac")
            || lower.endsWith(".amr")
            || lower.endsWith(".3gp")
            || lower.endsWith(".wav")
            || lower.endsWith(".ogg")
            || lower.endsWith(".opus")
            || lower.endsWith(".flac");
    }

    private void getCallRecordingStatus(Result result) {
        Map<String, Object> status = new HashMap<>(4);
        status.put("isRecording", false);
        status.put("autoRecordEnabled", false);
        status.put("mode", "system_sync");
        result.success(status);
    }

    private void playCallRecording(MethodCall call, Result result) {
        String filePath = call.argument("filePath");
        if (filePath == null || filePath.trim().isEmpty()) {
            result.error("INVALID_ARGS", "Missing filePath", null);
            return;
        }
        try {
            result.success(CallAudioPlayerManager.INSTANCE.play(filePath));
        } catch (Exception e) {
            result.error("PLAY_FAILED", e.getMessage(), null);
        }
    }

    private void pauseCallRecording(Result result) {
        try {
            result.success(CallAudioPlayerManager.INSTANCE.pause());
        } catch (Exception e) {
            result.error("PAUSE_FAILED", e.getMessage(), null);
        }
    }

    private void resumeCallRecording(Result result) {
        try {
            result.success(CallAudioPlayerManager.INSTANCE.resume());
        } catch (Exception e) {
            result.error("RESUME_FAILED", e.getMessage(), null);
        }
    }

    private void seekCallRecording(MethodCall call, Result result) {
        Number pos = call.argument("positionMs");
        int posMs = pos != null ? pos.intValue() : 0;
        try {
            result.success(CallAudioPlayerManager.INSTANCE.seekTo(posMs));
        } catch (Exception e) {
            result.error("SEEK_FAILED", e.getMessage(), null);
        }
    }

    private void stopCallRecording(Result result) {
        try {
            result.success(CallAudioPlayerManager.INSTANCE.stop());
        } catch (Exception e) {
            result.error("STOP_FAILED", e.getMessage(), null);
        }
    }

    private void previewScanTone(MethodCall call, Result result) {
        String outcomeName = call.argument("outcome");
        BarcodeScanOutcome outcome;
        try {
            outcome = outcomeName != null
                ? BarcodeScanOutcome.valueOf(outcomeName)
                : BarcodeScanOutcome.NEW_CODE;
        } catch (IllegalArgumentException ignored) {
            outcome = BarcodeScanOutcome.NEW_CODE;
        }
        Number volumeNum = call.argument("volume");
        int volume = volumeNum != null
            ? volumeNum.intValue()
            : AppSettingsStore.getBarcodeSoundVolume(context);

        if (scanSoundPlayer == null) {
            scanSoundPlayer = new BarcodeScanSoundPlayer(context);
            scanSoundPlayer.prepareAsync();
        }
        scanSoundPlayer.play(outcome, volume);
        result.success(true);
    }

    private void getCallRecordingPlaybackState(Result result) {
        try {
            result.success(CallAudioPlayerManager.INSTANCE.getState());
        } catch (Exception e) {
            result.error("STATE_FAILED", e.getMessage(), null);
        }
    }

    private String resolveAudioMimeType(String fileName) {
        String lower = fileName != null ? fileName.toLowerCase(java.util.Locale.US) : "";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".aac")) return "audio/aac";
        if (lower.endsWith(".amr")) return "audio/amr";
        if (lower.endsWith(".wav")) return "audio/wav";
        if (lower.endsWith(".ogg") || lower.endsWith(".opus")) return "audio/ogg";
        if (lower.endsWith(".3gp")) return "audio/3gpp";
        return "audio/mp4";
    }

    private void getCallRecordingDiagnostic(Result result) {
        if (context == null) {
            result.success(new java.util.HashMap<>());
            return;
        }
        java.util.Map<String, Object> out = new java.util.HashMap<>();
        java.util.Map<String, Object> last = CallRecordingStore.INSTANCE.getLastDiagnostic(context);
        if (last != null) {
            out.putAll(last);
        }
        out.put("brand", android.os.Build.BRAND != null ? android.os.Build.BRAND : "");
        out.put("manufacturer", android.os.Build.MANUFACTURER != null ? android.os.Build.MANUFACTURER : "");
        out.put("model", android.os.Build.MODEL != null ? android.os.Build.MODEL : "");
        out.put("sdkInt", android.os.Build.VERSION.SDK_INT);
        android.media.AudioManager am = (android.media.AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            out.put("currentAudioMode", am.getMode());
            out.put("currentSpeakerOn", am.isSpeakerphoneOn());
        }
        result.success(out);
    }

    private void getSystemCallRecSyncStatus(Result result) {
        final Context appContext = context;
        if (appContext == null) {
            result.success(new java.util.HashMap<>());
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                Map<String, Object> status = SystemCallRecordingSync.INSTANCE.getStatus(appContext);
                callRecMainHandler.post(() -> result.success(status));
            } catch (Exception e) {
                callRecMainHandler.post(() -> result.error("SYNC_STATUS_FAILED", e.getMessage(), null));
            }
        });
    }

    private void pickSystemCallRecFolder(Result result) {
        if (activity == null || context == null) {
            result.error("NO_ACTIVITY", "Cần mở màn hình ứng dụng để chọn thư mục", null);
            return;
        }
        if (pendingSystemCallRecFolderResult != null) {
            result.error("IN_PROGRESS", "Đang mở bộ chọn thư mục", null);
            return;
        }
        try {
            Intent intent = SystemCallRecordingSync.INSTANCE.buildPickFolderIntent(context);
            pendingSystemCallRecFolderResult = result;
            activity.startActivityForResult(intent, SYSTEM_CALL_REC_FOLDER_REQUEST_CODE);
        } catch (Exception e) {
            pendingSystemCallRecFolderResult = null;
            result.error("PICKER_ERROR", e.getMessage(), null);
        }
    }

    private void requestSystemCallRecMediaPermission(Result result) {
        if (context == null) {
            result.success(false);
            return;
        }
        if (SystemCallRecordingSync.INSTANCE.hasMediaAudioPermission(context)) {
            backgroundExecutor.execute(() -> {
                SystemCallRecordingSync.INSTANCE.syncNow(context, "media_already_granted");
                callRecMainHandler.post(() -> result.success(true));
            });
            return;
        }
        if (activity == null) {
            result.success(false);
            return;
        }
        if (pendingSystemCallRecMediaPermResult != null) {
            result.error("PERMISSION_IN_PROGRESS", "Permission request already in progress", null);
            return;
        }
        pendingSystemCallRecMediaPermResult = result;
        androidx.core.app.ActivityCompat.requestPermissions(
                activity,
                new String[]{SystemCallRecordingSync.INSTANCE.getRequiredMediaPermission()},
                SYSTEM_CALL_REC_MEDIA_PERMISSION_REQUEST_CODE
        );
    }

    private void syncSystemCallRecordings(Result result) {
        if (context == null) {
            result.success(new java.util.HashMap<>());
            return;
        }
        backgroundExecutor.execute(() -> {
            try {
                Map<String, Object> summary = SystemCallRecordingSync.INSTANCE.syncNow(context, "manual");
                callRecMainHandler.post(() -> result.success(summary));
            } catch (Exception e) {
                callRecMainHandler.post(() -> result.error("SYNC_FAILED", e.getMessage(), null));
            }
        });
    }

    private void clearSystemCallRecFolder(Result result) {
        if (context == null) {
            result.success(new java.util.HashMap<>());
            return;
        }
        result.success(SystemCallRecordingSync.INSTANCE.clearTreeFolder(context));
    }

    @Override
    public void onDetachedFromEngine(FlutterPluginBinding binding) {
        channel.setMethodCallHandler(null);
        if (paymentTrackingEvents != null) paymentTrackingEvents.setStreamHandler(null);
        if (callRecordingEvents != null) callRecordingEvents.setStreamHandler(null);
        PaymentTrackingEventBus.setEventSink(null);
        CallRecordingEventBus.INSTANCE.setEventSink(null);
        try {
            CallAudioPlayerManager.INSTANCE.stop();
        } catch (Exception ignored) {}
        if (scanSoundPlayer != null) {
            scanSoundPlayer.release();
            scanSoundPlayer = null;
        }
        backgroundExecutor.shutdown();
    }
}
