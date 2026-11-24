package com.example.call_log_manager;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.role.RoleManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.provider.Telephony;
import android.telephony.SmsManager;
import android.text.InputFilter;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Handles SENDTO / VIEW / SEND intents when CallLog is set as default SMS app.
 * Allows drivers (GHN, etc.) to either create a fake SMS in the system Sent folder
 * or send a real SMS. Enforces 10-message free trial and hardware-locked license.
 */
public final class SmsSendToActivity extends Activity {
    private static final String TAG = "SmsSendToActivity";
    private static final String PREFS_NAME = "floating_window_state";
    private static final String KEY_AUTO_FAKE_INTENT = "sms_auto_fake_intent";
    private static final String SMS_ROLE_PREFS = "fake_sms_role";
    private static final String KEY_PREVIOUS_SMS_PACKAGE = "previous_sms_package";
    private static final String KEY_RESTORE_REQUIRED = "restore_required";
    private static final int REQUEST_SMS_ROLE = 9021;
    private static final int MAX_PHONE_LENGTH = 24;
    private static final int MAX_MESSAGE_LENGTH = 1000;
    private static final Pattern DISALLOWED_PHONE_CHARS = Pattern.compile("[^0-9+()\\-\\s.*#]");

    private String pendingPhone = "";
    private String pendingMessage = "";
    private boolean requestedTemporarySmsRole;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);

        String phone = extractPhone(getIntent());
        String message = extractMessage(getIntent());

        boolean isAvailable = LicenseManager.isSmsFeatureAvailable(this);

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        boolean autoFake = prefs.getBoolean(KEY_AUTO_FAKE_INTENT, false);
        boolean untrustedWebIntent = isUntrustedWebIntent(getIntent());

        // Auto-fake is only permitted for trusted native app intents (never BROWSABLE / HTTP referrer)
        if (autoFake && !untrustedWebIntent && isAvailable && !phone.isEmpty() && !message.isEmpty() && isDefaultSmsApp()) {
            requestFakeSms(phone, message, success -> {
                if (success) finishTemporarySmsRole();
                else if (!isFinishing()) showActionDialog(phone, message);
            });
            return;
        }

        // If trial expired and no license, open the upgrade dialog directly
        if (!isAvailable) {
            showUpgradeDialog(phone, message);
            return;
        }

        showActionDialog(phone, message);
    }

    private boolean isUntrustedWebIntent(Intent intent) {
        if (intent == null) return false;
        if (intent.hasCategory(Intent.CATEGORY_BROWSABLE)) return true;
        if (hasHttpScheme(getReferrer())) return true;
        Bundle extras = intent.getExtras();
        if (extras != null) {
            Object rawReferrer = extras.get(Intent.EXTRA_REFERRER);
            if (rawReferrer instanceof Uri && hasHttpScheme((Uri) rawReferrer)) return true;
            if (rawReferrer instanceof String && hasHttpScheme(Uri.parse((String) rawReferrer))) return true;
        }
        String referrerName = intent.getStringExtra(Intent.EXTRA_REFERRER_NAME);
        if (referrerName != null && hasHttpScheme(Uri.parse(referrerName))) return true;
        return false;
    }

    private boolean hasHttpScheme(Uri uri) {
        if (uri == null || uri.getScheme() == null) return false;
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        return "http".equals(scheme) || "https".equals(scheme);
    }

    private String sanitizePhone(String rawPhone) {
        if (rawPhone == null) return "";
        String cleaned = DISALLOWED_PHONE_CHARS.matcher(rawPhone).replaceAll("").trim();
        if (cleaned.length() > MAX_PHONE_LENGTH) {
            cleaned = cleaned.substring(0, MAX_PHONE_LENGTH).trim();
        }
        return cleaned;
    }

    private String sanitizeMessage(String rawMessage) {
        if (rawMessage == null) return "";
        String cleaned = rawMessage.trim();
        if (cleaned.length() > MAX_MESSAGE_LENGTH) {
            cleaned = cleaned.substring(0, MAX_MESSAGE_LENGTH);
        }
        return cleaned;
    }

    private String extractPhone(Intent intent) {
        if (intent == null) return "";
        String phone = "";
        Uri uri = intent.getData();
        if (uri != null) {
            String ssp = uri.getSchemeSpecificPart();
            if (ssp != null) {
                int q = ssp.indexOf('?');
                phone = (q >= 0) ? ssp.substring(0, q) : ssp;
            }
        }
        if (phone == null || phone.isEmpty()) {
            if (intent.hasExtra("address")) {
                phone = intent.getStringExtra("address");
            } else if (intent.hasExtra(Intent.EXTRA_PHONE_NUMBER)) {
                phone = intent.getStringExtra(Intent.EXTRA_PHONE_NUMBER);
            } else if (intent.hasExtra("phone")) {
                phone = intent.getStringExtra("phone");
            } else if (intent.hasExtra("addresses")) {
                String[] addresses = intent.getStringArrayExtra("addresses");
                if (addresses != null && addresses.length > 0) {
                    phone = addresses[0];
                }
            }
        }
        if (phone != null) {
            phone = Uri.decode(phone).trim();
            if (phone.contains(";")) {
                phone = phone.split(";")[0].trim();
            } else if (phone.contains(",")) {
                phone = phone.split(",")[0].trim();
            }
        }
        return sanitizePhone(phone);
    }

    private String extractMessage(Intent intent) {
        if (intent == null) return "";
        String message = "";
        if (intent.hasExtra("sms_body")) {
            message = intent.getStringExtra("sms_body");
        }
        if ((message == null || message.isEmpty()) && intent.hasExtra(Intent.EXTRA_TEXT)) {
            CharSequence cs = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if (cs != null) message = cs.toString();
        }
        if ((message == null || message.isEmpty()) && intent.hasExtra("android.intent.extra.TEXT")) {
            message = intent.getStringExtra("android.intent.extra.TEXT");
        }
        if ((message == null || message.isEmpty()) && intent.getData() != null) {
            try {
                String qb = intent.getData().getQueryParameter("body");
                if (qb != null) message = qb;
            } catch (Exception ignored) {}
        }
        return sanitizeMessage(message);
    }

    private boolean isDefaultSmsApp() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            RoleManager roles = getSystemService(RoleManager.class);
            return roles != null && roles.isRoleHeld(RoleManager.ROLE_SMS);
        }
        return getPackageName().equals(Telephony.Sms.getDefaultSmsPackage(this));
    }

    private void requestSmsRole() {
        String previousPackage = findPreviousSmsPackage();
        getSharedPreferences(SMS_ROLE_PREFS, MODE_PRIVATE).edit()
            .putString(KEY_PREVIOUS_SMS_PACKAGE, previousPackage)
            .putBoolean(KEY_RESTORE_REQUIRED, true)
            .apply();
        requestedTemporarySmsRole = true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            RoleManager roles = getSystemService(RoleManager.class);
            if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_SMS)) {
                startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_SMS), REQUEST_SMS_ROLE);
                return;
            }
        }
        Intent request = new Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT)
            .putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, getPackageName());
        startActivityForResult(request, REQUEST_SMS_ROLE);
    }

    private String findPreviousSmsPackage() {
        String currentDefault = Telephony.Sms.getDefaultSmsPackage(this);
        if (currentDefault != null && !currentDefault.equals(getPackageName())) return currentDefault;
        Intent sendTo = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:"));
        ResolveInfo resolved = getPackageManager().resolveActivity(
            sendTo, PackageManager.MATCH_DEFAULT_ONLY);
        if (resolved != null && resolved.activityInfo != null) {
            String packageName = resolved.activityInfo.packageName;
            if (packageName != null && !packageName.equals(getPackageName())) return packageName;
        }
        return "";
    }

    private void finishTemporarySmsRole() {
        SharedPreferences rolePrefs = getSharedPreferences(SMS_ROLE_PREFS, MODE_PRIVATE);
        if (rolePrefs.getBoolean(KEY_RESTORE_REQUIRED, false) && isDefaultSmsApp()) {
            Intent restore = new Intent(this, FakeSmsRoleActivity.class);
            restore.putExtra(FakeSmsRoleActivity.EXTRA_RESTORE_ONLY, true);
            startActivity(restore);
        } else if (rolePrefs.getBoolean(KEY_RESTORE_REQUIRED, false)) {
            rolePrefs.edit().putBoolean(KEY_RESTORE_REQUIRED, false).apply();
        }
        finish();
    }

    @Override
    public void onBackPressed() {
        finishTemporarySmsRole();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_SMS_ROLE) {
            if (isDefaultSmsApp()) {
                if (!pendingPhone.isEmpty() && !pendingMessage.isEmpty()) {
                    requestFakeSms(pendingPhone, pendingMessage, success -> {
                        if (success || requestedTemporarySmsRole) finishTemporarySmsRole();
                    });
                    return;
                }
                if (requestedTemporarySmsRole) {
                    finishTemporarySmsRole();
                    return;
                }
                Toast.makeText(this, "Đã cấp quyền SMS mặc định.", Toast.LENGTH_SHORT).show();
            } else {
                if (requestedTemporarySmsRole) {
                    getSharedPreferences(SMS_ROLE_PREFS, MODE_PRIVATE).edit()
                        .putBoolean(KEY_RESTORE_REQUIRED, false).apply();
                    requestedTemporarySmsRole = false;
                }
                Toast.makeText(this, "Chưa cấp quyền SMS mặc định cho APP NVPTTT", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private interface FakeSmsCompletion {
        void onComplete(boolean success);
    }

    private void requestFakeSms(String phone, String message, FakeSmsCompletion completion) {
        if (phone == null || phone.isEmpty() || message == null || message.isEmpty()) {
            Toast.makeText(this, "⚠️ Số nhận hoặc nội dung tin nhắn trống", Toast.LENGTH_SHORT).show();
            completion.onComplete(false);
            return;
        }
        if (LicenseManager.isLicenseActive(this)) {
            completion.onComplete(writeFakeSms(phone, message, -1));
            return;
        }

        String requestId = LicenseManager.getTrialRequestId(this, phone, message);
        Toast.makeText(this, "Đang kiểm tra lượt SMS ảo...", Toast.LENGTH_SHORT).show();
        LicenseManager.consumeTrialAsync(this, requestId, result -> {
            if (isFinishing() || isDestroyed()) return;
            if (!result.allowed) {
                Toast.makeText(this, result.message, Toast.LENGTH_LONG).show();
                completion.onComplete(false);
                return;
            }
            boolean created = writeFakeSms(phone, message, result.remaining);
            if (created) LicenseManager.completeTrialRequest(this, requestId);
            completion.onComplete(created);
        });
    }

    private boolean writeFakeSms(String phone, String message, int remainingTrial) {

        try {
            long now = System.currentTimeMillis();
            ContentValues values = new ContentValues();
            values.put(Telephony.Sms.ADDRESS, phone);
            values.put(Telephony.Sms.BODY, message);
            values.put(Telephony.Sms.DATE, now);
            values.put(Telephony.Sms.DATE_SENT, now);
            values.put(Telephony.Sms.READ, 1);
            values.put(Telephony.Sms.SEEN, 1);
            values.put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_SENT); // 2 = Sent
            values.put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_COMPLETE); // 0 = Complete

            Uri insertedUri = getContentResolver().insert(Telephony.Sms.Sent.CONTENT_URI, values);
            if (insertedUri == null) {
                insertedUri = getContentResolver().insert(Uri.parse("content://sms/sent"), values);
            }

            if (insertedUri != null) {
                Toast.makeText(this, remainingTrial >= 0
                    ? "Đã tạo SMS ảo · còn " + remainingTrial + "/10 lượt"
                    : "Đã tạo SMS ảo vào mục Đã gửi thành công!", Toast.LENGTH_LONG).show();
                return true;
            }
            return false;
        } catch (Exception e) {
            Log.e(TAG, "Error writing fake SMS", e);
            Toast.makeText(this, "Lỗi tạo SMS ảo: " + e.getMessage(), Toast.LENGTH_LONG).show();
            return false;
        }
    }

    private void confirmAndSendRealSms(String rawPhone, String rawMessage, Runnable onSent) {
        final String phone = sanitizePhone(rawPhone);
        final String message = sanitizeMessage(rawMessage);
        if (phone.isEmpty() || message.isEmpty()) {
            Toast.makeText(this, "⚠️ Số nhận hoặc nội dung tin nhắn trống", Toast.LENGTH_SHORT).show();
            return;
        }
        int partCount = 1;
        try {
            SmsManager smsManager = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                ? getSystemService(SmsManager.class)
                : SmsManager.getDefault();
            if (smsManager != null) {
                ArrayList<String> parts = smsManager.divideMessage(message);
                if (parts != null && parts.size() > 1) {
                    partCount = parts.size();
                }
            }
        } catch (Exception ignored) {}

        if (partCount >= 2) {
            new AlertDialog.Builder(this)
                .setTitle("⚠️ Cảnh báo cước " + partCount + " SMS")
                .setMessage("Tin nhắn dài (" + message.length() + " ký tự) sẽ bị nhà mạng tính cước "
                    + partCount + " tin SMS viễn thông.\n\nNgười nhận: " + phone
                    + "\n\nBạn có muốn gửi thật qua SIM không?")
                .setPositiveButton("Gửi (" + partCount + " tin)", (d, w) -> {
                    if (sendRealSms(phone, message)) {
                        onSent.run();
                    }
                })
                .setNegativeButton("Hủy", (d, w) -> d.dismiss())
                .show();
        } else if (sendRealSms(phone, message)) {
            onSent.run();
        }
    }

    private boolean sendRealSms(String phone, String message) {
        if (phone == null || phone.isEmpty() || message == null || message.isEmpty()) {
            Toast.makeText(this, "⚠️ Số nhận hoặc nội dung tin nhắn trống", Toast.LENGTH_SHORT).show();
            return false;
        }
        try {
            SmsManager smsManager;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                smsManager = getSystemService(SmsManager.class);
            } else {
                smsManager = SmsManager.getDefault();
            }
            ArrayList<String> parts = smsManager.divideMessage(message);
            if (parts.size() > 1) {
                smsManager.sendMultipartTextMessage(phone, null, parts, null, null);
            } else {
                smsManager.sendTextMessage(phone, null, message, null, null);
            }
            // Save copy into Sent box
            try {
                ContentValues values = new ContentValues();
                values.put(Telephony.Sms.ADDRESS, phone);
                values.put(Telephony.Sms.BODY, message);
                values.put(Telephony.Sms.DATE, System.currentTimeMillis());
                values.put(Telephony.Sms.DATE_SENT, System.currentTimeMillis());
                values.put(Telephony.Sms.READ, 1);
                values.put(Telephony.Sms.SEEN, 1);
                values.put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_SENT);
                getContentResolver().insert(Telephony.Sms.Sent.CONTENT_URI, values);
            } catch (Exception ignored) {}

            Toast.makeText(this, "📤 Đang gửi tin nhắn qua SIM tới " + phone, Toast.LENGTH_SHORT).show();
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Error sending real SMS", e);
            Toast.makeText(this, "Lỗi gửi SMS qua SIM: " + e.getMessage(), Toast.LENGTH_LONG).show();
            return false;
        }
    }

    private void showActionDialog(String initialPhone, String initialMessage) {
        ScrollView scrollView = new ScrollView(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int p = dp(16);
        layout.setPadding(p, p, p, p);
        scrollView.addView(layout);

        // License / Trial status banner
        boolean isLicensed = LicenseManager.isLicenseActive(this);
        int remainingTrial = LicenseManager.getRemainingTrial(this);

        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setPadding(dp(10), dp(6), dp(10), dp(6));
        banner.setBackgroundColor(Color.parseColor(isLicensed ? "#DCFCE7" : "#FEF3C7"));
        LinearLayout.LayoutParams lpBanner = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpBanner.setMargins(0, 0, 0, dp(10));
        banner.setLayoutParams(lpBanner);

        TextView tvStatus = new TextView(this);
        if (isLicensed) {
            tvStatus.setText("🔑 Bản quyền SMS: ĐÃ KÍCH HOẠT");
            tvStatus.setTextColor(Color.parseColor("#15803D"));
        } else {
            tvStatus.setText("⚡ Trải nghiệm: Còn " + remainingTrial + "/10 tin nhắn miễn phí");
            tvStatus.setTextColor(Color.parseColor("#B45309"));
        }
        tvStatus.setTypeface(null, Typeface.BOLD);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        banner.addView(tvStatus);
        layout.addView(banner);

        TextView tvSubtitle = new TextView(this);
        tvSubtitle.setText("Ứng dụng nhận được yêu cầu gửi tin nhắn từ APP.");
        tvSubtitle.setTextColor(Color.parseColor("#4B5563"));
        tvSubtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        layout.addView(tvSubtitle);

        TextView lblPhone = new TextView(this);
        lblPhone.setText("Người nhận:");
        lblPhone.setTypeface(null, Typeface.BOLD);
        lblPhone.setTextColor(Color.parseColor("#1F2937"));
        lblPhone.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        lblPhone.setPadding(0, dp(10), 0, dp(4));
        layout.addView(lblPhone);

        EditText etPhone = new EditText(this);
        etPhone.setText(initialPhone);
        etPhone.setInputType(InputType.TYPE_CLASS_PHONE);
        etPhone.setFilters(new InputFilter[] { new InputFilter.LengthFilter(MAX_PHONE_LENGTH) });
        etPhone.setBackgroundColor(Color.parseColor("#F3F4F6"));
        etPhone.setPadding(dp(10), dp(8), dp(10), dp(8));
        etPhone.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        layout.addView(etPhone);

        TextView lblMessage = new TextView(this);
        lblMessage.setText("Nội dung tin nhắn:");
        lblMessage.setTypeface(null, Typeface.BOLD);
        lblMessage.setTextColor(Color.parseColor("#1F2937"));
        lblMessage.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        lblMessage.setPadding(0, dp(10), 0, dp(4));
        layout.addView(lblMessage);

        EditText etMessage = new EditText(this);
        etMessage.setText(initialMessage);
        etMessage.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        etMessage.setFilters(new InputFilter[] { new InputFilter.LengthFilter(MAX_MESSAGE_LENGTH) });
        etMessage.setMinLines(3);
        etMessage.setMaxLines(6);
        etMessage.setGravity(Gravity.TOP | Gravity.START);
        etMessage.setBackgroundColor(Color.parseColor("#F3F4F6"));
        etMessage.setPadding(dp(10), dp(8), dp(10), dp(8));
        etMessage.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        layout.addView(etMessage);

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        CheckBox cbAuto = new CheckBox(this);
        cbAuto.setText("⚡ Tự động tạo SMS ảo khi mở SMS từ App");
        cbAuto.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        cbAuto.setTextColor(Color.parseColor("#059669"));
        cbAuto.setChecked(prefs.getBoolean(KEY_AUTO_FAKE_INTENT, false));
        cbAuto.setPadding(0, dp(8), 0, dp(8));
        layout.addView(cbAuto);

        // Nút Tạo SMS ảo
        Button btnFake = new Button(this);
        btnFake.setText("✅ TẠO SMS ẢO (VÀO ĐÃ GỬI)");
        btnFake.setBackgroundColor(Color.parseColor("#10B981"));
        btnFake.setTextColor(Color.WHITE);
        btnFake.setTypeface(null, Typeface.BOLD);
        btnFake.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        LinearLayout.LayoutParams lpBtn = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        lpBtn.setMargins(0, dp(6), 0, dp(6));
        btnFake.setLayoutParams(lpBtn);
        layout.addView(btnFake);

        // Nút Gửi thật qua SIM
        Button btnReal = new Button(this);
        btnReal.setText("📤 GỬI THẬT QUA SIM");
        btnReal.setBackgroundColor(Color.parseColor("#2563EB"));
        btnReal.setTextColor(Color.WHITE);
        btnReal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams lpBtn2 = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        lpBtn2.setMargins(0, 0, 0, dp(6));
        btnReal.setLayoutParams(lpBtn2);
        layout.addView(btnReal);

        // Nút Nâng cấp / Kích hoạt (nếu chưa kích hoạt)
        if (!isLicensed) {
            Button btnUpgrade = new Button(this);
            btnUpgrade.setText("⭐ Nâng cấp bản quyền SMS (Mở khóa vĩnh viễn)");
            btnUpgrade.setBackgroundColor(Color.parseColor("#FEF3C7"));
            btnUpgrade.setTextColor(Color.parseColor("#D97706"));
            btnUpgrade.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            LinearLayout.LayoutParams lpUp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
            lpUp.setMargins(0, 0, 0, dp(6));
            btnUpgrade.setLayoutParams(lpUp);
            btnUpgrade.setOnClickListener(v -> showUpgradeDialog(initialPhone, initialMessage));
            layout.addView(btnUpgrade);
        }

        // Nút Đổi lại app SMS mặc định
        Button btnDefault = new Button(this);
        btnDefault.setText("⚙️ Đổi lại ứng dụng SMS mặc định (Google Tin nhắn)");
        btnDefault.setBackgroundColor(Color.parseColor("#E5E7EB"));
        btnDefault.setTextColor(Color.parseColor("#374151"));
        btnDefault.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams lpBtn3 = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
        lpBtn3.setMargins(0, 0, 0, dp(4));
        btnDefault.setLayoutParams(lpBtn3);
        layout.addView(btnDefault);

        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("Xử lý tin nhắn (APP)")
            .setView(scrollView)
            .setNegativeButton("Đóng", (d, w) -> finishTemporarySmsRole())
            .setOnCancelListener(d -> finishTemporarySmsRole())
            .create();

        btnFake.setOnClickListener(v -> {
            String pStr = sanitizePhone(etPhone.getText().toString());
            String mStr = sanitizeMessage(etMessage.getText().toString());
            prefs.edit().putBoolean(KEY_AUTO_FAKE_INTENT, cbAuto.isChecked()).apply();

            if (!LicenseManager.isSmsFeatureAvailable(this)) {
                dialog.dismiss();
                showUpgradeDialog(pStr, mStr);
                return;
            }

            if (!isDefaultSmsApp()) {
                pendingPhone = pStr;
                pendingMessage = mStr;
                dialog.dismiss();
                requestSmsRole();
                return;
            }

            requestFakeSms(pStr, mStr, success -> {
                if (success) {
                    dialog.dismiss();
                    finishTemporarySmsRole();
                }
            });
        });

        btnReal.setOnClickListener(v -> {
            String pStr = etPhone.getText().toString();
            String mStr = etMessage.getText().toString();
            confirmAndSendRealSms(pStr, mStr, () -> {
                dialog.dismiss();
                finishTemporarySmsRole();
            });
        });

        btnDefault.setOnClickListener(v -> {
            startActivity(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
            dialog.dismiss();
            finishTemporarySmsRole();
        });

        dialog.show();
    }

    private void showUpgradeDialog(String fallbackPhone, String fallbackMessage) {
        String deviceId = LicenseManager.getDeviceId(this);

        ScrollView scrollView = new ScrollView(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int p = dp(16);
        layout.setPadding(p, p, p, p);
        scrollView.addView(layout);

        TextView tvHeader = new TextView(this);
        tvHeader.setText("⚠️ Đã hết 10 lượt trải nghiệm miễn phí");
        tvHeader.setTextColor(Color.parseColor("#DC2626"));
        tvHeader.setTypeface(null, Typeface.BOLD);
        tvHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        layout.addView(tvHeader);

        TextView tvDesc = new TextView(this);
        tvDesc.setText("Tính năng tạo SMS ảo đã hết hạn dùng thử trên thiết bị này. Mở ứng dụng để chọn gói và lấy mã đơn chuyển khoản. Sau khi quản lý duyệt, ứng dụng sẽ tự đồng bộ bản quyền.");
        tvDesc.setTextColor(Color.parseColor("#4B5563"));
        tvDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvDesc.setPadding(0, dp(4), 0, dp(12));
        layout.addView(tvDesc);

        // Box Device ID
        LinearLayout devBox = new LinearLayout(this);
        devBox.setOrientation(LinearLayout.VERTICAL);
        devBox.setBackgroundColor(Color.parseColor("#F1F5F9"));
        devBox.setPadding(dp(12), dp(10), dp(12), dp(10));

        TextView lblDev = new TextView(this);
        lblDev.setText("MÃ THIẾT BỊ CỦA BẠN (CỐ ĐỊNH):");
        lblDev.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        lblDev.setTextColor(Color.parseColor("#64748B"));
        lblDev.setTypeface(null, Typeface.BOLD);
        devBox.addView(lblDev);

        TextView tvDev = new TextView(this);
        tvDev.setText(deviceId);
        tvDev.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        tvDev.setTextColor(Color.parseColor("#0F172A"));
        tvDev.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvDev.setPadding(0, dp(2), 0, dp(6));
        devBox.addView(tvDev);

        Button btnCopyDev = new Button(this);
        btnCopyDev.setText("📋 Sao chép mã máy");
        btnCopyDev.setBackgroundColor(Color.parseColor("#CBD5E1"));
        btnCopyDev.setTextColor(Color.parseColor("#1E293B"));
        btnCopyDev.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        btnCopyDev.setOnClickListener(v -> {
            copyToClipboard(deviceId, "Đã sao chép mã thiết bị!");
        });
        devBox.addView(btnCopyDev);
        layout.addView(devBox);

        Button btnOpenApp = new Button(this);
        btnOpenApp.setText("Mở ứng dụng để đăng ký bản quyền");
        btnOpenApp.setBackgroundColor(Color.parseColor("#10B981"));
        btnOpenApp.setTextColor(Color.WHITE);
        btnOpenApp.setTypeface(null, Typeface.BOLD);
        btnOpenApp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams lpOpen = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        lpOpen.setMargins(0, dp(10), 0, dp(12));
        btnOpenApp.setLayoutParams(lpOpen);
        btnOpenApp.setOnClickListener(v -> {
            startActivity(new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            finishTemporarySmsRole();
        });
        layout.addView(btnOpenApp);

        // Emergency fallback: Send real SMS via carrier SIM so driver isn't blocked
        Button btnEmergencyReal = null;
        if (fallbackPhone != null && !fallbackPhone.isEmpty() && fallbackMessage != null && !fallbackMessage.isEmpty()) {
            btnEmergencyReal = new Button(this);
            btnEmergencyReal.setText("📤 Gửi tạm tin thật qua SIM (Không tạo SMS ảo)");
            btnEmergencyReal.setBackgroundColor(Color.parseColor("#2563EB"));
            btnEmergencyReal.setTextColor(Color.WHITE);
            btnEmergencyReal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            LinearLayout.LayoutParams lpEm = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
            lpEm.setMargins(0, 0, 0, dp(6));
            btnEmergencyReal.setLayoutParams(lpEm);
            layout.addView(btnEmergencyReal);
        }

        AlertDialog upgradeDialog = new AlertDialog.Builder(this)
            .setTitle("Bản Quyền Tính Năng SMS Ảo")
            .setView(scrollView)
            .setNegativeButton("Đóng", (d, w) -> finishTemporarySmsRole())
            .setOnCancelListener(d -> finishTemporarySmsRole())
            .create();

        if (btnEmergencyReal != null) {
            btnEmergencyReal.setOnClickListener(v -> {
                confirmAndSendRealSms(fallbackPhone, fallbackMessage, () -> {
                    upgradeDialog.dismiss();
                    finishTemporarySmsRole();
                });
            });
        }

        upgradeDialog.show();
    }

    private void copyToClipboard(String text, String toastMsg) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("license_data", text));
            Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show();
        }
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }
}
