import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../models/app_settings.dart';
import '../models/call_recording_item.dart';
import '../providers/call_log_provider.dart';
import '../services/app_settings_service.dart';
import '../services/app_update_service.dart';
import '../services/call_recording_service.dart';
import '../services/license_api_service.dart';
import '../services/timemark_service.dart';
import '../widgets/app_settings_tab.dart';
import '../widgets/bill_verify_sheet.dart';
import '../widgets/home/home_delivery_tab.dart';
import '../widgets/home/home_donate_dialog.dart';
import '../widgets/home/home_license_sheet.dart';
import '../widgets/home/home_messaging_qr_tab.dart';
import '../widgets/home/home_utilities_tab.dart';
import '../widgets/home/sms_preview_formatter.dart';
import 'barcode_scanner_screen.dart';
import 'call_recordings_screen.dart';
import 'payment_account_settings_screen.dart';
import 'payment_reconciliation_screen.dart';
import 'shift_summary_screen.dart';

export '../widgets/home/sms_preview_formatter.dart';

class SimpleHomeScreen extends StatefulWidget {
  const SimpleHomeScreen({super.key});

  @override
  State<SimpleHomeScreen> createState() => _SimpleHomeScreenState();
}

class _SimpleHomeScreenState extends State<SimpleHomeScreen>
    with WidgetsBindingObserver, SingleTickerProviderStateMixin {
  static const MethodChannel _mainChannel = MethodChannel('call_log_manager');
  static const MethodChannel _eventsChannel = MethodChannel(
    'call_log_manager_events',
  );
  static const Duration _regularLicenseSyncInterval = Duration(hours: 12);
  static const Duration _pendingLicenseSyncInterval = Duration(minutes: 5);
  static const Duration _pendingLicenseSyncWindow = Duration(days: 3);
  static final RegExp _deviceIdPattern = RegExp(
    r'^SMS-(?:[A-F0-9]{4}-[A-F0-9]{4}|[A-F0-9]{8}-[A-F0-9]{8})$',
  );

  // Navigation & shared app services
  final AppUpdateService _appUpdateService = AppUpdateService();
  final LicenseApiService _licenseApi = LicenseApiService();
  late final TabController _tabController;
  final Set<int> _visitedTabs = <int>{0};
  DateTime? _lastUpdateCheckAt;

  // Delivery / call recording state (single source of truth)
  bool _isCallLogDefaultSmsApp = false;
  StreamSubscription<CallRecordingEvent>? _recordingEventSub;
  List<CallRecordingItem> _recordings = const [];
  final ValueNotifier<CallPlaybackState> _playbackStateNotifier =
      ValueNotifier<CallPlaybackState>(const CallPlaybackState.idle());
  final ValueNotifier<double?> _homeAudioDragMsNotifier = ValueNotifier<double?>(
    null,
  );
  bool _isRefreshingRecordingState = false;

  // Messaging / SMS template & license state (single source of truth, lazy-loaded on Tab 1)
  final TextEditingController _smsTemplateController = TextEditingController();
  List<SmsQuickNote> _quickNotes = const [];
  List<SmsRoutePreset> _routePresets = const [];
  String _activeRoutePresetId = SmsRoutePreset.defaultPresetId;
  int? _previewSelectedNoteIndex;
  int _carrierProfileReloadToken = 0;
  bool _hasSmsPermission = false;
  bool _hasIncomingSmsPermission = false;
  bool _isAutoFakeSmsIntent = false;
  Map<String, dynamic>? _licenseDetails;
  bool _isSmsConfigLoading = true;
  bool _smsConfigLoadStarted = false;
  bool _isSyncingLicense = false;
  int _lastLicenseSyncAttemptAt = 0;
  bool _checkingSharedBill = false;
  bool _checkingPopupShortcut = false;

  String _lastSyncKey(String deviceId) => 'sms_license_last_sync_$deviceId';
  String _pendingOrderKey(String deviceId) =>
      'sms_license_pending_order_$deviceId';

  @override
  void initState() {
    super.initState();
    _tabController = TabController(length: 5, vsync: this)
      ..addListener(_onTabChanged);
    WidgetsBinding.instance.addObserver(this);
    _eventsChannel.setMethodCallHandler(_handleNativeEvent);
    _recordingEventSub = CallRecordingService.events.listen(
      _handleRecordingEvent,
    );
    WidgetsBinding.instance.addPostFrameCallback((_) {
      AppSettingsService.load();
      _refreshDefaultSmsStatus();
      _loadCallLogs(force: false);
      _refreshCallRecordingState();
      _checkForAppUpdate();
      unawaited(_checkPendingSharedBill());
      unawaited(_checkPendingPopupShortcut());
    });
  }

  void _onTabChanged() {
    final idx = _tabController.index;
    if (!mounted) return;
    if (idx == 1 && !_smsConfigLoadStarted) {
      _smsConfigLoadStarted = true;
      unawaited(_loadSmsConfig());
    }
    if (_visitedTabs.contains(idx)) return;
    setState(() {
      _visitedTabs.add(idx);
    });
  }

  Future<void> _handleNativeEvent(MethodCall call) async {
    if (call.method == 'captureTimeMark') {
      try {
        await TimeMarkService.openQuickCamera();
      } catch (_) {}
    } else if (call.method == 'sharedBillImageReady') {
      unawaited(_checkPendingSharedBill());
    } else if (call.method == 'popupShortcut') {
      final raw = call.arguments?.toString().trim() ?? '';
      if (raw.isNotEmpty) {
        // Clear pending flag in native prefs too so resume does not re-fire.
        unawaited(_consumeAndDispatchPopupShortcut(directTarget: raw));
      } else {
        unawaited(_checkPendingPopupShortcut());
      }
    }
  }

  Future<void> _checkPendingPopupShortcut() async {
    await _consumeAndDispatchPopupShortcut();
  }

  Future<void> _consumeAndDispatchPopupShortcut({String? directTarget}) async {
    if (_checkingPopupShortcut || !mounted) return;
    _checkingPopupShortcut = true;
    try {
      String target = directTarget?.trim() ?? '';
      try {
        final pending = await _mainChannel.invokeMethod<String>(
          'consumePendingPopupShortcut',
        );
        if (target.isEmpty && pending != null && pending.trim().isNotEmpty) {
          target = pending.trim();
        }
      } on MissingPluginException {
        // Ignore in widget tests where shortcut channel is unmocked.
      }
      if (!mounted || target.isEmpty) return;

      switch (target) {
        case 'barcode_scanner':
          await Navigator.of(context).push(
            MaterialPageRoute<void>(
              builder: (_) => const BarcodeScannerScreen(),
            ),
          );
          break;
        case 'bill_verify':
          await _verifyBillFromPopupShortcut();
          break;
        case 'shift_summary':
          await _openShiftSummaryScreen();
          break;
        case 'call_recordings':
          await _openCallRecordingsScreen();
          break;
        case 'payment_reconciliation':
          Navigator.of(context).popUntil((route) => route.isFirst);
          if (mounted) {
            setState(() {
              _visitedTabs.add(2);
            });
            _tabController.animateTo(2);
          }
          break;
      }
    } catch (_) {
      // Ignore unexpected navigation failures cleanly.
    } finally {
      _checkingPopupShortcut = false;
    }
  }

  Future<void> _verifyBillFromPopupShortcut() async {
    try {
      final raw = await _mainChannel.invokeMapMethod<dynamic, dynamic>(
        'pickAndVerifyBillImage',
      );
      if (!mounted || raw == null) return;
      final confirmed = await showBillVerifySheet(
        context,
        result: BillVerificationResult.fromMap(raw),
        channel: _mainChannel,
      );
      if (confirmed == true && mounted) {
        ScaffoldMessenger.of(context)
          ..hideCurrentSnackBar()
          ..showSnackBar(
            SnackBar(
              content: const Text(
                '✅ Đã khớp ảnh bill chuyển khoản & chuyển đơn sang Đã nhận!',
              ),
              backgroundColor: Colors.green.shade700,
            ),
          );
      }
    } on MissingPluginException {
      // Ignore in widget test environments.
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context)
        ..hideCurrentSnackBar()
        ..showSnackBar(
          SnackBar(
            content: Text('Không kiểm tra được ảnh bill: $error'),
            backgroundColor: Colors.red.shade700,
          ),
        );
    }
  }

  Future<void> _checkPendingSharedBill() async {
    if (_checkingSharedBill || !mounted) return;
    _checkingSharedBill = true;
    try {
      final pendingPath = await _mainChannel.invokeMethod<String>(
        'consumePendingSharedBill',
      );
      if (!mounted || pendingPath == null || pendingPath.trim().isEmpty) {
        return;
      }
      final raw = await _mainChannel.invokeMapMethod<dynamic, dynamic>(
        'verifySharedBillFile',
        {'filePath': pendingPath.trim()},
      );
      if (!mounted || raw == null) return;
      final confirmed = await showBillVerifySheet(
        context,
        result: BillVerificationResult.fromMap(raw),
        channel: _mainChannel,
      );
      if (confirmed == true && mounted) {
        ScaffoldMessenger.of(context)
          ..hideCurrentSnackBar()
          ..showSnackBar(
            SnackBar(
              content: const Text(
                '✅ Đã khớp ảnh bill chuyển khoản & chuyển đơn sang Đã nhận!',
              ),
              backgroundColor: Colors.green.shade700,
            ),
          );
      }
    } on MissingPluginException {
      // Ignore in test environments where bill verification channels are unmocked.
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context)
        ..hideCurrentSnackBar()
        ..showSnackBar(
          SnackBar(
            content: Text('Không kiểm tra được ảnh bill chia sẻ: $error'),
            backgroundColor: Colors.red.shade700,
          ),
        );
    } finally {
      _checkingSharedBill = false;
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _refreshDefaultSmsStatus();
      _refreshCallRecordingState();
      _appUpdateService.resumePendingInstallation(context);
      unawaited(_checkPendingSharedBill());
      unawaited(_checkPendingPopupShortcut());
      if (_smsConfigLoadStarted) {
        unawaited(_loadSmsRoutePresets());
        unawaited(_syncLicenseFromServer());
      }
      final now = DateTime.now();
      if (_lastUpdateCheckAt == null ||
          now.difference(_lastUpdateCheckAt!) >= const Duration(minutes: 5)) {
        _checkForAppUpdate(delay: false);
      }
    }
  }

  @override
  void dispose() {
    _eventsChannel.setMethodCallHandler(null);
    _tabController.removeListener(_onTabChanged);
    _tabController.dispose();
    _recordingEventSub?.cancel();
    _playbackStateNotifier.dispose();
    _homeAudioDragMsNotifier.dispose();
    _smsTemplateController.dispose();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  // --- Call recordings & delivery state management ---

  void _handleRecordingEvent(CallRecordingEvent event) {
    if (!mounted) return;
    if (event.type == 'recordings_updated') {
      _reloadRecordingsOnly();
    } else if (event.type == 'playback' && event.playbackState != null) {
      _playbackStateNotifier.value = event.playbackState!;
    }
  }

  bool _sameRecordingList(
    List<CallRecordingItem> a,
    List<CallRecordingItem> b,
  ) {
    if (identical(a, b)) return true;
    if (a.length != b.length) return false;
    for (var i = 0; i < a.length; i++) {
      final x = a[i];
      final y = b[i];
      if (x.id != y.id ||
          x.filePath != y.filePath ||
          x.durationMs != y.durationMs ||
          x.fileSizeBytes != y.fileSizeBytes ||
          x.callLogId != y.callLogId ||
          x.peakAmplitude != y.peakAmplitude ||
          x.audioSource != y.audioSource ||
          x.isPinned != y.isPinned ||
          x.note != y.note) {
        return false;
      }
    }
    return true;
  }

  void _updatePlaybackNotifierIfChanged(CallPlaybackState next) {
    final prev = _playbackStateNotifier.value;
    if (prev.status != next.status ||
        prev.filePath != next.filePath ||
        prev.positionMs != next.positionMs ||
        prev.durationMs != next.durationMs) {
      _playbackStateNotifier.value = next;
    }
  }

  Future<void> _refreshCallRecordingState() async {
    if (_isRefreshingRecordingState) return;
    _isRefreshingRecordingState = true;
    try {
      final results = await Future.wait<dynamic>([
        CallRecordingService.getRecordings(),
        CallRecordingService.getPlaybackState(),
      ]);
      if (!mounted) return;
      final nextRecordings = results[0] as List<CallRecordingItem>;
      _updatePlaybackNotifierIfChanged(results[1] as CallPlaybackState);
      if (!_sameRecordingList(_recordings, nextRecordings)) {
        setState(() {
          _recordings = nextRecordings;
        });
      }
    } finally {
      _isRefreshingRecordingState = false;
    }
  }

  Future<void> _reloadRecordingsOnly() async {
    final loaded = await CallRecordingService.getRecordings();
    if (!mounted) return;
    if (!_sameRecordingList(_recordings, loaded)) {
      setState(() {
        _recordings = loaded;
      });
    }
  }

  Future<void> _openCallRecordingsScreen() async {
    await Navigator.of(context).push(
      MaterialPageRoute(builder: (_) => const CallRecordingsScreen()),
    );
    await _refreshCallRecordingState();
  }

  Future<void> _openShiftSummaryScreen() async {
    await Navigator.of(context).push(
      MaterialPageRoute<void>(builder: (_) => const ShiftSummaryScreen()),
    );
  }

  Future<void> _togglePlayRecording(CallRecordingItem recording) async {
    try {
      final current = _playbackStateNotifier.value;
      if (current.isPlayingFile(recording.filePath)) {
        final next = await CallRecordingService.pause();
        if (mounted) _playbackStateNotifier.value = next;
      } else {
        final next = await CallRecordingService.play(recording.filePath);
        if (mounted) _playbackStateNotifier.value = next;
      }
    } catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text('Không phát được file ghi âm: $e'),
          backgroundColor: Colors.red[700],
        ),
      );
    }
  }

  Future<void> _togglePlayPauseActive(bool isPlaying) async {
    final next = isPlaying
        ? await CallRecordingService.pause()
        : await CallRecordingService.resume();
    if (mounted) _playbackStateNotifier.value = next;
  }

  Future<void> _stopPlayback() async {
    _homeAudioDragMsNotifier.value = null;
    final next = await CallRecordingService.stop();
    if (mounted) _playbackStateNotifier.value = next;
  }

  Future<void> _seekAudio(int positionMs) async {
    final next = await CallRecordingService.seekTo(positionMs);
    if (mounted) _playbackStateNotifier.value = next;
  }

  Future<void> _togglePinRecording(CallRecordingItem recording) async {
    final nextPinned = !recording.isPinned;
    try {
      final updated = await CallRecordingService.setPinned(
        recording.id,
        nextPinned,
      );
      if (!mounted) return;
      if (!updated) {
        ScaffoldMessenger.of(context)
          ..hideCurrentSnackBar()
          ..showSnackBar(
            SnackBar(
              content: const Text('Không cập nhật được trạng thái ghim'),
              backgroundColor: Colors.orange[800],
            ),
          );
        return;
      }
      setState(() {
        _recordings = _recordings
            .map(
              (item) => item.id == recording.id
                  ? item.copyWith(isPinned: nextPinned)
                  : item,
            )
            .toList(growable: false);
      });
      ScaffoldMessenger.of(context)
        ..hideCurrentSnackBar()
        ..showSnackBar(
          SnackBar(
            content: Text(
              nextPinned
                  ? 'Đã ghim — miễn tự xóa sau 30 ngày'
                  : 'Đã bỏ ghim',
            ),
            backgroundColor:
                nextPinned ? Colors.amber[800] : Colors.blueGrey[700],
          ),
        );
    } catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context)
        ..hideCurrentSnackBar()
        ..showSnackBar(
          SnackBar(
            content: Text('Không cập nhật được trạng thái ghim: $e'),
            backgroundColor: Colors.red[700],
          ),
        );
    }
  }

  // --- App update, default SMS status, and call logs ---

  Future<void> _checkForAppUpdate({
    bool forceCheck = false,
    bool delay = true,
  }) async {
    if (!forceCheck) {
      final settings = await AppSettingsService.load();
      if (!settings.autoCheckUpdateEnabled || !mounted) return;
    }
    if (delay) await Future<void>.delayed(const Duration(seconds: 3));
    if (!mounted) return;
    if (!forceCheck && !AppSettingsService.current.autoCheckUpdateEnabled) {
      return;
    }
    _lastUpdateCheckAt = DateTime.now();
    await _appUpdateService.checkForUpdate(context, forceCheck: forceCheck);
  }

  Future<void> _refreshDefaultSmsStatus() async {
    try {
      final isDefault =
          await _mainChannel.invokeMethod<bool>('isCallLogDefaultSmsApp') ??
          false;
      if (mounted && isDefault != _isCallLogDefaultSmsApp) {
        setState(() => _isCallLogDefaultSmsApp = isDefault);
      }
    } on PlatformException {
      // The warning is optional on devices that do not expose SMS role status.
    }
  }

  Future<void> _openDefaultSmsSettings() async {
    try {
      await _mainChannel.invokeMethod<bool>('openSmsDefaultSettings');
    } on PlatformException {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('Không mở được cài đặt ứng dụng SMS.')),
      );
    }
  }

  Future<void> _loadCallLogs({bool force = true}) async {
    try {
      final provider = Provider.of<CallLogProvider>(context, listen: false);
      await provider.loadCallLogs(forceRefresh: force);
    } catch (_) {
      // Ignore
    }
  }

  // --- SMS template, quick notes & license state management ---

  Future<void> _markPendingOrder(String deviceId) async {
    try {
      final preferences = await SharedPreferences.getInstance();
      await preferences.setInt(
        _pendingOrderKey(deviceId),
        DateTime.now().millisecondsSinceEpoch,
      );
    } catch (_) {
      // The order remains available on the server if local storage is unavailable.
    }
  }

  Future<void> _clearPendingOrder(String deviceId) async {
    try {
      final preferences = await SharedPreferences.getInstance();
      await preferences.remove(_pendingOrderKey(deviceId));
    } catch (_) {}
  }

  Future<void> _recordLicenseSync(String deviceId) async {
    try {
      final preferences = await SharedPreferences.getInstance();
      await preferences.setInt(
        _lastSyncKey(deviceId),
        DateTime.now().millisecondsSinceEpoch,
      );
    } catch (_) {}
  }

  Future<Map<String, dynamic>?> _readLicenseDetails(
    MethodChannel channel,
  ) async {
    try {
      final dynamic raw = await channel.invokeMethod<dynamic>(
        'getSmsLicenseDetails',
      );
      if (raw is Map) {
        return Map<String, dynamic>.from(raw);
      }
      if (raw is String && raw.isNotEmpty) {
        return jsonDecode(raw) as Map<String, dynamic>;
      }
      return null;
    } catch (_) {
      return null;
    }
  }

  Future<void> _loadSmsConfig() async {
    try {
      final String template =
          (await _mainChannel.invokeMethod<String>('getSmsTemplate')) ?? '';
      final List<dynamic>? rawQuickNotes =
          await _mainChannel.invokeMethod<List<dynamic>>('getSmsQuickNotes');
      final quickNotes = rawQuickNotes != null
          ? rawQuickNotes
                .map((e) => SmsQuickNote.fromDynamic(e))
                .where((e) => e.displayLabel.isNotEmpty)
                .toList()
          : <SmsQuickNote>[
              SmsQuickNote(label: 'Bảo vệ', content: 'gui hang tai bao ve'),
              SmsQuickNote(label: 'Cô nước', content: 'gui hang co ban nuoc'),
              SmsQuickNote(
                label: 'Shopee 0đ',
                content: 'don shopee 0d gui trong thung EMG',
              ),
            ];
      final bool hasPerm =
          await _mainChannel.invokeMethod<bool>('hasSmsPermission') ?? false;
      final bool hasIncomingPerm =
          await _mainChannel.invokeMethod<bool>('hasIncomingSmsPermission') ??
          false;
      final bool autoFakeIntent =
          await _mainChannel.invokeMethod<bool>('getAutoFakeSmsIntent') ??
          false;

      final licenseInfo = await _readLicenseDetails(_mainChannel);

      List<SmsRoutePreset> routePresets = SmsRoutePreset.buildStarterPresets(
        currentTemplate: template,
        currentQuickNotes: quickNotes,
      );
      String activePresetId = SmsRoutePreset.defaultPresetId;
      try {
        final dynamic rawPresetsPayload = await _mainChannel
            .invokeMethod<dynamic>('getSmsRoutePresets');
        if (rawPresetsPayload is Map) {
          final parsed = _parseRoutePresetsList(rawPresetsPayload['presets']);
          if (parsed.isNotEmpty) {
            routePresets = parsed;
            final candidateId =
                (rawPresetsPayload['activeId'] ?? '').toString().trim();
            activePresetId = parsed.any((p) => p.id == candidateId)
                ? candidateId
                : parsed.first.id;
          }
        }
      } catch (_) {
        // Keep synthesized starter presets when platform handler is unavailable.
      }

      if (mounted) {
        setState(() {
          _smsTemplateController.text = template;
          _quickNotes = List<SmsQuickNote>.unmodifiable(quickNotes);
          _routePresets = List<SmsRoutePreset>.unmodifiable(routePresets);
          _activeRoutePresetId = activePresetId;
          _hasSmsPermission = hasPerm;
          _hasIncomingSmsPermission = hasIncomingPerm;
          _isAutoFakeSmsIntent = autoFakeIntent;
          _licenseDetails = licenseInfo;
          _isSmsConfigLoading = false;
        });
        unawaited(_syncLicenseFromServer());
      }
    } catch (_) {
      if (mounted) {
        setState(() {
          _isSmsConfigLoading = false;
        });
      }
    }
  }

  Future<void> _syncLicenseFromServer({bool force = false}) async {
    if (!_licenseApi.isConfigured || _isSyncingLicense) return;
    _isSyncingLicense = true;
    try {
      final deviceId = await _mainChannel.invokeMethod<String>('getDeviceId');
      if (deviceId == null || deviceId.isEmpty) return;
      SharedPreferences? preferences;
      try {
        preferences = await SharedPreferences.getInstance();
      } catch (_) {
        // A storage failure must not prevent an online license check.
      }
      final now = DateTime.now().millisecondsSinceEpoch;
      final pendingAt = preferences?.getInt(_pendingOrderKey(deviceId)) ?? 0;
      final lastSyncAt = preferences?.getInt(_lastSyncKey(deviceId)) ?? 0;
      final hasRecentOrder =
          pendingAt > 0 &&
          now >= pendingAt &&
          now - pendingAt < _pendingLicenseSyncWindow.inMilliseconds;
      final interval = hasRecentOrder
          ? _pendingLicenseSyncInterval
          : _regularLicenseSyncInterval;
      if (!force &&
          lastSyncAt > 0 &&
          now >= lastSyncAt &&
          now - lastSyncAt < interval.inMilliseconds) {
        return;
      }
      if (!force &&
          now >= _lastLicenseSyncAttemptAt &&
          now - _lastLicenseSyncAttemptAt <
              const Duration(minutes: 1).inMilliseconds) {
        return;
      }
      _lastLicenseSyncAttemptAt = now;
      final previousDetails = await _readLicenseDetails(_mainChannel);
      final response = await _licenseApi.syncLicense(
        deviceId,
        trialUsed: previousDetails?['usedTrial'] as int? ?? 0,
      );
      final token = response['licenseToken']?.toString();
      if (token == null || token.isEmpty) return;
      final bool? applied = await _mainChannel.invokeMethod<bool>(
        'applyServerLicenseToken',
        {'token': token},
      );
      if (applied == true && mounted) {
        await _recordLicenseSync(deviceId);
        if (response['license'] is Map &&
            (response['license'] as Map)['status'] == 'active') {
          await _clearPendingOrder(deviceId);
        }
        final details = await _readLicenseDetails(_mainChannel);
        if (mounted && details != null) {
          setState(() => _licenseDetails = details);
        }
      }
    } catch (_) {
      // Keep the last verified token available during temporary network outages.
    } finally {
      _isSyncingLicense = false;
    }
  }

  bool _sameQuickNotes(List<SmsQuickNote> a, List<SmsQuickNote> b) {
    if (identical(a, b)) return true;
    if (a.length != b.length) return false;
    for (var i = 0; i < a.length; i++) {
      if (a[i].label != b[i].label || a[i].content != b[i].content) {
        return false;
      }
    }
    return true;
  }

  bool _sameRoutePresets(List<SmsRoutePreset> a, List<SmsRoutePreset> b) {
    if (identical(a, b)) return true;
    if (a.length != b.length) return false;
    for (var i = 0; i < a.length; i++) {
      if (a[i].id != b[i].id ||
          a[i].name != b[i].name ||
          a[i].smsTemplate != b[i].smsTemplate ||
          !_sameQuickNotes(a[i].quickNotes, b[i].quickNotes)) {
        return false;
      }
    }
    return true;
  }

  Future<void> _loadSmsRoutePresets() async {
    try {
      final results = await Future.wait<dynamic>([
        _mainChannel
            .invokeMethod<String>('getSmsTemplate')
            .catchError((_) => null),
        _mainChannel
            .invokeMethod<List<dynamic>>('getSmsQuickNotes')
            .catchError((_) => null),
        _mainChannel
            .invokeMethod<dynamic>('getSmsRoutePresets')
            .catchError((_) => null),
      ]);
      if (!mounted) return;

      final dynamic rawTemplate = results[0];
      final String nextTemplate =
          rawTemplate is String ? rawTemplate : _smsTemplateController.text;
      final dynamic rawQuickNotes = results[1];
      final List<SmsQuickNote> nextQuickNotes = rawQuickNotes is List
          ? rawQuickNotes
                .map((e) => SmsQuickNote.fromDynamic(e))
                .where((e) => e.displayLabel.isNotEmpty)
                .take(6)
                .toList()
          : _quickNotes;

      List<SmsRoutePreset> nextPresets = _routePresets;
      String nextActiveId = _activeRoutePresetId;
      final dynamic rawPresetsPayload = results[2];
      if (rawPresetsPayload is Map) {
        final parsed = _parseRoutePresetsList(rawPresetsPayload['presets']);
        if (parsed.isNotEmpty) {
          nextPresets = parsed;
          final candidateId =
              (rawPresetsPayload['activeId'] ?? '').toString().trim();
          nextActiveId = parsed.any((p) => p.id == candidateId)
              ? candidateId
              : parsed.first.id;
        }
      }

      final activeChanged = nextActiveId != _activeRoutePresetId;
      final templateChanged =
          rawTemplate is String && nextTemplate != _smsTemplateController.text;
      final notesChanged = !_sameQuickNotes(_quickNotes, nextQuickNotes);
      final presetsChanged = !_sameRoutePresets(_routePresets, nextPresets);

      if (!activeChanged &&
          !templateChanged &&
          !notesChanged &&
          !presetsChanged) {
        return;
      }

      setState(() {
        _routePresets = List<SmsRoutePreset>.unmodifiable(nextPresets);
        _activeRoutePresetId = nextActiveId;
        if (templateChanged) {
          _smsTemplateController.text = nextTemplate;
        }
        _quickNotes = List<SmsQuickNote>.unmodifiable(nextQuickNotes);
        if (activeChanged || notesChanged) {
          _previewSelectedNoteIndex = null;
        }
      });
    } catch (_) {
      // Ignore if channel is unavailable on resume.
    }
  }

  List<SmsRoutePreset> _parseRoutePresetsList(dynamic rawList) {
    if (rawList is! List) return const [];
    final parsed = <SmsRoutePreset>[];
    final seenIds = <String>{};
    for (final item in rawList) {
      if (parsed.length >= SmsRoutePreset.maxPresets) break;
      final preset = SmsRoutePreset.fromDynamic(item);
      if (preset != null && seenIds.add(preset.id)) {
        parsed.add(preset);
      }
    }
    return parsed;
  }

  List<SmsRoutePreset> _syncLocalActivePreset(
    String template,
    List<SmsQuickNote> quickNotes,
  ) {
    if (_routePresets.isEmpty) return _routePresets;
    return List<SmsRoutePreset>.unmodifiable(
      _routePresets.map(
        (preset) => preset.id == _activeRoutePresetId
            ? preset.copyWith(
                smsTemplate: template,
                quickNotes: List<SmsQuickNote>.unmodifiable(quickNotes),
              )
            : preset,
      ),
    );
  }

  Future<void> _switchSmsRoutePreset(String presetId) async {
    if (presetId.trim().isEmpty || presetId == _activeRoutePresetId) return;
    try {
      final dynamic raw = await _mainChannel.invokeMethod<dynamic>(
        'switchSmsRoutePreset',
        {'presetId': presetId},
      );
      if (!mounted) return;

      if (raw is Map) {
        final nextPresets = _parseRoutePresetsList(raw['presets']);
        final resolvedPresets =
            nextPresets.isNotEmpty ? nextPresets : _routePresets;
        final nextActiveId =
            (raw['activeId'] ?? presetId).toString().trim();
        final nextTemplate =
            (raw['smsTemplate'] ?? _smsTemplateController.text).toString();
        final rawNotes = raw['quickNotes'];
        final nextNotes = rawNotes is List
            ? rawNotes
                  .map((e) => SmsQuickNote.fromDynamic(e))
                  .where((e) => e.displayLabel.isNotEmpty)
                  .take(6)
                  .toList()
            : _quickNotes;
        setState(() {
          _routePresets = List<SmsRoutePreset>.unmodifiable(resolvedPresets);
          _activeRoutePresetId = nextActiveId;
          _smsTemplateController.text = nextTemplate;
          _quickNotes = List<SmsQuickNote>.unmodifiable(nextNotes);
          _previewSelectedNoteIndex = null;
        });
      } else {
        // Fallback for mock channels that do not implement switchSmsRoutePreset.
        final target = _routePresets.where((p) => p.id == presetId).firstOrNull;
        if (target == null) return;
        final currentTemplate = _smsTemplateController.text;
        final effectiveTemplate =
            target.smsTemplate.trim().isNotEmpty ||
                currentTemplate.trim().isEmpty
            ? target.smsTemplate
            : currentTemplate;
        setState(() {
          _activeRoutePresetId = target.id;
          _smsTemplateController.text = effectiveTemplate;
          _quickNotes = List<SmsQuickNote>.unmodifiable(target.quickNotes);
          _previewSelectedNoteIndex = null;
        });
      }

      final activePreset = _routePresets
          .where((p) => p.id == _activeRoutePresetId)
          .firstOrNull;
      if (mounted && activePreset != null) {
        ScaffoldMessenger.of(context)
          ..hideCurrentSnackBar()
          ..showSnackBar(
            SnackBar(
              content: Text('Đã chuyển sang bộ mẫu "${activePreset.name}"'),
              backgroundColor: Colors.green[700],
              duration: const Duration(seconds: 2),
            ),
          );
      }
    } catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text('Không chuyển được bộ mẫu tuyến: $e'),
          backgroundColor: Colors.red,
        ),
      );
    }
  }

  Future<void> _createSmsRoutePreset() async {
    if (_routePresets.length >= SmsRoutePreset.maxPresets) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(
            content: Text('Tối đa 5 bộ mẫu theo tuyến.'),
            backgroundColor: Colors.orange,
          ),
        );
      }
      return;
    }
    final created = await showCreateRoutePresetDialog(context);
    if (created == null || !mounted) return;

    final newId = 'custom_${DateTime.now().millisecondsSinceEpoch}';
    final copiedNotes = created.copyCurrentQuickNotes
        ? _quickNotes
              .map((n) => SmsQuickNote(label: n.label, content: n.content))
              .toList()
        : <SmsQuickNote>[];
    final newPreset = SmsRoutePreset(
      id: newId,
      name: created.name,
      smsTemplate: created.smsTemplate,
      quickNotes: List<SmsQuickNote>.unmodifiable(copiedNotes),
    );
    final nextPresets = List<SmsRoutePreset>.unmodifiable([
      ..._routePresets,
      newPreset,
    ]);

    try {
      final saved = await _mainChannel.invokeMethod<bool>(
        'saveSmsRoutePresets',
        {
          'presets': nextPresets.map((p) => p.toJson()).toList(),
          'activeId': newId,
        },
      );
      if (!mounted) return;
      if (saved == false) {
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(
            content: Text('❌ Không lưu được bộ mẫu tuyến mới.'),
            backgroundColor: Colors.red,
          ),
        );
        return;
      }
      final currentTemplate = _smsTemplateController.text;
      final effectiveTemplate =
          newPreset.smsTemplate.trim().isNotEmpty ||
              currentTemplate.trim().isEmpty
          ? newPreset.smsTemplate
          : currentTemplate;
      setState(() {
        _routePresets = nextPresets;
        _activeRoutePresetId = newId;
        _smsTemplateController.text = effectiveTemplate;
        _quickNotes = List<SmsQuickNote>.unmodifiable(newPreset.quickNotes);
        _previewSelectedNoteIndex = null;
      });
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text('✅ Đã tạo bộ mẫu tuyến "${newPreset.name}"'),
          backgroundColor: Colors.green[700],
          duration: const Duration(seconds: 2),
        ),
      );
    } catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text('❌ Không tạo được bộ mẫu tuyến: $e'),
          backgroundColor: Colors.red,
        ),
      );
    }
  }

  Future<void> _editOrDeleteActiveRoutePreset() async {
    final active = _routePresets
        .where((p) => p.id == _activeRoutePresetId)
        .firstOrNull;
    if (active == null) return;
    final canDelete =
        active.id != SmsRoutePreset.defaultPresetId &&
        _routePresets.length > 1;
    final result = await showEditRoutePresetDialog(
      context,
      preset: active,
      canDelete: canDelete,
    );
    if (result == null || !mounted) return;

    if (result.deleted) {
      if (!canDelete) return;
      final remaining = _routePresets
          .where((p) => p.id != active.id)
          .toList(growable: false);
      if (remaining.isEmpty) return;
      final fallbackTarget = remaining.firstWhere(
        (p) => p.id == SmsRoutePreset.defaultPresetId,
        orElse: () => remaining.first,
      );
      try {
        final saved = await _mainChannel.invokeMethod<bool>(
          'saveSmsRoutePresets',
          {
            'presets': remaining.map((p) => p.toJson()).toList(),
            'activeId': fallbackTarget.id,
          },
        );
        if (!mounted) return;
        if (saved == false) {
          ScaffoldMessenger.of(context).showSnackBar(
            const SnackBar(
              content: Text('❌ Không xóa được bộ mẫu tuyến.'),
              backgroundColor: Colors.red,
            ),
          );
          return;
        }
        setState(() {
          _routePresets = List<SmsRoutePreset>.unmodifiable(remaining);
        });
        await _switchSmsRoutePreset(fallbackTarget.id);
      } catch (e) {
        if (!mounted) return;
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(
            content: Text('❌ Không xóa được tuyến: $e'),
            backgroundColor: Colors.red,
          ),
        );
      }
      return;
    }

    final renamed = result.name?.trim() ?? '';
    if (renamed.isEmpty || renamed == active.name) return;
    final updatedPresets = List<SmsRoutePreset>.unmodifiable(
      _routePresets.map(
        (p) => p.id == active.id ? p.copyWith(name: renamed) : p,
      ),
    );
    try {
      final saved = await _mainChannel.invokeMethod<bool>(
        'saveSmsRoutePresets',
        {
          'presets': updatedPresets.map((p) => p.toJson()).toList(),
          'activeId': _activeRoutePresetId,
        },
      );
      if (!mounted) return;
      if (saved == false) {
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(
            content: Text('❌ Không đổi tên được bộ mẫu tuyến.'),
            backgroundColor: Colors.red,
          ),
        );
        return;
      }
      setState(() {
        _routePresets = updatedPresets;
      });
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text('✅ Đã đổi tên tuyến thành "$renamed"'),
          backgroundColor: Colors.green[700],
          duration: const Duration(seconds: 2),
        ),
      );
    } catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text('❌ Không đổi tên được tuyến: $e'),
          backgroundColor: Colors.red,
        ),
      );
    }
  }

  Future<void> _saveSmsTemplate({bool showFeedback = true}) async {
    try {
      final templateText = _smsTemplateController.text;
      await _mainChannel.invokeMethod('saveSmsTemplate', {
        'template': templateText,
      });
      await _mainChannel.invokeMethod('saveSmsQuickNotes', {
        'notes': _quickNotes.map((e) => e.toJson()).toList(),
      });
      if (mounted) {
        setState(() {
          _routePresets = _syncLocalActivePreset(templateText, _quickNotes);
        });
      }
      if (mounted && showFeedback) {
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(
            content: Text('✅ Đã lưu mẫu tin nhắn & các nút ghi chú SMS!'),
            backgroundColor: Colors.green,
            duration: Duration(seconds: 2),
          ),
        );
      }
    } catch (e) {
      if (mounted && showFeedback) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(
            content: Text('❌ Lỗi khi lưu: $e'),
            backgroundColor: Colors.red,
          ),
        );
      }
    }
  }

  Future<void> _addOrEditQuickNote({int? index}) async {
    final isEditing = index != null && index >= 0 && index < _quickNotes.length;
    final result = await showQuickNoteEditorDialog(
      context,
      existingNote: isEditing ? _quickNotes[index] : null,
    );
    if (result == null || !mounted) return;
    final nextNotes = List<SmsQuickNote>.from(_quickNotes);
    if (isEditing) {
      nextNotes[index] = result;
    } else if (nextNotes.length < 6) {
      nextNotes.add(result);
    }
    setState(() {
      _quickNotes = List<SmsQuickNote>.unmodifiable(nextNotes);
    });
    await _saveSmsTemplate(showFeedback: false);
  }

  void _deleteQuickNote(int index) {
    if (index < 0 || index >= _quickNotes.length) return;
    final nextNotes = List<SmsQuickNote>.from(_quickNotes)..removeAt(index);
    setState(() {
      _quickNotes = List<SmsQuickNote>.unmodifiable(nextNotes);
    });
    unawaited(_saveSmsTemplate(showFeedback: false));
  }

  Future<void> _requestSmsPermission() async {
    try {
      final bool granted =
          await _mainChannel.invokeMethod<bool>('requestSmsPermission') ??
          false;
      if (mounted) {
        setState(() {
          _hasSmsPermission = granted;
        });
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(
            content: Text(
              granted
                  ? '✅ Đã cấp quyền gửi SMS!'
                  : '❌ Quyền gửi SMS bị từ chối',
            ),
            backgroundColor: granted ? Colors.green : Colors.orange,
          ),
        );
      }
    } catch (_) {
      // Ignore
    }
  }

  Future<void> _requestIncomingSmsPermission() async {
    try {
      final bool granted =
          await _mainChannel.invokeMethod<bool>(
            'requestIncomingSmsPermission',
          ) ??
          false;
      if (mounted) {
        setState(() => _hasIncomingSmsPermission = granted);
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(
            content: Text(
              granted
                  ? 'Đã bật nhận diện SMS phản hồi.'
                  : 'Chưa được cấp quyền nhận SMS.',
            ),
            backgroundColor: granted ? Colors.green : Colors.orange,
          ),
        );
      }
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Không bật được nhận diện SMS: $error')),
      );
    }
  }

  Future<void> _toggleAutoFakeSmsIntent(bool enabled) async {
    if (enabled && _licenseDetails != null) {
      final bool isLicensed = _licenseDetails!['isLicensed'] == true;
      final int remaining = _licenseDetails!['remainingTrial'] as int? ?? 0;
      if (!isLicensed && remaining <= 0) {
        await _openLicenseModal();
        return;
      }
    }
    try {
      final saved = await _mainChannel.invokeMethod<bool>(
        'setAutoFakeSmsIntent',
        {'enabled': enabled},
      );
      if (saved != true) throw StateError('Không lưu được cài đặt');
      if (mounted) {
        setState(() => _isAutoFakeSmsIntent = enabled);
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(
            content: Text(
              enabled
                  ? 'Icon SMS từ app sẽ tạo SMS ảo; SMS nhanh trong popup vẫn gửi qua SIM'
                  : 'Icon SMS từ app sẽ hiện lựa chọn SMS ảo hoặc gửi thật',
            ),
            backgroundColor: enabled ? Colors.green[700] : Colors.grey[700],
            duration: const Duration(seconds: 2),
          ),
        );
      }
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(
        context,
      ).showSnackBar(SnackBar(content: Text('Không đổi được cài đặt: $error')));
    }
  }

  Future<void> _openLicenseModal() async {
    await _syncLicenseFromServer(force: true);
    String deviceId = '';
    try {
      deviceId =
          (await _mainChannel.invokeMethod<String>('getDeviceId') ?? '')
              .trim()
              .toUpperCase();
    } catch (_) {
      deviceId = '';
    }
    Map<String, dynamic>? licenseInfo = _licenseDetails;
    if (!_deviceIdPattern.hasMatch(deviceId)) {
      final cachedDeviceId = (licenseInfo?['deviceId']?.toString() ?? '')
          .trim()
          .toUpperCase();
      if (_deviceIdPattern.hasMatch(cachedDeviceId)) {
        deviceId = cachedDeviceId;
      } else {
        licenseInfo = await _readLicenseDetails(_mainChannel);
        deviceId = (licenseInfo?['deviceId']?.toString() ?? '')
            .trim()
            .toUpperCase();
      }
    }
    if (!mounted) return;
    if (!_deviceIdPattern.hasMatch(deviceId)) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('Không đọc được mã thiết bị hợp lệ.')),
      );
      return;
    }
    if (licenseInfo != _licenseDetails && licenseInfo != null) {
      setState(() => _licenseDetails = licenseInfo);
    }
    await showHomeLicenseModalSheet(
      context: context,
      deviceId: deviceId,
      licenseDetails: _licenseDetails,
      licenseApi: _licenseApi,
      onMarkPendingOrder: _markPendingOrder,
      onClearPendingOrder: _clearPendingOrder,
      onRecordLicenseSync: _recordLicenseSync,
      onReadLicenseDetails: _readLicenseDetails,
      onLicenseActivated: _loadSmsConfig,
    );
  }

  void _handleBackupRestored() {
    unawaited(AppSettingsService.load(force: true));
    if (_smsConfigLoadStarted) {
      unawaited(_loadSmsConfig());
    }
    if (mounted) {
      setState(() => _carrierProfileReloadToken++);
    }
  }

  Widget _buildDefaultSmsBanner() {
    if (!_isCallLogDefaultSmsApp) return const SizedBox.shrink();
    return ValueListenableBuilder<AppSettings>(
      valueListenable: AppSettingsService.notifier,
      builder: (context, settings, _) {
        if (!settings.defaultSmsWarningEnabled) return const SizedBox.shrink();
        return Material(
          color: const Color(0xFFFFF3CD),
          child: InkWell(
            onTap: _openDefaultSmsSettings,
            child: Padding(
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
              child: Row(
                children: [
                  const Icon(
                    Icons.warning_amber_rounded,
                    color: Color(0xFF9A6500),
                    size: 21,
                  ),
                  const SizedBox(width: 8),
                  const Expanded(
                    child: Text(
                      'Delivery Support đang là app SMS mặc định; tin mới có thể không báo.',
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        color: Color(0xFF684700),
                        fontSize: 12,
                      ),
                    ),
                  ),
                  const SizedBox(width: 8),
                  TextButton.icon(
                    onPressed: _openDefaultSmsSettings,
                    style: TextButton.styleFrom(
                      foregroundColor: const Color(0xFF684700),
                      backgroundColor: const Color(0xFFFFE08A),
                      padding: const EdgeInsets.symmetric(
                        horizontal: 10,
                        vertical: 6,
                      ),
                      minimumSize: const Size(0, 36),
                      tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                      shape: RoundedRectangleBorder(
                        borderRadius: BorderRadius.circular(8),
                      ),
                    ),
                    icon: const Icon(Icons.swap_horiz, size: 16),
                    label: const Text(
                      'Đổi lại',
                      style: TextStyle(
                        fontSize: 12,
                        fontWeight: FontWeight.bold,
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ),
        );
      },
    );
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        toolbarHeight: 50,
        leading: const HomeDonateButton(),
        leadingWidth: 84,
        titleSpacing: 0,
        centerTitle: false,
        title: const Text(
          'Delivery Support',
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
          style: TextStyle(
            fontSize: 18,
            fontWeight: FontWeight.bold,
            color: Colors.white,
          ),
        ),
        backgroundColor: Colors.blue[700],
        elevation: 2,
        actions: [
          IconButton(
            icon: const Icon(Icons.system_update, color: Colors.white),
            onPressed: () =>
                _checkForAppUpdate(forceCheck: true, delay: false),
            tooltip: 'Kiểm tra cập nhật',
          ),
          IconButton(
            icon: const Icon(Icons.refresh, color: Colors.white),
            onPressed: () {
              _loadCallLogs(force: true);
              _refreshCallRecordingState();
              if (_smsConfigLoadStarted) {
                unawaited(_loadSmsRoutePresets());
              }
              AppSettingsService.load(force: true);
            },
            tooltip: 'Làm mới',
          ),
        ],
      ),
      body: Column(
        children: [
          _buildDefaultSmsBanner(),
          Expanded(
            child: TabBarView(
              controller: _tabController,
              physics: const NeverScrollableScrollPhysics(),
              children: [
                _LazyKeepAliveTab(
                  shouldBuild: _visitedTabs.contains(0),
                  builder: (_) => HomeDeliveryTab(
                    recordings: _recordings,
                    playbackStateListenable: _playbackStateNotifier,
                    audioDragMsListenable: _homeAudioDragMsNotifier,
                    onAudioDragChanged: (v) =>
                        _homeAudioDragMsNotifier.value = v,
                    onSeekAudio: _seekAudio,
                    onTogglePlayPauseActive: _togglePlayPauseActive,
                    onStopPlayback: _stopPlayback,
                    onShareRecording: CallRecordingService.shareRecording,
                    onRefreshCallLogs: () => _loadCallLogs(force: true),
                    onOpenCallRecordings: _openCallRecordingsScreen,
                    onTogglePlayRecording: _togglePlayRecording,
                    onTogglePinRecording: _togglePinRecording,
                    onOpenShiftSummary: _openShiftSummaryScreen,
                  ),
                ),
                _LazyKeepAliveTab(
                  shouldBuild: _visitedTabs.contains(1),
                  builder: (_) => HomeMessagingQrTab(
                    isLoading: _isSmsConfigLoading,
                    smsTemplateController: _smsTemplateController,
                    quickNotes: _quickNotes,
                    routePresets: _routePresets,
                    activeRoutePresetId: _activeRoutePresetId,
                    previewSelectedNoteIndex: _previewSelectedNoteIndex,
                    hasSmsPermission: _hasSmsPermission,
                    hasIncomingSmsPermission: _hasIncomingSmsPermission,
                    isAutoFakeSmsIntent: _isAutoFakeSmsIntent,
                    licenseDetails: _licenseDetails,
                    onSelectPreviewNoteIndex: (nextIndex) => setState(
                      () => _previewSelectedNoteIndex = nextIndex,
                    ),
                    onSelectRoutePreset: _switchSmsRoutePreset,
                    onCreateRoutePreset: _createSmsRoutePreset,
                    onEditActiveRoutePreset: _editOrDeleteActiveRoutePreset,
                    onAddQuickNote: () => _addOrEditQuickNote(),
                    onEditQuickNote: (idx) => _addOrEditQuickNote(index: idx),
                    onDeleteQuickNote: _deleteQuickNote,
                    onSaveTemplate: _saveSmsTemplate,
                    onRequestSmsPermission: _requestSmsPermission,
                    onRequestIncomingSmsPermission:
                        _requestIncomingSmsPermission,
                    onToggleAutoFakeSmsIntent: _toggleAutoFakeSmsIntent,
                    onOpenLicenseSheet: _openLicenseModal,
                    onOpenPaymentAccountSettings: () =>
                        Navigator.of(context).push<bool>(
                          MaterialPageRoute<bool>(
                            builder: (_) =>
                                const PaymentAccountSettingsScreen(),
                          ),
                        ),
                  ),
                ),
                _LazyKeepAliveTab(
                  shouldBuild: _visitedTabs.contains(2),
                  builder: (_) => PaymentReconciliationScreen(
                    embedded: true,
                    onBackupRestored: _handleBackupRestored,
                  ),
                ),
                _LazyKeepAliveTab(
                  shouldBuild: _visitedTabs.contains(3),
                  builder: (_) => HomeUtilitiesTab(
                    carrierReloadToken: _carrierProfileReloadToken,
                    onOpenBarcodeScanner: () => Navigator.of(context).push(
                      MaterialPageRoute(
                        builder: (_) => const BarcodeScannerScreen(),
                      ),
                    ),
                    onOpenShiftSummary: _openShiftSummaryScreen,
                  ),
                ),
                _LazyKeepAliveTab(
                  shouldBuild: _visitedTabs.contains(4),
                  builder: (_) => AppSettingsTab(
                    onBackupRestored: _handleBackupRestored,
                  ),
                ),
              ],
            ),
          ),
        ],
      ),
      bottomNavigationBar: Material(
        color: Colors.white,
        elevation: 6,
        child: SafeArea(
          top: false,
          child: Container(
            height: 50,
            decoration: BoxDecoration(
              border: Border(
                top: BorderSide(color: Colors.grey.shade200, width: 1),
              ),
            ),
            child: TabBar(
              controller: _tabController,
              labelColor: Colors.blue[700],
              unselectedLabelColor: Colors.grey[600],
              labelPadding: const EdgeInsets.symmetric(horizontal: 2),
              indicator: BoxDecoration(
                border: Border(
                  top: BorderSide(color: Colors.blue[700]!, width: 2.5),
                ),
                color: Colors.blue.withValues(alpha: 0.06),
              ),
              indicatorSize: TabBarIndicatorSize.tab,
              dividerColor: Colors.transparent,
              tabs: const [
                _CompactBottomTab(
                  icon: Icons.local_shipping_outlined,
                  label: 'Giao hàng',
                ),
                _CompactBottomTab(
                  icon: Icons.sms_outlined,
                  label: 'Nhắn tin QR',
                ),
                _CompactBottomTab(
                  icon: Icons.receipt_long_outlined,
                  label: 'Đối soát',
                ),
                _CompactBottomTab(
                  icon: Icons.widgets_outlined,
                  label: 'Tiện ích',
                ),
                _CompactBottomTab(
                  icon: Icons.settings_outlined,
                  label: 'Cài đặt',
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

class _LazyKeepAliveTab extends StatefulWidget {
  const _LazyKeepAliveTab({required this.shouldBuild, required this.builder});

  final bool shouldBuild;
  final WidgetBuilder builder;

  @override
  State<_LazyKeepAliveTab> createState() => _LazyKeepAliveTabState();
}

class _LazyKeepAliveTabState extends State<_LazyKeepAliveTab>
    with AutomaticKeepAliveClientMixin {
  @override
  bool get wantKeepAlive => widget.shouldBuild;

  @override
  void didUpdateWidget(covariant _LazyKeepAliveTab oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.shouldBuild != oldWidget.shouldBuild) {
      updateKeepAlive();
    }
  }

  @override
  Widget build(BuildContext context) {
    super.build(context);
    if (!widget.shouldBuild) {
      return const SizedBox.shrink();
    }
    return widget.builder(context);
  }
}

class _CompactBottomTab extends StatelessWidget {
  const _CompactBottomTab({required this.icon, required this.label});

  final IconData icon;
  final String label;

  @override
  Widget build(BuildContext context) {
    return Tab(
      height: 48,
      child: Column(
        mainAxisAlignment: MainAxisAlignment.center,
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(icon, size: 18),
          const SizedBox(height: 2),
          FittedBox(
            fit: BoxFit.scaleDown,
            child: Text(
              label,
              maxLines: 1,
              softWrap: false,
              style: const TextStyle(
                fontSize: 10.5,
                fontWeight: FontWeight.w600,
              ),
            ),
          ),
        ],
      ),
    );
  }
}
