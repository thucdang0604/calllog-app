import 'dart:convert';
import 'dart:io';
import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../services/shift_summary_service.dart';
import 'payment_reconciliation_screen.dart';

/// Formats digit-only VND input with dot thousand separators while typing.
class _VndThousandsInputFormatter extends TextInputFormatter {
  static final RegExp _nonDigitRegExp = RegExp(r'[^0-9]');
  static const int _maxDigits = 12;

  @override
  TextEditingValue formatEditUpdate(
    TextEditingValue oldValue,
    TextEditingValue newValue,
  ) {
    final rawText = newValue.text;
    final rawCursor = newValue.selection.extentOffset.clamp(0, rawText.length);
    final digitsBeforeCursor = rawText
        .substring(0, rawCursor)
        .replaceAll(_nonDigitRegExp, '')
        .length;

    var digits = rawText.replaceAll(_nonDigitRegExp, '');
    if (digits.length > _maxDigits) {
      digits = digits.substring(0, _maxDigits);
    }
    if (digits.isEmpty) {
      return const TextEditingValue(
        text: '',
        selection: TextSelection.collapsed(offset: 0),
      );
    }

    // Strip unnecessary leading zeros while keeping a single '0'.
    digits = digits.replaceFirst(RegExp(r'^0+(?=\d)'), '');

    final formatted = _groupThousands(digits);
    final clampedDigitsBefore = digitsBeforeCursor.clamp(0, digits.length);
    final targetOffset = _offsetForDigitCount(formatted, clampedDigitsBefore);

    return TextEditingValue(
      text: formatted,
      selection: TextSelection.collapsed(offset: targetOffset),
    );
  }

  static String _groupThousands(String digits) {
    final buffer = StringBuffer();
    for (var i = 0; i < digits.length; i++) {
      if (i > 0 && (digits.length - i) % 3 == 0) {
        buffer.write('.');
      }
      buffer.write(digits[i]);
    }
    return buffer.toString();
  }

  static int _offsetForDigitCount(String formatted, int digitCount) {
    if (digitCount <= 0) return 0;
    var seen = 0;
    for (var i = 0; i < formatted.length; i++) {
      final code = formatted.codeUnitAt(i);
      if (code >= 0x30 && code <= 0x39) {
        seen++;
        if (seen == digitCount) {
          return i + 1;
        }
      }
    }
    return formatted.length;
  }
}

class ShiftSummaryScreen extends StatefulWidget {
  const ShiftSummaryScreen({
    super.key,
    this.service,
    this.initialPeriod = ShiftPeriod.today,
    this.onShareCsv,
    this.tempDirectoryProvider,
  });

  final ShiftSummaryService? service;
  final ShiftPeriod initialPeriod;

  /// Optional custom CSV share handler (returns `true` if system share succeeded).
  final Future<bool> Function(String csv, String fileName, String? filePath)?
  onShareCsv;

  /// Optional temp directory provider for deterministic CSV file write testing.
  final Directory Function()? tempDirectoryProvider;

  @override
  State<ShiftSummaryScreen> createState() => _ShiftSummaryScreenState();
}

class _ShiftSummaryScreenState extends State<ShiftSummaryScreen> {
  static const MethodChannel _shareChannel = MethodChannel('call_log_manager');

  late final ShiftSummaryService _service;
  final TextEditingController _codController = TextEditingController();

  late ShiftPeriod _selectedPeriod;
  ShiftSummaryReport? _report;
  bool _isLoading = true;
  bool _showParcelBars = false;
  bool _isExportingCsv = false;
  String? _errorMessage;
  int _loadEpoch = 0;

  @override
  void initState() {
    super.initState();
    _service = widget.service ?? ShiftSummaryService();
    _selectedPeriod = widget.initialPeriod;
    _loadReport();
  }

  @override
  void dispose() {
    _codController.dispose();
    super.dispose();
  }

  bool get _hasEnteredCod => _codController.text.trim().isNotEmpty;

  int? get _enteredCodVnd =>
      _hasEnteredCod ? parsePaymentAmountVnd(_codController.text) : null;

  Future<void> _loadReport({bool showLoading = true}) async {
    final requestId = ++_loadEpoch;
    if (showLoading && mounted) {
      setState(() {
        _isLoading = true;
        _errorMessage = null;
      });
    }

    try {
      final report = await _service.loadReport(_selectedPeriod);
      if (!mounted || requestId != _loadEpoch) return;
      setState(() {
        _report = report;
        _isLoading = false;
        _errorMessage = null;
      });
    } catch (e) {
      if (!mounted || requestId != _loadEpoch) return;
      setState(() {
        _isLoading = false;
        _errorMessage = 'Không tải được dữ liệu tổng kết ca: $e';
      });
    }
  }

  void _selectPeriod(ShiftPeriod period) {
    if (period == _selectedPeriod && _report != null) return;
    setState(() {
      _selectedPeriod = period;
    });
    _loadReport(showLoading: _report == null);
  }

  Future<void> _copyZaloSummary() async {
    final report = _report;
    if (report == null) return;
    try {
      final summaryText = buildShiftTextSummary(
        report,
        totalAppCodVnd: _enteredCodVnd,
      );
      await Clipboard.setData(ClipboardData(text: summaryText));
      if (!mounted) return;
      _showSnackBar(
        'Đã sao chép tóm tắt ca — dán gửi Zalo ngay!',
        backgroundColor: Colors.green[700],
      );
    } catch (e) {
      if (!mounted) return;
      _showSnackBar(
        'Không sao chép được tóm tắt: $e',
        backgroundColor: Colors.red[700],
      );
    }
  }

  Future<void> _exportCsv() async {
    final report = _report;
    if (report == null || _isExportingCsv) return;
    setState(() => _isExportingCsv = true);

    try {
      final csv = buildShiftCsv(report, totalAppCodVnd: _enteredCodVnd);
      final now = report.generatedAt;
      final stamp =
          '${now.year}'
          '${now.month.toString().padLeft(2, '0')}'
          '${now.day.toString().padLeft(2, '0')}_'
          '${now.hour.toString().padLeft(2, '0')}'
          '${now.minute.toString().padLeft(2, '0')}';
      final fileName = 'quyet_toan_ca_$stamp.csv';

      String? writtenPath;
      try {
        final dir = widget.tempDirectoryProvider?.call() ?? Directory.systemTemp;
        final file = File('${dir.path}${Platform.pathSeparator}$fileName');
        file.writeAsBytesSync(utf8.encode(csv), flush: true);
        writtenPath = file.path;
      } catch (_) {
        writtenPath = null;
      }

      var shared = false;
      try {
        if (widget.onShareCsv != null) {
          shared = await widget.onShareCsv!(csv, fileName, writtenPath);
        } else {
          final result = await _shareChannel.invokeMethod<bool>('shareText', {
            'text': csv,
          });
          shared = result == true;
        }
      } catch (_) {
        shared = false;
      }

      if (shared) {
        if (!mounted) return;
        _showSnackBar(
          'Đã xuất bảng kê CSV ($fileName)',
          backgroundColor: Colors.green[700],
        );
      } else {
        await Clipboard.setData(ClipboardData(text: csv));
        if (!mounted) return;
        _showSnackBar(
          writtenPath != null
              ? 'Đã tạo $fileName & sao chép nội dung CSV vào bộ nhớ tạm'
              : 'Đã sao chép bảng kê CSV vào bộ nhớ tạm',
          backgroundColor: Colors.blue[700],
        );
      }
    } catch (e) {
      if (!mounted) return;
      _showSnackBar(
        'Không xuất được bảng kê CSV: $e',
        backgroundColor: Colors.red[700],
      );
    } finally {
      if (mounted) {
        setState(() => _isExportingCsv = false);
      }
    }
  }

  void _showSnackBar(String message, {Color? backgroundColor}) {
    ScaffoldMessenger.of(context)
      ..hideCurrentSnackBar()
      ..showSnackBar(
        SnackBar(
          content: Text(message),
          backgroundColor: backgroundColor,
          duration: const Duration(seconds: 2),
        ),
      );
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        toolbarHeight: 50,
        title: const Text(
          'Tổng kết ca & Nộp tiền',
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
          style: TextStyle(
            fontSize: 17,
            fontWeight: FontWeight.bold,
            color: Colors.white,
          ),
        ),
        backgroundColor: Colors.blue[700],
        foregroundColor: Colors.white,
        elevation: 2,
        actions: [
          IconButton(
            tooltip: 'Làm mới',
            icon: const Icon(Icons.refresh, color: Colors.white),
            onPressed: () => _loadReport(showLoading: false),
          ),
        ],
      ),
      body: RefreshIndicator(
        onRefresh: () => _loadReport(showLoading: false),
        child: ListView(
          physics: const AlwaysScrollableScrollPhysics(),
          keyboardDismissBehavior: ScrollViewKeyboardDismissBehavior.onDrag,
          padding: const EdgeInsets.fromLTRB(12, 10, 12, 24),
          children: [
            _buildPeriodSelector(),
            const SizedBox(height: 10),
            if (_isLoading && _report == null)
              const Padding(
                padding: EdgeInsets.symmetric(vertical: 48),
                child: Center(child: CircularProgressIndicator()),
              )
            else if (_errorMessage != null && _report == null)
              _buildErrorCard(_errorMessage!)
            else if (_report != null) ...[
              _buildKpiSection(_report!),
              const SizedBox(height: 12),
              _buildCashSettlementCard(_report!),
              const SizedBox(height: 12),
              _buildSevenDayChartCard(_report!),
              const SizedBox(height: 12),
              _buildExportCard(),
            ],
          ],
        ),
      ),
    );
  }

  Widget _buildPeriodSelector() {
    final report = _report;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Container(
          padding: const EdgeInsets.all(3),
          decoration: BoxDecoration(
            color: Colors.blueGrey.shade50,
            borderRadius: BorderRadius.circular(10),
            border: Border.all(color: Colors.blueGrey.shade100),
          ),
          child: Row(
            children: [
              _buildPeriodChip(
                key: const ValueKey('shift_period_today'),
                period: ShiftPeriod.today,
              ),
              const SizedBox(width: 4),
              _buildPeriodChip(
                key: const ValueKey('shift_period_7days'),
                period: ShiftPeriod.last7Days,
              ),
              const SizedBox(width: 4),
              _buildPeriodChip(
                key: const ValueKey('shift_period_month'),
                period: ShiftPeriod.thisMonth,
              ),
            ],
          ),
        ),
        if (report != null)
          Padding(
            padding: const EdgeInsets.only(top: 6, left: 2, right: 2),
            child: Row(
              children: [
                Icon(
                  Icons.calendar_today_outlined,
                  size: 13,
                  color: Colors.grey[600],
                ),
                const SizedBox(width: 5),
                Expanded(
                  child: Text(
                    'Kỳ đang xem: ${report.period.label} (${report.formattedDateRange})',
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(fontSize: 12, color: Colors.grey[700]),
                  ),
                ),
              ],
            ),
          ),
      ],
    );
  }

  Widget _buildPeriodChip({
    required Key key,
    required ShiftPeriod period,
  }) {
    final selected = _selectedPeriod == period;
    return Expanded(
      child: Material(
        color: selected ? Colors.blue[700] : Colors.transparent,
        borderRadius: BorderRadius.circular(8),
        child: InkWell(
          key: key,
          borderRadius: BorderRadius.circular(8),
          onTap: () => _selectPeriod(period),
          child: Padding(
            padding: const EdgeInsets.symmetric(vertical: 8, horizontal: 6),
            child: FittedBox(
              fit: BoxFit.scaleDown,
              child: Text(
                period.label,
                maxLines: 1,
                style: TextStyle(
                  fontSize: 13,
                  fontWeight: FontWeight.w700,
                  color: selected ? Colors.white : Colors.blueGrey[800],
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildErrorCard(String message) {
    return Card(
      color: Colors.red.shade50,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(10),
        side: BorderSide(color: Colors.red.shade200),
      ),
      child: Padding(
        padding: const EdgeInsets.all(14),
        child: Column(
          children: [
            Text(
              message,
              style: TextStyle(color: Colors.red.shade900, fontSize: 13),
            ),
            const SizedBox(height: 8),
            ElevatedButton(
              onPressed: () => _loadReport(showLoading: true),
              child: const Text('Thử lại'),
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildKpiSection(ShiftSummaryReport report) {
    return Column(
      children: [
        Row(
          children: [
            Expanded(
              child: _KpiTile(
                key: const ValueKey('kpi_scanned_parcels'),
                icon: Icons.qr_code_2,
                color: Colors.purple,
                label: 'Kiện đã quét',
                value: '${report.scannedParcelsCount}',
                subtitle: 'mã vận đơn',
              ),
            ),
            const SizedBox(width: 8),
            Expanded(
              child: _KpiTile(
                key: const ValueKey('kpi_delivery_calls'),
                icon: Icons.phone_in_talk_outlined,
                color: Colors.blue,
                label: 'Cuộc gọi giao hàng',
                value: '${report.deliveryCallsCount}',
                subtitle: report.callLogPermissionMissing
                    ? 'Chưa cấp quyền nhật ký'
                    : 'cuộc gọi trong kỳ',
              ),
            ),
          ],
        ),
        const SizedBox(height: 8),
        Row(
          children: [
            Expanded(
              child: _KpiTile(
                key: const ValueKey('kpi_confirmed_transfer'),
                icon: Icons.account_balance_wallet_outlined,
                color: Colors.green,
                label: 'Đã vào TK',
                value: formatVndAmount(report.confirmedTransferVnd),
                subtitle: '${report.confirmedTransferCount} đơn đã nhận/xong',
              ),
            ),
            const SizedBox(width: 8),
            Expanded(
              child: _KpiTile(
                key: const ValueKey('kpi_pending_transfer'),
                icon: Icons.hourglass_top_rounded,
                color: Colors.orange,
                label: 'Khách chờ CK',
                value: formatVndAmount(report.pendingTransferVnd),
                subtitle: '${report.pendingTransferCount} đơn chờ tiền',
              ),
            ),
          ],
        ),
        const SizedBox(height: 8),
        Container(
          key: const ValueKey('kpi_zero_orders'),
          width: double.infinity,
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
          decoration: BoxDecoration(
            color: Colors.teal.shade50.withValues(alpha: 0.7),
            borderRadius: BorderRadius.circular(10),
            border: Border.all(color: Colors.teal.shade200),
          ),
          child: Row(
            children: [
              Container(
                padding: const EdgeInsets.all(6),
                decoration: BoxDecoration(
                  color: Colors.teal.shade100,
                  borderRadius: BorderRadius.circular(8),
                ),
                child: Icon(
                  Icons.local_offer_outlined,
                  size: 18,
                  color: Colors.teal.shade800,
                ),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      'Đơn 0đ',
                      style: TextStyle(
                        fontSize: 12,
                        fontWeight: FontWeight.w600,
                        color: Colors.teal.shade900,
                      ),
                    ),
                    Text(
                      'Tổng ${report.totalTrackableOrdersCount} đơn đối soát trong kỳ',
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(fontSize: 11, color: Colors.grey[700]),
                    ),
                  ],
                ),
              ),
              const SizedBox(width: 8),
              Text(
                '${report.zeroOrderCount} đơn',
                style: TextStyle(
                  fontSize: 16,
                  fontWeight: FontWeight.bold,
                  color: Colors.teal.shade800,
                ),
              ),
            ],
          ),
        ),
      ],
    );
  }

  Widget _buildCashSettlementCard(ShiftSummaryReport report) {
    final codVnd = _enteredCodVnd ?? 0;
    final settlement = calculateCashSettlement(
      codVnd,
      report.confirmedTransferVnd,
    );

    return Card(
      elevation: 1.5,
      margin: EdgeInsets.zero,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(12),
        side: BorderSide(color: Colors.blue.shade100),
      ),
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(
                  Icons.calculate_outlined,
                  size: 19,
                  color: Colors.blue[800],
                ),
                const SizedBox(width: 6),
                Expanded(
                  child: Text(
                    'Máy tính tiền mặt nộp trạm',
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      fontSize: 14.5,
                      fontWeight: FontWeight.bold,
                      color: Colors.blue[900],
                    ),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 10),
            TextField(
              key: const ValueKey('shift_cod_input'),
              controller: _codController,
              keyboardType: TextInputType.number,
              inputFormatters: [_VndThousandsInputFormatter()],
              onChanged: (_) => setState(() {}),
              decoration: InputDecoration(
                isDense: true,
                labelText: 'Tổng COD trên app hãng (đ)',
                hintText: 'VD: 3.500.000',
                prefixIcon: const Icon(Icons.payments_outlined, size: 19),
                suffixIcon: _hasEnteredCod
                    ? IconButton(
                        tooltip: 'Xóa số tiền',
                        icon: const Icon(Icons.clear, size: 18),
                        onPressed: () {
                          _codController.clear();
                          setState(() {});
                        },
                      )
                    : null,
                border: const OutlineInputBorder(),
              ),
            ),
            const SizedBox(height: 10),
            _buildSettlementLine(
              label: 'Tổng COD app hãng',
              value: formatVndAmount(settlement.totalAppCodVnd),
              valueColor: Colors.blueGrey[900],
            ),
            const SizedBox(height: 4),
            _buildSettlementLine(
              label: 'Trừ tiền khách đã CK (${report.period.label})',
              value: '- ${formatVndAmount(report.confirmedTransferVnd)}',
              valueColor: Colors.green[800],
            ),
            const Divider(height: 16),
            _buildSettlementHighlight(settlement),
          ],
        ),
      ),
    );
  }

  Widget _buildSettlementLine({
    required String label,
    required String value,
    Color? valueColor,
  }) {
    return Row(
      children: [
        Expanded(
          child: Text(
            label,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: TextStyle(fontSize: 12.5, color: Colors.grey[700]),
          ),
        ),
        const SizedBox(width: 8),
        Text(
          value,
          style: TextStyle(
            fontSize: 13,
            fontWeight: FontWeight.w600,
            color: valueColor ?? Colors.black87,
          ),
        ),
      ],
    );
  }

  Widget _buildSettlementHighlight(CashSettlementResult settlement) {
    if (!_hasEnteredCod) {
      return Container(
        key: const ValueKey('shift_cash_settlement_result'),
        width: double.infinity,
        padding: const EdgeInsets.all(10),
        decoration: BoxDecoration(
          color: Colors.grey.shade100,
          borderRadius: BorderRadius.circular(8),
        ),
        child: Text(
          'Nhập tổng COD trên app giao hàng để tự động trừ phần khách đã chuyển khoản.',
          style: TextStyle(fontSize: 12, color: Colors.grey[700]),
        ),
      );
    }

    switch (settlement.status) {
      case CashSettlementStatus.needSubmitCash:
        return Container(
          key: const ValueKey('shift_cash_settlement_result'),
          width: double.infinity,
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
          decoration: BoxDecoration(
            color: Colors.blue.shade50,
            borderRadius: BorderRadius.circular(10),
            border: Border.all(color: Colors.blue.shade300),
          ),
          child: Row(
            children: [
              Expanded(
                child: Text(
                  'Tiền mặt cần nộp trạm',
                  maxLines: 2,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    fontSize: 13.5,
                    fontWeight: FontWeight.bold,
                    color: Colors.blue[900],
                  ),
                ),
              ),
              const SizedBox(width: 8),
              Flexible(
                child: FittedBox(
                  fit: BoxFit.scaleDown,
                  alignment: Alignment.centerRight,
                  child: Text(
                    formatVndAmount(settlement.cashToSubmitVnd),
                    style: TextStyle(
                      fontSize: 18,
                      fontWeight: FontWeight.w800,
                      color: Colors.blue[900],
                    ),
                  ),
                ),
              ),
            ],
          ),
        );
      case CashSettlementStatus.balanced:
        return Container(
          key: const ValueKey('shift_cash_settlement_result'),
          width: double.infinity,
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
          decoration: BoxDecoration(
            color: Colors.green.shade50,
            borderRadius: BorderRadius.circular(10),
            border: Border.all(color: Colors.green.shade300),
          ),
          child: Row(
            children: [
              Icon(Icons.check_circle, size: 18, color: Colors.green[700]),
              const SizedBox(width: 8),
              Expanded(
                child: Text(
                  'Tiền mặt cần nộp trạm (Khớp đủ)',
                  maxLines: 2,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    fontSize: 13,
                    fontWeight: FontWeight.bold,
                    color: Colors.green[900],
                  ),
                ),
              ),
              const SizedBox(width: 8),
              Text(
                '0 đ',
                style: TextStyle(
                  fontSize: 18,
                  fontWeight: FontWeight.w800,
                  color: Colors.green[800],
                ),
              ),
            ],
          ),
        );
      case CashSettlementStatus.transferExceedsCod:
        return Container(
          key: const ValueKey('shift_cash_settlement_result'),
          width: double.infinity,
          padding: const EdgeInsets.all(10),
          decoration: BoxDecoration(
            color: Colors.amber.shade50,
            borderRadius: BorderRadius.circular(10),
            border: Border.all(color: Colors.amber.shade400),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Icon(
                    Icons.warning_amber_rounded,
                    size: 18,
                    color: Colors.orange[900],
                  ),
                  const SizedBox(width: 6),
                  Expanded(
                    child: Text(
                      'Tiền CK vượt tổng COD ${formatVndAmount(settlement.excessTransferVnd)}',
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontSize: 13.5,
                        fontWeight: FontWeight.bold,
                        color: Colors.orange[900],
                      ),
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 4),
              Text(
                'Kiểm tra lại tổng COD đã nhập hoặc các đơn đã xác nhận chuyển khoản.',
                style: TextStyle(fontSize: 11.5, color: Colors.brown[700]),
              ),
            ],
          ),
        );
    }
  }

  Widget _buildSevenDayChartCard(ShiftSummaryReport report) {
    final series = report.dailySeries;
    final total7dVnd = series.fold<int>(0, (sum, p) => sum + p.confirmedVnd);
    final total7dParcels = series.fold<int>(0, (sum, p) => sum + p.parcelCount);
    final hasAnyData = _showParcelBars ? total7dParcels > 0 : total7dVnd > 0;

    return Card(
      elevation: 1.5,
      margin: EdgeInsets.zero,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(12),
        side: BorderSide(color: Colors.grey.shade200),
      ),
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(
                  Icons.bar_chart_rounded,
                  size: 19,
                  color: _showParcelBars
                      ? Colors.purple[700]
                      : Colors.green[700],
                ),
                const SizedBox(width: 6),
                const Expanded(
                  child: Text(
                    'Biểu đồ 7 ngày gần nhất',
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(fontSize: 14, fontWeight: FontWeight.bold),
                  ),
                ),
                const SizedBox(width: 6),
                _buildChartMetricToggle(),
              ],
            ),
            const SizedBox(height: 10),
            LayoutBuilder(
              builder: (context, constraints) {
                return SizedBox(
                  width: constraints.maxWidth,
                  height: 168,
                  child: CustomPaint(
                    key: const ValueKey('shift_7day_bar_chart'),
                    size: Size(constraints.maxWidth, 168),
                    painter: ShiftBarChartPainter(
                      points: series,
                      showParcels: _showParcelBars,
                      barColor: _showParcelBars
                          ? Colors.purple.shade300
                          : Colors.green.shade400,
                      todayBarColor: _showParcelBars
                          ? Colors.purple.shade700
                          : Colors.green.shade700,
                      gridColor: Colors.grey.shade300,
                      labelColor: Colors.blueGrey.shade700,
                      todayLabelColor: Colors.blueGrey.shade900,
                    ),
                  ),
                );
              },
            ),
            const SizedBox(height: 6),
            Text(
              hasAnyData
                  ? 'Tổng 7 ngày: ${formatVndAmount(total7dVnd)} CK · $total7dParcels kiện đã quét'
                  : 'Chưa có dữ liệu ${_showParcelBars ? 'kiện quét' : 'chuyển khoản'} trong 7 ngày qua',
              maxLines: 2,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(fontSize: 11.5, color: Colors.grey[700]),
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildChartMetricToggle() {
    return Container(
      padding: const EdgeInsets.all(2),
      decoration: BoxDecoration(
        color: Colors.grey.shade100,
        borderRadius: BorderRadius.circular(8),
        border: Border.all(color: Colors.grey.shade300),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          _buildChartToggleChip(
            key: const ValueKey('chart_metric_transfer'),
            label: 'Tiền CK',
            selected: !_showParcelBars,
            activeColor: Colors.green.shade700,
            onTap: () => setState(() => _showParcelBars = false),
          ),
          _buildChartToggleChip(
            key: const ValueKey('chart_metric_parcels'),
            label: 'Số kiện',
            selected: _showParcelBars,
            activeColor: Colors.purple.shade700,
            onTap: () => setState(() => _showParcelBars = true),
          ),
        ],
      ),
    );
  }

  Widget _buildChartToggleChip({
    required Key key,
    required String label,
    required bool selected,
    required Color activeColor,
    required VoidCallback onTap,
  }) {
    return GestureDetector(
      key: key,
      onTap: onTap,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
        decoration: BoxDecoration(
          color: selected ? activeColor : Colors.transparent,
          borderRadius: BorderRadius.circular(6),
        ),
        child: Text(
          label,
          style: TextStyle(
            fontSize: 11,
            fontWeight: FontWeight.w700,
            color: selected ? Colors.white : Colors.grey[700],
          ),
        ),
      ),
    );
  }

  Widget _buildExportCard() {
    return Card(
      elevation: 1.5,
      margin: EdgeInsets.zero,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(12),
        side: BorderSide(color: Colors.grey.shade200),
      ),
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(Icons.ios_share, size: 18, color: Colors.blue[800]),
                const SizedBox(width: 6),
                const Expanded(
                  child: Text(
                    'Xuất quyết toán cuối ca',
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(fontSize: 14, fontWeight: FontWeight.bold),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 10),
            Row(
              children: [
                Expanded(
                  child: FilledButton.icon(
                    key: const ValueKey('shift_copy_zalo_btn'),
                    onPressed: _copyZaloSummary,
                    style: FilledButton.styleFrom(
                      backgroundColor: Colors.blue[700],
                      padding: const EdgeInsets.symmetric(
                        horizontal: 8,
                        vertical: 11,
                      ),
                    ),
                    icon: const Icon(Icons.copy_all_rounded, size: 17),
                    label: const FittedBox(
                      fit: BoxFit.scaleDown,
                      child: Text(
                        'Copy tóm tắt Zalo',
                        maxLines: 1,
                        style: TextStyle(fontSize: 12.5),
                      ),
                    ),
                  ),
                ),
                const SizedBox(width: 8),
                Expanded(
                  child: OutlinedButton.icon(
                    key: const ValueKey('shift_export_csv_btn'),
                    onPressed: _isExportingCsv ? null : _exportCsv,
                    style: OutlinedButton.styleFrom(
                      foregroundColor: Colors.teal[800],
                      side: BorderSide(color: Colors.teal.shade400),
                      padding: const EdgeInsets.symmetric(
                        horizontal: 8,
                        vertical: 11,
                      ),
                    ),
                    icon: _isExportingCsv
                        ? const SizedBox(
                            width: 15,
                            height: 15,
                            child: CircularProgressIndicator(strokeWidth: 2),
                          )
                        : const Icon(Icons.table_view_outlined, size: 17),
                    label: const FittedBox(
                      fit: BoxFit.scaleDown,
                      child: Text(
                        'Xuất bảng kê CSV',
                        maxLines: 1,
                        style: TextStyle(fontSize: 12.5),
                      ),
                    ),
                  ),
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }
}

class _KpiTile extends StatelessWidget {
  const _KpiTile({
    super.key,
    required this.icon,
    required this.color,
    required this.label,
    required this.value,
    required this.subtitle,
  });

  final IconData icon;
  final MaterialColor color;
  final String label;
  final String value;
  final String subtitle;

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.all(10),
      decoration: BoxDecoration(
        color: color.shade50.withValues(alpha: 0.65),
        borderRadius: BorderRadius.circular(10),
        border: Border.all(color: color.shade200),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(icon, size: 16, color: color.shade700),
              const SizedBox(width: 5),
              Expanded(
                child: Text(
                  label,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    fontSize: 12,
                    fontWeight: FontWeight.w600,
                    color: color.shade900,
                  ),
                ),
              ),
            ],
          ),
          const SizedBox(height: 6),
          SizedBox(
            height: 24,
            child: Align(
              alignment: Alignment.centerLeft,
              child: FittedBox(
                fit: BoxFit.scaleDown,
                alignment: Alignment.centerLeft,
                child: Text(
                  value,
                  maxLines: 1,
                  style: TextStyle(
                    fontSize: 18,
                    fontWeight: FontWeight.w800,
                    color: color.shade900,
                  ),
                ),
              ),
            ),
          ),
          const SizedBox(height: 2),
          Text(
            subtitle,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: TextStyle(fontSize: 11, color: Colors.grey[700]),
          ),
        ],
      ),
    );
  }
}

/// Pure Flutter CustomPainter rendering the 7-day shift bar chart without external packages.
class ShiftBarChartPainter extends CustomPainter {
  const ShiftBarChartPainter({
    required this.points,
    required this.showParcels,
    required this.barColor,
    required this.todayBarColor,
    required this.gridColor,
    required this.labelColor,
    required this.todayLabelColor,
  });

  final List<ShiftDailyPoint> points;
  final bool showParcels;
  final Color barColor;
  final Color todayBarColor;
  final Color gridColor;
  final Color labelColor;
  final Color todayLabelColor;

  @override
  void paint(Canvas canvas, Size size) {
    if (points.isEmpty || size.width <= 0 || size.height <= 0) return;

    const topPadding = 22.0;
    const bottomLabelArea = 34.0;
    const horizontalPadding = 4.0;

    final chartHeight = math.max(16.0, size.height - topPadding - bottomLabelArea);
    final baselineY = topPadding + chartHeight;
    final usableWidth = math.max(1.0, size.width - horizontalPadding * 2);

    // Subtle horizontal guide lines (0%, 50%, 100%).
    final gridPaint = Paint()
      ..color = gridColor
      ..strokeWidth = 1.0;
    for (final ratio in const [0.0, 0.5, 1.0]) {
      final y = baselineY - chartHeight * ratio;
      canvas.drawLine(
        Offset(horizontalPadding, y),
        Offset(size.width - horizontalPadding, y),
        gridPaint,
      );
    }

    final values = points
        .map((p) => showParcels ? p.parcelCount : p.confirmedVnd)
        .toList(growable: false);
    final maxValue = values.fold<int>(0, math.max);

    final slotWidth = usableWidth / points.length;
    final barWidth = (slotWidth * 0.54).clamp(10.0, 32.0);

    for (var i = 0; i < points.length; i++) {
      final point = points[i];
      final value = values[i];
      final isToday = i == points.length - 1;
      final centerX = horizontalPadding + slotWidth * i + slotWidth / 2;

      final barHeight = maxValue > 0 && value > 0
          ? math.max(6.0, (value / maxValue) * chartHeight)
          : 3.0;
      final barRect = RRect.fromLTRBAndCorners(
        centerX - barWidth / 2,
        baselineY - barHeight,
        centerX + barWidth / 2,
        baselineY,
        topLeft: const Radius.circular(5),
        topRight: const Radius.circular(5),
      );

      final barPaint = Paint()
        ..color = value > 0
            ? (isToday ? todayBarColor : barColor)
            : gridColor.withValues(alpha: 0.7);
      canvas.drawRRect(barRect, barPaint);

      // Value label above non-zero bars.
      if (value > 0) {
        final valueText = showParcels ? '$value' : formatCompactVnd(value);
        _drawCenteredText(
          canvas,
          text: valueText,
          centerX: centerX,
          topY: math.max(0.0, baselineY - barHeight - 15),
          maxWidth: slotWidth - 2,
          style: TextStyle(
            fontSize: 9.5,
            fontWeight: isToday ? FontWeight.w800 : FontWeight.w600,
            color: isToday ? todayLabelColor : labelColor,
          ),
        );
      }

      // 2-line x-axis label: weekday on top, dd/MM underneath.
      _drawCenteredText(
        canvas,
        text: point.weekdayLabel,
        centerX: centerX,
        topY: baselineY + 4,
        maxWidth: slotWidth - 2,
        style: TextStyle(
          fontSize: 10.5,
          fontWeight: isToday ? FontWeight.w800 : FontWeight.w600,
          color: isToday ? todayLabelColor : labelColor,
        ),
      );
      _drawCenteredText(
        canvas,
        text: point.shortDate,
        centerX: centerX,
        topY: baselineY + 18,
        maxWidth: slotWidth - 2,
        style: TextStyle(
          fontSize: 9.5,
          fontWeight: isToday ? FontWeight.w700 : FontWeight.w400,
          color: isToday ? todayLabelColor : labelColor.withValues(alpha: 0.85),
        ),
      );
    }
  }

  void _drawCenteredText(
    Canvas canvas, {
    required String text,
    required double centerX,
    required double topY,
    required double maxWidth,
    required TextStyle style,
  }) {
    final painter = TextPainter(
      text: TextSpan(text: text, style: style),
      textAlign: TextAlign.center,
      textDirection: TextDirection.ltr,
      maxLines: 1,
      ellipsis: '…',
    )..layout(minWidth: 0, maxWidth: math.max(4.0, maxWidth));
    painter.paint(canvas, Offset(centerX - painter.width / 2, topY));
  }

  /// Compact VND representation for narrow bar labels (e.g. 1.2tr, 450k, 500đ).
  static String formatCompactVnd(int vnd) {
    if (vnd >= 1000000) {
      final millions = vnd / 1000000.0;
      final rounded = millions >= 10
          ? millions.round().toString()
          : millions.toStringAsFixed(1).replaceAll(RegExp(r'\.0$'), '');
      return '${rounded}tr';
    }
    if (vnd >= 1000) {
      final thousands = (vnd / 1000.0).round();
      return '${thousands}k';
    }
    return '$vnd';
  }

  @override
  bool shouldRepaint(covariant ShiftBarChartPainter oldDelegate) {
    if (oldDelegate.showParcels != showParcels ||
        oldDelegate.barColor != barColor ||
        oldDelegate.todayBarColor != todayBarColor ||
        oldDelegate.gridColor != gridColor ||
        oldDelegate.points.length != points.length) {
      return true;
    }
    for (var i = 0; i < points.length; i++) {
      final a = oldDelegate.points[i];
      final b = points[i];
      if (a.date != b.date ||
          a.confirmedVnd != b.confirmedVnd ||
          a.parcelCount != b.parcelCount) {
        return true;
      }
    }
    return false;
  }
}
