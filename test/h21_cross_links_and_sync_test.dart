import 'package:call_log_manager/providers/call_log_provider.dart';
import 'package:call_log_manager/screens/barcode_scanner_screen.dart';
import 'package:call_log_manager/screens/call_recordings_screen.dart';
import 'package:call_log_manager/screens/payment_reconciliation_screen.dart';
import 'package:call_log_manager/screens/simple_home_screen.dart';
import 'package:call_log_manager/services/app_settings_service.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

const _mainChannel = MethodChannel('call_log_manager');
const _updatesChannel = MethodChannel('call_log_manager_updates');
const _eventsChannel = MethodChannel('call_log_manager_events');

TestDefaultBinaryMessenger get _messenger =>
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

Future<void> _useCompactPhoneView(
  WidgetTester tester, {
  Size size = const Size(360, 640),
}) async {
  tester.view.physicalSize = size;
  tester.view.devicePixelRatio = 1.0;
  addTearDown(() {
    tester.view.resetPhysicalSize();
    tester.view.resetDevicePixelRatio();
  });
}

Widget _withKeyboardInsets(Widget home, {double bottomInset = 280}) {
  return MaterialApp(
    builder: (context, child) => MediaQuery(
      data: MediaQuery.of(
        context,
      ).copyWith(viewInsets: EdgeInsets.only(bottom: bottomInset)),
      child: child!,
    ),
    home: home,
  );
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  tearDown(() {
    _messenger.setMockMethodCallHandler(_mainChannel, null);
    _messenger.setMockMethodCallHandler(_updatesChannel, null);
    _messenger.setMockMethodCallHandler(_eventsChannel, null);
  });

  group('H2.1 Link A — Đối soát ↔ Ghi âm có sẵn trên máy', () {
    testWidgets(
      '_PaymentRecordDetailsScreen matches normalized phones (0901 vs +84901), caps at 5 newest, renders H1.4 pin/note, plays/pauses, stops on dispose, and syncs',
      (tester) async {
        await _useCompactPhoneView(tester, size: const Size(400, 840));

        final calls = <MethodCall>[];
        final baseMs = DateTime(2026, 11, 26, 10, 0).millisecondsSinceEpoch;
        final paymentRecords = <Map<String, dynamic>>[
          {
            'id': 'pay_1',
            'channel': 'sms',
            'phone': '0901 234 567',
            'amount': '250.000',
            'sentAt': baseMs,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'GHN2026001',
            'imagePath': '',
          },
        ];

        // 6 matching recordings (different formats of 0901234567) + 1 unrelated phone
        final recordingsStore = <Map<String, dynamic>>[
          for (var i = 0; i < 6; i++)
            {
              'id': 'rec_match_$i',
              'filePath': '/tmp/match_$i.m4a',
              'phoneNumber': i.isEven ? '+84901234567' : '0901-234-567',
              'normalizedNumber': '0901234567',
              'contactName': 'Khách Match',
              'callType': i.isEven ? 2 : 1,
              'callLogId': 10 + i,
              'startedAt': baseMs + i * 60000,
              'endedAt': baseMs + i * 60000 + 45000,
              'durationMs': 45000,
              'fileSizeBytes': 120000,
              'audioSource': 'SYSTEM_DIALER',
              'origin': 'system_dialer',
              'isPinned': i == 5,
              'note': i == 5 ? 'Khách hẹn chuyển khoản tối nay' : '',
            },
          {
            'id': 'rec_other',
            'filePath': '/tmp/other.m4a',
            'phoneNumber': '0988777666',
            'normalizedNumber': '0988777666',
            'contactName': 'Số Khác',
            'callType': 1,
            'callLogId': 99,
            'startedAt': baseMs + 999000,
            'endedAt': baseMs + 1020000,
            'durationMs': 21000,
            'fileSizeBytes': 90000,
            'audioSource': 'SYSTEM_DIALER',
            'origin': 'system_dialer',
            'isPinned': false,
            'note': 'Không được hiển thị',
          },
        ];

        var playbackState = <String, dynamic>{
          'status': 'idle',
          'filePath': '',
          'positionMs': 0,
          'durationMs': 0,
        };

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          switch (call.method) {
            case 'getPaymentTrackingRecords':
              return paymentRecords;
            case 'getCallRecordings':
              return recordingsStore
                  .map((e) => Map<String, dynamic>.from(e))
                  .toList();
            case 'getCallRecordingPlaybackState':
              return Map<String, dynamic>.from(playbackState);
            case 'playCallRecording':
              final path = (call.arguments as Map)['filePath'] as String;
              playbackState = {
                'status': 'playing',
                'filePath': path,
                'positionMs': 1000,
                'durationMs': 45000,
              };
              return Map<String, dynamic>.from(playbackState);
            case 'pauseCallRecording':
              playbackState = {
                ...playbackState,
                'status': 'paused',
              };
              return Map<String, dynamic>.from(playbackState);
            case 'stopCallRecording':
              playbackState = {
                'status': 'idle',
                'filePath': '',
                'positionMs': 0,
                'durationMs': 0,
              };
              return Map<String, dynamic>.from(playbackState);
            case 'syncSystemCallRecordings':
              recordingsStore.add({
                'id': 'rec_synced_fresh',
                'filePath': '/tmp/synced_fresh.m4a',
                'phoneNumber': '84901234567',
                'normalizedNumber': '0901234567',
                'contactName': 'Khách Match',
                'callType': 1,
                'callLogId': 200,
                'startedAt': baseMs + 900000,
                'endedAt': baseMs + 935000,
                'durationMs': 35000,
                'fileSizeBytes': 110000,
                'audioSource': 'SYSTEM_DIALER',
                'origin': 'system_dialer',
                'isPinned': false,
                'note': 'Vừa đồng bộ xong',
              });
              return <String, dynamic>{
                'importedCount': 1,
                'scannedCount': 7,
                'status': <String, dynamic>{'isReady': true},
              };
            default:
              return null;
          }
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        // Open payment record details
        await tester.tap(find.text('0901 234 567'));
        await tester.pumpAndSettle();

        final recCard = find.byKey(
          const ValueKey('payment_detail_recordings_card'),
        );
        await tester.scrollUntilVisible(
          recCard,
          200,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();

        // Shows up to 5 newest matching recordings, excludes unrelated phone & oldest 6th match
        expect(find.text('Ghi âm cuộc gọi của SĐT này (5)'), findsOneWidget);
        expect(find.byKey(const ValueKey('payment_recording_play_rec_match_5')), findsOneWidget);
        expect(find.byKey(const ValueKey('payment_recording_play_rec_match_1')), findsOneWidget);
        expect(find.byKey(const ValueKey('payment_recording_play_rec_match_0')), findsNothing);
        expect(find.byKey(const ValueKey('payment_recording_play_rec_other')), findsNothing);
        expect(find.text('Không được hiển thị'), findsNothing);

        // Shows H1.4 Pin + Note badges
        expect(find.text('Đã ghim'), findsOneWidget);
        expect(find.text('Khách hẹn chuyển khoản tối nay'), findsOneWidget);

        // Inline Play -> calls playCallRecording & flips label to Tạm dừng
        final playBtn = find.byKey(
          const ValueKey('payment_recording_play_rec_match_5'),
        );
        await tester.ensureVisible(playBtn);
        await tester.tap(playBtn);
        await tester.pumpAndSettle();

        final playCall = calls.lastWhere((c) => c.method == 'playCallRecording');
        expect(playCall.arguments, {'filePath': '/tmp/match_5.m4a'});
        expect(
          find.descendant(of: playBtn, matching: find.text('Tạm dừng')),
          findsOneWidget,
        );

        // Tap again -> pauses playback
        await tester.tap(playBtn);
        await tester.pumpAndSettle();
        expect(calls.where((c) => c.method == 'pauseCallRecording'), hasLength(1));
        expect(
          find.descendant(of: playBtn, matching: find.text('Nghe')),
          findsOneWidget,
        );

        // Tap Đồng bộ -> calls syncSystemCallRecordings and loads freshly synced recording
        final syncBtn = find.byKey(
          const ValueKey('payment_detail_sync_recordings_btn'),
        );
        await tester.ensureVisible(syncBtn);
        await tester.tap(syncBtn);
        await tester.pumpAndSettle();

        expect(
          calls.where((c) => c.method == 'syncSystemCallRecordings'),
          hasLength(1),
        );
        expect(find.text('Vừa đồng bộ xong'), findsOneWidget);
        expect(
          find.byKey(const ValueKey('payment_recording_play_rec_synced_fresh')),
          findsOneWidget,
        );

        // Start playback and navigate back -> dispose stops playback cleanly
        await tester.ensureVisible(
          find.byKey(const ValueKey('payment_recording_play_rec_synced_fresh')),
        );
        await tester.tap(
          find.byKey(const ValueKey('payment_recording_play_rec_synced_fresh')),
        );
        await tester.pumpAndSettle();

        await tester.pageBack();
        await tester.pumpAndSettle();
        expect(calls.where((c) => c.method == 'stopCallRecording'), hasLength(1));
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      '_PaymentRecordDetailsScreen shows clear empty Vietnamese hint when no recording matches and has zero overflow on 360x640 + 280dp keyboard',
      (tester) async {
        await _useCompactPhoneView(tester, size: const Size(360, 640));

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          switch (call.method) {
            case 'getPaymentTrackingRecords':
              return <Map<String, dynamic>>[
                {
                  'id': 'pay_empty_rec',
                  'channel': 'zalo',
                  'phone': '0912000111',
                  'amount': '120.000',
                  'sentAt': 1700000010000,
                  'status': 'pending',
                  'deliveryStatus': 'sent_confirmed',
                  'orderCode': 'SPX000111',
                  'imagePath': '',
                },
              ];
            case 'getCallRecordings':
              return <dynamic>[];
            case 'getCallRecordingPlaybackState':
              return <String, dynamic>{
                'status': 'idle',
                'filePath': '',
                'positionMs': 0,
                'durationMs': 0,
              };
            default:
              return null;
          }
        });

        await tester.pumpWidget(
          _withKeyboardInsets(const PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        await tester.drag(find.byType(NestedScrollView), const Offset(0, -300));
        await tester.pumpAndSettle();
        await tester.tap(find.text('0912000111'));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        final recCard = find.byKey(
          const ValueKey('payment_detail_recordings_card'),
        );
        await tester.scrollUntilVisible(
          recCard,
          160,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();

        expect(
          find.text(
            'Chưa có ghi âm khớp SĐT này — bật ghi âm cuộc gọi của máy và bấm Đồng bộ',
          ),
          findsOneWidget,
        );
        expect(tester.takeException(), isNull);
      },
    );
  });

  group('H2.1 Link B — Quét mã vạch ↔ Đối soát', () {
    testWidgets(
      'BarcodeScannerScreen renders O(1) payment status pills with priority pending > received > done and drills down to PaymentReconciliationScreen(initialSearchQuery)',
      (tester) async {
        await _useCompactPhoneView(tester, size: const Size(380, 820));

        final nowMs = DateTime.now().millisecondsSinceEpoch;
        final barcodeHistoryJson =
            '['
            '{"id":"b1","code":"GHN-100","format":"Code 128","timestamp":${nowMs - 1000}},'
            '{"id":"b2","code":"SPX-200","format":"QR Code","timestamp":${nowMs - 2000}},'
            '{"id":"b3","code":"VTP-300","format":"Code 128","timestamp":${nowMs - 3000}},'
            '{"id":"b4","code":"ZERO-400","format":"Code 128","timestamp":${nowMs - 4000}},'
            '{"id":"b5","code":"UNLINKED-500","format":"Code 128","timestamp":${nowMs - 5000}}'
            ']';

        final paymentRecords = <Map<String, dynamic>>[
          // Duplicate orderCode: done (newer) vs pending (older) -> pending MUST win!
          {
            'id': 'p_done_dup',
            'channel': 'sms',
            'phone': '0901111111',
            'amount': '99.000',
            'sentAt': nowMs - 100,
            'status': 'done',
            'smsStatus': 'sent',
            'orderCode': 'ghn-100',
          },
          {
            'id': 'p_pending_win',
            'channel': 'sms',
            'phone': '0901111111',
            'amount': '250.000',
            'sentAt': nowMs - 500,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': '  GHN-100 ',
          },
          // Two received records -> latest timestamp wins
          {
            'id': 'p_recv_old',
            'channel': 'zalo',
            'phone': '0902222222',
            'amount': '100.000',
            'sentAt': nowMs - 9000,
            'status': 'received',
            'deliveryStatus': 'sent_confirmed',
            'orderCode': 'SPX-200',
          },
          {
            'id': 'p_recv_new',
            'channel': 'zalo',
            'phone': '0902222222',
            'amount': '180.000',
            'sentAt': nowMs - 200,
            'status': 'received',
            'deliveryStatus': 'sent_confirmed',
            'orderCode': 'spx-200',
          },
          // Done record
          {
            'id': 'p_done_only',
            'channel': 'sms',
            'phone': '0903333333',
            'amount': '95.000',
            'sentAt': nowMs - 300,
            'status': 'done',
            'smsStatus': 'sent',
            'orderCode': 'VTP-300',
          },
          // Zero-amount pending record -> Chờ CK · 0đ
          {
            'id': 'p_zero',
            'channel': 'sms',
            'phone': '0904444444',
            'amount': '0',
            'sentAt': nowMs - 400,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'ZERO-400',
          },
          // Empty orderCode -> ignored safely
          {
            'id': 'p_empty_code',
            'channel': 'sms',
            'phone': '0905555555',
            'amount': '50.000',
            'sentAt': nowMs - 50,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': '   ',
          },
        ];

        var paymentFetchCount = 0;
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          switch (call.method) {
            case 'getAppSettings':
              return <String, dynamic>{};
            case 'loadBarcodeHistoryJson':
              return barcodeHistoryJson;
            case 'getPaymentTrackingRecords':
              paymentFetchCount++;
              return paymentRecords;
            default:
              return null;
          }
        });

        await tester.pumpWidget(
          const MaterialApp(home: BarcodeScannerScreen()),
        );
        await tester.pumpAndSettle();

        // Fetched once on load for O(1) lookup across all cards
        expect(paymentFetchCount, 1);

        // Verify all 4 matching status pills & absence on unlinked waybill
        expect(find.text('Chờ CK · 250.000đ'), findsOneWidget);
        expect(find.text('Đã nhận · 180.000đ'), findsOneWidget);
        expect(find.text('Đã xong · 95.000đ'), findsOneWidget);
        expect(find.text('Chờ CK · 0đ'), findsOneWidget);
        expect(
          find.byKey(const ValueKey('barcode_payment_pill_UNLINKED-500')),
          findsNothing,
        );

        // Tap green "Đã nhận · 180.000đ" pill -> navigates to PaymentReconciliationScreen
        // with search prefilled to "SPX-200" AND auto-selects "Đã nhận" tab!
        final spxPill = find.byKey(
          const ValueKey('barcode_payment_pill_SPX-200'),
        );
        await tester.ensureVisible(spxPill);
        await tester.tap(spxPill);
        await tester.pumpAndSettle();

        expect(find.byType(PaymentReconciliationScreen), findsOneWidget);
        final searchField = tester.widget<TextField>(
          find.byKey(const ValueKey('payment_search_field')),
        );
        expect(searchField.controller?.text, 'SPX-200');
        // Matching received record should be visible immediately on auto-selected tab
        expect(find.text('0902222222'), findsOneWidget);
        expect(find.text('0901111111'), findsNothing);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'BarcodeScannerScreen with payment pills renders with zero overflow at 360x640 + 280dp keyboard',
      (tester) async {
        await _useCompactPhoneView(tester, size: const Size(360, 640));
        final nowMs = DateTime.now().millisecondsSinceEpoch;
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          switch (call.method) {
            case 'getAppSettings':
              return <String, dynamic>{};
            case 'loadBarcodeHistoryJson':
              return '[{"id":"b1","code":"GHN999888777666","format":"Code 128","timestamp":$nowMs}]';
            case 'getPaymentTrackingRecords':
              return <Map<String, dynamic>>[
                {
                  'id': 'p1',
                  'channel': 'sms',
                  'phone': '0901234567',
                  'amount': '1.250.000',
                  'sentAt': nowMs,
                  'status': 'pending',
                  'smsStatus': 'sent',
                  'orderCode': 'GHN999888777666',
                },
              ];
            default:
              return null;
          }
        });

        await tester.pumpWidget(
          _withKeyboardInsets(const BarcodeScannerScreen()),
        );
        await tester.pumpAndSettle();
        await tester.drag(find.byType(CustomScrollView), const Offset(0, -240));
        await tester.pumpAndSettle();

        expect(find.text('Chờ CK · 1.250.000đ'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );
  });

  group('Device-sync-only CallRecordingsScreen & Floating Overlay Route Tip + Resume Sync', () {
    testWidgets(
      'CallRecordingsScreen shows device built-in sync setup only (zero live-mic controls) and zero overflow at 360x640 + 280dp keyboard',
      (tester) async {
        await _useCompactPhoneView(tester, size: const Size(360, 640));

        final invokedMethods = <String>[];
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          invokedMethods.add(call.method);
          switch (call.method) {
            case 'getCallRecordings':
              return <dynamic>[];
            case 'getCallRecordingPlaybackState':
              return <String, dynamic>{
                'status': 'idle',
                'filePath': '',
                'positionMs': 0,
                'durationMs': 0,
              };
            case 'getSystemCallRecSyncStatus':
              return <String, dynamic>{
                'isReady': false,
                'hasTreePermission': false,
                'hasMediaPermission': false,
                'suggestedFolder': 'MIUI/sound_recorder/call_rec',
              };
            case 'pickSystemCallRecFolder':
              return <String, dynamic>{
                'importedCount': 1,
                'scannedCount': 1,
                'status': <String, dynamic>{
                  'isReady': true,
                  'hasTreePermission': true,
                  'folderLabel': 'call_rec',
                },
              };
            case 'syncSystemCallRecordings':
              return <String, dynamic>{
                'importedCount': 0,
                'scannedCount': 1,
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
          _withKeyboardInsets(const CallRecordingsScreen()),
        );
        await tester.pumpAndSettle();

        // Zero live-mic controls or permission prompts
        expect(find.text('Đồng bộ ghi âm có sẵn trên thiết bị'), findsOneWidget);
        expect(find.text('Chọn thư mục ghi âm'), findsOneWidget);
        expect(find.text('Đồng bộ ngay'), findsOneWidget);
        expect(find.textContaining('Xiaomi, Samsung, OPPO, Vivo'), findsOneWidget);

        expect(find.textContaining('Ghi âm chủ động'), findsNothing);
        expect(find.textContaining('Cấp Micro'), findsNothing);
        expect(find.byTooltip('Cài đặt nguồn thu âm'), findsNothing);
        expect(find.textContaining('Nguồn:'), findsNothing);

        expect(invokedMethods, isNot(contains('hasCallRecordingPermissions')));
        expect(invokedMethods, isNot(contains('requestCallRecordingPermissions')));
        expect(invokedMethods, isNot(contains('getCallRecordingAudioSource')));
        expect(invokedMethods, isNot(contains('getCallRecordingDiagnostic')));

        // Tap Chọn thư mục ghi âm -> pickSystemCallRecFolder
        await tester.tap(
          find.byKey(const ValueKey('call_recordings_pick_folder_btn')),
        );
        await tester.pumpAndSettle();
        expect(invokedMethods, contains('pickSystemCallRecFolder'));

        // After connecting folder, header Đồng bộ ngay triggers syncSystemCallRecordings
        await tester.tap(
          find.byKey(const ValueKey('call_recordings_sync_now_btn')),
        );
        await tester.pumpAndSettle();
        expect(invokedMethods, contains('syncSystemCallRecordings'));
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'HomeMessagingQrTab displays floating route preset tip and SimpleHomeScreen reloads route presets on AppLifecycleState.resumed',
      (tester) async {
        await _useCompactPhoneView(tester, size: const Size(360, 640));
        SharedPreferences.setMockInitialValues({});

        var storedTemplate = 'STK 111 - VCB - DEFAULT';
        var storedNotes = <Map<String, String>>[
          {'label': 'Bảo vệ', 'content': 'gui bao ve'},
        ];
        var activePresetId = 'default';
        final storedPresets = <Map<String, dynamic>>[
          {
            'id': 'default',
            'name': 'Mặc định',
            'smsTemplate': 'STK 111 - VCB - DEFAULT',
            'quickNotes': [
              {'label': 'Bảo vệ', 'content': 'gui bao ve'},
            ],
          },
          {
            'id': 'apartment',
            'name': 'Tuyến Chung cư',
            'smsTemplate': 'STK 222 - MB - CHUNG CU',
            'quickNotes': [
              {'label': 'Gửi sảnh', 'content': 'gui tai sanh'},
              {'label': 'Tủ đồ', 'content': 'gui tu do thong minh'},
            ],
          },
        ];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          switch (call.method) {
            case 'getAppSettings':
              return <String, dynamic>{'autoCheckUpdateEnabled': false};
            case 'isCallLogDefaultSmsApp':
            case 'isFloatingWindowVisible':
            case 'hasSmsPermission':
            case 'hasIncomingSmsPermission':
            case 'getAutoFakeSmsIntent':
              return false;
            case 'hasPermission':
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
            case 'getSmsTemplate':
              return storedTemplate;
            case 'getSmsQuickNotes':
              return storedNotes;
            case 'getSmsRoutePresets':
              return <String, dynamic>{
                'activeId': activePresetId,
                'presets': storedPresets,
              };
            default:
              return null;
          }
        });
        _messenger.setMockMethodCallHandler(_updatesChannel, (_) async => null);
        _messenger.setMockMethodCallHandler(_eventsChannel, (_) async => null);
        await AppSettingsService.load(force: true);

        await tester.pumpWidget(
          ChangeNotifierProvider<CallLogProvider>(
            create: (_) => CallLogProvider(),
            child: _withKeyboardInsets(const SimpleHomeScreen()),
          ),
        );
        await tester.pumpAndSettle();

        // Open Tab 1 (Nhắn tin QR)
        await tester.tap(find.text('Nhắn tin QR'));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        // Verify exact tip text under route preset chips
        expect(
          find.text(
            'Mẹo: Chuyển nhanh bộ mẫu theo tuyến trực tiếp ngay trong khung SMS của Bong bóng nổi mà không cần vào lại app.',
          ),
          findsOneWidget,
        );
        expect(find.text('1/6'), findsOneWidget);

        // Simulate 1-tap switch inside Floating Overlay while app is backgrounded
        activePresetId = 'apartment';
        storedTemplate = 'STK 222 - MB - CHUNG CU';
        storedNotes = [
          {'label': 'Gửi sảnh', 'content': 'gui tai sanh'},
          {'label': 'Tủ đồ', 'content': 'gui tu do thong minh'},
        ];

        // Return to main app (AppLifecycleState.resumed)
        tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
        await tester.pumpAndSettle();

        // Active chip, template, and quick notes must reflect the Floating Overlay switch!
        final apartmentChip = tester.widget<ChoiceChip>(
          find.byKey(const ValueKey('route_preset_chip_apartment')),
        );
        expect(apartmentChip.selected, isTrue);
        expect(find.text('2/6'), findsOneWidget);
        expect(find.text('Gửi sảnh'), findsWidgets);
        expect(
          find.textContaining('STK 222 - MB - CHUNG CU'),
          findsWidgets,
        );
        expect(tester.takeException(), isNull);
      },
    );
  });
}
