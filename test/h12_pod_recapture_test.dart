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

Future<void> _emitPaymentTrackingUpdate() async {
  const codec = StandardMethodCodec();
  await _messenger.handlePlatformMessage(
    _paymentEventsChannelName,
    codec.encodeSuccessEnvelope('updated'),
    (_) {},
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

  group('H1.2 POD recapture UI & MethodChannel contract', () {
    testWidgets(
      'missing-POD detail view shows "Quét bù mã & ảnh POD" and invokes recapturePaymentOrder with record id',
      (tester) async {
        tester.view.physicalSize = const Size(420, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final calls = <MethodCall>[];
        final records = <Map<String, dynamic>>[
          {
            'id': 'rec_missing_1',
            'channel': 'sms',
            'phone': '0901234567',
            'amount': '250.000',
            'sentAt': 1700000010000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': '',
            'imagePath': '',
            'capturedAt': 0,
          },
        ];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'getPaymentTrackingRecords') {
            return records;
          }
          if (call.method == 'recapturePaymentOrder') {
            return true;
          }
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        await tester.tap(find.text('0901234567'));
        await tester.pumpAndSettle();

        expect(find.text('Khoản này chưa có ảnh đơn hàng.'), findsOneWidget);
        expect(find.text('Quét bù mã & ảnh POD'), findsOneWidget);
        expect(find.byIcon(Icons.camera_alt_outlined), findsOneWidget);
        expect(find.text('Chụp lại / Thay ảnh POD'), findsNothing);

        await tester.tap(find.text('Quét bù mã & ảnh POD'));
        await tester.pumpAndSettle();

        final recaptureCalls = calls
            .where((c) => c.method == 'recapturePaymentOrder')
            .toList();
        expect(recaptureCalls, hasLength(1));
        expect(recaptureCalls.single.arguments, {'id': 'rec_missing_1'});
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'existing-POD detail view shows "Chụp lại / Thay ảnh POD", invokes recapturePaymentOrder, and updates image cleanly',
      (tester) async {
        tester.view.physicalSize = const Size(420, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final tempDir = Directory.systemTemp.createTempSync('h12_pod_test_');
        addTearDown(() {
          if (tempDir.existsSync()) {
            tempDir.deleteSync(recursive: true);
          }
        });
        final oldImageFile = File('${tempDir.path}/pod_old.png')
          ..writeAsBytesSync(_oneByOnePng);
        final newImageFile = File('${tempDir.path}/pod_new.png')
          ..writeAsBytesSync(_oneByOnePng);

        final calls = <MethodCall>[];
        final records = <Map<String, dynamic>>[
          {
            'id': 'rec_existing_2',
            'channel': 'sms',
            'phone': '0987654321',
            'amount': '320.000',
            'sentAt': 1700000020000,
            'status': 'received',
            'smsStatus': 'sent',
            'orderCode': 'GHN111222',
            'imagePath': oldImageFile.path,
            'capturedAt': 1700000021000,
          },
        ];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'getPaymentTrackingRecords') {
            return records;
          }
          if (call.method == 'recapturePaymentOrder') {
            records[0] = {
              ...records[0],
              'imagePath': newImageFile.path,
              'capturedAt': 1700000099000,
            };
            return true;
          }
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        await tester.tap(find.text('Đã nhận').first);
        await tester.pumpAndSettle();

        await tester.tap(find.text('0987654321'));
        await tester.pumpAndSettle();

        expect(find.text('Chụp lại / Thay ảnh POD'), findsOneWidget);
        expect(find.text('Quét bù mã & ảnh POD'), findsNothing);
        expect(find.text('Đơn GHN111222'), findsOneWidget);

        final initialImages = tester
            .widgetList<Image>(find.byType(Image))
            .where((img) => img.image is ResizeImage || img.image is FileImage)
            .toList();
        expect(initialImages, isNotEmpty);

        await tester.tap(find.text('Chụp lại / Thay ảnh POD'));
        await tester.pumpAndSettle();

        final recaptureCalls = calls
            .where((c) => c.method == 'recapturePaymentOrder')
            .toList();
        expect(recaptureCalls, hasLength(1));
        expect(recaptureCalls.single.arguments, {'id': 'rec_existing_2'});

        // Image widget now points at the newly captured POD file and old orderCode is preserved.
        expect(
          find.byKey(ValueKey('${newImageFile.path}_1700000099000')),
          findsOneWidget,
        );
        expect(find.text('Đơn GHN111222'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'record card overflow menu offers "Quét bù / Chụp lại POD", invokes recapturePaymentOrder, and refreshes list',
      (tester) async {
        tester.view.physicalSize = const Size(420, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final calls = <MethodCall>[];
        final records = <Map<String, dynamic>>[
          {
            'id': 'rec_menu_3',
            'channel': 'zalo',
            'phone': '0911222333',
            'amount': '150.000',
            'sentAt': 1700000030000,
            'status': 'pending',
            'deliveryStatus': 'draft_ready',
            'orderCode': '',
            'imagePath': '',
            'capturedAt': 0,
          },
        ];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'getPaymentTrackingRecords') {
            return records;
          }
          if (call.method == 'recapturePaymentOrder') {
            records[0] = {
              ...records[0],
              'orderCode': 'SPX777888',
              'capturedAt': 1700000088000,
            };
            return true;
          }
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        expect(find.text('Chưa quét mã đơn'), findsOneWidget);

        await tester.tap(find.byTooltip('Tùy chọn khoản này'));
        await tester.pumpAndSettle();

        expect(find.text('Quét bù / Chụp lại POD'), findsOneWidget);

        await tester.tap(find.text('Quét bù / Chụp lại POD'));
        await tester.pumpAndSettle();

        final recaptureCalls = calls
            .where((c) => c.method == 'recapturePaymentOrder')
            .toList();
        expect(recaptureCalls, hasLength(1));
        expect(recaptureCalls.single.arguments, {'id': 'rec_menu_3'});
        expect(find.text('Mã đơn: SPX777888'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'detail screen live-refreshes displayed orderCode via recapture, event bus, and app resume without pressing Back',
      (tester) async {
        tester.view.physicalSize = const Size(420, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final tempDir = Directory.systemTemp.createTempSync('h12_live_test_');
        addTearDown(() {
          if (tempDir.existsSync()) {
            tempDir.deleteSync(recursive: true);
          }
        });
        final capturedFile = File('${tempDir.path}/pod_captured.png')
          ..writeAsBytesSync(_oneByOnePng);

        final records = <Map<String, dynamic>>[
          {
            'id': 'rec_live_4',
            'channel': 'sms',
            'phone': '0933444555',
            'amount': '490.000',
            'sentAt': 1700000040000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': '',
            'imagePath': '',
            'capturedAt': 0,
          },
        ];

        _messenger.setMockMethodCallHandler(
          const MethodChannel(_paymentEventsChannelName),
          (call) async => null,
        );
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          if (call.method == 'getPaymentTrackingRecords') {
            return records;
          }
          if (call.method == 'recapturePaymentOrder') {
            return true;
          }
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        await tester.tap(find.text('0933444555'));
        await tester.pumpAndSettle();

        expect(find.text('Chi tiết khoản chuyển'), findsOneWidget);
        expect(find.text('Chưa quét mã đơn'), findsOneWidget);
        expect(find.text('Quét bù mã & ảnh POD'), findsOneWidget);

        // Tap recapture CTA (simulating Activity launch while DB has not changed yet).
        await tester.tap(find.text('Quét bù mã & ảnh POD'));
        await tester.pumpAndSettle();

        // Native Activity finishes capture and emits PaymentTrackingEventBus update.
        records[0] = {
          ...records[0],
          'orderCode': 'VNPOST999',
          'imagePath': capturedFile.path,
          'capturedAt': 1700000100000,
        };
        await _emitPaymentTrackingUpdate();
        await tester.pumpAndSettle();

        expect(find.text('Đơn VNPOST999'), findsOneWidget);
        expect(find.text('VNPOST999'), findsOneWidget);
        expect(find.text('Chụp lại / Thay ảnh POD'), findsOneWidget);
        expect(find.text('Quét bù mã & ảnh POD'), findsNothing);

        // App resumes from native Activity after a second update -> refreshes again.
        records[0] = {
          ...records[0],
          'orderCode': 'GHN888777',
          'capturedAt': 1700000200000,
        };
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.inactive,
        );
        tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
        tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
        tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.inactive,
        );
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pumpAndSettle();

        expect(find.text('Đơn GHN888777'), findsOneWidget);
        expect(find.text('GHN888777'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'missing record on recapturePaymentOrder shows error SnackBar gracefully',
      (tester) async {
        tester.view.physicalSize = const Size(420, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final records = <Map<String, dynamic>>[
          {
            'id': 'rec_deleted_5',
            'channel': 'sms',
            'phone': '0944555666',
            'amount': '99.000',
            'sentAt': 1700000050000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': '',
            'imagePath': '',
            'capturedAt': 0,
          },
        ];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          if (call.method == 'getPaymentTrackingRecords') {
            return records;
          }
          if (call.method == 'recapturePaymentOrder') {
            return false;
          }
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        await tester.tap(find.text('0944555666'));
        await tester.pumpAndSettle();

        await tester.tap(find.text('Quét bù mã & ảnh POD'));
        await tester.pumpAndSettle();

        expect(
          find.text('Không tìm thấy khoản chuyển khoản để chụp lại POD.'),
          findsOneWidget,
        );
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'multi-POD record shows order count badge, paged POD gallery, all order codes, and "+ Chụp thêm POD" CTA',
      (tester) async {
        tester.view.physicalSize = const Size(420, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final tempDir = Directory.systemTemp.createTempSync('multi_pod_test_');
        addTearDown(() {
          if (tempDir.existsSync()) {
            tempDir.deleteSync(recursive: true);
          }
        });
        final pod1 = File('${tempDir.path}/pod_1.png')
          ..writeAsBytesSync(_oneByOnePng);
        final pod2 = File('${tempDir.path}/pod_2.png')
          ..writeAsBytesSync(_oneByOnePng);
        final pod3 = File('${tempDir.path}/pod_3.png')
          ..writeAsBytesSync(_oneByOnePng);

        final calls = <MethodCall>[];
        final records = <Map<String, dynamic>>[
          {
            'id': 'rec_multi_6',
            'channel': 'sms',
            'phone': '0977888999',
            'amount': '235.000',
            'sentAt': 1700000060000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'GYA001',
            'orderCount': 3,
            'imagePath': pod1.path,
            'capturedAt': 1700000063000,
            'podItems': [
              {
                'orderCode': 'GYA001',
                'imagePath': pod1.path,
                'capturedAt': 1700000061000,
              },
              {
                'orderCode': 'GYA002',
                'imagePath': pod2.path,
                'capturedAt': 1700000062000,
              },
              {
                'orderCode': 'GYA003',
                'imagePath': pod3.path,
                'capturedAt': 1700000063000,
              },
            ],
          },
        ];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'getPaymentTrackingRecords') {
            return records;
          }
          if (call.method == 'recapturePaymentOrder') {
            return true;
          }
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        expect(
          find.byKey(const ValueKey('payment_multi_order_badge_rec_multi_6')),
          findsOneWidget,
        );
        expect(find.text('3 đơn'), findsOneWidget);
        expect(find.text('Mã đơn: GYA001 (+2)'), findsOneWidget);

        await tester.tap(find.text('0977888999'));
        await tester.pumpAndSettle();

        expect(find.text('Đơn GYA001 (3 đơn)'), findsOneWidget);
        expect(
          find.byKey(const ValueKey('payment_detail_pod_gallery_bar')),
          findsOneWidget,
        );
        expect(find.text('POD 1/3 · GYA001'), findsOneWidget);
        expect(find.text('Tải cả 3 ảnh POD & Hoàn tất'), findsOneWidget);

        // Switch to 2nd POD photo in gallery
        await tester.tap(find.byKey(const ValueKey('payment_detail_pod_next_btn')));
        await tester.pumpAndSettle();
        expect(find.text('POD 2/3 · GYA002'), findsOneWidget);

        // Tap "+ Chụp thêm POD" CTA -> invokes recapturePaymentOrder with appendPod: true
        await tester.tap(find.byKey(const ValueKey('payment_detail_append_pod_btn')));
        await tester.pumpAndSettle();

        final appendCalls = calls
            .where((c) => c.method == 'recapturePaymentOrder')
            .toList();
        expect(appendCalls, hasLength(1));
        expect(appendCalls.single.arguments, {
          'id': 'rec_multi_6',
          'appendPod': true,
        });
        expect(tester.takeException(), isNull);
      },
    );
  });
}
