import 'dart:async';

import 'package:call_log_manager/models/call_recording_item.dart';
import 'package:call_log_manager/providers/call_log_provider.dart';
import 'package:call_log_manager/screens/barcode_scanner_screen.dart';
import 'package:call_log_manager/screens/call_recordings_screen.dart';
import 'package:call_log_manager/screens/payment_account_settings_screen.dart';
import 'package:call_log_manager/screens/payment_reconciliation_screen.dart';
import 'package:call_log_manager/screens/simple_home_screen.dart';
import 'package:call_log_manager/services/app_settings_service.dart';
import 'package:call_log_manager/services/app_update_service.dart';
import 'package:call_log_manager/widgets/floating_window_widget.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  const mainChannel = MethodChannel('call_log_manager');
  const updatesChannel = MethodChannel('call_log_manager_updates');
  const eventsChannel = MethodChannel('call_log_manager_events');

  tearDown(() {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(mainChannel, null);
    messenger.setMockMethodCallHandler(updatesChannel, null);
    messenger.setMockMethodCallHandler(eventsChannel, null);
  });

  testWidgets(
    'AppUpdateService.resumePendingInstallation fast-returns without platform calls when idle',
    (tester) async {
      SharedPreferences.setMockInitialValues({});
      final platformCalls = <String>[];
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(updatesChannel, (call) async {
        platformCalls.add(call.method);
        return '1.0.31';
      });

      late BuildContext capturedContext;
      await tester.pumpWidget(
        MaterialApp(
          home: Builder(
            builder: (context) {
              capturedContext = context;
              return const SizedBox.shrink();
            },
          ),
        ),
      );

      final service = AppUpdateService();
      await service.resumePendingInstallation(capturedContext);
      expect(platformCalls, isEmpty);
    },
  );

  testWidgets(
    'FloatingWindowWidget has no RenderFlex overflow at 360dp 1.2x text scale and >=36dp battery button',
    (tester) async {
      tester.view.physicalSize = const Size(360, 740);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(() {
        tester.view.resetPhysicalSize();
        tester.view.resetDevicePixelRatio();
      });

      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(mainChannel, (call) async {
        switch (call.method) {
          case 'isFloatingWindowVisible':
            return true;
          case 'getDisplayCallCount':
            return 4;
          case 'isIgnoringBatteryOptimizations':
            return false;
          default:
            return true;
        }
      });

      await tester.pumpWidget(
        const MaterialApp(
          home: MediaQuery(
            data: MediaQueryData(
              size: Size(360, 740),
              textScaler: TextScaler.linear(1.2),
            ),
            child: Scaffold(
              body: SingleChildScrollView(child: FloatingWindowWidget()),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();

      expect(
        find.text('Đang hoạt động — Chạm bong bóng để mở công cụ'),
        findsOneWidget,
      );
      expect(tester.takeException(), isNull);

      final batteryTapBox = tester.getSize(
        find
            .ancestor(
              of: find.text('Cài đặt pin'),
              matching: find.byType(InkWell),
            )
            .first,
      );
      expect(batteryTapBox.height, greaterThanOrEqualTo(36));
    },
  );

  testWidgets(
    'BarcodeScannerScreen clears search controller text and supports 4s Undo on delete',
    (tester) async {
      final nowMs = DateTime.now().millisecondsSinceEpoch;
      var storedJson =
          '[{"id":"b1","code":"GHN99887766","format":"Code 128","timestamp":$nowMs}]';
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(mainChannel, (call) async {
        switch (call.method) {
          case 'getAppSettings':
            return <String, dynamic>{};
          case 'loadBarcodeHistoryJson':
            return storedJson;
          case 'saveBarcodeHistoryJson':
            final args = Map<String, dynamic>.from(call.arguments as Map);
            storedJson = args['json'] as String;
            return true;
          default:
            return null;
        }
      });

      await tester.pumpWidget(
        const MaterialApp(home: BarcodeScannerScreen()),
      );
      await tester.pumpAndSettle();

      expect(find.text('GHN99887766'), findsOneWidget);

      // Search and clear via Icons.clear
      final searchField = find.byType(TextField);
      await tester.enterText(searchField, 'NOMATCH');
      await tester.pump();
      expect(find.text('GHN99887766'), findsNothing);

      await tester.tap(find.byIcon(Icons.clear));
      await tester.pump();
      final textFieldWidget = tester.widget<TextField>(searchField);
      expect(textFieldWidget.controller?.text, isEmpty);
      expect(find.text('GHN99887766'), findsOneWidget);

      // Delete item -> Undo SnackBar appears -> Hoàn tác restores item at original index
      await tester.tap(find.byTooltip('Xóa mã'));
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 350));
      expect(find.text('GHN99887766'), findsNothing);
      expect(find.text('Hoàn tác'), findsOneWidget);

      await tester.tap(find.text('Hoàn tác'));
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 350));
      expect(find.text('GHN99887766'), findsOneWidget);

      // Delete again and let 4s timer expire -> item stays deleted cleanly
      await tester.tap(find.byTooltip('Xóa mã'));
      await tester.pump();
      await tester.pump(const Duration(seconds: 5));
      await tester.pump(const Duration(milliseconds: 350));
      expect(find.text('GHN99887766'), findsNothing);
    },
  );

  testWidgets(
    'PaymentReconciliationScreen renders 360dp cards cleanly, supports Undo, and clarifies filtered clear count',
    (tester) async {
      tester.view.physicalSize = const Size(360, 740);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(() {
        tester.view.resetPhysicalSize();
        tester.view.resetDevicePixelRatio();
      });

      final records = <Map<String, dynamic>>[
        {
          'id': 'rec_sms_1',
          'channel': 'sms',
          'phone': '+84 901 234 567',
          'amount': '250.000',
          'sentAt': 1700000050000,
          'status': 'received',
          'smsStatus': 'sent',
          'orderCode': 'GHN123456',
          'imagePath': '',
          'customerReplied': true,
          'replyMessage': 'Da chuyen khoan',
          'replyReceivedAt': 1700000055000,
        },
        {
          'id': 'rec_zalo_2',
          'channel': 'zalo',
          'phone': '0988777666',
          'amount': '180.000',
          'sentAt': 1700000020000,
          'status': 'received',
          'deliveryStatus': 'sent_confirmed',
          'orderCode': 'SPX654321',
          'imagePath': '',
        },
        {
          'id': 'rec_pending_3',
          'channel': 'sms',
          'phone': '0912345678',
          'amount': '320.000',
          'sentAt': 1700000030000,
          'status': 'pending',
          'smsStatus': 'sent',
          'orderCode': 'VNPOST01',
          'imagePath': '',
        },
      ];

      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(mainChannel, (call) async {
        if (call.method == 'getPaymentTrackingRecords') {
          return records;
        }
        if (call.method == 'setPaymentTrackingReceived') {
          final args = Map<String, dynamic>.from(call.arguments as Map);
          for (final item in records) {
            if (item['id'] == args['id']) {
              item['status'] = args['received'] == true ? 'received' : 'pending';
            }
          }
          return true;
        }
        return null;
      });

      await tester.pumpWidget(
        const MaterialApp(home: PaymentReconciliationScreen()),
      );
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);

      // Tick checkbox on Pending tab -> shows Hoàn tác SnackBar without spinner flash
      await tester.tap(find.byType(Checkbox).first);
      await tester.pumpAndSettle();
      expect(find.text('Hoàn tác'), findsOneWidget);

      // Switch to Đã nhận tab on 360dp screen
      await tester.tap(find.text('Đã nhận').first);
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(find.text('+84 901 234 567'), findsOneWidget);
      expect(find.byIcon(Icons.delete_outline), findsNothing);

      // Dismiss Undo SnackBar, filter by Zalo (1 visible out of 3 total received), and tap "Xóa sạch"
      ScaffoldMessenger.of(
        tester.element(find.byType(PaymentReconciliationScreen)),
      ).hideCurrentSnackBar();
      await tester.pumpAndSettle();
      await tester.ensureVisible(find.widgetWithText(ChoiceChip, 'Zalo'));
      await tester.pumpAndSettle();
      await tester.tap(find.widgetWithText(ChoiceChip, 'Zalo'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Xóa sạch'));
      await tester.pumpAndSettle();
      expect(find.textContaining('1/3 khoản'), findsOneWidget);
      expect(find.text('Xóa tất cả (3)'), findsOneWidget);
    },
  );

  testWidgets(
    'SimpleHomeScreen displays Đổi lại SMS button and Số không xác định fallback',
    (tester) async {
      SharedPreferences.setMockInitialValues({});
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(mainChannel, (call) async {
        switch (call.method) {
          case 'getAppSettings':
            return <String, dynamic>{
              'defaultSmsWarningEnabled': true,
              'autoCheckUpdateEnabled': false,
            };
          case 'isCallLogDefaultSmsApp':
            return true;
          case 'hasPermission':
          case 'hasCallRecordingPermissions':
          case 'hasOverlayPermission':
          case 'isIgnoringBatteryOptimizations':
            return true;
          case 'isFloatingWindowVisible':
            return false;
          case 'getDisplayCallCount':
            return 4;
          case 'getCallLogs':
            return <Map<String, dynamic>>[
              {
                'id': 1,
                'number': '',
                'name': null,
                'duration': 25,
                'ringDuration': 4,
                'timestamp': DateTime.now().millisecondsSinceEpoch,
                'callType': 1,
              },
            ];
          case 'getCallRecordings':
            return <dynamic>[];
          case 'getCallRecordingPlaybackState':
            return <String, dynamic>{
              'status': 'idle',
              'positionMs': 0,
              'durationMs': 0,
            };
          default:
            return null;
        }
      });
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(updatesChannel, (_) async => null);
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(eventsChannel, (_) async => null);
      await AppSettingsService.load(force: true);

      final callLogProvider = CallLogProvider();
      await tester.pumpWidget(
        ChangeNotifierProvider<CallLogProvider>.value(
          value: callLogProvider,
          child: const MaterialApp(home: SimpleHomeScreen()),
        ),
      );
      await tester.pumpAndSettle();

      expect(find.text('Đổi lại'), findsOneWidget);
      expect(find.text('Số không xác định'), findsOneWidget);
      expect(find.text('Unknown'), findsNothing);
    },
  );

  testWidgets(
    'CallRecordingsScreen hides sync card while loading, removes live-mic UI, and renders Vietnamese audio labels',
    (tester) async {
      final loadGate = Completer<Map<String, dynamic>>();
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(mainChannel, (call) async {
        switch (call.method) {
          case 'getAppSettings':
            return <String, dynamic>{};
          case 'getCallRecordings':
            return <Map<String, dynamic>>[
              {
                'id': 'r1',
                'filePath': '/tmp/r1.m4a',
                'phoneNumber': '0909123456',
                'normalizedNumber': '0909123456',
                'contactName': 'Khách Hàng A',
                'callType': 1,
                'startedAt': DateTime.now().millisecondsSinceEpoch - 60000,
                'endedAt': DateTime.now().millisecondsSinceEpoch - 30000,
                'durationMs': 30000,
                'fileSizeBytes': 102400,
                'audioSource': 'voice_recognition',
              },
            ];
          case 'getCallRecordingPlaybackState':
            return <String, dynamic>{
              'status': 'playing',
              'filePath': '/tmp/r1.m4a',
              'positionMs': 5000,
              'durationMs': 30000,
            };
          case 'getSystemCallRecSyncStatus':
            return loadGate.future;
          case 'syncSystemCallRecordings':
            return <String, dynamic>{
              'importedCount': 0,
              'scannedCount': 0,
              'status': <String, dynamic>{
                'isReady': true,
                'hasTreePermission': true,
                'folderLabel': 'call_rec',
              },
            };
          default:
            return null;
        }
      });

      await tester.pumpWidget(
        const MaterialApp(home: CallRecordingsScreen()),
      );
      await tester.pump();

      expect(
        find.text('Đồng bộ ghi âm có sẵn trên thiết bị'),
        findsNothing,
      );

      loadGate.complete(<String, dynamic>{
        'isReady': true,
        'hasTreePermission': true,
        'folderLabel': 'call_rec',
      });
      await tester.pumpAndSettle();

      expect(
        find.text('Đồng bộ ghi âm có sẵn trên thiết bị'),
        findsOneWidget,
      );
      expect(find.text('Đồng bộ ngay'), findsOneWidget);
      expect(
        find.text('Kích hoạt nút Ghi âm chủ động trong cuộc gọi'),
        findsNothing,
      );
      expect(find.text('Nguồn: Tự động'), findsNothing);
      expect(find.byTooltip('Cài đặt nguồn thu âm'), findsNothing);
      expect(
        find.textContaining(
          CallRecordingItem.audioSourceDisplayLabel('voice_recognition'),
        ),
        findsOneWidget,
      );
    },
  );

  testWidgets(
    'PaymentAccountSettingsScreen renders saved local account offline with Vietnamese retry button',
    (tester) async {
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(mainChannel, (call) async {
        if (call.method == 'getPaymentAccountSettings') {
          return <String, dynamic>{
            'bankBin': '970407',
            'bankName': 'Techcombank',
            'accountNumber': '19034108972011',
            'accountName': 'NGUYEN VAN SHIPPER',
            'verified': true,
          };
        }
        return null;
      });

      await tester.pumpWidget(
        const MaterialApp(home: PaymentAccountSettingsScreen()),
      );
      await tester.pumpAndSettle();

      // Saved local account details stay visible even when api.vietqr.io fails offline
      expect(find.text('Techcombank'), findsOneWidget);
      expect(find.textContaining('NGUYEN VAN SHIPPER'), findsWidgets);
      expect(find.text('Thử tải lại'), findsOneWidget);
      expect(find.textContaining('SocketException'), findsNothing);
    },
  );
}
