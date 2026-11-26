import 'package:call_log_manager/models/call_recording_item.dart';
import 'package:call_log_manager/providers/call_log_provider.dart';
import 'package:call_log_manager/screens/call_recordings_screen.dart';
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
    _messenger.setMockMethodCallHandler(_updatesChannel, null);
    _messenger.setMockMethodCallHandler(_eventsChannel, null);
  });

  group('CallRecordingItem H1.4 pin & note model', () {
    test(
      'fromMap stays backward-compatible when isPinned/note are omitted and parses/bounds values',
      () {
        final legacy = CallRecordingItem.fromMap({
          'id': 'legacy_1',
          'filePath': '/tmp/legacy_1.m4a',
          'phoneNumber': '0901234567',
          'normalizedNumber': '0901234567',
          'contactName': 'Anh Nam',
          'callType': 1,
          'callLogId': 11,
          'startedAt': 1700000000000,
          'endedAt': 1700000030000,
          'durationMs': 30000,
          'fileSizeBytes': 120000,
          'audioSource': 'mic',
        });

        expect(legacy.isPinned, isFalse);
        expect(legacy.note, isEmpty);
        expect(legacy.hasNote, isFalse);

        final longNote = '   ${'A' * 240}   ';
        final modern = CallRecordingItem.fromMap({
          'id': 'modern_1',
          'filePath': '/tmp/modern_1.m4a',
          'phoneNumber': '0909888777',
          'normalizedNumber': '0909888777',
          'contactName': 'Chị Hoa',
          'callType': 2,
          'callLogId': 12,
          'startedAt': 1700000100000,
          'endedAt': 1700000160000,
          'durationMs': 60000,
          'fileSizeBytes': 240000,
          'audioSource': 'camcorder',
          'isPinned': true,
          'note': longNote,
        });

        expect(modern.isPinned, isTrue);
        expect(modern.hasNote, isTrue);
        expect(modern.note.length, CallRecordingItem.maxNoteLength);
        expect(modern.note, 'A' * 200);

        final copied = legacy.copyWith(
          isPinned: true,
          note: '  Gửi bảo vệ cổng B  ',
        );
        expect(copied.id, 'legacy_1');
        expect(copied.isPinned, isTrue);
        expect(copied.note, 'Gửi bảo vệ cổng B');
        expect(copied.hasNote, isTrue);

        final serialized = copied.toMap();
        expect(serialized['isPinned'], isTrue);
        expect(serialized['note'], 'Gửi bảo vệ cổng B');
        expect(serialized['startedAt'], 1700000000000);
      },
    );
  });

  group('CallRecordingsScreen H1.4 pin, note, search, delete & layout', () {
    late List<Map<String, dynamic>> recordingsStore;
    late List<MethodCall> recordedCalls;

    void installCallRecordingsMock({
      List<Map<String, dynamic>>? initialRecordings,
      Map<String, dynamic>? playbackState,
    }) {
      recordedCalls = <MethodCall>[];
      final nowMs = DateTime.now().millisecondsSinceEpoch;
      recordingsStore = initialRecordings ??
          <Map<String, dynamic>>[
            {
              'id': 'rec_1',
              'filePath': '/tmp/rec_1.m4a',
              'phoneNumber': '0901111222',
              'normalizedNumber': '0901111222',
              'contactName': 'Khách A',
              'callType': 1,
              'callLogId': 101,
              'startedAt': nowMs - 120000,
              'endedAt': nowMs - 90000,
              'durationMs': 30000,
              'fileSizeBytes': 102400,
              'audioSource': 'mic',
              'isPinned': false,
              'note': '',
            },
            {
              'id': 'rec_2',
              'filePath': '/tmp/rec_2.m4a',
              'phoneNumber': '0903333444',
              'normalizedNumber': '0903333444',
              'contactName': 'Khách B',
              'callType': 2,
              'callLogId': 102,
              'startedAt': nowMs - 60000,
              'endedAt': nowMs - 30000,
              'durationMs': 30000,
              'fileSizeBytes': 204800,
              'audioSource': 'camcorder',
              'isPinned': true,
              'note': 'Khiếu nại giao thiếu hàng',
            },
          ];

      _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
        recordedCalls.add(call);
        switch (call.method) {
          case 'getAppSettings':
            return <String, dynamic>{};
          case 'hasCallRecordingPermissions':
          case 'hasOverlayPermission':
            return true;
          case 'getCallRecordings':
            return recordingsStore
                .map((e) => Map<String, dynamic>.from(e))
                .toList();
          case 'getCallRecordingAudioSource':
            return 'auto';
          case 'getCallRecordingPlaybackState':
            return playbackState ??
                <String, dynamic>{
                  'status': 'idle',
                  'filePath': '',
                  'positionMs': 0,
                  'durationMs': 0,
                };
          case 'getCallRecordingDiagnostic':
            return <String, dynamic>{};
          case 'getSystemCallRecSyncStatus':
            return <String, dynamic>{
              'isReady': true,
              'hasTreePermission': true,
              'folderLabel': 'call_rec',
            };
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
          case 'setCallRecordingPinned':
            final args = Map<String, dynamic>.from(call.arguments as Map);
            for (final item in recordingsStore) {
              if (item['id'] == args['id']) {
                item['isPinned'] = args['isPinned'] == true;
                return true;
              }
            }
            return false;
          case 'setCallRecordingNote':
            final args = Map<String, dynamic>.from(call.arguments as Map);
            for (final item in recordingsStore) {
              if (item['id'] == args['id']) {
                item['note'] = (args['note'] ?? '').toString();
                return true;
              }
            }
            return false;
          case 'deleteCallRecordings':
            final args = Map<String, dynamic>.from(call.arguments as Map);
            final ids = List<String>.from(args['ids'] as List);
            final before = recordingsStore.length;
            recordingsStore.removeWhere((e) => ids.contains(e['id']));
            return before - recordingsStore.length;
          case 'deleteCallRecordingsByDate':
            final args = Map<String, dynamic>.from(call.arguments as Map);
            final mode = args['mode'] as String;
            final startMs = args['startMs'] as int;
            final endMs = args['endMs'] as int;
            final before = recordingsStore.length;
            recordingsStore.removeWhere((e) {
              if (e['isPinned'] == true) return false;
              final ts = e['startedAt'] as int;
              if (mode == 'on_date') return ts >= startMs && ts <= endMs;
              return ts <= endMs;
            });
            return before - recordingsStore.length;
          default:
            return null;
        }
      });
    }

    testWidgets(
      'pin toggle calls setCallRecordingPinned, updates amber badge, SnackBar, and Đã ghim filter chip',
      (tester) async {
        tester.view.physicalSize = const Size(400, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        installCallRecordingsMock();
        await tester.pumpWidget(
          const MaterialApp(home: CallRecordingsScreen()),
        );
        await tester.pumpAndSettle();

        // Initially 1 pinned item (Khách B)
        expect(find.widgetWithText(ChoiceChip, 'Đã ghim (1)'), findsOneWidget);
        expect(find.text('Đã ghim · Miễn xóa 30 ngày'), findsOneWidget);

        // Tap Pin on unpinned Khách A
        await tester.tap(find.byIcon(Icons.push_pin_outlined).first);
        await tester.pumpAndSettle();

        final pinCall = recordedCalls.lastWhere(
          (c) => c.method == 'setCallRecordingPinned',
        );
        expect(pinCall.arguments, {'id': 'rec_1', 'isPinned': true});
        expect(
          find.text('Đã ghim — miễn tự xóa sau 30 ngày'),
          findsOneWidget,
        );
        expect(find.widgetWithText(ChoiceChip, 'Đã ghim (2)'), findsOneWidget);
        expect(find.text('Đã ghim · Miễn xóa 30 ngày'), findsNWidgets(2));

        // Filter by Đã ghim (2) -> both cards visible
        await tester.tap(find.widgetWithText(ChoiceChip, 'Đã ghim (2)'));
        await tester.pumpAndSettle();
        expect(find.text('Khách A'), findsOneWidget);
        expect(find.text('Khách B'), findsOneWidget);

        // Unpin Khách A while in Đã ghim filter -> disappears from pinned filter
        await tester.tap(find.text('Bỏ ghim').first);
        await tester.pumpAndSettle();

        final unpinCall = recordedCalls.lastWhere(
          (c) => c.method == 'setCallRecordingPinned',
        );
        expect(unpinCall.arguments, {'id': 'rec_1', 'isPinned': false});
        expect(find.text('Đã bỏ ghim'), findsOneWidget);
        expect(find.widgetWithText(ChoiceChip, 'Đã ghim (1)'), findsOneWidget);
        expect(find.text('Khách A'), findsNothing);
        expect(find.text('Khách B'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'note editor quick tag selection, custom note save, clear note, and note search work cleanly',
      (tester) async {
        tester.view.physicalSize = const Size(400, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        installCallRecordingsMock();
        await tester.pumpWidget(
          const MaterialApp(home: CallRecordingsScreen()),
        );
        await tester.pumpAndSettle();

        // Open note editor on Khách A (currently no note)
        await tester.tap(find.byIcon(Icons.edit_note_rounded).first);
        await tester.pumpAndSettle();

        expect(find.text('Ghi chú cuộc gọi'), findsOneWidget);
        expect(find.text('Gửi bảo vệ'), findsOneWidget);
        expect(find.text('Gửi hàng xóm'), findsOneWidget);
        expect(find.text('Hẹn giao lại'), findsOneWidget);
        expect(find.text('Khiếu nại'), findsOneWidget);
        expect(find.text('Khách đổi địa chỉ'), findsOneWidget);

        // Tap quick tag "Gửi bảo vệ"
        await tester.tap(find.widgetWithText(ChoiceChip, 'Gửi bảo vệ'));
        await tester.pumpAndSettle();

        final noteField = find.byKey(const ValueKey('recording_note_text_field'));
        expect(
          tester.widget<TextField>(noteField).controller?.text,
          'Gửi bảo vệ',
        );

        // Customize text and save
        await tester.enterText(noteField, 'Gửi bảo vệ cổng B lúc 15h');
        await tester.pumpAndSettle();
        await tester.tap(find.widgetWithText(FilledButton, 'Lưu'));
        await tester.pumpAndSettle();

        final noteCall = recordedCalls.lastWhere(
          (c) => c.method == 'setCallRecordingNote',
        );
        expect(noteCall.arguments, {
          'id': 'rec_1',
          'note': 'Gửi bảo vệ cổng B lúc 15h',
        });
        expect(find.text('Gửi bảo vệ cổng B lúc 15h'), findsOneWidget);

        // Search by note content ("Gửi bảo vệ") -> matches Khách A only
        final searchField = find.byKey(
          const ValueKey('call_recordings_search_field'),
        );
        await tester.enterText(searchField, 'Gửi bảo vệ');
        await tester.pumpAndSettle();
        expect(find.text('Khách A'), findsOneWidget);
        expect(find.text('Khách B'), findsNothing);

        // Search by "Khiếu nại" -> matches Khách B only
        await tester.enterText(searchField, 'Khiếu nại');
        await tester.pumpAndSettle();
        expect(find.text('Khách A'), findsNothing);
        expect(find.text('Khách B'), findsOneWidget);

        // Clear search and test "Xóa ghi chú" on Khách A
        await tester.tap(find.byIcon(Icons.clear));
        await tester.pumpAndSettle();
        await tester.tap(find.byIcon(Icons.edit_note_rounded).first);
        await tester.pumpAndSettle();
        await tester.tap(find.widgetWithText(TextButton, 'Xóa ghi chú'));
        await tester.pumpAndSettle();

        final clearNoteCall = recordedCalls.lastWhere(
          (c) => c.method == 'setCallRecordingNote',
        );
        expect(clearNoteCall.arguments, {'id': 'rec_1', 'note': ''});
        expect(find.text('Gửi bảo vệ cổng B lúc 15h'), findsNothing);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'single-delete warns when item is pinned and Xóa theo ngày preserves pinned files',
      (tester) async {
        tester.view.physicalSize = const Size(400, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        installCallRecordingsMock();
        await tester.pumpWidget(
          const MaterialApp(home: CallRecordingsScreen()),
        );
        await tester.pumpAndSettle();

        // 1) Open popup menu on pinned Khách B (second card) -> single-delete warning
        await tester.tap(find.byIcon(Icons.more_vert).at(1));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Xóa file này'));
        await tester.pumpAndSettle();

        expect(
          find.textContaining('File này đang được ghim giữ'),
          findsOneWidget,
        );
        await tester.tap(find.widgetWithText(TextButton, 'Hủy'));
        await tester.pumpAndSettle();

        // 2) Open "Xóa theo ngày" -> choose "Xóa các file trong 1 ngày cụ thể" -> pick today
        await tester.tap(find.byTooltip('Xóa theo ngày'));
        await tester.pumpAndSettle();
        expect(
          find.textContaining('Các file đã ghim sẽ được giữ lại'),
          findsOneWidget,
        );

        await tester.tap(find.text('Xóa các file trong 1 ngày cụ thể'));
        await tester.pumpAndSettle();

        // Confirm today's date in DatePickerDialog
        await tester.tap(find.text('OK'));
        await tester.pumpAndSettle();

        // Confirmation dialog should note pinned files are preserved and only count 1 unpinned item
        expect(
          find.textContaining('Các file đã ghim sẽ được giữ lại'),
          findsOneWidget,
        );
        expect(find.widgetWithText(FilledButton, 'Xóa (1)'), findsOneWidget);

        await tester.tap(find.widgetWithText(FilledButton, 'Xóa (1)'));
        await tester.pumpAndSettle();

        // Unpinned Khách A deleted; pinned Khách B preserved!
        expect(find.text('Khách A'), findsNothing);
        expect(find.text('Khách B'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      '360x640 with 280dp keyboard has zero layout overflow on CallRecordingsScreen and Note Editor dialog',
      (tester) async {
        tester.view.physicalSize = const Size(360, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        installCallRecordingsMock(
          playbackState: <String, dynamic>{
            'status': 'playing',
            'filePath': '/tmp/rec_2.m4a',
            'positionMs': 8000,
            'durationMs': 30000,
          },
        );

        await tester.pumpWidget(
          _withKeyboardInsets(const CallRecordingsScreen()),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        // Scroll to recording cards and open Note Editor while 280dp keyboard is open
        final customScroll = find.descendant(
          of: find.byType(CustomScrollView),
          matching: find.byType(Scrollable),
        ).first;
        await tester.scrollUntilVisible(
          find.byIcon(Icons.edit_note_rounded),
          120,
          scrollable: customScroll,
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        await tester.tap(find.byIcon(Icons.edit_note_rounded).first);
        await tester.pumpAndSettle();
        expect(find.text('Ghi chú cuộc gọi'), findsOneWidget);
        expect(tester.takeException(), isNull);

        await tester.tap(find.widgetWithText(TextButton, 'Hủy'));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'SimpleHomeScreen HomeDeliveryTab shows pin badge, note snippet, and 1-tap pin toggle on 360dp',
      (tester) async {
        tester.view.physicalSize = const Size(360, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        SharedPreferences.setMockInitialValues({});
        final nowMs = DateTime.now().millisecondsSinceEpoch;
        final homeRecordings = <Map<String, dynamic>>[
          {
            'id': 'home_rec_1',
            'filePath': '/tmp/home_rec_1.m4a',
            'phoneNumber': '0908889999',
            'normalizedNumber': '0908889999',
            'contactName': 'Anh Tuấn',
            'callType': 2,
            'callLogId': 55,
            'startedAt': nowMs - 45000,
            'endedAt': nowMs - 15000,
            'durationMs': 30000,
            'fileSizeBytes': 150000,
            'audioSource': 'mic',
            'isPinned': false,
            'note': 'Gửi bảo vệ sảnh A',
          },
        ];
        final pinCalls = <MethodCall>[];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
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
            case 'isFloatingWindowVisible':
              return false;
            case 'getDisplayCallCount':
              return 4;
            case 'getCallLogs':
              return <Map<String, dynamic>>[
                {
                  'id': 55,
                  'number': '0908889999',
                  'name': 'Anh Tuấn',
                  'duration': 30,
                  'ringDuration': 2,
                  'timestamp': nowMs - 45000,
                  'callType': 2,
                },
              ];
            case 'getCallRecordings':
              return homeRecordings
                  .map((e) => Map<String, dynamic>.from(e))
                  .toList();
            case 'getCallRecordingPlaybackState':
              return <String, dynamic>{
                'status': 'playing',
                'filePath': '/tmp/home_rec_1.m4a',
                'positionMs': 5000,
                'durationMs': 30000,
              };
            case 'setCallRecordingPinned':
              pinCalls.add(call);
              final args = Map<String, dynamic>.from(call.arguments as Map);
              homeRecordings[0]['isPinned'] = args['isPinned'] == true;
              return true;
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
            child: const MaterialApp(home: SimpleHomeScreen()),
          ),
        );
        await tester.pumpAndSettle();

        expect(find.text('Gửi bảo vệ sảnh A'), findsWidgets);
        expect(tester.takeException(), isNull);

        // Tap 1-tap Pin toggle on the Home quick-play recording preview
        await tester.ensureVisible(find.text('Ghim'));
        await tester.tap(find.text('Ghim'));
        await tester.pumpAndSettle();

        expect(pinCalls, hasLength(1));
        expect(pinCalls.single.arguments, {
          'id': 'home_rec_1',
          'isPinned': true,
        });
        expect(find.text('Đã ghim'), findsWidgets);
        expect(tester.takeException(), isNull);
      },
    );
  });
}
