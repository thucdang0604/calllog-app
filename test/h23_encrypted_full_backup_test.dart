import 'package:call_log_manager/models/app_settings.dart';
import 'package:call_log_manager/screens/payment_reconciliation_screen.dart';
import 'package:call_log_manager/services/app_settings_service.dart';
import 'package:call_log_manager/widgets/app_settings_tab.dart';
import 'package:call_log_manager/widgets/full_backup_dialogs.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

const _mainChannel = MethodChannel('call_log_manager');
const _paymentEventsChannel = MethodChannel(
  'call_log_manager/payment_tracking_events',
);

TestDefaultBinaryMessenger get _messenger =>
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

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
    _messenger.setMockMethodCallHandler(_paymentEventsChannel, null);
  });

  group('H2.3 FullBackupExportDialog', () {
    testWidgets(
      'supports category toggles, 0-category guard, encryption switch, password validation & exact MethodChannel args',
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
          if (call.method == 'exportFullBackup') {
            return <String, dynamic>{
              'version': 2,
              'encrypted': (call.arguments as Map)['password'] != null,
              'records': 5,
              'images': 3,
              'missingImages': 0,
              'barcodes': 12,
              'templatesExported': true,
              'settingsExported': false,
            };
          }
          return null;
        });

        await tester.pumpWidget(
          MaterialApp(
            home: Scaffold(
              body: Builder(
                builder: (context) => Center(
                  child: ElevatedButton(
                    onPressed: () => FullBackupService.runExportFlow(context),
                    child: const Text('Open Export'),
                  ),
                ),
              ),
            ),
          ),
        );

        await tester.tap(find.text('Open Export'));
        await tester.pumpAndSettle();

        expect(find.byKey(const ValueKey('full_backup_export_dialog')), findsOneWidget);

        // Uncheck all 4 categories -> Export button becomes disabled & error shows
        await tester.tap(find.byKey(const ValueKey('backup_cat_payments')));
        await tester.tap(find.byKey(const ValueKey('backup_cat_templates')));
        await tester.tap(find.byKey(const ValueKey('backup_cat_barcodes')));
        await tester.tap(find.byKey(const ValueKey('backup_cat_settings')));
        await tester.pumpAndSettle();

        expect(find.byKey(const ValueKey('backup_category_error')), findsOneWidget);
        final disabledBtn = tester.widget<FilledButton>(
          find.byKey(const ValueKey('backup_export_submit_button')),
        );
        expect(disabledBtn.onPressed, isNull);

        // Re-check 3 categories (keep settings unchecked)
        await tester.tap(find.byKey(const ValueKey('backup_cat_payments')));
        await tester.tap(find.byKey(const ValueKey('backup_cat_templates')));
        await tester.tap(find.byKey(const ValueKey('backup_cat_barcodes')));
        await tester.pumpAndSettle();

        expect(find.byKey(const ValueKey('backup_category_error')), findsNothing);

        // Test password visibility toggle & short password validation (< 6 chars)
        final pwdFieldBefore = tester.widget<TextField>(
          find.byKey(const ValueKey('backup_password_field')),
        );
        expect(pwdFieldBefore.obscureText, isTrue);
        await tester.tap(find.byKey(const ValueKey('backup_password_toggle')));
        await tester.pumpAndSettle();
        final pwdFieldAfter = tester.widget<TextField>(
          find.byKey(const ValueKey('backup_password_field')),
        );
        expect(pwdFieldAfter.obscureText, isFalse);

        await tester.enterText(
          find.byKey(const ValueKey('backup_password_field')),
          '12345',
        );
        await tester.enterText(
          find.byKey(const ValueKey('backup_confirm_password_field')),
          '12345',
        );
        await tester.tap(find.byKey(const ValueKey('backup_export_submit_button')));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('backup_password_error')), findsOneWidget);
        expect(find.text('Mật khẩu cần tối thiểu 6 ký tự.'), findsOneWidget);
        expect(calls, isEmpty);

        // Test password mismatch validation
        await tester.enterText(
          find.byKey(const ValueKey('backup_password_field')),
          'Secret123',
        );
        await tester.enterText(
          find.byKey(const ValueKey('backup_confirm_password_field')),
          'Secret999',
        );
        await tester.tap(find.byKey(const ValueKey('backup_export_submit_button')));
        await tester.pumpAndSettle();
        expect(find.textContaining('chưa khớp'), findsOneWidget);
        expect(calls, isEmpty);

        // Fix confirm password -> submits exact MethodChannel args
        await tester.enterText(
          find.byKey(const ValueKey('backup_confirm_password_field')),
          'Secret123',
        );
        await tester.tap(find.byKey(const ValueKey('backup_export_submit_button')));
        await tester.pumpAndSettle();

        expect(calls.length, 1);
        expect(calls.first.method, 'exportFullBackup');
        final args = Map<String, dynamic>.from(calls.first.arguments as Map);
        expect(args, <String, dynamic>{
          'includePayments': true,
          'includeTemplatesAndAccount': true,
          'includeBarcodeHistory': true,
          'includeAppSettings': false,
          'password': 'Secret123',
        });
        expect(find.textContaining('AES-256'), findsOneWidget);

        // Open again, toggle encryption OFF -> password is null
        calls.clear();
        await tester.tap(find.text('Open Export'));
        await tester.pumpAndSettle();
        await tester.tap(find.byKey(const ValueKey('backup_encrypt_switch')));
        await tester.pumpAndSettle();

        expect(find.byKey(const ValueKey('backup_password_field')), findsNothing);
        await tester.tap(find.byKey(const ValueKey('backup_export_submit_button')));
        await tester.pumpAndSettle();

        expect(calls.length, 1);
        final plainArgs = Map<String, dynamic>.from(calls.first.arguments as Map);
        expect(plainArgs['password'], isNull);
        expect(plainArgs['includePayments'], isTrue);
        expect(plainArgs['includeAppSettings'], isTrue);
      },
    );
  });

  group('H2.3 Import flows (Unencrypted & Encrypted with wrong-password retry)', () {
    testWidgets(
      'handles unencrypted v1/v2 backup import directly and shows restore summary',
      (tester) async {
        final calls = <MethodCall>[];
        var restoredCallbackCount = 0;

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'importFullBackup') {
            return <String, dynamic>{
              'needsPassword': false,
              'version': 1,
              'encrypted': false,
              'importedCount': 7,
              'skippedCount': 2,
              'missingImageCount': 0,
              'barcodesImported': 0,
              'barcodesSkipped': 0,
              'templatesRestored': false,
              'accountRestored': false,
              'settingsRestored': false,
            };
          }
          if (call.method == 'getAppSettings') {
            return const AppSettings().toMap();
          }
          return null;
        });

        await tester.pumpWidget(
          MaterialApp(
            home: Scaffold(
              body: Builder(
                builder: (context) => ElevatedButton(
                  onPressed: () => FullBackupService.runImportFlow(
                    context,
                    onRestored: () async {
                      restoredCallbackCount++;
                    },
                  ),
                  child: const Text('Import Plain'),
                ),
              ),
            ),
          ),
        );

        await tester.tap(find.text('Import Plain'));
        await tester.pumpAndSettle();

        expect(restoredCallbackCount, 1);
        expect(
          find.byKey(const ValueKey('backup_password_prompt_dialog')),
          findsNothing,
        );
        expect(
          find.byKey(const ValueKey('backup_restore_summary_dialog')),
          findsOneWidget,
        );
        expect(find.textContaining('Bản sao lưu không mã hóa (v1)'), findsOneWidget);
        expect(find.textContaining('+7 khoản (bỏ qua 2 khoản đã có)'), findsOneWidget);

        await tester.tap(find.byKey(const ValueKey('backup_restore_summary_ok_button')));
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('backup_restore_summary_dialog')),
          findsNothing,
        );
      },
    );

    testWidgets(
      'handles encrypted backup: needsPassword -> inline wrong-password retry without re-picking -> success summary',
      (tester) async {
        final calls = <MethodCall>[];
        var restoredCallbackCount = 0;

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          calls.add(call);
          if (call.method == 'importFullBackup') {
            return <String, dynamic>{
              'needsPassword': true,
              'uri': 'content://com.android.externalstorage.documents/document/backup.nvpttt',
              'displayName': 'nvpttt-backup-20261126-0900.nvpttt',
            };
          }
          if (call.method == 'restoreEncryptedBackup') {
            final args = Map<String, dynamic>.from(call.arguments as Map);
            if (args['password'] != 'CorrectPass99') {
              return <String, dynamic>{
                'wrongPassword': true,
                'error': 'Sai mật khẩu hoặc tệp sao lưu đã bị hỏng',
              };
            }
            return <String, dynamic>{
              'needsPassword': false,
              'wrongPassword': false,
              'version': 2,
              'encrypted': true,
              'importedCount': 14,
              'skippedCount': 1,
              'missingImageCount': 0,
              'barcodesImported': 30,
              'barcodesSkipped': 4,
              'templatesRestored': true,
              'accountRestored': true,
              'settingsRestored': true,
            };
          }
          if (call.method == 'getAppSettings') {
            return const AppSettings(barcodeSoundVolume: 75).toMap();
          }
          return null;
        });

        await tester.pumpWidget(
          MaterialApp(
            home: Scaffold(
              body: Builder(
                builder: (context) => ElevatedButton(
                  onPressed: () => FullBackupService.runImportFlow(
                    context,
                    onRestored: () async {
                      restoredCallbackCount++;
                    },
                  ),
                  child: const Text('Import Encrypted'),
                ),
              ),
            ),
          ),
        );

        await tester.tap(find.text('Import Encrypted'));
        await tester.pumpAndSettle();

        expect(
          find.byKey(const ValueKey('backup_password_prompt_dialog')),
          findsOneWidget,
        );
        expect(
          find.text('nvpttt-backup-20261126-0900.nvpttt'),
          findsOneWidget,
        );

        // First attempt: wrong password -> stays open with inline error, does NOT call importFullBackup again
        await tester.enterText(
          find.byKey(const ValueKey('restore_password_field')),
          'WrongPass',
        );
        await tester.tap(find.byKey(const ValueKey('restore_password_submit_button')));
        await tester.pumpAndSettle();

        expect(
          find.byKey(const ValueKey('backup_password_prompt_dialog')),
          findsOneWidget,
        );
        expect(find.byKey(const ValueKey('restore_password_error')), findsOneWidget);
        expect(
          find.text('Sai mật khẩu hoặc tệp sao lưu đã bị hỏng'),
          findsOneWidget,
        );
        expect(
          calls.where((c) => c.method == 'importFullBackup').length,
          1,
        );
        expect(restoredCallbackCount, 0);

        // Second attempt: right password -> succeeds and shows full summary
        await tester.enterText(
          find.byKey(const ValueKey('restore_password_field')),
          'CorrectPass99',
        );
        await tester.tap(find.byKey(const ValueKey('restore_password_submit_button')));
        await tester.pumpAndSettle();

        expect(
          find.byKey(const ValueKey('backup_password_prompt_dialog')),
          findsNothing,
        );
        expect(restoredCallbackCount, 1);
        expect(AppSettingsService.current.barcodeSoundVolume, 75);
        expect(
          calls.where((c) => c.method == 'importFullBackup').length,
          1,
        );
        expect(
          calls.where((c) => c.method == 'restoreEncryptedBackup').length,
          2,
        );

        expect(
          find.byKey(const ValueKey('backup_restore_summary_dialog')),
          findsOneWidget,
        );
        expect(find.textContaining('Đã giải mã AES-256 (v2)'), findsOneWidget);
        expect(find.textContaining('+14 khoản (bỏ qua 1 khoản đã có)'), findsOneWidget);
        expect(find.textContaining('+30 mã (bỏ qua 4 mã đã có)'), findsOneWidget);
        expect(find.textContaining('Tài khoản nhận QR Zalo: Đã khôi phục'), findsOneWidget);
        expect(find.textContaining('Cài đặt ứng dụng'), findsOneWidget);
      },
    );
  });

  group('H2.3 Entry points & 360x640 + 280dp keyboard overflow checks', () {
    testWidgets(
      'AppSettingsTab shows backup card and triggers export & restore cleanly at 360x640',
      (tester) async {
        tester.view.physicalSize = const Size(360, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final methods = <String>[];
        var restoredNotified = false;

        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          methods.add(call.method);
          switch (call.method) {
            case 'getAppSettings':
              return const AppSettings().toMap();
            case 'getFloatingOpacity':
              return <String, dynamic>{'bubbleOpacity': 70, 'panelOpacity': 90};
            case 'importFullBackup':
              return <String, dynamic>{
                'needsPassword': false,
                'version': 2,
                'encrypted': false,
                'importedCount': 1,
                'skippedCount': 0,
                'missingImageCount': 0,
                'barcodesImported': 2,
                'barcodesSkipped': 0,
                'templatesRestored': true,
                'accountRestored': true,
                'settingsRestored': true,
              };
            default:
              return null;
          }
        });

        await AppSettingsService.load(force: true);
        await tester.pumpWidget(
          MaterialApp(
            home: Scaffold(
              body: AppSettingsTab(
                onBackupRestored: () => restoredNotified = true,
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        final scrollable = find.descendant(
          of: find.byType(AppSettingsTab),
          matching: find.byType(Scrollable),
        );
        await tester.scrollUntilVisible(
          find.byKey(const ValueKey('settings_export_backup_button')),
          250,
          scrollable: scrollable,
        );
        await tester.pumpAndSettle();

        expect(find.text('Sao lưu & Chuyển máy'), findsOneWidget);
        expect(find.byKey(const ValueKey('settings_export_backup_button')), findsOneWidget);
        expect(find.byKey(const ValueKey('settings_import_backup_button')), findsOneWidget);
        expect(tester.takeException(), isNull);

        // Tap export opens FullBackupExportDialog
        await tester.tap(find.byKey(const ValueKey('settings_export_backup_button')));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('full_backup_export_dialog')), findsOneWidget);
        await tester.tap(find.byKey(const ValueKey('backup_export_cancel_button')));
        await tester.pumpAndSettle();

        // Tap import restores and reloads settings/opacity + notifies parent
        await tester.tap(find.byKey(const ValueKey('settings_import_backup_button')));
        await tester.pumpAndSettle();
        expect(methods, contains('importFullBackup'));
        expect(restoredNotified, isTrue);
        expect(find.byKey(const ValueKey('backup_restore_summary_dialog')), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'PaymentReconciliationScreen popup menu exposes Sao lưu & Chuyển máy and Khôi phục từ bản sao',
      (tester) async {
        tester.view.physicalSize = const Size(360, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        var recordsLoadCount = 0;
        _messenger.setMockMethodCallHandler(_mainChannel, (call) async {
          switch (call.method) {
            case 'getPaymentTrackingRecords':
              recordsLoadCount++;
              return <dynamic>[];
            case 'getAppSettings':
              return const AppSettings().toMap();
            case 'importFullBackup':
              return <String, dynamic>{
                'needsPassword': false,
                'version': 2,
                'encrypted': false,
                'importedCount': 3,
                'skippedCount': 0,
                'missingImageCount': 0,
                'barcodesImported': 0,
                'barcodesSkipped': 0,
                'templatesRestored': false,
                'accountRestored': false,
                'settingsRestored': false,
              };
            default:
              return null;
          }
        });

        await tester.pumpWidget(
          const MaterialApp(home: PaymentReconciliationScreen()),
        );
        await tester.pumpAndSettle();

        expect(recordsLoadCount, 1);
        await tester.tap(find.byTooltip('Tùy chọn mở rộng'));
        await tester.pumpAndSettle();

        expect(find.text('Sao lưu & Chuyển máy'), findsOneWidget);
        expect(find.text('Khôi phục từ bản sao'), findsOneWidget);

        await tester.tap(find.text('Sao lưu & Chuyển máy'));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('full_backup_export_dialog')), findsOneWidget);
        await tester.tap(find.byKey(const ValueKey('backup_export_cancel_button')));
        await tester.pumpAndSettle();

        // Trigger restore from menu -> reloads records & shows summary
        await tester.tap(find.byTooltip('Tùy chọn mở rộng'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Khôi phục từ bản sao'));
        await tester.pumpAndSettle();

        expect(recordsLoadCount, 2);
        expect(find.byKey(const ValueKey('backup_restore_summary_dialog')), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'FullBackupExportDialog and BackupPasswordPromptDialog have zero overflow on 360x640 + 280dp keyboard',
      (tester) async {
        tester.view.physicalSize = const Size(360, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        // 1. Export dialog with validation error + 280dp keyboard
        await tester.pumpWidget(
          _withKeyboardInsets(
            Scaffold(
              body: Builder(
                builder: (context) => ElevatedButton(
                  onPressed: () => showDialog<FullBackupOptions>(
                    context: context,
                    builder: (_) => const FullBackupExportDialog(),
                  ),
                  child: const Text('Show Export'),
                ),
              ),
            ),
          ),
        );

        await tester.tap(find.text('Show Export'));
        await tester.pumpAndSettle();
        await tester.tap(find.byKey(const ValueKey('backup_export_submit_button')));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('backup_password_error')), findsOneWidget);
        expect(tester.takeException(), isNull);

        await tester.tap(find.byKey(const ValueKey('backup_export_cancel_button')));
        await tester.pumpAndSettle();

        // 2. Password prompt dialog with long filename + inline error + 280dp keyboard
        await tester.pumpWidget(
          _withKeyboardInsets(
            Scaffold(
              body: Builder(
                builder: (context) => ElevatedButton(
                  onPressed: () => showDialog<Map<String, dynamic>>(
                    context: context,
                    builder: (_) => BackupPasswordPromptDialog(
                      fileName:
                          'nvpttt-backup-20261126-1430-may-cu-samsung-a55.nvpttt',
                      onSubmitPassword: (_) async => <String, dynamic>{
                        'wrongPassword': true,
                        'error': 'Sai mật khẩu hoặc tệp sao lưu đã bị hỏng',
                      },
                    ),
                  ),
                  child: const Text('Show Prompt'),
                ),
              ),
            ),
          ),
        );

        await tester.tap(find.text('Show Prompt'));
        await tester.pumpAndSettle();
        await tester.enterText(
          find.byKey(const ValueKey('restore_password_field')),
          'wrong123',
        );
        await tester.tap(find.byKey(const ValueKey('restore_password_submit_button')));
        await tester.pumpAndSettle();

        expect(find.byKey(const ValueKey('restore_password_error')), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );
  });
}
