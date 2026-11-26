import 'package:call_log_manager/screens/payment_reconciliation_screen.dart';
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

  group('H2.2 Bank SMS Suggestion Banner (Card & Detail Screen)', () {
    testWidgets(
      'shows bank suggestion banner with ambiguous warning & snippet, supports 1-tap confirm and dismiss on pending card',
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
            'id': 'pend_bank_1',
            'channel': 'sms',
            'phone': '0901234567',
            'amount': '155.000',
            'sentAt': 1700000100000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'GHN112233',
            'imagePath': '',
            'bankMatchSuggested': true,
            'bankMatchSender': 'Techcombank',
            'bankMatchAmount': '155.000',
            'bankMatchSnippet': 'TK 1903xxx +155,000 VND · ND: CK don GHN112233',
            'bankMatchAt': 1700000150000,
            'bankMatchAmbiguous': true,
          },
          {
            'id': 'pend_bank_2',
            'channel': 'sms',
            'phone': '0902222333',
            'amount': '240.000',
            'sentAt': 1700000090000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'SPX445566',
            'imagePath': '',
            'bankMatchSuggested': true,
            'bankMatchSender': 'Vietcombank',
            'bankMatchAmount': '240000',
            'bankMatchSnippet': 'SD TK 0011xxx +240,000VND · Ref CK',
            'bankMatchAt': 1700000140000,
            'bankMatchAmbiguous': false,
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
                'bankMatchSender': '',
                'bankMatchAmount': '',
                'bankMatchSnippet': '',
                'bankMatchAmbiguous': false,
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
          find.text('Gợi ý SMS Techcombank: +155.000 đ khớp đơn'),
          findsOneWidget,
        );
        expect(
          find.text('Có nhiều đơn cùng số tiền — kiểm tra kỹ'),
          findsOneWidget,
        );
        expect(
          find.text('TK 1903xxx +155,000 VND · ND: CK don GHN112233'),
          findsOneWidget,
        );
        expect(
          find.text('Gợi ý SMS Vietcombank: +240.000 đ khớp đơn'),
          findsOneWidget,
        );

        // Dismiss second suggestion -> scroll into view then tap
        final dismissSecondBtn = find.byKey(
          const ValueKey('bank_suggestion_dismiss_pend_bank_2'),
        );
        await tester.drag(
          find.byType(NestedScrollView),
          const Offset(0, -320),
        );
        await tester.pumpAndSettle();
        await tester.ensureVisible(dismissSecondBtn);
        await tester.pumpAndSettle();
        await tester.tap(dismissSecondBtn);
        await tester.pumpAndSettle();

        final dismissCalls = calls
            .where((c) => c.method == 'dismissPaymentBankSuggestion')
            .toList();
        expect(dismissCalls, hasLength(1));
        expect(dismissCalls.single.arguments, {'id': 'pend_bank_2'});
        expect(
          find.text('Gợi ý SMS Vietcombank: +240.000 đ khớp đơn'),
          findsNothing,
        );

        // 1-tap confirm first suggestion -> scroll back into view then tap
        final confirmFirstBtn = find.byKey(
          const ValueKey('bank_suggestion_confirm_pend_bank_1'),
        );
        await tester.drag(
          find.byType(NestedScrollView),
          const Offset(0, 320),
        );
        await tester.pumpAndSettle();
        await tester.ensureVisible(confirmFirstBtn);
        await tester.pumpAndSettle();
        await tester.tap(confirmFirstBtn);
        await tester.pumpAndSettle();

        final receivedCalls = calls
            .where((c) => c.method == 'setPaymentTrackingReceived')
            .toList();
        expect(receivedCalls, hasLength(1));
        expect(receivedCalls.single.arguments, {
          'id': 'pend_bank_1',
          'received': true,
        });
        expect(
          find.text('Gợi ý SMS Techcombank: +155.000 đ khớp đơn'),
          findsNothing,
        );
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'shows bank suggestion banner on detail screen and supports confirm & dismiss',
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
            'id': 'detail_bank_1',
            'channel': 'zalo',
            'phone': '0988777666',
            'amount': '310.000',
            'sentAt': 1700000200000,
            'status': 'pending',
            'deliveryStatus': 'sent_confirmed',
            'orderCode': 'GHN998877',
            'imagePath': '',
            'bankMatchSuggested': true,
            'bankMatchSender': 'MBBank',
            'bankMatchAmount': '310.000',
            'bankMatchSnippet': 'TK 09xxx|GD: +310,000VND|ND: GHN998877',
            'bankMatchAt': 1700000210000,
            'bankMatchAmbiguous': false,
          },
        ];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'getPaymentTrackingRecords') {
            return records;
          }
          if (call.method == 'dismissPaymentBankSuggestion') {
            records[0] = {...records[0], 'bankMatchSuggested': false};
            return true;
          }
          if (call.method == 'setPaymentTrackingReceived') {
            records[0] = {
              ...records[0],
              'status': 'received',
              'bankMatchSuggested': false,
            };
            return true;
          }
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        await tester.tap(find.text('0988777666'));
        await tester.pumpAndSettle();

        expect(find.text('Đơn GHN998877'), findsOneWidget);
        expect(
          find.text('Gợi ý SMS MBBank: +310.000 đ khớp đơn'),
          findsOneWidget,
        );
        expect(
          find.text('Có nhiều đơn cùng số tiền — kiểm tra kỹ'),
          findsNothing,
        );

        await tester.tap(
          find.byKey(const ValueKey('bank_suggestion_confirm_detail_bank_1')),
        );
        await tester.pumpAndSettle();

        final confirmCalls = calls
            .where((c) => c.method == 'setPaymentTrackingReceived')
            .toList();
        expect(confirmCalls, hasLength(1));
        expect(confirmCalls.single.arguments, {
          'id': 'detail_bank_1',
          'received': true,
        });
        expect(
          find.text('Gợi ý SMS MBBank: +310.000 đ khớp đơn'),
          findsNothing,
        );
        expect(find.text('Đã nhận (Chờ tải POD)'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );
  });

  group('H2.2 Multi-Order Customer Reply Reassignment', () {
    testWidgets(
      'hides reassign button when no sibling pending order exists for the same phone',
      (tester) async {
        tester.view.physicalSize = const Size(420, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final records = <Map<String, dynamic>>[
          {
            'id': 'only_pending',
            'channel': 'sms',
            'phone': '0905555111',
            'amount': '155.000',
            'sentAt': 1700000100000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'GHN111',
            'customerReplied': true,
            'replyPhone': '0905555111',
            'replyMessage': 'em ck roi a',
            'replyReceivedAt': 1700000120000,
          },
          // Same phone but already received -> NOT a pending sibling!
          {
            'id': 'same_phone_received',
            'channel': 'sms',
            'phone': '0905555111',
            'amount': '200.000',
            'sentAt': 1700000050000,
            'status': 'received',
            'smsStatus': 'sent',
            'orderCode': 'GHN222',
          },
          // Different phone pending -> NOT a sibling!
          {
            'id': 'other_phone_pending',
            'channel': 'sms',
            'phone': '0919999888',
            'amount': '155.000',
            'sentAt': 1700000060000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'GHN333',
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

        await tester.tap(find.text('0905555111'));
        await tester.pumpAndSettle();

        expect(find.text('Khách đã phản hồi qua SMS'), findsOneWidget);
        expect(
          find.text('Chuyển phản hồi sang đơn khác cùng SĐT'),
          findsNothing,
        );
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'shows reassign button when sibling pending order exists (normalized +84/0 phone) and invokes reassignPaymentCustomerReply',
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
            'id': 'order_newer',
            'channel': 'sms',
            'phone': '0901234567',
            'amount': '220.000',
            'sentAt': 1700000200000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'GHN2002',
            'customerReplied': true,
            'replyPhone': '0901234567',
            'replyMessage': 'em ck roi nha anh',
            'replyReceivedAt': 1700000250000,
          },
          {
            'id': 'order_older',
            'channel': 'sms',
            'phone': '+84 901 234 567',
            'amount': '155.000',
            'sentAt': 1700000100000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'SPX1001',
            'customerReplied': false,
            'replyMessage': '',
          },
        ];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'getPaymentTrackingRecords') return records;
          if (call.method == 'reassignPaymentCustomerReply') {
            final args = Map<String, dynamic>.from(call.arguments as Map);
            final fromIdx = records.indexWhere((r) => r['id'] == args['fromId']);
            final toIdx = records.indexWhere((r) => r['id'] == args['toId']);
            if (fromIdx >= 0 && toIdx >= 0) {
              records[toIdx] = {
                ...records[toIdx],
                'customerReplied': true,
                'replyPhone': records[fromIdx]['replyPhone'],
                'replyMessage': records[fromIdx]['replyMessage'],
                'replyReceivedAt': records[fromIdx]['replyReceivedAt'],
              };
              records[fromIdx] = {
                ...records[fromIdx],
                'customerReplied': false,
                'replyPhone': '',
                'replyMessage': '',
                'replyReceivedAt': 0,
              };
              return true;
            }
            return false;
          }
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        await tester.tap(find.text('0901234567'));
        await tester.pumpAndSettle();

        final reassignBtn = find.byKey(
          const ValueKey('reassign_customer_reply_button'),
        );
        await tester.scrollUntilVisible(
          reassignBtn,
          200,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();

        expect(
          find.text('Chuyển phản hồi sang đơn khác cùng SĐT'),
          findsOneWidget,
        );

        await tester.tap(reassignBtn);
        await tester.pumpAndSettle();

        // Bottom sheet lists sibling pending order with amount + orderCode
        expect(find.text('Chuyển phản hồi sang đơn khác'), findsOneWidget);
        expect(find.text('155.000 đ · Mã đơn: SPX1001'), findsOneWidget);

        await tester.tap(
          find.byKey(const ValueKey('reassign_target_order_older')),
        );
        await tester.pumpAndSettle();

        final reassignCalls = calls
            .where((c) => c.method == 'reassignPaymentCustomerReply')
            .toList();
        expect(reassignCalls, hasLength(1));
        expect(reassignCalls.single.arguments, {
          'fromId': 'order_newer',
          'toId': 'order_older',
        });

        // After refresh, reply card disappears from order_newer
        expect(find.text('Khách đã phản hồi qua SMS'), findsNothing);
        expect(tester.takeException(), isNull);
      },
    );
  });

  group('H2.2 Opt-In Bank SMS Settings Sheet', () {
    testWidgets(
      'opens opt-in sheet (default OFF), toggles ON, rejects phone sender, adds custom sender, and saves via saveBankSmsMatchConfig',
      (tester) async {
        tester.view.physicalSize = const Size(420, 840);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final calls = <MethodCall>[];
        var savedEnabled = false;
        var savedSenders = <String>['Techcombank', 'Vietcombank', 'MBBank'];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'getPaymentTrackingRecords') {
            return <Map<String, dynamic>>[];
          }
          if (call.method == 'getBankSmsMatchConfig') {
            return <String, dynamic>{
              'enabled': savedEnabled,
              'senders': savedSenders,
              'presets': kDefaultBankSmsSenders,
            };
          }
          if (call.method == 'saveBankSmsMatchConfig') {
            final args = Map<String, dynamic>.from(call.arguments as Map);
            savedEnabled = args['enabled'] == true;
            savedSenders = List<String>.from(args['senders'] as List);
            return true;
          }
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        await tester.tap(find.byKey(const ValueKey('bank_sms_settings_button')));
        await tester.pumpAndSettle();

        expect(find.text('Gợi ý SMS Banking'), findsOneWidget);
        expect(
          find.text('Tự động gợi ý khớp khi có SMS biến động số dư (+)'),
          findsOneWidget,
        );
        expect(
          find.textContaining('Xử lý 100% trên máy qua quyền nhận SMS sẵn có'),
          findsOneWidget,
        );

        final switchBefore = tester.widget<SwitchListTile>(
          find.byKey(const ValueKey('bank_sms_match_enabled_switch')),
        );
        expect(switchBefore.value, isFalse);

        // Toggle ON
        await tester.tap(
          find.byKey(const ValueKey('bank_sms_match_enabled_switch')),
        );
        await tester.pumpAndSettle();

        // Select BIDV chip
        await tester.tap(find.widgetWithText(FilterChip, 'BIDV'));
        await tester.pumpAndSettle();

        // Reject personal phone number in custom sender input
        await tester.enterText(
          find.byKey(const ValueKey('bank_sms_custom_sender_field')),
          '0901234567',
        );
        await tester.tap(
          find.byKey(const ValueKey('bank_sms_add_sender_button')),
        );
        await tester.pumpAndSettle();
        expect(
          find.text('Không dùng số điện thoại cá nhân để khớp SMS.'),
          findsOneWidget,
        );

        // Add valid custom bank sender "Timo"
        await tester.enterText(
          find.byKey(const ValueKey('bank_sms_custom_sender_field')),
          'Timo',
        );
        await tester.tap(
          find.byKey(const ValueKey('bank_sms_add_sender_button')),
        );
        await tester.pumpAndSettle();
        expect(find.widgetWithText(FilterChip, 'Timo'), findsOneWidget);

        // Save
        await tester.tap(find.byKey(const ValueKey('bank_sms_save_button')));
        await tester.pumpAndSettle();

        final saveCalls = calls
            .where((c) => c.method == 'saveBankSmsMatchConfig')
            .toList();
        expect(saveCalls, hasLength(1));
        final savedArgs = Map<String, dynamic>.from(
          saveCalls.single.arguments as Map,
        );
        expect(savedArgs['enabled'], isTrue);
        expect(
          savedArgs['senders'],
          containsAll(<String>[
            'Techcombank',
            'Vietcombank',
            'MBBank',
            'BIDV',
            'Timo',
          ]),
        );
        expect(savedArgs['senders'], isNot(contains('0901234567')));
        expect(tester.takeException(), isNull);
      },
    );
  });

  group('H2.2 360x640 + 280dp Keyboard Zero-Overflow Checks', () {
    testWidgets(
      'pending card with bank suggestion banner, ambiguous warning, and customer reply renders with zero overflow at 360x640 + 280dp keyboard',
      (tester) async {
        tester.view.physicalSize = const Size(360, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final records = <Map<String, dynamic>>[
          {
            'id': 'small_screen_1',
            'channel': 'sms',
            'phone': '0901234567',
            'amount': '1.550.000',
            'sentAt': 1700000300000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'GHN123456789012',
            'imagePath': '',
            'customerReplied': true,
            'replyPhone': '0901234567',
            'replyMessage': 'em da chuyen khoan 1tr550 cho don GHN123456789012 roi a',
            'replyReceivedAt': 1700000310000,
            'bankMatchSuggested': true,
            'bankMatchSender': 'Techcombank',
            'bankMatchAmount': '1.550.000',
            'bankMatchSnippet':
                'TK 19034567890011 +1,550,000 VND luc 26/11/2026 09:15 · ND: NGUYEN VAN A chuyen tien don GHN123456789012',
            'bankMatchAt': 1700000320000,
            'bankMatchAmbiguous': true,
          },
          {
            'id': 'small_screen_2',
            'channel': 'sms',
            'phone': '0901234567',
            'amount': '1.550.000',
            'sentAt': 1700000200000,
            'status': 'pending',
            'smsStatus': 'sent',
            'orderCode': 'SPX987654321',
            'imagePath': '',
          },
        ];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          if (call.method == 'getPaymentTrackingRecords') return records;
          if (call.method == 'getBankSmsMatchConfig') {
            return <String, dynamic>{
              'enabled': false,
              'senders': kDefaultBankSmsSenders,
              'presets': kDefaultBankSmsSenders,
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

        // Collapse NestedScrollView header under 280dp keyboard so the pending card + bank banner is visible
        await tester.drag(
          find.byType(NestedScrollView),
          const Offset(0, -280),
        );
        await tester.pumpAndSettle();

        expect(
          find.text('Gợi ý SMS Techcombank: +1.550.000 đ khớp đơn'),
          findsOneWidget,
        );
        expect(
          find.text('Có nhiều đơn cùng số tiền — kiểm tra kỹ'),
          findsOneWidget,
        );
        expect(tester.takeException(), isNull);

        // Scroll back to top toolbar & open Bank SMS Settings sheet at 360x640 + 280dp keyboard -> zero overflow
        await tester.drag(
          find.byType(NestedScrollView),
          const Offset(0, 320),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.byKey(const ValueKey('bank_sms_settings_button')));
        await tester.pumpAndSettle();
        expect(find.text('Gợi ý SMS Banking'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );
  });
}
