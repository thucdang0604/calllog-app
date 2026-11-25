import 'dart:io';
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../widgets/pinned_sliver_header.dart';
import '../widgets/tab_guide_banner.dart';
import 'payment_account_settings_screen.dart';

final RegExp _nonDigitAmountRegExp = RegExp(r'[^0-9]');

/// Parses a raw payment amount string (e.g. "155.000", "1,250,000 đ") into VND.
/// Returns 0 for empty, negative, non-numeric, or overflowing strings.
int parsePaymentAmountVnd(String raw) {
  final trimmed = raw.trim();
  if (trimmed.isEmpty || trimmed.startsWith('-')) return 0;
  final digits = trimmed.replaceAll(_nonDigitAmountRegExp, '');
  if (digits.isEmpty) return 0;
  return int.tryParse(digits) ?? 0;
}

/// Formats a VND integer amount with dot thousand separators (e.g. "155.000 đ").
String formatVndAmount(int vnd) {
  if (vnd == 0) return '0 đ';
  final isNegative = vnd < 0;
  final digits = isNegative ? vnd.toString().substring(1) : vnd.toString();
  final buffer = StringBuffer();
  if (isNegative) buffer.write('-');
  for (var index = 0; index < digits.length; index++) {
    if (index > 0 && (digits.length - index) % 3 == 0) {
      buffer.write('.');
    }
    buffer.write(digits[index]);
  }
  buffer.write(' đ');
  return buffer.toString();
}

String _formatPaymentTime(int timestamp) {
  final date = DateTime.fromMillisecondsSinceEpoch(timestamp).toLocal();
  final day = date.day.toString().padLeft(2, '0');
  final month = date.month.toString().padLeft(2, '0');
  final hour = date.hour.toString().padLeft(2, '0');
  final minute = date.minute.toString().padLeft(2, '0');
  return '$day/$month/${date.year} $hour:$minute';
}

String _zaloStatusLabel(String status) {
  switch (status) {
    case 'share_opened':
      return 'Đã mở luồng chia sẻ Zalo';
    case 'awaiting_scan':
      return 'Đang chờ quét mã đơn';
    case 'draft_ready':
      return 'QR kèm số tiền đã sao chép; chờ gửi trong chat';
    case 'chat_opened':
      return 'Đã mở chat Zalo; chưa có QR đã xác nhận';
    case 'sent_confirmed':
      return 'Người dùng xác nhận đã bấm Gửi';
    default:
      return 'Chưa rõ trạng thái gửi';
  }
}

void _evictCachedReceiptImage(String path, {int? cacheWidth}) {
  final trimmed = path.trim();
  if (trimmed.isEmpty) return;
  final provider = FileImage(File(trimmed));
  PaintingBinding.instance.imageCache.evict(provider, includeLive: true);
  if (cacheWidth != null && cacheWidth > 0) {
    ResizeImage(provider, width: cacheWidth).evict();
  }
}

class PaymentReconciliationScreen extends StatefulWidget {
  const PaymentReconciliationScreen({super.key, this.embedded = false});

  final bool embedded;

  @override
  State<PaymentReconciliationScreen> createState() =>
      _PaymentReconciliationScreenState();
}

class _PaymentReconciliationScreenState
    extends State<PaymentReconciliationScreen>
    with SingleTickerProviderStateMixin, WidgetsBindingObserver {
  static const MethodChannel _channel = MethodChannel('call_log_manager');
  static const EventChannel _paymentEvents = EventChannel(
    'call_log_manager/payment_tracking_events',
  );

  List<_PaymentRecord> _records = [];
  final _searchController = TextEditingController();
  late TabController _tabController;
  String _channelFilter = 'all';
  StreamSubscription<dynamic>? _paymentEventsSubscription;
  final StreamController<void> _recordUpdatesController =
      StreamController<void>.broadcast();
  bool _pendingRecaptureRefresh = false;
  bool _isLoading = true;
  bool _backupBusy = false;
  bool _batchExportBusy = false;
  int _batchExportCount = 0;
  String? _error;

  bool get _hasActiveFilter =>
      _channelFilter != 'all' || _searchController.text.trim().isNotEmpty;

  ({
    List<_PaymentRecord> pending,
    List<_PaymentRecord> received,
    List<_PaymentRecord> exportableReceived,
    List<_PaymentRecord> done,
    int pendingTotal,
    int receivedTotal,
    int doneTotal,
    int receivedTodayTotal,
    int repliedPendingCount,
  }) _partitionFilteredRecords() {
    final query = _searchController.text.trim().toLowerCase();
    final now = DateTime.now();
    final todayStartMs = DateTime(
      now.year,
      now.month,
      now.day,
    ).millisecondsSinceEpoch;
    final tomorrowStartMs = DateTime(
      now.year,
      now.month,
      now.day + 1,
    ).millisecondsSinceEpoch;

    final pending = <_PaymentRecord>[];
    final received = <_PaymentRecord>[];
    final exportableReceived = <_PaymentRecord>[];
    final done = <_PaymentRecord>[];
    var pendingTotal = 0;
    var receivedTotal = 0;
    var doneTotal = 0;
    var receivedTodayTotal = 0;
    var repliedPendingCount = 0;

    for (final record in _records) {
      final isTrackable =
          record.channel == 'zalo' ||
          record.smsStatus == 'sent' ||
          record.smsStatus == 'simulated' ||
          record.smsStatus.isEmpty;
      if (!isTrackable) continue;
      if (_channelFilter != 'all' && record.channel != _channelFilter) {
        continue;
      }
      if (query.isNotEmpty) {
        final matches =
            record.phone.toLowerCase().contains(query) ||
            record.amount.toLowerCase().contains(query) ||
            record.orderCode.toLowerCase().contains(query) ||
            record.message.toLowerCase().contains(query) ||
            record.replyMessage.toLowerCase().contains(query);
        if (!matches) continue;
      }

      if (record.isPending) {
        pending.add(record);
        pendingTotal += record.amountValue;
        if (record.customerReplied) repliedPendingCount++;
      } else if (record.isReceived) {
        received.add(record);
        receivedTotal += record.amountValue;
        if (record.hasImage) {
          exportableReceived.add(record);
        }
        final effectiveTs = record.effectiveReceivedAt;
        if (effectiveTs >= todayStartMs && effectiveTs < tomorrowStartMs) {
          receivedTodayTotal += record.amountValue;
        }
      } else if (record.isDone) {
        done.add(record);
        doneTotal += record.amountValue;
        final effectiveTs = record.effectiveReceivedAt;
        if (effectiveTs >= todayStartMs && effectiveTs < tomorrowStartMs) {
          receivedTodayTotal += record.amountValue;
        }
      }
    }

    return (
      pending: pending,
      received: received,
      exportableReceived: exportableReceived,
      done: done,
      pendingTotal: pendingTotal,
      receivedTotal: receivedTotal,
      doneTotal: doneTotal,
      receivedTodayTotal: receivedTodayTotal,
      repliedPendingCount: repliedPendingCount,
    );
  }

  List<_PaymentRecord> get _allReceived =>
      _records.where((record) => record.isReceived).toList();

  List<_PaymentRecord> get _allDone =>
      _records.where((record) => record.isDone).toList();

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _tabController = TabController(length: 3, vsync: this);
    _loadRecords();
    _paymentEventsSubscription = _paymentEvents.receiveBroadcastStream().listen(
      (_) {
        _loadRecords(showLoading: false);
        if (!_recordUpdatesController.isClosed) {
          _recordUpdatesController.add(null);
        }
      },
      onError: (_) {},
    );
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _paymentEventsSubscription?.cancel();
    _recordUpdatesController.close();
    _searchController.dispose();
    _tabController.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && _pendingRecaptureRefresh) {
      _pendingRecaptureRefresh = false;
      _loadRecords(showLoading: false);
    }
  }

  Future<void> _loadRecords({bool showLoading = true}) async {
    if (showLoading) {
      setState(() {
        _isLoading = true;
        _error = null;
      });
    }

    try {
      final result = await _channel.invokeListMethod<dynamic>(
        'getPaymentTrackingRecords',
      );
      final records =
          (result ?? const <dynamic>[])
              .whereType<Map<dynamic, dynamic>>()
              .map((record) => _PaymentRecord.fromMap(record))
              .toList()
            ..sort((a, b) => b.sortTime.compareTo(a.sortTime));

      if (!mounted) return;
      final previousById = <String, _PaymentRecord>{
        for (final existing in _records) existing.id: existing,
      };
      final thumbCacheWidth =
          (48 * MediaQuery.of(context).devicePixelRatio).round();
      for (final updated in records) {
        final previous = previousById[updated.id];
        if (previous == null) continue;
        if (previous.imagePath != updated.imagePath ||
            previous.capturedAt != updated.capturedAt) {
          _evictCachedReceiptImage(
            previous.imagePath,
            cacheWidth: thumbCacheWidth,
          );
          if (updated.hasImage) {
            _evictCachedReceiptImage(
              updated.imagePath,
              cacheWidth: thumbCacheWidth,
            );
          }
        }
      }
      setState(() {
        _records = records;
        _isLoading = false;
        _error = null;
      });
    } catch (error) {
      if (!mounted) return;
      setState(() {
        _error = 'Không tải được danh sách: $error';
        _isLoading = false;
      });
    }
  }

  Future<void> _setReceived(_PaymentRecord record, bool received) async {
    try {
      await _channel.invokeMethod<bool>('setPaymentTrackingReceived', {
        'id': record.id,
        'received': received,
      });
      await _loadRecords(showLoading: false);
      if (!mounted) return;
      final messenger = ScaffoldMessenger.of(context);
      messenger.hideCurrentSnackBar();
      messenger.showSnackBar(
        SnackBar(
          content: Text(
            received
                ? 'Đã chuyển ${record.phone} sang Đã nhận.'
                : 'Đã chuyển ${record.phone} về Chờ chuyển.',
          ),
          duration: const Duration(seconds: 4),
          action: SnackBarAction(
            label: 'Hoàn tác',
            onPressed: () async {
              try {
                await _channel.invokeMethod<bool>(
                  'setPaymentTrackingReceived',
                  {'id': record.id, 'received': !received},
                );
                if (mounted) {
                  await _loadRecords(showLoading: false);
                }
              } catch (_) {}
            },
          ),
        ),
      );
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Không cập nhật được trạng thái: $error')),
      );
    }
  }

  Future<void> _setStatus(_PaymentRecord record, String status) async {
    try {
      await _channel.invokeMethod<bool>('setPaymentTrackingStatus', {
        'id': record.id,
        'status': status,
      });
      await _loadRecords(showLoading: false);
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Không cập nhật được trạng thái: $error')),
      );
    }
  }

  Future<void> _saveImageAndMarkDone(_PaymentRecord record) async {
    try {
      await _channel.invokeMethod<String>('savePaymentTrackingImage', {
        'id': record.id,
      });
      await _loadRecords(showLoading: false);
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(
          content: Text(
            '✅ Đã lưu ảnh POD vào Pictures/POD và chuyển sang danh sách Đã xong!',
          ),
          backgroundColor: Colors.green,
          duration: Duration(seconds: 2),
        ),
      );
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Không lưu được ảnh POD: $error')),
      );
    }
  }

  String _buildBatchExportSummaryMessage({
    required int requested,
    required int exported,
    required int markedDone,
    required int failed,
    required int missing,
    required bool markDone,
  }) {
    final parts = <String>[
      'Đã lưu $exported/$requested ảnh POD vào Pictures/POD',
    ];
    if (markDone && markedDone > 0) {
      parts.add('đã chuyển $markedDone đơn sang Đã xong');
    }
    final skipped = <String>[];
    if (missing > 0) skipped.add('$missing thiếu ảnh');
    if (failed > 0) skipped.add('$failed lỗi lưu');
    if (skipped.isNotEmpty) {
      parts.add('bỏ qua ${skipped.join(', ')}');
    }
    return '${parts.join(' · ')}.';
  }

  Future<void> _confirmAndBatchExportPods(
    List<_PaymentRecord> exportableRecords, {
    required int visibleReceivedCount,
  }) async {
    if (_batchExportBusy || exportableRecords.isEmpty) return;

    final count = exportableRecords.length;
    final totalExportable = _records
        .where((record) => record.isReceived && record.hasImage)
        .length;
    final withoutImageCount = visibleReceivedCount - count;
    final filterNotice = _hasActiveFilter
        ? '\n\n⚠️ Bạn đang bật bộ lọc: chỉ xử lý $count ảnh POD đang hiển thị '
              '(trong tổng $totalExportable đơn Đã nhận có ảnh).'
        : '';
    final missingImageNotice = withoutImageCount > 0
        ? ' ($withoutImageCount đơn chưa có ảnh sẽ được bỏ qua).'
        : '.';

    final markDone = await showDialog<bool>(
      context: context,
      builder: (dialogContext) {
        var autoMarkDone = true;
        return StatefulBuilder(
          builder: (context, setDialogState) => AlertDialog(
            title: const Text('Lưu hàng loạt ảnh POD?'),
            content: SingleChildScrollView(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    'Sẽ lưu $count ảnh POD vào thư mục Pictures/POD$missingImageNotice$filterNotice',
                  ),
                  const SizedBox(height: 12),
                  CheckboxListTile(
                    key: const ValueKey('batch_export_mark_done_checkbox'),
                    contentPadding: EdgeInsets.zero,
                    controlAffinity: ListTileControlAffinity.leading,
                    dense: true,
                    value: autoMarkDone,
                    onChanged: (value) {
                      setDialogState(() {
                        autoMarkDone = value ?? true;
                      });
                    },
                    title: const Text(
                      'Tự chuyển sang Đã xong sau khi lưu thành công',
                      style: TextStyle(fontSize: 13),
                    ),
                  ),
                ],
              ),
            ),
            actions: [
              TextButton(
                onPressed: () => Navigator.of(dialogContext).pop(),
                child: const Text('Hủy'),
              ),
              FilledButton(
                key: const ValueKey('batch_export_confirm_button'),
                onPressed: () => Navigator.of(dialogContext).pop(autoMarkDone),
                child: Text(
                  autoMarkDone
                      ? 'Lưu & Hoàn tất ($count)'
                      : 'Chỉ lưu ảnh ($count)',
                ),
              ),
            ],
          ),
        );
      },
    );

    if (markDone == null || !mounted) return;
    final ids = exportableRecords.map((record) => record.id).toList();
    if (ids.isEmpty) return;

    setState(() {
      _batchExportBusy = true;
      _batchExportCount = ids.length;
    });
    try {
      final rawSummary = await _channel.invokeMapMethod<String, dynamic>(
        'batchExportPaymentPods',
        {'ids': ids, 'markDone': markDone},
      );
      await _loadRecords(showLoading: false);
      if (!mounted) return;

      final requested =
          (rawSummary?['requested'] as num?)?.toInt() ?? ids.length;
      final exported = (rawSummary?['exported'] as num?)?.toInt() ?? 0;
      final markedDone = (rawSummary?['markedDone'] as num?)?.toInt() ?? 0;
      final failed = (rawSummary?['failed'] as num?)?.toInt() ?? 0;
      final missing = (rawSummary?['missing'] as num?)?.toInt() ?? 0;

      final message = _buildBatchExportSummaryMessage(
        requested: requested,
        exported: exported,
        markedDone: markedDone,
        failed: failed,
        missing: missing,
        markDone: markDone,
      );
      final hasIssues = failed > 0 || missing > 0 || exported == 0;
      final messenger = ScaffoldMessenger.of(context);
      messenger.hideCurrentSnackBar();
      messenger.showSnackBar(
        SnackBar(
          content: Text(message),
          backgroundColor: hasIssues
              ? (exported > 0 ? Colors.orange.shade800 : Colors.red.shade700)
              : Colors.green.shade700,
          duration: const Duration(seconds: 4),
        ),
      );
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text('Không lưu được hàng loạt ảnh POD: $error'),
          backgroundColor: Colors.red.shade700,
        ),
      );
    } finally {
      if (mounted) {
        setState(() {
          _batchExportBusy = false;
          _batchExportCount = 0;
        });
      }
    }
  }

  Future<void> _deleteRecord(_PaymentRecord record) async {
    final shouldDelete = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('Xóa khoản chuyển khoản?'),
        content: Text(
          '${record.orderCode.isEmpty ? 'Chưa có mã đơn' : 'Đơn ${record.orderCode}'}\n'
          '${record.phone} · ${_formatAmount(record.amountValue, fallback: record.amount)}',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(dialogContext).pop(false),
            child: const Text('Hủy'),
          ),
          FilledButton(
            style: FilledButton.styleFrom(backgroundColor: Colors.red),
            onPressed: () => Navigator.of(dialogContext).pop(true),
            child: const Text('Xóa'),
          ),
        ],
      ),
    );
    if (shouldDelete != true) return;

    try {
      final deleted = await _channel.invokeMethod<bool>(
        'deletePaymentTrackingRecord',
        {'id': record.id},
      );
      await _loadRecords(showLoading: false);
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            deleted == true
                ? 'Đã xóa khoản chuyển khoản.'
                : 'Khoản này không còn trong danh sách.',
          ),
        ),
      );
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Không xóa được khoản này: $error')),
      );
    }
  }

  Future<void> _copyOrderCode(String orderCode) async {
    final code = orderCode.trim();
    if (code.isEmpty) return;

    await Clipboard.setData(ClipboardData(text: code));
    if (!mounted) return;
    ScaffoldMessenger.of(
      context,
    ).showSnackBar(const SnackBar(content: Text('Đã sao chép mã vận đơn.')));
  }

  Future<void> _showRecordDetails(_PaymentRecord record) async {
    await Navigator.of(context).push<void>(
      MaterialPageRoute<void>(
        builder: (_) => _PaymentRecordDetailsScreen(
          record: record,
          channel: _channel,
          amountText: _formatAmount(
            record.amountValue,
            fallback: record.amount,
          ),
          updatesStream: _recordUpdatesController.stream,
        ),
      ),
    );
    await _loadRecords(showLoading: false);
  }

  Future<void> _recapturePod(_PaymentRecord record) async {
    try {
      _pendingRecaptureRefresh = true;
      final launched = await _channel.invokeMethod<bool>(
        'recapturePaymentOrder',
        {'id': record.id},
      );
      if (launched == true) {
        await _loadRecords(showLoading: false);
      } else {
        _pendingRecaptureRefresh = false;
        if (!mounted) return;
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(
            content: Text('Không tìm thấy khoản chuyển khoản để chụp lại POD.'),
          ),
        );
      }
    } catch (error) {
      _pendingRecaptureRefresh = false;
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Không mở được camera chụp lại POD: $error')),
      );
    }
  }

  Future<void> _openConversation(_PaymentRecord record) async {
    try {
      await _channel.invokeMethod<bool>(
        record.channel == 'zalo' ? 'openZaloConversation' : 'openSmsConversation',
        {'phone': record.phone},
      );
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Không mở được hội thoại: $error')),
      );
    }
  }

  Future<void> _clearDoneRecords(int visibleCount) async {
    final totalCount = _allDone.length;
    if (totalCount == 0) return;
    final filterNotice = _hasActiveFilter
        ? '\n\n⚠️ Bạn đang bật bộ lọc (đang hiển thị $visibleCount/$totalCount khoản). '
              'Thao tác này sẽ xóa TẤT CẢ $totalCount khoản Đã xong trên mọi kênh!'
        : '';
    final shouldClear = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('Xóa các khoản Đã xong?'),
        content: Text(
          'Sẽ xóa toàn bộ $totalCount khoản Đã xong và ảnh lưu kèm. '
          'Các khoản đang chờ và đã nhận sẽ được giữ lại.$filterNotice',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(dialogContext).pop(false),
            child: const Text('Hủy'),
          ),
          FilledButton(
            onPressed: () => Navigator.of(dialogContext).pop(true),
            style: FilledButton.styleFrom(backgroundColor: Colors.red),
            child: Text('Xóa tất cả ($totalCount)'),
          ),
        ],
      ),
    );
    if (shouldClear != true) return;

    try {
      final removed = await _channel.invokeMethod<int>(
        'clearDonePaymentRecords',
      );
      await _loadRecords(showLoading: false);
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Đã xóa ${removed ?? 0} khoản Đã xong.')),
      );
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Không xóa được danh sách: $error')),
      );
    }
  }

  Future<void> _clearReceivedRecords(int visibleCount) async {
    final totalCount = _allReceived.length;
    if (totalCount == 0) return;
    final filterNotice = _hasActiveFilter
        ? '\n\n⚠️ Bạn đang bật bộ lọc (đang hiển thị $visibleCount/$totalCount khoản). '
              'Thao tác này sẽ xóa TẤT CẢ $totalCount khoản Đã nhận trên mọi kênh!'
        : '';
    final shouldClear = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('Xóa các khoản Đã nhận?'),
        content: Text(
          'Sẽ xóa toàn bộ $totalCount khoản Đã nhận và ảnh lưu kèm. '
          'Các khoản đang chờ sẽ được giữ lại.$filterNotice',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(dialogContext).pop(false),
            child: const Text('Hủy'),
          ),
          FilledButton(
            onPressed: () => Navigator.of(dialogContext).pop(true),
            style: FilledButton.styleFrom(backgroundColor: Colors.red),
            child: Text('Xóa tất cả ($totalCount)'),
          ),
        ],
      ),
    );
    if (shouldClear != true) return;

    try {
      final removed = await _channel.invokeMethod<int>(
        'clearReceivedPaymentRecords',
      );
      await _loadRecords(showLoading: false);
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Đã xóa ${removed ?? 0} khoản Đã nhận.')),
      );
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Không xóa được danh sách: $error')),
      );
    }
  }

  Future<void> _handleBackup(bool importing) async {
    if (_backupBusy) return;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: Text(importing ? 'Khôi phục lịch sử đối soát?' : 'Xuất bản sao đối soát?'),
        content: Text(importing
            ? 'Chỉ thêm các khoản chưa có trong app; không ghi đè dữ liệu hiện tại. Chọn bản sao do app này tạo.'
            : 'Bản sao chứa số điện thoại, nội dung và ảnh đối soát, không được mã hóa. Hãy lưu ở nơi riêng tư.'),
        actions: [
          TextButton(onPressed: () => Navigator.of(dialogContext).pop(false), child: const Text('Hủy')),
          FilledButton(
            onPressed: () => Navigator.of(dialogContext).pop(true),
            child: Text(importing ? 'Chọn bản sao' : 'Chọn nơi lưu'),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    setState(() => _backupBusy = true);
    try {
      final summary = await _channel.invokeMapMethod<String, dynamic>(
        importing ? 'importPaymentBackup' : 'exportPaymentBackup',
      );
      if (summary == null) return;
      if (importing) await _loadRecords(showLoading: false);
      if (!mounted) return;
      final count = summary['records'] as int? ?? 0;
      final extra = importing
          ? ' · bỏ qua ${summary['skipped'] ?? 0} khoản đã có'
          : ' · ${summary['images'] ?? 0} ảnh${(summary['missingImages'] as int? ?? 0) > 0 ? ' · thiếu ${summary['missingImages']} ảnh cũ' : ''}';
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(
        content: Text(importing ? 'Đã khôi phục $count khoản$extra.' : 'Đã sao lưu $count khoản$extra.'),
      ));
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(
        content: Text(importing ? 'Không khôi phục được: $error' : 'Không sao lưu được: $error'),
      ));
    } finally {
      if (mounted) setState(() => _backupBusy = false);
    }
  }

  String _formatTime(int timestamp) {
    return _formatPaymentTime(timestamp);
  }

  Widget _buildGuideBanner() {
    return const TabGuideBanner(
      title: 'Hướng dẫn cài đặt & đối soát chuyển khoản',
      accentColor: Colors.teal,
      margin: EdgeInsets.fromLTRB(16, 4, 16, 6),
      maxExpandedHeight: 185,
      sections: [
        TabGuideSection(
          heading: '1. Cài đặt để đơn tự vào Đối soát',
          steps: [
            'Mở tab Nhắn tin QR để lưu mẫu SMS chuyển khoản, cấu hình Tài khoản QR tĩnh Zalo và bật Quyền gửi/nhận SMS.',
            'Khi bật Quyền nhận SMS, tin nhắn khách phản hồi từ số đang có đơn chờ sẽ tự đánh dấu "Khách đã phản hồi" và nổi bật thẻ đơn.',
            'Mỗi lần bấm SMS hoặc Z (Zalo) từ Bong bóng trôi nổi kèm số tiền, đơn sẽ tự ghi vào mục Chờ chuyển.',
          ],
        ),
        TabGuideSection(
          heading: '2. Quy trình 3 bước khớp tiền & chốt đơn',
          steps: [
            'Chờ chuyển: Lọc theo SMS / Zalo hoặc tìm bằng SĐT, 4 số cuối, mã đơn, số tiền. Khi ngân hàng báo có tiền về, tích ô vuông bên phải để chuyển sang Đã nhận.',
            'Đã nhận: Bấm biểu tượng Tải xuống trên đơn có ảnh để lưu POD về máy rồi tự động sang Đã xong, hoặc bấm dấu tích tròn xanh để hoàn tất ngay.',
            'Đã xong: Lưu để đối chiếu cuối ca và tự ẩn khỏi popup nút "₫" trên bong bóng nổi cho gọn; có thể hoàn tác hoặc Xóa sạch.',
          ],
        ),
        TabGuideSection(
          heading: '3. Mẹo thao tác & Sao lưu',
          steps: [
            'Chạm Mã đơn để sao chép nhanh; chạm "4 số cuối · mở SMS / Zalo" để mở thẳng đoạn chat với khách; chạm thẻ để xem/chụp bổ sung ảnh POD.',
            'Bấm menu ba chấm (⋮) phía trên để Xuất bản sao đối soát (kèm ảnh POD) hoặc Khôi phục khi đổi thiết bị.',
          ],
        ),
      ],
      highlightNote:
          'Ứng dụng không tự đánh dấu "Đã nhận tiền" — bạn chủ động kiểm tra biến động số dư rồi mới tick xác nhận để tránh nhầm đơn.',
    );
  }

  List<Widget> _buildActionControls(BuildContext context) {
    return [
      PopupMenuButton<String>(
        enabled: !_backupBusy,
        tooltip: 'Tùy chọn mở rộng',
        icon: const Icon(Icons.more_vert),
        onSelected: (action) {
          if (action == 'export') {
            _handleBackup(false);
          } else if (action == 'import') {
            _handleBackup(true);
          }
        },
        itemBuilder: (_) => const [
          PopupMenuItem(value: 'export', child: Text('Xuất bản sao đối soát')),
          PopupMenuItem(value: 'import', child: Text('Khôi phục từ bản sao')),
        ],
      ),
      IconButton(
        onPressed: () => Navigator.of(context).push<bool>(
          MaterialPageRoute<bool>(
            builder: (_) => const PaymentAccountSettingsScreen(),
          ),
        ),
        tooltip: 'Cấu hình tài khoản QR Zalo',
        icon: const Icon(Icons.account_balance_outlined),
      ),
      IconButton(
        onPressed: _loadRecords,
        tooltip: 'Làm mới',
        icon: const Icon(Icons.refresh),
      ),
    ];
  }

  Widget _buildEmbeddedToolbar(BuildContext context) {
    return Container(
      padding: const EdgeInsets.fromLTRB(16, 6, 4, 2),
      decoration: BoxDecoration(
        color: Colors.grey.shade50,
        border: Border(bottom: BorderSide(color: Colors.grey.shade200)),
      ),
      child: Row(
        children: [
          Icon(Icons.receipt_long_outlined, size: 18, color: Colors.blue[700]),
          const SizedBox(width: 8),
          const Expanded(
            child: Text(
              'Đối soát chuyển khoản',
              style: TextStyle(fontSize: 14.5, fontWeight: FontWeight.bold),
            ),
          ),
          ..._buildActionControls(context),
        ],
      ),
    );
  }

  Widget _buildChannelFilterRow() {
    return SingleChildScrollView(
      scrollDirection: Axis.horizontal,
      child: Row(
        children: [
          ChoiceChip(
            visualDensity: VisualDensity.compact,
            label: const Text('Tất cả kênh', style: TextStyle(fontSize: 12)),
            selected: _channelFilter == 'all',
            onSelected: (_) => setState(() => _channelFilter = 'all'),
          ),
          const SizedBox(width: 6),
          ChoiceChip(
            visualDensity: VisualDensity.compact,
            avatar: const Icon(Icons.sms_outlined, size: 14),
            label: const Text('SMS', style: TextStyle(fontSize: 12)),
            selected: _channelFilter == 'sms',
            onSelected: (_) => setState(() => _channelFilter = 'sms'),
          ),
          const SizedBox(width: 6),
          ChoiceChip(
            visualDensity: VisualDensity.compact,
            avatar: const Icon(Icons.chat_bubble_outline, size: 14),
            label: const Text('Zalo', style: TextStyle(fontSize: 12)),
            selected: _channelFilter == 'zalo',
            onSelected: (_) => setState(() => _channelFilter = 'zalo'),
          ),
        ],
      ),
    );
  }

  Widget _buildSearchField() {
    return TextField(
      key: const ValueKey('payment_search_field'),
      controller: _searchController,
      decoration: InputDecoration(
        prefixIcon: const Icon(Icons.search, size: 20),
        hintText: 'Tìm SĐT, mã đơn, số tiền, nội dung',
        isDense: true,
        contentPadding: const EdgeInsets.symmetric(
          horizontal: 10,
          vertical: 8,
        ),
        suffixIcon: _searchController.text.isEmpty
            ? null
            : IconButton(
                iconSize: 18,
                onPressed: () => setState(_searchController.clear),
                icon: const Icon(Icons.clear),
              ),
        border: const OutlineInputBorder(),
      ),
      onChanged: (_) => setState(() {}),
    );
  }

  @override
  Widget build(BuildContext context) {
    final partitioned = _partitionFilteredRecords();
    final pendingRecords = partitioned.pending;
    final receivedRecords = partitioned.received;
    final exportableReceived = partitioned.exportableReceived;
    final doneRecords = partitioned.done;

    if (_isLoading || _error != null) {
      final statusBody = _isLoading
          ? const Center(child: CircularProgressIndicator())
          : Center(
              child: Padding(
                padding: const EdgeInsets.all(24),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(_error!, textAlign: TextAlign.center),
                    const SizedBox(height: 12),
                    ElevatedButton(
                      onPressed: _loadRecords,
                      child: const Text('Thử lại'),
                    ),
                  ],
                ),
              ),
            );
      if (widget.embedded) {
        return Column(
          children: [
            _buildEmbeddedToolbar(context),
            Expanded(child: statusBody),
          ],
        );
      }
      return Scaffold(
        appBar: AppBar(
          title: const Text('Đối soát chuyển khoản'),
          actions: _buildActionControls(context),
        ),
        body: statusBody,
      );
    }

    final mainBody = RefreshIndicator(
      onRefresh: _loadRecords,
      notificationPredicate: (notification) =>
          notification.metrics.axis == Axis.vertical &&
          (notification.depth == 0 || notification.depth == 2),
      child: NestedScrollView(
        headerSliverBuilder: (context, innerBoxIsScrolled) => [
          if (widget.embedded)
            SliverToBoxAdapter(child: _buildEmbeddedToolbar(context)),
          SliverToBoxAdapter(child: _buildGuideBanner()),
          SliverToBoxAdapter(
            child: Padding(
              padding: const EdgeInsets.fromLTRB(16, 4, 16, 4),
              child: _buildSummaryCard(
                pendingCount: pendingRecords.length,
                receivedCount: receivedRecords.length,
                doneCount: doneRecords.length,
                pendingTotal: partitioned.pendingTotal,
                receivedTotal: partitioned.receivedTotal,
                doneTotal: partitioned.doneTotal,
                receivedTodayTotal: partitioned.receivedTodayTotal,
                repliedPendingCount: partitioned.repliedPendingCount,
              ),
            ),
          ),
          SliverToBoxAdapter(
            child: Padding(
              padding: const EdgeInsets.fromLTRB(16, 2, 16, 4),
              child: _buildChannelFilterRow(),
            ),
          ),
          SliverOverlapAbsorber(
            handle: NestedScrollView.sliverOverlapAbsorberHandleFor(context),
            sliver: SliverPersistentHeader(
              pinned: true,
              delegate: PinnedSliverHeaderDelegate(
                height: 100,
                child: Material(
                  color: Theme.of(context).colorScheme.surface,
                  elevation: innerBoxIsScrolled ? 2 : 1,
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Padding(
                        padding: const EdgeInsets.fromLTRB(16, 4, 16, 4),
                        child: SizedBox(height: 44, child: _buildSearchField()),
                      ),
                      SizedBox(
                        height: 48,
                        child: TabBar(
                          controller: _tabController,
                          labelColor: Theme.of(context).colorScheme.primary,
                          unselectedLabelColor: Colors.grey.shade600,
                          indicatorColor: Theme.of(context).colorScheme.primary,
                          indicatorWeight: 3,
                          labelPadding: const EdgeInsets.symmetric(
                            horizontal: 4,
                          ),
                          tabs: [
                            _buildStatusTab(
                              'Chờ chuyển',
                              pendingRecords.length,
                              Colors.orange.shade800,
                            ),
                            _buildStatusTab(
                              'Đã nhận',
                              receivedRecords.length,
                              Colors.blue.shade700,
                            ),
                            _buildStatusTab(
                              'Đã xong',
                              doneRecords.length,
                              Colors.green.shade700,
                            ),
                          ],
                        ),
                      ),
                    ],
                  ),
                ),
              ),
            ),
          ),
        ],
        body: TabBarView(
          controller: _tabController,
          children: [
            _buildPendingTab(pendingRecords),
            _buildReceivedTab(receivedRecords, exportableReceived),
            _buildDoneTab(doneRecords),
          ],
        ),
      ),
    );

    if (widget.embedded) {
      return mainBody;
    }

    return Scaffold(
      appBar: AppBar(
        title: const Text('Đối soát chuyển khoản'),
        actions: _buildActionControls(context),
      ),
      body: mainBody,
    );
  }

  Widget _buildStatusTab(String label, int count, Color badgeColor) {
    return Tab(
      height: 42,
      child: FittedBox(
        fit: BoxFit.scaleDown,
        child: Row(
          mainAxisAlignment: MainAxisAlignment.center,
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(
              label,
              maxLines: 1,
              style: const TextStyle(
                fontSize: 13,
                fontWeight: FontWeight.w600,
              ),
            ),
            if (count > 0) ...[
              const SizedBox(width: 4),
              _buildBadge(count, badgeColor),
            ],
          ],
        ),
      ),
    );
  }

  Widget _buildBadge(int count, Color color) {
    if (count <= 0) return const SizedBox.shrink();
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 1),
      decoration: BoxDecoration(
        color: color,
        borderRadius: BorderRadius.circular(10),
      ),
      child: Text(
        count > 99 ? '99+' : '$count',
        style: const TextStyle(
          color: Colors.white,
          fontSize: 10,
          fontWeight: FontWeight.bold,
        ),
      ),
    );
  }

  Widget _buildSummaryCard({
    required int pendingCount,
    required int receivedCount,
    required int doneCount,
    required int pendingTotal,
    required int receivedTotal,
    required int doneTotal,
    required int receivedTodayTotal,
    required int repliedPendingCount,
  }) {
    return Container(
      padding: const EdgeInsets.symmetric(vertical: 6, horizontal: 10),
      decoration: BoxDecoration(
        color: Colors.grey.shade100,
        borderRadius: BorderRadius.circular(10),
        border: Border.all(color: Colors.grey.shade300),
      ),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Row(
            children: [
              Expanded(
                child: _buildSummaryItem(
                  label: 'Chờ chuyển',
                  count: pendingCount,
                  total: pendingTotal,
                  color: Colors.orange.shade800,
                  onTap: () => _tabController.animateTo(0),
                ),
              ),
              Container(width: 1, height: 32, color: Colors.grey.shade300),
              Expanded(
                child: _buildSummaryItem(
                  label: 'Đã nhận',
                  count: receivedCount,
                  total: receivedTotal,
                  color: Colors.blue.shade700,
                  onTap: () => _tabController.animateTo(1),
                ),
              ),
              Container(width: 1, height: 32, color: Colors.grey.shade300),
              Expanded(
                child: _buildSummaryItem(
                  label: 'Đã xong',
                  count: doneCount,
                  total: doneTotal,
                  color: Colors.green.shade700,
                  onTap: () => _tabController.animateTo(2),
                ),
              ),
            ],
          ),
          const SizedBox(height: 4),
          Divider(height: 1, color: Colors.grey.shade300),
          const SizedBox(height: 4),
          Row(
            children: [
              Expanded(
                child: FittedBox(
                  fit: BoxFit.scaleDown,
                  alignment: Alignment.centerLeft,
                  child: Text(
                    'Chờ nhận: $pendingCount đơn · ${formatVndAmount(pendingTotal)}',
                    key: const ValueKey('live_pending_money_summary'),
                    maxLines: 1,
                    style: TextStyle(
                      fontSize: 11.5,
                      fontWeight: FontWeight.w600,
                      color: Colors.orange.shade900,
                    ),
                  ),
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: FittedBox(
                  fit: BoxFit.scaleDown,
                  alignment: Alignment.centerRight,
                  child: Text(
                    'Đã nhận hôm nay: ${formatVndAmount(receivedTodayTotal)}',
                    key: const ValueKey('live_received_today_money_summary'),
                    maxLines: 1,
                    style: TextStyle(
                      fontSize: 11.5,
                      fontWeight: FontWeight.w600,
                      color: Colors.green.shade800,
                    ),
                  ),
                ),
              ),
            ],
          ),
          if (repliedPendingCount > 0) ...[
            const SizedBox(height: 6),
            InkWell(
              onTap: () => _tabController.animateTo(0),
              child: Row(
                mainAxisAlignment: MainAxisAlignment.center,
                children: [
                  Icon(Icons.mark_chat_read, size: 14, color: Colors.blue.shade700),
                  const SizedBox(width: 4),
                  Flexible(
                    child: Text(
                      'Có $repliedPendingCount khách vừa phản hồi tin nhắn',
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontSize: 12,
                        color: Colors.blue.shade900,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ],
        ],
      ),
    );
  }

  Widget _buildSummaryItem({
    required String label,
    required int count,
    required int total,
    required Color color,
    required VoidCallback onTap,
  }) {
    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(6),
      child: Padding(
        padding: const EdgeInsets.symmetric(vertical: 2, horizontal: 2),
        child: Column(
          children: [
            FittedBox(
              fit: BoxFit.scaleDown,
              child: Row(
                mainAxisAlignment: MainAxisAlignment.center,
                mainAxisSize: MainAxisSize.min,
                children: [
                  Text(
                    label,
                    maxLines: 1,
                    style: TextStyle(
                      fontSize: 11,
                      fontWeight: FontWeight.w600,
                      color: Colors.grey.shade700,
                    ),
                  ),
                  const SizedBox(width: 3),
                  Container(
                    padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 0.5),
                    decoration: BoxDecoration(
                      color: color,
                      borderRadius: BorderRadius.circular(8),
                    ),
                    child: Text(
                      '$count',
                      style: const TextStyle(
                        fontSize: 9,
                        fontWeight: FontWeight.bold,
                        color: Colors.white,
                      ),
                    ),
                  ),
                ],
              ),
            ),
            const SizedBox(height: 2),
            Text(
              _formatAmount(total),
              style: TextStyle(
                fontSize: 12,
                fontWeight: FontWeight.bold,
                color: color,
              ),
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildPendingTab(List<_PaymentRecord> records) {
    return Builder(
      builder: (context) => CustomScrollView(
        key: const PageStorageKey<String>('payment_tab_pending'),
        physics: const AlwaysScrollableScrollPhysics(),
        slivers: [
          SliverOverlapInjector(
            handle: NestedScrollView.sliverOverlapAbsorberHandleFor(context),
          ),
          if (records.isEmpty)
            SliverPadding(
              padding: const EdgeInsets.all(24),
              sliver: SliverToBoxAdapter(
                child: _buildEmptyState('Không có khoản nào đang chờ chuyển.'),
              ),
            )
          else
            SliverPadding(
              padding: const EdgeInsets.fromLTRB(16, 10, 16, 24),
              sliver: SliverList(
                delegate: SliverChildBuilderDelegate(
                  (context, index) =>
                      _buildRecordCard(records[index], status: 'pending'),
                  childCount: records.length,
                ),
              ),
            ),
        ],
      ),
    );
  }

  Widget _buildReceivedTab(
    List<_PaymentRecord> records,
    List<_PaymentRecord> exportableReceived,
  ) {
    final showBatchExportButton =
        exportableReceived.isNotEmpty || _batchExportBusy;
    final activeExportCount = _batchExportBusy && _batchExportCount > 0
        ? _batchExportCount
        : exportableReceived.length;

    return Builder(
      builder: (context) => CustomScrollView(
        key: const PageStorageKey<String>('payment_tab_received'),
        physics: const AlwaysScrollableScrollPhysics(),
        slivers: [
          SliverOverlapInjector(
            handle: NestedScrollView.sliverOverlapAbsorberHandleFor(context),
          ),
          if (records.isEmpty && !_batchExportBusy)
            SliverPadding(
              padding: const EdgeInsets.all(24),
              sliver: SliverToBoxAdapter(
                child: _buildEmptyState(
                  'Chưa có khoản đã nhận nào cần xử lý POD.',
                ),
              ),
            )
          else ...[
            SliverPadding(
              padding: const EdgeInsets.fromLTRB(16, 8, 16, 0),
              sliver: SliverToBoxAdapter(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    if (showBatchExportButton)
                      Padding(
                        padding: const EdgeInsets.only(bottom: 8),
                        child: SizedBox(
                          width: double.infinity,
                          child: FilledButton.icon(
                            key: const ValueKey('batch_export_pods_button'),
                            onPressed: _batchExportBusy
                                ? null
                                : () => _confirmAndBatchExportPods(
                                      exportableReceived,
                                      visibleReceivedCount: records.length,
                                    ),
                            icon: _batchExportBusy
                                ? const SizedBox(
                                    width: 16,
                                    height: 16,
                                    child: CircularProgressIndicator(
                                      strokeWidth: 2,
                                    ),
                                  )
                                : const Icon(
                                    Icons.download_for_offline_outlined,
                                    size: 18,
                                  ),
                            label: Text(
                              _batchExportBusy
                                  ? 'Đang lưu $activeExportCount ảnh POD...'
                                  : 'Lưu tất cả POD & Hoàn tất ($activeExportCount)',
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                            ),
                          ),
                        ),
                      ),
                    if (records.isNotEmpty)
                      Container(
                        margin: const EdgeInsets.only(bottom: 8),
                        padding: const EdgeInsets.symmetric(
                          horizontal: 12,
                          vertical: 8,
                        ),
                        decoration: BoxDecoration(
                          color: Colors.blue.shade50,
                          borderRadius: BorderRadius.circular(8),
                          border: Border.all(color: Colors.blue.shade100),
                        ),
                        child: Row(
                          children: [
                            Icon(
                              Icons.info_outline,
                              size: 16,
                              color: Colors.blue.shade800,
                            ),
                            const SizedBox(width: 8),
                            Expanded(
                              child: Text(
                                'Bấm biểu tượng tải xuống để lưu POD và chuyển đơn sang "Đã xong".',
                                style: TextStyle(
                                  fontSize: 12,
                                  color: Colors.blue.shade900,
                                  fontWeight: FontWeight.w500,
                                ),
                              ),
                            ),
                            const SizedBox(width: 6),
                            TextButton.icon(
                              style: TextButton.styleFrom(
                                foregroundColor: Colors.red.shade700,
                                padding: const EdgeInsets.symmetric(
                                  horizontal: 8,
                                  vertical: 4,
                                ),
                                visualDensity: VisualDensity.compact,
                              ),
                              onPressed: () =>
                                  _clearReceivedRecords(records.length),
                              icon: const Icon(Icons.delete_sweep, size: 16),
                              label: const Text(
                                'Xóa sạch',
                                style: TextStyle(
                                  fontSize: 11,
                                  fontWeight: FontWeight.bold,
                                ),
                              ),
                            ),
                          ],
                        ),
                      ),
                  ],
                ),
              ),
            ),
            if (records.isNotEmpty)
              SliverPadding(
                padding: const EdgeInsets.fromLTRB(16, 0, 16, 24),
                sliver: SliverList(
                  delegate: SliverChildBuilderDelegate(
                    (context, index) =>
                        _buildRecordCard(records[index], status: 'received'),
                    childCount: records.length,
                  ),
                ),
              ),
          ],
        ],
      ),
    );
  }

  Widget _buildDoneTab(List<_PaymentRecord> records) {
    return Builder(
      builder: (context) => CustomScrollView(
        key: const PageStorageKey<String>('payment_tab_done'),
        physics: const AlwaysScrollableScrollPhysics(),
        slivers: [
          SliverOverlapInjector(
            handle: NestedScrollView.sliverOverlapAbsorberHandleFor(context),
          ),
          if (records.isEmpty)
            SliverPadding(
              padding: const EdgeInsets.all(24),
              sliver: SliverToBoxAdapter(
                child: _buildEmptyState('Chưa có đơn hàng nào hoàn tất.'),
              ),
            )
          else ...[
            SliverPadding(
              padding: const EdgeInsets.fromLTRB(16, 8, 16, 0),
              sliver: SliverToBoxAdapter(
                child: Container(
                  margin: const EdgeInsets.only(bottom: 8),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 12,
                    vertical: 8,
                  ),
                  decoration: BoxDecoration(
                    color: Colors.green.shade50,
                    borderRadius: BorderRadius.circular(8),
                    border: Border.all(color: Colors.green.shade200),
                  ),
                  child: Row(
                    children: [
                      Icon(
                        Icons.check_circle_outline,
                        size: 16,
                        color: Colors.green.shade800,
                      ),
                      const SizedBox(width: 8),
                      Expanded(
                        child: Text(
                          'Đã hoàn tất & tải POD. Các đơn này chỉ lưu trong app để đối soát, không hiện trên popup nổi.',
                          style: TextStyle(
                            fontSize: 12,
                            color: Colors.green.shade900,
                            fontWeight: FontWeight.w500,
                          ),
                        ),
                      ),
                      const SizedBox(width: 6),
                      TextButton.icon(
                        style: TextButton.styleFrom(
                          foregroundColor: Colors.red.shade700,
                          padding: const EdgeInsets.symmetric(
                            horizontal: 8,
                            vertical: 4,
                          ),
                          visualDensity: VisualDensity.compact,
                        ),
                        onPressed: () => _clearDoneRecords(records.length),
                        icon: const Icon(Icons.delete_sweep, size: 16),
                        label: const Text(
                          'Xóa sạch',
                          style: TextStyle(
                            fontSize: 11,
                            fontWeight: FontWeight.bold,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              ),
            ),
            SliverPadding(
              padding: const EdgeInsets.fromLTRB(16, 0, 16, 24),
              sliver: SliverList(
                delegate: SliverChildBuilderDelegate(
                  (context, index) =>
                      _buildRecordCard(records[index], status: 'done'),
                  childCount: records.length,
                ),
              ),
            ),
          ],
        ],
      ),
    );
  }

  Widget _buildEmptyState(String message) {
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(20),
        child: Center(
          child: Text(message, style: TextStyle(color: Colors.grey.shade700)),
        ),
      ),
    );
  }

  Widget _buildRecordCard(_PaymentRecord record, {required String status}) {
    final phoneDigits = record.phone.replaceAll(
      _PaymentRecord._nonDigitRegExp,
      '',
    );
    final lastFour = phoneDigits.length <= 4
        ? phoneDigits
        : phoneDigits.substring(phoneDigits.length - 4);
    final leading = record.hasImage
        ? ClipRRect(
            borderRadius: BorderRadius.circular(8),
            child: Image.file(
              File(record.imagePath),
              key: ValueKey('${record.imagePath}_${record.capturedAt}'),
              width: 48,
              height: 48,
              cacheWidth: (48 * MediaQuery.of(context).devicePixelRatio)
                  .round(),
              fit: BoxFit.cover,
              errorBuilder: (_, __, ___) => _recordIcon(status, record.channel),
            ),
          )
        : _recordIcon(status, record.channel);
    return Card(
      margin: const EdgeInsets.only(bottom: 8),
      color: status == 'done'
          ? Colors.green.shade50.withValues(alpha: 0.4)
          : (record.channel == 'zalo'
              ? Colors.blue.shade50
              : record.smsStatus == 'simulated'
                  ? Colors.deepOrange.shade50
                  : (record.customerReplied ? Colors.lightBlue.shade50 : null)),
      child: ListTile(
        contentPadding: const EdgeInsets.symmetric(horizontal: 10, vertical: 2),
        horizontalTitleGap: 10,
        onTap: () => _showRecordDetails(record),
        leading: leading,
        title: Row(
          children: [
            Expanded(
              child: Text(
                record.phone,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: const TextStyle(fontWeight: FontWeight.w600),
              ),
            ),
            if (status == 'done')
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                decoration: BoxDecoration(
                  color: Colors.green.shade100,
                  borderRadius: BorderRadius.circular(4),
                ),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Icon(Icons.check, size: 14, color: Colors.green.shade800),
                    const SizedBox(width: 2),
                    Text(
                      'Đã xong',
                      style: TextStyle(
                        fontSize: 11,
                        color: Colors.green.shade900,
                        fontWeight: FontWeight.bold,
                      ),
                    ),
                  ],
                ),
              )
            else if (record.customerReplied)
              Icon(
                Icons.mark_chat_read_outlined,
                size: 19,
                color: Colors.blue.shade800,
              ),
          ],
        ),
        subtitle: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              '${record.channel == 'zalo' ? 'Zalo · ' : (record.smsStatus == 'simulated' ? 'SMS ảo · ' : 'SMS · ')}'
              '${_formatAmount(record.amountValue, fallback: record.amount)} · ${_formatTime(record.sortTime)}',
            ),
            if (record.channel == 'zalo')
              Text(_zaloStatusLabel(record.deliveryStatus)),
            const SizedBox(height: 2),
            Wrap(
              crossAxisAlignment: WrapCrossAlignment.center,
              spacing: 8,
              children: [
                if (record.orderCode.isEmpty)
                  const Text('Chưa quét mã đơn')
                else
                  InkWell(
                    onTap: () => _copyOrderCode(record.orderCode),
                    borderRadius: BorderRadius.circular(4),
                    child: Padding(
                      padding: const EdgeInsets.symmetric(vertical: 2),
                      child: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Flexible(
                            child: Text(
                              'Mã đơn: ${record.orderCode}',
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: TextStyle(
                                color: Theme.of(context).colorScheme.primary,
                                fontWeight: FontWeight.w600,
                                decoration: TextDecoration.underline,
                              ),
                            ),
                          ),
                          const SizedBox(width: 4),
                          Icon(
                            Icons.copy_outlined,
                            size: 14,
                            color: Theme.of(context).colorScheme.primary,
                          ),
                        ],
                      ),
                    ),
                  ),
                InkWell(
                  onTap: () => _openConversation(record),
                  borderRadius: BorderRadius.circular(4),
                  child: Padding(
                    padding: const EdgeInsets.symmetric(vertical: 3),
                    child: Text(
                      '4 số cuối: ${lastFour.isEmpty ? '----' : lastFour} · ${record.channel == 'zalo' ? 'mở Zalo' : 'mở SMS'}',
                      style: TextStyle(
                        color: Theme.of(context).colorScheme.primary,
                      ),
                    ),
                  ),
                ),
              ],
            ),
            if (record.customerReplied)
              Text(
                '✉ Khách đã phản hồi · ${_formatTime(record.replyReceivedAt)}',
              ),
            if (record.customerReplied && record.replyMessage.isNotEmpty)
              Text(
                'Khách: ${record.replyMessage}',
                maxLines: 2,
                overflow: TextOverflow.ellipsis,
              ),
          ],
        ),
        trailing: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            if (status == 'pending')
              Checkbox(
                visualDensity: VisualDensity.compact,
                value: false,
                onChanged: (value) => _setReceived(record, value ?? false),
              ),
            if (status == 'received') ...[
              if (record.imagePath.isNotEmpty)
                IconButton(
                  visualDensity: VisualDensity.compact,
                  constraints: const BoxConstraints(minWidth: 36, minHeight: 36),
                  padding: EdgeInsets.zero,
                  tooltip: 'Tải ảnh POD & Chuyển sang Đã xong',
                  icon: const Icon(
                    Icons.download_for_offline,
                    color: Colors.blue,
                    size: 22,
                  ),
                  onPressed: () => _saveImageAndMarkDone(record),
                ),
              IconButton(
                visualDensity: VisualDensity.compact,
                constraints: const BoxConstraints(minWidth: 36, minHeight: 36),
                padding: EdgeInsets.zero,
                tooltip: 'Chuyển sang Đã xong',
                icon: const Icon(Icons.task_alt, color: Colors.green, size: 22),
                onPressed: () => _setStatus(record, 'done'),
              ),
            ],
            if (status == 'done')
              IconButton(
                visualDensity: VisualDensity.compact,
                constraints: const BoxConstraints(minWidth: 36, minHeight: 36),
                padding: EdgeInsets.zero,
                tooltip: 'Chuyển lại về Đã nhận',
                icon: const Icon(Icons.undo, color: Colors.grey, size: 20),
                onPressed: () => _setStatus(record, 'received'),
              ),
            PopupMenuButton<String>(
              tooltip: 'Tùy chọn khoản này',
              padding: EdgeInsets.zero,
              constraints: const BoxConstraints(minWidth: 32, minHeight: 36),
              icon: Icon(Icons.more_vert, size: 20, color: Colors.grey.shade700),
              onSelected: (action) {
                if (action == 'recapture_pod') {
                  _recapturePod(record);
                } else if (action == 'uncheck_received') {
                  _setReceived(record, false);
                } else if (action == 'delete') {
                  _deleteRecord(record);
                }
              },
              itemBuilder: (_) => [
                const PopupMenuItem(
                  value: 'recapture_pod',
                  child: Row(
                    children: [
                      Icon(Icons.camera_alt_outlined, size: 18),
                      SizedBox(width: 8),
                      Text('Quét bù / Chụp lại POD'),
                    ],
                  ),
                ),
                if (status == 'received')
                  const PopupMenuItem(
                    value: 'uncheck_received',
                    child: Row(
                      children: [
                        Icon(Icons.undo, size: 18),
                        SizedBox(width: 8),
                        Text('Chuyển về Chờ chuyển'),
                      ],
                    ),
                  ),
                PopupMenuItem(
                  value: 'delete',
                  child: Row(
                    children: [
                      Icon(
                        Icons.delete_outline,
                        size: 18,
                        color: Colors.red.shade700,
                      ),
                      const SizedBox(width: 8),
                      Text(
                        'Xóa khoản này',
                        style: TextStyle(color: Colors.red.shade700),
                      ),
                    ],
                  ),
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }

  Widget _recordIcon(String status, String channel) {
    final isDone = status == 'done';
    final isReceived = status == 'received';
    return CircleAvatar(
      backgroundColor: isDone
          ? Colors.green.shade100
          : (isReceived ? Colors.blue.shade50 : Colors.orange.shade50),
      child: Icon(
        isDone
            ? Icons.task_alt
            : (isReceived
                ? Icons.check
                : channel == 'zalo'
                    ? Icons.chat_bubble_outline
                    : Icons.sms_outlined),
        color: isDone
            ? Colors.green.shade800
            : (isReceived ? Colors.blue.shade700 : Colors.orange.shade800),
      ),
    );
  }

  String _formatAmount(int value, {String? fallback}) {
    if (value <= 0) {
      final raw = fallback?.trim();
      if (raw != null && raw.isNotEmpty) return '$raw đ';
      return '0 đ';
    }
    return formatVndAmount(value);
  }
}

class _PaymentRecord {
  static final RegExp _nonDigitRegExp = RegExp(r'[^0-9]');

  const _PaymentRecord({
    required this.id,
    required this.channel,
    required this.phone,
    required this.amount,
    required this.amountValue,
    required this.sentAt,
    required this.status,
    required this.smsStatus,
    required this.deliveryStatus,
    required this.createdAt,
    required this.receivedAt,
    required this.updatedAt,
    required this.doneAt,
    required this.message,
    required this.orderCode,
    required this.imagePath,
    required this.capturedAt,
    required this.customerReplied,
    required this.replyPhone,
    required this.replyMessage,
    required this.replyReceivedAt,
  });

  final String id;
  final String channel;
  final String phone;
  final String amount;
  final int amountValue;
  final int sentAt;
  final String status;
  bool get isPending => status == 'pending';
  bool get isReceived => status == 'received';
  bool get isDone => status == 'done';
  bool get hasImage => imagePath.trim().isNotEmpty;
  final String smsStatus;
  final String deliveryStatus;
  final int createdAt;
  final int receivedAt;
  final int updatedAt;
  final int doneAt;
  final String message;
  final String orderCode;
  final String imagePath;
  final int capturedAt;
  final bool customerReplied;
  final String replyPhone;
  final String replyMessage;
  final int replyReceivedAt;

  int get sortTime => sentAt > 0 ? sentAt : createdAt;

  int get effectiveReceivedAt {
    if (receivedAt > 0) return receivedAt;
    if (updatedAt > 0) return updatedAt;
    if (doneAt > 0) return doneAt;
    if (createdAt > 0) return createdAt;
    return sentAt;
  }

  factory _PaymentRecord.fromMap(Map<dynamic, dynamic> map) {
    final amount = map['amount']?.toString() ?? '';
    return _PaymentRecord(
      id: map['id']?.toString() ?? '',
      channel: map['channel']?.toString() ?? 'sms',
      phone: map['phone']?.toString() ?? 'Không rõ số điện thoại',
      amount: amount,
      amountValue: parsePaymentAmountVnd(amount),
      sentAt: (map['sentAt'] as num?)?.toInt() ?? 0,
      status: map['status']?.toString() ?? 'pending',
      smsStatus: map['smsStatus']?.toString() ?? '',
      deliveryStatus: map['deliveryStatus']?.toString() ?? '',
      createdAt: (map['createdAt'] as num?)?.toInt() ?? 0,
      receivedAt: (map['receivedAt'] as num?)?.toInt() ?? 0,
      updatedAt: (map['updatedAt'] as num?)?.toInt() ?? 0,
      doneAt: (map['doneAt'] as num?)?.toInt() ?? 0,
      message: map['message']?.toString() ?? '',
      orderCode: map['orderCode']?.toString() ?? '',
      imagePath: map['imagePath']?.toString() ?? '',
      capturedAt: (map['capturedAt'] as num?)?.toInt() ?? 0,
      customerReplied: map['customerReplied'] == true,
      replyPhone: map['replyPhone']?.toString() ?? '',
      replyMessage: map['replyMessage']?.toString() ?? '',
      replyReceivedAt: (map['replyReceivedAt'] as num?)?.toInt() ?? 0,
    );
  }
}

class _PaymentRecordDetailsScreen extends StatefulWidget {
  const _PaymentRecordDetailsScreen({
    required this.record,
    required this.channel,
    required this.amountText,
    this.updatesStream,
  });

  final _PaymentRecord record;
  final MethodChannel channel;
  final String amountText;
  final Stream<void>? updatesStream;

  @override
  State<_PaymentRecordDetailsScreen> createState() =>
      _PaymentRecordDetailsScreenState();
}

class _PaymentRecordDetailsScreenState
    extends State<_PaymentRecordDetailsScreen>
    with WidgetsBindingObserver {
  bool _isSavingImage = false;
  bool _isLaunchingRecapture = false;
  bool _pendingRecaptureRefresh = false;
  StreamSubscription<void>? _updatesSubscription;
  int? _lastImageCacheWidth;
  late _PaymentRecord _record;

  @override
  void initState() {
    super.initState();
    _record = widget.record;
    WidgetsBinding.instance.addObserver(this);
    _updatesSubscription = widget.updatesStream?.listen((_) {
      _refreshRecord();
    });
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _updatesSubscription?.cancel();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && _pendingRecaptureRefresh) {
      _pendingRecaptureRefresh = false;
      _refreshRecord();
    }
  }

  Future<void> _refreshRecord() async {
    try {
      final records = await widget.channel.invokeListMethod<dynamic>(
        'getPaymentTrackingRecords',
      );
      _PaymentRecord? match;
      for (final item in records ?? const <dynamic>[]) {
        if (item is Map<dynamic, dynamic>) {
          final candidate = _PaymentRecord.fromMap(item);
          if (candidate.id == _record.id) {
            match = candidate;
            break;
          }
        }
      }
      final refreshedRecord = match;
      if (refreshedRecord != null && mounted) {
        final oldPath = _record.imagePath;
        final newPath = refreshedRecord.imagePath;
        if (oldPath != newPath ||
            _record.capturedAt != refreshedRecord.capturedAt) {
          _evictCachedReceiptImage(oldPath, cacheWidth: _lastImageCacheWidth);
          if (refreshedRecord.hasImage) {
            _evictCachedReceiptImage(newPath, cacheWidth: _lastImageCacheWidth);
          }
        }
        setState(() => _record = refreshedRecord);
      }
    } catch (_) {}
  }

  Future<void> _recapturePod() async {
    if (_isLaunchingRecapture) return;
    setState(() => _isLaunchingRecapture = true);
    try {
      _pendingRecaptureRefresh = true;
      final launched = await widget.channel.invokeMethod<bool>(
        'recapturePaymentOrder',
        {'id': _record.id},
      );
      if (launched == true) {
        await _refreshRecord();
      } else {
        _pendingRecaptureRefresh = false;
        if (!mounted) return;
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(
            content: Text('Không tìm thấy khoản chuyển khoản để chụp lại POD.'),
          ),
        );
      }
    } catch (error) {
      _pendingRecaptureRefresh = false;
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Không mở được camera chụp lại POD: $error')),
      );
    } finally {
      if (mounted) setState(() => _isLaunchingRecapture = false);
    }
  }

  Future<void> _openConversation() async {
    try {
      await widget.channel.invokeMethod<bool>(
        widget.record.channel == 'zalo'
            ? 'openZaloConversation'
            : 'openSmsConversation',
        {'phone': widget.record.phone},
      );
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Không mở được hội thoại: $error')),
      );
    }
  }

  Future<void> _confirmZaloSent() async {
    try {
      final updated = await widget.channel.invokeMethod<bool>(
        'setPaymentTrackingZaloStatus',
        {'id': widget.record.id, 'deliveryStatus': 'sent_confirmed'},
      );
      if (updated == true && mounted) {
        await _refreshRecord();
        if (!mounted) return;
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(content: Text('Đã ghi nhận người dùng xác nhận gửi Zalo.')),
        );
      }
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Không cập nhật được trạng thái: $error')),
      );
    }
  }

  Future<void> _recordZaloReply() async {
    final controller = TextEditingController();
    final message = await showDialog<String>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('Ghi nhận phản hồi Zalo'),
        content: TextField(
          controller: controller,
          autofocus: true,
          minLines: 2,
          maxLines: 5,
          decoration: const InputDecoration(
            hintText: 'Nhập nội dung khách đã nhắn',
            border: OutlineInputBorder(),
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(dialogContext).pop(),
            child: const Text('Hủy'),
          ),
          FilledButton(
            onPressed: () => Navigator.of(dialogContext).pop(controller.text),
            child: const Text('Lưu'),
          ),
        ],
      ),
    );
    controller.dispose();
    if (message == null || message.trim().isEmpty) return;
    try {
      final updated = await widget.channel.invokeMethod<bool>(
        'setPaymentTrackingZaloReply',
        {'id': widget.record.id, 'message': message.trim()},
      );
      if (updated == true && mounted) {
        await _refreshRecord();
        if (!mounted) return;
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(content: Text('Đã lưu nội dung phản hồi Zalo.')),
        );
      }
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Không lưu được phản hồi: $error')),
      );
    }
  }

  Future<void> _saveImage() async {
    if (_isSavingImage) return;
    setState(() => _isSavingImage = true);
    try {
      await widget.channel.invokeMethod<String>('savePaymentTrackingImage', {
        'id': widget.record.id,
      });
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(
          content: Text(
            '✅ Đã lưu ảnh POD vào Pictures/POD và chuyển sang danh sách Đã xong!',
          ),
          backgroundColor: Colors.green,
        ),
      );
      Navigator.of(context).pop(true);
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(
        context,
      ).showSnackBar(SnackBar(content: Text('Không lưu được ảnh: $error')));
    } finally {
      if (mounted) setState(() => _isSavingImage = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final record = _record;
    final hasImage = record.hasImage;
    final photoHeight = (MediaQuery.of(context).size.height * 0.5)
        .clamp(240.0, 480.0)
        .toDouble();
    final imageCacheWidth =
        (MediaQuery.of(context).size.width *
                MediaQuery.of(context).devicePixelRatio)
            .round()
            .clamp(1, 2048)
            .toInt();
    _lastImageCacheWidth = imageCacheWidth;

    return Scaffold(
      appBar: AppBar(
        title: Text(
          record.orderCode.isEmpty
              ? 'Chi tiết khoản chuyển'
              : 'Đơn ${record.orderCode}',
        ),
      ),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          Card(
            clipBehavior: Clip.antiAlias,
            child: !hasImage
                ? Padding(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 20,
                      vertical: 28,
                    ),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Icon(
                          Icons.receipt_long_outlined,
                          size: 36,
                          color: Colors.grey.shade500,
                        ),
                        const SizedBox(height: 10),
                        Text(
                          record.channel == 'zalo'
                              ? 'Chưa quét ảnh đơn hàng cho khoản Zalo này.'
                              : 'Khoản này chưa có ảnh đơn hàng.',
                          textAlign: TextAlign.center,
                        ),
                        const SizedBox(height: 14),
                        FilledButton.icon(
                          onPressed: _isLaunchingRecapture
                              ? null
                              : _recapturePod,
                          icon: const Icon(Icons.camera_alt_outlined),
                          label: const Text('Quét bù mã & ảnh POD'),
                        ),
                      ],
                    ),
                  )
                : Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      SizedBox(
                        width: double.infinity,
                        height: photoHeight,
                        child: InteractiveViewer(
                          minScale: 0.8,
                          maxScale: 5,
                          child: Image.file(
                            File(record.imagePath),
                            key: ValueKey(
                              '${record.imagePath}_${record.capturedAt}',
                            ),
                            width: double.infinity,
                            height: photoHeight,
                            cacheWidth: imageCacheWidth,
                            fit: BoxFit.contain,
                            errorBuilder: (_, __, ___) => const Center(
                              child: Padding(
                                padding: EdgeInsets.all(20),
                                child: Text(
                                  'Không đọc được ảnh trên thiết bị. Có thể ảnh đã bị xóa hoặc bản ghi được tạo trước khi lưu ảnh được bật.',
                                  textAlign: TextAlign.center,
                                ),
                              ),
                            ),
                          ),
                        ),
                      ),
                      const Divider(height: 1),
                      Padding(
                        padding: const EdgeInsets.symmetric(
                          horizontal: 12,
                          vertical: 8,
                        ),
                        child: SizedBox(
                          width: double.infinity,
                          child: OutlinedButton.icon(
                            onPressed: _isLaunchingRecapture
                                ? null
                                : _recapturePod,
                            icon: const Icon(Icons.camera_alt_outlined),
                            label: const Text('Chụp lại / Thay ảnh POD'),
                          ),
                        ),
                      ),
                    ],
                  ),
          ),
          Card(
            child: Column(
              children: [
                ListTile(
                  leading: const Icon(Icons.qr_code_2_outlined),
                  title: const Text('Mã đơn'),
                  subtitle: Text(
                    record.orderCode.isEmpty
                        ? 'Chưa quét mã đơn'
                        : record.orderCode,
                  ),
                ),
                ListTile(
                  leading: const Icon(Icons.phone_outlined),
                  title: const Text('Số điện thoại'),
                  subtitle: Text(record.phone),
                ),
                ListTile(
                  leading: Icon(
                    record.channel == 'zalo'
                        ? Icons.chat_bubble_outline
                        : Icons.sms_outlined,
                  ),
                  title: const Text('Kênh liên hệ'),
                  subtitle: Text(record.channel == 'zalo' ? 'Zalo' : 'SMS'),
                ),
                ListTile(
                  leading: const Icon(Icons.payments_outlined),
                  title: const Text('Số tiền'),
                  subtitle: Text(widget.amountText),
                ),
                if (record.smsStatus == 'simulated')
                  const ListTile(
                    leading: Icon(Icons.info_outline),
                    title: Text('SMS ảo'),
                    subtitle: Text(
                      'Có trong mục Đã gửi của ứng dụng SMS; khách không nhận tin nhắn.',
                    ),
                  ),
                if (record.channel == 'zalo')
                  ListTile(
                    leading: const Icon(Icons.outbox_outlined),
                    title: const Text('Trạng thái Zalo'),
                    subtitle: Text(_zaloStatusLabel(record.deliveryStatus)),
                    trailing: record.deliveryStatus == 'sent_confirmed'
                        ? const Icon(Icons.check_circle, color: Colors.green)
                        : IconButton(
                            tooltip: 'Xác nhận đã bấm Gửi trong Zalo',
                            onPressed: _confirmZaloSent,
                            icon: const Icon(Icons.check_circle_outline),
                          ),
                  ),
                ListTile(
                  leading: Icon(
                    record.isDone
                        ? Icons.task_alt
                        : (record.isReceived
                            ? Icons.check_circle_outline
                            : Icons.hourglass_top),
                    color: record.isDone
                        ? Colors.green.shade700
                        : (record.isReceived ? Colors.blue.shade700 : null),
                  ),
                  title: const Text('Trạng thái'),
                  subtitle: Text(
                    record.isDone
                        ? 'Đã xong · Đã tải ảnh POD'
                        : (record.isReceived
                            ? 'Đã nhận (Chờ tải POD)'
                            : 'Đang chờ chuyển khoản'),
                  ),
                ),
                ListTile(
                  leading: const Icon(Icons.schedule),
                  title: Text(
                    record.channel == 'zalo' &&
                            record.deliveryStatus != 'sent_confirmed'
                        ? 'Tạo lúc'
                        : 'Gửi lúc',
                  ),
                  subtitle: Text(_formatPaymentTime(record.sortTime)),
                ),
              ],
            ),
          ),
          if (record.customerReplied)
            Card(
              color: Colors.lightBlue.shade50,
              child: Padding(
                padding: const EdgeInsets.all(16),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        Icon(
                          Icons.mark_chat_read_outlined,
                          color: Colors.blue.shade800,
                        ),
                        const SizedBox(width: 8),
                          Expanded(
                          child: Text(
                            record.channel == 'zalo'
                                ? 'Phản hồi Zalo đã ghi thủ công'
                                : 'Khách đã phản hồi qua SMS',
                            style: TextStyle(fontWeight: FontWeight.w600),
                          ),
                        ),
                      ],
                    ),
                    const SizedBox(height: 6),
                    Text(
                      '${record.replyPhone.isEmpty ? record.phone : record.replyPhone} · '
                      '${record.replyReceivedAt > 0 ? _formatPaymentTime(record.replyReceivedAt) : 'Thời gian không rõ'}',
                      style: TextStyle(
                        color: Colors.blueGrey.shade700,
                        fontSize: 12,
                      ),
                    ),
                    const SizedBox(height: 8),
                    Text(
                      record.replyMessage.isEmpty
                          ? '(Không có nội dung SMS)'
                          : record.replyMessage,
                    ),
                    const SizedBox(height: 8),
                    Text(
                      record.channel == 'zalo'
                          ? 'CallLog không đọc được tin nhắn Zalo tự động. Nội dung này do người dùng ghi nhận; chưa xác nhận khách đã chuyển tiền.'
                          : 'Đây là dấu hiệu khách đã nhắn lại, chưa xác nhận đã chuyển tiền. SMS không có mã đơn nên nếu số này có nhiều đơn đang chờ, tất cả đơn cùng số sẽ được làm nổi bật.',
                      style: TextStyle(
                        color: Colors.blueGrey.shade700,
                        fontSize: 12,
                      ),
                    ),
                  ],
                ),
              ),
            ),
          Card(
            clipBehavior: Clip.antiAlias,
            child: InkWell(
              onTap: _openConversation,
              child: Padding(
                padding: const EdgeInsets.all(16),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        Expanded(
                          child: Text(
                            record.channel == 'zalo'
                                ? 'Nội dung chia sẻ qua Zalo'
                                : 'Nội dung tin nhắn SMS',
                            style: TextStyle(fontWeight: FontWeight.w600),
                          ),
                        ),
                        Icon(
                          Icons.open_in_new,
                          size: 18,
                          color: Theme.of(context).colorScheme.primary,
                        ),
                      ],
                    ),
                    const SizedBox(height: 8),
                    Text(
                      record.message.isEmpty
                          ? '(Không có nội dung)'
                          : record.message,
                    ),
                    const SizedBox(height: 8),
                    Text(
                      record.smsStatus == 'simulated'
                          ? 'Chạm để xem trong ứng dụng SMS · khách không nhận tin'
                          : record.channel == 'zalo'
                          ? 'Chạm để mở liên kết Zalo theo số điện thoại'
                          : 'Chạm để mở hội thoại SMS với khách',
                      style: TextStyle(
                        color: Theme.of(context).colorScheme.primary,
                        fontSize: 12,
                      ),
                    ),
                  ],
                ),
              ),
            ),
          ),
        ],
      ),
      bottomNavigationBar: SafeArea(
        minimum: const EdgeInsets.fromLTRB(16, 8, 16, 12),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            if (record.channel == 'zalo')
              OutlinedButton.icon(
                onPressed: _recordZaloReply,
                icon: const Icon(Icons.edit_note_outlined),
                label: const Text('Ghi nội dung khách phản hồi'),
              ),
            if (hasImage)
              FilledButton.icon(
                onPressed: _isSavingImage ? null : _saveImage,
                icon: _isSavingImage
                    ? const SizedBox(
                        width: 18,
                        height: 18,
                        child: CircularProgressIndicator(strokeWidth: 2),
                      )
                    : const Icon(Icons.download_outlined),
                label: Text(
                  _isSavingImage
                      ? 'Đang tải ảnh...'
                      : (record.isDone
                          ? 'Tải lại ảnh về thư viện'
                          : 'Tải ảnh POD về thư viện & Hoàn tất'),
                ),
              ),
          ],
        ),
      ),
    );
  }
}
