package com.example.call_log_manager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure-Java carrier catalog, Android package validator, and waybill prefix detector.
 *
 * <p>Kept strictly free of {@code android.*} imports so it can be compiled and tested
 * standalone via {@code javac}/{@code java} as well as used inside Android runtime classes.
 */
final class CarrierProfileMatcher {
    static final String CARRIER_GHN = "ghn";
    static final String CARRIER_SPX = "spx";
    static final String CARRIER_GHTK = "ghtk";
    static final String CARRIER_JT = "jt";
    static final String CARRIER_VTP = "vtp";
    static final String CARRIER_BEST = "best";
    static final String CARRIER_CUSTOM = "custom";
    static final String DEFAULT_PRIMARY_CARRIER = CARRIER_GHN;

    private static final int MAX_PACKAGE_NAME_LENGTH = 150;
    private static final Pattern PACKAGE_NAME_PATTERN = Pattern.compile("^[a-zA-Z0-9._]+$");
    private static final Pattern GHTK_S_PATTERN = Pattern.compile("^S\\d{6,}(?:[.\\-].*)?$");
    private static final Pattern DIGITS_ONLY_PATTERN = Pattern.compile("^\\d+$");

    private static final String[] GHN_PREFIXES = {
        "GY", "GA", "GB", "GC", "GD", "GE", "GF", "GG", "GL"
    };

    static final class CarrierDefinition {
        final String id;
        final String displayName;
        final String shortName;
        final List<String> packages;
        final List<String> prefixes;

        CarrierDefinition(
            String id,
            String displayName,
            String shortName,
            List<String> packages,
            List<String> prefixes
        ) {
            this.id = id;
            this.displayName = displayName;
            this.shortName = shortName;
            this.packages = Collections.unmodifiableList(new ArrayList<>(packages));
            this.prefixes = Collections.unmodifiableList(new ArrayList<>(prefixes));
        }
    }

    private static final List<CarrierDefinition> BUILT_IN_CARRIERS;
    private static final Map<String, CarrierDefinition> CARRIER_BY_ID;

    static {
        List<CarrierDefinition> list = new ArrayList<>();
        list.add(new CarrierDefinition(
            CARRIER_GHN,
            "GHN — Giao Hàng Nhanh",
            "GHN",
            Arrays.asList("com.mpds"),
            Arrays.asList(GHN_PREFIXES)
        ));
        list.add(new CarrierDefinition(
            CARRIER_SPX,
            "SPX Express",
            "SPX Express",
            Arrays.asList("com.shopee.spx.driver", "com.spx.driver", "com.shopee.spx"),
            Arrays.asList("SPXVN", "SPX")
        ));
        list.add(new CarrierDefinition(
            CARRIER_GHTK,
            "GHTK — Giao Hàng Tiết Kiệm",
            "GHTK",
            Arrays.asList("vn.ghtk.driver", "com.giaohangtietkiem.driver", "vn.ghtk.app"),
            Arrays.asList("GHTK", "S1", "S2", "S3", "S4", "S5", "S6", "S7", "S8", "S9")
        ));
        list.add(new CarrierDefinition(
            CARRIER_JT,
            "J&T Express",
            "J&T Express",
            Arrays.asList("com.jtexpress.vn.driver", "com.msd.JTClient", "com.jtexpress.vn"),
            Arrays.asList("JT", "84", "85")
        ));
        list.add(new CarrierDefinition(
            CARRIER_VTP,
            "Viettel Post",
            "Viettel Post",
            Arrays.asList("com.viettel.viettelpost.driver", "com.viettel.VTPStaff", "com.viettel.viettelpost"),
            Arrays.asList("VTP")
        ));
        list.add(new CarrierDefinition(
            CARRIER_BEST,
            "Best Express",
            "Best Express",
            Arrays.asList("com.bestinc.vn.driver", "com.bestinc.vn"),
            Arrays.asList("BEST", "848")
        ));
        list.add(new CarrierDefinition(
            CARRIER_CUSTOM,
            "Hãng khác (Tùy chỉnh)",
            "Hãng tùy chỉnh",
            Collections.<String>emptyList(),
            Collections.<String>emptyList()
        ));
        BUILT_IN_CARRIERS = Collections.unmodifiableList(list);

        Map<String, CarrierDefinition> map = new LinkedHashMap<>();
        for (CarrierDefinition def : BUILT_IN_CARRIERS) {
            map.put(def.id, def);
        }
        CARRIER_BY_ID = Collections.unmodifiableMap(map);
    }

    private CarrierProfileMatcher() {}

    static List<CarrierDefinition> getCarriers() {
        return BUILT_IN_CARRIERS;
    }

    static CarrierDefinition getCarrier(String id) {
        if (id == null) return null;
        return CARRIER_BY_ID.get(id.trim().toLowerCase(Locale.ROOT));
    }

    static boolean isKnownCarrierId(String id) {
        return getCarrier(id) != null;
    }

    static String normalizePrimaryCarrierId(String primaryCarrierId) {
        if (primaryCarrierId == null) return DEFAULT_PRIMARY_CARRIER;
        String normalized = primaryCarrierId.trim().toLowerCase(Locale.ROOT);
        return CARRIER_BY_ID.containsKey(normalized) ? normalized : DEFAULT_PRIMARY_CARRIER;
    }

    static Set<String> normalizeSecondaryCarrierIds(String primaryCarrierId, Iterable<String> rawSecondaryIds) {
        String primary = normalizePrimaryCarrierId(primaryCarrierId);
        Set<String> result = new LinkedHashSet<>();
        if (rawSecondaryIds == null) return result;
        for (String item : rawSecondaryIds) {
            if (item == null) continue;
            String normalized = item.trim().toLowerCase(Locale.ROOT);
            if (!normalized.equals(primary) && CARRIER_BY_ID.containsKey(normalized)) {
                result.add(normalized);
            }
        }
        return result;
    }

    /**
     * Validates an Android package name for the optional {@code custom} carrier profile.
     * Matches {@code ^[a-zA-Z0-9._]+$} and rejects empty, leading/trailing dots, and {@code ..}.
     */
    static boolean isValidPackageName(String packageName) {
        if (packageName == null) return false;
        String trimmed = packageName.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_PACKAGE_NAME_LENGTH) {
            return false;
        }
        if (!PACKAGE_NAME_PATTERN.matcher(trimmed).matches()) {
            return false;
        }
        if (trimmed.startsWith(".") || trimmed.endsWith(".") || trimmed.contains("..")) {
            return false;
        }
        return trimmed.contains(".");
    }

    /**
     * Resolves the target carrier id for an order/waybill code given the driver's enabled carriers.
     *
     * <p>Matching order:
     * <ol>
     *   <li>Explicit alphanumeric prefixes among enabled carriers (primary + secondary):
     *       {@code SPXVN}/{@code SPX}, {@code GHTK}, {@code VTP}, {@code BEST}, {@code JT},
     *       {@code GY}..{@code GL}, and {@code S\d{6,}}.</li>
     *   <li>Numeric prefixes among enabled carriers (digits-only, length &gt;= 10):
     *       {@code 848} (Best Express) before {@code 84}/{@code 85} (J&amp;T Express).</li>
     *   <li>Fallback to {@code primaryCarrierId} (defaulting to {@code "ghn"}).</li>
     * </ol>
     */
    static String detectCarrierId(
        String orderCode,
        String primaryCarrierId,
        Set<String> secondaryCarrierIds
    ) {
        String primary = normalizePrimaryCarrierId(primaryCarrierId);
        if (orderCode == null) return primary;
        String code = orderCode.trim().toUpperCase(Locale.ROOT);
        if (code.isEmpty()) return primary;

        Set<String> enabled = new LinkedHashSet<>();
        enabled.add(primary);
        if (secondaryCarrierIds != null) {
            for (String raw : secondaryCarrierIds) {
                if (raw == null) continue;
                String normalized = raw.trim().toLowerCase(Locale.ROOT);
                if (CARRIER_BY_ID.containsKey(normalized)) {
                    enabled.add(normalized);
                }
            }
        }

        // 1. Explicit alphanumeric prefix matches (only among enabled carriers)
        if (enabled.contains(CARRIER_SPX) && (code.startsWith("SPXVN") || code.startsWith("SPX"))) {
            return CARRIER_SPX;
        }
        if (enabled.contains(CARRIER_GHTK) && code.startsWith("GHTK")) {
            return CARRIER_GHTK;
        }
        if (enabled.contains(CARRIER_VTP) && code.startsWith("VTP")) {
            return CARRIER_VTP;
        }
        if (enabled.contains(CARRIER_BEST) && code.startsWith("BEST")) {
            return CARRIER_BEST;
        }
        if (enabled.contains(CARRIER_JT) && code.startsWith("JT")) {
            return CARRIER_JT;
        }
        if (enabled.contains(CARRIER_GHN) && matchesGhnPrefix(code)) {
            return CARRIER_GHN;
        }
        if (enabled.contains(CARRIER_GHTK) && GHTK_S_PATTERN.matcher(code).matches()) {
            return CARRIER_GHTK;
        }

        // 2. Numeric prefix matches (digits-only, length >= 10; 848 before 84/85)
        if (code.length() >= 10 && DIGITS_ONLY_PATTERN.matcher(code).matches()) {
            if (enabled.contains(CARRIER_BEST) && code.startsWith("848")) {
                return CARRIER_BEST;
            }
            if (enabled.contains(CARRIER_JT) && (code.startsWith("84") || code.startsWith("85"))) {
                return CARRIER_JT;
            }
        }

        // 3. Fallback to primary carrier (default "ghn")
        return primary;
    }

    private static boolean matchesGhnPrefix(String upperCode) {
        if (upperCode.length() < 2) return false;
        for (String prefix : GHN_PREFIXES) {
            if (upperCode.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
