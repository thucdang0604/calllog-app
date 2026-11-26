package com.example.call_log_manager;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Storage & atomic switcher for Route SMS Presets ({@code sms_route_presets} and
 * {@code sms_active_preset_id} inside {@code floating_window_state} SharedPreferences).
 *
 * <p>Guarantees:
 * <ul>
 *   <li>Zero personal bank info hardcoded in starter presets ({@code smsTemplate} is {@code ""}).</li>
 *   <li>Lazy initialization preserves the driver's existing {@code sms_template} and
 *       {@code sms_quick_notes} 100% inside the {@code "default"} preset.</li>
 *   <li>Switching to a route preset whose own {@code smsTemplate} is empty preserves the current
 *       non-empty {@code sms_template} so switching routes never wipes the driver's bank account.</li>
 *   <li>Direct {@code saveSmsTemplate} and {@code saveSmsQuickNotes} calls automatically sync
 *       the active preset so there is zero drift.</li>
 * </ul>
 */
final class SmsRoutePresetStore {
    private static final String TAG = "SmsRoutePresetStore";

    static final String PREFS_FLOATING = "floating_window_state";
    static final String KEY_SMS_TEMPLATE = "sms_template";
    static final String KEY_SMS_QUICK_NOTES = "sms_quick_notes";
    static final String KEY_SMS_ROUTE_PRESETS = "sms_route_presets";
    static final String KEY_SMS_ACTIVE_PRESET_ID = "sms_active_preset_id";

    static final String PRESET_ID_DEFAULT = "default";
    static final String PRESET_ID_APARTMENT = "apartment";
    static final String PRESET_ID_STREET = "street";

    static final int MAX_PRESETS = 5;
    static final int MAX_QUICK_NOTES = 6;
    private static final int MAX_PRESET_NAME_LENGTH = 40;

    static final Object LOCK = new Object();

    private SmsRoutePresetStore() {}

    static final class PresetEntry {
        final String id;
        final String name;
        final String smsTemplate;

        PresetEntry(String id, String name, String smsTemplate) {
            this.id = id != null ? id : "";
            this.name = name != null ? name : "";
            this.smsTemplate = smsTemplate != null ? smsTemplate : "";
        }
    }

    static final class PresetSnapshot {
        final String activeId;
        final List<PresetEntry> presets;

        PresetSnapshot(String activeId, List<PresetEntry> presets) {
            this.activeId = activeId != null ? activeId : PRESET_ID_DEFAULT;
            this.presets = presets != null ? presets : new ArrayList<>();
        }
    }

    static PresetSnapshot getSnapshot(Context context) {
        if (context == null) {
            return new PresetSnapshot(PRESET_ID_DEFAULT, new ArrayList<>());
        }
        synchronized (LOCK) {
            SharedPreferences prefs = getPrefs(context);
            LoadedPresets loaded = loadOrSynthesize(prefs);
            List<PresetEntry> entries = new ArrayList<>(loaded.presets.length());
            for (int i = 0; i < loaded.presets.length(); i++) {
                JSONObject obj = loaded.presets.optJSONObject(i);
                if (obj == null) continue;
                String id = obj.optString("id", "").trim();
                String name = obj.optString("name", "").trim();
                if (id.isEmpty() || name.isEmpty()) continue;
                entries.add(new PresetEntry(id, name, obj.optString("smsTemplate", "")));
            }
            return new PresetSnapshot(loaded.activeId, entries);
        }
    }

    static boolean switchActivePreset(Context context, String presetId) {
        return switchPresetInternal(context, presetId, false) != null;
    }

    static Map<String, Object> getPresetsPayload(Context context) {
        synchronized (LOCK) {
            SharedPreferences prefs = getPrefs(context);
            LoadedPresets loaded = loadOrSynthesize(prefs);
            return buildPayload(loaded.activeId, loaded.presets);
        }
    }

    static boolean savePresets(Context context, List<?> rawPresets, String requestedActiveId) {
        if (context == null || rawPresets == null) return false;
        JSONArray sanitized = sanitizePresetsFromFlutter(rawPresets);
        if (sanitized.length() == 0) return false;

        synchronized (LOCK) {
            SharedPreferences prefs = getPrefs(context);
            String currentActive = prefs.getString(KEY_SMS_ACTIVE_PRESET_ID, PRESET_ID_DEFAULT);
            String targetActive = requestedActiveId != null && !requestedActiveId.trim().isEmpty()
                ? requestedActiveId.trim()
                : currentActive;
            JSONObject activePreset = findPresetById(sanitized, targetActive);
            if (activePreset == null) {
                activePreset = sanitized.optJSONObject(0);
                targetActive = activePreset != null ? activePreset.optString("id", PRESET_ID_DEFAULT) : PRESET_ID_DEFAULT;
            }

            SharedPreferences.Editor editor = prefs.edit()
                .putString(KEY_SMS_ROUTE_PRESETS, sanitized.toString())
                .putString(KEY_SMS_ACTIVE_PRESET_ID, targetActive);

            // Keep active floating window state in sync if the active preset changed or was edited.
            if (activePreset != null) {
                JSONArray activeNotes = activePreset.optJSONArray("quickNotes");
                if (activeNotes != null) {
                    editor.putString(KEY_SMS_QUICK_NOTES, activeNotes.toString());
                }
                String presetTemplate = activePreset.optString("smsTemplate", "");
                if (!presetTemplate.trim().isEmpty()) {
                    editor.putString(KEY_SMS_TEMPLATE, presetTemplate);
                }
            }
            return editor.commit();
        }
    }

    static Map<String, Object> switchPreset(Context context, String presetId) {
        return switchPresetInternal(context, presetId, true);
    }

    private static Map<String, Object> switchPresetInternal(
        Context context,
        String presetId,
        boolean syncCommit
    ) {
        if (context == null || presetId == null || presetId.trim().isEmpty()) {
            return null;
        }
        String targetId = presetId.trim();
        synchronized (LOCK) {
            SharedPreferences prefs = getPrefs(context);
            LoadedPresets loaded = loadOrSynthesize(prefs);
            JSONObject target = findPresetById(loaded.presets, targetId);
            if (target == null) {
                return null;
            }

            String currentTemplate = prefs.getString(KEY_SMS_TEMPLATE, "");
            if (currentTemplate == null) currentTemplate = "";

            String targetTemplate = target.optString("smsTemplate", "");
            // Preserve the driver's existing bank template if the target preset has an empty template.
            String effectiveTemplate = (!targetTemplate.trim().isEmpty() || currentTemplate.trim().isEmpty())
                ? targetTemplate
                : currentTemplate;

            JSONArray targetNotes = sanitizeQuickNotesJsonArray(target.optJSONArray("quickNotes"));

            SharedPreferences.Editor editor = prefs.edit()
                .putString(KEY_SMS_ROUTE_PRESETS, loaded.presets.toString())
                .putString(KEY_SMS_ACTIVE_PRESET_ID, targetId)
                .putString(KEY_SMS_TEMPLATE, effectiveTemplate)
                .putString(KEY_SMS_QUICK_NOTES, targetNotes.toString());
            if (syncCommit) {
                editor.commit();
            } else {
                editor.apply();
            }

            Map<String, Object> payload = buildPayload(targetId, loaded.presets);
            payload.put("smsTemplate", effectiveTemplate);
            payload.put("quickNotes", quickNotesToList(targetNotes));
            return payload;
        }
    }

    /**
     * Synchronizes a direct {@code saveSmsTemplate} update into the active route preset when
     * route presets have already been initialized.
     */
    static void syncActiveTemplate(Context context, String template) {
        if (context == null || template == null) return;
        synchronized (LOCK) {
            SharedPreferences prefs = getPrefs(context);
            String rawPresets = prefs.getString(KEY_SMS_ROUTE_PRESETS, null);
            if (rawPresets == null || rawPresets.trim().isEmpty()) {
                return;
            }
            try {
                JSONArray presets = sanitizePresetsJsonArray(new JSONArray(rawPresets));
                if (presets.length() == 0) return;
                String activeId = resolveActiveId(prefs.getString(KEY_SMS_ACTIVE_PRESET_ID, PRESET_ID_DEFAULT), presets);
                JSONObject active = findPresetById(presets, activeId);
                if (active != null) {
                    active.put("smsTemplate", template);
                    prefs.edit()
                        .putString(KEY_SMS_ROUTE_PRESETS, presets.toString())
                        .putString(KEY_SMS_ACTIVE_PRESET_ID, activeId)
                        .apply();
                }
            } catch (JSONException e) {
                Log.w(TAG, "Failed to sync active preset template", e);
            }
        }
    }

    /**
     * Synchronizes a direct {@code saveSmsQuickNotes} update into the active route preset when
     * route presets have already been initialized.
     */
    static void syncActiveQuickNotes(Context context, JSONArray sanitizedNotes) {
        if (context == null || sanitizedNotes == null) return;
        synchronized (LOCK) {
            SharedPreferences prefs = getPrefs(context);
            String rawPresets = prefs.getString(KEY_SMS_ROUTE_PRESETS, null);
            if (rawPresets == null || rawPresets.trim().isEmpty()) {
                return;
            }
            try {
                JSONArray presets = sanitizePresetsJsonArray(new JSONArray(rawPresets));
                if (presets.length() == 0) return;
                String activeId = resolveActiveId(prefs.getString(KEY_SMS_ACTIVE_PRESET_ID, PRESET_ID_DEFAULT), presets);
                JSONObject active = findPresetById(presets, activeId);
                if (active != null) {
                    active.put("quickNotes", sanitizeQuickNotesJsonArray(sanitizedNotes));
                    prefs.edit()
                        .putString(KEY_SMS_ROUTE_PRESETS, presets.toString())
                        .putString(KEY_SMS_ACTIVE_PRESET_ID, activeId)
                        .apply();
                }
            } catch (JSONException e) {
                Log.w(TAG, "Failed to sync active preset quick notes", e);
            }
        }
    }

    static JSONObject exportForBackup(Context context) throws JSONException {
        synchronized (LOCK) {
            SharedPreferences prefs = getPrefs(context);
            LoadedPresets loaded = loadOrSynthesize(prefs);
            return new JSONObject()
                .put("activeId", loaded.activeId)
                .put("presets", loaded.presets);
        }
    }

    static boolean restoreFromBackup(Context context, JSONObject backupObj) {
        if (context == null || backupObj == null) return false;
        JSONArray rawPresets = backupObj.optJSONArray("presets");
        if (rawPresets == null) return false;
        JSONArray sanitized = sanitizePresetsJsonArray(rawPresets);
        if (sanitized.length() == 0) return false;

        synchronized (LOCK) {
            SharedPreferences prefs = getPrefs(context);
            String requestedActive = backupObj.optString("activeId", PRESET_ID_DEFAULT);
            String activeId = resolveActiveId(requestedActive, sanitized);
            return prefs.edit()
                .putString(KEY_SMS_ROUTE_PRESETS, sanitized.toString())
                .putString(KEY_SMS_ACTIVE_PRESET_ID, activeId)
                .commit();
        }
    }

    // ================= Internal helpers =================

    private static final class LoadedPresets {
        final String activeId;
        final JSONArray presets;

        LoadedPresets(String activeId, JSONArray presets) {
            this.activeId = activeId;
            this.presets = presets;
        }
    }

    private static SharedPreferences getPrefs(Context context) {
        return context.getApplicationContext()
            .getSharedPreferences(PREFS_FLOATING, Context.MODE_PRIVATE);
    }

    private static LoadedPresets loadOrSynthesize(SharedPreferences prefs) {
        String raw = prefs.getString(KEY_SMS_ROUTE_PRESETS, null);
        if (raw != null && !raw.trim().isEmpty()) {
            try {
                JSONArray parsed = sanitizePresetsJsonArray(new JSONArray(raw));
                if (parsed.length() > 0) {
                    String activeId = resolveActiveId(
                        prefs.getString(KEY_SMS_ACTIVE_PRESET_ID, PRESET_ID_DEFAULT),
                        parsed
                    );
                    return new LoadedPresets(activeId, parsed);
                }
            } catch (JSONException e) {
                Log.w(TAG, "Corrupt sms_route_presets; synthesizing starter presets", e);
            }
        }
        JSONArray starter = buildStarterPresets(prefs);
        return new LoadedPresets(PRESET_ID_DEFAULT, starter);
    }

    private static JSONArray buildStarterPresets(SharedPreferences prefs) {
        String existingTemplate = prefs.getString(KEY_SMS_TEMPLATE, "");
        if (existingTemplate == null) existingTemplate = "";

        JSONArray existingNotes = readExistingQuickNotes(prefs);

        JSONArray result = new JSONArray();
        try {
            result.put(new JSONObject()
                .put("id", PRESET_ID_DEFAULT)
                .put("name", "Mặc định")
                .put("smsTemplate", existingTemplate)
                .put("quickNotes", existingNotes));

            JSONArray apartmentNotes = new JSONArray();
            putNote(apartmentNotes, "Gửi sảnh", "gui hang tai sanh chung cu");
            putNote(apartmentNotes, "Gửi bảo vệ", "gui hang tai bao ve toa nha");
            putNote(apartmentNotes, "Gửi tủ đồ", "gui hang vao tu do thong minh");
            putNote(apartmentNotes, "Lên tầng", "em dang len tang giao hang");
            putNote(apartmentNotes, "Hẹn tối", "hen giao lai buoi toi");
            putNote(apartmentNotes, "0đ gửi sảnh", "don 0d em gui tai sanh");
            result.put(new JSONObject()
                .put("id", PRESET_ID_APARTMENT)
                .put("name", "Tuyến Chung cư")
                .put("smsTemplate", "")
                .put("quickNotes", apartmentNotes));

            JSONArray streetNotes = new JSONArray();
            putNote(streetNotes, "Gửi hàng xóm", "gui hang nho nha hang xom");
            putNote(streetNotes, "Treo cổng", "em treo hang tai cong nha");
            putNote(streetNotes, "Gọi lại", "khong lien lac duoc vui long goi lai");
            putNote(streetNotes, "Hẹn chiều", "hen giao lai buoi chieu");
            putNote(streetNotes, "Đổi địa chỉ", "xac nhan doi dia chi giao hang");
            putNote(streetNotes, "0đ treo cổng", "don 0d em treo tai cong");
            result.put(new JSONObject()
                .put("id", PRESET_ID_STREET)
                .put("name", "Tuyến Nhà phố")
                .put("smsTemplate", "")
                .put("quickNotes", streetNotes));
        } catch (JSONException ignored) {
            // Static JSON structure cannot fail.
        }
        return result;
    }

    private static JSONArray readExistingQuickNotes(SharedPreferences prefs) {
        String raw = prefs.getString(KEY_SMS_QUICK_NOTES, null);
        if (raw != null) {
            if (raw.trim().isEmpty()) {
                return new JSONArray();
            }
            try {
                return sanitizeQuickNotesJsonArray(new JSONArray(raw));
            } catch (JSONException ignored) {
                // Fall through to default starter notes if corrupt.
            }
        }
        JSONArray defaults = new JSONArray();
        putNote(defaults, "Bảo vệ", "gui hang tai bao ve");
        putNote(defaults, "Cô nước", "gui hang co ban nuoc");
        putNote(defaults, "Shopee 0đ", "don shopee 0d gui trong thung EMG");
        return defaults;
    }

    private static void putNote(JSONArray target, String label, String content) {
        try {
            target.put(new JSONObject().put("label", label).put("content", content));
        } catch (JSONException ignored) {}
    }

    private static JSONArray sanitizePresetsJsonArray(JSONArray source) {
        JSONArray result = new JSONArray();
        if (source == null) return result;
        Set<String> seenIds = new HashSet<>();
        for (int i = 0; i < source.length() && result.length() < MAX_PRESETS; i++) {
            JSONObject obj = source.optJSONObject(i);
            if (obj == null) continue;
            String id = obj.optString("id", "").trim();
            String name = trimToMax(obj.optString("name", "").trim(), MAX_PRESET_NAME_LENGTH);
            if (id.isEmpty() || name.isEmpty() || !seenIds.add(id)) continue;
            String smsTemplate = obj.optString("smsTemplate", "");
            JSONArray notes = sanitizeQuickNotesJsonArray(obj.optJSONArray("quickNotes"));
            try {
                result.put(new JSONObject()
                    .put("id", id)
                    .put("name", name)
                    .put("smsTemplate", smsTemplate)
                    .put("quickNotes", notes));
            } catch (JSONException ignored) {}
        }
        return result;
    }

    private static JSONArray sanitizePresetsFromFlutter(List<?> rawPresets) {
        JSONArray result = new JSONArray();
        Set<String> seenIds = new HashSet<>();
        for (Object item : rawPresets) {
            if (result.length() >= MAX_PRESETS) break;
            if (!(item instanceof Map)) continue;
            Map<?, ?> map = (Map<?, ?>) item;
            String id = map.get("id") != null ? map.get("id").toString().trim() : "";
            String name = map.get("name") != null
                ? trimToMax(map.get("name").toString().trim(), MAX_PRESET_NAME_LENGTH)
                : "";
            if (id.isEmpty() || name.isEmpty() || !seenIds.add(id)) continue;
            String smsTemplate = map.get("smsTemplate") != null ? map.get("smsTemplate").toString() : "";
            JSONArray notes = sanitizeQuickNotesFromFlutter(map.get("quickNotes"));
            try {
                result.put(new JSONObject()
                    .put("id", id)
                    .put("name", name)
                    .put("smsTemplate", smsTemplate)
                    .put("quickNotes", notes));
            } catch (JSONException ignored) {}
        }
        return result;
    }

    private static JSONArray sanitizeQuickNotesJsonArray(JSONArray rawNotes) {
        JSONArray sanitized = new JSONArray();
        if (rawNotes == null) return sanitized;
        for (int i = 0; i < rawNotes.length() && sanitized.length() < MAX_QUICK_NOTES; i++) {
            Object item = rawNotes.opt(i);
            if (item instanceof JSONObject) {
                JSONObject note = (JSONObject) item;
                String label = note.optString("label", "").trim();
                String content = note.optString("content", "").trim();
                if (!label.isEmpty() || !content.isEmpty()) {
                    putNote(
                        sanitized,
                        label.isEmpty() ? content : label,
                        content.isEmpty() ? label : content
                    );
                }
            } else if (item instanceof String) {
                String text = ((String) item).trim();
                if (!text.isEmpty()) {
                    putNote(sanitized, text, text);
                }
            }
        }
        return sanitized;
    }

    private static JSONArray sanitizeQuickNotesFromFlutter(Object rawNotes) {
        JSONArray sanitized = new JSONArray();
        if (!(rawNotes instanceof List)) return sanitized;
        for (Object item : (List<?>) rawNotes) {
            if (sanitized.length() >= MAX_QUICK_NOTES) break;
            if (item instanceof Map) {
                Map<?, ?> note = (Map<?, ?>) item;
                String label = note.get("label") != null ? note.get("label").toString().trim() : "";
                String content = note.get("content") != null ? note.get("content").toString().trim() : "";
                if (!label.isEmpty() || !content.isEmpty()) {
                    putNote(
                        sanitized,
                        label.isEmpty() ? content : label,
                        content.isEmpty() ? label : content
                    );
                }
            } else if (item instanceof String) {
                String text = ((String) item).trim();
                if (!text.isEmpty()) {
                    putNote(sanitized, text, text);
                }
            }
        }
        return sanitized;
    }

    private static String resolveActiveId(String requested, JSONArray presets) {
        if (requested != null && !requested.trim().isEmpty()) {
            if (findPresetById(presets, requested.trim()) != null) {
                return requested.trim();
            }
        }
        JSONObject first = presets.optJSONObject(0);
        return first != null ? first.optString("id", PRESET_ID_DEFAULT) : PRESET_ID_DEFAULT;
    }

    private static JSONObject findPresetById(JSONArray presets, String id) {
        if (presets == null || id == null) return null;
        for (int i = 0; i < presets.length(); i++) {
            JSONObject item = presets.optJSONObject(i);
            if (item != null && id.equals(item.optString("id", ""))) {
                return item;
            }
        }
        return null;
    }

    private static Map<String, Object> buildPayload(String activeId, JSONArray presets) {
        List<Map<String, Object>> presetList = new ArrayList<>(presets.length());
        for (int i = 0; i < presets.length(); i++) {
            JSONObject obj = presets.optJSONObject(i);
            if (obj == null) continue;
            Map<String, Object> item = new HashMap<>(4);
            item.put("id", obj.optString("id", ""));
            item.put("name", obj.optString("name", ""));
            item.put("smsTemplate", obj.optString("smsTemplate", ""));
            item.put("quickNotes", quickNotesToList(obj.optJSONArray("quickNotes")));
            presetList.add(item);
        }
        Map<String, Object> payload = new HashMap<>(4);
        payload.put("activeId", activeId);
        payload.put("presets", presetList);
        return payload;
    }

    private static List<Map<String, String>> quickNotesToList(JSONArray arr) {
        List<Map<String, String>> list = new ArrayList<>();
        if (arr == null) return list;
        for (int i = 0; i < arr.length() && list.size() < MAX_QUICK_NOTES; i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Map<String, String> item = new HashMap<>(2);
            item.put("label", o.optString("label", ""));
            item.put("content", o.optString("content", ""));
            list.add(item);
        }
        return list;
    }

    private static String trimToMax(String value, int maxLen) {
        if (value == null) return "";
        return value.length() <= maxLen ? value : value.substring(0, maxLen).trim();
    }
}
