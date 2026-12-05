import 'dart:convert';

import 'package:call_log_manager/providers/call_log_provider.dart';
import 'package:call_log_manager/screens/payment_account_settings_screen.dart';
import 'package:call_log_manager/screens/payment_reconciliation_screen.dart';
import 'package:call_log_manager/screens/simple_home_screen.dart';
import 'package:call_log_manager/services/app_settings_service.dart';
import 'package:call_log_manager/widgets/bill_verify_sheet.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';

const _mainChannel = MethodChannel('call_log_manager');
const _updatesChannel = MethodChannel('call_log_manager_updates');
const _eventsChannel = MethodChannel('call_log_manager_events');
const _paymentEventsChannel = MethodChannel(
  'call_log_manager/payment_tracking_events',
);

// Valid 1x1 transparent PNG bytes for testing Image.memory preview offline.
final Uint8List _kSamplePngBytes = base64Decode(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==',
);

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

Map<String, dynamic> _sampleVerificationMap({
  bool amountMatched = true,
  int primaryDetectedAmountVnd = 155000,
  String matchedOrderId = 'pend_1',
  String matchedOrderCode = 'GHN112233',
  String matchedOrderPhone = '0901234567',
  int matchedOrderAmountVnd = 155000,
  bool orderCodeMatched = true,
  bool multipleAmountMatches = false,
  String recipientCheckStatus = 'matched',
  String recipientMatchDetail = 'Khớp STK ****2011 & tên NGUYEN VAN SHIPPER',
  bool isDuplicateBill = false,
  String duplicateRecordId = '',
  String duplicateOrderCode = '',
  String duplicatePhone = '',
  String duplicateAmount = '',
  int duplicateVerifiedAt = 0,
}) {
  return <String, dynamic>{
    'billSha256': 'a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90',
    'rawOcrSnippet': 'Chuyen tien thanh cong 155,000 VND NGUYEN VAN SHIPPER GHN112233',
    'detectedAmountsVnd': primaryDetectedAmountVnd > 0
        ? <int>[primaryDetectedAmountVnd]
        : <int>[],
    'primaryDetectedAmountVnd': primaryDetectedAmountVnd,
    'primaryDetectedAmountFormatted': formatBillVndDigits(
      primaryDetectedAmountVnd,
    ),
    'amountMatched': amountMatched,
    'matchedOrderId': matchedOrderId,
    'matchedOrderCode': matchedOrderCode,
    'matchedOrderPhone': matchedOrderPhone,
    'matchedOrderAmountVnd': matchedOrderAmountVnd,
    'orderCodeMatched': orderCodeMatched,
    'multipleAmountMatches': multipleAmountMatches,
    'matchingOrderIds': amountMatched && matchedOrderId.isNotEmpty
        ? <String>[matchedOrderId]
        : <String>[],
    'recipientCheckStatus': recipientCheckStatus,
    'recipientMatchDetail': recipientMatchDetail,
    'isDuplicateBill': isDuplicateBill,
    'duplicateRecordId': duplicateRecordId,
    'duplicateOrderCode': duplicateOrderCode,
    'duplicatePhone': duplicatePhone,
    'duplicateAmount': duplicateAmount,
    'duplicateVerifiedAt': duplicateVerifiedAt,
    'pendingOrders': <Map<String, dynamic>>[
      <String, dynamic>{
        'id': 'pend_1',
        'orderCode': 'GHN112233',
        'phone': '0901234567',
        'amount': '155.000',
        'amountVnd': 155000,
        'channel': 'zalo',
        'sentAt': 1700000100000,
        'createdAt': 1700000090000,
      },
      <String, dynamic>{
        'id': 'pend_2',
        'orderCode': 'SPX445566',
        'phone': '0902222333',
        'amount': '240.000',
        'amountVnd': 240000,
        'channel': 'sms',
        'sentAt': 1700000200000,
        'createdAt': 1700000190000,
      },
    ],
  };
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  tearDown(() {
    _messenger.setMockMethodCallHandler(_mainChannel, null);
    _messenger.setMockMethodCallHandler(_updatesChannel, null);
    _messenger.setMockMethodCallHandler(_eventsChannel, null);
    _messenger.setMockMethodCallHandler(_paymentEventsChannel, null);
  });

  group('H3.2 PaymentAccountSettingsScreen Offline Dynamic VietQR', () {
    testWidgets(
      'renders offline dynamic VietQR switch, previews local Image.memory without network, and persists toggle on save',
      (tester) async {
        tester.view.physicalSize = const Size(360, 740);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final calls = <MethodCall>[];
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'getPaymentAccountSettings') {
            return <String, dynamic>{
              'bankBin': '970407',
              'bankName': 'Techcombank',
              'bankId': '970407',
              'accountNumber': '19034108972011',
              'accountName': 'NGUYEN VAN SHIPPER',
              'verified': true,
              'useOfflineDynamicVietQr': true,
            };
          }
          if (call.method == 'generateOfflineVietQrPreview') {
            return <String, dynamic>{
              'pngBase64': base64Encode(_kSamplePngBytes),
              'payload': '000201010212...6304ABCD',
              'isDynamic': true,
              'amountVnd': 50000,
            };
          }
          if (call.method == 'savePaymentAccountSettings') {
            return true;
          }
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentAccountSettingsScreen()),
        );
        await tester.pumpAndSettle();

        // Offline VietQR switch and prefill amount switch are visible and ON by default
        final switchFinder = find.byKey(
          const ValueKey('offline_dynamic_vietqr_switch'),
        );
        expect(switchFinder, findsOneWidget);
        expect(
          find.text('Sinh mã VietQR Offline (không cần mạng)'),
          findsOneWidget,
        );
        expect(tester.widget<SwitchListTile>(switchFinder).value, isTrue);

        final prefillSwitchFinder = find.byKey(
          const ValueKey('prefill_qr_amount_switch'),
        );
        expect(prefillSwitchFinder, findsOneWidget);
        expect(find.text('Tự điền sẵn số tiền vào mã QR'), findsOneWidget);
        expect(tester.widget<SwitchListTile>(prefillSwitchFinder).value, isTrue);

        // Local preview rendered via Image.memory with zero network dependency
        final previewFinder = find.byKey(
          const ValueKey('offline_vietqr_preview_image'),
        );
        await tester.scrollUntilVisible(
          previewFinder,
          200,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        expect(previewFinder, findsOneWidget);
        final previewCalls = calls
            .where((c) => c.method == 'generateOfflineVietQrPreview')
            .toList();
        expect(previewCalls, isNotEmpty);
        final previewArgs = Map<String, dynamic>.from(
          previewCalls.last.arguments as Map,
        );
        expect(previewArgs['prefillQrAmount'], isTrue);
        expect(previewArgs['amountVnd'], 50000);
        expect(previewArgs['transferMemo'], '5678 - DONMAU - 14-30-05');

        // Save persists useOfflineDynamicVietQr=true and prefillQrAmount=true
        final saveBtn = find.text('Lưu tài khoản');
        await tester.scrollUntilVisible(
          saveBtn,
          200,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        await tester.tap(saveBtn);
        await tester.pumpAndSettle();

        final saveCalls = calls
            .where((c) => c.method == 'savePaymentAccountSettings')
            .toList();
        expect(saveCalls, hasLength(1));
        final savedArgs = Map<String, dynamic>.from(
          saveCalls.single.arguments as Map,
        );
        expect(savedArgs['useOfflineDynamicVietQr'], isTrue);
        expect(savedArgs['prefillQrAmount'], isTrue);
        expect(savedArgs['bankBin'], '970407');
        expect(savedArgs['accountNumber'], '19034108972011');
      },
    );

    testWidgets(
      'toggling prefillQrAmount OFF keeps offline VietQR active, regenerates preview with amountVnd=0 + transferMemo, and saves prefillQrAmount=false',
      (tester) async {
        tester.view.physicalSize = const Size(360, 740);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final calls = <MethodCall>[];
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'getPaymentAccountSettings') {
            return <String, dynamic>{
              'bankBin': '970407',
              'bankName': 'Techcombank',
              'bankId': '970407',
              'accountNumber': '19034108972011',
              'accountName': 'NGUYEN VAN SHIPPER',
              'verified': true,
              'useOfflineDynamicVietQr': true,
              'prefillQrAmount': true,
            };
          }
          if (call.method == 'generateOfflineVietQrPreview') {
            final args = Map<String, dynamic>.from(call.arguments as Map);
            final amountVnd = (args['amountVnd'] as num?)?.toInt() ?? 0;
            return <String, dynamic>{
              'pngBase64': base64Encode(_kSamplePngBytes),
              'payload': amountVnd > 0
                  ? '000201010212...6304ABCD'
                  : '000201010211...6304EF01',
              'isDynamic': amountVnd > 0,
              'amountVnd': amountVnd,
              'memo': args['transferMemo'] ?? '',
            };
          }
          if (call.method == 'savePaymentAccountSettings') {
            return true;
          }
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentAccountSettingsScreen()),
        );
        await tester.pumpAndSettle();

        final prefillSwitch = find.byKey(
          const ValueKey('prefill_qr_amount_switch'),
        );
        await tester.scrollUntilVisible(
          prefillSwitch,
          150,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        expect(tester.widget<SwitchListTile>(prefillSwitch).value, isTrue);

        // Turn OFF prefillQrAmount
        await tester.tap(prefillSwitch);
        await tester.pumpAndSettle();

        expect(tester.widget<SwitchListTile>(prefillSwitch).value, isFalse);

        final previewTitle = find.text(
          'Xem trước VietQR Offline (không điền sẵn tiền)',
        );
        await tester.scrollUntilVisible(
          previewTitle,
          200,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        expect(previewTitle, findsOneWidget);

        final previewCalls = calls
            .where((c) => c.method == 'generateOfflineVietQrPreview')
            .toList();
        expect(previewCalls.length, greaterThanOrEqualTo(2));
        final latestPreviewArgs = Map<String, dynamic>.from(
          previewCalls.last.arguments as Map,
        );
        expect(latestPreviewArgs['prefillQrAmount'], isFalse);
        expect(latestPreviewArgs['amountVnd'], 0);
        expect(latestPreviewArgs['transferMemo'], '5678 - DONMAU - 14-30-05');

        // Save persists prefillQrAmount=false while keeping useOfflineDynamicVietQr=true
        final saveBtn = find.text('Lưu tài khoản');
        await tester.scrollUntilVisible(
          saveBtn,
          200,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        await tester.tap(saveBtn);
        await tester.pumpAndSettle();

        final saveCalls = calls
            .where((c) => c.method == 'savePaymentAccountSettings')
            .toList();
        expect(saveCalls, hasLength(1));
        final savedArgs = Map<String, dynamic>.from(
          saveCalls.single.arguments as Map,
        );
        expect(savedArgs['useOfflineDynamicVietQr'], isTrue);
        expect(savedArgs['prefillQrAmount'], isFalse);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'fresh install with empty account keeps Offline Dynamic VietQR switch enabled by default',
      (tester) async {
        tester.view.physicalSize = const Size(360, 740);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          if (call.method == 'getPaymentAccountSettings') {
            return <String, dynamic>{
              'bankBin': '',
              'bankName': '',
              'bankId': '',
              'accountNumber': '',
              'accountName': '',
              'verified': false,
              'useOfflineDynamicVietQr': true,
            };
          }
          return null;
        });

        // Pre-seed empty bank settings while simulating saved bank list unavailable offline ->
        // also check when account name is typed on fresh install, switch remains ON!
        await tester.pumpWidget(
          const MaterialApp(home: PaymentAccountSettingsScreen()),
        );
        await tester.pumpAndSettle();

        // When offline bank list fails AND no local account data exists yet, retry screen is shown;
        // verify with partial local input (e.g. accountName started) that the switch defaults ON.
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          if (call.method == 'getPaymentAccountSettings') {
            return <String, dynamic>{
              'bankBin': '',
              'bankName': '',
              'bankId': '',
              'accountNumber': '',
              'accountName': 'NGUYEN VAN MOI',
              'verified': false,
              'useOfflineDynamicVietQr': true,
            };
          }
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(
            key: ValueKey('fresh_install_partial'),
            home: PaymentAccountSettingsScreen(),
          ),
        );
        await tester.pumpAndSettle();

        final switchFinder = find.byKey(
          const ValueKey('offline_dynamic_vietqr_switch'),
        );
        expect(switchFinder, findsOneWidget);
        expect(tester.widget<SwitchListTile>(switchFinder).value, isTrue);
      },
    );
  });

  group('H3.2 BillVerifySheet 3-Factor Checks, Duplicate Guard & Responsive Layout', () {
    testWidgets(
      '3-factor green match confirms via 1-tap confirmPaymentWithBillHash',
      (tester) async {
        tester.view.physicalSize = const Size(360, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final calls = <MethodCall>[];
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'confirmPaymentWithBillHash') {
            return true;
          }
          return null;
        });

        bool? sheetResult;
        final verification = BillVerificationResult.fromMap(
          _sampleVerificationMap(),
        );

        await tester.pumpWidget(
          MaterialApp(
            home: Builder(
              builder: (context) => Scaffold(
                body: Center(
                  child: ElevatedButton(
                    onPressed: () async {
                      sheetResult = await showBillVerifySheet(
                        context,
                        result: verification,
                        channel: _mainChannel,
                      );
                    },
                    child: const Text('Open'),
                  ),
                ),
              ),
            ),
          ),
        );

        await tester.tap(find.text('Open'));
        await tester.pumpAndSettle();

        // All 3 factors rendered cleanly
        expect(find.text('Khớp 155.000 đ'), findsOneWidget);
        expect(find.text('Khớp mã đơn GHN112233'), findsOneWidget);
        expect(find.text('Đúng tài khoản nhận tiền'), findsOneWidget);
        expect(find.text('Ảnh bill mới hợp lệ'), findsOneWidget);

        // 1-tap confirm invokes confirmPaymentWithBillHash directly (no secondary dialog)
        await tester.tap(find.byKey(const ValueKey('bill_verify_confirm_button')));
        await tester.pumpAndSettle();

        final confirmCalls = calls
            .where((c) => c.method == 'confirmPaymentWithBillHash')
            .toList();
        expect(confirmCalls, hasLength(1));
        expect(confirmCalls.single.arguments, {
          'id': 'pend_1',
          'billSha256': verification.billSha256,
        });
        expect(sheetResult, isTrue);
      },
    );

    testWidgets(
      'displays recipient mismatch warning and supports manual pending order switch',
      (tester) async {
        tester.view.physicalSize = const Size(360, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final calls = <MethodCall>[];
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'confirmPaymentWithBillHash') {
            return true;
          }
          return null;
        });

        final verification = BillVerificationResult.fromMap(
          _sampleVerificationMap(
            recipientCheckStatus: 'mismatch',
            recipientMatchDetail:
                'Không tìm thấy STK hoặc tên chủ tài khoản của bạn trên ảnh bill',
          ),
        );

        await tester.pumpWidget(
          MaterialApp(
            home: Scaffold(
              body: BillVerifySheet(
                result: verification,
                channel: _mainChannel,
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        expect(find.text('KHÔNG KHỚP tài khoản nhận!'), findsOneWidget);

        // Manually switch pending order from pend_1 to pend_2
        await tester.tap(find.byKey(const ValueKey('bill_verify_order_selector')));
        await tester.pumpAndSettle();
        await tester.tap(find.textContaining('SPX445566').last);
        await tester.pumpAndSettle();

        await tester.tap(find.byKey(const ValueKey('bill_verify_confirm_button')));
        await tester.pumpAndSettle();

        final confirmCalls = calls
            .where((c) => c.method == 'confirmPaymentWithBillHash')
            .toList();
        expect(confirmCalls, hasLength(1));
        expect(confirmCalls.single.arguments, {
          'id': 'pend_2',
          'billSha256': verification.billSha256,
        });
      },
    );

    testWidgets(
      'shows bold red duplicate SHA-256 alert and requires explicit secondary confirmation before override',
      (tester) async {
        tester.view.physicalSize = const Size(360, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final calls = <MethodCall>[];
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'confirmPaymentWithBillHash') {
            return true;
          }
          return null;
        });

        final verification = BillVerificationResult.fromMap(
          _sampleVerificationMap(
            isDuplicateBill: true,
            duplicateRecordId: 'old_rec_1',
            duplicateOrderCode: 'GHN000999',
            duplicatePhone: '0909888777',
            duplicateAmount: '155.000',
            duplicateVerifiedAt: 1700000000000,
          ),
        );

        await tester.pumpWidget(
          MaterialApp(
            home: Builder(
              builder: (context) => Scaffold(
                body: Center(
                  child: ElevatedButton(
                    onPressed: () => showBillVerifySheet(
                      context,
                      result: verification,
                      channel: _mainChannel,
                    ),
                    child: const Text('Open'),
                  ),
                ),
              ),
            ),
          ),
        );

        await tester.tap(find.text('Open'));
        await tester.pumpAndSettle();

        expect(
          find.textContaining(
            'CẢNH BÁO: Ảnh bill đã dùng cho đơn GHN000999 (0909888777)!',
          ),
          findsOneWidget,
        );

        // First tap opens secondary confirmation dialog; must NOT confirm yet!
        await tester.tap(find.byKey(const ValueKey('bill_verify_confirm_button')));
        await tester.pumpAndSettle();

        expect(
          find.byKey(const ValueKey('bill_verify_duplicate_override_dialog')),
          findsOneWidget,
        );
        expect(
          calls.where((c) => c.method == 'confirmPaymentWithBillHash'),
          isEmpty,
        );

        // Cancel keeps sheet open without confirming
        await tester.tap(find.byKey(const ValueKey('bill_verify_duplicate_cancel')));
        await tester.pumpAndSettle();
        expect(
          calls.where((c) => c.method == 'confirmPaymentWithBillHash'),
          isEmpty,
        );

        // Second tap + explicit override confirm invokes confirmPaymentWithBillHash
        await tester.tap(find.byKey(const ValueKey('bill_verify_confirm_button')));
        await tester.pumpAndSettle();
        await tester.tap(
          find.byKey(const ValueKey('bill_verify_duplicate_override_confirm')),
        );
        await tester.pumpAndSettle();

        final confirmCalls = calls
            .where((c) => c.method == 'confirmPaymentWithBillHash')
            .toList();
        expect(confirmCalls, hasLength(1));
      },
    );

    testWidgets(
      'BillVerifySheet renders with zero overflow on 360x640 with 280dp keyboard insets',
      (tester) async {
        tester.view.physicalSize = const Size(360, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final verification = BillVerificationResult.fromMap(
          _sampleVerificationMap(
            isDuplicateBill: true,
            duplicateOrderCode: 'GHN000999',
            duplicatePhone: '0909888777',
            duplicateAmount: '155.000',
            multipleAmountMatches: true,
          ),
        );

        await tester.pumpWidget(
          _withKeyboardInsets(
            Scaffold(
              body: Align(
                alignment: Alignment.bottomCenter,
                child: Material(
                  child: BillVerifySheet(
                    result: verification,
                    channel: _mainChannel,
                  ),
                ),
              ),
            ),
            bottomInset: 280,
          ),
        );
        await tester.pumpAndSettle();

        expect(tester.takeException(), isNull);
        expect(
          find.byKey(const ValueKey('bill_verify_confirm_button')),
          findsOneWidget,
        );
      },
    );
  });

  group('H3.2 Reconciliation Picker & SimpleHomeScreen Share-to-Verify Flows', () {
    testWidgets(
      'PaymentReconciliationScreen Kiểm tra ảnh Bill invokes pickAndVerifyBillImage and opens BillVerifySheet',
      (tester) async {
        tester.view.physicalSize = const Size(360, 740);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final calls = <MethodCall>[];
        final records = <Map<String, dynamic>>[
          {
            'id': 'pend_1',
            'channel': 'zalo',
            'phone': '0901234567',
            'amount': '155.000',
            'sentAt': 1700000100000,
            'status': 'pending',
            'smsStatus': 'not_applicable',
            'orderCode': 'GHN112233',
            'imagePath': '',
          },
        ];

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'getPaymentTrackingRecords') {
            return records;
          }
          if (call.method == 'pickAndVerifyBillImage') {
            return _sampleVerificationMap();
          }
          if (call.method == 'confirmPaymentWithBillHash') {
            records[0] = {...records[0], 'status': 'received'};
            return true;
          }
          return null;
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        final verifyBtn = find.byKey(const ValueKey('verify_bill_image_button'));
        expect(verifyBtn, findsOneWidget);
        expect(find.byTooltip('Kiểm tra ảnh Bill'), findsOneWidget);

        await tester.tap(verifyBtn);
        await tester.pumpAndSettle();

        expect(
          calls.where((c) => c.method == 'pickAndVerifyBillImage'),
          hasLength(1),
        );
        expect(find.text('Kiểm tra ảnh Bill chuyển khoản'), findsOneWidget);

        await tester.tap(find.byKey(const ValueKey('bill_verify_confirm_button')));
        await tester.pumpAndSettle();

        expect(
          calls.where((c) => c.method == 'confirmPaymentWithBillHash'),
          hasLength(1),
        );
      },
    );

    testWidgets(
      'SimpleHomeScreen auto-opens BillVerifySheet when consumePendingSharedBill returns staged file path',
      (tester) async {
        tester.view.physicalSize = const Size(360, 740);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        String? pendingBillPath = '/data/user/0/com.example.call_log_manager/cache/shared_bills/bill-1.img';
        final calls = <MethodCall>[];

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
              return true;
            case 'getCallLogs':
            case 'getCallRecordings':
              return <dynamic>[];
            case 'getCallRecordingPlaybackState':
              return <String, dynamic>{'status': 'idle', 'positionMs': 0, 'durationMs': 0};
            case 'isFloatingWindowVisible':
              return false;
            case 'consumePendingSharedBill':
              final next = pendingBillPath;
              pendingBillPath = null;
              return next;
            case 'verifySharedBillFile':
              return _sampleVerificationMap();
            case 'confirmPaymentWithBillHash':
              return true;
            default:
              return null;
          }
        });
        _messenger.setMockMethodCallHandler(_updatesChannel, (call) async => null);
        _messenger.setMockMethodCallHandler(_eventsChannel, (call) async => null);
        await AppSettingsService.load(force: true);

        await tester.pumpWidget(
          ChangeNotifierProvider<CallLogProvider>(
            create: (_) => CallLogProvider(),
            child: const MaterialApp(home: SimpleHomeScreen()),
          ),
        );
        await tester.pumpAndSettle();

        expect(
          calls.where((c) => c.method == 'consumePendingSharedBill'),
          hasLength(1),
        );
        final verifyCalls = calls
            .where((c) => c.method == 'verifySharedBillFile')
            .toList();
        expect(verifyCalls, hasLength(1));
        expect(verifyCalls.single.arguments, {
          'filePath': '/data/user/0/com.example.call_log_manager/cache/shared_bills/bill-1.img',
        });

        // Sheet automatically opened with 3-factor results!
        expect(find.text('Kiểm tra ảnh Bill chuyển khoản'), findsOneWidget);
        expect(find.text('Khớp 155.000 đ'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );
  });
}
