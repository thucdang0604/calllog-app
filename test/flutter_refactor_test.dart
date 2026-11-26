import 'dart:ffi' show Abi;

import 'package:call_log_manager/providers/call_log_provider.dart';
import 'package:call_log_manager/screens/barcode_scanner_screen.dart';
import 'package:call_log_manager/screens/call_recordings_screen.dart';
import 'package:call_log_manager/screens/payment_reconciliation_screen.dart';
import 'package:call_log_manager/screens/simple_home_screen.dart';
import 'package:call_log_manager/services/app_settings_service.dart';
import 'package:call_log_manager/services/app_update_service.dart';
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

/// Compact 360x640 phone with the soft keyboard open (280dp).
Future<void> _useCompactKeyboardView(WidgetTester tester) async {
  tester.view.physicalSize = const Size(360, 640);
  tester.view.devicePixelRatio = 1.0;
  addTearDown(() {
    tester.view.resetPhysicalSize();
    tester.view.resetDevicePixelRatio();
  });
}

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

const _templateLabel = 'Mẫu nội dung tin nhắn (trước số tiền)';

Finder _smsTemplateField() => find.byWidgetPredicate(
      (w) => w is TextField && w.decoration?.labelText == _templateLabel,
    );

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  tearDown(() {
    _messenger.setMockMethodCallHandler(_mainChannel, null);
    _messenger.setMockMethodCallHandler(_updatesChannel, null);
    _messenger.setMockMethodCallHandler(_eventsChannel, null);
  });

  group('SmsPreviewFormatter empty template', () {
    test('returns empty preview for non-zero orders when template is empty',
        () {
      expect(SmsPreviewFormatter.isTemplateEmpty(''), isTrue);
      expect(SmsPreviewFormatter.isTemplateEmpty('   \n '), isTrue);
      expect(SmsPreviewFormatter.isTemplateEmpty('STK 1'), isFalse);

      expect(SmsPreviewFormatter.buildPreviewMessage(template: ''), isEmpty);
      expect(
        SmsPreviewFormatter.buildPreviewMessage(
          template: '   ',
          selectedNote: SmsQuickNote(label: 'Bảo vệ', content: 'gửi bảo vệ'),
        ),
        isEmpty,
      );
      expect(SmsPreviewFormatter.segmentCount(''), 0);
    });

    test('zero-amount orders still preview cleanly without bank template', () {
      expect(
        SmsPreviewFormatter.buildPreviewMessage(
          template: '',
          selectedNote: SmsQuickNote(
            label: 'Shopee 0đ',
            content: 'đơn shopee 0₫ gửi trong thùng',
          ),
        ),
        'Don hang 0 VND - don shopee 0d gui trong thung',
      );
      expect(
        SmsPreviewFormatter.buildPreviewMessage(
          template: '',
          sampleAmount: '0',
        ),
        'Don hang 0 VND',
      );
    });

    test('placeholder and warning texts never contain personal bank data', () {
      const personal = ['19034108972011', '84336813825', 'Dang Tri Thuc'];
      for (final text in [
        SmsPreviewFormatter.sampleTemplateHintText,
        SmsPreviewFormatter.emptyTemplateWarningText,
        SmsPreviewFormatter.emptyTemplatePreviewHint,
      ]) {
        for (final p in personal) {
          expect(text.toLowerCase().contains(p.toLowerCase()), isFalse);
        }
      }
      expect(
        SmsPreviewFormatter.sampleTemplateHintText,
        'VD: STK 0123456789 - Ngan hang ABC - NGUYEN VAN A',
      );
    });
  });

  group('AppUpdateService ABI-aware asset matching', () {
    const sha =
        'abcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcd';
    const base =
        'https://github.com/thucdang0604/calllog-app/releases/download/v1.2.0';
    final mixedAssets = <Map<String, Object>>[
      {'name': 'calllog.apk', 'browser_download_url': '$base/calllog.apk'},
      {
        'name': 'calllog-arm64-v8a.apk',
        'browser_download_url': '$base/calllog-arm64-v8a.apk',
        'digest': 'sha256:$sha',
      },
      {
        'name': 'calllog-armeabi-v7a.apk',
        'browser_download_url': '$base/calllog-armeabi-v7a.apk',
      },
      {'name': 'notes.txt', 'browser_download_url': '$base/notes.txt'},
    ];

    test('picks the matching ABI split when the device ABI is known', () {
      final arm64 = AppUpdateService.selectReleaseApkAsset(
        mixedAssets,
        preferredAbi: 'arm64-v8a',
      );
      expect(arm64?.downloadUrl, '$base/calllog-arm64-v8a.apk');
      expect(arm64?.sha256, sha);

      final armv7 = AppUpdateService.selectReleaseApkAsset(
        mixedAssets,
        preferredAbi: 'armeabi-v7a',
      );
      expect(armv7?.downloadUrl, '$base/calllog-armeabi-v7a.apk');
      expect(armv7?.sha256, isNull);

      final aliased = AppUpdateService.selectReleaseApkAsset(
        mixedAssets,
        preferredAbi: 'aarch64',
      );
      expect(aliased?.downloadUrl, '$base/calllog-arm64-v8a.apk');
    });

    test('falls back to calllog.apk when ABI is unknown or not published', () {
      expect(
        AppUpdateService.selectReleaseApkAsset(mixedAssets)?.downloadUrl,
        '$base/calllog.apk',
      );
      expect(
        AppUpdateService.selectReleaseApkAsset(
          mixedAssets,
          preferredAbi: 'x86_64',
        )?.downloadUrl,
        '$base/calllog.apk',
      );
      expect(
        AppUpdateService.selectReleaseApkAsset([
          {'name': 'calllog.apk', 'browser_download_url': '$base/calllog.apk'},
        ], preferredAbi: 'arm64-v8a')?.downloadUrl,
        '$base/calllog.apk',
      );
      expect(
        AppUpdateService.selectReleaseApkAsset([
          {'name': 'build-1.apk', 'browser_download_url': '$base/build-1.apk'},
        ], preferredAbi: 'arm64-v8a')?.downloadUrl,
        '$base/build-1.apk',
      );
    });

    test('split-only releases use supported ABI list, else stay ambiguous', () {
      final splitOnly = mixedAssets.skip(1).toList();
      expect(AppUpdateService.selectReleaseApkAsset(splitOnly), isNull);
      expect(
        AppUpdateService.selectReleaseApkAsset(
          splitOnly,
          supportedAbis: const ['x86_64', 'armeabi-v7a', 'arm64-v8a'],
        )?.downloadUrl,
        '$base/calllog-armeabi-v7a.apk',
      );
    });

    test('ABI helpers normalize names and parse asset suffixes', () {
      expect(AppUpdateService.normalizeAbiName(' ARM64-V8A '), 'arm64-v8a');
      expect(AppUpdateService.normalizeAbiName('armv7'), 'armeabi-v7a');
      expect(AppUpdateService.normalizeAbiName(''), isNull);
      expect(AppUpdateService.extractAssetAbi('calllog-x86.apk'), 'x86');
      expect(AppUpdateService.extractAssetAbi('calllog-x86_64.apk'), 'x86_64');
      expect(AppUpdateService.extractAssetAbi('calllog.apk'), isNull);
      expect(AppUpdateService.androidAbiNameFor(Abi.androidArm64), 'arm64-v8a');
      expect(AppUpdateService.androidAbiNameFor(Abi.androidArm), 'armeabi-v7a');
      expect(AppUpdateService.androidAbiNameFor(Abi.windowsX64), isNull);
    });
  });

  group('SimpleHomeScreen split widgets keep state in sync', () {
    late List<MethodCall> calls;
    late String storedTemplate;

    setUp(() async {
      SharedPreferences.setMockInitialValues({});
      calls = <MethodCall>[];
      storedTemplate = '';
      _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
        calls.add(call);
        switch (call.method) {
          case 'getAppSettings':
            return <String, dynamic>{'autoCheckUpdateEnabled': false};
          case 'isCallLogDefaultSmsApp':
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
          case 'isFloatingWindowVisible':
            return false;
          case 'getDisplayCallCount':
            return 4;
          case 'getSmsTemplate':
            return storedTemplate;
          case 'saveSmsTemplate':
            storedTemplate =
                (call.arguments as Map)['template'] as String? ?? '';
            return true;
          case 'getSmsQuickNotes':
            return <dynamic>[];
          case 'saveSmsQuickNotes':
            return true;
          case 'hasSmsPermission':
          case 'hasIncomingSmsPermission':
          case 'getAutoFakeSmsIntent':
            return false;
          default:
            return null;
        }
      });
      _messenger.setMockMethodCallHandler(_updatesChannel, (_) async => null);
      _messenger.setMockMethodCallHandler(_eventsChannel, (_) async => null);
      await AppSettingsService.load(force: true);
    });

    testWidgets(
      'empty sms_template shows amber warning + neutral hint, edits sync across tab switches, and save persists parent state',
      (tester) async {
        tester.view.physicalSize = const Size(360, 740);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        await tester.pumpWidget(
          ChangeNotifierProvider<CallLogProvider>(
            create: (_) => CallLogProvider(),
            child: const MaterialApp(home: SimpleHomeScreen()),
          ),
        );
        await tester.pumpAndSettle();
        expect(calls.where((c) => c.method == 'getSmsTemplate'), isEmpty);

        await tester.tap(find.text('Nhắn tin QR'));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(calls.where((c) => c.method == 'getSmsTemplate').length, 1);

        // Empty template -> clear warning, neutral placeholder, helpful preview.
        expect(
          find.text(SmsPreviewFormatter.emptyTemplateWarningText),
          findsOneWidget,
        );
        expect(
          find.text(SmsPreviewFormatter.emptyTemplatePreviewHint),
          findsOneWidget,
        );
        final field = tester.widget<TextField>(_smsTemplateField());
        expect(field.controller?.text, isEmpty);
        expect(
          field.decoration?.hintText,
          SmsPreviewFormatter.sampleTemplateHintText,
        );
        expect(find.textContaining('19034108972011'), findsNothing);
        expect(find.textContaining('Dang Tri Thuc'), findsNothing);

        // Typing updates warning + preview immediately (shared controller).
        await tester.ensureVisible(_smsTemplateField());
        await tester.enterText(_smsTemplateField(), 'STK 999 Ngân hàng XYZ');
        await tester.pumpAndSettle();
        expect(
          find.text(SmsPreviewFormatter.emptyTemplateWarningText),
          findsNothing,
        );
        expect(find.text('STK 999 Ngan hang XYZ 250.000 VND'), findsOneWidget);

        // Switch away and back: state lives in _SimpleHomeScreenState, no reload.
        await tester.tap(find.text('Đối soát'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Nhắn tin QR'));
        await tester.pumpAndSettle();
        expect(
          tester.widget<TextField>(_smsTemplateField()).controller?.text,
          'STK 999 Ngân hàng XYZ',
        );
        expect(calls.where((c) => c.method == 'getSmsTemplate').length, 1);

        // Add a quick note through the extracted dialog -> parent list + preview update.
        final addNote = find.textContaining('Thêm nút ghi chú (');
        await tester.ensureVisible(addNote);
        await tester.tap(addNote);
        await tester.pumpAndSettle();
        final dialogFields = find.descendant(
          of: find.byType(AlertDialog),
          matching: find.byType(TextField),
        );
        await tester.enterText(dialogFields.at(0), 'Bảo vệ');
        await tester.enterText(dialogFields.at(1), 'gửi bảo vệ');
        await tester.tap(find.widgetWithText(ElevatedButton, 'Thêm'));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(find.text('1/6'), findsOneWidget);
        expect(
          find.text('STK 999 Ngan hang XYZ 250.000 VND - gui bao ve'),
          findsOneWidget,
        );
        final savedNotes = calls.lastWhere(
          (c) => c.method == 'saveSmsQuickNotes',
        );
        expect(
          ((savedNotes.arguments as Map)['notes'] as List).single,
          {'label': 'Bảo vệ', 'content': 'gửi bảo vệ'},
        );

        // Preview chip selection is parent state too.
        await tester.ensureVisible(find.text('Không ghi chú'));
        await tester.tap(find.text('Không ghi chú'));
        await tester.pumpAndSettle();
        expect(find.text('STK 999 Ngan hang XYZ 250.000 VND'), findsOneWidget);

        // Explicit save sends the parent controller value.
        final saveButton = find.text('Lưu mẫu SMS');
        await tester.ensureVisible(saveButton);
        await tester.tap(saveButton);
        await tester.pumpAndSettle();
        expect(storedTemplate, 'STK 999 Ngân hàng XYZ');
        expect(
          find.text('✅ Đã lưu mẫu tin nhắn & các nút ghi chú SMS!'),
          findsOneWidget,
        );

        // Delete the note -> chip removed, persisted, preview fallback stable.
        await tester.ensureVisible(find.byTooltip('Xóa mẫu này'));
        await tester.tap(find.byTooltip('Xóa mẫu này'));
        await tester.pumpAndSettle();
        expect(find.text('0/6'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets('saved non-empty template prefills without warning', (
      tester,
    ) async {
      storedTemplate = 'STK 0123 - ABC Bank - NGUYEN VAN B';
      await tester.pumpWidget(
        ChangeNotifierProvider<CallLogProvider>(
          create: (_) => CallLogProvider(),
          child: const MaterialApp(home: SimpleHomeScreen()),
        ),
      );
      await tester.pumpAndSettle();
      await tester.tap(find.text('Nhắn tin QR'));
      await tester.pumpAndSettle();
      expect(
        tester.widget<TextField>(_smsTemplateField()).controller?.text,
        'STK 0123 - ABC Bank - NGUYEN VAN B',
      );
      expect(
        find.text(SmsPreviewFormatter.emptyTemplateWarningText),
        findsNothing,
      );
    });
  });

  group('Collapsible list screens at 360x640 with keyboard open', () {
    testWidgets(
      'PaymentReconciliationScreen: no overflow, header collapses, search stays pinned, pull-to-refresh reloads',
      (tester) async {
        await _useCompactKeyboardView(tester);
        var loadCount = 0;
        final records = List<Map<String, dynamic>>.generate(
          12,
          (i) => {
            'id': 'rec_$i',
            'channel': i.isEven ? 'sms' : 'zalo',
            'phone': '09000000${i.toString().padLeft(2, '0')}',
            'amount': '${100 + i}.000',
            'sentAt': 1700000000000 + i,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'GHN$i',
            'imagePath': '',
          },
        );
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          if (call.method == 'getPaymentTrackingRecords') {
            loadCount++;
            return records;
          }
          return null;
        });

        await tester.pumpWidget(
          _withKeyboardInsets(const PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(loadCount, 1);

        final search = find.byKey(const ValueKey('payment_search_field'));
        await tester.enterText(search, '0900');
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        // Scroll the view: tall guide/summary collapse, search + tabs stay pinned, list items appear.
        await tester.drag(find.byType(NestedScrollView), const Offset(0, -320));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(
          find.text('Hướng dẫn cài đặt & đối soát chuyển khoản').hitTestable(),
          findsNothing,
        );
        expect(search.hitTestable(), findsOneWidget);
        expect(find.text('Đã xong').hitTestable(), findsWidgets);
        expect(find.textContaining('09000000'), findsWidgets);

        // Clear search keeps controller in sync.
        await tester.tap(find.byIcon(Icons.clear));
        await tester.pumpAndSettle();
        expect(tester.widget<TextField>(search).controller?.text, isEmpty);

        // Scroll back to top and pull to refresh.
        await tester.fling(
          find.byType(NestedScrollView),
          const Offset(0, 600),
          1500,
        );
        await tester.pumpAndSettle();
        await tester.fling(
          find.byType(NestedScrollView),
          const Offset(0, 500),
          1500,
        );
        await tester.pump();
        await tester.pump(const Duration(seconds: 1));
        await tester.pumpAndSettle();
        expect(loadCount, greaterThanOrEqualTo(2));
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'PaymentReconciliationScreen embedded tab renders with keyboard and empty lists',
      (tester) async {
        await _useCompactKeyboardView(tester);
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          if (call.method == 'getPaymentTrackingRecords') return <dynamic>[];
          return null;
        });
        await tester.pumpWidget(
          _withKeyboardInsets(
            const Scaffold(body: PaymentReconciliationScreen(embedded: true)),
          ),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(find.text('Đối soát chuyển khoản'), findsOneWidget);

        // Collapse top header cards to view empty tab content cleanly with keyboard open.
        await tester.drag(find.byType(NestedScrollView), const Offset(0, -260));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(
          find.text('Không có khoản nào đang chờ chuyển.'),
          findsOneWidget,
        );
        await tester.tap(find.text('Đã xong').last);
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(find.text('Chưa có đơn hàng nào hoàn tất.'), findsOneWidget);
      },
    );

    testWidgets(
      'BarcodeScannerScreen: no overflow with keyboard, selection bar pinned at bottom, undo intact',
      (tester) async {
        await _useCompactKeyboardView(tester);
        final nowMs = DateTime.now().millisecondsSinceEpoch;
        final itemsJson = List<String>.generate(
          10,
          (i) =>
              '{"id":"b$i","code":"GHN0000$i","format":"Code 128","timestamp":${nowMs - i}}',
        ).join(',');
        var storedJson = '[$itemsJson]';
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          switch (call.method) {
            case 'getAppSettings':
              return <String, dynamic>{};
            case 'loadBarcodeHistoryJson':
              return storedJson;
            case 'saveBarcodeHistoryJson':
              storedJson = (call.arguments as Map)['json'] as String;
              return true;
            default:
              return null;
          }
        });

        await tester.pumpWidget(
          _withKeyboardInsets(const BarcodeScannerScreen()),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        final search = find.byKey(const ValueKey('barcode_search_field'));
        await tester.enterText(search, 'GHN');
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        // Collapse dashboard by scrolling; search stays pinned and list items appear.
        await tester.drag(find.byType(CustomScrollView), const Offset(0, -260));
        await tester.pumpAndSettle();
        expect(find.text('BẮT ĐẦU QUÉT MÃ').hitTestable(), findsNothing);
        expect(search.hitTestable(), findsOneWidget);
        expect(find.textContaining('GHN0000'), findsWidgets);

        // Enter selection mode -> bottom bar pinned and visible above keyboard.
        await tester.tap(find.text('Chọn mã'));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(
          find.textContaining('Chọn tất cả (10)').hitTestable(),
          findsOneWidget,
        );
        expect(find.byTooltip('Xóa mã đã chọn').hitTestable(), findsOneWidget);
        final barTop = tester.getTopLeft(find.byTooltip('Xóa mã đã chọn')).dy;
        expect(barTop, greaterThan(640 - 280 - 60));
        expect(barTop, lessThan(640 - 280));

        await tester.tap(find.textContaining('Chọn tất cả (10)'));
        await tester.pumpAndSettle();
        expect(find.text('Copy (10)'), findsOneWidget);

        await tester.tap(find.text('Đang chọn'));
        await tester.pumpAndSettle();
        expect(find.byTooltip('Xóa mã đã chọn'), findsNothing);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'CallRecordingsScreen: setup card collapses, search pinned, bottom player pinned, pull-to-refresh works',
      (tester) async {
        await _useCompactKeyboardView(tester);
        var recordingsLoads = 0;
        final nowMs = DateTime.now().millisecondsSinceEpoch;
        final recs = List<Map<String, dynamic>>.generate(
          10,
          (i) => {
            'id': 'r$i',
            'filePath': '/tmp/r$i.m4a',
            'phoneNumber': '090912345$i',
            'normalizedNumber': '090912345$i',
            'contactName': 'Khách $i',
            'callType': 1,
            'startedAt': nowMs - 60000 * (i + 1),
            'endedAt': nowMs - 60000 * i,
            'durationMs': 30000,
            'fileSizeBytes': 102400,
            'audioSource': 'mic',
          },
        );
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          switch (call.method) {
            case 'getAppSettings':
              return <String, dynamic>{};
            case 'hasCallRecordingPermissions':
            case 'hasOverlayPermission':
              return false;
            case 'getCallRecordings':
              recordingsLoads++;
              return recs;
            case 'getCallRecordingAudioSource':
              return 'auto';
            case 'getCallRecordingPlaybackState':
              return <String, dynamic>{
                'status': 'playing',
                'filePath': '/tmp/r0.m4a',
                'positionMs': 5000,
                'durationMs': 30000,
              };
            case 'getCallRecordingDiagnostic':
              return <String, dynamic>{};
            case 'getSystemCallRecSyncStatus':
              return <String, dynamic>{'isReady': false};
            default:
              return null;
          }
        });

        await tester.pumpWidget(
          _withKeyboardInsets(const CallRecordingsScreen()),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(
          find.text('Đồng bộ ghi âm có sẵn trên thiết bị'),
          findsOneWidget,
        );
        expect(
          find.text('Kích hoạt nút Ghi âm chủ động trong cuộc gọi'),
          findsNothing,
        );

        // Bottom player is pinned above keyboard.
        expect(find.byTooltip('Dừng phát').hitTestable(), findsOneWidget);
        final playerTop = tester.getTopLeft(find.byTooltip('Dừng phát')).dy;
        expect(playerTop, lessThan(640 - 280));

        // Scroll: setup cards collapse away, search becomes pinned & reachable.
        await tester.drag(find.byType(CustomScrollView), const Offset(0, -450));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(
          find.text('Đồng bộ ghi âm có sẵn trên thiết bị').hitTestable(),
          findsNothing,
        );

        final search = find.byKey(
          const ValueKey('call_recordings_search_field'),
        );
        expect(search.hitTestable(), findsOneWidget);
        expect(find.byTooltip('Dừng phát').hitTestable(), findsOneWidget);

        await tester.enterText(search, 'Khách 2');
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(
          find.descendant(
            of: find.byType(Card),
            matching: find.text('Khách 2'),
          ),
          findsOneWidget,
        );

        await tester.tap(find.byIcon(Icons.clear));
        await tester.pumpAndSettle();
        expect(tester.widget<TextField>(search).controller?.text, isEmpty);

        // Scroll back to top, then pull to refresh.
        final loadsBefore = recordingsLoads;
        await tester.fling(
          find.byType(CustomScrollView),
          const Offset(0, 800),
          2000,
        );
        await tester.pumpAndSettle();
        await tester.fling(
          find.byType(CustomScrollView),
          const Offset(0, 500),
          1500,
        );
        await tester.pump();
        await tester.pump(const Duration(seconds: 1));
        await tester.pumpAndSettle();
        expect(recordingsLoads, greaterThan(loadsBefore));
        expect(tester.takeException(), isNull);
      },
    );
  });
}
