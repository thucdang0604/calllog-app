import 'package:call_log_manager/providers/call_log_provider.dart';
import 'package:call_log_manager/screens/simple_home_screen.dart';
import 'package:call_log_manager/services/app_settings_service.dart';
import 'package:call_log_manager/widgets/carrier_profile_card.dart';
import 'package:call_log_manager/widgets/home/home_utilities_tab.dart';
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

  group('H3.3 models & validation', () {
    test('starter route presets never hardcode any personal bank info', () {
      const forbidden = ['19034108972011', '84336813825', 'dang tri thuc'];
      final starters = SmsRoutePreset.buildStarterPresets(
        currentTemplate: '',
        currentQuickNotes: const [],
      );
      expect(starters.length, 3);
      expect(starters.map((p) => p.id), ['default', 'apartment', 'street']);

      for (final preset in starters) {
        expect(preset.smsTemplate, isEmpty);
        final serialized = preset.toJson().toString().toLowerCase();
        for (final token in forbidden) {
          expect(serialized.contains(token), isFalse);
        }
      }
      expect(starters[1].quickNotes.length, 6);
      expect(starters[2].quickNotes.length, 6);
    });

    test('starter default preset preserves existing user template and notes', () {
      final notes = [
        SmsQuickNote(label: 'Cổng sau', content: 'gui cong sau'),
      ];
      final starters = SmsRoutePreset.buildStarterPresets(
        currentTemplate: 'STK 012345 - VCB - NGUYEN VAN A',
        currentQuickNotes: notes,
      );
      expect(starters.first.id, 'default');
      expect(starters.first.smsTemplate, 'STK 012345 - VCB - NGUYEN VAN A');
      expect(starters.first.quickNotes.single.label, 'Cổng sau');
      expect(starters[1].smsTemplate, isEmpty);
      expect(starters[2].smsTemplate, isEmpty);
    });

    test('CarrierProfileConfig validates custom Android package names strictly', () {
      expect(
        CarrierProfileConfig.isValidCustomPackage('com.custom.driver'),
        isTrue,
      );
      expect(
        CarrierProfileConfig.isValidCustomPackage('vn.shipper_app.v2'),
        isTrue,
      );

      expect(CarrierProfileConfig.isValidCustomPackage(''), isFalse);
      expect(CarrierProfileConfig.isValidCustomPackage('   '), isFalse);
      expect(CarrierProfileConfig.isValidCustomPackage('nodotpackage'), isFalse);
      expect(
        CarrierProfileConfig.isValidCustomPackage('com.bad package'),
        isFalse,
      );
      expect(CarrierProfileConfig.isValidCustomPackage('com.bad/pkg'), isFalse);
      expect(CarrierProfileConfig.isValidCustomPackage('.com.leading'), isFalse);
      expect(CarrierProfileConfig.isValidCustomPackage('com.trailing.'), isFalse);
      expect(CarrierProfileConfig.isValidCustomPackage('com..double'), isFalse);
    });

    test('CarrierProfileConfig.fromMap sanitizes primary and secondary ids', () {
      final parsed = CarrierProfileConfig.fromMap({
        'primaryId': 'spx',
        'secondaryIds': ['spx', 'ghtk', 'ghtk', 'unknown', 'jt'],
        'customPackage': ' com.custom.app ',
        'carriers': [
          {'id': 'ghn', 'name': 'GHN — Giao Hàng Nhanh', 'installed': true},
          {'id': 'spx', 'name': 'SPX Express', 'installed': true},
          {'id': 'ghtk', 'name': 'GHTK — Giao Hàng Tiết Kiệm', 'installed': false},
          {'id': 'jt', 'name': 'J&T Express', 'installed': false},
          {'id': 'vtp', 'name': 'Viettel Post', 'installed': false},
          {'id': 'best', 'name': 'Best Express', 'installed': false},
          {'id': 'custom', 'name': 'Hãng khác (Tùy chỉnh)', 'installed': false},
        ],
      });
      expect(parsed.primaryId, 'spx');
      expect(parsed.secondaryIds, ['ghtk', 'jt']);
      expect(parsed.customPackage, 'com.custom.app');
      expect(parsed.carriers.first.installed, isTrue);
    });
  });

  group('H3.3 Route SMS Presets in HomeMessagingQrTab / SimpleHomeScreen', () {
    late List<MethodCall> calls;
    late String storedTemplate;
    late List<Map<String, String>> storedNotes;
    late String activePresetId;
    late List<Map<String, dynamic>> storedPresets;

    setUp(() async {
      SharedPreferences.setMockInitialValues({});
      calls = <MethodCall>[];
      storedTemplate = 'STK 888999 - VCB - NGUYEN VAN A';
      storedNotes = [
        {'label': 'Bảo vệ', 'content': 'gui hang tai bao ve'},
      ];
      activePresetId = 'default';
      storedPresets = [
        {
          'id': 'default',
          'name': 'Mặc định',
          'smsTemplate': storedTemplate,
          'quickNotes': List<Map<String, String>>.from(storedNotes),
        },
        {
          'id': 'apartment',
          'name': 'Tuyến Chung cư',
          'smsTemplate': '',
          'quickNotes': [
            {'label': 'Gửi sảnh', 'content': 'gui hang tai sanh chung cu'},
            {'label': 'Gửi bảo vệ', 'content': 'gui hang tai bao ve toa nha'},
            {'label': 'Gửi tủ đồ', 'content': 'gui hang vao tu do thong minh'},
            {'label': 'Lên tầng', 'content': 'em dang len tang giao hang'},
            {'label': 'Hẹn tối', 'content': 'hen giao lai buoi toi'},
            {'label': '0đ gửi sảnh', 'content': 'don 0d em gui tai sanh'},
          ],
        },
        {
          'id': 'street',
          'name': 'Tuyến Nhà phố',
          'smsTemplate': 'STK 777666 - MB - TUYEN NHA PHO',
          'quickNotes': [
            {'label': 'Treo cổng', 'content': 'em treo hang tai cong nha'},
            {'label': 'Gửi hàng xóm', 'content': 'gui hang nho nha hang xom'},
          ],
        },
      ];

      _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
        calls.add(call);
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
          case 'getSmsTemplate':
            return storedTemplate;
          case 'saveSmsTemplate':
            storedTemplate =
                (call.arguments as Map)['template'] as String? ?? '';
            return true;
          case 'getSmsQuickNotes':
            return storedNotes;
          case 'saveSmsQuickNotes':
            final raw = (call.arguments as Map)['notes'] as List? ?? const [];
            storedNotes = raw
                .map(
                  (e) => {
                    'label': (e as Map)['label'].toString(),
                    'content': e['content'].toString(),
                  },
                )
                .toList();
            return true;
          case 'getSmsRoutePresets':
            return <String, dynamic>{
              'activeId': activePresetId,
              'presets': storedPresets,
            };
          case 'saveSmsRoutePresets':
            final args = call.arguments as Map;
            final nextList = (args['presets'] as List)
                .map((e) => Map<String, dynamic>.from(e as Map))
                .toList();
            storedPresets = nextList;
            if (args['activeId'] != null) {
              activePresetId = args['activeId'].toString();
            }
            return true;
          case 'switchSmsRoutePreset':
            final targetId = (call.arguments as Map)['presetId'].toString();
            final target = storedPresets.firstWhere(
              (p) => p['id'] == targetId,
            );
            activePresetId = targetId;
            final targetTpl = (target['smsTemplate'] ?? '').toString();
            if (targetTpl.trim().isNotEmpty || storedTemplate.trim().isEmpty) {
              storedTemplate = targetTpl;
            }
            final targetNotes = (target['quickNotes'] as List)
                .map(
                  (e) => {
                    'label': (e as Map)['label'].toString(),
                    'content': e['content'].toString(),
                  },
                )
                .toList();
            storedNotes = targetNotes;
            return <String, dynamic>{
              'activeId': activePresetId,
              'smsTemplate': storedTemplate,
              'quickNotes': storedNotes,
              'presets': storedPresets,
            };
          default:
            return null;
        }
      });
      _messenger.setMockMethodCallHandler(_updatesChannel, (_) async => null);
      _messenger.setMockMethodCallHandler(_eventsChannel, (_) async => null);
      await AppSettingsService.load(force: true);
    });

    testWidgets(
      '1-tap route preset switching updates smsTemplateController, quickNotes & live preview atomically',
      (tester) async {
        await _useCompactPhoneView(tester, size: const Size(360, 760));

        await tester.pumpWidget(
          ChangeNotifierProvider<CallLogProvider>(
            create: (_) => CallLogProvider(),
            child: const MaterialApp(home: SimpleHomeScreen()),
          ),
        );
        await tester.pumpAndSettle();

        await tester.tap(find.text('Nhắn tin QR'));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        expect(find.byKey(const ValueKey('route_preset_switcher')), findsOneWidget);
        expect(find.text('Bộ mẫu theo tuyến (3/5)'), findsOneWidget);
        expect(
          tester.widget<TextField>(_smsTemplateField()).controller?.text,
          'STK 888999 - VCB - NGUYEN VAN A',
        );
        expect(find.text('1/6'), findsOneWidget);

        // Tap 'Tuyến Chung cư' (empty own template -> keeps existing bank STK, swaps 6 quick notes!)
        final apartmentChip = find.byKey(
          const ValueKey('route_preset_chip_apartment'),
        );
        await tester.ensureVisible(apartmentChip);
        await tester.tap(apartmentChip);
        await tester.pumpAndSettle();

        expect(
          calls.where((c) => c.method == 'switchSmsRoutePreset').last.arguments,
          {'presetId': 'apartment'},
        );
        expect(
          tester.widget<TextField>(_smsTemplateField()).controller?.text,
          'STK 888999 - VCB - NGUYEN VAN A',
        );
        expect(find.text('6/6'), findsOneWidget);
        expect(
          find.text(
            'STK 888999 - VCB - NGUYEN VAN A 250.000 VND - gui hang tai sanh chung cu',
          ),
          findsOneWidget,
        );

        // Tap 'Tuyến Nhà phố' (distinct non-empty template -> updates BOTH template & quick notes!)
        final streetChip = find.byKey(
          const ValueKey('route_preset_chip_street'),
        );
        await tester.ensureVisible(streetChip);
        await tester.tap(streetChip);
        await tester.pumpAndSettle();

        expect(
          tester.widget<TextField>(_smsTemplateField()).controller?.text,
          'STK 777666 - MB - TUYEN NHA PHO',
        );
        expect(find.text('2/6'), findsOneWidget);
        expect(
          find.text(
            'STK 777666 - MB - TUYEN NHA PHO 250.000 VND - em treo hang tai cong nha',
          ),
          findsOneWidget,
        );
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'creating custom presets up to 5 disables + Thêm tuyến, and deleting restores fallback preset',
      (tester) async {
        await _useCompactPhoneView(tester, size: const Size(360, 760));

        await tester.pumpWidget(
          ChangeNotifierProvider<CallLogProvider>(
            create: (_) => CallLogProvider(),
            child: const MaterialApp(home: SimpleHomeScreen()),
          ),
        );
        await tester.pumpAndSettle();

        await tester.tap(find.text('Nhắn tin QR'));
        await tester.pumpAndSettle();

        // Create 4th preset: Tuyến Công ty
        await tester.ensureVisible(
          find.byKey(const ValueKey('route_preset_add_btn')),
        );
        await tester.tap(find.byKey(const ValueKey('route_preset_add_btn')));
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('create_route_preset_dialog')),
          findsOneWidget,
        );
        await tester.enterText(
          find.byKey(const ValueKey('create_route_preset_name_field')),
          'Tuyến Công ty',
        );
        await tester.tap(
          find.byKey(const ValueKey('create_route_preset_submit_btn')),
        );
        await tester.pumpAndSettle();

        expect(find.text('Bộ mẫu theo tuyến (4/5)'), findsOneWidget);
        expect(find.text('Tuyến Công ty'), findsOneWidget);

        // Create 5th preset: Tuyến Chợ -> hits 5/5 cap
        await tester.ensureVisible(
          find.byKey(const ValueKey('route_preset_add_btn')),
        );
        await tester.tap(find.byKey(const ValueKey('route_preset_add_btn')));
        await tester.pumpAndSettle();
        await tester.enterText(
          find.byKey(const ValueKey('create_route_preset_name_field')),
          'Tuyến Chợ',
        );
        await tester.tap(
          find.byKey(const ValueKey('create_route_preset_submit_btn')),
        );
        await tester.pumpAndSettle();

        expect(find.text('Bộ mẫu theo tuyến (5/5)'), findsOneWidget);
        final addChipAtCap = tester.widget<ActionChip>(
          find.byKey(const ValueKey('route_preset_add_btn')),
        );
        expect(addChipAtCap.onPressed, isNull);

        // Delete active custom preset ('Tuyến Chợ') via manage dialog -> drops back to 4/5 & 'default'
        await tester.ensureVisible(
          find.byKey(const ValueKey('route_preset_manage_btn')),
        );
        await tester.tap(find.byKey(const ValueKey('route_preset_manage_btn')));
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('edit_route_preset_dialog')),
          findsOneWidget,
        );
        await tester.tap(
          find.byKey(const ValueKey('edit_route_preset_delete_btn')),
        );
        await tester.pumpAndSettle();

        expect(find.text('Bộ mẫu theo tuyến (4/5)'), findsOneWidget);
        expect(find.text('Tuyến Chợ'), findsNothing);
        expect(activePresetId, 'default');
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'HomeMessagingQrTab route presets and dialogs render with 0 overflow at 360x640 + 280dp keyboard',
      (tester) async {
        await _useCompactPhoneView(tester, size: const Size(360, 640));

        await tester.pumpWidget(
          ChangeNotifierProvider<CallLogProvider>(
            create: (_) => CallLogProvider(),
            child: _withKeyboardInsets(const SimpleHomeScreen()),
          ),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        await tester.tap(find.text('Nhắn tin QR'));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        // Open create route preset dialog under 280dp keyboard
        await tester.ensureVisible(
          find.byKey(const ValueKey('route_preset_add_btn')),
        );
        await tester.tap(find.byKey(const ValueKey('route_preset_add_btn')));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        await tester.tap(find.text('Hủy'));
        await tester.pumpAndSettle();

        // Open manage route preset dialog under 280dp keyboard
        await tester.ensureVisible(
          find.byKey(const ValueKey('route_preset_manage_btn')),
        );
        await tester.tap(find.byKey(const ValueKey('route_preset_manage_btn')));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        await tester.tap(find.text('Hủy'));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
      },
    );
  });

  group('H3.3 CarrierProfileCard & HomeUtilitiesTab', () {
    testWidgets(
      'selects primary/secondary carriers, validates custom package, and calls saveCarrierProfileConfig',
      (tester) async {
        await _useCompactPhoneView(tester, size: const Size(360, 760));

        final calls = <MethodCall>[];
        var savedPrimary = 'ghn';
        var savedSecondary = <String>[];
        var savedCustomPkg = '';

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          switch (call.method) {
            case 'getCarrierProfileConfig':
              return <String, dynamic>{
                'primaryId': savedPrimary,
                'secondaryIds': savedSecondary,
                'customPackage': savedCustomPkg,
                'carriers': [
                  {
                    'id': 'ghn',
                    'name': 'GHN — Giao Hàng Nhanh',
                    'installed': true,
                  },
                  {'id': 'spx', 'name': 'SPX Express', 'installed': true},
                  {
                    'id': 'ghtk',
                    'name': 'GHTK — Giao Hàng Tiết Kiệm',
                    'installed': false,
                  },
                  {'id': 'jt', 'name': 'J&T Express', 'installed': false},
                  {'id': 'vtp', 'name': 'Viettel Post', 'installed': false},
                  {'id': 'best', 'name': 'Best Express', 'installed': false},
                  {
                    'id': 'custom',
                    'name': 'Hãng khác (Tùy chỉnh)',
                    'installed': savedCustomPkg.isNotEmpty,
                  },
                ],
              };
            case 'saveCarrierProfileConfig':
              final args = Map<String, dynamic>.from(call.arguments as Map);
              savedPrimary = args['primaryId'].toString();
              savedSecondary = (args['secondaryIds'] as List)
                  .map((e) => e.toString())
                  .toList();
              savedCustomPkg = args['customPackage'].toString();
              return true;
            default:
              return null;
          }
        });

        await tester.pumpWidget(
          const MaterialApp(
            home: Scaffold(
              body: SingleChildScrollView(child: CarrierProfileCard()),
            ),
          ),
        );
        await tester.pumpAndSettle();

        expect(find.byKey(const ValueKey('carrier_profile_card')), findsOneWidget);
        expect(find.byKey(const ValueKey('carrier_primary_ghn')), findsOneWidget);
        expect(
          find.byKey(const ValueKey('carrier_secondary_ghn')),
          findsNothing,
        );

        // Switch primary to SPX Express & enable GHTK + custom as secondary
        await tester.tap(find.byKey(const ValueKey('carrier_primary_spx')));
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('carrier_secondary_spx')),
          findsNothing,
        );
        expect(
          find.byKey(const ValueKey('carrier_secondary_ghn')),
          findsOneWidget,
        );

        await tester.tap(find.byKey(const ValueKey('carrier_secondary_ghtk')));
        await tester.tap(find.byKey(const ValueKey('carrier_secondary_custom')));
        await tester.pumpAndSettle();

        // Custom package field appears; invalid package blocks save
        final customField = find.byKey(
          const ValueKey('carrier_custom_package_field'),
        );
        expect(customField, findsOneWidget);
        await tester.ensureVisible(customField);
        await tester.enterText(customField, 'invalid package!');
        final saveBtn = find.byKey(const ValueKey('carrier_profile_save_btn'));
        await tester.ensureVisible(saveBtn);
        await tester.tap(saveBtn);
        await tester.pumpAndSettle();

        expect(
          find.byKey(const ValueKey('carrier_custom_package_error')),
          findsOneWidget,
        );
        expect(
          calls.where((c) => c.method == 'saveCarrierProfileConfig'),
          isEmpty,
        );

        // Valid custom package succeeds and dispatches exact payload
        await tester.ensureVisible(customField);
        await tester.enterText(customField, 'com.custom.shipper');
        await tester.ensureVisible(saveBtn);
        await tester.tap(saveBtn);
        await tester.pumpAndSettle();

        expect(
          find.byKey(const ValueKey('carrier_custom_package_error')),
          findsNothing,
        );
        final saveCall = calls.lastWhere(
          (c) => c.method == 'saveCarrierProfileConfig',
        );
        expect(saveCall.arguments, {
          'primaryId': 'spx',
          'secondaryIds': ['ghtk', 'custom'],
          'customPackage': 'com.custom.shipper',
        });
        expect(find.text('✅ Đã lưu hồ sơ đa hãng vận chuyển!'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'typing an invalid custom package then switching back to built-in carrier still saves cleanly',
      (tester) async {
        await _useCompactPhoneView(tester, size: const Size(360, 760));

        final calls = <MethodCall>[];
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          switch (call.method) {
            case 'getCarrierProfileConfig':
              return <String, dynamic>{
                'primaryId': 'ghn',
                'secondaryIds': <String>[],
                'customPackage': '',
                'carriers': CarrierProfileConfig.builtInDefaults()
                    .map(
                      (c) => {
                        'id': c.id,
                        'name': c.name,
                        'installed': c.id == 'ghn',
                      },
                    )
                    .toList(),
              };
            case 'saveCarrierProfileConfig':
              return true;
            default:
              return null;
          }
        });

        await tester.pumpWidget(
          const MaterialApp(
            home: Scaffold(
              body: SingleChildScrollView(child: CarrierProfileCard()),
            ),
          ),
        );
        await tester.pumpAndSettle();

        // Select custom primary, type an invalid package, then switch back to SPX (built-in)
        await tester.tap(find.byKey(const ValueKey('carrier_primary_custom')));
        await tester.pumpAndSettle();
        final customField = find.byKey(
          const ValueKey('carrier_custom_package_field'),
        );
        await tester.ensureVisible(customField);
        await tester.enterText(customField, 'bad pkg!');

        final spxChip = find.byKey(const ValueKey('carrier_primary_spx'));
        await tester.ensureVisible(spxChip);
        await tester.tap(spxChip);
        await tester.pumpAndSettle();
        expect(customField, findsNothing);

        // Save must NOT be silently blocked by the hidden invalid custom package text
        final saveBtn = find.byKey(const ValueKey('carrier_profile_save_btn'));
        await tester.ensureVisible(saveBtn);
        await tester.tap(saveBtn);
        await tester.pumpAndSettle();

        final saveCall = calls.lastWhere(
          (c) => c.method == 'saveCarrierProfileConfig',
        );
        expect(saveCall.arguments, {
          'primaryId': 'spx',
          'secondaryIds': <String>[],
          'customPackage': '',
        });
        expect(find.text('✅ Đã lưu hồ sơ đa hãng vận chuyển!'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'HomeUtilitiesTab with CarrierProfileCard renders with 0 overflow at 360x640 + 280dp keyboard',
      (tester) async {
        await _useCompactPhoneView(tester, size: const Size(360, 640));

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          switch (call.method) {
            case 'getCarrierProfileConfig':
              return <String, dynamic>{
                'primaryId': 'custom',
                'secondaryIds': ['ghn', 'spx'],
                'customPackage': 'com.custom.driver',
                'carriers': CarrierProfileConfig.builtInDefaults()
                    .map(
                      (c) => {
                        'id': c.id,
                        'name': c.name,
                        'installed': c.id == 'ghn',
                      },
                    )
                    .toList(),
              };
            case 'isFakeGpsRunning':
            case 'isMockLocationEnabled':
              return false;
            default:
              return null;
          }
        });

        await tester.pumpWidget(
          _withKeyboardInsets(
            Scaffold(
              body: HomeUtilitiesTab(
                onOpenBarcodeScanner: () {},
                onOpenShiftSummary: () {},
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        expect(find.byKey(const ValueKey('carrier_profile_card')), findsOneWidget);
        expect(
          find.byKey(const ValueKey('carrier_custom_package_field')),
          findsOneWidget,
        );
        expect(tester.takeException(), isNull);
      },
    );
  });
}
