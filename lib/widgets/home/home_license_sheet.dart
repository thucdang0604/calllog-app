import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../services/license_api_service.dart';

Future<void> showHomeLicenseModalSheet({
  required BuildContext context,
  required String deviceId,
  required Map<String, dynamic>? licenseDetails,
  required LicenseApiService licenseApi,
  required Future<void> Function(String deviceId) onMarkPendingOrder,
  required Future<void> Function(String deviceId) onClearPendingOrder,
  required Future<void> Function(String deviceId) onRecordLicenseSync,
  required Future<Map<String, dynamic>?> Function(MethodChannel channel)
      onReadLicenseDetails,
  required Future<void> Function() onLicenseActivated,
}) {
  return showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    backgroundColor: Colors.transparent,
    builder: (ctx) => _HomeLicenseSheet(
      parentContext: context,
      deviceId: deviceId,
      licenseDetails: licenseDetails,
      licenseApi: licenseApi,
      onMarkPendingOrder: onMarkPendingOrder,
      onClearPendingOrder: onClearPendingOrder,
      onRecordLicenseSync: onRecordLicenseSync,
      onReadLicenseDetails: onReadLicenseDetails,
      onLicenseActivated: onLicenseActivated,
    ),
  );
}

class _HomeLicenseSheet extends StatefulWidget {
  const _HomeLicenseSheet({
    required this.parentContext,
    required this.deviceId,
    required this.licenseDetails,
    required this.licenseApi,
    required this.onMarkPendingOrder,
    required this.onClearPendingOrder,
    required this.onRecordLicenseSync,
    required this.onReadLicenseDetails,
    required this.onLicenseActivated,
  });

  final BuildContext parentContext;
  final String deviceId;
  final Map<String, dynamic>? licenseDetails;
  final LicenseApiService licenseApi;
  final Future<void> Function(String deviceId) onMarkPendingOrder;
  final Future<void> Function(String deviceId) onClearPendingOrder;
  final Future<void> Function(String deviceId) onRecordLicenseSync;
  final Future<Map<String, dynamic>?> Function(MethodChannel channel)
      onReadLicenseDetails;
  final Future<void> Function() onLicenseActivated;

  @override
  State<_HomeLicenseSheet> createState() => _HomeLicenseSheetState();
}

class _HomeLicenseSheetState extends State<_HomeLicenseSheet> {
  static const MethodChannel _channel = MethodChannel('call_log_manager');
  static const List<Map<String, String>> _plans = [
    {'id': '30D', 'title': '30 ngày', 'price': '50.000đ'},
    {'id': '90D', 'title': '90 ngày', 'price': '140.000đ'},
    {'id': '1Y', 'title': '1 năm', 'price': '365.000đ'},
    {'id': 'PERM', 'title': 'Vĩnh viễn', 'price': '999.999đ'},
  ];

  Map<String, dynamic>? _order;
  Timer? _paymentTimer;
  bool _creatingOrder = false;
  bool _checkingPayment = false;
  bool _automaticPaymentCheckStopped = false;
  int _automaticPaymentCheckCount = 0;
  String? _paymentMessage;

  @override
  void dispose() {
    _paymentTimer?.cancel();
    super.dispose();
  }

  Future<void> _checkPayment() async {
    if (_checkingPayment || _order == null || !mounted) return;
    _checkingPayment = true;
    try {
      final status = await widget.licenseApi.checkOrderStatus(
        deviceId: widget.deviceId,
        paymentCode: _order!['paymentCode'].toString(),
      );
      final state = status['status']?.toString();
      if (state == 'paid') {
        final previousDetails = await widget.onReadLicenseDetails(_channel);
        final synced = await widget.licenseApi.syncLicense(
          widget.deviceId,
          trialUsed: previousDetails?['usedTrial'] as int? ?? 0,
        );
        final token = synced['licenseToken']?.toString();
        if (token == null || token.isEmpty) {
          throw const LicenseApiException(
            'Chưa nhận được dữ liệu kích hoạt.',
          );
        }
        final applied = await _channel.invokeMethod<bool>(
          'applyServerLicenseToken',
          {'token': token},
        );
        if (applied != true) {
          throw const LicenseApiException(
            'Không xác minh được license trên thiết bị này.',
          );
        }
        await widget.onRecordLicenseSync(widget.deviceId);
        await widget.onClearPendingOrder(widget.deviceId);
        _paymentTimer?.cancel();
        await widget.onLicenseActivated();
        if (mounted) {
          if (widget.parentContext.mounted) {
            ScaffoldMessenger.of(widget.parentContext).showSnackBar(
              const SnackBar(
                content: Text('Đã xác nhận chuyển khoản và kích hoạt SMS!'),
                backgroundColor: Colors.green,
              ),
            );
          }
          Navigator.of(context).pop();
        }
      } else if (state == 'expired') {
        await widget.onClearPendingOrder(widget.deviceId);
        _paymentTimer?.cancel();
        _automaticPaymentCheckStopped = true;
        if (mounted) {
          setState(() {
            _order = null;
            _paymentMessage = 'Đơn đã hết hạn. Hãy tạo đơn mới.';
          });
        }
      } else if (state == 'pending' && mounted) {
        setState(
          () => _paymentMessage =
              'Đang chờ quản lý xác nhận đã nhận tiền trong tài khoản.',
        );
      }
    } catch (error) {
      if (mounted) setState(() => _paymentMessage = error.toString());
    } finally {
      _checkingPayment = false;
    }
  }

  Future<void> _createOrder(String planId) async {
    if (_creatingOrder || _order?['plan'] == planId) return;
    setState(() {
      _creatingOrder = true;
      _paymentMessage = null;
    });
    try {
      final created = await widget.licenseApi.createOrder(
        deviceId: widget.deviceId,
        plan: planId,
      );
      await widget.onMarkPendingOrder(widget.deviceId);
      if (!mounted) return;
      setState(() {
        _order = created;
        _automaticPaymentCheckStopped = false;
        _automaticPaymentCheckCount = 0;
        _paymentMessage =
            'Chuyển khoản xong, gửi mã máy qua Telegram để quản lý đối soát.';
      });
      _paymentTimer?.cancel();
      _paymentTimer = Timer.periodic(const Duration(minutes: 5), (_) {
        if (!mounted) {
          _paymentTimer?.cancel();
          return;
        }
        if (_automaticPaymentCheckCount >= 2) {
          _paymentTimer?.cancel();
          setState(() {
            _automaticPaymentCheckStopped = true;
            _paymentMessage =
                'Đã dừng tự kiểm tra sau 15 phút để tiết kiệm chi phí. Sau khi quản lý duyệt, hãy mở lại app hoặc bấm kiểm tra trạng thái.';
          });
          return;
        }
        _automaticPaymentCheckCount += 1;
        unawaited(_checkPayment());
      });
      unawaited(_checkPayment());
    } catch (error) {
      if (mounted) setState(() => _paymentMessage = error.toString());
    } finally {
      if (mounted) setState(() => _creatingOrder = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final isLicensed = widget.licenseDetails?['isLicensed'] == true;
    final hasPermanentLicense =
        isLicensed && widget.licenseDetails?['plan'] == 'PERM';
    final remainingTrial = widget.licenseDetails?['remainingTrial'] as int? ?? 0;

    final expiryValue = _order?['expiresAt'];
    final expiry = expiryValue is num
        ? DateTime.fromMillisecondsSinceEpoch(
            expiryValue.toInt(),
          ).toLocal().toString().substring(0, 16)
        : '';

    return SafeArea(
      child: Container(
        constraints: BoxConstraints(
          maxHeight: MediaQuery.of(context).size.height * 0.9,
        ),
        padding: EdgeInsets.fromLTRB(
          16,
          18,
          16,
          MediaQuery.of(context).viewInsets.bottom + 20,
        ),
        decoration: const BoxDecoration(
          color: Colors.white,
          borderRadius: BorderRadius.vertical(top: Radius.circular(20)),
        ),
        child: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              const Text(
                'Bản quyền SMS',
                style: TextStyle(fontSize: 18, fontWeight: FontWeight.bold),
              ),
              const SizedBox(height: 12),
              Text(
                'Mã thiết bị: ${widget.deviceId}',
                style: const TextStyle(
                  fontFamily: 'monospace',
                  fontWeight: FontWeight.bold,
                ),
              ),
              if (isLicensed)
                Text(
                  'Đang dùng gói ${widget.licenseDetails?['plan'] ?? ''} · '
                  '${widget.licenseDetails?['expiresAtFormatted'] ?? 'Vĩnh viễn'}',
                )
              else
                Text(
                  remainingTrial > 0
                      ? 'Còn $remainingTrial/10 tin nhắn trải nghiệm.'
                      : 'Đã dùng hết lượt trải nghiệm miễn phí.',
                ),
              const SizedBox(height: 14),
              if (hasPermanentLicense)
                const Text(
                  'Gói vĩnh viễn đã kích hoạt. Không cần chuyển khoản thêm.',
                ),
              if (!hasPermanentLicense) ...[
                const Text(
                  'Chọn gói bản quyền',
                  style: TextStyle(fontWeight: FontWeight.bold),
                ),
                const SizedBox(height: 8),
                for (final plan in _plans)
                  SizedBox(
                    width: double.infinity,
                    child: OutlinedButton(
                      onPressed: _creatingOrder || _order?['plan'] == plan['id']
                          ? null
                          : () => _createOrder(plan['id']!),
                      child: Row(
                        children: [
                          Expanded(child: Text(plan['title']!)),
                          Text(
                            plan['price']!,
                            style: const TextStyle(fontWeight: FontWeight.bold),
                          ),
                          if (_creatingOrder) ...[
                            const SizedBox(width: 8),
                            const SizedBox(
                              width: 14,
                              height: 14,
                              child: CircularProgressIndicator(strokeWidth: 2),
                            ),
                          ],
                        ],
                      ),
                    ),
                  ),
              ],
              if (_order != null) ...[
                const Divider(),
                Center(
                  child: Image.network(
                    _order!['qrUrl'].toString(),
                    width: 210,
                    height: 210,
                    errorBuilder: (_, __, ___) =>
                        const Text('Không tải được ảnh QR.'),
                  ),
                ),
                Text(
                  'Ngân hàng: ${_order!['bank']}'
                  '\nSố tài khoản: ${_order!['accountNumber']}'
                  '\nChủ tài khoản: ${_order!['accountName']}'
                  '\nSố tiền: ${(_order!['amount'] as num).toInt()}đ'
                  '\nNội dung: ${_order!['transferContent']}',
                  style: const TextStyle(fontSize: 12, height: 1.45),
                ),
                if (expiry.isNotEmpty)
                  Text(
                    'Đơn có hiệu lực đến $expiry',
                    style: const TextStyle(fontSize: 11, color: Colors.grey),
                  ),
                OutlinedButton.icon(
                  onPressed: () {
                    final content = _order!['transferContent'].toString();
                    Clipboard.setData(ClipboardData(text: content));
                    if (widget.parentContext.mounted) {
                      ScaffoldMessenger.of(widget.parentContext).showSnackBar(
                        const SnackBar(
                          content: Text('Đã sao chép nội dung chuyển khoản.'),
                        ),
                      );
                    }
                  },
                  icon: const Icon(Icons.copy, size: 16),
                  label: const Text('Sao chép nội dung chuyển khoản'),
                ),
                const SizedBox(height: 6),
                const Text(
                  'Sau khi chuyển khoản, gửi mã máy và mã đơn cho bot/quản lý trên Telegram. Quản lý kiểm tra tiền vào tài khoản rồi duyệt; app sẽ tự kích hoạt khi đồng bộ.',
                  style: TextStyle(fontSize: 12, height: 1.4),
                ),
                OutlinedButton.icon(
                  onPressed: () async {
                    final telegramMessage =
                        _order!['telegramMessage']?.toString() ??
                        'Mã máy: ${widget.deviceId}\n'
                            'Mã đơn: ${_order!['paymentCode']}\n'
                            'Gói: ${_order!['planTitle']}\n'
                            'Số tiền: ${(_order!['amount'] as num).toInt()}đ';
                    try {
                      await _channel.invokeMethod<bool>('shareText', {
                        'text': telegramMessage,
                      });
                    } catch (_) {
                      await Clipboard.setData(
                        ClipboardData(text: telegramMessage),
                      );
                      if (widget.parentContext.mounted) {
                        ScaffoldMessenger.of(widget.parentContext).showSnackBar(
                          const SnackBar(
                            content: Text(
                              'Đã sao chép thông tin. Hãy dán vào Telegram.',
                            ),
                          ),
                        );
                      }
                    }
                  },
                  icon: const Icon(Icons.send, size: 18),
                  label: const Text('Gửi mã máy qua Telegram'),
                ),
                Row(
                  children: [
                    if (_automaticPaymentCheckStopped)
                      const Icon(Icons.info_outline, size: 18)
                    else
                      const SizedBox(
                        width: 16,
                        height: 16,
                        child: CircularProgressIndicator(strokeWidth: 2),
                      ),
                    const SizedBox(width: 8),
                    Expanded(
                      child: Text(
                        _paymentMessage ?? 'Đang chờ xác nhận...',
                        style: const TextStyle(fontSize: 12),
                      ),
                    ),
                  ],
                ),
                Align(
                  alignment: Alignment.centerRight,
                  child: TextButton(
                    onPressed: _checkPayment,
                    child: const Text('Kiểm tra trạng thái kích hoạt'),
                  ),
                ),
              ] else if (_paymentMessage != null)
                Text(
                  _paymentMessage!,
                  style: TextStyle(color: Colors.red[700], fontSize: 12),
                ),
            ],
          ),
        ),
      ),
    );
  }
}
