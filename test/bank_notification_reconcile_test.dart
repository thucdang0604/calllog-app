import 'package:call_log_manager/screens/payment_reconciliation_screen.dart';
import 'package:call_log_manager/widgets/bank_notification_settings_sheet.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

const _mainChannel = MethodChannel('call_log_manager');
const _paymentEventsChannelName = 'call_log_manager/payment_tracking_events';

TestDefaultBinaryMessenger get _messenger =>
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

Widget _withKeyboardInsets(Widget home, {double bottomInset = 280}) {
  return MaterialApp(
    builder: (context, child) => MediaQuery(
      data: MediaQuery.of(context).copyWith(
        viewInsets: EdgeInsets.only(bottom: bottomInset),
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

  group('maskBankAccountNumber', () {
    test('masks full STK to trailing 4 digits and rejects short/empty input', () {
      expect(maskBankAccountNumber('19034567892011'), '****2011');
      expect(maskBankAccountNumber('1903-4567-2011'), '****2011');
      expect(maskBankAccountNumber('****2011'), '****2011');
      expect(maskBankAccountNumber('  '), isNull);
      expect(maskBankAccountNumber('123'), isNull);
    });
  });

  group('Bank Notification Suggestion Banner (Pending Card & Detail Screen)', () {
    testWidgets(
      'shows notification title + factor chips (Số tiền, Mã đơn / Nội dung, Khớp STK), supports 1-tap confirm & dismiss on pending card',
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
            'id': 'notif_order_1',
            'channel': 'sms',
            'phone': '0901234567',
            'amount': '155.000',
            'sentAt': 1700000200000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'GHN112233',
            'imagePath': '',
            'bankMatchSuggested': true,
            'bankMatchSender': 'Techcombank',
            'bankMatchAmount': '155.000',
            'bankMatchSnippet': 'TK ****2011 +155,000 VND · ND: CK GHN112233',
            'bankMatchAt': 1700000210000,
            'bankMatchAmbiguous': false,
            'bankMatchSource': 'notification',
            'bankMatchReason': 'amount_and_order_code',
            'bankMatchAccountMatched': true,
          },
          {
            'id': 'notif_order_2',
            'channel': 'zalo',
            'phone': '0909888777',
            'amount': '240.000',
            'sentAt': 1700000100000,
            'status': 'pending',
            'deliveryStatus': 'sent_confirmed',
            'orderCode': 'SPX556677',
            'imagePath': '',
            'bankMatchSuggested': true,
            'bankMatchSender': 'Vietcombank',
            'bankMatchAmount': '240000',
            'bankMatchSnippet': 'TK 0011xxx +240,000 VND · ND: 0909888777 ck',
            'bankMatchAt': 1700000150000,
            'bankMatchAmbiguous': false,
            'bankMatchSource': 'notification',
            'bankMatchReason': 'amount_and_phone',
            'bankMatchAccountMatched': false,
          },
        ];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'getPaymentTrackingRecords') {
            return records;
          }
          if (call.method == 'setPaymentTrackingReceived') {
            final args = Map<String, dynamic>.from(call.arguments as Map);
            final idx = records.indexWhere((r) => r['id'] == args['id']);
            if (idx >= 0) {
              records[idx] = {
                ...records[idx],
                'status': args['received'] == true ? 'received' : 'pending',
                'bankMatchSuggested': false,
              };
            }
            return true;
          }
          if (call.method == 'dismissPaymentBankSuggestion') {
            final args = Map<String, dynamic>.from(call.arguments as Map);
            final idx = records.indexWhere((r) => r['id'] == args['id']);
            if (idx >= 0) {
              records[idx] = {
                ...records[idx],
                'bankMatchSuggested': false,
                'bankMatchSource': '',
                'bankMatchReason': '',
                'bankMatchAccountMatched': false,
              };
            }
            return true;
          }
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        expect(
          find.text('Thông báo Techcombank: +155.000 đ khớp đơn'),
          findsOneWidget,
        );
        expect(find.text('✓ Số tiền'), findsWidgets);
        expect(find.text('✓ Mã đơn / Nội dung'), findsOneWidget);
        expect(find.text('✓ Khớp STK'), findsOneWidget);

        // Scroll to inspect second card with amount_and_phone badge and dismiss it
        await tester.drag(
          find.byType(NestedScrollView),
          const Offset(0, -340),
        );
        await tester.pumpAndSettle();

        expect(
          find.text('Thông báo Vietcombank: +240.000 đ khớp đơn'),
          findsOneWidget,
        );
        expect(find.text('✓ SĐT trong nội dung'), findsOneWidget);

        final dismissSecondBtn = find.byKey(
          const ValueKey('bank_suggestion_dismiss_notif_order_2'),
        );
        await tester.ensureVisible(dismissSecondBtn);
        await tester.pumpAndSettle();
        await tester.tap(dismissSecondBtn);
        await tester.pumpAndSettle();

        final dismissCalls = calls
            .where((c) => c.method == 'dismissPaymentBankSuggestion')
            .toList();
        expect(dismissCalls, hasLength(1));
        expect(dismissCalls.single.arguments, {'id': 'notif_order_2'});
        expect(
          find.text('Thông báo Vietcombank: +240.000 đ khớp đơn'),
          findsNothing,
        );

        // Scroll back to first card and 1-tap confirm
        await tester.drag(
          find.byType(NestedScrollView),
          const Offset(0, 340),
        );
        await tester.pumpAndSettle();
        final confirmFirstBtn = find.byKey(
          const ValueKey('bank_suggestion_confirm_notif_order_1'),
        );
        await tester.ensureVisible(confirmFirstBtn);
        await tester.pumpAndSettle();
        await tester.tap(confirmFirstBtn);
        await tester.pumpAndSettle();

        final confirmCalls = calls
            .where((c) => c.method == 'setPaymentTrackingReceived')
            .toList();
        expect(confirmCalls, hasLength(1));
        expect(confirmCalls.single.arguments, {
          'id': 'notif_order_1',
          'received': true,
        });
        expect(
          find.text('Thông báo Techcombank: +155.000 đ khớp đơn'),
          findsNothing,
        );
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'detail screen shows notification banner with factor chips and supports confirm & dismiss',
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
            'id': 'detail_notif_1',
            'channel': 'sms',
            'phone': '0911222333',
            'amount': '155.000',
            'sentAt': 1700000300000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'GHN889900',
            'imagePath': '',
            'bankMatchSuggested': true,
            'bankMatchSender': 'Techcombank',
            'bankMatchAmount': '155.000',
            'bankMatchSnippet': 'TK ****2011 +155,000 VND · ND: GHN889900',
            'bankMatchAt': 1700000310000,
            'bankMatchAmbiguous': false,
            'bankMatchSource': 'notification',
            'bankMatchReason': 'amount_and_order_code',
            'bankMatchAccountMatched': true,
          },
          {
            'id': 'detail_notif_2',
            'channel': 'sms',
            'phone': '0911444555',
            'amount': '180.000',
            'sentAt': 1700000250000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'SPX112244',
            'imagePath': '',
            'bankMatchSuggested': true,
            'bankMatchSender': 'ACB',
            'bankMatchAmount': '180.000',
            'bankMatchSnippet': 'TK ****2011 +180,000 VND · ND: 0911444555',
            'bankMatchAt': 1700000260000,
            'bankMatchAmbiguous': false,
            'bankMatchSource': 'notification',
            'bankMatchReason': 'amount_and_phone',
            'bankMatchAccountMatched': false,
          },
        ];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'getPaymentTrackingRecords') return records;
          if (call.method == 'setPaymentTrackingReceived') {
            final args = Map<String, dynamic>.from(call.arguments as Map);
            final idx = records.indexWhere((r) => r['id'] == args['id']);
            if (idx >= 0) {
              records[idx] = {
                ...records[idx],
                'status': 'received',
                'bankMatchSuggested': false,
              };
            }
            return true;
          }
          if (call.method == 'dismissPaymentBankSuggestion') {
            final args = Map<String, dynamic>.from(call.arguments as Map);
            final idx = records.indexWhere((r) => r['id'] == args['id']);
            if (idx >= 0) {
              records[idx] = {
                ...records[idx],
                'bankMatchSuggested': false,
              };
            }
            return true;
          }
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        // Open detail screen for first record and confirm
        await tester.tap(find.text('0911222333'));
        await tester.pumpAndSettle();

        expect(
          find.text('Thông báo Techcombank: +155.000 đ khớp đơn'),
          findsOneWidget,
        );
        expect(find.text('✓ Số tiền'), findsOneWidget);
        expect(find.text('✓ Mã đơn / Nội dung'), findsOneWidget);
        expect(find.text('✓ Khớp STK'), findsOneWidget);

        await tester.tap(
          find.byKey(const ValueKey('bank_suggestion_confirm_detail_notif_1')),
        );
        await tester.pumpAndSettle();

        expect(
          find.text('Thông báo Techcombank: +155.000 đ khớp đơn'),
          findsNothing,
        );
        expect(find.text('Đã nhận (Chờ tải POD)'), findsOneWidget);

        // Navigate back, open second record, verify amount_and_phone & dismiss
        await tester.pageBack();
        await tester.pumpAndSettle();

        await tester.tap(find.text('0911444555'));
        await tester.pumpAndSettle();

        expect(
          find.text('Thông báo ACB: +180.000 đ khớp đơn'),
          findsOneWidget,
        );
        expect(find.text('✓ Số tiền'), findsOneWidget);
        expect(find.text('✓ SĐT trong nội dung'), findsOneWidget);
        expect(find.text('✓ Khớp STK'), findsNothing);

        await tester.tap(
          find.byKey(const ValueKey('bank_suggestion_dismiss_detail_notif_2')),
        );
        await tester.pumpAndSettle();

        expect(
          calls.where((c) => c.method == 'dismissPaymentBankSuggestion'),
          hasLength(1),
        );
        expect(find.text('Thông báo ACB: +180.000 đ khớp đơn'), findsNothing);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'preserves SMS and legacy bankMatchSource backward compatibility',
      (tester) async {
        tester.view.physicalSize = const Size(420, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final records = <Map<String, dynamic>>[
          {
            'id': 'sms_explicit',
            'channel': 'sms',
            'phone': '0933111222',
            'amount': '310.000',
            'sentAt': 1700000400000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'GHN310',
            'imagePath': '',
            'bankMatchSuggested': true,
            'bankMatchSender': 'MBBank',
            'bankMatchAmount': '310.000',
            'bankMatchSnippet': 'TK 09xxx|GD: +310,000VND',
            'bankMatchAt': 1700000410000,
            'bankMatchAmbiguous': false,
            'bankMatchSource': 'sms',
            'bankMatchReason': 'amount_only',
            'bankMatchAccountMatched': false,
          },
          {
            'id': 'sms_legacy_no_fields',
            'channel': 'sms',
            'phone': '0933444555',
            'amount': '125.000',
            'sentAt': 1700000350000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'GHN125',
            'imagePath': '',
            'bankMatchSuggested': true,
            'bankMatchSender': 'BIDV',
            'bankMatchAmount': '125.000',
            'bankMatchSnippet': 'TK 123xxx +125,000 VND',
            'bankMatchAt': 1700000360000,
            'bankMatchAmbiguous': false,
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

        expect(
          find.text('Gợi ý SMS MBBank: +310.000 đ khớp đơn'),
          findsOneWidget,
        );
        expect(find.text('✓ Số tiền'), findsWidgets);
        expect(find.text('✓ Mã đơn / Nội dung'), findsNothing);
        expect(find.text('✓ SĐT trong nội dung'), findsNothing);
        expect(find.text('✓ Khớp STK'), findsNothing);

        await tester.drag(
          find.byType(NestedScrollView),
          const Offset(0, -320),
        );
        await tester.pumpAndSettle();

        expect(
          find.text('Gợi ý SMS BIDV: +125.000 đ khớp đơn'),
          findsOneWidget,
        );
        expect(tester.takeException(), isNull);
      },
    );
  });

  group('BankNotificationSettingsSheet', () {
    testWidgets(
      'default OFF, missing permission CTA invokes openNotificationListenerSettings, refreshes live on AppLifecycleState.resumed, sorts installed first, masks STK, and saves exact payload',
      (tester) async {
        tester.view.physicalSize = const Size(420, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final calls = <MethodCall>[];
        var listenerGranted = false;

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'getPaymentTrackingRecords') {
            return <Map<String, dynamic>>[];
          }
          if (call.method == 'getBankNotifMatchConfig') {
            return <String, dynamic>{
              'enabled': false,
              'listenerGranted': listenerGranted,
              'packages': <String>['vn.com.techcombank.bb.app'],
              'configuredAccountNumber': '19034567892011',
              'presets': <Map<String, dynamic>>[
                {
                  'packageName': 'com.vnpay.bidv',
                  'name': 'BIDV',
                  'installed': false,
                },
                {
                  'packageName': 'com.VCB',
                  'name': 'Vietcombank',
                  'installed': true,
                },
                {
                  'packageName': 'com.mservice.momotransfer',
                  'name': 'MoMo',
                  'installed': false,
                },
                {
                  'packageName': 'vn.com.techcombank.bb.app',
                  'name': 'Techcombank',
                  'installed': true,
                },
              ],
            };
          }
          if (call.method == 'openNotificationListenerSettings') {
            listenerGranted = true;
            return true;
          }
          if (call.method == 'isBankNotificationListenerEnabled') {
            return listenerGranted;
          }
          if (call.method == 'saveBankNotifMatchConfig') {
            return true;
          }
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        // Open sheet from AppBar action button next to Gợi ý SMS Banking
        await tester.tap(
          find.byKey(const ValueKey('bank_notification_settings_button')),
        );
        await tester.pumpAndSettle();

        expect(find.text('Bắt thông báo Ngân hàng'), findsOneWidget);

        // Default OFF switch
        final switchBefore = tester.widget<SwitchListTile>(
          find.byKey(const ValueKey('bank_notif_match_enabled_switch')),
        );
        expect(switchBefore.value, isFalse);

        // Missing permission amber card + CTA
        expect(
          find.text('Cần cấp quyền Đọc thông báo cho Delivery Support'),
          findsOneWidget,
        );
        expect(
          find.text('Mở Cài đặt quyền thông báo'),
          findsOneWidget,
        );

        // Masked STK displayed, full STK never exposed
        expect(
          find.text('Đang đối chiếu với STK đuôi ****2011'),
          findsOneWidget,
        );
        expect(find.textContaining('19034567892011'), findsNothing);

        // Honest privacy & compatibility note
        expect(
          find.textContaining(
            '100% xử lý cục bộ trên máy, bỏ qua hoàn toàn tin OTP và app khác',
          ),
          findsOneWidget,
        );

        // Installed banks sorted first in the FilterChip Wrap
        final wrap = tester.widget<Wrap>(
          find.byKey(const ValueKey('bank_notif_presets_wrap')),
        );
        final chipKeys = wrap.children
            .map((w) => (w.key as ValueKey<String>).value)
            .toList();
        expect(chipKeys, <String>[
          'bank_notif_pkg_com.VCB',
          'bank_notif_pkg_vn.com.techcombank.bb.app',
          'bank_notif_pkg_com.vnpay.bidv',
          'bank_notif_pkg_com.mservice.momotransfer',
        ]);
        expect(find.text('Đã cài'), findsNWidgets(2));

        // Tap CTA -> invokes openNotificationListenerSettings
        await tester.tap(
          find.byKey(const ValueKey('bank_notif_open_settings_button')),
        );
        await tester.pumpAndSettle();
        expect(
          calls.where((c) => c.method == 'openNotificationListenerSettings'),
          hasLength(1),
        );

        // Simulate returning from Android OS Settings -> auto-refreshes badge to green
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pumpAndSettle();

        expect(
          calls.where((c) => c.method == 'isBankNotificationListenerEnabled'),
          hasLength(1),
        );
        expect(
          find.text('Đã cấp quyền Đọc thông báo hệ thống'),
          findsOneWidget,
        );
        expect(
          find.text('Cần cấp quyền Đọc thông báo cho Delivery Support'),
          findsNothing,
        );

        // Toggle switch ON
        await tester.tap(
          find.byKey(const ValueKey('bank_notif_match_enabled_switch')),
        );
        await tester.pumpAndSettle();

        // Use quick action "Chọn tất cả app đã cài" and also add MoMo
        await tester.tap(
          find.byKey(const ValueKey('bank_notif_select_installed_button')),
        );
        await tester.pumpAndSettle();
        await tester.tap(
          find.byKey(
            const ValueKey('bank_notif_pkg_com.mservice.momotransfer'),
          ),
        );
        await tester.pumpAndSettle();

        // Tap "Lưu cấu hình" -> invokes saveBankNotifMatchConfig with exact payload
        await tester.tap(find.byKey(const ValueKey('bank_notif_save_button')));
        await tester.pumpAndSettle();

        final saveCalls = calls
            .where((c) => c.method == 'saveBankNotifMatchConfig')
            .toList();
        expect(saveCalls, hasLength(1));
        expect(saveCalls.single.arguments, <String, dynamic>{
          'enabled': true,
          'packages': <String>[
            'com.VCB',
            'vn.com.techcombank.bb.app',
            'com.mservice.momotransfer',
          ],
        });
        expect(
          find.text('Đã bật bắt thông báo App Ngân hàng (3 app).'),
          findsOneWidget,
        );

        // Verify WidgetsBindingObserver is disposed after closing sheet
        final listenerChecksBefore = calls
            .where((c) => c.method == 'isBankNotificationListenerEnabled')
            .length;
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pumpAndSettle();
        final listenerChecksAfter = calls
            .where((c) => c.method == 'isBankNotificationListenerEnabled')
            .length;
        expect(listenerChecksAfter, listenerChecksBefore);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'shows unconfigured STK hint, opens from popup menu, and supports Bỏ chọn quick action',
      (tester) async {
        tester.view.physicalSize = const Size(420, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final calls = <MethodCall>[];
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'getPaymentTrackingRecords') {
            return <Map<String, dynamic>>[];
          }
          if (call.method == 'getBankNotifMatchConfig') {
            return <String, dynamic>{
              'enabled': true,
              'listenerGranted': true,
              'packages': <String>['com.mbmobile'],
              'configuredAccountNumber': '',
              'presets': <Map<String, dynamic>>[
                {
                  'packageName': 'com.mbmobile',
                  'name': 'MBBank',
                  'installed': true,
                },
              ],
            };
          }
          if (call.method == 'saveBankNotifMatchConfig') return true;
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        // Open via popup menu right next to Gợi ý SMS Banking
        await tester.tap(find.byIcon(Icons.more_vert));
        await tester.pumpAndSettle();
        expect(find.text('Bắt thông báo Ngân hàng'), findsOneWidget);
        expect(find.text('Gợi ý SMS Banking'), findsOneWidget);

        await tester.tap(find.text('Bắt thông báo Ngân hàng'));
        await tester.pumpAndSettle();

        expect(
          find.text('Đã cấp quyền Đọc thông báo hệ thống'),
          findsOneWidget,
        );
        expect(
          find.text(
            'Chưa cài STK nhận — vào Cài đặt tài khoản QR để tăng độ chính xác đối chiếu',
          ),
          findsOneWidget,
        );

        // Clear all and save
        await tester.tap(
          find.byKey(const ValueKey('bank_notif_clear_all_button')),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.byKey(const ValueKey('bank_notif_save_button')));
        await tester.pumpAndSettle();

        final saveCall = calls.singleWhere(
          (c) => c.method == 'saveBankNotifMatchConfig',
        );
        expect(saveCall.arguments, <String, dynamic>{
          'enabled': true,
          'packages': <String>[],
        });
        expect(tester.takeException(), isNull);
      },
    );
  });

  group('360x640 + 280dp Keyboard Zero-Overflow Checks', () {
    testWidgets(
      'PaymentReconciliationScreen with notification banner + all badges and BankNotificationSettingsSheet render with zero overflow at 360x640 + 280dp keyboard',
      (tester) async {
        tester.view.physicalSize = const Size(360, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final records = <Map<String, dynamic>>[
          {
            'id': 'compact_notif_1',
            'channel': 'sms',
            'phone': '0901234567',
            'amount': '1.550.000',
            'sentAt': 1700000500000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'GHN123456789012',
            'imagePath': '',
            'customerReplied': true,
            'replyPhone': '0901234567',
            'replyMessage': 'em da chuyen khoan cho don GHN123456789012 roi a',
            'replyReceivedAt': 1700000510000,
            'bankMatchSuggested': true,
            'bankMatchSender': 'Techcombank',
            'bankMatchAmount': '1.550.000',
            'bankMatchSnippet':
                'TK ****2011 +1,550,000 VND · ND: NGUYEN VAN A chuyen tien don GHN123456789012',
            'bankMatchAt': 1700000520000,
            'bankMatchAmbiguous': true,
            'bankMatchSource': 'notification',
            'bankMatchReason': 'amount_and_order_code',
            'bankMatchAccountMatched': true,
          },
        ];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          if (call.method == 'getPaymentTrackingRecords') return records;
          if (call.method == 'getBankNotifMatchConfig') {
            return <String, dynamic>{
              'enabled': false,
              'listenerGranted': false,
              'packages': <String>['vn.com.techcombank.bb.app', 'com.VCB'],
              'configuredAccountNumber': '19034567892011',
              'presets': kDefaultBankNotifPresets
                  .asMap()
                  .entries
                  .map(
                    (entry) => <String, dynamic>{
                      'packageName': entry.value.packageName,
                      'name': entry.value.name,
                      'installed': entry.key < 3,
                    },
                  )
                  .toList(),
            };
          }
          return null;
        });

        await tester.pumpWidget(
          _withKeyboardInsets(
            const Scaffold(body: PaymentReconciliationScreen(embedded: true)),
          ),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);

        // Collapse header under 280dp keyboard so notification banner + factor chips are visible
        await tester.drag(
          find.byType(NestedScrollView),
          const Offset(0, -280),
        );
        await tester.pumpAndSettle();

        expect(
          find.text('Thông báo Techcombank: +1.550.000 đ khớp đơn'),
          findsOneWidget,
        );
        expect(find.text('✓ Số tiền'), findsOneWidget);
        expect(find.text('✓ Mã đơn / Nội dung'), findsOneWidget);
        expect(find.text('✓ Khớp STK'), findsOneWidget);
        expect(
          find.text('Có nhiều đơn cùng số tiền — kiểm tra kỹ'),
          findsOneWidget,
        );
        expect(tester.takeException(), isNull);

        // Scroll back to top toolbar & open BankNotificationSettingsSheet at 360x640 + 280dp keyboard
        await tester.drag(
          find.byType(NestedScrollView),
          const Offset(0, 320),
        );
        await tester.pumpAndSettle();
        await tester.tap(
          find.byKey(const ValueKey('bank_notification_settings_button')),
        );
        await tester.pumpAndSettle();

        expect(find.text('Bắt thông báo Ngân hàng'), findsOneWidget);
        expect(
          find.text('Cần cấp quyền Đọc thông báo cho Delivery Support'),
          findsOneWidget,
        );
        expect(find.text('Lưu cấu hình'), findsOneWidget);

        // Scroll inside sheet under 280dp keyboard to verify privacy note renders cleanly
        await tester.drag(
          find.byType(SingleChildScrollView).last,
          const Offset(0, -400),
        );
        await tester.pumpAndSettle();
        expect(
          find.textContaining('Nếu app ngân hàng yêu cầu tắt quyền Đọc thông báo'),
          findsOneWidget,
        );
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'standalone PaymentReconciliationScreen pushed with back button renders 6 toolbar actions cleanly at 360x640 + 280dp keyboard',
      (tester) async {
        tester.view.physicalSize = const Size(360, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          if (call.method == 'getPaymentTrackingRecords') {
            return <Map<String, dynamic>>[];
          }
          return null;
        });

        await tester.pumpWidget(
          _withKeyboardInsets(
            Builder(
              builder: (context) => Scaffold(
                body: Center(
                  child: ElevatedButton(
                    onPressed: () => Navigator.of(context).push<void>(
                      MaterialPageRoute<void>(
                        builder: (_) => const PaymentReconciliationScreen(),
                      ),
                    ),
                    child: const Text('Open'),
                  ),
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.text('Open'));
        await tester.pumpAndSettle();

        expect(
          find.byKey(const ValueKey('bank_notification_settings_button')),
          findsOneWidget,
        );
        expect(
          find.byKey(const ValueKey('bank_sms_settings_button')),
          findsOneWidget,
        );
        expect(tester.takeException(), isNull);
      },
    );
  });
}
