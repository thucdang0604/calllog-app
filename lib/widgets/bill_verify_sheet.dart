import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

/// Candidate pending order presented inside [BillVerifySheet] for matching.
class BillPendingOrderOption {
  const BillPendingOrderOption({
    required this.id,
    required this.orderCode,
    required this.phone,
    required this.amount,
    required this.amountVnd,
    required this.channel,
    required this.sentAt,
    required this.createdAt,
  });

  final String id;
  final String orderCode;
  final String phone;
  final String amount;
  final int amountVnd;
  final String channel;
  final int sentAt;
  final int createdAt;

  String get displayAmount =>
      amountVnd > 0 ? formatBillVnd(amountVnd) : (amount.isEmpty ? '0 đ' : '$amount đ');

  String get displayLabel {
    final codePart = orderCode.isNotEmpty ? orderCode : 'Chưa có mã đơn';
    final phonePart = phone.isNotEmpty ? phone : 'Không rõ SĐT';
    return '$codePart · $phonePart · $displayAmount';
  }

  factory BillPendingOrderOption.fromMap(Map<dynamic, dynamic> map) {
    return BillPendingOrderOption(
      id: (map['id'] ?? '').toString().trim(),
      orderCode: (map['orderCode'] ?? '').toString().trim(),
      phone: (map['phone'] ?? '').toString().trim(),
      amount: (map['amount'] ?? '').toString().trim(),
      amountVnd: _asInt(map['amountVnd']),
      channel: (map['channel'] ?? 'sms').toString().trim(),
      sentAt: _asInt(map['sentAt']),
      createdAt: _asInt(map['createdAt']),
    );
  }
}

/// Structured 3-factor verification output returned by native [BillOcrScanner].
class BillVerificationResult {
  const BillVerificationResult({
    required this.billSha256,
    required this.rawOcrSnippet,
    required this.detectedAmountsVnd,
    required this.primaryDetectedAmountVnd,
    required this.primaryDetectedAmountFormatted,
    required this.amountMatched,
    required this.matchedOrderId,
    required this.matchedOrderCode,
    required this.matchedOrderPhone,
    required this.matchedOrderAmountVnd,
    required this.orderCodeMatched,
    required this.multipleAmountMatches,
    required this.matchingOrderIds,
    required this.recipientCheckStatus,
    required this.recipientMatchDetail,
    required this.isDuplicateBill,
    required this.duplicateRecordId,
    required this.duplicateOrderCode,
    required this.duplicatePhone,
    required this.duplicateAmount,
    required this.duplicateVerifiedAt,
    required this.pendingOrders,
  });

  final String billSha256;
  final String rawOcrSnippet;
  final List<int> detectedAmountsVnd;
  final int primaryDetectedAmountVnd;
  final String primaryDetectedAmountFormatted;
  final bool amountMatched;
  final String matchedOrderId;
  final String matchedOrderCode;
  final String matchedOrderPhone;
  final int matchedOrderAmountVnd;
  final bool orderCodeMatched;
  final bool multipleAmountMatches;
  final List<String> matchingOrderIds;
  final String recipientCheckStatus;
  final String recipientMatchDetail;
  final bool isDuplicateBill;
  final String duplicateRecordId;
  final String duplicateOrderCode;
  final String duplicatePhone;
  final String duplicateAmount;
  final int duplicateVerifiedAt;
  final List<BillPendingOrderOption> pendingOrders;

  String get duplicateTargetLabel {
    if (duplicateOrderCode.isNotEmpty && duplicatePhone.isNotEmpty) {
      return '$duplicateOrderCode ($duplicatePhone)';
    }
    if (duplicateOrderCode.isNotEmpty) return duplicateOrderCode;
    if (duplicatePhone.isNotEmpty) return duplicatePhone;
    return duplicateRecordId.isNotEmpty ? duplicateRecordId : 'trước đó';
  }

  factory BillVerificationResult.fromMap(Map<dynamic, dynamic> map) {
    final rawAmounts = map['detectedAmountsVnd'];
    final amounts = rawAmounts is List
        ? rawAmounts.map(_asInt).where((v) => v > 0).toList(growable: false)
        : const <int>[];

    final rawMatchingIds = map['matchingOrderIds'];
    final matchingIds = rawMatchingIds is List
        ? rawMatchingIds
            .map((e) => e?.toString().trim() ?? '')
            .where((s) => s.isNotEmpty)
            .toList(growable: false)
        : const <String>[];

    final rawPending = map['pendingOrders'];
    final pending = rawPending is List
        ? rawPending
            .whereType<Map<dynamic, dynamic>>()
            .map(BillPendingOrderOption.fromMap)
            .where((o) => o.id.isNotEmpty)
            .toList(growable: false)
        : const <BillPendingOrderOption>[];

    final primaryAmount = _asInt(map['primaryDetectedAmountVnd']);
    final formattedPrimary =
        (map['primaryDetectedAmountFormatted'] ?? '').toString().trim();

    return BillVerificationResult(
      billSha256: (map['billSha256'] ?? '').toString().trim(),
      rawOcrSnippet: (map['rawOcrSnippet'] ?? '').toString().trim(),
      detectedAmountsVnd: amounts,
      primaryDetectedAmountVnd: primaryAmount,
      primaryDetectedAmountFormatted: formattedPrimary.isNotEmpty
          ? formattedPrimary
          : (primaryAmount > 0 ? formatBillVndDigits(primaryAmount) : ''),
      amountMatched: map['amountMatched'] == true,
      matchedOrderId: (map['matchedOrderId'] ?? '').toString().trim(),
      matchedOrderCode: (map['matchedOrderCode'] ?? '').toString().trim(),
      matchedOrderPhone: (map['matchedOrderPhone'] ?? '').toString().trim(),
      matchedOrderAmountVnd: _asInt(map['matchedOrderAmountVnd']),
      orderCodeMatched: map['orderCodeMatched'] == true,
      multipleAmountMatches: map['multipleAmountMatches'] == true,
      matchingOrderIds: matchingIds,
      recipientCheckStatus:
          (map['recipientCheckStatus'] ?? 'not_configured').toString().trim(),
      recipientMatchDetail: (map['recipientMatchDetail'] ?? '').toString().trim(),
      isDuplicateBill: map['isDuplicateBill'] == true,
      duplicateRecordId: (map['duplicateRecordId'] ?? '').toString().trim(),
      duplicateOrderCode: (map['duplicateOrderCode'] ?? '').toString().trim(),
      duplicatePhone: (map['duplicatePhone'] ?? '').toString().trim(),
      duplicateAmount: (map['duplicateAmount'] ?? '').toString().trim(),
      duplicateVerifiedAt: _asInt(map['duplicateVerifiedAt']),
      pendingOrders: pending,
    );
  }
}

int _asInt(dynamic value) {
  if (value is int) return value;
  if (value is num) return value.toInt();
  if (value is String) return int.tryParse(value.trim()) ?? 0;
  return 0;
}

String formatBillVndDigits(int vnd) {
  if (vnd <= 0) return '0';
  final digits = vnd.toString();
  final buffer = StringBuffer();
  for (var i = 0; i < digits.length; i++) {
    if (i > 0 && (digits.length - i) % 3 == 0) {
      buffer.write('.');
    }
    buffer.write(digits[i]);
  }
  return buffer.toString();
}

String formatBillVnd(int vnd) => '${formatBillVndDigits(vnd)} đ';

String _formatTimestamp(int timestampMs) {
  if (timestampMs <= 0) return '';
  final dt = DateTime.fromMillisecondsSinceEpoch(timestampMs).toLocal();
  final dd = dt.day.toString().padLeft(2, '0');
  final mm = dt.month.toString().padLeft(2, '0');
  final hh = dt.hour.toString().padLeft(2, '0');
  final min = dt.minute.toString().padLeft(2, '0');
  return '$dd/$mm/${dt.year} $hh:$min';
}

Future<bool?> showBillVerifySheet(
  BuildContext context, {
  required BillVerificationResult result,
  MethodChannel channel = const MethodChannel('call_log_manager'),
}) {
  return showModalBottomSheet<bool>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    builder: (_) => BillVerifySheet(result: result, channel: channel),
  );
}

class BillVerifySheet extends StatefulWidget {
  const BillVerifySheet({
    super.key,
    required this.result,
    this.channel = const MethodChannel('call_log_manager'),
  });

  final BillVerificationResult result;
  final MethodChannel channel;

  @override
  State<BillVerifySheet> createState() => _BillVerifySheetState();
}

class _BillVerifySheetState extends State<BillVerifySheet> {
  String? _selectedOrderId;
  bool _submitting = false;
  String? _submitError;

  @override
  void initState() {
    super.initState();
    _selectedOrderId = _resolveInitialOrderId();
  }

  String? _resolveInitialOrderId() {
    final orders = widget.result.pendingOrders;
    if (orders.isEmpty) return null;
    final matchedId = widget.result.matchedOrderId;
    if (matchedId.isNotEmpty && orders.any((o) => o.id == matchedId)) {
      return matchedId;
    }
    return orders.first.id;
  }

  BillPendingOrderOption? get _selectedOrder {
    final id = _selectedOrderId;
    if (id == null) return null;
    for (final option in widget.result.pendingOrders) {
      if (option.id == id) return option;
    }
    return null;
  }

  Future<void> _onConfirmPressed() async {
    final orderId = _selectedOrderId;
    if (orderId == null || _submitting) return;

    if (widget.result.isDuplicateBill) {
      final overrideApproved = await showDialog<bool>(
        context: context,
        builder: (dialogContext) => AlertDialog(
          key: const ValueKey('bill_verify_duplicate_override_dialog'),
          title: Row(
            children: [
              Icon(Icons.warning_amber_rounded, color: Colors.red.shade700),
              const SizedBox(width: 8),
              const Expanded(
                child: Text(
                  'Xác nhận dùng lại ảnh bill trùng?',
                  style: TextStyle(fontSize: 16),
                ),
              ),
            ],
          ),
          content: SingleChildScrollView(
            child: Text(
              'CẢNH BÁO: Ảnh bill này đã từng dùng để xác nhận cho đơn '
              '${widget.result.duplicateTargetLabel}.\n\n'
              'Bạn có chắc chắn vẫn muốn khớp biên lai này cho đơn đang chọn không?',
            ),
          ),
          actions: [
            TextButton(
              key: const ValueKey('bill_verify_duplicate_cancel'),
              onPressed: () => Navigator.of(dialogContext).pop(false),
              child: const Text('Hủy'),
            ),
            FilledButton(
              key: const ValueKey('bill_verify_duplicate_override_confirm'),
              style: FilledButton.styleFrom(backgroundColor: Colors.red.shade700),
              onPressed: () => Navigator.of(dialogContext).pop(true),
              child: const Text('Vẫn xác nhận'),
            ),
          ],
        ),
      );
      if (overrideApproved != true || !mounted) return;
    }

    setState(() {
      _submitting = true;
      _submitError = null;
    });
    try {
      final confirmed = await widget.channel.invokeMethod<bool>(
        'confirmPaymentWithBillHash',
        {
          'id': orderId,
          'billSha256': widget.result.billSha256,
        },
      );
      if (!mounted) return;
      if (confirmed == true) {
        Navigator.of(context).pop(true);
      } else {
        setState(() {
          _submitting = false;
          _submitError = 'Không tìm thấy đơn chờ để cập nhật trạng thái.';
        });
      }
    } catch (error) {
      if (!mounted) return;
      setState(() {
        _submitting = false;
        _submitError = 'Không thể xác nhận biên lai: $error';
      });
    }
  }

  Widget _buildStatusRow({
    required Key key,
    required IconData icon,
    required Color accentColor,
    required Color backgroundColor,
    required Color borderColor,
    required String label,
    required String title,
    String? subtitle,
    Widget? badge,
  }) {
    return Container(
      key: key,
      width: double.infinity,
      padding: const EdgeInsets.all(10),
      decoration: BoxDecoration(
        color: backgroundColor,
        borderRadius: BorderRadius.circular(10),
        border: Border.all(color: borderColor),
      ),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Icon(icon, size: 20, color: accentColor),
          const SizedBox(width: 10),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  label,
                  style: TextStyle(
                    fontSize: 11.5,
                    fontWeight: FontWeight.w600,
                    color: Colors.grey.shade700,
                  ),
                ),
                const SizedBox(height: 2),
                Text(
                  title,
                  style: TextStyle(
                    fontSize: 13.5,
                    fontWeight: FontWeight.w700,
                    color: accentColor,
                  ),
                ),
                if (subtitle != null && subtitle.isNotEmpty) ...[
                  const SizedBox(height: 2),
                  Text(
                    subtitle,
                    style: TextStyle(
                      fontSize: 12,
                      color: Colors.grey.shade800,
                    ),
                  ),
                ],
                if (badge != null) ...[
                  const SizedBox(height: 6),
                  badge,
                ],
              ],
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildAmountRow() {
    final res = widget.result;
    if (res.amountMatched) {
      final orderLabel = res.matchedOrderCode.isNotEmpty
          ? 'Đơn ${res.matchedOrderCode}'
          : (res.matchedOrderPhone.isNotEmpty
                ? 'SĐT ${res.matchedOrderPhone}'
                : 'Đơn chờ khớp số tiền');
      final subtitleParts = <String>[];
      if (res.multipleAmountMatches) {
        subtitleParts.add('Có nhiều đơn cùng số tiền — kiểm tra kỹ đơn được chọn');
      } else {
        subtitleParts.add('Khớp chính xác với $orderLabel');
      }
      return _buildStatusRow(
        key: const ValueKey('bill_verify_amount_row'),
        icon: Icons.check_circle_outline,
        accentColor: Colors.green.shade800,
        backgroundColor: Colors.green.shade50,
        borderColor: Colors.green.shade200,
        label: '1. Số tiền',
        title: 'Khớp ${formatBillVnd(res.primaryDetectedAmountVnd)}',
        subtitle: subtitleParts.join(' · '),
        badge: Wrap(
          spacing: 6,
          runSpacing: 4,
          children: [
            Container(
              padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
              decoration: BoxDecoration(
                color: Colors.green.shade700,
                borderRadius: BorderRadius.circular(12),
              ),
              child: Text(
                res.orderCodeMatched && res.matchedOrderCode.isNotEmpty
                    ? 'Khớp mã đơn ${res.matchedOrderCode}'
                    : orderLabel,
                style: const TextStyle(
                  color: Colors.white,
                  fontSize: 11,
                  fontWeight: FontWeight.w600,
                ),
              ),
            ),
          ],
        ),
      );
    }

    if (res.primaryDetectedAmountVnd > 0) {
      final mismatchDetail = res.orderCodeMatched && res.matchedOrderCode.isNotEmpty
          ? 'Đọc được mã đơn ${res.matchedOrderCode} nhưng số tiền đơn là ${formatBillVnd(res.matchedOrderAmountVnd)}'
          : 'Không có đơn Chờ chuyển nào khớp đúng số tiền này';
      return _buildStatusRow(
        key: const ValueKey('bill_verify_amount_row'),
        icon: Icons.warning_amber_rounded,
        accentColor: Colors.orange.shade900,
        backgroundColor: Colors.orange.shade50,
        borderColor: Colors.orange.shade300,
        label: '1. Số tiền',
        title: 'Đọc được ${formatBillVnd(res.primaryDetectedAmountVnd)} · Chưa khớp đơn',
        subtitle: mismatchDetail,
      );
    }

    return _buildStatusRow(
      key: const ValueKey('bill_verify_amount_row'),
      icon: Icons.error_outline,
      accentColor: Colors.red.shade800,
      backgroundColor: Colors.red.shade50,
      borderColor: Colors.red.shade200,
      label: '1. Số tiền',
      title: 'Không đọc được số tiền trên ảnh bill',
      subtitle: 'Hãy kiểm tra lại ảnh biên lai hoặc chọn đơn thủ công bên dưới.',
    );
  }

  Widget _buildRecipientRow() {
    final res = widget.result;
    switch (res.recipientCheckStatus) {
      case 'matched':
        return _buildStatusRow(
          key: const ValueKey('bill_verify_recipient_row'),
          icon: Icons.verified_user_outlined,
          accentColor: Colors.green.shade800,
          backgroundColor: Colors.green.shade50,
          borderColor: Colors.green.shade200,
          label: '2. STK / Tên người nhận',
          title: 'Đúng tài khoản nhận tiền',
          subtitle: res.recipientMatchDetail.isNotEmpty
              ? res.recipientMatchDetail
              : 'Khớp thông tin tài khoản của bạn trên ảnh bill',
        );
      case 'mismatch':
        return _buildStatusRow(
          key: const ValueKey('bill_verify_recipient_row'),
          icon: Icons.gpp_bad_outlined,
          accentColor: Colors.red.shade800,
          backgroundColor: Colors.red.shade50,
          borderColor: Colors.red.shade300,
          label: '2. STK / Tên người nhận',
          title: 'KHÔNG KHỚP tài khoản nhận!',
          subtitle: res.recipientMatchDetail.isNotEmpty
              ? res.recipientMatchDetail
              : 'Không thấy STK hoặc tên chủ tài khoản của bạn trong ảnh bill.',
        );
      default:
        return _buildStatusRow(
          key: const ValueKey('bill_verify_recipient_row'),
          icon: Icons.info_outline,
          accentColor: Colors.amber.shade900,
          backgroundColor: Colors.amber.shade50,
          borderColor: Colors.amber.shade300,
          label: '2. STK / Tên người nhận',
          title: 'Chưa cấu hình tài khoản nhận',
          subtitle: 'Vào mục Tài khoản QR Zalo để thêm STK/tên giúp đối chiếu tự động.',
        );
    }
  }

  Widget _buildDuplicateRow() {
    final res = widget.result;
    if (res.isDuplicateBill) {
      final timeText = _formatTimestamp(res.duplicateVerifiedAt);
      final extraParts = <String>[];
      if (res.duplicateAmount.isNotEmpty) {
        extraParts.add('Số tiền: ${res.duplicateAmount} đ');
      }
      if (timeText.isNotEmpty) {
        extraParts.add('Lúc: $timeText');
      }
      return _buildStatusRow(
        key: const ValueKey('bill_verify_duplicate_row'),
        icon: Icons.dangerous_outlined,
        accentColor: Colors.red.shade800,
        backgroundColor: Colors.red.shade50,
        borderColor: Colors.red.shade400,
        label: '3. Chống trùng ảnh Bill',
        title: 'CẢNH BÁO: Ảnh bill đã dùng cho đơn ${res.duplicateTargetLabel}!',
        subtitle: extraParts.isNotEmpty
            ? extraParts.join(' · ')
            : 'Ảnh chụp màn hình này trùng mã băm SHA-256 với biên lai đã xác nhận trước đó.',
      );
    }

    final shortHash = res.billSha256.length >= 12
        ? 'Mã ảnh SHA-256: ${res.billSha256.substring(0, 12)}…'
        : 'Chưa từng xuất hiện trong lịch sử đối soát';
    return _buildStatusRow(
      key: const ValueKey('bill_verify_duplicate_row'),
      icon: Icons.fingerprint,
      accentColor: Colors.green.shade800,
      backgroundColor: Colors.green.shade50,
      borderColor: Colors.green.shade200,
      label: '3. Chống trùng ảnh Bill',
      title: 'Ảnh bill mới hợp lệ',
      subtitle: shortHash,
    );
  }

  @override
  Widget build(BuildContext context) {
    final media = MediaQuery.of(context);
    final bottomInset = media.viewInsets.bottom;
    final availableHeight =
        (media.size.height - bottomInset - media.padding.top).clamp(
          200.0,
          media.size.height * 0.90,
        );
    final orders = widget.result.pendingOrders;
    final selected = _selectedOrder;

    return Padding(
      padding: EdgeInsets.only(bottom: bottomInset),
      child: ConstrainedBox(
        constraints: BoxConstraints(maxHeight: availableHeight),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 12, 8, 6),
              child: Row(
                children: [
                  Icon(
                    Icons.document_scanner_outlined,
                    color: widget.result.isDuplicateBill
                        ? Colors.red.shade700
                        : Colors.teal.shade700,
                  ),
                  const SizedBox(width: 8),
                  const Expanded(
                    child: Text(
                      'Kiểm tra ảnh Bill chuyển khoản',
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontSize: 16,
                        fontWeight: FontWeight.bold,
                      ),
                    ),
                  ),
                  IconButton(
                    visualDensity: VisualDensity.compact,
                    onPressed: _submitting ? null : () => Navigator.of(context).pop(false),
                    icon: const Icon(Icons.close),
                  ),
                ],
              ),
            ),
            const Divider(height: 1),
            Flexible(
              child: SingleChildScrollView(
                padding: const EdgeInsets.fromLTRB(16, 10, 16, 12),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    _buildAmountRow(),
                    const SizedBox(height: 8),
                    _buildRecipientRow(),
                    const SizedBox(height: 8),
                    _buildDuplicateRow(),
                    const SizedBox(height: 12),
                    Text(
                      'Đơn chờ cần khớp (${orders.length})',
                      style: const TextStyle(
                        fontSize: 13,
                        fontWeight: FontWeight.w700,
                      ),
                    ),
                    const SizedBox(height: 6),
                    if (orders.isEmpty)
                      Container(
                        width: double.infinity,
                        padding: const EdgeInsets.all(10),
                        decoration: BoxDecoration(
                          color: Colors.grey.shade100,
                          borderRadius: BorderRadius.circular(8),
                          border: Border.all(color: Colors.grey.shade300),
                        ),
                        child: const Text(
                          'Hiện không có đơn nào ở trạng thái Chờ chuyển để khớp.',
                          style: TextStyle(fontSize: 12.5),
                        ),
                      )
                    else
                      DropdownButtonFormField<String>(
                        key: const ValueKey('bill_verify_order_selector'),
                        value: _selectedOrderId,
                        isExpanded: true,
                        decoration: const InputDecoration(
                          isDense: true,
                          border: OutlineInputBorder(),
                          contentPadding: EdgeInsets.symmetric(
                            horizontal: 10,
                            vertical: 10,
                          ),
                        ),
                        items: orders.map((order) {
                          final isAutoMatch =
                              order.id == widget.result.matchedOrderId &&
                              widget.result.amountMatched;
                          return DropdownMenuItem<String>(
                            value: order.id,
                            child: Text(
                              isAutoMatch
                                  ? '★ ${order.displayLabel}'
                                  : order.displayLabel,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: TextStyle(
                                fontSize: 13,
                                fontWeight: isAutoMatch
                                    ? FontWeight.w700
                                    : FontWeight.normal,
                              ),
                            ),
                          );
                        }).toList(),
                        onChanged: _submitting
                            ? null
                            : (nextId) => setState(() => _selectedOrderId = nextId),
                      ),
                    if (selected != null &&
                        widget.result.primaryDetectedAmountVnd > 0 &&
                        selected.amountVnd > 0 &&
                        selected.amountVnd != widget.result.primaryDetectedAmountVnd) ...[
                      const SizedBox(height: 6),
                      Text(
                        'Lưu ý: Đơn đang chọn có số tiền ${selected.displayAmount}, khác số tiền đọc trên bill (${formatBillVnd(widget.result.primaryDetectedAmountVnd)}).',
                        style: TextStyle(
                          fontSize: 12,
                          color: Colors.orange.shade900,
                          fontWeight: FontWeight.w500,
                        ),
                      ),
                    ],
                    if (_submitError != null) ...[
                      const SizedBox(height: 8),
                      Text(
                        _submitError!,
                        style: TextStyle(
                          fontSize: 12.5,
                          color: Colors.red.shade700,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                    ],
                  ],
                ),
              ),
            ),
            const Divider(height: 1),
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 10, 16, 12),
              child: SizedBox(
                width: double.infinity,
                child: FilledButton.icon(
                  key: const ValueKey('bill_verify_confirm_button'),
                  onPressed: (_submitting || _selectedOrderId == null)
                      ? null
                      : _onConfirmPressed,
                  style: FilledButton.styleFrom(
                    backgroundColor: widget.result.isDuplicateBill
                        ? Colors.red.shade700
                        : Colors.teal.shade700,
                    padding: const EdgeInsets.symmetric(
                      horizontal: 14,
                      vertical: 12,
                    ),
                  ),
                  icon: _submitting
                      ? const SizedBox(
                          width: 16,
                          height: 16,
                          child: CircularProgressIndicator(
                            strokeWidth: 2,
                            color: Colors.white,
                          ),
                        )
                      : Icon(
                          widget.result.isDuplicateBill
                              ? Icons.warning_amber_rounded
                              : Icons.check_circle_outline,
                          size: 18,
                        ),
                  label: Text(
                    _submitting
                        ? 'Đang xác nhận...'
                        : 'Khớp biên lai & Chuyển sang Đã nhận',
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}
