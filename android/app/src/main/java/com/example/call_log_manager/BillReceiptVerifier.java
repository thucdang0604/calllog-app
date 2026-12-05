package com.example.call_log_manager;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java 3-factor Vietnamese bank transfer bill verification engine:
 *  1) Amount extraction & matching against pending orders (with orderCode boost)
 *  2) Recipient account number (full or masked trailing >= 4 digits) / accent-folded name match
 *  3) Anti-duplicate SHA-256 bill reuse detection
 */
final class BillReceiptVerifier {
    static final String RECIPIENT_MATCHED = "matched";
    static final String RECIPIENT_MISMATCH = "mismatch";
    static final String RECIPIENT_NOT_CONFIGURED = "not_configured";

    private static final long MIN_BILL_AMOUNT_VND = 1_000L;
    private static final long MAX_BILL_AMOUNT_VND = 999_999_999L;
    private static final int MAX_OCR_SNIPPET_LENGTH = 260;

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final Pattern NON_DIGITS = Pattern.compile("\\D");
    private static final Pattern NON_ALNUM = Pattern.compile("[^A-Z0-9]");
    private static final Pattern NON_LETTERS = Pattern.compile("[^A-Z]");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");
    private static final Pattern INTERNAL_SEP = Pattern.compile("(?<=[A-Z0-9])[-_]+(?=[A-Z0-9])");

    // Noise stripping before amount extraction (horizontal whitespace [ \t] only; never cross newlines)
    private static final Pattern INTL_PHONE_PATTERN =
        Pattern.compile("(?<![A-Za-z0-9])\\+?84(?:[ \\t.\\-]?\\d){8,10}(?![A-Za-z0-9])");
    private static final Pattern LOCAL_PHONE_PATTERN =
        Pattern.compile("(?<![A-Za-z0-9])0(?:[ \\t.\\-]?\\d){8,10}(?![A-Za-z0-9])");
    private static final Pattern ISO_DATE_PATTERN =
        Pattern.compile("(?<!\\d)\\d{4}[/-]\\d{1,2}[/-]\\d{1,2}(?!\\d)");
    private static final Pattern DMY_DATE_PATTERN =
        Pattern.compile("(?<!\\d)\\d{1,2}[/-]\\d{1,2}[/-]\\d{2,4}(?!\\d)");
    private static final Pattern DOTTED_DATE_PATTERN =
        Pattern.compile("(?<!\\d)\\d{1,2}\\.\\d{1,2}\\.\\d{2,4}(?!\\d)");
    private static final Pattern COLON_TIME_PATTERN =
        Pattern.compile("(?<!\\d)\\d{1,2}:\\d{2}(?::\\d{2})?(?!\\d)");
    private static final Pattern H_TIME_PATTERN =
        Pattern.compile("(?<![A-Za-z0-9])\\d{1,2}[hH]\\d{1,2}(?![A-Za-z0-9])");

    // Strip balance and fee clauses without letting their values cross newlines into transfer amounts
    private static final Pattern BALANCE_OR_FEE_CLAUSE_PATTERN = Pattern.compile(
        "(?i)(?:\\bso[ \\t]+du(?:[ \\t]+(?:kha[ \\t]+dung|hien[ \\t]+tai|cuoi[ \\t]+ky|vi|tk|tai[ \\t]+khoan))?"
            + "|\\bbalance(?:[ \\t]+avail(?:able)?)?"
            + "|\\bphi(?:[ \\t]+(?:giao[ \\t]+dich|chuyen(?:[ \\t]+tien)?|dv|dich[ \\t]+vu))?"
            + "|\\bfee)"
            + "[ \\t]*[:=]?[ \\t]*(?:\\r?\\n[ \\t]*)?"
            + "(?:mien[ \\t]+phi(?:[ \\t]*\\(?(?:[ \\t]*[+-]?[ \\t]*\\d[\\d.,Oo]*(?:[ \\t]+\\d{3})*[ \\t]*(?:vnd|d\\b)?)[ \\t]*\\)?)?"
            + "|[+-]?[ \\t]*\\d[\\d.,Oo]*(?:[ \\t]+\\d{3})*[ \\t]*(?:vnd|d\\b)?)"
    );

    // Priority 1: Currency-suffixed grouped amounts (handles 155,000 VND / 155.000 đ / 155,000đ / 155 000 VND / O->0 quirk; horizontal whitespace only)
    private static final Pattern CURRENCY_SUFFIX_GROUPED_PATTERN = Pattern.compile(
        "(?<![A-Za-z0-9])[+-]?[ \\t]*([1-9][0-9Oo]{0,2}(?:[.,][0-9Oo]{3})+(?:[.,]00)?)[ \\t]*(?:vnd|d\\b)"
    );
    private static final Pattern CURRENCY_SUFFIX_SPACED_PATTERN = Pattern.compile(
        "(?<![A-Za-z0-9])[+-]?[ \\t]*([1-9][0-9Oo]{0,2}(?:[ \\t]+[0-9Oo]{3})+)[ \\t]*(?:vnd|d\\b)"
    );

    // Priority 2: Currency-prefixed amounts (e.g. Techcombank "VND 155,000", "VND 155 000", "VND 155000")
    private static final Pattern CURRENCY_PREFIX_PATTERN = Pattern.compile(
        "(?<![A-Za-z0-9])vnd[ \\t]*[:=]?[ \\t]*[+-]?[ \\t]*([1-9][0-9Oo]{0,2}(?:[.,][0-9Oo]{3})+(?:[.,]00)?|[1-9][0-9Oo]{0,2}(?:[ \\t]+[0-9Oo]{3})+|[1-9][0-9]{2,7})(?![A-Za-z0-9])"
    );

    // Priority 3: Currency-suffixed ungrouped 4..8 digits (explicitly excludes >= 9 digit account/ref numbers)
    private static final Pattern CURRENCY_SUFFIX_PLAIN_PATTERN = Pattern.compile(
        "(?<![A-Za-z0-9])[+-]?[ \\t]*([1-9][0-9]{3,7})[ \\t]*(?:vnd|d\\b)"
    );

    // Priority 4: Standalone grouped amounts (155,000 / 155.000 / 1,250,000) without currency unit
    private static final Pattern STANDALONE_GROUPED_PATTERN = Pattern.compile(
        "(?<![A-Za-z0-9.,])[+-]?[ \\t]*([1-9]\\d{0,2}(?:[.,]\\d{3})+)(?:[.,]00)?(?![A-Za-z0-9.,])"
    );

    // Account number detection patterns (horizontal whitespace [ \t] only; never merge across newlines)
    private static final Pattern DIGIT_GROUP_TOKEN_PATTERN =
        Pattern.compile("(?<![A-Za-z0-9])\\d(?:[ \\t.\\-]?\\d){5,22}(?![A-Za-z0-9])");
    private static final Pattern MASKED_ACCOUNT_PATTERN =
        Pattern.compile("(?<![A-Za-z0-9])(\\d{0,8})[ \\t]*(?:[*xX\\u2022\\u25CF\\u00B7][ \\t]*){2,}(\\d{4,12})(?![A-Za-z0-9])");

    private BillReceiptVerifier() {}

    static final class DriverBankInfo {
        final String bankName;
        final String bankBin;
        final String accountNumber;
        final String accountName;
        final List<String> extraAccountNumbers;

        DriverBankInfo(String bankName, String bankBin, String accountNumber, String accountName) {
            this(bankName, bankBin, accountNumber, accountName, null);
        }

        DriverBankInfo(
            String bankName,
            String bankBin,
            String accountNumber,
            String accountName,
            List<String> extraAccountNumbers
        ) {
            this.bankName = bankName == null ? "" : bankName.trim();
            this.bankBin = bankBin == null ? "" : NON_DIGITS.matcher(bankBin).replaceAll("");
            this.accountNumber = accountNumber == null ? "" : NON_DIGITS.matcher(accountNumber).replaceAll("");
            this.accountName = accountName == null ? "" : accountName.trim();
            LinkedHashSet<String> extras = new LinkedHashSet<>();
            if (extraAccountNumbers != null) {
                for (String acct : extraAccountNumbers) {
                    String digits = acct == null ? "" : NON_DIGITS.matcher(acct).replaceAll("");
                    if (digits.length() >= 4 && !digits.equals(this.accountNumber)) {
                        extras.add(digits);
                    }
                }
            }
            this.extraAccountNumbers = Collections.unmodifiableList(new ArrayList<>(extras));
        }

        boolean isConfigured() {
            return !accountNumber.isEmpty() || !extraAccountNumbers.isEmpty() || !accountName.isEmpty();
        }
    }

    static final class PendingOrderCandidate {
        final String id;
        final String orderCode;
        final String phone;
        final long amountVnd;
        final String amountDisplay;
        final String channel;
        final long sentAt;
        final long createdAt;
        final List<String> allOrderCodes;
        final List<String> allTransferMemos;

        PendingOrderCandidate(
            String id,
            String orderCode,
            String phone,
            long amountVnd,
            String amountDisplay,
            String channel,
            long sentAt,
            long createdAt
        ) {
            this(id, orderCode, phone, amountVnd, amountDisplay, channel, sentAt, createdAt, null, null);
        }

        PendingOrderCandidate(
            String id,
            String orderCode,
            String phone,
            long amountVnd,
            String amountDisplay,
            String channel,
            long sentAt,
            long createdAt,
            List<String> extraOrderCodes,
            List<String> transferMemos
        ) {
            this.id = id == null ? "" : id.trim();
            this.orderCode = orderCode == null ? "" : orderCode.trim();
            this.phone = phone == null ? "" : phone.trim();
            this.amountVnd = Math.max(0L, amountVnd);
            this.amountDisplay = amountDisplay == null ? "" : amountDisplay.trim();
            this.channel = channel == null ? "sms" : channel.trim();
            this.sentAt = Math.max(0L, sentAt);
            this.createdAt = Math.max(0L, createdAt);
            LinkedHashSet<String> codes = new LinkedHashSet<>();
            if (!this.orderCode.isEmpty()) codes.add(this.orderCode);
            if (extraOrderCodes != null) {
                for (String c : extraOrderCodes) {
                    if (c != null && !c.trim().isEmpty()) {
                        codes.add(c.trim());
                    }
                }
            }
            this.allOrderCodes = Collections.unmodifiableList(new ArrayList<>(codes));

            LinkedHashSet<String> memos = new LinkedHashSet<>();
            if (transferMemos != null) {
                for (String m : transferMemos) {
                    if (m != null && !m.trim().isEmpty()) {
                        memos.add(m.trim());
                    }
                }
            }
            this.allTransferMemos = Collections.unmodifiableList(new ArrayList<>(memos));
        }

        long effectiveTime() {
            return sentAt > 0L ? sentAt : createdAt;
        }
    }

    static final class DuplicateBillMatch {
        final String recordId;
        final String orderCode;
        final String phone;
        final String amountDisplay;
        final long verifiedAt;

        DuplicateBillMatch(
            String recordId,
            String orderCode,
            String phone,
            String amountDisplay,
            long verifiedAt
        ) {
            this.recordId = recordId == null ? "" : recordId.trim();
            this.orderCode = orderCode == null ? "" : orderCode.trim();
            this.phone = phone == null ? "" : phone.trim();
            this.amountDisplay = amountDisplay == null ? "" : amountDisplay.trim();
            this.verifiedAt = Math.max(0L, verifiedAt);
        }
    }

    static final class VerificationResult {
        final String billSha256;
        final String rawOcrSnippet;
        final List<Long> detectedAmountsVnd;
        final long primaryDetectedAmountVnd;
        final String primaryDetectedAmountFormatted;
        final boolean amountMatched;
        final String matchedOrderId;
        final String matchedOrderCode;
        final String matchedOrderPhone;
        final long matchedOrderAmountVnd;
        final boolean orderCodeMatched;
        final boolean multipleAmountMatches;
        final List<String> matchingOrderIds;
        final String recipientCheckStatus;
        final String recipientMatchDetail;
        final boolean isDuplicateBill;
        final String duplicateRecordId;
        final String duplicateOrderCode;
        final String duplicatePhone;
        final String duplicateAmount;
        final long duplicateVerifiedAt;

        VerificationResult(
            String billSha256,
            String rawOcrSnippet,
            List<Long> detectedAmountsVnd,
            long primaryDetectedAmountVnd,
            boolean amountMatched,
            String matchedOrderId,
            String matchedOrderCode,
            String matchedOrderPhone,
            long matchedOrderAmountVnd,
            boolean orderCodeMatched,
            boolean multipleAmountMatches,
            List<String> matchingOrderIds,
            String recipientCheckStatus,
            String recipientMatchDetail,
            boolean isDuplicateBill,
            String duplicateRecordId,
            String duplicateOrderCode,
            String duplicatePhone,
            String duplicateAmount,
            long duplicateVerifiedAt
        ) {
            this.billSha256 = billSha256 == null ? "" : billSha256.trim().toLowerCase(Locale.ROOT);
            this.rawOcrSnippet = rawOcrSnippet == null ? "" : rawOcrSnippet;
            this.detectedAmountsVnd = Collections.unmodifiableList(new ArrayList<>(detectedAmountsVnd));
            this.primaryDetectedAmountVnd = Math.max(0L, primaryDetectedAmountVnd);
            this.primaryDetectedAmountFormatted = this.primaryDetectedAmountVnd > 0L
                ? SmsReplyMatcher.formatVndDots(this.primaryDetectedAmountVnd)
                : "";
            this.amountMatched = amountMatched;
            this.matchedOrderId = matchedOrderId == null ? "" : matchedOrderId;
            this.matchedOrderCode = matchedOrderCode == null ? "" : matchedOrderCode;
            this.matchedOrderPhone = matchedOrderPhone == null ? "" : matchedOrderPhone;
            this.matchedOrderAmountVnd = Math.max(0L, matchedOrderAmountVnd);
            this.orderCodeMatched = orderCodeMatched;
            this.multipleAmountMatches = multipleAmountMatches;
            this.matchingOrderIds = Collections.unmodifiableList(new ArrayList<>(matchingOrderIds));
            this.recipientCheckStatus = recipientCheckStatus == null ? RECIPIENT_NOT_CONFIGURED : recipientCheckStatus;
            this.recipientMatchDetail = recipientMatchDetail == null ? "" : recipientMatchDetail;
            this.isDuplicateBill = isDuplicateBill;
            this.duplicateRecordId = duplicateRecordId == null ? "" : duplicateRecordId;
            this.duplicateOrderCode = duplicateOrderCode == null ? "" : duplicateOrderCode;
            this.duplicatePhone = duplicatePhone == null ? "" : duplicatePhone;
            this.duplicateAmount = duplicateAmount == null ? "" : duplicateAmount;
            this.duplicateVerifiedAt = Math.max(0L, duplicateVerifiedAt);
        }

        Map<String, Object> toMap() {
            Map<String, Object> map = new HashMap<>();
            map.put("billSha256", billSha256);
            map.put("rawOcrSnippet", rawOcrSnippet);
            map.put("detectedAmountsVnd", new ArrayList<>(detectedAmountsVnd));
            map.put("primaryDetectedAmountVnd", primaryDetectedAmountVnd);
            map.put("primaryDetectedAmountFormatted", primaryDetectedAmountFormatted);
            map.put("amountMatched", amountMatched);
            map.put("matchedOrderId", matchedOrderId);
            map.put("matchedOrderCode", matchedOrderCode);
            map.put("matchedOrderPhone", matchedOrderPhone);
            map.put("matchedOrderAmountVnd", matchedOrderAmountVnd);
            map.put("orderCodeMatched", orderCodeMatched);
            map.put("multipleAmountMatches", multipleAmountMatches);
            map.put("matchingOrderIds", new ArrayList<>(matchingOrderIds));
            map.put("recipientCheckStatus", recipientCheckStatus);
            map.put("recipientMatchDetail", recipientMatchDetail);
            map.put("isDuplicateBill", isDuplicateBill);
            map.put("duplicateRecordId", duplicateRecordId);
            map.put("duplicateOrderCode", duplicateOrderCode);
            map.put("duplicatePhone", duplicatePhone);
            map.put("duplicateAmount", duplicateAmount);
            map.put("duplicateVerifiedAt", duplicateVerifiedAt);
            return map;
        }
    }

    static VerificationResult verifyBillText(
        String ocrText,
        String billSha256,
        DriverBankInfo driverAccount,
        List<PendingOrderCandidate> pendingOrders,
        DuplicateBillMatch existingBillMatch
    ) {
        String safeOcr = ocrText == null ? "" : ocrText;
        String snippet = buildOcrSnippet(safeOcr);

        // Factor 1: Extract VND amounts & match against pending orders (boosting exact orderCode match)
        List<Long> detectedAmounts = extractVndAmountsFromBillText(safeOcr);
        long primaryDetectedAmount = detectedAmounts.isEmpty() ? 0L : detectedAmounts.get(0);

        List<PendingOrderCandidate> validPending = new ArrayList<>();
        if (pendingOrders != null) {
            for (PendingOrderCandidate candidate : pendingOrders) {
                if (candidate != null && !candidate.id.isEmpty() && candidate.amountVnd > 0L) {
                    validPending.add(candidate);
                }
            }
        }

        List<PendingOrderCandidate> amountMatches = new ArrayList<>();
        Set<Long> detectedSet = new HashSet<>(detectedAmounts);
        for (PendingOrderCandidate candidate : validPending) {
            if (detectedSet.contains(candidate.amountVnd)) {
                amountMatches.add(candidate);
            }
        }

        boolean amountMatched = false;
        boolean orderCodeMatched = false;
        boolean multipleAmountMatches = false;
        PendingOrderCandidate selectedMatch = null;
        List<String> matchingIds = new ArrayList<>();

        if (!amountMatches.isEmpty()) {
            amountMatched = true;
            for (PendingOrderCandidate match : amountMatches) {
                matchingIds.add(match.id);
            }

            // Priority 1: Exact orderCode (across all multi-POD codes) or transferMemo + exact amount match
            List<PendingOrderCandidate> codeAndAmountMatches = new ArrayList<>();
            for (PendingOrderCandidate match : amountMatches) {
                if (matchesCandidateCodeOrMemo(safeOcr, match)) {
                    codeAndAmountMatches.add(match);
                }
            }

            if (!codeAndAmountMatches.isEmpty()) {
                orderCodeMatched = true;
                selectedMatch = pickBestByAmountPriorityThenRecency(codeAndAmountMatches, detectedAmounts);
                multipleAmountMatches = codeAndAmountMatches.size() > 1;
            } else {
                selectedMatch = pickBestByAmountPriorityThenRecency(amountMatches, detectedAmounts);
                // Check how many pending orders share the chosen amount
                int sameAmountCount = 0;
                for (PendingOrderCandidate match : amountMatches) {
                    if (selectedMatch != null && match.amountVnd == selectedMatch.amountVnd) {
                        sameAmountCount++;
                    }
                }
                multipleAmountMatches = sameAmountCount > 1;
            }

            if (selectedMatch != null) {
                primaryDetectedAmount = selectedMatch.amountVnd;
            }
        } else {
            // Even when amount didn't match, check if an exact orderCode or transferMemo appears so driver can catch short-payment!
            List<PendingOrderCandidate> codeOnlyMatches = new ArrayList<>();
            for (PendingOrderCandidate candidate : validPending) {
                if (matchesCandidateCodeOrMemo(safeOcr, candidate)) {
                    codeOnlyMatches.add(candidate);
                }
            }
            if (codeOnlyMatches.size() == 1) {
                selectedMatch = codeOnlyMatches.get(0);
                orderCodeMatched = true;
            }
        }

        // Factor 2: Recipient account number (full or masked trailing >= 4 digits) / accent-folded name
        RecipientCheck recipientCheck = checkRecipient(safeOcr, driverAccount);

        // Factor 3: Anti-duplicate SHA-256 check
        boolean isDuplicate = existingBillMatch != null;

        return new VerificationResult(
            billSha256,
            snippet,
            detectedAmounts,
            primaryDetectedAmount,
            amountMatched,
            selectedMatch == null ? "" : selectedMatch.id,
            selectedMatch == null ? "" : selectedMatch.orderCode,
            selectedMatch == null ? "" : selectedMatch.phone,
            selectedMatch == null ? 0L : selectedMatch.amountVnd,
            orderCodeMatched,
            multipleAmountMatches,
            matchingIds,
            recipientCheck.status,
            recipientCheck.detail,
            isDuplicate,
            isDuplicate ? existingBillMatch.recordId : "",
            isDuplicate ? existingBillMatch.orderCode : "",
            isDuplicate ? existingBillMatch.phone : "",
            isDuplicate ? existingBillMatch.amountDisplay : "",
            isDuplicate ? existingBillMatch.verifiedAt : 0L
        );
    }

    /**
     * Extracts plausible VND transfer amounts from OCR text in confidence priority order.
     */
    static List<Long> extractVndAmountsFromBillText(String ocrText) {
        if (ocrText == null || ocrText.trim().isEmpty()) {
            return Collections.emptyList();
        }
        String prepared = prepareTextForAmountExtraction(ocrText);
        Set<Long> ordered = new LinkedHashSet<>();

        // Priority 1a: Currency-suffixed grouped amounts (155,000 VND / 155.000 đ / 155,000đ)
        collectMatches(prepared, CURRENCY_SUFFIX_GROUPED_PATTERN, true, ordered);
        // Priority 1b: Currency-suffixed space-grouped amounts (155 000 VND)
        collectMatches(prepared, CURRENCY_SUFFIX_SPACED_PATTERN, true, ordered);
        // Priority 2: Currency-prefixed amounts (VND 155,000)
        collectMatches(prepared, CURRENCY_PREFIX_PATTERN, true, ordered);
        // Priority 3: Currency-suffixed ungrouped 4..8 digit amounts (155000 VND / 50000đ)
        collectMatches(prepared, CURRENCY_SUFFIX_PLAIN_PATTERN, false, ordered);
        // Priority 4: Standalone grouped amounts (155,000 / 155.000)
        collectMatches(prepared, STANDALONE_GROUPED_PATTERN, false, ordered);

        return new ArrayList<>(ordered);
    }

    private static String prepareTextForAmountExtraction(String rawText) {
        // Map currency sign ₫ (U+20AB) to " vnd "; Vietnamese đ/Đ naturally folds to d/D without breaking words like "số dư" or "giao dịch".
        String withDongToken = rawText.replace("\u20AB", " vnd ");
        String folded = foldVietnamese(withDongToken).toLowerCase(Locale.ROOT);
        // Strip balance and fee clauses
        String cleaned = BALANCE_OR_FEE_CLAUSE_PATTERN.matcher(folded).replaceAll(" ");
        // Strip phones, dates, and times
        cleaned = INTL_PHONE_PATTERN.matcher(cleaned).replaceAll(" ");
        cleaned = LOCAL_PHONE_PATTERN.matcher(cleaned).replaceAll(" ");
        cleaned = ISO_DATE_PATTERN.matcher(cleaned).replaceAll(" ");
        cleaned = DMY_DATE_PATTERN.matcher(cleaned).replaceAll(" ");
        cleaned = DOTTED_DATE_PATTERN.matcher(cleaned).replaceAll(" ");
        cleaned = COLON_TIME_PATTERN.matcher(cleaned).replaceAll(" ");
        cleaned = H_TIME_PATTERN.matcher(cleaned).replaceAll(" ");
        return cleaned;
    }

    private static void collectMatches(
        String text,
        Pattern pattern,
        boolean repairOcrZero,
        Set<Long> out
    ) {
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            String rawNum = matcher.group(1);
            long value = parseCurrencyNumberToken(rawNum, repairOcrZero);
            if (value >= MIN_BILL_AMOUNT_VND && value <= MAX_BILL_AMOUNT_VND) {
                out.add(value);
            }
        }
    }

    private static long parseCurrencyNumberToken(String token, boolean repairOcrZero) {
        if (token == null || token.isEmpty()) return 0L;
        String working = token.trim();
        if (repairOcrZero) {
            working = working.replace('o', '0').replace('O', '0');
        }
        // Strip decimal cents (.00 or ,00) at end when preceded by thousands group or >= 4 digits
        if (working.length() > 3 && (working.endsWith(".00") || working.endsWith(",00"))) {
            working = working.substring(0, working.length() - 3);
        }
        String digits = NON_DIGITS.matcher(working).replaceAll("");
        // Reject >= 9 raw digits if there were no thousands separators (account / ref numbers)
        boolean hadSeparator = token.indexOf('.') >= 0 || token.indexOf(',') >= 0 || token.indexOf(' ') >= 0;
        if (!hadSeparator && digits.length() >= 9) {
            return 0L;
        }
        if (digits.isEmpty() || digits.length() > 12) return 0L;
        try {
            return Long.parseLong(digits);
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    private static final class RecipientCheck {
        final String status;
        final String detail;

        RecipientCheck(String status, String detail) {
            this.status = status;
            this.detail = detail;
        }
    }

    private static RecipientCheck checkRecipient(String ocrText, DriverBankInfo driverAccount) {
        if (driverAccount == null || !driverAccount.isConfigured()) {
            return new RecipientCheck(
                RECIPIENT_NOT_CONFIGURED,
                "Chưa cấu hình tài khoản ngân hàng nhận tiền trên máy"
            );
        }

        String accountMatchLabel = findMatchingAccountLabel(ocrText, driverAccount.accountNumber);
        if (accountMatchLabel == null && !driverAccount.extraAccountNumbers.isEmpty()) {
            for (String extraAcct : driverAccount.extraAccountNumbers) {
                accountMatchLabel = findMatchingAccountLabel(ocrText, extraAcct);
                if (accountMatchLabel != null) {
                    break;
                }
            }
        }
        boolean nameMatched = matchesAccountName(ocrText, driverAccount.accountName);

        if (accountMatchLabel != null && nameMatched) {
            return new RecipientCheck(
                RECIPIENT_MATCHED,
                "Khớp STK " + accountMatchLabel + " & tên " + driverAccount.accountName
            );
        }
        if (accountMatchLabel != null) {
            return new RecipientCheck(
                RECIPIENT_MATCHED,
                "Khớp STK " + accountMatchLabel
            );
        }
        if (nameMatched) {
            return new RecipientCheck(
                RECIPIENT_MATCHED,
                "Khớp tên người nhận " + driverAccount.accountName
            );
        }
        return new RecipientCheck(
            RECIPIENT_MISMATCH,
            "Không tìm thấy STK hoặc tên chủ tài khoản của bạn trên ảnh bill"
        );
    }

    private static String findMatchingAccountLabel(String ocrText, String driverAccountDigits) {
        if (ocrText == null || ocrText.isEmpty() || driverAccountDigits == null || driverAccountDigits.length() < 4) {
            return null;
        }

        // 1. Check full account number (allowing spaces, hyphens, or dots between digit groups)
        Matcher digitMatcher = DIGIT_GROUP_TOKEN_PATTERN.matcher(ocrText);
        while (digitMatcher.find()) {
            String candidateDigits = NON_DIGITS.matcher(digitMatcher.group()).replaceAll("");
            if (candidateDigits.equals(driverAccountDigits)) {
                return maskAccountTail(driverAccountDigits);
            }
        }

        // 2. Check masked account numbers (e.g. ****6789, xxx6789, 1903****2011, •••6789)
        Matcher maskedMatcher = MASKED_ACCOUNT_PATTERN.matcher(ocrText);
        while (maskedMatcher.find()) {
            String leading = maskedMatcher.group(1) == null ? "" : maskedMatcher.group(1);
            String trailing = maskedMatcher.group(2) == null ? "" : maskedMatcher.group(2);
            if (trailing.length() < 4 || trailing.length() > driverAccountDigits.length()) {
                continue;
            }
            if (!driverAccountDigits.endsWith(trailing)) {
                continue;
            }
            if (!leading.isEmpty()) {
                if (leading.length() + trailing.length() > driverAccountDigits.length()
                    || !driverAccountDigits.startsWith(leading)) {
                    continue;
                }
            }
            return "****" + trailing;
        }

        return null;
    }

    private static String maskAccountTail(String digits) {
        if (digits.length() <= 4) return digits;
        return "****" + digits.substring(digits.length() - 4);
    }

    private static boolean matchesAccountName(String ocrText, String driverAccountName) {
        if (ocrText == null || ocrText.trim().isEmpty()
            || driverAccountName == null || driverAccountName.trim().isEmpty()) {
            return false;
        }
        String foldedName = foldVietnamese(driverAccountName).toUpperCase(Locale.ROOT);
        String nameSpaced = MULTI_SPACE.matcher(NON_LETTERS.matcher(foldedName).replaceAll(" ")).replaceAll(" ").trim();
        if (nameSpaced.isEmpty()) return false;

        String[] rawTokens = nameSpaced.split(" ");
        List<String> tokens = new ArrayList<>();
        StringBuilder nameLettersOnly = new StringBuilder();
        for (String token : rawTokens) {
            if (!token.isEmpty()) {
                tokens.add(token);
                nameLettersOnly.append(token);
            }
        }
        if (tokens.isEmpty()) return false;
        if (tokens.size() == 1 && tokens.get(0).length() < 4) return false;

        String foldedOcr = foldVietnamese(ocrText).toUpperCase(Locale.ROOT);
        String ocrSpaced = MULTI_SPACE.matcher(NON_LETTERS.matcher(foldedOcr).replaceAll(" ")).replaceAll(" ").trim();
        if (ocrSpaced.isEmpty()) return false;

        // Fast & resilient check: exact contiguous letters match when name has >= 6 letters
        if (nameLettersOnly.length() >= 6) {
            String ocrLettersOnly = NON_LETTERS.matcher(foldedOcr).replaceAll("");
            if (ocrLettersOnly.contains(nameLettersOnly.toString())) {
                return true;
            }
        }

        // Token-level check: all significant tokens (>= 2 chars) exist as whole words,
        // and any 1-char token (e.g. "A" in "NGUYEN VAN A") appears adjacent to its neighbor.
        Set<String> ocrWords = new HashSet<>();
        for (String word : ocrSpaced.split(" ")) {
            if (!word.isEmpty()) ocrWords.add(word);
        }

        int significantCount = 0;
        for (int i = 0; i < tokens.size(); i++) {
            String token = tokens.get(i);
            if (token.length() >= 2) {
                significantCount++;
                if (!ocrWords.contains(token)) {
                    return false;
                }
            } else {
                // Single-letter token must appear right next to previous or next token
                boolean pairMatched = false;
                if (i > 0) {
                    String pair = tokens.get(i - 1) + " " + token;
                    if ((" " + ocrSpaced + " ").contains(" " + pair + " ")) {
                        pairMatched = true;
                    }
                }
                if (!pairMatched && i + 1 < tokens.size()) {
                    String pair = token + " " + tokens.get(i + 1);
                    if ((" " + ocrSpaced + " ").contains(" " + pair + " ")) {
                        pairMatched = true;
                    }
                }
                if (!pairMatched) {
                    return false;
                }
            }
        }
        return significantCount >= 2 || (significantCount == 1 && tokens.size() >= 2);
    }

    private static boolean matchesCandidateCodeOrMemo(String ocrText, PendingOrderCandidate candidate) {
        if (ocrText == null || candidate == null) return false;
        for (String code : candidate.allOrderCodes) {
            if (containsExactOrderCode(ocrText, code)) {
                return true;
            }
        }
        return BankNotificationMatcher.containsAnyTransferMemo(ocrText, candidate.allTransferMemos);
    }

    private static boolean containsExactOrderCode(String ocrText, String orderCode) {
        if (ocrText == null || orderCode == null) return false;
        String codeAlnum = normalizeAlnum(orderCode);
        if (codeAlnum.length() < 3) return false;
        String upper = foldVietnamese(ocrText).toUpperCase(Locale.ROOT);
        String collapsed = INTERNAL_SEP.matcher(upper).replaceAll("");
        Pattern boundary = Pattern.compile("(?<![A-Z0-9])" + Pattern.quote(codeAlnum) + "(?![A-Z0-9])");
        if (boundary.matcher(collapsed).find()) {
            return true;
        }
        if (codeAlnum.length() >= 6 && hasLetterAndDigit(codeAlnum)) {
            String ocrAlnum = NON_ALNUM.matcher(upper).replaceAll("");
            return ocrAlnum.contains(codeAlnum);
        }
        return false;
    }

    private static PendingOrderCandidate pickBestByAmountPriorityThenRecency(
        List<PendingOrderCandidate> matches,
        List<Long> amountPriorityOrder
    ) {
        PendingOrderCandidate best = null;
        int bestPriority = Integer.MAX_VALUE;
        for (PendingOrderCandidate candidate : matches) {
            if (candidate == null) continue;
            int priority = amountPriorityOrder.indexOf(candidate.amountVnd);
            if (priority < 0) priority = Integer.MAX_VALUE - 1;
            if (best == null
                || priority < bestPriority
                || (priority == bestPriority && isMoreRecent(candidate, best))) {
                best = candidate;
                bestPriority = priority;
            }
        }
        return best;
    }

    private static boolean isMoreRecent(PendingOrderCandidate a, PendingOrderCandidate b) {
        long aTime = a.effectiveTime();
        long bTime = b.effectiveTime();
        if (aTime != bTime) return aTime > bTime;
        return a.createdAt >= b.createdAt;
    }

    private static String buildOcrSnippet(String ocrText) {
        if (ocrText == null) return "";
        String collapsed = MULTI_SPACE.matcher(ocrText.trim()).replaceAll(" ");
        if (collapsed.length() <= MAX_OCR_SNIPPET_LENGTH) {
            return collapsed;
        }
        return collapsed.substring(0, MAX_OCR_SNIPPET_LENGTH - 1).trim() + "…";
    }

    private static String foldVietnamese(String input) {
        if (input == null || input.isEmpty()) return "";
        String normalized = Normalizer.normalize(input, Normalizer.Form.NFD);
        String stripped = COMBINING_MARKS.matcher(normalized).replaceAll("");
        return stripped.replace('\u0111', 'd').replace('\u0110', 'D');
    }

    private static String normalizeAlnum(String input) {
        if (input == null || input.isEmpty()) return "";
        return NON_ALNUM.matcher(foldVietnamese(input).toUpperCase(Locale.ROOT)).replaceAll("");
    }

    private static boolean hasLetterAndDigit(String upperAlnum) {
        boolean hasLetter = false;
        boolean hasDigit = false;
        for (int i = 0; i < upperAlnum.length(); i++) {
            char ch = upperAlnum.charAt(i);
            if (ch >= 'A' && ch <= 'Z') hasLetter = true;
            else if (ch >= '0' && ch <= '9') hasDigit = true;
            if (hasLetter && hasDigit) return true;
        }
        return false;
    }
}
