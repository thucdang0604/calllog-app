import 'dart:async';
import 'dart:io';

import 'package:call_log_manager/screens/payment_reconciliation_screen.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

const _mainChannel = MethodChannel('call_log_manager');
const _paymentEventsChannelName = 'call_log_manager/payment_tracking_events';

const _oneByOnePng = <int>[
  0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D,
  0x49, 0x48, 0x44, 0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
  0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4, 0x89, 0x00, 0x00, 0x00,
  0x0A, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9C, 0x63, 0x00, 0x01, 0x00, 0x00,
  0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4, 0x00, 0x00, 0x00, 0x00, 0x49,
  0x45, 0x4E, 0x44, 0xAE, 0x42, 0x60, 0x82,
];

TestDefaultBinaryMessenger get _messenger =>
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

Widget _withKeyboardInsets(Widget home) {
  return MaterialApp(
    builder: (context, child) => MediaQuery(
      data: MediaQuery.of(context).copyWith(
        viewInsets: const EdgeInsets.only(bottom: 280),
      ),
      child: child!,
    ),
    home: home,
  );
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  tearDown(() {
    _messenger.setMockMethodCallHandler(_mainChannel, null);
    _messenger.setMockMethodCallHandler(
      const MethodChannel(_paymentEventsChannelName),
      null,
    );
  });

  group('parsePaymentAmountVnd & formatVndAmount', () {
    test('parsePaymentAmountVnd handles formatted, empty, and invalid inputs safely', () {
      expect(parsePaymentAmountVnd('155.000'), 155000);
      expect(parsePaymentAmountVnd('1,250,000 đ'), 1250000);
      expect(parsePaymentAmountVnd(' 2.500.000 VND '), 2500000);
      expect(parsePaymentAmountVnd('00050000'), 50000);
      expect(parsePaymentAmountVnd('0'), 0);
      expect(parsePaymentAmountVnd('0đ'), 0);
      expect(parsePaymentAmountVnd(''), 0);
      expect(parsePaymentAmountVnd('   '), 0);
      expect(parsePaymentAmountVnd('abc'), 0);
      expect(parsePaymentAmountVnd('---'), 0);
      expect(parsePaymentAmountVnd('-50.000'), 0);
      expect(
        parsePaymentAmountVnd('9999999999999999999999999999999999'),
        0,
      );
    });

    test('formatVndAmount formats VND amounts with dot separators', () {
      expect(formatVndAmount(0), '0 đ');
      expect(formatVndAmount(500), '500 đ');
      expect(formatVndAmount(1000), '1.000 đ');
      expect(formatVndAmount(155000), '155.000 đ');
      expect(formatVndAmount(1250000), '1.250.000 đ');
      expect(formatVndAmount(1000000000), '1.000.000.000 đ');
      expect(formatVndAmount(-50000), '-50.000 đ');
    });
  });

  group('H1.3 Live Money Totals', () {
    testWidgets(
      'computes pending and today received totals (received + done with fallback timestamps) and updates on channel/search filter changes',
      (tester) async {
        tester.view.physicalSize = const Size(420, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final now = DateTime.now();
        final todayNoonMs = DateTime(
          now.year,
          now.month,
          now.day,
          12,
        ).millisecondsSinceEpoch;
        final yesterdayNoonMs = DateTime(
          now.year,
          now.month,
          now.day - 1,
          12,
        ).millisecondsSinceEpoch;

        final records = <Map<String, dynamic>>[
          {
            'id': 'p_sms',
            'channel': 'sms',
            'phone': '0901111111',
            'amount': '150.000',
            'createdAt': todayNoonMs,
            'sentAt': todayNoonMs,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'GHN001',
            'imagePath': '',
          },
          {
            'id': 'p_zalo',
            'channel': 'zalo',
            'phone': '0902222222',
            'amount': '250.000',
            'createdAt': todayNoonMs,
            'sentAt': todayNoonMs,
            'status': 'pending',
            'deliveryStatus': 'sent_confirmed',
            'orderCode': 'SPX002',
            'imagePath': '',
          },
          // Confirmed received today via receivedAt
          {
            'id': 'r_sms_today',
            'channel': 'sms',
            'phone': '0903333333',
            'amount': '300.000',
            'createdAt': yesterdayNoonMs,
            'sentAt': yesterdayNoonMs,
            'receivedAt': todayNoonMs,
            'status': 'received',
            'smsStatus': 'sent',
            'orderCode': 'GHN003',
            'imagePath': '',
          },
          // Confirmed done today via updatedAt fallback (receivedAt == 0)
          {
            'id': 'd_zalo_today_fallback',
            'channel': 'zalo',
            'phone': '0904444444',
            'amount': '180.000',
            'createdAt': yesterdayNoonMs,
            'receivedAt': 0,
            'updatedAt': todayNoonMs,
            'status': 'done',
            'deliveryStatus': 'sent_confirmed',
            'orderCode': 'SPX004',
            'imagePath': '',
          },
          // Confirmed done today via createdAt fallback (receivedAt == 0, updatedAt == 0)
          {
            'id': 'd_sms_today_created_fallback',
            'channel': 'sms',
            'phone': '0905555555',
            'amount': '120.000',
            'createdAt': todayNoonMs,
            'receivedAt': 0,
            'status': 'done',
            'smsStatus': 'sent',
            'orderCode': 'GHN005',
            'imagePath': '',
          },
          // Received yesterday -> must NOT be included in today's total
          {
            'id': 'r_sms_yesterday',
            'channel': 'sms',
            'phone': '0906666666',
            'amount': '900.000',
            'createdAt': todayNoonMs,
            'receivedAt': yesterdayNoonMs,
            'status': 'received',
            'smsStatus': 'sent',
            'orderCode': 'GHN006',
            'imagePath': '',
          },
        ];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          if (call.method == 'getPaymentTrackingRecords') return records;
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        // All channels: pending = 150k + 250k = 400k (2 orders),
        // received today = 300k + 180k + 120k = 600k (excluding 900k from yesterday).
        expect(find.text('Chờ nhận: 2 đơn · 400.000 đ'), findsOneWidget);
        expect(find.text('Đã nhận hôm nay: 600.000 đ'), findsOneWidget);

        // Filter by Zalo: pending = 250k (1 order), received today = 180k
        await tester.tap(find.widgetWithText(ChoiceChip, 'Zalo'));
        await tester.pumpAndSettle();
        expect(find.text('Chờ nhận: 1 đơn · 250.000 đ'), findsOneWidget);
        expect(find.text('Đã nhận hôm nay: 180.000 đ'), findsOneWidget);

        // Filter by SMS: pending = 150k (1 order), received today = 300k + 120k = 420k
        await tester.tap(find.widgetWithText(ChoiceChip, 'SMS'));
        await tester.pumpAndSettle();
        expect(find.text('Chờ nhận: 1 đơn · 150.000 đ'), findsOneWidget);
        expect(find.text('Đã nhận hôm nay: 420.000 đ'), findsOneWidget);

        // Reset channel to All and filter by search query "GHN003"
        await tester.tap(find.widgetWithText(ChoiceChip, 'Tất cả kênh'));
        await tester.pumpAndSettle();
        await tester.enterText(
          find.byKey(const ValueKey('payment_search_field')),
          'GHN003',
        );
        await tester.pumpAndSettle();
        expect(find.text('Chờ nhận: 0 đơn · 0 đ'), findsOneWidget);
        expect(find.text('Đã nhận hôm nay: 300.000 đ'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );
  });

  group('H1.3 Batch POD Export', () {
    testWidgets(
      'hides batch button when received records have no images, and counts only received records with images',
      (tester) async {
        tester.view.physicalSize = const Size(420, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final tempDir = Directory.systemTemp.createTempSync('h13_pod_count_');
        addTearDown(() {
          if (tempDir.existsSync()) tempDir.deleteSync(recursive: true);
        });
        final pod1 = File('${tempDir.path}/pod1.png')
          ..writeAsBytesSync(_oneByOnePng);

        var records = <Map<String, dynamic>>[
          {
            'id': 'rec_no_img',
            'channel': 'sms',
            'phone': '0911111111',
            'amount': '100.000',
            'sentAt': 1700000010000,
            'status': 'received',
            'smsStatus': 'sent',
            'orderCode': 'GHN1',
            'imagePath': '',
          },
          // Pending with image -> must NOT count for Đã nhận batch export
          {
            'id': 'pend_with_img',
            'channel': 'sms',
            'phone': '0922222222',
            'amount': '200.000',
            'sentAt': 1700000020000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'GHN2',
            'imagePath': pod1.path,
          },
        ];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          if (call.method == 'getPaymentTrackingRecords') return records;
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        await tester.tap(find.text('Đã nhận').first);
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('batch_export_pods_button')),
          findsNothing,
        );

        // Add one received record with image -> button shows (1), ignoring the no-image record
        records = [
          ...records,
          {
            'id': 'rec_with_img',
            'channel': 'zalo',
            'phone': '0933333333',
            'amount': '350.000',
            'sentAt': 1700000030000,
            'status': 'received',
            'deliveryStatus': 'sent_confirmed',
            'orderCode': 'SPX3',
            'imagePath': pod1.path,
          },
        ];
        await tester.tap(find.byTooltip('Làm mới'));
        await tester.pumpAndSettle();

        expect(find.text('Lưu tất cả POD & Hoàn tất (1)'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'confirmation dialog, spinner state, filtered ids, markDone toggle, and partial failure SnackBar work end-to-end',
      (tester) async {
        tester.view.physicalSize = const Size(420, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final tempDir = Directory.systemTemp.createTempSync('h13_pod_flow_');
        addTearDown(() {
          if (tempDir.existsSync()) tempDir.deleteSync(recursive: true);
        });
        final pod1 = File('${tempDir.path}/pod1.png')
          ..writeAsBytesSync(_oneByOnePng);
        final pod2 = File('${tempDir.path}/pod2.png')
          ..writeAsBytesSync(_oneByOnePng);
        final pod3 = File('${tempDir.path}/pod3.png')
          ..writeAsBytesSync(_oneByOnePng);

        final calls = <MethodCall>[];
        Completer<Map<String, dynamic>>? pendingBatchCompleter;
        final records = <Map<String, dynamic>>[
          {
            'id': 'rec_sms_pod_1',
            'channel': 'sms',
            'phone': '0901000001',
            'amount': '150.000',
            'sentAt': 1700000030000,
            'status': 'received',
            'smsStatus': 'sent',
            'orderCode': 'GHN101',
            'imagePath': pod1.path,
          },
          {
            'id': 'rec_sms_pod_2',
            'channel': 'sms',
            'phone': '0901000002',
            'amount': '220.000',
            'sentAt': 1700000020000,
            'status': 'received',
            'smsStatus': 'sent',
            'orderCode': 'GHN102',
            'imagePath': pod2.path,
          },
          {
            'id': 'rec_zalo_pod_3',
            'channel': 'zalo',
            'phone': '0901000003',
            'amount': '310.000',
            'sentAt': 1700000010000,
            'status': 'received',
            'deliveryStatus': 'sent_confirmed',
            'orderCode': 'SPX103',
            'imagePath': pod3.path,
          },
          {
            'id': 'rec_sms_no_pod',
            'channel': 'sms',
            'phone': '0901000004',
            'amount': '90.000',
            'sentAt': 1700000005000,
            'status': 'received',
            'smsStatus': 'sent',
            'orderCode': 'GHN104',
            'imagePath': '',
          },
        ];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'getPaymentTrackingRecords') {
            return records;
          }
          if (call.method == 'batchExportPaymentPods') {
            return pendingBatchCompleter!.future;
          }
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        await tester.tap(find.text('Đã nhận').first);
        await tester.pumpAndSettle();

        // 3 exportable PODs out of 4 received records
        expect(find.text('Lưu tất cả POD & Hoàn tất (3)'), findsOneWidget);

        // Filter to SMS only -> only 2 exportable PODs visible
        await tester.tap(find.widgetWithText(ChoiceChip, 'SMS'));
        await tester.pumpAndSettle();
        expect(find.text('Lưu tất cả POD & Hoàn tất (2)'), findsOneWidget);

        // Tap batch button -> confirmation dialog clarifies active filter and defaults markDone = true
        await tester.tap(find.byKey(const ValueKey('batch_export_pods_button')));
        await tester.pumpAndSettle();
        expect(find.textContaining('2 ảnh POD'), findsWidgets);
        expect(find.textContaining('bộ lọc'), findsOneWidget);
        expect(
          find.text('Tự chuyển sang Đã xong sau khi lưu thành công'),
          findsOneWidget,
        );
        final checkboxBefore = tester.widget<CheckboxListTile>(
          find.byKey(const ValueKey('batch_export_mark_done_checkbox')),
        );
        expect(checkboxBefore.value, isTrue);

        // Uncheck markDone -> confirm sends ONLY the 2 filtered SMS IDs with markDone = false
        await tester.tap(
          find.byKey(const ValueKey('batch_export_mark_done_checkbox')),
        );
        await tester.pumpAndSettle();
        expect(find.text('Chỉ lưu ảnh (2)'), findsOneWidget);

        pendingBatchCompleter = Completer<Map<String, dynamic>>();
        await tester.tap(
          find.byKey(const ValueKey('batch_export_confirm_button')),
        );
        await tester.pump();

        // While running, button is disabled and shows inline spinner label
        expect(find.text('Đang lưu 2 ảnh POD...'), findsOneWidget);
        final runningButton = tester.widget<FilledButton>(
          find.byKey(const ValueKey('batch_export_pods_button')),
        );
        expect(runningButton.onPressed, isNull);

        final firstBatchCall = calls.lastWhere(
          (c) => c.method == 'batchExportPaymentPods',
        );
        expect(firstBatchCall.arguments, {
          'ids': ['rec_sms_pod_1', 'rec_sms_pod_2'],
          'markDone': false,
        });

        pendingBatchCompleter.complete({
          'requested': 2,
          'exported': 2,
          'markedDone': 0,
          'failed': 0,
          'missing': 0,
        });
        await tester.pumpAndSettle();

        expect(
          find.text('Đã lưu 2/2 ảnh POD vào Pictures/POD.'),
          findsOneWidget,
        );

        // Switch back to all channels and run partial failure with default markDone = true
        ScaffoldMessenger.of(
          tester.element(find.byType(PaymentReconciliationScreen)),
        ).hideCurrentSnackBar();
        await tester.pumpAndSettle();

        await tester.tap(find.widgetWithText(ChoiceChip, 'Tất cả kênh'));
        await tester.pumpAndSettle();
        expect(find.text('Lưu tất cả POD & Hoàn tất (3)'), findsOneWidget);

        await tester.tap(find.byKey(const ValueKey('batch_export_pods_button')));
        await tester.pumpAndSettle();

        pendingBatchCompleter = Completer<Map<String, dynamic>>();
        await tester.tap(
          find.byKey(const ValueKey('batch_export_confirm_button')),
        );
        await tester.pump();

        final secondBatchCall = calls.lastWhere(
          (c) => c.method == 'batchExportPaymentPods',
        );
        expect(secondBatchCall.arguments, {
          'ids': ['rec_sms_pod_1', 'rec_sms_pod_2', 'rec_zalo_pod_3'],
          'markDone': true,
        });

        records[0]['status'] = 'done';
        pendingBatchCompleter.complete({
          'requested': 3,
          'exported': 1,
          'markedDone': 1,
          'failed': 1,
          'missing': 1,
        });
        await tester.pumpAndSettle();

        expect(
          find.text(
            'Đã lưu 1/3 ảnh POD vào Pictures/POD · đã chuyển 1 đơn sang Đã xong · bỏ qua 1 thiếu ảnh, 1 lỗi lưu.',
          ),
          findsOneWidget,
        );
        // Reloaded list now reflects 2 remaining exportable PODs
        expect(find.text('Lưu tất cả POD & Hoàn tất (2)'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      '360x640 compact viewport with 280dp virtual keyboard has zero overflow on summary card, batch button, and dialog',
      (tester) async {
        tester.view.physicalSize = const Size(360, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final tempDir = Directory.systemTemp.createTempSync('h13_pod_compact_');
        addTearDown(() {
          if (tempDir.existsSync()) tempDir.deleteSync(recursive: true);
        });
        final podFile = File('${tempDir.path}/pod.png')
          ..writeAsBytesSync(_oneByOnePng);

        final nowMs = DateTime.now().millisecondsSinceEpoch;
        final records = <Map<String, dynamic>>[
          {
            'id': 'p_big',
            'channel': 'sms',
            'phone': '0901234567',
            'amount': '12.500.000',
            'createdAt': nowMs,
            'sentAt': nowMs,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'GHN999999',
            'imagePath': '',
          },
          {
            'id': 'r_big_1',
            'channel': 'zalo',
            'phone': '0987654321',
            'amount': '28.750.000',
            'createdAt': nowMs,
            'receivedAt': nowMs,
            'status': 'received',
            'deliveryStatus': 'sent_confirmed',
            'orderCode': 'SPX888888',
            'imagePath': podFile.path,
          },
        ];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          if (call.method == 'getPaymentTrackingRecords') return records;
          return null;
        });

        await tester.pumpWidget(
          _withKeyboardInsets(const PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(
          find.text('Chờ nhận: 1 đơn · 12.500.000 đ'),
          findsOneWidget,
        );
        expect(
          find.text('Đã nhận hôm nay: 28.750.000 đ'),
          findsOneWidget,
        );

        // Collapse header slightly to reach Đã nhận tab & batch button with keyboard open
        await tester.drag(find.byType(NestedScrollView), const Offset(0, -240));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        await tester.tap(find.text('Đã nhận').last);
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(find.text('Lưu tất cả POD & Hoàn tất (1)'), findsOneWidget);

        // Open confirmation AlertDialog with 280dp keyboard still open -> 0 overflow!
        await tester.tap(find.byKey(const ValueKey('batch_export_pods_button')));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(
          find.text('Tự chuyển sang Đã xong sau khi lưu thành công'),
          findsOneWidget,
        );

        await tester.tap(find.text('Hủy'));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
      },
    );
  });
}
