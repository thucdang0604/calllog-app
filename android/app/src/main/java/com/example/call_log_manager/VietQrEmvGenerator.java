package com.example.call_log_manager;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Pattern;

/**
 * Pure-Java NAPAS VietQR / EMVCo Merchant-Presented QR payload builder
 * with CRC-16/CCITT-FALSE checksum generation and verification.
 */
final class VietQrEmvGenerator {
    static final String PAYLOAD_FORMAT_INDICATOR = "01";
    static final String POINT_OF_INITIATION_STATIC = "11";
    static final String POINT_OF_INITIATION_DYNAMIC = "12";
    static final String NAPAS_AID = "A000000727";
    static final String SERVICE_CODE_ACCOUNT_TRANSFER = "QRIBFTTA";
    static final String CURRENCY_VND = "704";
    static final String COUNTRY_VN = "VN";
    static final int MAX_MEMO_LENGTH = 50;
    static final long MAX_AMOUNT_VND = 999_999_999_999L;

    private static final Pattern NON_DIGITS = Pattern.compile("\\D");
    private static final Pattern ACCOUNT_SEPARATORS = Pattern.compile("[\\s\\-]+");
    private static final Pattern VALID_ACCOUNT = Pattern.compile("^[A-Za-z0-9]{1,19}$");
    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final Pattern DISALLOWED_MEMO_CHARS = Pattern.compile("[^A-Za-z0-9 .\\-/_]");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");
    private static final Pattern UPPER_HEX_4 = Pattern.compile("^[0-9A-F]{4}$");

    private VietQrEmvGenerator() {}

    /**
     * Builds an official NAPAS VietQR EMVCo TLV string terminated with tag 63 CRC-16/CCITT-FALSE.
     *
     * @param bankBin       6-digit NAPAS bank BIN (e.g. "970407" for Techcombank)
     * @param accountNumber beneficiary bank account number (sanitized, 1..19 alnum chars)
     * @param amountVnd     exact VND integer amount; {@code > 0} generates Dynamic QR (tag 01="12" + tag 54),
     *                      {@code <= 0} generates Static QR (tag 01="11", tag 54 omitted)
     * @param memo          optional transfer memo (e.g. order code); accent-folded, sanitized, capped <= 50 chars
     * @return EMVCo QR payload string ready for QR matrix encoding
     */
    static String buildPayload(
        String bankBin,
        String accountNumber,
        long amountVnd,
        String memo
    ) {
        String cleanBin = sanitizeBankBin(bankBin);
        if (cleanBin.length() != 6) {
            throw new IllegalArgumentException("Mã BIN ngân hàng phải gồm đúng 6 chữ số.");
        }
        String cleanAccount = sanitizeAccountNumber(accountNumber);
        if (!VALID_ACCOUNT.matcher(cleanAccount).matches()) {
            throw new IllegalArgumentException("Số tài khoản nhận tiền không hợp lệ.");
        }
        if (amountVnd > MAX_AMOUNT_VND) {
            throw new IllegalArgumentException("Số tiền vượt quá giới hạn hỗ trợ của VietQR.");
        }

        boolean isDynamic = amountVnd > 0L;
        String beneficiaryOrg = tlv("00", cleanBin) + tlv("01", cleanAccount);
        String merchantAccountInfo = tlv("00", NAPAS_AID)
            + tlv("01", beneficiaryOrg)
            + tlv("02", SERVICE_CODE_ACCOUNT_TRANSFER);

        StringBuilder payload = new StringBuilder(160);
        payload.append(tlv("00", PAYLOAD_FORMAT_INDICATOR));
        payload.append(tlv("01", isDynamic ? POINT_OF_INITIATION_DYNAMIC : POINT_OF_INITIATION_STATIC));
        payload.append(tlv("38", merchantAccountInfo));
        payload.append(tlv("53", CURRENCY_VND));
        if (isDynamic) {
            payload.append(tlv("54", Long.toString(amountVnd)));
        }
        payload.append(tlv("58", COUNTRY_VN));

        String cleanMemo = sanitizeMemo(memo);
        if (!cleanMemo.isEmpty()) {
            payload.append(tlv("62", tlv("08", cleanMemo)));
        }

        payload.append("6304");
        String crcHex = crc16CcittFalseHex(payload.toString().getBytes(StandardCharsets.UTF_8));
        payload.append(crcHex);
        return payload.toString();
    }

    static String sanitizeBankBin(String bankBin) {
        if (bankBin == null) return "";
        return NON_DIGITS.matcher(bankBin).replaceAll("");
    }

    static String sanitizeAccountNumber(String accountNumber) {
        if (accountNumber == null) return "";
        return ACCOUNT_SEPARATORS.matcher(accountNumber.trim()).replaceAll("");
    }

    /**
     * Builds a standardized, unique VietQR transfer memo for distinguishing orders even when
     * multiple pending transfers share the exact same amount:
     * <ul>
     *   <li>With order code: {@code "{4 last phone digits} - {orderCode} - {HH-mm-ss}"}</li>
     *   <li>Without order code: {@code "{4 last phone digits} - {HH-mm-ss}"}</li>
     * </ul>
     * Preserves both the leading phone digits and trailing {@code HH-mm-ss} timestamp if a long
     * order code must be trimmed to stay within VietQR's {@value #MAX_MEMO_LENGTH}-character limit.
     */
    static String buildTransferMemo(String phone, String orderCode, long timestampMs) {
        return buildTransferMemo(phone, orderCode, timestampMs, TimeZone.getDefault());
    }

    static String buildTransferMemo(
        String phone,
        String orderCode,
        long timestampMs,
        TimeZone timeZone
    ) {
        String phoneDigits = phone == null ? "" : NON_DIGITS.matcher(phone).replaceAll("");
        String last4 = phoneDigits.length() > 4
            ? phoneDigits.substring(phoneDigits.length() - 4)
            : phoneDigits;

        String cleanCode = sanitizeMemo(orderCode);
        cleanCode = trimEdgeSeparators(cleanCode);

        long effectiveTs = timestampMs > 0L ? timestampMs : System.currentTimeMillis();
        SimpleDateFormat timeFormat = new SimpleDateFormat("HH-mm-ss", Locale.ROOT);
        timeFormat.setTimeZone(timeZone != null ? timeZone : TimeZone.getDefault());
        String timeStr = timeFormat.format(new Date(effectiveTs));

        String rawMemo;
        if (!last4.isEmpty() && !cleanCode.isEmpty()) {
            String prefix = last4 + " - ";
            String suffix = " - " + timeStr;
            int maxCodeLen = MAX_MEMO_LENGTH - prefix.length() - suffix.length();
            String fittedCode = cleanCode;
            if (maxCodeLen > 0 && fittedCode.length() > maxCodeLen) {
                // Keep the trailing unique characters of long carrier tracking codes.
                fittedCode = trimEdgeSeparators(
                    fittedCode.substring(fittedCode.length() - maxCodeLen)
                );
            }
            rawMemo = fittedCode.isEmpty()
                ? (last4 + " - " + timeStr)
                : (prefix + fittedCode + suffix);
        } else if (!last4.isEmpty()) {
            rawMemo = last4 + " - " + timeStr;
        } else if (!cleanCode.isEmpty()) {
            String suffix = " - " + timeStr;
            int maxCodeLen = MAX_MEMO_LENGTH - suffix.length();
            String fittedCode = cleanCode;
            if (maxCodeLen > 0 && fittedCode.length() > maxCodeLen) {
                fittedCode = trimEdgeSeparators(
                    fittedCode.substring(fittedCode.length() - maxCodeLen)
                );
            }
            rawMemo = fittedCode.isEmpty() ? timeStr : (fittedCode + suffix);
        } else {
            rawMemo = timeStr;
        }
        return sanitizeMemo(rawMemo);
    }

    private static String trimEdgeSeparators(String input) {
        if (input == null) return "";
        String s = input.trim();
        while (!s.isEmpty() && (s.charAt(0) == '-' || s.charAt(0) == '_' || s.charAt(0) == '/')) {
            s = s.substring(1).trim();
        }
        while (!s.isEmpty()) {
            char last = s.charAt(s.length() - 1);
            if (last == '-' || last == '_' || last == '/') {
                s = s.substring(0, s.length() - 1).trim();
            } else {
                break;
            }
        }
        return s;
    }

    /**
     * Folds Vietnamese diacritics to ASCII, strips unsupported characters,
     * collapses whitespace, and caps length at {@value #MAX_MEMO_LENGTH} characters.
     */
    static String sanitizeMemo(String rawMemo) {
        if (rawMemo == null || rawMemo.trim().isEmpty()) {
            return "";
        }
        String folded = foldVietnamese(rawMemo);
        String cleaned = DISALLOWED_MEMO_CHARS.matcher(folded).replaceAll(" ");
        String collapsed = MULTI_SPACE.matcher(cleaned).replaceAll(" ").trim();
        if (collapsed.length() > MAX_MEMO_LENGTH) {
            collapsed = collapsed.substring(0, MAX_MEMO_LENGTH).trim();
        }
        return collapsed;
    }

    /**
     * Computes CRC-16/CCITT-FALSE (poly=0x1021, init=0xFFFF, refin=false, refout=false, xorOut=0x0000).
     * Standard test vector: ASCII "123456789" -> 0x29B1.
     */
    static int crc16CcittFalse(byte[] data) {
        if (data == null) {
            throw new IllegalArgumentException("CRC input cannot be null");
        }
        int crc = 0xFFFF;
        for (byte b : data) {
            crc ^= ((b & 0xFF) << 8);
            for (int bit = 0; bit < 8; bit++) {
                if ((crc & 0x8000) != 0) {
                    crc = ((crc << 1) ^ 0x1021) & 0xFFFF;
                } else {
                    crc = (crc << 1) & 0xFFFF;
                }
            }
        }
        return crc & 0xFFFF;
    }

    static String crc16CcittFalseHex(byte[] data) {
        return String.format(Locale.ROOT, "%04X", crc16CcittFalse(data));
    }

    /**
     * Verifies that an EMVCo payload ends with "6304" + valid 4-char uppercase hex CRC-16/CCITT-FALSE.
     */
    static boolean verifyCrc(String payload) {
        if (payload == null || payload.length() < 8) {
            return false;
        }
        int len = payload.length();
        if (!payload.regionMatches(len - 8, "6304", 0, 4)) {
            return false;
        }
        String declaredCrc = payload.substring(len - 4);
        if (!UPPER_HEX_4.matcher(declaredCrc).matches()) {
            return false;
        }
        String bodyWithTag63Prefix = payload.substring(0, len - 4);
        String expectedCrc = crc16CcittFalseHex(bodyWithTag63Prefix.getBytes(StandardCharsets.UTF_8));
        return expectedCrc.equals(declaredCrc);
    }

    static String tlv(String tag, String value) {
        if (tag == null || tag.length() != 2) {
            throw new IllegalArgumentException("EMVCo TLV tag must be 2 digits: " + tag);
        }
        String safeValue = value == null ? "" : value;
        byte[] utf8 = safeValue.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > 99) {
            throw new IllegalArgumentException("EMVCo TLV value exceeds 99 bytes for tag " + tag);
        }
        return tag + String.format(Locale.ROOT, "%02d", utf8.length) + safeValue;
    }

    private static String foldVietnamese(String input) {
        String normalized = Normalizer.normalize(input, Normalizer.Form.NFD);
        String stripped = COMBINING_MARKS.matcher(normalized).replaceAll("");
        return stripped.replace('\u0111', 'd').replace('\u0110', 'D');
    }
}
