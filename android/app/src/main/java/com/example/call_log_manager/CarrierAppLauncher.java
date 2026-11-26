package com.example.call_log_manager;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Multi-carrier profile config store and app launcher.
 *
 * <p>Persists driver carrier preferences in {@code floating_window_state} SharedPreferences
 * (excluded from cloud auto-backup) and launches the appropriate installed carrier app based on
 * the scanned/selected waybill code prefix, falling back to the primary carrier ({@code "ghn"}).
 */
final class CarrierAppLauncher {
    static final String PREFS_FLOATING = "floating_window_state";
    static final String KEY_CARRIER_PRIMARY_ID = "carrier_primary_id";
    static final String KEY_CARRIER_SECONDARY_IDS = "carrier_secondary_ids";
    static final String KEY_CARRIER_CUSTOM_PACKAGE = "carrier_custom_package";

    private static final Object CONFIG_LOCK = new Object();

    static final class CarrierConfig {
        final String primaryId;
        final Set<String> secondaryIds;
        final String customPackage;

        CarrierConfig(String primaryId, Set<String> secondaryIds, String customPackage) {
            this.primaryId = primaryId;
            this.secondaryIds = secondaryIds;
            this.customPackage = customPackage;
        }
    }

    private CarrierAppLauncher() {}

    /**
     * Pure static waybill carrier detection helper delegating to {@link CarrierProfileMatcher}.
     */
    static String detectCarrierId(
        String orderCode,
        String primaryCarrierId,
        Set<String> secondaryCarrierIds
    ) {
        return CarrierProfileMatcher.detectCarrierId(orderCode, primaryCarrierId, secondaryCarrierIds);
    }

    static CarrierConfig loadConfig(Context context) {
        synchronized (CONFIG_LOCK) {
            if (context == null) {
                return new CarrierConfig(
                    CarrierProfileMatcher.DEFAULT_PRIMARY_CARRIER,
                    new LinkedHashSet<String>(),
                    ""
                );
            }
            SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_FLOATING, Context.MODE_PRIVATE);
            String primaryId = CarrierProfileMatcher.normalizePrimaryCarrierId(
                prefs.getString(KEY_CARRIER_PRIMARY_ID, CarrierProfileMatcher.DEFAULT_PRIMARY_CARRIER)
            );
            String secondaryRaw = prefs.getString(KEY_CARRIER_SECONDARY_IDS, "[]");
            List<String> parsedSecondary = new ArrayList<>();
            if (secondaryRaw != null && !secondaryRaw.trim().isEmpty()) {
                try {
                    JSONArray arr = new JSONArray(secondaryRaw);
                    for (int i = 0; i < arr.length(); i++) {
                        String val = arr.optString(i, "").trim();
                        if (!val.isEmpty()) {
                            parsedSecondary.add(val);
                        }
                    }
                } catch (JSONException ignored) {
                    // Ignore corrupt preference value and fall back to empty secondaries.
                }
            }
            Set<String> secondaryIds = CarrierProfileMatcher.normalizeSecondaryCarrierIds(
                primaryId,
                parsedSecondary
            );
            String customPackage = prefs.getString(KEY_CARRIER_CUSTOM_PACKAGE, "");
            if (customPackage == null) {
                customPackage = "";
            } else {
                customPackage = customPackage.trim();
            }
            if (!customPackage.isEmpty() && !CarrierProfileMatcher.isValidPackageName(customPackage)) {
                customPackage = "";
            }
            return new CarrierConfig(primaryId, secondaryIds, customPackage);
        }
    }

    static boolean saveConfig(
        Context context,
        String rawPrimaryId,
        List<String> rawSecondaryIds,
        String rawCustomPackage
    ) {
        if (context == null) return false;
        String primaryId = CarrierProfileMatcher.normalizePrimaryCarrierId(rawPrimaryId);
        Set<String> secondaryIds = CarrierProfileMatcher.normalizeSecondaryCarrierIds(
            primaryId,
            rawSecondaryIds
        );
        String customPackage = rawCustomPackage == null ? "" : rawCustomPackage.trim();

        boolean customEnabled = CarrierProfileMatcher.CARRIER_CUSTOM.equals(primaryId)
            || secondaryIds.contains(CarrierProfileMatcher.CARRIER_CUSTOM);
        if (!customPackage.isEmpty() && !CarrierProfileMatcher.isValidPackageName(customPackage)) {
            return false;
        }
        if (customEnabled && !CarrierProfileMatcher.isValidPackageName(customPackage)) {
            return false;
        }

        JSONArray secondaryJson = new JSONArray();
        for (String id : secondaryIds) {
            secondaryJson.put(id);
        }

        synchronized (CONFIG_LOCK) {
            SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_FLOATING, Context.MODE_PRIVATE);
            return prefs.edit()
                .putString(KEY_CARRIER_PRIMARY_ID, primaryId)
                .putString(KEY_CARRIER_SECONDARY_IDS, secondaryJson.toString())
                .putString(KEY_CARRIER_CUSTOM_PACKAGE, customPackage)
                .commit();
        }
    }

    static Map<String, Object> getConfigMap(Context context) {
        CarrierConfig config = loadConfig(context);
        PackageManager pm = context != null ? context.getApplicationContext().getPackageManager() : null;

        List<Map<String, Object>> carriers = new ArrayList<>();
        for (CarrierProfileMatcher.CarrierDefinition def : CarrierProfileMatcher.getCarriers()) {
            Map<String, Object> item = new HashMap<>(4);
            item.put("id", def.id);
            item.put("name", def.displayName);
            item.put("installed", isCarrierInstalled(pm, def, config.customPackage));
            carriers.add(item);
        }

        Map<String, Object> result = new HashMap<>(4);
        result.put("primaryId", config.primaryId);
        result.put("secondaryIds", new ArrayList<>(config.secondaryIds));
        result.put("customPackage", config.customPackage);
        result.put("carriers", carriers);
        return result;
    }

    static JSONObject exportForBackup(Context context) throws JSONException {
        CarrierConfig config = loadConfig(context);
        JSONArray secondaryJson = new JSONArray();
        for (String id : config.secondaryIds) {
            secondaryJson.put(id);
        }
        return new JSONObject()
            .put("primaryId", config.primaryId)
            .put("secondaryIds", secondaryJson)
            .put("customPackage", config.customPackage);
    }

    static boolean restoreFromBackup(Context context, JSONObject data) {
        if (context == null || data == null) return false;
        String primaryId = CarrierProfileMatcher.normalizePrimaryCarrierId(
            data.optString("primaryId", CarrierProfileMatcher.DEFAULT_PRIMARY_CARRIER)
        );
        List<String> secondaryIds = new ArrayList<>();
        JSONArray rawSecondary = data.optJSONArray("secondaryIds");
        if (rawSecondary != null) {
            for (int i = 0; i < rawSecondary.length(); i++) {
                String id = rawSecondary.optString(i, "").trim();
                if (!id.isEmpty()) {
                    secondaryIds.add(id);
                }
            }
        }
        String customPackage = data.optString("customPackage", "").trim();
        if (!customPackage.isEmpty() && !CarrierProfileMatcher.isValidPackageName(customPackage)) {
            customPackage = "";
        }
        if (customPackage.isEmpty() && CarrierProfileMatcher.CARRIER_CUSTOM.equals(primaryId)) {
            primaryId = CarrierProfileMatcher.DEFAULT_PRIMARY_CARRIER;
        }
        Set<String> normalizedSecondary = CarrierProfileMatcher.normalizeSecondaryCarrierIds(
            primaryId,
            secondaryIds
        );
        if (customPackage.isEmpty()) {
            normalizedSecondary.remove(CarrierProfileMatcher.CARRIER_CUSTOM);
        }
        return saveConfig(context, primaryId, new ArrayList<>(normalizedSecondary), customPackage);
    }

    static boolean open(Context context, String orderCode) {
        if (context == null) return false;
        String code = orderCode == null ? "" : orderCode.trim();
        if (code.isEmpty()) return false;

        ClipboardManager clipboard =
            (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("Mã vận đơn", code));
        }

        CarrierConfig config = loadConfig(context);
        String targetCarrierId = detectCarrierId(code, config.primaryId, config.secondaryIds);
        CarrierProfileMatcher.CarrierDefinition def = CarrierProfileMatcher.getCarrier(targetCarrierId);
        if (def == null) {
            def = CarrierProfileMatcher.getCarrier(CarrierProfileMatcher.DEFAULT_PRIMARY_CARRIER);
        }
        String carrierName = def != null ? def.shortName : "GHN";

        PackageManager pm = context.getPackageManager();
        Intent launchIntent = resolveLaunchIntent(pm, def, config.customPackage);
        if (launchIntent == null) {
            Toast.makeText(
                context,
                "Đã sao chép mã " + code + ". Chưa tìm thấy app " + carrierName + " trên máy",
                Toast.LENGTH_LONG
            ).show();
            return false;
        }

        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        context.startActivity(launchIntent);
        Toast.makeText(
            context,
            "Đã sao chép mã " + code + " — Đang mở " + carrierName,
            Toast.LENGTH_LONG
        ).show();
        return true;
    }

    private static boolean isCarrierInstalled(
        PackageManager pm,
        CarrierProfileMatcher.CarrierDefinition def,
        String customPackage
    ) {
        return resolveLaunchIntent(pm, def, customPackage) != null;
    }

    private static Intent resolveLaunchIntent(
        PackageManager pm,
        CarrierProfileMatcher.CarrierDefinition def,
        String customPackage
    ) {
        if (pm == null || def == null) return null;
        if (CarrierProfileMatcher.CARRIER_CUSTOM.equals(def.id)) {
            if (!CarrierProfileMatcher.isValidPackageName(customPackage)) {
                return null;
            }
            return pm.getLaunchIntentForPackage(customPackage.trim());
        }
        for (String pkg : def.packages) {
            Intent intent = pm.getLaunchIntentForPackage(pkg);
            if (intent != null) {
                return intent;
            }
        }
        return null;
    }
}
