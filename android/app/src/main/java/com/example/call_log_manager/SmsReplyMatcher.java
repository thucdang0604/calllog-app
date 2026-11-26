package com.example.call_log_manager;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class SmsReplyMatcher {
    static final int MAX_SNIPPET_LENGTH = 220;
    private static final long MAX_REASONABLE_VND = 999_999_999L;

    static final List<String> DEFAULT_BANK_SENDERS = Collections.unmodifiableList(Arrays.asList(
        "Techcombank",
        "Vietcombank",
        "MBBank",
        "BIDV",
        "ACB",
        "VietinBank",
        "VPBank",
        "TPBank",
        "Sacombank",
        "Agribank",
        "VIB",
        "OCB",
        "MSB",
        "SHB",
        "HDBank",
        "Eximbank",
        "MoMo",
        "ZaloPay"
    ));

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final Pattern NON_ALNUM = Pattern.compile("[^A-Z0-9]");
    private static final Pattern NON_DIGITS = Pattern.compile("\\D");
    private static final Pattern INTERNAL_SEP = Pattern.compile("(?<=[A-Z0-9])[-_]+(?=[A-Z0-9])");
    private static final Pattern ALNUM_TOKEN_4PLUS = Pattern.compile("[A-Z0-9]{4,}");

    // Stripping patterns for customer messages so phone numbers, dates, and times
    // are never mistaken for VND amounts or order-code suffixes.
    private static final Pattern INTL_PHONE_PATTERN =
        Pattern.compile("(?<![A-Za-z0-9])\\+?84(?:[\\s.\\-]?\\d){8,10}(?![A-Za-z0-9])");
    private static final Pattern LOCAL_PHONE_PATTERN =
        Pattern.compile("(?<![A-Za-z0-9])0(?:[\\s.\\-]?\\d){8,10}(?![A-Za-z0-9])");
    private static final Pattern ISO_DATE_PATTERN =
        Pattern.compile("(?<!\\d)\\d{4}[/-]\\d{1,2}[/-]\\d{1,2}(?!\\d)");
    private static final Pattern DMY_DATE_PATTERN =
        Pattern.compile("(?<!\\d)\\d{1,2}[/-]\\d{1,2}(?:[/-]\\d{2,4})?(?!\\d)");
    private static final Pattern DOTTED_DATE_PATTERN =
        Pattern.compile("(?<!\\d)\\d{1,2}\\.\\d{1,2}\\.\\d{2,4}(?!\\d)");
    private static final Pattern COLON_TIME_PATTERN =
        Pattern.compile("(?<!\\d)\\d{1,2}:\\d{2}(?::\\d{2})?(?!\\d)");
    private static final Pattern H_TIME_PATTERN =
        Pattern.compile("(?<![A-Za-z0-9])\\d{1,2}[hH]\\d{1,2}(?![A-Za-z0-9])");

    // Strip formatted/suffixed amount expressions before extracting trailing order-code tokens.
    private static final Pattern AMOUNT_LIKE_UPPER_PATTERN = Pattern.compile(
        "(?<![A-Z0-9])(?:\\d+(?:[.,]\\d{1,3})?\\s*(?:K\\d{0,3}|TR\\d{0,6}|TRIEU|NGHIN|NGAN|VND)|\\d{1,3}(?:[.,]\\d{3})+)(?![A-Z0-9])"
    );

    // Customer VND amount patterns (applied on Vietnamese-folded lowercase text in specificity order).
    private static final Pattern MILLION_TRAILING_PATTERN =
        Pattern.compile("(?<![a-z0-9])([1-9]\\d{0,3})\\s*(?:tr|trieu)(\\d{1,6})(?![a-z0-9])");
    private static final Pattern MILLION_DECIMAL_PATTERN =
        Pattern.compile("(?<![a-z0-9])([1-9]\\d{0,3})(?:[.,](\\d{1,3}))?\\s*(?:tr|trieu)(?![a-z0-9])");
    private static final Pattern THOUSAND_TRAILING_PATTERN =
        Pattern.compile("(?<![a-z0-9])([1-9]\\d{0,5})\\s*k(\\d{1,3})(?![a-z0-9])");
    private static final Pattern THOUSAND_UNIT_PATTERN =
        Pattern.compile("(?<![a-z0-9])([1-9]\\d{0,5})(?:([.,])(\\d{1,3}))?\\s*(?:k|nghin|ngan)(?![a-z0-9])");
    private static final Pattern GROUPED_VND_PATTERN =
        Pattern.compile("(?<![a-z0-9])([1-9]\\d{0,2}(?:[.,]\\d{3})+)(?:\\s*(?:vnd|d\\b))?(?![a-z0-9])");
    private static final Pattern PLAIN_VND_PATTERN =
        Pattern.compile("(?<![a-z0-9])([1-9]\\d{2,8})(?:\\s*(vnd|d\\b))?(?![a-z0-9])");

    // Bank SMS parsing patterns.
    private static final Pattern MEMO_SPLIT_PATTERN = Pattern.compile(
        "(?i)(?:^|[\\s|.,;])(?:nd|noi\\s*dung|loi\\s*nhan|content|remark|mo\\s*ta|ref)\\s*(?:[:|.]|\\s+(?=[A-Za-z0-9]))"
    );
    private static final Pattern FOLDED_BALANCE_PATTERN = Pattern.compile(
        "(?i)(?:\\bso\\s*du(?:\\s*(?:kha\\s*dung|hien\\s*tai|cuoi\\s*ky|vi|tk|tai\\s*khoan))?|\\bbalance(?:\\s*avail(?:able)?)?|\\bsdkd|\\bsdck|\\bsdht|\\bsd(?!\\s*tk\\b))\\s*[:=]?\\s*[+-]?\\s*\\d[\\d.,]*\\s*(?:vnd|d\\b)?"
    );
    private static final Pattern RAW_BALANCE_PATTERN = Pattern.compile(
        "(?iu)(?:\\bs[oóòỏõọôốồổỗộ]\\s*d[uúùủũụưứừửữự](?:\\s*(?:kh[aáàảãạ]\\s*d[uúùủũụ]ng|hi[eéèẻẽẹêếềểễệ]n\\s*t[aáàảãạ]i|cu[oóòỏõọôốồổỗộ]i\\s*k[yýỳỷỹỵ]|v[iíìỉĩị]|tk|t[aáàảãạ]i\\s*kho[aáàảãạ]n))?|\\bbalance(?:\\s*avail(?:able)?)?|\\bsdkd|\\bsdck|\\bsdht|\\bsd(?!\\s*tk\\b))\\s*[:=]?\\s*[+-]?\\s*\\d[\\d.,]*\\s*(?:vn[dđ]|[dđ]\\b)?"
    );
    private static final Pattern CHECKING_ACCOUNT_PHRASE =
        Pattern.compile("(?i)\\b(?:tai\\s+khoan|tk)\\s+thanh\\s+toan\\b");
    private static final Pattern DEBIT_MINUS_PATTERN = Pattern.compile(
        "(?i)(?:(?<![0-9A-Za-z])-\\s*[1-9]\\d{0,2}(?:[.,]\\d{3})+(?:\\s*(?:vnd|d\\b))?|(?<![0-9A-Za-z])-[1-9]\\d{2,8}(?![0-9A-Za-z])|(?<![0-9A-Za-z])-\\s*[1-9]\\d{2,}\\s*(?:vnd|d\\b)|(?:gd|ps|giao\\s*dich|so\\s*tien(?:\\s*gd)?|\\(vnd\\))\\s*[:|]?\\s*-\\s*[1-9]\\d*)"
    );
    private static final Pattern DEBIT_KEYWORD_PATTERN = Pattern.compile(
        "(?i)(?:\\bgiam\\b|\\btru\\b|\\bbi\\s+tru\\b|\\bthanh\\s+toan\\b|\\brut\\s+tien\\b|\\bchuyen\\s+di\\b|\\bghi\\s+no\\b|\\bchi\\s+tieu\\b|\\bdebit\\b|\\bwithdrawn\\b)"
    );
    private static final Pattern CREDIT_PLUS_PATTERN = Pattern.compile(
        "(?i)(?:(?:gd|ps|giao\\s*dich|so\\s*tien(?:\\s*gd)?)\\s*[:|]?\\s*)?\\+\\s*([1-9]\\d{0,2}(?:[.,]\\d{3})+|[1-9]\\d{2,})(?:[.,]00\\b)?(?:\\s*(?:vnd|d\\b))?"
    );
    private static final Pattern CREDIT_VERB_PATTERN = Pattern.compile(
        "(?i)(?:\\btang\\b|\\bnhan\\s+duoc\\b|\\bvua\\s+nhan\\b|\\bda\\s+nhan\\b|\\bduoc\\s+cong\\b|\\bcong\\s+tien\\b|\\bghi\\s+co\\b)\\s*(?:so\\s+tien\\s*)?[:+]?\\s*([1-9]\\d{0,2}(?:[.,]\\d{3})+|[1-9]\\d{2,})(?:[.,]00\\b)?(?:\\s*(?:vnd|d\\b))?"
    );

    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");
    private static final Pattern EMPTY_SEPARATORS = Pattern.compile("(?:\\s*[|.;,]\\s*){2,}");

    private SmsReplyMatcher() {}

    static final class PendingCandidate {
        final String id;
        final String orderCode;
        final long amountVnd;
        final long sentAt;
        final long createdAt;
        final boolean bankMatchSuggested;

        PendingCandidate(String id, String orderCode, long amountVnd, long sentAt, long createdAt) {
            this(id, orderCode, amountVnd, sentAt, createdAt, false);
        }

        PendingCandidate(
            String id,
            String orderCode,
            long amountVnd,
            long sentAt,
            long createdAt,
            boolean bankMatchSuggested
        ) {
            this.id = id == null ? "" : id;
            this.orderCode = orderCode == null ? "" : orderCode.trim();
            this.amountVnd = Math.max(0L, amountVnd);
            this.sentAt = Math.max(0L, sentAt);
            this.createdAt = Math.max(0L, createdAt);
            this.bankMatchSuggested = bankMatchSuggested;
        }

        long effectiveTime() {
            return sentAt > 0L ? sentAt : createdAt;
        }
    }

    static final class ParsedBankCredit {
        final String sender;
        final String normalizedSender;
        final long amountVnd;
        final String formattedAmount;
        final String snippet;
        final String rawBody;

        ParsedBankCredit(
            String sender,
            String normalizedSender,
            long amountVnd,
            String formattedAmount,
            String snippet,
            String rawBody
        ) {
            this.sender = sender;
            this.normalizedSender = normalizedSender;
            this.amountVnd = amountVnd;
            this.formattedAmount = formattedAmount;
            this.snippet = snippet;
            this.rawBody = rawBody;
        }
    }

    static final class BankMatchResult {
        final PendingCandidate candidate;
        final boolean multipleSameAmount;

        BankMatchResult(PendingCandidate candidate, boolean multipleSameAmount) {
            this.candidate = candidate;
            this.multipleSameAmount = multipleSameAmount;
        }
    }

    /**
     * Picks the single best pending record for an incoming customer SMS reply.
     * Priority 1: unique order code match (full code, or trailing >=4 alphanumeric characters).
     * Priority 2: unique parsed VND amount match.
     * Fallback: most recent pending record (by sentAt/createdAt DESC).
     */
    static PendingCandidate matchCustomerReplyTarget(
        String messageBody,
        List<PendingCandidate> samePhonePending
    ) {
        if (samePhonePending == null || samePhonePending.isEmpty()) {
            return null;
        }
        if (samePhonePending.size() == 1) {
            return samePhonePending.get(0);
        }

        String body = messageBody == null ? "" : messageBody.trim();
        if (!body.isEmpty()) {
            // Priority 1a: Full orderCode match.
            List<PendingCandidate> fullCodeMatches = new ArrayList<>();
            for (PendingCandidate candidate : samePhonePending) {
                if (candidate == null) continue;
                String codeAlnum = normalizeAlnum(candidate.orderCode);
                if (codeAlnum.length() < 3) continue;
                if (containsExactOrderCode(body, codeAlnum)) {
                    fullCodeMatches.add(candidate);
                }
            }
            if (fullCodeMatches.size() == 1) {
                return fullCodeMatches.get(0);
            }

            // Priority 1b: Trailing >= 4 alphanumeric characters uniquely matching 1 pending record.
            if (fullCodeMatches.isEmpty()) {
                Set<String> suffixTokens = extractTrailingCodeTokens(body);
                if (!suffixTokens.isEmpty()) {
                    List<PendingCandidate> suffixMatches = new ArrayList<>();
                    for (PendingCandidate candidate : samePhonePending) {
                        if (candidate == null) continue;
                        String codeAlnum = normalizeAlnum(candidate.orderCode);
                        if (codeAlnum.length() < 4) continue;
                        if (matchesAnyTrailingToken(codeAlnum, suffixTokens)) {
                            suffixMatches.add(candidate);
                        }
                    }
                    if (suffixMatches.size() == 1) {
                        return suffixMatches.get(0);
                    }
                }
            }

            // Priority 2: Unique VND amount match.
            Set<Long> parsedAmounts = extractVndAmountsFromCustomerText(body);
            if (!parsedAmounts.isEmpty()) {
                List<PendingCandidate> amountMatches = new ArrayList<>();
                for (PendingCandidate candidate : samePhonePending) {
                    if (candidate == null || candidate.amountVnd <= 0L) continue;
                    if (parsedAmounts.contains(candidate.amountVnd)) {
                        amountMatches.add(candidate);
                    }
                }
                if (amountMatches.size() == 1) {
                    return amountMatches.get(0);
                }
            }
        }

        // Fallback: pick ONLY the most recent pending record (by sentAt/createdAt DESC).
        return pickMostRecent(samePhonePending);
    }

    /**
     * Parses an incoming SMS strictly against allowed bank brandname senders for
     * incoming credit (+) transactions only. Never matches personal phone numbers,
     * debit transactions, or account balance numbers.
     */
    static ParsedBankCredit parseBankCreditSms(
        String sender,
        String body,
        Set<String> allowedSenders
    ) {
        if (sender == null || body == null || allowedSenders == null || allowedSenders.isEmpty()) {
            return null;
        }
        String trimmedSender = sender.trim();
        String trimmedBody = body.trim();
        if (trimmedSender.isEmpty() || trimmedBody.isEmpty()) {
            return null;
        }
        if (isPersonalPhoneNumber(trimmedSender)) {
            return null;
        }

        String normalizedSender = normalizeSenderId(trimmedSender);
        if (normalizedSender.isEmpty()) {
            return null;
        }

        String matchedDisplaySender = null;
        for (String allowed : allowedSenders) {
            if (allowed == null || isPersonalPhoneNumber(allowed)) continue;
            String normalizedAllowed = normalizeSenderId(allowed);
            if (!normalizedAllowed.isEmpty() && normalizedAllowed.equals(normalizedSender)) {
                matchedDisplaySender = allowed.trim();
                break;
            }
        }
        if (matchedDisplaySender == null) {
            return null;
        }

        String foldedBody = foldVietnamese(trimmedBody);
        String header = extractTransactionHeader(foldedBody);
        String headerNoBalance = FOLDED_BALANCE_PATTERN.matcher(header).replaceAll(" ");
        String headerClean = stripPhonesDatesAndTimes(headerNoBalance);

        // Reject any debit transaction signals in the header.
        if (DEBIT_MINUS_PATTERN.matcher(headerClean).find()) {
            return null;
        }
        String headerForDebitKeywords = CHECKING_ACCOUNT_PHRASE.matcher(headerClean).replaceAll(" ");
        if (DEBIT_KEYWORD_PATTERN.matcher(headerForDebitKeywords).find()) {
            return null;
        }

        // Extract strict incoming credit amount.
        long creditAmount = extractCreditAmount(headerClean);
        if (creditAmount <= 0L) {
            return null;
        }

        String formattedAmount = formatVndDots(creditAmount);
        String snippet = buildPrivacySnippet(trimmedBody);
        return new ParsedBankCredit(
            matchedDisplaySender,
            normalizedSender,
            creditAmount,
            formattedAmount,
            snippet,
            trimmedBody
        );
    }

    /**
     * Matches a parsed bank credit SMS against pending orders with amount > 0.
     * Prioritizes exact orderCode + exact credit amount; otherwise picks the most
     * recent un-suggested pending order with exact credit amount, flagging
     * multipleSameAmount=true whenever >1 pending orders share that exact amount.
     */
    static BankMatchResult matchBankCreditToPending(
        ParsedBankCredit credit,
        List<PendingCandidate> allPending
    ) {
        if (credit == null || credit.amountVnd <= 0L || allPending == null || allPending.isEmpty()) {
            return null;
        }

        List<PendingCandidate> sameAmount = new ArrayList<>();
        for (PendingCandidate candidate : allPending) {
            if (candidate == null || candidate.amountVnd <= 0L) continue;
            if (candidate.amountVnd == credit.amountVnd) {
                sameAmount.add(candidate);
            }
        }
        if (sameAmount.isEmpty()) {
            return null;
        }

        // Priority 1: Exact orderCode + exact credit amount match.
        List<PendingCandidate> exactCodeMatches = new ArrayList<>();
        for (PendingCandidate candidate : sameAmount) {
            String codeAlnum = normalizeAlnum(candidate.orderCode);
            if (codeAlnum.length() < 3) continue;
            if (containsExactOrderCode(credit.rawBody, codeAlnum)) {
                exactCodeMatches.add(candidate);
            }
        }
        if (exactCodeMatches.size() == 1) {
            return new BankMatchResult(exactCodeMatches.get(0), false);
        }
        if (exactCodeMatches.size() > 1) {
            PendingCandidate bestExact = pickMostRecentUnsuggestedFirst(exactCodeMatches);
            return bestExact == null ? null : new BankMatchResult(bestExact, true);
        }

        // Priority 2: Exact credit amount match (most recent un-suggested first).
        PendingCandidate best = pickMostRecentUnsuggestedFirst(sameAmount);
        if (best == null) {
            return null;
        }
        return new BankMatchResult(best, sameAmount.size() > 1);
    }

    static Set<Long> extractVndAmountsFromCustomerText(String messageBody) {
        if (messageBody == null || messageBody.trim().isEmpty()) {
            return Collections.emptySet();
        }
        Set<Long> amounts = new LinkedHashSet<>();
        String working = stripPhonesDatesAndTimes(foldVietnamese(messageBody)).toLowerCase(Locale.ROOT);

        // 1. 1tr5 / 1tr25 / 1tr250
        working = consumeMatches(working, MILLION_TRAILING_PATTERN, matcher -> {
            long whole = parsePositiveLong(matcher.group(1));
            String fracStr = matcher.group(2);
            if (whole > 0L && fracStr != null) {
                long frac = parseNonNegativeLong(fracStr);
                if (frac >= 0L) {
                    long scaled = whole * 1_000_000L + frac * pow10(6 - fracStr.length());
                    addIfReasonable(amounts, scaled, 1_000L);
                }
            }
        });

        // 2. 1.5tr / 1,5 trieu / 2tr
        working = consumeMatches(working, MILLION_DECIMAL_PATTERN, matcher -> {
            long whole = parsePositiveLong(matcher.group(1));
            String fracStr = matcher.group(2);
            if (whole > 0L) {
                long scaled = whole * 1_000_000L;
                if (fracStr != null && !fracStr.isEmpty()) {
                    long frac = parseNonNegativeLong(fracStr);
                    if (frac >= 0L) {
                        scaled += frac * pow10(6 - fracStr.length());
                    }
                }
                addIfReasonable(amounts, scaled, 1_000L);
            }
        });

        // 3. 155k5 / 155k50 / 155k500
        working = consumeMatches(working, THOUSAND_TRAILING_PATTERN, matcher -> {
            long whole = parsePositiveLong(matcher.group(1));
            String fracStr = matcher.group(2);
            if (whole > 0L && fracStr != null) {
                long frac = parseNonNegativeLong(fracStr);
                if (frac >= 0L) {
                    long scaled = whole * 1_000L + frac * pow10(3 - fracStr.length());
                    addIfReasonable(amounts, scaled, 1_000L);
                }
            }
        });

        // 4. 155k / 155.5k / 1.200k / 155 nghin / 155 ngan
        working = consumeMatches(working, THOUSAND_UNIT_PATTERN, matcher -> {
            long whole = parsePositiveLong(matcher.group(1));
            String fracStr = matcher.group(3);
            if (whole > 0L) {
                long scaled;
                if (fracStr != null && !fracStr.isEmpty()) {
                    long frac = parseNonNegativeLong(fracStr);
                    if (frac < 0L) return;
                    if (fracStr.length() == 3 && whole <= 99L) {
                        // e.g. "1.200k" -> 1,200 * 1,000 = 1,200,000 VND
                        scaled = (whole * 1_000L + frac) * 1_000L;
                    } else {
                        scaled = whole * 1_000L + frac * pow10(3 - fracStr.length());
                    }
                } else {
                    scaled = whole * 1_000L;
                }
                addIfReasonable(amounts, scaled, 1_000L);
            }
        });

        // 5. 155.000 / 155,000 / 1.250.000
        working = consumeMatches(working, GROUPED_VND_PATTERN, matcher -> {
            long value = parseDigitsOnlyPositive(matcher.group(1));
            addIfReasonable(amounts, value, 1_000L);
        });

        // 6. 155000 / 155000d / 50000 vnd
        consumeMatches(working, PLAIN_VND_PATTERN, matcher -> {
            long value = parsePositiveLong(matcher.group(1));
            boolean hasCurrencyUnit = matcher.group(2) != null;
            addIfReasonable(amounts, value, hasCurrencyUnit ? 100L : 1_000L);
        });

        return amounts;
    }

    static long parseVndAmountString(String raw) {
        if (raw == null) return 0L;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("-")) return 0L;
        String digits = NON_DIGITS.matcher(trimmed).replaceAll("");
        if (digits.isEmpty() || digits.length() > 15) return 0L;
        try {
            long value = Long.parseLong(digits);
            return value > 0L ? value : 0L;
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    static String formatVndDots(long amountVnd) {
        if (amountVnd <= 0L) return "0";
        String digits = Long.toString(amountVnd);
        StringBuilder sb = new StringBuilder(digits.length() + digits.length() / 3);
        for (int i = 0; i < digits.length(); i++) {
            if (i > 0 && (digits.length() - i) % 3 == 0) {
                sb.append('.');
            }
            sb.append(digits.charAt(i));
        }
        return sb.toString();
    }

    static boolean isPersonalPhoneNumber(String sender) {
        if (sender == null) return true;
        String trimmed = sender.trim();
        if (trimmed.isEmpty()) return true;
        if (trimmed.startsWith("+")) {
            return true;
        }
        String compact = trimmed.replaceAll("[\\s.\\-()]", "");
        boolean allDigits = true;
        for (int i = 0; i < compact.length(); i++) {
            char ch = compact.charAt(i);
            if (ch < '0' || ch > '9') {
                allDigits = false;
                break;
            }
        }
        if (allDigits) {
            // Reject personal phone numbers (0xxxxxxxxx, 84xxxxxxxxx, >=7 digits).
            if (compact.length() >= 7 || compact.startsWith("0")) {
                return true;
            }
        }
        return false;
    }

    static String normalizeSenderId(String sender) {
        if (sender == null) return "";
        String folded = foldVietnamese(sender).toUpperCase(Locale.ROOT);
        return NON_ALNUM.matcher(folded).replaceAll("");
    }

    static String buildPrivacySnippet(String rawBody) {
        if (rawBody == null) return "";
        String collapsed = MULTI_SPACE.matcher(rawBody.trim()).replaceAll(" ");
        if (collapsed.isEmpty()) return "";
        String stripped = RAW_BALANCE_PATTERN.matcher(collapsed).replaceAll(" ");
        stripped = EMPTY_SEPARATORS.matcher(stripped).replaceAll(" · ");
        stripped = MULTI_SPACE.matcher(stripped).replaceAll(" ").trim();
        while (!stripped.isEmpty()) {
            char first = stripped.charAt(0);
            if (first == '.' || first == '|' || first == ';' || first == ',' || first == '·') {
                stripped = stripped.substring(1).trim();
            } else {
                break;
            }
        }
        while (!stripped.isEmpty()) {
            char last = stripped.charAt(stripped.length() - 1);
            if (last == '|' || last == ';' || last == ',' || last == '·') {
                stripped = stripped.substring(0, stripped.length() - 1).trim();
            } else {
                break;
            }
        }
        if (stripped.length() > MAX_SNIPPET_LENGTH) {
            return stripped.substring(0, MAX_SNIPPET_LENGTH - 1).trim() + "…";
        }
        return stripped;
    }

    private static String extractTransactionHeader(String foldedBody) {
        String header = foldedBody;
        Matcher memoMatcher = MEMO_SPLIT_PATTERN.matcher(header);
        if (memoMatcher.find()) {
            header = header.substring(0, memoMatcher.start());
        }
        // Some banks (e.g., Techcombank/ACB) append free-text customer memos right after
        // "So du:" / "SD:" / "SDCK:" without an "ND:" label. Once a transaction signal
        // already appeared before the balance clause, truncate at the balance start so
        // trailing memo text (like "thanh toan don hang") cannot falsely trip debit checks.
        Matcher balanceMatcher = FOLDED_BALANCE_PATTERN.matcher(header);
        while (balanceMatcher.find()) {
            String prefix = header.substring(0, balanceMatcher.start());
            if (containsTransactionSignal(prefix)) {
                return prefix;
            }
        }
        return header;
    }

    private static boolean containsTransactionSignal(String prefix) {
        if (prefix == null || prefix.trim().isEmpty()) return false;
        String clean = stripPhonesDatesAndTimes(
            FOLDED_BALANCE_PATTERN.matcher(prefix).replaceAll(" ")
        );
        if (CREDIT_PLUS_PATTERN.matcher(clean).find()
            || CREDIT_VERB_PATTERN.matcher(clean).find()
            || DEBIT_MINUS_PATTERN.matcher(clean).find()) {
            return true;
        }
        String withoutCheckingPhrase = CHECKING_ACCOUNT_PHRASE.matcher(clean).replaceAll(" ");
        return DEBIT_KEYWORD_PATTERN.matcher(withoutCheckingPhrase).find();
    }

    private static long extractCreditAmount(String headerClean) {
        Matcher plusMatcher = CREDIT_PLUS_PATTERN.matcher(headerClean);
        while (plusMatcher.find()) {
            long value = parseDigitsOnlyPositive(plusMatcher.group(1));
            if (value > 0L && value <= MAX_REASONABLE_VND) {
                return value;
            }
        }
        Matcher verbMatcher = CREDIT_VERB_PATTERN.matcher(headerClean);
        while (verbMatcher.find()) {
            long value = parseDigitsOnlyPositive(verbMatcher.group(1));
            if (value > 0L && value <= MAX_REASONABLE_VND) {
                return value;
            }
        }
        return 0L;
    }

    private static boolean containsExactOrderCode(String text, String codeAlnum) {
        if (text == null || codeAlnum == null || codeAlnum.isEmpty()) return false;
        String upper = foldVietnamese(text).toUpperCase(Locale.ROOT);
        String collapsed = INTERNAL_SEP.matcher(upper).replaceAll("");
        Pattern boundary = Pattern.compile("(?<![A-Z0-9])" + Pattern.quote(codeAlnum) + "(?![A-Z0-9])");
        if (boundary.matcher(collapsed).find()) {
            return true;
        }
        if (codeAlnum.length() >= 6 && hasLetterAndDigit(codeAlnum)) {
            String textAlnum = NON_ALNUM.matcher(upper).replaceAll("");
            return textAlnum.contains(codeAlnum);
        }
        return false;
    }

    private static Set<String> extractTrailingCodeTokens(String messageBody) {
        String cleaned = stripPhonesDatesAndTimes(foldVietnamese(messageBody)).toUpperCase(Locale.ROOT);
        cleaned = AMOUNT_LIKE_UPPER_PATTERN.matcher(cleaned).replaceAll(" ");
        cleaned = INTERNAL_SEP.matcher(cleaned).replaceAll("");
        Set<String> tokens = new HashSet<>();
        Matcher matcher = ALNUM_TOKEN_4PLUS.matcher(cleaned);
        while (matcher.find()) {
            tokens.add(matcher.group());
        }
        return tokens;
    }

    private static boolean matchesAnyTrailingToken(String codeAlnum, Set<String> tokens) {
        for (String token : tokens) {
            if (token.length() >= 4 && token.length() <= codeAlnum.length() && codeAlnum.endsWith(token)) {
                return true;
            }
        }
        return false;
    }

    private static PendingCandidate pickMostRecent(List<PendingCandidate> candidates) {
        PendingCandidate best = null;
        for (PendingCandidate candidate : candidates) {
            if (candidate == null) continue;
            if (best == null || isMoreRecent(candidate, best)) {
                best = candidate;
            }
        }
        return best;
    }

    private static PendingCandidate pickMostRecentUnsuggestedFirst(List<PendingCandidate> candidates) {
        List<PendingCandidate> unsuggested = new ArrayList<>();
        for (PendingCandidate candidate : candidates) {
            if (candidate != null && !candidate.bankMatchSuggested) {
                unsuggested.add(candidate);
            }
        }
        return pickMostRecent(unsuggested.isEmpty() ? candidates : unsuggested);
    }

    private static boolean isMoreRecent(PendingCandidate candidate, PendingCandidate currentBest) {
        long cTime = candidate.effectiveTime();
        long bTime = currentBest.effectiveTime();
        if (cTime != bTime) {
            return cTime > bTime;
        }
        if (candidate.createdAt != currentBest.createdAt) {
            return candidate.createdAt > currentBest.createdAt;
        }
        return true;
    }

    private static String stripPhonesDatesAndTimes(String text) {
        if (text == null || text.isEmpty()) return "";
        String result = INTL_PHONE_PATTERN.matcher(text).replaceAll(" ");
        result = LOCAL_PHONE_PATTERN.matcher(result).replaceAll(" ");
        result = ISO_DATE_PATTERN.matcher(result).replaceAll(" ");
        result = DMY_DATE_PATTERN.matcher(result).replaceAll(" ");
        result = DOTTED_DATE_PATTERN.matcher(result).replaceAll(" ");
        result = COLON_TIME_PATTERN.matcher(result).replaceAll(" ");
        result = H_TIME_PATTERN.matcher(result).replaceAll(" ");
        return result;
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

    private interface MatchConsumer {
        void accept(Matcher matcher);
    }

    private static String consumeMatches(String input, Pattern pattern, MatchConsumer consumer) {
        Matcher matcher = pattern.matcher(input);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            consumer.accept(matcher);
            matcher.appendReplacement(sb, " ");
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static void addIfReasonable(Set<Long> target, long value, long minValue) {
        if (value >= minValue && value <= MAX_REASONABLE_VND) {
            target.add(value);
        }
    }

    private static long parseDigitsOnlyPositive(String raw) {
        if (raw == null || raw.isEmpty()) return 0L;
        String digits = NON_DIGITS.matcher(raw).replaceAll("");
        return parsePositiveLong(digits);
    }

    private static long parsePositiveLong(String digits) {
        if (digits == null || digits.isEmpty() || digits.length() > 12) return 0L;
        try {
            long value = Long.parseLong(digits);
            return value > 0L ? value : 0L;
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    private static long parseNonNegativeLong(String digits) {
        if (digits == null || digits.isEmpty() || digits.length() > 12) return -1L;
        try {
            long value = Long.parseLong(digits);
            return value >= 0L ? value : -1L;
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    private static long pow10(int exp) {
        long result = 1L;
        for (int i = 0; i < exp; i++) {
            result *= 10L;
        }
        return result;
    }
}
