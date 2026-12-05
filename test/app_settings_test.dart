import 'package:call_log_manager/models/app_settings.dart';
import 'package:call_log_manager/services/app_settings_service.dart';
import 'package:call_log_manager/widgets/app_settings_tab.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('AppSettings model', () {
    test('defaults enable all sound, vibration, and alerts at 90% volume', () {
      const settings = AppSettings();
      expect(settings.soundMasterEnabled, isTrue);
      expect(settings.barcodeSoundEnabled, isTrue);
      expect(settings.barcodeSoundVolume, 90);
      expect(settings.vibrationMasterEnabled, isTrue);
      expect(settings.barcodePostScanDupDialogEnabled, isTrue);
      expect(settings.defaultSmsWarningEnabled, isTrue);
      expect(settings.autoCheckUpdateEnabled, isTrue);
      expect(settings.isBarcodeSoundActiveFor(BarcodeScanToneOutcome.newCode), isTrue);
      expect(settings.isTimeMarkShutterSoundActive, isTrue);
      expect(settings.isBarcodeVibrationActive, isTrue);
      expect(settings.isTimeMarkVibrationActive, isTrue);
      expect(settings.isOverlayVibrationActive, isTrue);
      // Popup customization defaults: 4 existing features ON, 4 optional pins OFF.
      expect(settings.popupShowCallUpdate, isTrue);
      expect(settings.popupShowQuickMessage, isTrue);
      expect(settings.popupShowPaymentQueue, isTrue);
      expect(settings.popupShowTimeMark, isTrue);
      expect(settings.popupPinBarcodeScan, isFalse);
      expect(settings.popupPinBillVerify, isFalse);
      expect(settings.popupPinShiftSummary, isFalse);
      expect(settings.popupPinCallRecordings, isFalse);
    });

    test('fromMap handles partial/invalid values and clamps volume 0..100', () {
      final parsed = AppSettings.fromMap(<String, dynamic>{
        'soundMasterEnabled': false,
        'barcodeSoundVolume': 150,
        'overlayVibrationEnabled': false,
        'barcodeSoundNewEnabled': 'invalid_type',
      });
      expect(parsed.soundMasterEnabled, isFalse);
      expect(parsed.barcodeSoundVolume, 100);
      expect(parsed.overlayVibrationEnabled, isFalse);
      expect(parsed.barcodeSoundNewEnabled, isTrue);

      final lowVol = AppSettings.fromMap(<String, dynamic>{'barcodeSoundVolume': -10});
      expect(lowVol.barcodeSoundVolume, 0);
    });

    test('master switches override child sound and vibration gates', () {
      const soundOff = AppSettings(
        soundMasterEnabled: false,
        barcodeSoundNewEnabled: true,
        timeMarkShutterSoundEnabled: true,
      );
      expect(soundOff.isBarcodeSoundActiveFor(BarcodeScanToneOutcome.newCode), isFalse);
      expect(soundOff.isTimeMarkShutterSoundActive, isFalse);

      final barcodeSoundOff = soundOff.copyWith(
        soundMasterEnabled: true,
        barcodeSoundEnabled: false,
      );
      expect(
        barcodeSoundOff.isBarcodeSoundActiveFor(BarcodeScanToneOutcome.duplicateShared),
        isFalse,
      );
      expect(barcodeSoundOff.isTimeMarkShutterSoundActive, isTrue);

      const vibOff = AppSettings(
        vibrationMasterEnabled: false,
        barcodeVibrationEnabled: true,
        overlayVibrationEnabled: true,
      );
      expect(vibOff.isBarcodeVibrationActive, isFalse);
      expect(vibOff.isTimeMarkVibrationActive, isFalse);
      expect(vibOff.isOverlayVibrationActive, isFalse);
    });

    test('toMap -> fromMap roundtrip preserves every field', () {
      const custom = AppSettings(
        soundMasterEnabled: true,
        barcodeSoundEnabled: false,
        barcodeSoundVolume: 45,
        barcodeSoundNewEnabled: false,
        barcodeSoundPendingEnabled: true,
        barcodeSoundSessionEnabled: false,
        barcodeSoundSharedEnabled: true,
        timeMarkShutterSoundEnabled: false,
        vibrationMasterEnabled: true,
        barcodeVibrationEnabled: false,
        timeMarkVibrationEnabled: true,
        overlayVibrationEnabled: false,
        barcodeCameraDupWarningEnabled: false,
        barcodePostScanDupDialogEnabled: false,
        defaultSmsWarningEnabled: true,
        callRecordingSetupWarningEnabled: false,
        callRecordingSilenceWarningEnabled: false,
        autoCheckUpdateEnabled: false,
        popupShowCallUpdate: false,
        popupShowQuickMessage: false,
        popupShowPaymentQueue: false,
        popupShowTimeMark: false,
        popupPinBarcodeScan: true,
        popupPinBillVerify: true,
        popupPinShiftSummary: true,
        popupPinCallRecordings: true,
      );
      expect(AppSettings.fromMap(custom.toMap()), custom);
      expect(AppSettings.fromMap(custom.toMap()).hashCode, custom.hashCode);
    });
  });

  group('AppSettingsService channel bridge', () {
    const channel = MethodChannel('call_log_manager');
    final recordedCalls = <MethodCall>[];
    Map<String, dynamic> nativeStore = const AppSettings().toMap();

    setUp(() {
      recordedCalls.clear();
      nativeStore = const AppSettings().toMap();
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(channel, (call) async {
        recordedCalls.add(call);
        if (call.method == 'getAppSettings') {
          return Map<String, dynamic>.from(nativeStore);
        }
        if (call.method == 'saveAppSettings') {
          final args = call.arguments as Map<dynamic, dynamic>;
          final next = Map<String, dynamic>.from(args['settings'] as Map);
          nativeStore = next;
          return Map<String, dynamic>.from(nativeStore);
        }
        if (call.method == 'resetAppSettings') {
          nativeStore = const AppSettings().toMap();
          return Map<String, dynamic>.from(nativeStore);
        }
        if (call.method == 'previewScanTone') {
          return true;
        }
        if (call.method == 'getFloatingOpacity') {
          return <String, dynamic>{'bubbleOpacity': 80, 'panelOpacity': 95};
        }
        return null;
      });
    });

    tearDown(() {
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(channel, null);
    });

    test('load, update, resetDefaults, and previewScanTone sync properly', () async {
      final loaded = await AppSettingsService.load(force: true);
      expect(loaded, const AppSettings());

      final updated = await AppSettingsService.update(
        loaded.copyWith(
          barcodeSoundVolume: 55,
          barcodePostScanDupDialogEnabled: false,
          popupShowCallUpdate: false,
          popupPinBarcodeScan: true,
        ),
      );
      expect(updated.barcodeSoundVolume, 55);
      expect(updated.barcodePostScanDupDialogEnabled, isFalse);
      expect(updated.popupShowCallUpdate, isFalse);
      expect(updated.popupPinBarcodeScan, isTrue);
      expect(AppSettingsService.current.barcodeSoundVolume, 55);
      expect(AppSettingsService.current.popupShowCallUpdate, isFalse);
      expect(AppSettingsService.current.popupPinBarcodeScan, isTrue);

      await AppSettingsService.previewScanTone(
        BarcodeScanToneOutcome.duplicateShared,
        volume: 60,
      );
      final previewCall = recordedCalls.lastWhere((c) => c.method == 'previewScanTone');
      expect((previewCall.arguments as Map)['outcome'], BarcodeScanToneOutcome.duplicateShared);
      expect((previewCall.arguments as Map)['volume'], 60);

      final reset = await AppSettingsService.resetDefaults();
      expect(reset, const AppSettings());
      expect(AppSettingsService.current, const AppSettings());
    });

    testWidgets('AppSettingsTab renders popup customization switches and saves changes', (
      tester,
    ) async {
      tester.view.physicalSize = const Size(360, 800);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(() {
        tester.view.resetPhysicalSize();
        tester.view.resetDevicePixelRatio();
      });

      await AppSettingsService.load(force: true);
      await tester.pumpWidget(
        const MaterialApp(home: Scaffold(body: AppSettingsTab())),
      );
      await tester.pumpAndSettle();

      final callUpdateTile = find.byKey(
        const ValueKey('switch_popup_show_call_update'),
      );
      await tester.scrollUntilVisible(callUpdateTile, 250);
      await tester.ensureVisible(callUpdateTile);
      await tester.pumpAndSettle();
      expect(find.text('Tùy chỉnh nút trên Popup'), findsOneWidget);

      await tester.tap(callUpdateTile);
      await tester.pumpAndSettle();
      expect(AppSettingsService.current.popupShowCallUpdate, isFalse);

      final pinBarcodeTile = find.byKey(
        const ValueKey('switch_popup_pin_barcode_scan'),
      );
      await tester.scrollUntilVisible(pinBarcodeTile, 250);
      await tester.ensureVisible(pinBarcodeTile);
      await tester.pumpAndSettle();
      await tester.tap(pinBarcodeTile);
      await tester.pumpAndSettle();
      expect(AppSettingsService.current.popupPinBarcodeScan, isTrue);
      expect(tester.takeException(), isNull);
    });
  });
}
