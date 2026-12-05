package com.example.call_log_manager;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java parser and 3-signal matcher for Vietnamese banking & e-wallet push notifications.
 *
 * <p>Designed to be 100% offline, side-effect free, and testable standalone via {@code javac}/{@code java}
 * without any Android SDK dependencies.
 */
final class BankNotificationMatcher {
    static final String SOURCE_NOTIFICATION = "notification";
    static final String REASON_MEMO_AND_AMOUNT = "memo_and_amount";
    static final String REASON_MEMO_AMOUNT_DIFF = "memo_amount_diff";
    static final String REASON_AMOUNT_AND_ORDER_CODE = "amount_and_order_code";
    static final String REASON_AMOUNT_AND_PHONE = "amount_and_phone";
    static final String REASON_ORDER_CODE_AMOUNT_DIFF = "order_code_amount_diff";
    static final String REASON_PHONE_AMOUNT_DIFF = "phone_amount_diff";
    static final String REASON_AMOUNT_ONLY = "amount_only";
    static final int MAX_SNIPPET_LENGTH = 220;

    private static final long MAX_REASONABLE_VND = 999_999_999L;

    /**
     * Catalog of major Vietnamese banking & e-wallet apps: packageName -> canonical bank display name.
     */
    static final Map<String, String> BANK_APP_CATALOG;
    private static final Map<String, String> BANK_APP_PRESET_LABELS;

    static {
        Map<String, String> catalog = new LinkedHashMap<>();
        Map<String, String> labels = new LinkedHashMap<>();

        addBankApp(catalog, labels, "vn.com.techcombank.bb.app", "Techcombank", "Techcombank");
        addBankApp(catalog, labels, "com.techcombank.mobile", "Techcombank", "Techcombank (Mobile)");
        addBankApp(catalog, labels, "com.VCB", "Vietcombank", "Vietcombank");
        addBankApp(catalog, labels, "com.mbmobile", "MBBank", "MBBank");
        addBankApp(catalog, labels, "com.vnpay.bidv", "BIDV", "BIDV");
        addBankApp(catalog, labels, "mobile.acb.com.vn", "ACB", "ACB");
        addBankApp(catalog, labels, "com.vietinbank.ipay", "VietinBank", "VietinBank");
        addBankApp(catalog, labels, "com.vpbank.neo", "VPBank", "VPBank NEO");
        addBankApp(catalog, labels, "com.vnpay.vpbankonline", "VPBank", "VPBank Online");
        addBankApp(catalog, labels, "com.tpb.mb.gprsandroid", "TPBank", "TPBank");
        addBankApp(catalog, labels, "src.com.sacombank", "Sacombank", "Sacombank");
        addBankApp(catalog, labels, "com.sacombank.ewallet", "Sacombank", "Sacombank Pay");
        addBankApp(catalog, labels, "com.vnpay.Agribank3g", "Agribank", "Agribank");
        addBankApp(catalog, labels, "com.vib.myvib2", "VIB", "VIB");
        addBankApp(catalog, labels, "vn.com.ocb.omni", "OCB", "OCB");
        addBankApp(catalog, labels, "vn.com.msb.smartBanking", "MSB", "MSB");
        addBankApp(catalog, labels, "com.shb.mbanking", "SHB", "SHB");
        addBankApp(catalog, labels, "com.vnpay.hdbank", "HDBank", "HDBank");
        addBankApp(catalog, labels, "com.vnpay.eximbank", "Eximbank", "Eximbank");
        addBankApp(catalog, labels, "xyz.be.cake", "Cake", "Cake");
        addBankApp(catalog, labels, "io.lifestyle.plus", "Timo", "Timo");
        addBankApp(catalog, labels, "com.mservice.momotransfer", "MoMo", "MoMo");
        addBankApp(catalog, labels, "vn.com.vng.zalopay", "ZaloPay", "ZaloPay");

        BANK_APP_CATALOG = Collections.unmodifiableMap(catalog);
        BANK_APP_PRESET_LABELS = Collections.unmodifiableMap(labels);
    }

    private static void addBankApp(
        Map<String, String> catalog,
        Map<String, String> labels,
        String packageName,
        String displayName,
        String presetLabel
    ) {
        catalog.put(packageName, displayName);
        labels.put(packageName, presetLabel);
    }

    private static final Pattern VALID_PACKAGE_PATTERN =
        Pattern.compile("^[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+$");
    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final Pattern PROMO_GIFT_WORD = Pattern.compile("(?iu)\\bt[\\u1EB7\\u1EB6]ng\\b");
    private static final Pattern NON_ALNUM = Pattern.compile("[^A-Z0-9]");
    private static final Pattern NON_DIGITS = Pattern.compile("\\D");
    private static final Pattern INTERNAL_SEP = Pattern.compile("(?<=[A-Z0-9])[-_]+(?=[A-Z0-9])");
    private static final Pattern ALNUM_TOKEN_4PLUS = Pattern.compile("[A-Z0-9]{4,}");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");
    private static final Pattern MULTI_HSPACE = Pattern.compile("[ \\t]+");
    private static final Pattern EMPTY_SEPARATORS = Pattern.compile("(?:[ \\t]*[|.;,·][ \\t]*){2,}");

    // Strict OTP / authentication rejection across the entire notification (horizontal whitespace only).
    private static final Pattern OTP_AUTH_PATTERN = Pattern.compile(
        "(?i)(?:\\botp\\b|\\bsmart[ \\t-]*otp\\b|\\bsoft[ \\t-]*otp\\b|\\be-?otp\\b"
            + "|\\bma[ \\t]+xac[ \\t]+thuc\\b"
            + "|\\bverification[ \\t]+code\\b"
            + "|\\bsecurity[ \\t]+code\\b"
            + "|\\bmat[ \\t]+khau\\b"
            + "|\\bpassword\\b"
            + "|\\bpasscode\\b"
            + "|\\bma[ \\t]+pin\\b"
            + "|\\bpin[ \\t]+code\\b"
            + "|\\bma[ \\t]+bao[ \\t]+mat\\b"
            + "|\\bdang[ \\t]+nhap\\b"
            + "|\\blogin\\b"
            + "|\\blog[ \\t]+in\\b)"
    );

    // Date, time, and phone stripping (strictly horizontal whitespace [ \t], never crossing newlines).
    private static final Pattern INTL_PHONE_PATTERN =
        Pattern.compile("(?<![A-Za-z0-9])\\+?[ \\t]*84(?:[ \\t.\\-]?\\d){8,10}(?![A-Za-z0-9])");
    private static final Pattern LOCAL_PHONE_PATTERN =
        Pattern.compile("(?<![A-Za-z0-9])0(?:[ \\t.\\-]?\\d){8,10}(?![A-Za-z0-9])");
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

    // Memo boundary split (horizontal whitespace inside labels; allows line-start boundary).
    private static final Pattern MEMO_SPLIT_PATTERN = Pattern.compile(
        "(?i)(?:^|[\\r\\n \\t|.,;])(?:nd|noi[ \\t]+dung|loi[ \\t]+nhan|tin[ \\t]+nhan|dien[ \\t]+giai|chi[ \\t]+tiet|ghi[ \\t]*chu|content|remark|mo[ \\t]+ta|ref)\\b[ \\t]*(?:[:|.]|[ \\t]+(?=[A-Za-z0-9]))"
    );

    // Balance stripping (strictly horizontal whitespace [ \t] so "Biến động số dư\n+155,000 VND"
    // and single-line "Biến động số dư: +155,000 VND" are never gobbled, and account numbers after
    // "SD TK" / "Số dư TK" / "Số dư tài khoản" stay intact for receiving-STK verification).
    private static final String FOLDED_BALANCE_NOT_HEADER =
        "(?<!\\bbien[ \\t]{1,4}dong[ \\t]{1,4})(?<!\\bthay[ \\t]{1,4}doi[ \\t]{1,4})";
    private static final String RAW_BALANCE_NOT_HEADER =
        "(?<!\\bbi[eéèẻẽẹêếềểễệ]n[ \\t]{1,4}[dđ][oóòỏõọôốồổỗộ]ng[ \\t]{1,4})"
            + "(?<!\\bthay[ \\t]{1,4}[dđ][oóòỏõọôốồổỗộ]i[ \\t]{1,4})";

    private static final Pattern FOLDED_BALANCE_PATTERN = Pattern.compile(
        "(?i)(?:"
            + "(?:" + FOLDED_BALANCE_NOT_HEADER
            + "(?:\\bso[ \\t]+du(?:[ \\t]+(?:kha[ \\t]+dung|hien[ \\t]+tai|cuoi[ \\t]+ky|cuoi|vi))?(?![ \\t]+(?:tk|tai[ \\t]+khoan)\\b)"
            + "|\\b(?:avail(?:able)?[ \\t]+)?balance(?:[ \\t]+avail(?:able)?)?"
            + "|\\bsdkd|\\bsdck|\\bsdht|\\bsd(?![ \\t]*tk\\b))"
            + "[ \\t]*[:=]?[ \\t]*"
            + "[+-]?[ \\t]*(?:vnd[ \\t]*)?(?:0(?:[.,]00)?(?![0-9])"
            + "|[1-9]\\d{0,2}(?:[.,]\\d{3})+(?:[.,]00)?"
            + "|[1-9]\\d{0,8}(?![0-9]|[*xX\\u2022\\u25CF\\u00B7]|[ \\t]+(?:thay[ \\t]+doi|vua|tang|giam|cua|luc|ngay)\\b|[ \\t]*[+-][ \\t]*\\d))"
            + "[ \\t]*(?:vnd|d\\b)?)"
            + "|"
            + "(?:" + FOLDED_BALANCE_NOT_HEADER
            + "\\bso[ \\t]+du[ \\t]+(?:tk|tai[ \\t]+khoan)"
            + "(?:"
            + "[ \\t]*[:=][ \\t]*[+-]?[ \\t]*(?:vnd[ \\t]*)?(?:0(?:[.,]00)?(?![0-9])"
            + "|[1-9]\\d{0,2}(?:[.,]\\d{3})+(?:[.,]00)?"
            + "|[1-9]\\d{0,8}(?![0-9]|[*xX\\u2022\\u25CF\\u00B7]|[ \\t]+(?:thay[ \\t]+doi|vua|tang|giam|cua|luc|ngay)\\b|[ \\t]*[+-][ \\t]*\\d))"
            + "[ \\t]*(?:vnd|d\\b)?"
            + "|[ \\t]+[+-]?[ \\t]*(?:vnd[ \\t]*)?(?:[1-9]\\d{0,2}(?:[.,]\\d{3})+(?:[.,]00)?[ \\t]*(?:vnd|d\\b)?"
            + "|(?:0(?:[.,]00)?(?![0-9])|[1-9]\\d{0,8}(?![0-9]))[ \\t]*(?:vnd|d\\b))"
            + "))"
            + ")"
    );

    private static final Pattern RAW_BALANCE_PATTERN = Pattern.compile(
        "(?iu)(?:"
            + "(?:" + RAW_BALANCE_NOT_HEADER
            + "(?:\\bs[oóòỏõọôốồổỗộ][ \\t]+d[uúùủũụưứừửữự](?:[ \\t]+(?:kh[aáàảãạ][ \\t]+d[uúùủũụ]ng|hi[eéèẻẽẹêếềểễệ]n[ \\t]+t[aáàảãạ]i|cu[oóòỏõọôốồổỗộ]i(?:[ \\t]+k[yýỳỷỹỵ])?|v[iíìỉĩị]))?(?![ \\t]+(?:tk|t[aáàảãạ]i[ \\t]+kho[aáàảãạ]n)\\b)"
            + "|\\b(?:avail(?:able)?[ \\t]+)?balance(?:[ \\t]+avail(?:able)?)?"
            + "|\\bsdkd|\\bsdck|\\bsdht|\\bsd(?![ \\t]*tk\\b))"
            + "[ \\t]*[:=]?[ \\t]*"
            + "[+-]?[ \\t]*(?:vn[dđ][ \\t]*)?(?:0(?:[.,]00)?(?![0-9])"
            + "|[1-9]\\d{0,2}(?:[.,]\\d{3})+(?:[.,]00)?"
            + "|[1-9]\\d{0,8}(?![0-9]|[*xX\\u2022\\u25CF\\u00B7]|[ \\t]+(?:thay[ \\t]+[dđ][oóòỏõọôốồổỗộ]i|v[uúùủũụưứừửữự]a|t[aáàảãạăắằẳẵặ]ng|gi[aáàảãạ]m|c[uúùủũụ]a|l[uúùủũụ]c|ng[aáàảãạ]y)\\b|[ \\t]*[+-][ \\t]*\\d))"
            + "[ \\t]*(?:vn[dđ]|[dđ]\\b|\\u20AB)?)"
            + "|"
            + "(?:" + RAW_BALANCE_NOT_HEADER
            + "\\bs[oóòỏõọôốồổỗộ][ \\t]+d[uúùủũụưứừửữự][ \\t]+(?:tk|t[aáàảãạ]i[ \\t]+kho[aáàảãạ]n)"
            + "(?:"
            + "[ \\t]*[:=][ \\t]*[+-]?[ \\t]*(?:vn[dđ][ \\t]*)?(?:0(?:[.,]00)?(?![0-9])"
            + "|[1-9]\\d{0,2}(?:[.,]\\d{3})+(?:[.,]00)?"
            + "|[1-9]\\d{0,8}(?![0-9]|[*xX\\u2022\\u25CF\\u00B7]|[ \\t]+(?:thay[ \\t]+[dđ][oóòỏõọôốồổỗộ]i|v[uúùủũụưứừửữự]a|t[aáàảãạăắằẳẵặ]ng|gi[aáàảãạ]m|c[uúùủũụ]a|l[uúùủũụ]c|ng[aáàảãạ]y)\\b|[ \\t]*[+-][ \\t]*\\d))"
            + "[ \\t]*(?:vn[dđ]|[dđ]\\b|\\u20AB)?"
            + "|[ \\t]+[+-]?[ \\t]*(?:vn[dđ][ \\t]*)?(?:[1-9]\\d{0,2}(?:[.,]\\d{3})+(?:[.,]00)?[ \\t]*(?:vn[dđ]|[dđ]\\b|\\u20AB)?"
            + "|(?:0(?:[.,]00)?(?![0-9])|[1-9]\\d{0,8}(?![0-9]))[ \\t]*(?:vn[dđ]|[dđ]\\b|\\u20AB))"
            + "))"
            + ")"
    );

    // Checking account phrase ("tài khoản thanh toán" / "tk thanh toán") and incoming credit success
    // phrases ("nhận chuyển khoản thành công" / "nhận tiền thành công") must not trigger debit rejection.
    private static final Pattern CHECKING_ACCOUNT_PHRASE =
        Pattern.compile("(?i)\\b(?:tai[ \\t]+khoan|tk)[ \\t]+thanh[ \\t]+toan\\b");
    private static final Pattern INCOMING_SUCCESS_PHRASE =
        Pattern.compile("(?i)\\bnhan[ \\t]+(?:chuyen[ \\t]+(?:khoan|tien)|tien)[ \\t]+thanh[ \\t]+cong\\b");

    // Debit signals (horizontal whitespace only).
    private static final Pattern DEBIT_MINUS_PATTERN = Pattern.compile(
        "(?i)(?:"
            + "(?<![0-9A-Za-z])-[ \\t]*(?:vnd[ \\t]*)?[1-9]\\d{0,2}(?:[.,]\\d{3})+(?:[.,]00)?(?:[ \\t]*(?:vnd|d\\b))?"
            + "|(?<![0-9A-Za-z])-[ \\t]*(?:vnd[ \\t]*)?[1-9]\\d{0,2}(?:[ \\t]+\\d{3})+[ \\t]*(?:vnd|d\\b)"
            + "|(?<![0-9A-Za-z])-[1-9]\\d{2,8}(?![0-9A-Za-z])"
            + "|(?<![0-9A-Za-z])-[ \\t]*[1-9]\\d{2,8}[ \\t]*(?:vnd|d\\b)"
            + "|(?:gd|ps|giao[ \\t]+dich|so[ \\t]+tien(?:[ \\t]+gd)?|\\(vnd\\))[ \\t]*[:|]?[ \\t]*-[ \\t]*[1-9]\\d*"
            + ")"
    );

    // Hard debit verbs ALWAYS reject (even if a '+' appears elsewhere).
    private static final Pattern HARD_DEBIT_KEYWORD_PATTERN = Pattern.compile(
        "(?i)(?:\\bgiam\\b|\\btru\\b|\\bbi[ \\t]+tru\\b|\\brut[ \\t]+tien\\b"
            + "|\\bchuyen[ \\t]+di\\b|\\bghi[ \\t]+no\\b|\\bchi[ \\t]+tieu\\b"
            + "|\\bdebit\\b|\\bwithdrawn\\b)"
    );

    // Soft debit phrases reject when there is no explicit '+' credit signal or when they appear
    // BEFORE the first '+' credit amount (so unlabeled customer memos after "+155,000 VND" like
    // "NGUYEN VAN A gui tien" / "thanh toan don hang" never falsely block valid credits).
    private static final Pattern SOFT_DEBIT_KEYWORD_PATTERN = Pattern.compile(
        "(?i)(?:\\bthanh[ \\t]+toan\\b|\\bchuyen[ \\t]+tien[ \\t]+thanh[ \\t]+cong\\b"
            + "|\\bchuyen[ \\t]+khoan[ \\t]+thanh[ \\t]+cong\\b|\\bda[ \\t]+chuyen\\b"
            + "|\\bgui[ \\t]+tien\\b|\\bpayment[ \\t]+success\\b)"
    );

    // Strict incoming credit amount patterns (horizontal whitespace only).
    private static final Pattern CREDIT_PLUS_PATTERN = Pattern.compile(
        "(?i)(?:(?:gd|ps|giao[ \\t]+dich|so[ \\t]+tien(?:[ \\t]+gd)?)[ \\t]*[:|]?[ \\t]*)?"
            + "\\+[ \\t]*(?:vnd[ \\t]*)?"
            + "([1-9]\\d{0,2}(?:[.,]\\d{3})+|[1-9]\\d{0,2}(?:[ \\t]+\\d{3})+(?=[ \\t]*(?:vnd|d\\b))|[1-9]\\d{2,8}(?![0-9]))"
            + "(?:[.,]00\\b)?(?:[ \\t]*(?:vnd|d\\b))?"
    );

    private static final Pattern CREDIT_VERB_PATTERN = Pattern.compile(
        "(?i)(?:"
            + "(?:\\btang\\b|\\bnhan[ \\t]+duoc\\b|\\bvua[ \\t]+nhan\\b|\\bda[ \\t]+nhan(?:[ \\t]+duoc)?\\b"
            + "|\\bnhan[ \\t]+chuyen[ \\t]+(?:khoan|tien)(?:[ \\t]+thanh[ \\t]+cong)?\\b"
            + "|\\bnhan[ \\t]+tien(?:[ \\t]+thanh[ \\t]+cong)?\\b"
            + "|\\bduoc[ \\t]+cong\\b|\\bcong[ \\t]+tien\\b|\\bghi[ \\t]+co\\b"
            + "|\\bcredited(?:[ \\t]+(?:with|amount))?\\b|\\breceived(?:[ \\t]+(?:amount|transfer|payment))?\\b)"
            + "[ \\t]*(?:so[ \\t]+tien[ \\t]*)?[:+]?[ \\t]*(?:vnd[ \\t]*)?"
            + "([1-9]\\d{0,2}(?:[.,]\\d{3})+|[1-9]\\d{0,2}(?:[ \\t]+\\d{3})+(?=[ \\t]*(?:vnd|d\\b))|[1-9]\\d{2,8}(?![0-9]))"
            + "(?:[.,]00\\b)?(?:[ \\t]*(?:vnd|d\\b))?"
            + "|"
            + "\\bnhan\\b[ \\t]*(?:so[ \\t]+tien[ \\t]*)?[:+]?[ \\t]*"
            + "(?:vnd[ \\t]*([1-9]\\d{0,2}(?:[.,]\\d{3})+|[1-9]\\d{2,8}(?![0-9]))"
            + "|([1-9]\\d{0,2}(?:[.,]\\d{3})+)(?:[.,]00\\b)?(?:[ \\t]*(?:vnd|d\\b))?"
            + "|([1-9]\\d{0,2}(?:[ \\t]+\\d{3})+|[1-9]\\d{2,8})[ \\t]*(?:vnd|d\\b))"
            + ")"
    );

    // Receiving STK extraction patterns (horizontal whitespace only, except after explicit ':').
    private static final Pattern SENDER_PREFIX_PATTERN = Pattern.compile(
        "(?i)(?:\\btu|\\bben[ \\t]+gui|\\bnguoi[ \\t]+gui|\\bfrom|\\bsender)[ \\t]*\\(?[ \\t]*$"
    );
    private static final Pattern LABELED_ACCOUNT_PATTERN = Pattern.compile(
        "(?i)(?<![A-Za-z0-9])"
            + "(?:so[ \\t]+)?(?:tai[ \\t]+khoan|stk|tk)"
            + "(?:[ \\t]+(?:thanh[ \\t]+toan|nhan|tt|vcb|tcb|mb|mbbank|bidv|acb|vietinbank|vpbank|tpbank|sacombank|agribank|vib|ocb|msb|shb|hdbank|eximbank|cake|timo|spend[ \\t]+account|cua[ \\t]+quy[ \\t]+khach|cua[ \\t]+ban))?"
            + "(?:[ \\t]*:[ \\t]*(?:\\r?\\n[ \\t]*)?|[ \\t]*[#=-]?[ \\t]+)"
            + "(?:(\\d{0,8})[ \\t]*(?:[*xX\\u2022\\u25CF\\u00B7][ \\t]*){2,}(\\d{4,12})"
            + "|(\\d{6,20}|\\d{3,4}(?:[ \\t\\-]\\d{2,6}){1,4})(?![ \\t]*(?:vnd|d\\b)|[.,:/]\\d))"
            + "(?![A-Za-z0-9])"
    );
    private static final Pattern STANDALONE_MASKED_ACCOUNT_PATTERN = Pattern.compile(
        "(?<![A-Za-z0-9])(\\d{0,8})(?:[*xX\\u2022\\u25CF\\u00B7]){2,}(\\d{4,12})(?![A-Za-z0-9])"
    );

    // Strip formatted currency amounts before extracting trailing order-code / phone tokens.
    private static final Pattern AMOUNT_LIKE_UPPER_PATTERN = Pattern.compile(
        "(?<![A-Z0-9])[+-]?[ \\t]*(?:\\d+(?:[.,]\\d{1,3})?[ \\t]*(?:K\\d{0,3}|TR\\d{0,6}|TRIEU|NGHIN|NGAN|VND|D\\b)|\\d{1,3}(?:[.,]\\d{3})+)(?![A-Z0-9])"
    );

    // Full 4-digit-year dates (e.g. 29-11-2026, 2026/11/29, 29.11.2026) stripped before
    // transfer-memo matching so a bank header like "29-11-2026 16:58:31" can never collide
    // with a memo whose phone ends in "2026" ("2026 - 16-58-31").
    private static final Pattern FULL_YEAR_DATE_PATTERN = Pattern.compile(
        "(?<!\\d)(?:\\d{1,2}[/.\\-]\\d{1,2}[/.\\-](?:19|20)\\d{2}|(?:19|20)\\d{2}[/.\\-]\\d{1,2}[/.\\-]\\d{1,2})(?!\\d)"
    );
    private static final Pattern NON_ALNUM_SPLIT = Pattern.compile("[^A-Z0-9]+");

    // Candidate phone / trailing digit token extraction (horizontal whitespace only).
    private static final Pattern PHONE_GROUP_TOKEN_PATTERN =
        Pattern.compile("(?<![A-Za-z0-9])\\+?[ \\t]*\\d(?:[ \\t.\\-]?\\d){5,12}(?![A-Za-z0-9])");
    private static final Pattern STANDALONE_4_DIGITS_PATTERN =
        Pattern.compile("(?<![A-Za-z0-9])(\\d{4})(?![A-Za-z0-9])");

    private BankNotificationMatcher() {}

    static final class PendingCandidate {
        final String id;
        final String orderCode;
        final String phone;
        final long amountVnd;
        final long sentAt;
        final long createdAt;
        final boolean bankMatchSuggested;
        final String transferMemo;
        final List<String> allOrderCodes;
        final List<String> allTransferMemos;

        PendingCandidate(
            String id,
            String orderCode,
            String phone,
            long amountVnd,
            long sentAt,
            long createdAt
        ) {
            this(id, orderCode, phone, amountVnd, sentAt, createdAt, false, "", null, null);
        }

        PendingCandidate(
            String id,
            String orderCode,
            String phone,
            long amountVnd,
            long sentAt,
            long createdAt,
            boolean bankMatchSuggested
        ) {
            this(id, orderCode, phone, amountVnd, sentAt, createdAt, bankMatchSuggested, "", null, null);
        }

        PendingCandidate(
            String id,
            String orderCode,
            String phone,
            long amountVnd,
            long sentAt,
            long createdAt,
            boolean bankMatchSuggested,
            String transferMemo
        ) {
            this(id, orderCode, phone, amountVnd, sentAt, createdAt, bankMatchSuggested, transferMemo, null, null);
        }

        PendingCandidate(
            String id,
            String orderCode,
            String phone,
            long amountVnd,
            long sentAt,
            long createdAt,
            boolean bankMatchSuggested,
            String transferMemo,
            List<String> extraOrderCodes
        ) {
            this(id, orderCode, phone, amountVnd, sentAt, createdAt, bankMatchSuggested, transferMemo, extraOrderCodes, null);
        }

        PendingCandidate(
            String id,
            String orderCode,
            String phone,
            long amountVnd,
            long sentAt,
            long createdAt,
            boolean bankMatchSuggested,
            String transferMemo,
            List<String> extraOrderCodes,
            List<String> extraTransferMemos
        ) {
            this.id = id == null ? "" : id.trim();
            this.orderCode = orderCode == null ? "" : orderCode.trim();
            this.phone = phone == null ? "" : phone.trim();
            this.amountVnd = Math.max(0L, amountVnd);
            this.sentAt = Math.max(0L, sentAt);
            this.createdAt = Math.max(0L, createdAt);
            this.bankMatchSuggested = bankMatchSuggested;
            this.transferMemo = transferMemo == null ? "" : transferMemo.trim();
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
            if (!this.transferMemo.isEmpty()) memos.add(this.transferMemo);
            if (extraTransferMemos != null) {
                for (String m : extraTransferMemos) {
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

    static final class UnmatchedCreditSuggestion {
        static final String KIND_COMBINED_SAME_PHONE = "combined_same_phone";
        static final String KIND_CLOSE_AMOUNT_SINGLE = "close_amount_single";

        final String kind;
        final List<String> recordIds;
        final String label;
        final long totalExpectedVnd;
        final long amountDiffVnd;

        UnmatchedCreditSuggestion(
            String kind,
            List<String> recordIds,
            String label,
            long totalExpectedVnd,
            long amountDiffVnd
        ) {
            this.kind = kind == null ? "" : kind;
            this.recordIds = recordIds == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<>(recordIds));
            this.label = label == null ? "" : label;
            this.totalExpectedVnd = Math.max(0L, totalExpectedVnd);
            this.amountDiffVnd = amountDiffVnd;
        }
    }

    static final class ParsedBankNotification {
        final String packageName;
        final String bankName;
        final long amountVnd;
        final String formattedAmount;
        final String snippet;
        final String rawCombinedText;
        final String extractedAccountToken;
        final boolean accountMatched;

        ParsedBankNotification(
            String packageName,
            String bankName,
            long amountVnd,
            String formattedAmount,
            String snippet,
            String rawCombinedText,
            String extractedAccountToken,
            boolean accountMatched
        ) {
            this.packageName = packageName;
            this.bankName = bankName;
            this.amountVnd = amountVnd;
            this.formattedAmount = formattedAmount;
            this.snippet = snippet;
            this.rawCombinedText = rawCombinedText;
            this.extractedAccountToken = extractedAccountToken == null ? "" : extractedAccountToken;
            this.accountMatched = accountMatched;
        }
    }

    static final class NotificationMatchResult {
        final PendingCandidate candidate;
        final String matchReason;
        final boolean accountMatched;
        final boolean multipleSameAmount;
        final long amountDiffVnd;

        NotificationMatchResult(
            PendingCandidate candidate,
            String matchReason,
            boolean accountMatched,
            boolean multipleSameAmount
        ) {
            this(candidate, matchReason, accountMatched, multipleSameAmount, 0L);
        }

        NotificationMatchResult(
            PendingCandidate candidate,
            String matchReason,
            boolean accountMatched,
            boolean multipleSameAmount,
            long amountDiffVnd
        ) {
            this.candidate = candidate;
            this.matchReason = matchReason;
            this.accountMatched = accountMatched;
            this.multipleSameAmount = multipleSameAmount;
            this.amountDiffVnd = amountDiffVnd;
        }
    }

    private static final class AccountToken {
        final String raw;
        final boolean masked;
        final String leadingDigits;
        final String trailingOrFullDigits;

        AccountToken(String raw, boolean masked, String leadingDigits, String trailingOrFullDigits) {
            this.raw = raw;
            this.masked = masked;
            this.leadingDigits = leadingDigits == null ? "" : leadingDigits;
            this.trailingOrFullDigits = trailingOrFullDigits == null ? "" : trailingOrFullDigits;
        }
    }

    static boolean isValidPackageName(String packageName) {
        if (packageName == null) return false;
        String trimmed = packageName.trim();
        return !trimmed.isEmpty()
            && trimmed.length() <= 128
            && VALID_PACKAGE_PATTERN.matcher(trimmed).matches();
    }

    static String getPresetLabel(String packageName) {
        if (packageName == null) return "";
        String label = BANK_APP_PRESET_LABELS.get(packageName);
        if (label != null) return label;
        String display = BANK_APP_CATALOG.get(packageName);
        return display != null ? display : packageName;
    }

    /**
     * Parses a push notification strictly against {@code allowedPackages} for incoming credit (+)
     * transactions only. Rejects OTP/auth alerts, debits, balances, and mismatched receiving STKs.
     */
    static ParsedBankNotification parseBankNotification(
        String packageName,
        String title,
        String text,
        String bigText,
        Set<String> allowedPackages,
        String driverAccountNumber
    ) {
        Set<String> accounts = (driverAccountNumber == null || driverAccountNumber.trim().isEmpty())
            ? Collections.<String>emptySet()
            : Collections.singleton(driverAccountNumber.trim());
        return parseBankNotification(packageName, title, text, bigText, allowedPackages, accounts);
    }

    /**
     * Parses a push notification against {@code allowedPackages} and one or more allowed driver
     * receiving account numbers (primary VietQR STK + extra receiving STKs).
     */
    static ParsedBankNotification parseBankNotification(
        String packageName,
        String title,
        String text,
        String bigText,
        Set<String> allowedPackages,
        Set<String> allowedDriverAccounts
    ) {
        if (packageName == null || allowedPackages == null || allowedPackages.isEmpty()) {
            return null;
        }
        String cleanPackage = packageName.trim();
        if (cleanPackage.isEmpty() || !allowedPackages.contains(cleanPackage)) {
            return null;
        }

        String combined = combineTitleAndBody(title, text, bigText);
        if (combined.isEmpty()) {
            return null;
        }

        // Normalize to NFC first so accented Vietnamese promo words ("tặng" = gift) never fold into
        // the credit verb "tang" ("tăng" = increase), and map ₫ (U+20AB) / − (U+2212) cleanly.
        String nfcCombined = Normalizer.normalize(combined, Normalizer.Form.NFC);
        String preparedForFold = PROMO_GIFT_WORD.matcher(nfcCombined).replaceAll("qua_tang")
            .replace("\u20AB", " vnd ")
            .replace('\u2212', '-');
        String foldedBody = foldVietnamese(preparedForFold);

        // 1. Strict OTP / auth filter across the entire notification.
        if (OTP_AUTH_PATTERN.matcher(foldedBody).find()) {
            return null;
        }

        // 2. Isolate transaction header (before memo & post-signal balance) and strip balance/noise.
        String preMemo = extractPreMemo(foldedBody);
        String header = extractTransactionHeader(preMemo);
        String headerNoBalance = FOLDED_BALANCE_PATTERN.matcher(header).replaceAll(" ");
        String headerClean = stripPhonesDatesAndTimes(headerNoBalance);

        // 3. Reject debit signals in the transaction header.
        if (DEBIT_MINUS_PATTERN.matcher(headerClean).find()) {
            return null;
        }
        String headerForDebitKeywords = CHECKING_ACCOUNT_PHRASE.matcher(headerClean).replaceAll(" ");
        headerForDebitKeywords = INCOMING_SUCCESS_PHRASE.matcher(headerForDebitKeywords).replaceAll(" ");
        if (HARD_DEBIT_KEYWORD_PATTERN.matcher(headerForDebitKeywords).find()) {
            return null;
        }
        Matcher firstPlusMatcher = CREDIT_PLUS_PATTERN.matcher(headerClean);
        if (firstPlusMatcher.find()) {
            // Explicit '+' credit exists: only reject soft debit keywords if they appear BEFORE the '+' amount.
            String beforePlus = headerClean.substring(0, firstPlusMatcher.start());
            beforePlus = CHECKING_ACCOUNT_PHRASE.matcher(beforePlus).replaceAll(" ");
            beforePlus = INCOMING_SUCCESS_PHRASE.matcher(beforePlus).replaceAll(" ");
            if (SOFT_DEBIT_KEYWORD_PATTERN.matcher(beforePlus).find()) {
                return null;
            }
        } else if (SOFT_DEBIT_KEYWORD_PATTERN.matcher(headerForDebitKeywords).find()) {
            return null;
        }

        // 4. Extract strict incoming credit amount.
        long creditAmount = extractCreditAmount(headerClean);
        if (creditAmount <= 0L) {
            return null;
        }

        // 5. Receiving STK extraction & verification (strictly rejects explicit mismatched STK).
        List<AccountToken> accountTokens = extractReceivingAccountTokens(headerNoBalance);
        if (accountTokens.isEmpty()) {
            String preMemoNoBalance = FOLDED_BALANCE_PATTERN.matcher(preMemo).replaceAll(" ");
            accountTokens = extractReceivingAccountTokens(preMemoNoBalance);
        }

        List<String> validDriverAccounts = new ArrayList<>();
        if (allowedDriverAccounts != null) {
            for (String acct : allowedDriverAccounts) {
                String digits = digitsOnly(acct);
                if (digits.length() >= 4) {
                    validDriverAccounts.add(digits);
                }
            }
        }
        boolean accountMatched = false;
        String matchedOrFirstAccountToken = accountTokens.isEmpty() ? "" : accountTokens.get(0).raw;

        if (!validDriverAccounts.isEmpty() && !accountTokens.isEmpty()) {
            AccountToken matchedToken = null;
            outer:
            for (AccountToken token : accountTokens) {
                for (String driverDigits : validDriverAccounts) {
                    if (matchesDriverAccount(token, driverDigits)) {
                        matchedToken = token;
                        break outer;
                    }
                }
            }
            if (matchedToken == null) {
                // Notification explicitly names a different receiving account -> reject!
                return null;
            }
            accountMatched = true;
            matchedOrFirstAccountToken = matchedToken.raw;
        }

        String bankName = BANK_APP_CATALOG.get(cleanPackage);
        if (bankName == null || bankName.isEmpty()) {
            bankName = cleanPackage;
        }

        String formattedAmount = formatVndDots(creditAmount);
        String snippet = buildPrivacySnippet(combined);

        return new ParsedBankNotification(
            cleanPackage,
            bankName,
            creditAmount,
            formattedAmount,
            snippet,
            combined,
            matchedOrFirstAccountToken,
            accountMatched
        );
    }

    /**
     * Matches a parsed bank credit notification against pending orders with {@code amountVnd > 0}.
     *
     * <p>Priority order:
     * <ol>
     *   <li>{@code memo_and_amount}: exact pre-filled QR {@code transferMemo} + exact credit amount.</li>
     *   <li>{@code memo_amount_diff}: exact pre-filled QR {@code transferMemo} even when customer
     *       manually typed a higher (overpaid) or lower (underpaid) amount.</li>
     *   <li>{@code amount_and_order_code}: exact full orderCode, or unique trailing &gt;= 4 alnum token
     *       + exact credit amount.</li>
     *   <li>{@code amount_and_phone}: normalized 9-10 digit customer phone, or unique trailing 6-8 digits
     *       + exact credit amount.</li>
     *   <li>{@code amount_only}: most recent un-suggested pending order with exact credit amount,
     *       setting {@code multipleSameAmount} when &gt;= 2 pending orders share that exact amount.</li>
     * </ol>
     */
    static NotificationMatchResult matchNotificationToPending(
        ParsedBankNotification notif,
        List<PendingCandidate> pendingOrders
    ) {
        if (notif == null || notif.amountVnd <= 0L || pendingOrders == null || pendingOrders.isEmpty()) {
            return null;
        }

        List<PendingCandidate> validPending = new ArrayList<>();
        List<PendingCandidate> sameAmount = new ArrayList<>();
        for (PendingCandidate candidate : pendingOrders) {
            if (candidate == null || candidate.amountVnd <= 0L) continue;
            validPending.add(candidate);
            if (candidate.amountVnd == notif.amountVnd) {
                sameAmount.add(candidate);
            }
        }
        if (validPending.isEmpty()) {
            return null;
        }

        String searchTextNoBalance = prepareSearchText(notif);

        // Priority 0a: Exact pre-filled VietQR transferMemo (including preserved prior memos) + exact credit amount.
        List<PendingCandidate> exactMemoSameAmount = new ArrayList<>();
        for (PendingCandidate candidate : sameAmount) {
            if (containsAnyTransferMemo(searchTextNoBalance, candidate.allTransferMemos)) {
                exactMemoSameAmount.add(candidate);
            }
        }
        if (exactMemoSameAmount.size() == 1) {
            return new NotificationMatchResult(
                exactMemoSameAmount.get(0),
                REASON_MEMO_AND_AMOUNT,
                notif.accountMatched,
                false,
                0L
            );
        }
        if (exactMemoSameAmount.size() > 1) {
            PendingCandidate best = pickMostRecentUnsuggestedFirst(exactMemoSameAmount);
            return best == null ? null : new NotificationMatchResult(
                best,
                REASON_MEMO_AND_AMOUNT,
                notif.accountMatched,
                true,
                0L
            );
        }

        // Priority 0b: Exact pre-filled VietQR transferMemo with different amount (overpaid/underpaid).
        List<PendingCandidate> exactMemoDiffAmount = new ArrayList<>();
        for (PendingCandidate candidate : validPending) {
            if (candidate.amountVnd == notif.amountVnd) continue;
            if (containsAnyTransferMemo(searchTextNoBalance, candidate.allTransferMemos)) {
                exactMemoDiffAmount.add(candidate);
            }
        }
        if (exactMemoDiffAmount.size() == 1) {
            PendingCandidate matched = exactMemoDiffAmount.get(0);
            return new NotificationMatchResult(
                matched,
                REASON_MEMO_AMOUNT_DIFF,
                notif.accountMatched,
                false,
                notif.amountVnd - matched.amountVnd
            );
        }
        if (exactMemoDiffAmount.size() > 1) {
            PendingCandidate best = pickMostRecentUnsuggestedFirst(exactMemoDiffAmount);
            return best == null ? null : new NotificationMatchResult(
                best,
                REASON_MEMO_AMOUNT_DIFF,
                notif.accountMatched,
                true,
                notif.amountVnd - best.amountVnd
            );
        }

        Set<String> candidatePhoneTokens = extractNormalizedPhoneTokens(searchTextNoBalance);

        if (!sameAmount.isEmpty()) {
            // Priority 1a: Exact full orderCode (across all multi-POD codes) + exact credit amount.
            List<PendingCandidate> fullCodeMatches = new ArrayList<>();
            for (PendingCandidate candidate : sameAmount) {
                boolean matchedCode = false;
                for (String code : candidate.allOrderCodes) {
                    String codeAlnum = normalizeAlnum(code);
                    if (codeAlnum.length() < 3) continue;
                    if (containsExactOrderCode(searchTextNoBalance, codeAlnum)) {
                        matchedCode = true;
                        break;
                    }
                }
                if (matchedCode) {
                    fullCodeMatches.add(candidate);
                }
            }
            if (fullCodeMatches.size() == 1) {
                return new NotificationMatchResult(
                    fullCodeMatches.get(0),
                    REASON_AMOUNT_AND_ORDER_CODE,
                    notif.accountMatched,
                    false
                );
            }
            if (fullCodeMatches.size() > 1) {
                PendingCandidate best = pickMostRecentUnsuggestedFirst(fullCodeMatches);
                return best == null ? null : new NotificationMatchResult(
                    best,
                    REASON_AMOUNT_AND_ORDER_CODE,
                    notif.accountMatched,
                    true
                );
            }

            // Priority 1b: Unique trailing orderCode token (>=5 alnum or 4 mixed letter+digit) + exact credit amount.
            Set<String> suffixTokens = extractTrailingCodeTokens(searchTextNoBalance);
            if (!suffixTokens.isEmpty()) {
                List<PendingCandidate> suffixMatches = new ArrayList<>();
                for (PendingCandidate candidate : sameAmount) {
                    boolean matchedSuffix = false;
                    for (String code : candidate.allOrderCodes) {
                        String codeAlnum = normalizeAlnum(code);
                        if (codeAlnum.length() < 4) continue;
                        if (matchesAnyTrailingToken(codeAlnum, suffixTokens)) {
                            matchedSuffix = true;
                            break;
                        }
                    }
                    if (matchedSuffix) {
                        suffixMatches.add(candidate);
                    }
                }
                if (suffixMatches.size() == 1) {
                    return new NotificationMatchResult(
                        suffixMatches.get(0),
                        REASON_AMOUNT_AND_ORDER_CODE,
                        notif.accountMatched,
                        false
                    );
                }
            }

            // Priority 2a: Full normalized customer phone (9-10 digits) + exact credit amount.
            List<PendingCandidate> fullPhoneMatches = new ArrayList<>();
            for (PendingCandidate candidate : sameAmount) {
                String normPhone = normalizeVietnamPhone(candidate.phone);
                if (normPhone.length() < 9) continue;
                if (matchesFullCustomerPhone(searchTextNoBalance, candidatePhoneTokens, normPhone)) {
                    fullPhoneMatches.add(candidate);
                }
            }
            if (fullPhoneMatches.size() == 1) {
                return new NotificationMatchResult(
                    fullPhoneMatches.get(0),
                    REASON_AMOUNT_AND_PHONE,
                    notif.accountMatched,
                    false
                );
            }
            if (fullPhoneMatches.size() > 1) {
                PendingCandidate best = pickMostRecentUnsuggestedFirst(fullPhoneMatches);
                return best == null ? null : new NotificationMatchResult(
                    best,
                    REASON_AMOUNT_AND_PHONE,
                    notif.accountMatched,
                    true
                );
            }

            // Priority 2b: Unique trailing 6-8 customer phone digits + exact credit amount.
            Set<String> trailingPhoneTokens = extractTrailingPhoneDigitTokens(searchTextNoBalance);
            if (!trailingPhoneTokens.isEmpty()) {
                List<PendingCandidate> trailingPhoneMatches = new ArrayList<>();
                for (PendingCandidate candidate : sameAmount) {
                    String normPhone = normalizeVietnamPhone(candidate.phone);
                    if (normPhone.length() < 9) continue;
                    if (matchesAnyTrailingPhoneToken(normPhone, trailingPhoneTokens)) {
                        trailingPhoneMatches.add(candidate);
                    }
                }
                if (trailingPhoneMatches.size() == 1) {
                    return new NotificationMatchResult(
                        trailingPhoneMatches.get(0),
                        REASON_AMOUNT_AND_PHONE,
                        notif.accountMatched,
                        false
                    );
                }
            }

            // Priority 2b-bis: When >= 2 pending orders share the exact same amount, check for a unique
            // standalone 4-digit customer phone tail strictly inside the explicit memo section (e.g. "ND: 2222 ck").
            if (sameAmount.size() >= 2) {
                Set<String> memo4DigitTokens = extractMemoLast4PhoneTokens(searchTextNoBalance);
                if (!memo4DigitTokens.isEmpty()) {
                    List<PendingCandidate> tail4Matches = new ArrayList<>();
                    for (PendingCandidate candidate : sameAmount) {
                        String normPhone = normalizeVietnamPhone(candidate.phone);
                        if (normPhone.length() < 9) continue;
                        String last4 = normPhone.substring(normPhone.length() - 4);
                        if (memo4DigitTokens.contains(last4)) {
                            tail4Matches.add(candidate);
                        }
                    }
                    if (tail4Matches.size() == 1) {
                        return new NotificationMatchResult(
                            tail4Matches.get(0),
                            REASON_AMOUNT_AND_PHONE,
                            notif.accountMatched,
                            false
                        );
                    }
                }
            }
        }

        // Priority 2c: Strong exact full orderCode (>= 6 alnum with letter+digit) uniquely matching 1 pending order
        // even when amount differs (e.g. bank truncated VietQR memo > 25 chars + overpay, or SMS customer overpaid/underpaid with orderCode).
        List<PendingCandidate> codeDiffMatches = new ArrayList<>();
        for (PendingCandidate candidate : validPending) {
            if (candidate.amountVnd == notif.amountVnd) continue;
            boolean matchedStrongCode = false;
            for (String code : candidate.allOrderCodes) {
                String codeAlnum = normalizeAlnum(code);
                if (codeAlnum.length() < 6 || !hasLetterAndDigit(codeAlnum)) continue;
                if (containsExactOrderCode(searchTextNoBalance, codeAlnum)) {
                    matchedStrongCode = true;
                    break;
                }
            }
            if (matchedStrongCode) {
                codeDiffMatches.add(candidate);
            }
        }
        if (codeDiffMatches.size() == 1) {
            PendingCandidate matched = codeDiffMatches.get(0);
            return new NotificationMatchResult(
                matched,
                REASON_ORDER_CODE_AMOUNT_DIFF,
                notif.accountMatched,
                false,
                notif.amountVnd - matched.amountVnd
            );
        }

        // Priority 2d: Full normalized customer phone (9-10 digits) uniquely matching 1 pending order
        // even when amount differs (overpay / underpay / partial transfer; never hijacks combined 2-order transfers
        // because multiple pending orders for the same phone will have phoneDiffMatches.size() >= 2).
        List<PendingCandidate> phoneDiffMatches = new ArrayList<>();
        for (PendingCandidate candidate : validPending) {
            if (candidate.amountVnd == notif.amountVnd) continue;
            String normPhone = normalizeVietnamPhone(candidate.phone);
            if (normPhone.length() < 9) continue;
            if (matchesFullCustomerPhone(searchTextNoBalance, candidatePhoneTokens, normPhone)) {
                phoneDiffMatches.add(candidate);
            }
        }
        if (phoneDiffMatches.size() == 1) {
            PendingCandidate matched = phoneDiffMatches.get(0);
            return new NotificationMatchResult(
                matched,
                REASON_PHONE_AMOUNT_DIFF,
                notif.accountMatched,
                false,
                notif.amountVnd - matched.amountVnd
            );
        }

        if (sameAmount.isEmpty()) {
            return null;
        }

        // Priority 3: Exact credit amount only (most recent un-suggested first).
        PendingCandidate best = pickMostRecentUnsuggestedFirst(sameAmount);
        if (best == null) {
            return null;
        }
        return new NotificationMatchResult(
            best,
            REASON_AMOUNT_ONLY,
            notif.accountMatched,
            sameAmount.size() > 1
        );
    }

    /**
     * Computes a smart non-binding linking hint for an unmatched incoming bank credit:
     * <ol>
     *   <li>Combined multi-order transfer: 2..6 pending orders of the same phone summing exactly to {@code creditAmountVnd}.</li>
     *   <li>Close single order: unique closest pending order within ±20.000đ and ≤25% (e.g. rounding/tip).</li>
     * </ol>
     */
    static UnmatchedCreditSuggestion findSuggestedOrdersForUnmatchedCredit(
        long creditAmountVnd,
        String rawText,
        List<PendingCandidate> pendingOrders
    ) {
        if (creditAmountVnd <= 0L || pendingOrders == null || pendingOrders.isEmpty()) {
            return null;
        }
        List<PendingCandidate> valid = new ArrayList<>();
        for (PendingCandidate c : pendingOrders) {
            if (c != null && !c.id.isEmpty() && c.amountVnd > 0L) {
                valid.add(c);
            }
        }
        if (valid.isEmpty()) {
            return null;
        }

        String foldedText = foldVietnamese(rawText == null ? "" : rawText);
        Set<String> textPhones = extractNormalizedPhoneTokens(foldedText);

        // 1. Group pending orders by normalized customer phone and search for exact-sum subsets (>= 2 orders).
        Map<String, List<PendingCandidate>> byPhone = new LinkedHashMap<>();
        for (PendingCandidate c : valid) {
            String normPhone = normalizeVietnamPhone(c.phone);
            if (normPhone.length() < 9) continue;
            List<PendingCandidate> list = byPhone.get(normPhone);
            if (list == null) {
                list = new ArrayList<>();
                byPhone.put(normPhone, list);
            }
            list.add(c);
        }

        List<PendingCandidate> bestPhoneMatchSubset = null;
        String bestPhoneDisplay = "";
        int exactPhoneGroupHits = 0;
        boolean bestHasTextIdentifier = false;

        for (Map.Entry<String, List<PendingCandidate>> entry : byPhone.entrySet()) {
            List<PendingCandidate> group = entry.getValue();
            if (group.size() < 2) continue;
            // Sort newest first and cap at 6 orders per phone (<= 64 subsets).
            group.sort((a, b) -> Long.compare(b.effectiveTime(), a.effectiveTime()));
            int n = Math.min(group.size(), 6);
            List<PendingCandidate> foundSubset = null;
            int maskLimit = 1 << n;
            for (int mask = 3; mask < maskLimit; mask++) {
                if (Integer.bitCount(mask) < 2) continue;
                long sum = 0L;
                for (int bit = 0; bit < n; bit++) {
                    if ((mask & (1 << bit)) != 0) {
                        sum += group.get(bit).amountVnd;
                    }
                }
                if (sum == creditAmountVnd) {
                    foundSubset = new ArrayList<>();
                    for (int bit = 0; bit < n; bit++) {
                        if ((mask & (1 << bit)) != 0) {
                            foundSubset.add(group.get(bit));
                        }
                    }
                    break;
                }
            }
            if (foundSubset != null) {
                exactPhoneGroupHits++;
                boolean hasIdentifier = matchesFullCustomerPhone(foldedText, textPhones, entry.getKey());
                if (!hasIdentifier) {
                    for (PendingCandidate sub : foundSubset) {
                        for (String code : sub.allOrderCodes) {
                            String codeAlnum = normalizeAlnum(code);
                            if (codeAlnum.length() >= 5 && containsExactOrderCode(foldedText, codeAlnum)) {
                                hasIdentifier = true;
                                break;
                            }
                        }
                        if (hasIdentifier) break;
                    }
                }
                if (bestPhoneMatchSubset == null || (hasIdentifier && !bestHasTextIdentifier)) {
                    bestPhoneMatchSubset = foundSubset;
                    bestPhoneDisplay = entry.getKey();
                    bestHasTextIdentifier = hasIdentifier;
                }
            }
        }

        if (bestPhoneMatchSubset != null && (bestHasTextIdentifier || exactPhoneGroupHits == 1)) {
            List<String> ids = new ArrayList<>(bestPhoneMatchSubset.size());
            for (PendingCandidate c : bestPhoneMatchSubset) {
                ids.add(c.id);
            }
            String label = "Gợi ý gộp " + ids.size() + " đơn của " + bestPhoneDisplay
                + " (tổng đúng " + formatVndDots(creditAmountVnd) + "đ)";
            return new UnmatchedCreditSuggestion(
                UnmatchedCreditSuggestion.KIND_COMBINED_SAME_PHONE,
                ids,
                label,
                creditAmountVnd,
                0L
            );
        }

        // 2. Single closest un-suggested pending order within ±20.000đ and <= 25% of expected amount.
        List<PendingCandidate> closePool = new ArrayList<>();
        for (PendingCandidate c : valid) {
            if (!c.bankMatchSuggested) {
                closePool.add(c);
            }
        }
        if (closePool.isEmpty()) {
            closePool = valid;
        }
        PendingCandidate closest = null;
        long closestAbsDiff = Long.MAX_VALUE;
        boolean tie = false;
        for (PendingCandidate c : closePool) {
            long absDiff = Math.abs(creditAmountVnd - c.amountVnd);
            if (absDiff <= 0L || absDiff > 20_000L || absDiff * 4L > c.amountVnd) {
                continue;
            }
            if (absDiff < closestAbsDiff) {
                closest = c;
                closestAbsDiff = absDiff;
                tie = false;
            } else if (absDiff == closestAbsDiff) {
                tie = true;
            }
        }
        if (closest != null && !tie) {
            long diff = creditAmountVnd - closest.amountVnd;
            String orderTag = !closest.orderCode.isEmpty()
                ? closest.orderCode
                : (!closest.phone.isEmpty() ? closest.phone : "đơn chờ");
            String diffText = diff > 0L
                ? ("dư +" + formatVndDots(diff) + "đ")
                : ("thiếu -" + formatVndDots(-diff) + "đ");
            String label = "Gần khớp " + orderTag + " (" + diffText + ")";
            return new UnmatchedCreditSuggestion(
                UnmatchedCreditSuggestion.KIND_CLOSE_AMOUNT_SINGLE,
                Collections.singletonList(closest.id),
                label,
                closest.amountVnd,
                diff
            );
        }

        return null;
    }

    static String buildPrivacySnippet(String rawText) {
        if (rawText == null) return "";
        String trimmed = Normalizer.normalize(rawText, Normalizer.Form.NFC).trim();
        if (trimmed.isEmpty()) return "";

        // Strip balance clauses BEFORE collapsing newlines so line-1 titles like
        // "Biến động số dư\n+ 155,000 VND" never get merged into a balance pattern.
        String stripped = RAW_BALANCE_PATTERN.matcher(trimmed).replaceAll(" ");

        String[] rawLines = stripped.split("\\r?\\n");
        StringBuilder joined = new StringBuilder();
        for (String rawLine : rawLines) {
            String line = EMPTY_SEPARATORS.matcher(rawLine).replaceAll(" · ");
            line = MULTI_HSPACE.matcher(line).replaceAll(" ").trim();
            line = trimDanglingSeparators(line);
            if (!line.isEmpty()) {
                if (joined.length() > 0) {
                    joined.append(" · ");
                }
                joined.append(line);
            }
        }

        String result = MULTI_SPACE.matcher(joined.toString()).replaceAll(" ").trim();
        result = trimDanglingSeparators(result);
        if (result.length() > MAX_SNIPPET_LENGTH) {
            return result.substring(0, MAX_SNIPPET_LENGTH - 1).trim() + "\u2026";
        }
        return result;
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

    private static String combineTitleAndBody(String title, String text, String bigText) {
        String cleanTitle = title == null ? "" : title.trim();
        String cleanBig = bigText == null ? "" : bigText.trim();
        String cleanText = text == null ? "" : text.trim();
        String bestBody = !cleanBig.isEmpty() ? cleanBig : cleanText;

        if (cleanTitle.isEmpty()) return bestBody;
        if (bestBody.isEmpty()) return cleanTitle;
        if (bestBody.startsWith(cleanTitle)) return bestBody;
        return cleanTitle + "\n" + bestBody;
    }

    private static String extractPreMemo(String foldedBody) {
        Matcher memoMatcher = MEMO_SPLIT_PATTERN.matcher(foldedBody);
        if (memoMatcher.find()) {
            return foldedBody.substring(0, memoMatcher.start());
        }
        return foldedBody;
    }

    private static String extractTransactionHeader(String preMemo) {
        // Some banks (e.g., Techcombank/ACB) append free-text customer memos right after
        // "So du:" / "SD:" / "SDCK:" without an "ND:" label. Once a transaction signal
        // already appeared before the balance clause, truncate at the balance start so
        // trailing memo text (like "thanh toan don hang") cannot falsely trip debit checks.
        Matcher balanceMatcher = FOLDED_BALANCE_PATTERN.matcher(preMemo);
        while (balanceMatcher.find()) {
            String prefix = preMemo.substring(0, balanceMatcher.start());
            if (containsTransactionSignal(prefix)) {
                return prefix;
            }
        }
        return preMemo;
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
        withoutCheckingPhrase = INCOMING_SUCCESS_PHRASE.matcher(withoutCheckingPhrase).replaceAll(" ");
        return HARD_DEBIT_KEYWORD_PATTERN.matcher(withoutCheckingPhrase).find()
            || SOFT_DEBIT_KEYWORD_PATTERN.matcher(withoutCheckingPhrase).find();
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
            String captured = null;
            for (int g = 1; g <= verbMatcher.groupCount(); g++) {
                String candidate = verbMatcher.group(g);
                if (candidate != null && !candidate.isEmpty()) {
                    captured = candidate;
                    break;
                }
            }
            long value = parseDigitsOnlyPositive(captured);
            if (value > 0L && value <= MAX_REASONABLE_VND) {
                return value;
            }
        }
        return 0L;
    }

    private static List<AccountToken> extractReceivingAccountTokens(String foldedSection) {
        List<AccountToken> tokens = new ArrayList<>();
        if (foldedSection == null || foldedSection.trim().isEmpty()) {
            return tokens;
        }
        String withoutDatesTimes = stripDatesAndTimesOnly(foldedSection);
        Set<String> seenKeys = new HashSet<>();

        // 1. Explicitly labeled receiving accounts (TK / STK / Tai khoan / So tai khoan).
        Matcher labeled = LABELED_ACCOUNT_PATTERN.matcher(withoutDatesTimes);
        while (labeled.find()) {
            String before = withoutDatesTimes.substring(0, labeled.start());
            if (SENDER_PREFIX_PATTERN.matcher(before).find()) {
                continue;
            }
            String maskLead = labeled.group(1);
            String maskTrail = labeled.group(2);
            String plainGroup = labeled.group(3);
            if (maskTrail != null && !maskTrail.isEmpty()) {
                String leadDigits = digitsOnly(maskLead);
                String trailDigits = digitsOnly(maskTrail);
                if (trailDigits.length() >= 4) {
                    String raw = leadDigits + "****" + trailDigits;
                    if (seenKeys.add("M:" + leadDigits + ":" + trailDigits)) {
                        tokens.add(new AccountToken(raw, true, leadDigits, trailDigits));
                    }
                }
            } else if (plainGroup != null && !plainGroup.isEmpty()) {
                String digits = digitsOnly(plainGroup);
                if (digits.length() >= 6 && digits.length() <= 23) {
                    if (seenKeys.add("F:" + digits)) {
                        tokens.add(new AccountToken(digits, false, "", digits));
                    }
                }
            }
        }

        // 2. Standalone masked account tokens (e.g., ****2011, xxx2011, 1903****2011).
        Matcher masked = STANDALONE_MASKED_ACCOUNT_PATTERN.matcher(withoutDatesTimes);
        while (masked.find()) {
            String before = withoutDatesTimes.substring(0, masked.start());
            if (SENDER_PREFIX_PATTERN.matcher(before).find()) {
                continue;
            }
            String leadDigits = digitsOnly(masked.group(1));
            String trailDigits = digitsOnly(masked.group(2));
            if (trailDigits.length() >= 4) {
                String raw = leadDigits + "****" + trailDigits;
                if (seenKeys.add("M:" + leadDigits + ":" + trailDigits)) {
                    tokens.add(new AccountToken(raw, true, leadDigits, trailDigits));
                }
            }
        }

        return tokens;
    }

    private static boolean matchesDriverAccount(AccountToken token, String driverDigits) {
        if (token == null || driverDigits == null || driverDigits.length() < 4) {
            return false;
        }
        if (token.masked) {
            String trail = token.trailingOrFullDigits;
            String lead = token.leadingDigits;
            if (trail.length() < 4 || trail.length() > driverDigits.length()) {
                return false;
            }
            if (!driverDigits.endsWith(trail)) {
                return false;
            }
            if (!lead.isEmpty()) {
                if (lead.length() + trail.length() > driverDigits.length()
                    || !driverDigits.startsWith(lead)) {
                    return false;
                }
            }
            return true;
        }

        String candidateDigits = token.trailingOrFullDigits;
        if (candidateDigits.isEmpty()) return false;
        if (candidateDigits.equals(driverDigits)) {
            return true;
        }
        // Handle banks that show only the trailing >= 4 digits of a longer account number.
        if (candidateDigits.length() >= 4
            && candidateDigits.length() < driverDigits.length()
            && driverDigits.endsWith(candidateDigits)) {
            return true;
        }
        // Handle leading-zero padding differences (e.g. 00012342011 vs 12342011).
        String strippedCandidate = stripLeadingZeros(candidateDigits);
        String strippedDriver = stripLeadingZeros(driverDigits);
        return strippedCandidate.length() >= 6 && strippedCandidate.equals(strippedDriver);
    }

    private static String stripLeadingZeros(String digits) {
        int idx = 0;
        while (idx < digits.length() - 1 && digits.charAt(idx) == '0') {
            idx++;
        }
        return digits.substring(idx);
    }

    private static String prepareSearchText(ParsedBankNotification notif) {
        String folded = foldVietnamese(notif.rawCombinedText.replace("\u20AB", " vnd "));
        String noBalance = FOLDED_BALANCE_PATTERN.matcher(folded).replaceAll(" ");
        // Strip the extracted receiving account token from the pre-memo header so the driver's
        // own STK (or phone-based STK) is never mistaken for a customer's orderCode suffix or phone.
        if (!notif.extractedAccountToken.isEmpty()) {
            String acctDigits = digitsOnly(notif.extractedAccountToken);
            String preMemo = extractPreMemo(noBalance);
            String memoPart = noBalance.substring(preMemo.length());
            String cleanedPreMemo = stripNonSenderLabeledAccounts(preMemo);
            if (!acctDigits.isEmpty()) {
                cleanedPreMemo = cleanedPreMemo.replace(acctDigits, " ");
            }
            cleanedPreMemo = STANDALONE_MASKED_ACCOUNT_PATTERN.matcher(cleanedPreMemo).replaceAll(" ");
            noBalance = cleanedPreMemo + memoPart;
        }
        return noBalance;
    }

    private static String stripNonSenderLabeledAccounts(String preMemo) {
        Matcher matcher = LABELED_ACCOUNT_PATTERN.matcher(preMemo);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String before = preMemo.substring(0, matcher.start());
            if (SENDER_PREFIX_PATTERN.matcher(before).find()) {
                matcher.appendReplacement(sb, Matcher.quoteReplacement(matcher.group()));
            } else {
                matcher.appendReplacement(sb, " ");
            }
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /**
     * Checks whether {@code foldedSearchText} contains the structured VietQR {@code transferMemo}
     * (e.g. {@code "5678 - GYA829145 - 16-58-31"} or {@code "5678 - 16-58-31"}), tolerating
     * Vietnamese bank separator rewriting (removing hyphens, collapsing spaces, replacing '-' with
     * spaces/dots/colons) while rejecting false collisions with bank header dates like
     * {@code "29-11-2026 16:58:31"} or substrings inside longer numeric trace IDs.
     */
    static boolean containsTransferMemo(String foldedSearchText, String transferMemo) {
        if (foldedSearchText == null || foldedSearchText.isEmpty()
            || transferMemo == null || transferMemo.trim().isEmpty()) {
            return false;
        }
        String memoUpper = foldVietnamese(transferMemo).toUpperCase(Locale.ROOT).trim();
        String[] rawParts = NON_ALNUM_SPLIT.split(memoUpper);
        List<String> parts = new ArrayList<>();
        int totalAlnumLen = 0;
        for (String part : rawParts) {
            if (part != null && !part.isEmpty()) {
                parts.add(part);
                totalAlnumLen += part.length();
            }
        }
        // Structured memo always has at least 2 tokens and >= 10 alnum chars (e.g. 4 phone + 6 HHmmss).
        if (parts.size() < 2 || totalAlnumLen < 10) {
            return false;
        }

        String cleanedText = FULL_YEAR_DATE_PATTERN.matcher(
            foldVietnamese(foldedSearchText)
        ).replaceAll(" ").toUpperCase(Locale.ROOT);

        StringBuilder regex = new StringBuilder(totalAlnumLen + parts.size() * 16 + 24);
        char firstChar = parts.get(0).charAt(0);
        regex.append(isAsciiDigit(firstChar) ? "(?<!\\d)" : "(?<![A-Z0-9])");
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                regex.append("[\\s\\-_.:/]{0,6}");
            }
            regex.append(Pattern.quote(parts.get(i)));
        }
        String lastPart = parts.get(parts.size() - 1);
        char lastChar = lastPart.charAt(lastPart.length() - 1);
        regex.append(isAsciiDigit(lastChar) ? "(?!\\d)" : "(?![A-Z0-9])");

        return Pattern.compile(regex.toString()).matcher(cleanedText).find();
    }

    static boolean containsAnyTransferMemo(String foldedSearchText, List<String> transferMemos) {
        if (transferMemos == null || transferMemos.isEmpty()) return false;
        for (String memo : transferMemos) {
            if (containsTransferMemo(foldedSearchText, memo)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsExactOrderCode(String foldedText, String codeAlnum) {
        if (foldedText == null || codeAlnum == null || codeAlnum.isEmpty()) return false;
        String upper = foldedText.toUpperCase(Locale.ROOT);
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

    private static Set<String> extractTrailingCodeTokens(String foldedText) {
        String cleaned = stripPhonesDatesAndTimes(foldedText).toUpperCase(Locale.ROOT);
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
            // Require >= 5 chars OR mixed letter+digit for 4-char tokens so bare 4-digit phone tails
            // (e.g. "2222") never falsely hijack another customer's order code (e.g. "SPX222222").
            boolean eligible = token.length() >= 5 || (token.length() == 4 && hasLetterAndDigit(token));
            if (eligible && token.length() <= codeAlnum.length() && codeAlnum.endsWith(token)) {
                return true;
            }
        }
        return false;
    }

    static Set<String> extractMemoLast4PhoneTokens(String foldedText) {
        Set<String> tokens = new LinkedHashSet<>();
        if (foldedText == null || foldedText.isEmpty()) return tokens;
        Matcher memoMatcher = MEMO_SPLIT_PATTERN.matcher(foldedText);
        if (!memoMatcher.find()) {
            return tokens;
        }
        String memoOnly = foldedText.substring(memoMatcher.end());
        if (memoOnly.trim().isEmpty()) {
            return tokens;
        }
        String cleaned = stripPhonesDatesAndTimes(memoOnly).toUpperCase(Locale.ROOT);
        cleaned = AMOUNT_LIKE_UPPER_PATTERN.matcher(cleaned).replaceAll(" ");
        Matcher m = STANDALONE_4_DIGITS_PATTERN.matcher(cleaned);
        while (m.find()) {
            String digits = m.group(1);
            if ("0000".equals(digits)) continue;
            try {
                int num = Integer.parseInt(digits);
                if (num >= 2020 && num <= 2035) continue;
            } catch (NumberFormatException ignored) {
                continue;
            }
            tokens.add(digits);
        }
        return tokens;
    }

    private static Set<String> extractNormalizedPhoneTokens(String foldedText) {
        Set<String> phones = new LinkedHashSet<>();
        if (foldedText == null || foldedText.isEmpty()) return phones;
        String cleaned = stripDatesAndTimesOnly(foldedText);
        Matcher matcher = PHONE_GROUP_TOKEN_PATTERN.matcher(cleaned);
        while (matcher.find()) {
            String digits = digitsOnly(matcher.group());
            String normalized = normalizeVietnamPhone(digits);
            if (normalized.length() >= 9 && normalized.length() <= 10) {
                phones.add(normalized);
                if (normalized.startsWith("0") && normalized.length() == 10) {
                    phones.add(normalized.substring(1));
                }
            }
        }
        return phones;
    }

    private static boolean matchesFullCustomerPhone(
        String foldedText,
        Set<String> candidatePhoneTokens,
        String normalizedCustomerPhone
    ) {
        if (candidatePhoneTokens.contains(normalizedCustomerPhone)) {
            return true;
        }
        String noLeadingZero = normalizedCustomerPhone.startsWith("0")
            ? normalizedCustomerPhone.substring(1)
            : normalizedCustomerPhone;
        if (noLeadingZero.length() >= 9 && candidatePhoneTokens.contains(noLeadingZero)) {
            return true;
        }

        // Also match contiguous phone digits attached to sender name (e.g. NGUYENVANA0912345678),
        // bounded by non-digits so we never match inside a longer transaction trace ID.
        String intlForm = "84" + noLeadingZero;
        if (containsBoundedDigitSequence(foldedText, normalizedCustomerPhone)
            || containsBoundedDigitSequence(foldedText, intlForm)) {
            return true;
        }
        return noLeadingZero.length() >= 9 && containsBoundedDigitSequence(foldedText, noLeadingZero);
    }

    private static boolean containsBoundedDigitSequence(String text, String digitSeq) {
        if (text == null || digitSeq == null || digitSeq.isEmpty()) return false;
        int from = 0;
        while (true) {
            int idx = text.indexOf(digitSeq, from);
            if (idx < 0) return false;
            boolean leftOk = idx == 0 || !isAsciiDigit(text.charAt(idx - 1));
            int end = idx + digitSeq.length();
            boolean rightOk = end >= text.length() || !isAsciiDigit(text.charAt(end));
            if (leftOk && rightOk) {
                return true;
            }
            from = idx + 1;
        }
    }

    private static Set<String> extractTrailingPhoneDigitTokens(String foldedText) {
        Set<String> tokens = new LinkedHashSet<>();
        if (foldedText == null || foldedText.isEmpty()) return tokens;
        String cleaned = stripDatesAndTimesOnly(foldedText).toUpperCase(Locale.ROOT);
        cleaned = AMOUNT_LIKE_UPPER_PATTERN.matcher(cleaned).replaceAll(" ");
        Matcher matcher = PHONE_GROUP_TOKEN_PATTERN.matcher(cleaned);
        while (matcher.find()) {
            String digits = digitsOnly(matcher.group());
            if (digits.length() >= 6 && digits.length() <= 8) {
                tokens.add(digits);
            }
        }
        return tokens;
    }

    private static boolean matchesAnyTrailingPhoneToken(
        String normalizedCustomerPhone,
        Set<String> trailingTokens
    ) {
        for (String token : trailingTokens) {
            if (token.length() >= 6
                && token.length() <= 8
                && token.length() < normalizedCustomerPhone.length()
                && normalizedCustomerPhone.endsWith(token)) {
                return true;
            }
        }
        return false;
    }

    static String normalizeVietnamPhone(String rawPhone) {
        String digits = digitsOnly(rawPhone);
        if (digits.startsWith("84") && digits.length() >= 11) {
            digits = "0" + digits.substring(2);
        }
        return digits;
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
        return stripDatesAndTimesOnly(result);
    }

    private static String stripDatesAndTimesOnly(String text) {
        if (text == null || text.isEmpty()) return "";
        String result = ISO_DATE_PATTERN.matcher(text).replaceAll(" ");
        result = DMY_DATE_PATTERN.matcher(result).replaceAll(" ");
        result = DOTTED_DATE_PATTERN.matcher(result).replaceAll(" ");
        result = COLON_TIME_PATTERN.matcher(result).replaceAll(" ");
        result = H_TIME_PATTERN.matcher(result).replaceAll(" ");
        return result;
    }

    private static String trimDanglingSeparators(String input) {
        String s = input == null ? "" : input.trim();
        while (!s.isEmpty()) {
            char first = s.charAt(0);
            if (first == '.' || first == '|' || first == ';' || first == ',' || first == '\u00B7') {
                s = s.substring(1).trim();
            } else {
                break;
            }
        }
        while (!s.isEmpty()) {
            char last = s.charAt(s.length() - 1);
            if (last == '|' || last == ';' || last == ',' || last == '\u00B7') {
                s = s.substring(0, s.length() - 1).trim();
            } else {
                break;
            }
        }
        return s;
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

    private static String digitsOnly(String input) {
        if (input == null || input.isEmpty()) return "";
        return NON_DIGITS.matcher(input).replaceAll("");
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

    private static boolean isAsciiDigit(char ch) {
        return ch >= '0' && ch <= '9';
    }

    private static long parseDigitsOnlyPositive(String raw) {
        if (raw == null || raw.isEmpty()) return 0L;
        String digits = digitsOnly(raw);
        if (digits.isEmpty() || digits.length() > 12) return 0L;
        try {
            long value = Long.parseLong(digits);
            return value > 0L ? value : 0L;
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }
}
