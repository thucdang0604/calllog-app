import 'dart:io';

import 'package:call_log_manager/models/call_log_entry.dart';
import 'package:call_log_manager/models/scanned_barcode_item.dart';
import 'package:call_log_manager/providers/call_log_provider.dart';
import 'package:call_log_manager/screens/shift_summary_screen.dart';
import 'package:call_log_manager/screens/simple_home_screen.dart';
import 'package:call_log_manager/services/app_settings_service.dart';
import 'package:call_log_manager/services/shift_summary_service.dart';
import 'package:call_log_manager/widgets/home/home_utilities_tab.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';

const _mainChannel = MethodChannel('call_log_manager');
const _updatesChannel = MethodChannel('call_log_manager_updates');
const _eventsChannel = MethodChannel('call_log_manager_events');

TestDefaultBinaryMessenger get _messenger =>
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

Widget _withCompactKeyboard(Widget home) {
  return MaterialApp(
    builder: (context, child) => MediaQuery(
      data: MediaQuery.of(
        context,
      ).copyWith(viewInsets: const EdgeInsets.only(bottom: 280)),
      child: child!,
    ),
    home: home,
  );
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  // Fixed deterministic anchor: Thursday, 26 Nov 2026 17:30 local time.
  final anchorNow = DateTime(2026, 11, 26, 17, 30);

  int ts(int year, int month, int day, [int hour = 10, int minute = 0]) =>
      DateTime(year, month, day, hour, minute).millisecondsSinceEpoch;

  List<Map<String, dynamic>> samplePayments() => <Map<String, dynamic>>[
    // Today - received (confirmed)
    {
      'id': 'p_today_recv',
      'channel': 'zalo',
      'phone': '0901111111',
      'amount': '250.000',
      'status': 'received',
      'smsStatus': '',
      'sentAt': ts(2026, 11, 26, 9, 0),
      'receivedAt': ts(2026, 11, 26, 9, 30),
      'orderCode': 'GHN001',
      'message': 'Khách đã ck',
    },
    // Today - done (confirmed, fallback timestamp via doneAt)
    {
      'id': 'p_today_done',
      'channel': 'sms',
      'phone': '0902222222',
      'amount': '150.000 đ',
      'status': 'done',
      'smsStatus': 'sent',
      'sentAt': ts(2026, 11, 25, 18, 0),
      'receivedAt': 0,
      'updatedAt': 0,
      'doneAt': ts(2026, 11, 26, 11, 15),
      'orderCode': 'GHN002',
      'message': 'Chốt đơn xong',
    },
    // Today - pending
    {
      'id': 'p_today_pend',
      'channel': 'sms',
      'phone': '0903333333',
      'amount': '120.000',
      'status': 'pending',
      'smsStatus': 'sent',
      'sentAt': ts(2026, 11, 26, 13, 0),
      'orderCode': 'GHN003',
      'message': 'Chờ khách chuyển',
    },
    // Today - 0đ order
    {
      'id': 'p_today_zero',
      'channel': 'sms',
      'phone': '0904444444',
      'amount': '0',
      'status': 'pending',
      'smsStatus': 'simulated',
      'sentAt': ts(2026, 11, 26, 14, 0),
      'orderCode': 'SPX000',
      'message': 'Đơn 0đ gửi bảo vệ',
    },
    // Today - failed SMS (not trackable -> must be excluded)
    {
      'id': 'p_today_failed',
      'channel': 'sms',
      'phone': '0905555555',
      'amount': '999.000',
      'status': 'pending',
      'smsStatus': 'failed',
      'sentAt': ts(2026, 11, 26, 15, 0),
      'orderCode': 'FAIL01',
    },
    // 3 days ago (23/11) - received (within 7 days & this month)
    {
      'id': 'p_3d_recv',
      'channel': 'zalo',
      'phone': '0906666666',
      'amount': '500.000',
      'status': 'received',
      'receivedAt': ts(2026, 11, 23, 12, 0),
      'orderCode': 'GHN004',
    },
    // 6 days ago (20/11) - pending (exact inclusive boundary of 7 days)
    {
      'id': 'p_6d_pend',
      'channel': 'zalo',
      'phone': '0907777777',
      'amount': '80.000',
      'status': 'pending',
      'sentAt': ts(2026, 11, 20, 8, 0),
      'orderCode': 'GHN005',
    },
    // 10 days ago (16/11) - done + 0đ (this month only, outside 7 days)
    {
      'id': 'p_10d_done',
      'channel': 'sms',
      'phone': '0908888888',
      'amount': '300.000',
      'status': 'done',
      'smsStatus': 'sent',
      'receivedAt': ts(2026, 11, 16, 10, 0),
      'orderCode': 'GHN006',
    },
    {
      'id': 'p_10d_zero',
      'channel': 'zalo',
      'phone': '0908888889',
      'amount': '0 đ',
      'status': 'done',
      'receivedAt': ts(2026, 11, 16, 11, 0),
      'orderCode': 'SPX002',
    },
    // Previous month (28/10) -> must be excluded from all 3 periods
    {
      'id': 'p_prev_month',
      'channel': 'zalo',
      'phone': '0909999999',
      'amount': '1.000.000',
      'status': 'done',
      'receivedAt': ts(2026, 10, 28, 10, 0),
      'orderCode': 'OLD01',
    },
  ];

  List<ScannedBarcodeItem> sampleBarcodes() => <ScannedBarcodeItem>[
    ScannedBarcodeItem(
      id: 'b1',
      code: 'GHN001',
      format: 'Code 128',
      timestamp: ts(2026, 11, 26, 8, 30),
    ),
    ScannedBarcodeItem(
      id: 'b2',
      code: 'GHN002',
      format: 'Code 128',
      timestamp: ts(2026, 11, 26, 9, 45),
    ),
    ScannedBarcodeItem(
      id: 'b3',
      code: 'GHN004',
      format: 'QR',
      timestamp: ts(2026, 11, 23, 11, 0),
    ),
    ScannedBarcodeItem(
      id: 'b4',
      code: 'GHN006',
      format: 'Code 128',
      timestamp: ts(2026, 11, 10, 10, 0),
    ),
    ScannedBarcodeItem(
      id: 'b5',
      code: 'OLD01',
      format: 'Code 128',
      timestamp: ts(2026, 10, 31, 23, 59),
    ),
  ];

  List<CallLogEntry> sampleCalls() => <CallLogEntry>[
    CallLogEntry(
      id: 1,
      number: '0901111111',
      duration: 35,
      timestamp: ts(2026, 11, 26, 9, 10),
      callType: 2,
    ),
    CallLogEntry(
      id: 2,
      number: '0902222222',
      duration: 20,
      timestamp: ts(2026, 11, 26, 10, 20),
      callType: 1,
    ),
    CallLogEntry(
      id: 3,
      number: '0903333333',
      duration: 0,
      timestamp: ts(2026, 11, 26, 12, 0),
      callType: 3,
    ),
    CallLogEntry(
      id: 4,
      number: '0906666666',
      duration: 42,
      timestamp: ts(2026, 11, 22, 15, 0),
      callType: 2,
    ),
    CallLogEntry(
      id: 5,
      number: '0908888888',
      duration: 18,
      timestamp: ts(2026, 11, 5, 11, 0),
      callType: 2,
    ),
    CallLogEntry(
      id: 6,
      number: '0909999999',
      duration: 12,
      timestamp: ts(2026, 10, 20, 9, 0),
      callType: 2,
    ),
  ];

  ShiftSummaryService makeInjectedService({
    PaymentRecordsLoader? loadPayments,
    BarcodeHistoryLoader? loadBarcodes,
    CallLogsLoader? loadCalls,
  }) {
    return ShiftSummaryService(
      loadPayments: loadPayments ?? () async => samplePayments(),
      loadBarcodes: loadBarcodes ?? () async => sampleBarcodes(),
      loadCalls: loadCalls ?? () async => sampleCalls(),
      nowProvider: () => anchorNow,
    );
  }

  tearDown(() {
    _messenger.setMockMethodCallHandler(_mainChannel, null);
    _messenger.setMockMethodCallHandler(_updatesChannel, null);
    _messenger.setMockMethodCallHandler(_eventsChannel, null);
    _messenger.setMockMethodCallHandler(SystemChannels.platform, null);
  });

  group('ShiftSummaryService aggregation', () {
    test('aggregates Today, 7 Days, and This Month accurately with 0đ & 7-day buckets', () async {
      final service = makeInjectedService();

      final today = await service.loadReport(ShiftPeriod.today);
      expect(today.scannedParcelsCount, 2);
      expect(today.deliveryCallsCount, 3);
      expect(today.confirmedTransferVnd, 400000); // 250k + 150k
      expect(today.confirmedTransferCount, 2);
      expect(today.pendingTransferVnd, 120000);
      expect(today.pendingTransferCount, 1);
      expect(today.zeroOrderCount, 1);
      expect(today.totalTrackableOrdersCount, 4);

      final last7 = await service.loadReport(ShiftPeriod.last7Days);
      expect(last7.scannedParcelsCount, 3); // 2 today + 1 on 23/11
      expect(last7.deliveryCallsCount, 4); // 3 today + 1 on 22/11
      expect(last7.confirmedTransferVnd, 900000); // 400k + 500k
      expect(last7.confirmedTransferCount, 3);
      expect(last7.pendingTransferVnd, 200000); // 120k + 80k
      expect(last7.pendingTransferCount, 2);
      expect(last7.zeroOrderCount, 1);

      final month = await service.loadReport(ShiftPeriod.thisMonth);
      expect(month.scannedParcelsCount, 4); // excludes 31/10
      expect(month.deliveryCallsCount, 5); // excludes 20/10
      expect(month.confirmedTransferVnd, 1200000); // 900k + 300k
      expect(month.confirmedTransferCount, 4);
      expect(month.pendingTransferVnd, 200000);
      expect(month.pendingTransferCount, 2);
      expect(month.zeroOrderCount, 2); // today 0đ + 16/11 0đ

      // 7-day daily series always covers 20/11 .. 26/11 (7 consecutive days).
      expect(today.dailySeries.length, 7);
      expect(today.dailySeries.first.date, DateTime(2026, 11, 20));
      expect(today.dailySeries.first.shortDate, '20/11');
      expect(today.dailySeries.first.weekdayLabel, 'T6');
      expect(today.dailySeries.first.label, 'T6 20/11');
      expect(today.dailySeries.last.date, DateTime(2026, 11, 26));
      expect(today.dailySeries.last.shortDate, '26/11');
      expect(today.dailySeries.last.weekdayLabel, 'T5');
      expect(today.dailySeries.last.confirmedVnd, 400000);
      expect(today.dailySeries.last.parcelCount, 2);

      // Bucket index 3 is 23/11 (Monday = T2).
      final nov23 = today.dailySeries[3];
      expect(nov23.date, DateTime(2026, 11, 23));
      expect(nov23.weekdayLabel, 'T2');
      expect(nov23.confirmedVnd, 500000);
      expect(nov23.parcelCount, 1);
    });

    test('gracefully handles missing call-log permission and loader errors without crashing', () async {
      _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
        switch (call.method) {
          case 'hasPermission':
            return false;
          case 'getPaymentTrackingRecords':
            return <dynamic>[];
          case 'loadBarcodeHistoryJson':
            return '[]';
          default:
            return null;
        }
      });

      final service = ShiftSummaryService(nowProvider: () => anchorNow);
      final report = await service.loadReport(ShiftPeriod.today);
      expect(report.deliveryCallsCount, 0);
      expect(report.callLogPermissionMissing, isTrue);
      expect(report.scannedParcelsCount, 0);
      expect(report.confirmedTransferVnd, 0);

      final throwingService = ShiftSummaryService(
        loadPayments: () async => throw StateError('disk error'),
        loadBarcodes: () async => throw StateError('barcode error'),
        loadCalls: () async => throw PlatformException(code: 'PERMISSION_DENIED'),
        nowProvider: () => anchorNow,
      );
      final safeReport = await throwingService.loadReport(ShiftPeriod.today);
      expect(safeReport.deliveryCallsCount, 0);
      expect(safeReport.callLogPermissionMissing, isTrue);
      expect(safeReport.confirmedTransferVnd, 0);
      expect(safeReport.dailySeries.length, 7);
    });
  });

  group('calculateCashSettlement', () {
    test('handles positive cash to submit, balanced zero, and transfer-exceeds-COD cases', () {
      final positive = calculateCashSettlement(3500000, 1250000);
      expect(positive.cashToSubmitVnd, 2250000);
      expect(positive.status, CashSettlementStatus.needSubmitCash);
      expect(positive.excessTransferVnd, 0);

      final balanced = calculateCashSettlement(1250000, 1250000);
      expect(balanced.cashToSubmitVnd, 0);
      expect(balanced.status, CashSettlementStatus.balanced);
      expect(balanced.excessTransferVnd, 0);

      final negative = calculateCashSettlement(800000, 1250000);
      expect(negative.cashToSubmitVnd, -450000);
      expect(negative.status, CashSettlementStatus.transferExceedsCod);
      expect(negative.excessTransferVnd, 450000);

      final zeroBoth = calculateCashSettlement(0, 0);
      expect(zeroBoth.cashToSubmitVnd, 0);
      expect(zeroBoth.status, CashSettlementStatus.balanced);

      // Negative COD input clamps to 0 safely.
      final clamped = calculateCashSettlement(-100000, 50000);
      expect(clamped.totalAppCodVnd, 0);
      expect(clamped.cashToSubmitVnd, -50000);
      expect(clamped.status, CashSettlementStatus.transferExceedsCod);
    });
  });

  group('buildShiftTextSummary & buildShiftCsv', () {
    test('buildShiftTextSummary formats Vietnamese Zalo report with and without COD', () async {
      final report = await makeInjectedService().loadReport(ShiftPeriod.today);

      final noCod = buildShiftTextSummary(report);
      expect(noCod, contains('TỔNG KẾT CA GIAO HÀNG (Hôm nay · 26/11/2026)'));
      expect(noCod, contains('Kiện đã quét: 2 kiện'));
      expect(noCod, contains('Cuộc gọi giao hàng: 3 cuộc'));
      expect(noCod, contains('Đã vào TK: 400.000 đ (2 đơn)'));
      expect(noCod, contains('Khách chờ CK: 120.000 đ (1 đơn)'));
      expect(noCod, contains('Đơn 0đ: 1 đơn'));
      expect(noCod, isNot(contains('QUYẾT TOÁN NỘP BƯU CỤC')));

      final withCash = buildShiftTextSummary(report, totalAppCodVnd: 1500000);
      expect(withCash, contains('Tổng COD app hãng: 1.500.000 đ'));
      expect(withCash, contains('Trừ khách đã CK: 400.000 đ'));
      expect(withCash, contains('Tiền mặt cần nộp trạm: 1.100.000 đ'));

      final withBalanced = buildShiftTextSummary(report, totalAppCodVnd: 400000);
      expect(withBalanced, contains('Tiền mặt cần nộp trạm: 0 đ (Khớp đủ)'));

      final withExcess = buildShiftTextSummary(report, totalAppCodVnd: 250000);
      expect(withExcess, contains('Cảnh báo: Tiền CK vượt tổng COD 150.000 đ'));
    });

    test('escapeCsvCell and buildShiftCsv quote RFC-4180 chars and neutralize formula injection', () {
      expect(escapeCsvCell('=SUM(A1:A2)'), "'=SUM(A1:A2)");
      expect(escapeCsvCell('+84901234567'), "'+84901234567");
      expect(escapeCsvCell('-1+1'), "'-1+1");
      expect(escapeCsvCell('@cmd'), "'@cmd");
      expect(escapeCsvCell('\t=1+1'), "'\t=1+1");
      expect(escapeCsvCell('\r=1+1'), "\"'\r=1+1\"");
      expect(escapeCsvCell('  =HYPERLINK("a","b")'), "\"'  =HYPERLINK(\"\"a\"\",\"\"b\"\")\"");
      expect(escapeCsvCell('Khách A, tầng 3 "gấp"'), '"Khách A, tầng 3 ""gấp"""');
      expect(escapeCsvCell('GHN001'), 'GHN001');

      final service = ShiftSummaryService(nowProvider: () => anchorNow);
      final report = service.aggregate(
        period: ShiftPeriod.today,
        now: anchorNow,
        barcodes: const [],
        calls: const [],
        rawPayments: <Map<String, dynamic>>[
          {
            'id': 'inj_1',
            'channel': 'zalo',
            'phone': '+84901234567',
            'amount': '250.000',
            'status': 'received',
            'receivedAt': ts(2026, 11, 26, 10, 0),
            'orderCode': '=CMD|" /C calc"!A0',
            'message': 'Giao "nhanh", @SUM(1+1)',
          },
          {
            'id': 'inj_2',
            'channel': 'sms',
            'phone': '0902222222',
            'amount': '100.000',
            'status': 'pending',
            'smsStatus': 'sent',
            'sentAt': ts(2026, 11, 26, 9, 0),
            'orderCode': '-GHN,99',
            'message': '\t=1+2',
          },
        ],
      );

      final csv = buildShiftCsv(report, totalAppCodVnd: 500000);
      expect(csv, contains('Muc,Gia tri,Ghi chu'));
      expect(csv, contains('Da vao tai khoan (VND),250000,1 don'));
      expect(csv, contains('Tong COD app hang (VND),500000,'));
      expect(csv, contains('Tien mat can nop tram (VND),250000,Can nop tien mat'));
      // Formula payloads must be neutralized with leading single quote.
      expect(csv, contains("'+84901234567"));
      expect(csv, contains("\"'=CMD|\"\" /C calc\"\"!A0\""));
      expect(csv, contains('"Giao ""nhanh"", @SUM(1+1)"'));
      expect(csv, contains("'\t=1+2"));
      expect(csv, contains("\"'-GHN,99\""));
    });
  });

  group('ShiftSummaryScreen widget & layout tests', () {
    testWidgets(
      'period switching, live COD cash subtraction, Copy Zalo, CSV fallback, and CustomPainter chart work cleanly',
      (tester) async {
        tester.view.physicalSize = const Size(400, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        String? lastClipboardText;
        _messenger.setMockMethodCallHandler(SystemChannels.platform, (call) async {
          if (call.method == 'Clipboard.setData') {
            lastClipboardText = (call.arguments as Map)['text'] as String?;
            return null;
          }
          if (call.method == 'Clipboard.getData') {
            return <String, dynamic>{'text': lastClipboardText};
          }
          return null;
        });

        // Simulate native share unavailable so CSV falls back to clipboard cleanly.
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async => null);

        final tempDir = Directory.systemTemp.createTempSync('h31_csv_test_');
        addTearDown(() {
          if (tempDir.existsSync()) {
            tempDir.deleteSync(recursive: true);
          }
        });

        await tester.pumpWidget(
          MaterialApp(
            home: ShiftSummaryScreen(
              service: makeInjectedService(),
              tempDirectoryProvider: () => tempDir,
            ),
          ),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        // Today KPIs
        expect(
          find.descendant(
            of: find.byKey(const ValueKey('kpi_scanned_parcels')),
            matching: find.text('2'),
          ),
          findsOneWidget,
        );
        expect(
          find.descendant(
            of: find.byKey(const ValueKey('kpi_delivery_calls')),
            matching: find.text('3'),
          ),
          findsOneWidget,
        );
        expect(
          find.descendant(
            of: find.byKey(const ValueKey('kpi_confirmed_transfer')),
            matching: find.text('400.000 đ'),
          ),
          findsOneWidget,
        );
        expect(
          find.descendant(
            of: find.byKey(const ValueKey('kpi_pending_transfer')),
            matching: find.text('120.000 đ'),
          ),
          findsOneWidget,
        );
        expect(
          find.descendant(
            of: find.byKey(const ValueKey('kpi_zero_orders')),
            matching: find.text('1 đơn'),
          ),
          findsOneWidget,
        );

        // CustomPainter 7-day bar chart rendered & metric toggle switches cleanly.
        final chartFinder = find.byKey(const ValueKey('shift_7day_bar_chart'));
        expect(chartFinder, findsOneWidget);
        final customPaint = tester.widget<CustomPaint>(chartFinder);
        expect(customPaint.painter, isA<ShiftBarChartPainter>());
        expect((customPaint.painter as ShiftBarChartPainter).showParcels, isFalse);

        await tester.ensureVisible(find.byKey(const ValueKey('chart_metric_parcels')));
        await tester.tap(find.byKey(const ValueKey('chart_metric_parcels')));
        await tester.pumpAndSettle();
        expect(
          (tester.widget<CustomPaint>(chartFinder).painter as ShiftBarChartPainter)
              .showParcels,
          isTrue,
        );

        // COD calculator live subtraction: strips non-digits and updates cash to submit.
        final codField = find.byKey(const ValueKey('shift_cod_input'));
        await tester.ensureVisible(codField);
        await tester.enterText(codField, '1.500.000 đ');
        await tester.pumpAndSettle();
        expect(tester.widget<TextField>(codField).controller?.text, '1.500.000');
        expect(
          find.descendant(
            of: find.byKey(const ValueKey('shift_cash_settlement_result')),
            matching: find.text('1.100.000 đ'),
          ),
          findsOneWidget,
        );

        // Enter COD smaller than confirmed transfers -> warning state.
        await tester.enterText(codField, '250000');
        await tester.pumpAndSettle();
        expect(find.textContaining('Tiền CK vượt tổng COD 150.000 đ'), findsOneWidget);

        // Enter exact matching COD -> balanced 0 đ.
        await tester.enterText(codField, '400000');
        await tester.pumpAndSettle();
        expect(find.textContaining('Khớp đủ'), findsOneWidget);

        // Restore positive COD and test Copy Zalo button.
        await tester.enterText(codField, '1500000');
        await tester.pumpAndSettle();

        final copyZaloBtn = find.byKey(const ValueKey('shift_copy_zalo_btn'));
        await tester.ensureVisible(copyZaloBtn);
        await tester.tap(copyZaloBtn);
        await tester.pumpAndSettle();
        expect(lastClipboardText, contains('TỔNG KẾT CA GIAO HÀNG'));
        expect(lastClipboardText, contains('Tiền mặt cần nộp trạm: 1.100.000 đ'));
        expect(find.textContaining('Đã sao chép tóm tắt ca'), findsOneWidget);

        // Allow the copy SnackBar to dismiss before tapping the adjacent CSV button.
        await tester.pump(const Duration(seconds: 3));
        await tester.pumpAndSettle();

        // Test CSV export writes temp file and falls back to clipboard cleanly.
        final csvBtn = find.byKey(const ValueKey('shift_export_csv_btn'));
        await tester.ensureVisible(csvBtn);
        await tester.tap(csvBtn);
        await tester.pumpAndSettle();
        expect(lastClipboardText, contains('Muc,Gia tri,Ghi chu'));
        expect(lastClipboardText, contains('Tien mat can nop tram (VND),1100000'));
        final writtenFiles = tempDir
            .listSync()
            .whereType<File>()
            .where((f) => f.path.endsWith('.csv'))
            .toList();
        expect(writtenFiles.length, 1);
        expect(writtenFiles.first.readAsStringSync(), contains('GHN001'));

        // Switch period to 7 ngày -> KPIs update cleanly.
        await tester.drag(find.byType(ListView), const Offset(0, 400));
        await tester.pumpAndSettle();
        await tester.tap(find.byKey(const ValueKey('shift_period_7days')));
        await tester.pumpAndSettle();
        expect(
          find.descendant(
            of: find.byKey(const ValueKey('kpi_confirmed_transfer')),
            matching: find.text('900.000 đ'),
          ),
          findsOneWidget,
        );

        // Switch period to Tháng này -> KPIs update cleanly.
        await tester.tap(find.byKey(const ValueKey('shift_period_month')));
        await tester.pumpAndSettle();
        expect(
          find.descendant(
            of: find.byKey(const ValueKey('kpi_confirmed_transfer')),
            matching: find.text('1.200.000 đ'),
          ),
          findsOneWidget,
        );
        expect(
          find.descendant(
            of: find.byKey(const ValueKey('kpi_zero_orders')),
            matching: find.text('2 đơn'),
          ),
          findsOneWidget,
        );
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'ShiftSummaryScreen has zero overflow at 360x640 with 280dp soft keyboard open',
      (tester) async {
        tester.view.physicalSize = const Size(360, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        await tester.pumpWidget(
          _withCompactKeyboard(
            ShiftSummaryScreen(service: makeInjectedService()),
          ),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        // Scroll to COD input with keyboard open and type a large amount.
        final listScroll = find.byType(Scrollable).first;
        await tester.scrollUntilVisible(
          find.byKey(const ValueKey('shift_cod_input')),
          180,
          scrollable: listScroll,
        );
        await tester.enterText(
          find.byKey(const ValueKey('shift_cod_input')),
          '25000000',
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        // Scroll down through 7-day chart and export action buttons.
        await tester.scrollUntilVisible(
          find.byKey(const ValueKey('shift_7day_bar_chart')),
          180,
          scrollable: listScroll,
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        await tester.scrollUntilVisible(
          find.byKey(const ValueKey('shift_export_csv_btn')),
          180,
          scrollable: listScroll,
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'HomeUtilitiesTab and HomeDeliveryTab expose 1-tap navigation to ShiftSummaryScreen',
      (tester) async {
        tester.view.physicalSize = const Size(360, 740);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        // 1. Direct HomeUtilitiesTab entry callback test.
        var openedFromUtilities = false;
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          switch (call.method) {
            case 'getAppSettings':
              return <String, dynamic>{'autoCheckUpdateEnabled': false};
            case 'isCallLogDefaultSmsApp':
            case 'isFloatingWindowVisible':
            case 'isFakeGpsRunning':
            case 'isMockLocationEnabled':
              return false;
            case 'hasPermission':
            case 'hasCallRecordingPermissions':
            case 'hasOverlayPermission':
            case 'isIgnoringBatteryOptimizations':
              return true;
            case 'getCallLogs':
            case 'getCallRecordings':
            case 'getPaymentTrackingRecords':
              return <dynamic>[];
            case 'getCallRecordingPlaybackState':
              return <String, dynamic>{
                'status': 'idle',
                'positionMs': 0,
                'durationMs': 0,
              };
            case 'getDisplayCallCount':
              return 4;
            case 'loadBarcodeHistoryJson':
              return '[]';
            default:
              return null;
          }
        });
        _messenger.setMockMethodCallHandler(_updatesChannel, (_) async => null);
        _messenger.setMockMethodCallHandler(_eventsChannel, (_) async => null);
        await AppSettingsService.load(force: true);

        await tester.pumpWidget(
          MaterialApp(
            home: Scaffold(
              body: HomeUtilitiesTab(
                onOpenBarcodeScanner: () {},
                onOpenShiftSummary: () => openedFromUtilities = true,
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();
        final utilitiesCard = find.byKey(
          const ValueKey('utilities_shift_summary_card'),
        );
        await tester.scrollUntilVisible(
          utilitiesCard,
          220,
          scrollable: find.byType(Scrollable).first,
        );
        expect(find.text('Tổng kết ca & Nộp tiền bưu cục'), findsOneWidget);
        await tester.tap(utilitiesCard);
        await tester.pumpAndSettle();
        expect(openedFromUtilities, isTrue);

        // 2. Full SimpleHomeScreen delivery tab quick-access opens ShiftSummaryScreen.
        await tester.pumpWidget(
          ChangeNotifierProvider<CallLogProvider>(
            create: (_) => CallLogProvider(),
            child: const MaterialApp(home: SimpleHomeScreen()),
          ),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        final deliveryBtn = find.byKey(
          const ValueKey('delivery_shift_summary_btn'),
        );
        expect(deliveryBtn, findsOneWidget);
        await tester.tap(deliveryBtn);
        await tester.pumpAndSettle();
        expect(find.byType(ShiftSummaryScreen), findsOneWidget);
        expect(find.text('Tổng kết ca & Nộp tiền'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );
  });
}
