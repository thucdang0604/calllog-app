import 'package:flutter/services.dart';

import '../models/call_log_entry.dart';
import '../models/scanned_barcode_item.dart';
import '../screens/payment_reconciliation_screen.dart';
import 'barcode_scanner_service.dart';
import 'call_log_service.dart';
import 'native_call_log_service.dart';

/// Time period filter for the shift summary & local analytics screen.
enum ShiftPeriod {
  today,
  last7Days,
  thisMonth,
}

extension ShiftPeriodLabel on ShiftPeriod {
  String get label {
    switch (this) {
      case ShiftPeriod.today:
        return 'Hôm nay';
      case ShiftPeriod.last7Days:
        return '7 ngày';
      case ShiftPeriod.thisMonth:
        return 'Tháng này';
    }
  }

  String get asciiLabel {
    switch (this) {
      case ShiftPeriod.today:
        return 'Hom nay';
      case ShiftPeriod.last7Days:
        return '7 ngay';
      case ShiftPeriod.thisMonth:
        return 'Thang nay';
    }
  }
}

/// Settlement comparison between carrier-app total COD and confirmed customer transfers.
enum CashSettlementStatus {
  needSubmitCash,
  balanced,
  transferExceedsCod,
}

class CashSettlementResult {
  const CashSettlementResult({
    required this.totalAppCodVnd,
    required this.confirmedTransferVnd,
    required this.cashToSubmitVnd,
    required this.status,
  });

  final int totalAppCodVnd;
  final int confirmedTransferVnd;
  final int cashToSubmitVnd;
  final CashSettlementStatus status;

  /// Positive overflow amount when confirmed transfers exceed entered COD.
  int get excessTransferVnd => cashToSubmitVnd < 0 ? -cashToSubmitVnd : 0;
}

/// Computes how much cash the shipper must hand over to the post office / station.
CashSettlementResult calculateCashSettlement(
  int totalAppCodVnd,
  int confirmedTransferVnd,
) {
  final safeCod = totalAppCodVnd < 0 ? 0 : totalAppCodVnd;
  final safeTransfer = confirmedTransferVnd < 0 ? 0 : confirmedTransferVnd;
  final cashToSubmit = safeCod - safeTransfer;

  final CashSettlementStatus status;
  if (cashToSubmit > 0) {
    status = CashSettlementStatus.needSubmitCash;
  } else if (cashToSubmit == 0) {
    status = CashSettlementStatus.balanced;
  } else {
    status = CashSettlementStatus.transferExceedsCod;
  }

  return CashSettlementResult(
    totalAppCodVnd: safeCod,
    confirmedTransferVnd: safeTransfer,
    cashToSubmitVnd: cashToSubmit,
    status: status,
  );
}

/// One calendar day bucket in the 7-day trend bar chart.
class ShiftDailyPoint {
  const ShiftDailyPoint({
    required this.date,
    required this.label,
    required this.weekdayLabel,
    required this.shortDate,
    required this.confirmedVnd,
    required this.parcelCount,
    this.confirmedCount = 0,
  });

  final DateTime date;
  final String label;
  final String weekdayLabel;
  final String shortDate;
  final int confirmedVnd;
  final int parcelCount;
  final int confirmedCount;
}

/// Normalized payment tracking item parsed from native storage maps.
class ShiftPaymentItem {
  const ShiftPaymentItem({
    required this.id,
    required this.channel,
    required this.phone,
    required this.orderCode,
    required this.amountRaw,
    required this.amountValue,
    required this.status,
    required this.smsStatus,
    required this.sentAt,
    required this.createdAt,
    required this.receivedAt,
    required this.updatedAt,
    required this.doneAt,
    required this.message,
  });

  final String id;
  final String channel;
  final String phone;
  final String orderCode;
  final String amountRaw;
  final int amountValue;
  final String status;
  final String smsStatus;
  final int sentAt;
  final int createdAt;
  final int receivedAt;
  final int updatedAt;
  final int doneAt;
  final String message;

  bool get isPending => status == 'pending';
  bool get isReceived => status == 'received';
  bool get isDone => status == 'done';
  bool get isConfirmed => isReceived || isDone;

  bool get isTrackable =>
      channel == 'zalo' ||
      smsStatus == 'sent' ||
      smsStatus == 'simulated' ||
      smsStatus.isEmpty;

  /// Mirrors PaymentReconciliationScreen's effectiveReceivedAt fallback order.
  int get effectiveReceivedAt {
    if (receivedAt > 0) return receivedAt;
    if (updatedAt > 0) return updatedAt;
    if (doneAt > 0) return doneAt;
    if (createdAt > 0) return createdAt;
    return sentAt;
  }

  /// Effective timestamp for pending or 0-VND orders.
  int get effectiveSentAt {
    if (sentAt > 0) return sentAt;
    if (createdAt > 0) return createdAt;
    if (updatedAt > 0) return updatedAt;
    if (receivedAt > 0) return receivedAt;
    return doneAt;
  }

  /// Canonical timestamp used to bucket this record into a shift period.
  int get effectiveTimestamp =>
      isConfirmed ? effectiveReceivedAt : effectiveSentAt;

  String get statusLabel {
    switch (status) {
      case 'received':
        return 'Đã nhận';
      case 'done':
        return 'Đã xong';
      case 'pending':
        return 'Chờ CK';
      default:
        return status;
    }
  }

  factory ShiftPaymentItem.fromMap(Map<dynamic, dynamic> map) {
    final rawAmount = map['amount']?.toString() ?? '';
    return ShiftPaymentItem(
      id: map['id']?.toString() ?? '',
      channel: (map['channel']?.toString() ?? 'sms').trim().toLowerCase(),
      phone: map['phone']?.toString() ?? '',
      orderCode: map['orderCode']?.toString() ?? '',
      amountRaw: rawAmount,
      amountValue: parsePaymentAmountVnd(rawAmount),
      status: (map['status']?.toString() ?? 'pending').trim().toLowerCase(),
      smsStatus: (map['smsStatus']?.toString() ?? '').trim().toLowerCase(),
      sentAt: _asInt(map['sentAt']),
      createdAt: _asInt(map['createdAt']),
      receivedAt: _asInt(map['receivedAt']),
      updatedAt: _asInt(map['updatedAt']),
      doneAt: _asInt(map['doneAt']),
      message: map['message']?.toString() ?? '',
    );
  }

  static int _asInt(dynamic value) {
    if (value is int) return value;
    if (value is num) return value.toInt();
    if (value is String) return int.tryParse(value.trim()) ?? 0;
    return 0;
  }
}

/// Complete offline shift analytics & settlement report for a selected period.
class ShiftSummaryReport {
  const ShiftSummaryReport({
    required this.period,
    required this.generatedAt,
    required this.rangeStart,
    required this.rangeEnd,
    required this.scannedParcelsCount,
    required this.deliveryCallsCount,
    required this.confirmedTransferVnd,
    required this.confirmedTransferCount,
    required this.pendingTransferVnd,
    required this.pendingTransferCount,
    required this.zeroOrderCount,
    required this.dailySeries,
    this.periodPayments = const <ShiftPaymentItem>[],
    this.callLogPermissionMissing = false,
  });

  final ShiftPeriod period;
  final DateTime generatedAt;
  final DateTime rangeStart;
  final DateTime rangeEnd;
  final int scannedParcelsCount;
  final int deliveryCallsCount;
  final int confirmedTransferVnd;
  final int confirmedTransferCount;
  final int pendingTransferVnd;
  final int pendingTransferCount;
  final int zeroOrderCount;
  final List<ShiftDailyPoint> dailySeries;
  final List<ShiftPaymentItem> periodPayments;
  final bool callLogPermissionMissing;

  int get totalTrackableOrdersCount =>
      confirmedTransferCount + pendingTransferCount + zeroOrderCount;

  int get totalTransferVnd => confirmedTransferVnd + pendingTransferVnd;

  String get formattedDateRange {
    switch (period) {
      case ShiftPeriod.today:
        return _formatDateDmy(generatedAt);
      case ShiftPeriod.last7Days:
        final endInclusive = rangeEnd.subtract(const Duration(days: 1));
        return '${_formatDayMonth(rangeStart)} - ${_formatDateDmy(endInclusive)}';
      case ShiftPeriod.thisMonth:
        final month = generatedAt.month.toString().padLeft(2, '0');
        return 'Tháng $month/${generatedAt.year}';
    }
  }
}

typedef PaymentRecordsLoader = Future<List<Map<String, dynamic>>> Function();
typedef BarcodeHistoryLoader = Future<List<ScannedBarcodeItem>> Function();
typedef CallLogsLoader = Future<List<CallLogEntry>> Function();
typedef NowProvider = DateTime Function();

/// Pure, 100% offline shift analytics & post-office settlement aggregation service.
class ShiftSummaryService {
  ShiftSummaryService({
    PaymentRecordsLoader? loadPayments,
    BarcodeHistoryLoader? loadBarcodes,
    CallLogsLoader? loadCalls,
    NowProvider? nowProvider,
    MethodChannel? channel,
  }) : _loadPayments = loadPayments,
       _loadBarcodes = loadBarcodes,
       _loadCalls = loadCalls,
       _nowProvider = nowProvider ?? DateTime.now,
       _channel = channel ?? const MethodChannel('call_log_manager');

  static const int defaultCallLogFetchLimit = 1000;

  final PaymentRecordsLoader? _loadPayments;
  final BarcodeHistoryLoader? _loadBarcodes;
  final CallLogsLoader? _loadCalls;
  final NowProvider _nowProvider;
  final MethodChannel _channel;

  /// Computes inclusive [start] and exclusive [end] local boundaries for [period].
  static ({DateTime start, DateTime end}) rangeForPeriod(
    ShiftPeriod period,
    DateTime reference,
  ) {
    final todayStart = DateTime(reference.year, reference.month, reference.day);
    final tomorrowStart = DateTime(
      reference.year,
      reference.month,
      reference.day + 1,
    );

    switch (period) {
      case ShiftPeriod.today:
        return (start: todayStart, end: tomorrowStart);
      case ShiftPeriod.last7Days:
        return (
          start: DateTime(reference.year, reference.month, reference.day - 6),
          end: tomorrowStart,
        );
      case ShiftPeriod.thisMonth:
        return (
          start: DateTime(reference.year, reference.month, 1),
          end: DateTime(reference.year, reference.month + 1, 1),
        );
    }
  }

  /// Loads raw data from local storage/channels and computes [ShiftSummaryReport].
  Future<ShiftSummaryReport> loadReport(ShiftPeriod period) async {
    final now = _nowProvider();
    var callLogPermissionMissing = false;

    final results = await Future.wait<dynamic>([
      _fetchPaymentsSafe(),
      _fetchBarcodesSafe(),
      _fetchCallsSafe(
        onPermissionMissing: () => callLogPermissionMissing = true,
      ),
    ]);

    return aggregate(
      period: period,
      rawPayments: results[0] as List<Map<String, dynamic>>,
      barcodes: results[1] as List<ScannedBarcodeItem>,
      calls: results[2] as List<CallLogEntry>,
      now: now,
      callLogPermissionMissing: callLogPermissionMissing,
    );
  }

  /// Pure deterministic aggregation suitable for unit testing without platform plugins.
  ShiftSummaryReport aggregate({
    required ShiftPeriod period,
    required List<Map<String, dynamic>> rawPayments,
    required List<ScannedBarcodeItem> barcodes,
    required List<CallLogEntry> calls,
    DateTime? now,
    bool callLogPermissionMissing = false,
  }) {
    final reference = now ?? _nowProvider();
    final range = rangeForPeriod(period, reference);
    final startMs = range.start.millisecondsSinceEpoch;
    final endMs = range.end.millisecondsSinceEpoch;

    final parsedPayments = rawPayments
        .map(ShiftPaymentItem.fromMap)
        .where((item) => item.isTrackable)
        .toList(growable: false);

    var confirmedTransferVnd = 0;
    var confirmedTransferCount = 0;
    var pendingTransferVnd = 0;
    var pendingTransferCount = 0;
    var zeroOrderCount = 0;
    final periodPayments = <ShiftPaymentItem>[];

    for (final item in parsedPayments) {
      final ts = item.effectiveTimestamp;
      if (!_inRangeMs(ts, startMs, endMs)) continue;
      periodPayments.add(item);

      if (item.amountValue == 0) {
        zeroOrderCount++;
      } else if (item.isConfirmed) {
        confirmedTransferVnd += item.amountValue;
        confirmedTransferCount++;
      } else if (item.isPending) {
        pendingTransferVnd += item.amountValue;
        pendingTransferCount++;
      }
    }

    periodPayments.sort(
      (a, b) => b.effectiveTimestamp.compareTo(a.effectiveTimestamp),
    );

    var scannedParcelsCount = 0;
    for (final barcode in barcodes) {
      if (_inRangeMs(barcode.timestamp, startMs, endMs)) {
        scannedParcelsCount++;
      }
    }

    var deliveryCallsCount = 0;
    for (final call in calls) {
      if (_inRangeMs(call.timestamp, startMs, endMs)) {
        deliveryCallsCount++;
      }
    }

    final dailySeries = _buildSevenDaySeries(
      reference: reference,
      payments: parsedPayments,
      barcodes: barcodes,
    );

    return ShiftSummaryReport(
      period: period,
      generatedAt: reference,
      rangeStart: range.start,
      rangeEnd: range.end,
      scannedParcelsCount: scannedParcelsCount,
      deliveryCallsCount: deliveryCallsCount,
      confirmedTransferVnd: confirmedTransferVnd,
      confirmedTransferCount: confirmedTransferCount,
      pendingTransferVnd: pendingTransferVnd,
      pendingTransferCount: pendingTransferCount,
      zeroOrderCount: zeroOrderCount,
      dailySeries: dailySeries,
      periodPayments: List<ShiftPaymentItem>.unmodifiable(periodPayments),
      callLogPermissionMissing: callLogPermissionMissing,
    );
  }

  List<ShiftDailyPoint> _buildSevenDaySeries({
    required DateTime reference,
    required List<ShiftPaymentItem> payments,
    required List<ScannedBarcodeItem> barcodes,
  }) {
    final buckets = <DateTime>[
      for (var offset = 6; offset >= 0; offset--)
        DateTime(reference.year, reference.month, reference.day - offset),
    ];

    final confirmedVndByDay = List<int>.filled(7, 0);
    final confirmedCountByDay = List<int>.filled(7, 0);
    final parcelsByDay = List<int>.filled(7, 0);

    final firstDayStartMs = buckets.first.millisecondsSinceEpoch;
    final lastDayEndMs = DateTime(
      reference.year,
      reference.month,
      reference.day + 1,
    ).millisecondsSinceEpoch;

    int bucketIndexFor(int timestampMs) {
      if (!_inRangeMs(timestampMs, firstDayStartMs, lastDayEndMs)) return -1;
      final dt = DateTime.fromMillisecondsSinceEpoch(timestampMs);
      for (var i = 0; i < buckets.length; i++) {
        final b = buckets[i];
        if (dt.year == b.year && dt.month == b.month && dt.day == b.day) {
          return i;
        }
      }
      return -1;
    }

    for (final item in payments) {
      if (!item.isConfirmed || item.amountValue <= 0) continue;
      final idx = bucketIndexFor(item.effectiveReceivedAt);
      if (idx >= 0) {
        confirmedVndByDay[idx] += item.amountValue;
        confirmedCountByDay[idx]++;
      }
    }

    for (final barcode in barcodes) {
      final idx = bucketIndexFor(barcode.timestamp);
      if (idx >= 0) {
        parcelsByDay[idx]++;
      }
    }

    return List<ShiftDailyPoint>.unmodifiable(
      List<ShiftDailyPoint>.generate(7, (i) {
        final day = buckets[i];
        final weekday = _vietnameseWeekday(day.weekday);
        final shortDate = _formatDayMonth(day);
        return ShiftDailyPoint(
          date: day,
          label: '$weekday $shortDate',
          weekdayLabel: weekday,
          shortDate: shortDate,
          confirmedVnd: confirmedVndByDay[i],
          parcelCount: parcelsByDay[i],
          confirmedCount: confirmedCountByDay[i],
        );
      }),
    );
  }

  Future<List<Map<String, dynamic>>> _fetchPaymentsSafe() async {
    try {
      if (_loadPayments != null) {
        return await _loadPayments();
      }
      final dynamic raw = await _channel.invokeMethod<dynamic>(
        'getPaymentTrackingRecords',
      );
      if (raw is! List) return const <Map<String, dynamic>>[];
      return raw
          .whereType<Map<dynamic, dynamic>>()
          .map((item) => Map<String, dynamic>.from(item))
          .toList(growable: false);
    } catch (_) {
      return const <Map<String, dynamic>>[];
    }
  }

  Future<List<ScannedBarcodeItem>> _fetchBarcodesSafe() async {
    try {
      if (_loadBarcodes != null) {
        return await _loadBarcodes();
      }
      return await BarcodeScannerService.loadHistory();
    } catch (_) {
      return const <ScannedBarcodeItem>[];
    }
  }

  Future<List<CallLogEntry>> _fetchCallsSafe({
    required VoidCallback onPermissionMissing,
  }) async {
    try {
      if (_loadCalls != null) {
        return await _loadCalls();
      }
      final hasPermission = await CallLogService().hasPermission();
      if (!hasPermission) {
        onPermissionMissing();
        return const <CallLogEntry>[];
      }
      return await NativeCallLogService.getCallLogs(
        limit: defaultCallLogFetchLimit,
      );
    } on PlatformException catch (e) {
      if (e.code == 'PERMISSION_DENIED') {
        onPermissionMissing();
      }
      return const <CallLogEntry>[];
    } catch (_) {
      return const <CallLogEntry>[];
    }
  }

  static bool _inRangeMs(int timestampMs, int startMs, int endMs) {
    if (timestampMs <= 0) return false;
    return timestampMs >= startMs && timestampMs < endMs;
  }
}

/// Builds a crisp Vietnamese shift report ready to paste into Zalo / Telegram.
String buildShiftTextSummary(
  ShiftSummaryReport report, {
  int? totalAppCodVnd,
}) {
  final buffer = StringBuffer()
    ..writeln(
      'TỔNG KẾT CA GIAO HÀNG (${report.period.label} · ${report.formattedDateRange})',
    )
    ..writeln('- Kiện đã quét: ${report.scannedParcelsCount} kiện')
    ..writeln('- Cuộc gọi giao hàng: ${report.deliveryCallsCount} cuộc')
    ..writeln(
      '- Đã vào TK: ${formatVndAmount(report.confirmedTransferVnd)} '
      '(${report.confirmedTransferCount} đơn)',
    )
    ..writeln(
      '- Khách chờ CK: ${formatVndAmount(report.pendingTransferVnd)} '
      '(${report.pendingTransferCount} đơn)',
    )
    ..writeln('- Đơn 0đ: ${report.zeroOrderCount} đơn');

  if (totalAppCodVnd != null && totalAppCodVnd >= 0) {
    final settlement = calculateCashSettlement(
      totalAppCodVnd,
      report.confirmedTransferVnd,
    );
    buffer
      ..writeln('--- QUYẾT TOÁN NỘP BƯU CỤC ---')
      ..writeln(
        '- Tổng COD app hãng: ${formatVndAmount(settlement.totalAppCodVnd)}',
      )
      ..writeln(
        '- Trừ khách đã CK: ${formatVndAmount(settlement.confirmedTransferVnd)}',
      );
    switch (settlement.status) {
      case CashSettlementStatus.needSubmitCash:
        buffer.writeln(
          '- Tiền mặt cần nộp trạm: ${formatVndAmount(settlement.cashToSubmitVnd)}',
        );
      case CashSettlementStatus.balanced:
        buffer.writeln('- Tiền mặt cần nộp trạm: 0 đ (Khớp đủ)');
      case CashSettlementStatus.transferExceedsCod:
        buffer.writeln(
          '- Cảnh báo: Tiền CK vượt tổng COD ${formatVndAmount(settlement.excessTransferVnd)}',
        );
    }
  }

  return buffer.toString().trimRight();
}

/// Neutralizes spreadsheet formula injection in text cells and applies RFC 4180 quoting.
///
/// Any text cell whose first character (or first non-space character) is one of
/// `=`, `+`, `-`, `@`, `\t`, or `\r` is prefixed with a single quote (`'`).
String escapeCsvCell(String raw) {
  var safe = raw;
  if (_needsFormulaNeutralization(safe)) {
    safe = "'$safe";
  }
  final needsQuoting =
      safe.contains(',') ||
      safe.contains('"') ||
      safe.contains('\n') ||
      safe.contains('\r');
  if (!needsQuoting) {
    return safe;
  }
  final escapedQuotes = safe.replaceAll('"', '""');
  return '"$escapedQuotes"';
}

bool _needsFormulaNeutralization(String value) {
  if (value.isEmpty) return false;
  if (_isDangerousCsvLeadCodeUnit(value.codeUnitAt(0))) {
    return true;
  }
  final trimmedLeft = value.trimLeft();
  if (trimmedLeft.isNotEmpty &&
      _isDangerousCsvLeadCodeUnit(trimmedLeft.codeUnitAt(0))) {
    return true;
  }
  return false;
}

bool _isDangerousCsvLeadCodeUnit(int codeUnit) {
  return codeUnit == 0x3D || // '='
      codeUnit == 0x2B || // '+'
      codeUnit == 0x2D || // '-'
      codeUnit == 0x40 || // '@'
      codeUnit == 0x09 || // '\t'
      codeUnit == 0x0D; // '\r'
}

/// Builds a UTF-8 CSV shift settlement sheet with summary KPIs, optional COD
/// reconciliation, and itemized transfer records for the selected period.
String buildShiftCsv(
  ShiftSummaryReport report, {
  int? totalAppCodVnd,
}) {
  final lines = <String>[
    'Muc,Gia tri,Ghi chu',
    [
      escapeCsvCell('Ky bao cao'),
      escapeCsvCell('${report.period.label} (${report.formattedDateRange})'),
      escapeCsvCell(_formatDateTimeDmyHm(report.generatedAt)),
    ].join(','),
    [
      escapeCsvCell('Kien da quet'),
      '${report.scannedParcelsCount}',
      escapeCsvCell('kien'),
    ].join(','),
    [
      escapeCsvCell('Cuoc goi giao hang'),
      '${report.deliveryCallsCount}',
      escapeCsvCell('cuoc'),
    ].join(','),
    [
      escapeCsvCell('Da vao tai khoan (VND)'),
      '${report.confirmedTransferVnd}',
      escapeCsvCell('${report.confirmedTransferCount} don'),
    ].join(','),
    [
      escapeCsvCell('Khach cho chuyen khoan (VND)'),
      '${report.pendingTransferVnd}',
      escapeCsvCell('${report.pendingTransferCount} don'),
    ].join(','),
    [
      escapeCsvCell('Don 0d'),
      '${report.zeroOrderCount}',
      escapeCsvCell('don'),
    ].join(','),
  ];

  if (totalAppCodVnd != null && totalAppCodVnd >= 0) {
    final settlement = calculateCashSettlement(
      totalAppCodVnd,
      report.confirmedTransferVnd,
    );
    final statusNote = switch (settlement.status) {
      CashSettlementStatus.needSubmitCash => 'Can nop tien mat',
      CashSettlementStatus.balanced => 'Khop du',
      CashSettlementStatus.transferExceedsCod => 'Tien CK vuot tong COD',
    };
    lines.add(
      [
        escapeCsvCell('Tong COD app hang (VND)'),
        '${settlement.totalAppCodVnd}',
        '',
      ].join(','),
    );
    lines.add(
      [
        escapeCsvCell('Tien mat can nop tram (VND)'),
        '${settlement.cashToSubmitVnd}',
        escapeCsvCell(statusNote),
      ].join(','),
    );
  }

  lines.add('');
  lines.add('STT,Thoi gian,Kenh,So dien thoai,Ma don,Trang thai,So tien (VND),Ghi chu');
  for (var i = 0; i < report.periodPayments.length; i++) {
    final item = report.periodPayments[i];
    final timeStr = item.effectiveTimestamp > 0
        ? _formatDateTimeDmyHm(
            DateTime.fromMillisecondsSinceEpoch(item.effectiveTimestamp),
          )
        : '';
    lines.add(
      [
        '${i + 1}',
        escapeCsvCell(timeStr),
        escapeCsvCell(item.channel),
        escapeCsvCell(item.phone),
        escapeCsvCell(item.orderCode),
        escapeCsvCell(item.statusLabel),
        '${item.amountValue}',
        escapeCsvCell(item.message),
      ].join(','),
    );
  }

  return lines.join('\n');
}

String _vietnameseWeekday(int weekday) {
  switch (weekday) {
    case DateTime.monday:
      return 'T2';
    case DateTime.tuesday:
      return 'T3';
    case DateTime.wednesday:
      return 'T4';
    case DateTime.thursday:
      return 'T5';
    case DateTime.friday:
      return 'T6';
    case DateTime.saturday:
      return 'T7';
    case DateTime.sunday:
      return 'CN';
    default:
      return '';
  }
}

String _formatDayMonth(DateTime dt) {
  final day = dt.day.toString().padLeft(2, '0');
  final month = dt.month.toString().padLeft(2, '0');
  return '$day/$month';
}

String _formatDateDmy(DateTime dt) {
  return '${_formatDayMonth(dt)}/${dt.year}';
}

String _formatDateTimeDmyHm(DateTime dt) {
  final hour = dt.hour.toString().padLeft(2, '0');
  final minute = dt.minute.toString().padLeft(2, '0');
  return '${_formatDateDmy(dt)} $hour:$minute';
}
