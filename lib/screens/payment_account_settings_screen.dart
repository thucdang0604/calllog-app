import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

class PaymentAccountSettingsScreen extends StatefulWidget {
  const PaymentAccountSettingsScreen({super.key});

  @override
  State<PaymentAccountSettingsScreen> createState() =>
      _PaymentAccountSettingsScreenState();
}

class _PaymentAccountSettingsScreenState
    extends State<PaymentAccountSettingsScreen> {
  static const MethodChannel _channel = MethodChannel('call_log_manager');
  static const int _samplePreviewAmountVnd = 50000;
  static const String _samplePreviewOrderCode = 'DONMAU';
  static const String _samplePreviewTransferMemo = '5678 - DONMAU - 14-30-05';

  final _accountNumberController = TextEditingController();
  final _accountNameController = TextEditingController();

  List<_BankOption> _banks = [];
  _BankOption? _selectedBank;
  bool _loading = true;
  bool _loadingBanks = false;
  bool _saving = false;
  bool _verified = false;
  bool _useOfflineDynamicVietQr = true;
  bool _prefillQrAmount = true;
  bool _previewLoaded = false;
  bool _loadingOfflinePreview = false;
  Uint8List? _offlinePreviewBytes;
  String? _offlinePreviewError;
  int _offlinePreviewRequestId = 0;
  Timer? _offlinePreviewDebounce;
  int _qrReloadToken = 0;
  String? _loadError;

  bool get _hasValidOfflinePreviewInputs {
    final bank = _selectedBank;
    final account = _accountNumberController.text.trim();
    return bank != null &&
        bank.bin.replaceAll(RegExp(r'\D'), '').length == 6 &&
        account.length >= 4 &&
        account.length <= 19;
  }

  String get _qrUrl {
    final bank = _selectedBank;
    final account = _accountNumberController.text.trim();
    final name = _accountNameController.text.trim();
    if (bank == null || account.isEmpty || name.isEmpty) return '';
    final bankId = Uri.encodeComponent(bank.bin);
    final encodedAccount = Uri.encodeComponent(account);
    final accountName = Uri.encodeQueryComponent(name);
    // Deliberately omit amount and transfer memo so online fallback remains a static QR.
    return 'https://img.vietqr.io/image/$bankId-$encodedAccount-qr_only.png'
        '?accountName=$accountName';
  }

  bool get _hasRequiredAccountInputs =>
      _selectedBank != null &&
      _accountNumberController.text.trim().length >= 4 &&
      _accountNumberController.text.trim().length <= 19 &&
      _accountNameController.text.trim().isNotEmpty;

  @override
  void initState() {
    super.initState();
    _loadBanksAndAccount();
  }

  @override
  void dispose() {
    _offlinePreviewDebounce?.cancel();
    _accountNumberController.dispose();
    _accountNameController.dispose();
    super.dispose();
  }

  void _invalidateVerification() {
    if (!mounted) return;
    setState(() {
      _verified = false;
      _previewLoaded = false;
      if (_useOfflineDynamicVietQr) {
        _offlinePreviewBytes = null;
        _offlinePreviewError = null;
      }
    });
    if (_useOfflineDynamicVietQr) {
      _scheduleOfflinePreview();
    }
  }

  void _scheduleOfflinePreview({bool immediate = false}) {
    _offlinePreviewDebounce?.cancel();
    if (!_useOfflineDynamicVietQr || !_hasValidOfflinePreviewInputs) {
      if (mounted) {
        setState(() {
          _loadingOfflinePreview = false;
          _offlinePreviewBytes = null;
          _offlinePreviewError = null;
        });
      }
      return;
    }
    if (immediate) {
      unawaited(_generateOfflinePreview());
    } else {
      _offlinePreviewDebounce = Timer(
        const Duration(milliseconds: 180),
        () => unawaited(_generateOfflinePreview()),
      );
    }
  }

  Future<void> _generateOfflinePreview() async {
    final bank = _selectedBank;
    final accountNumber = _accountNumberController.text.trim();
    final accountName = _accountNameController.text.trim();
    if (!_useOfflineDynamicVietQr ||
        bank == null ||
        bank.bin.replaceAll(RegExp(r'\D'), '').length != 6 ||
        accountNumber.length < 4 ||
        accountNumber.length > 19) {
      return;
    }

    final requestId = ++_offlinePreviewRequestId;
    if (mounted) {
      setState(() {
        _loadingOfflinePreview = true;
        _offlinePreviewError = null;
      });
    }

    try {
      final dynamic raw = await _channel.invokeMethod<dynamic>(
        'generateOfflineVietQrPreview',
        {
          'bankName': bank.name,
          'bankBin': bank.bin,
          'accountNumber': accountNumber,
          'accountName': accountName,
          'amountVnd': _prefillQrAmount ? _samplePreviewAmountVnd : 0,
          'prefillQrAmount': _prefillQrAmount,
          'orderCode': _samplePreviewOrderCode,
          'transferMemo': _samplePreviewTransferMemo,
        },
      );
      if (!mounted || requestId != _offlinePreviewRequestId) return;

      Uint8List? bytes;
      if (raw is Uint8List) {
        bytes = raw;
      } else if (raw is String && raw.trim().isNotEmpty) {
        bytes = _decodePreviewString(raw.trim());
      } else if (raw is Map) {
        final rawBase64 = raw['pngBase64']?.toString().trim() ?? '';
        final rawBytes = raw['bytes'];
        final rawPath = raw['filePath']?.toString().trim() ?? '';
        if (rawBase64.isNotEmpty) {
          bytes = base64Decode(rawBase64);
        } else if (rawBytes is Uint8List) {
          bytes = rawBytes;
        } else if (rawBytes is List) {
          bytes = Uint8List.fromList(rawBytes.cast<int>());
        } else if (rawPath.isNotEmpty) {
          final file = File(rawPath);
          if (await file.exists()) {
            bytes = await file.readAsBytes();
          }
        }
      }

      if (!mounted || requestId != _offlinePreviewRequestId) return;
      if (bytes != null && bytes.isNotEmpty) {
        setState(() {
          _offlinePreviewBytes = bytes;
          _loadingOfflinePreview = false;
          _offlinePreviewError = null;
          _previewLoaded = true;
        });
      } else {
        setState(() {
          _offlinePreviewBytes = null;
          _loadingOfflinePreview = false;
          _offlinePreviewError = 'Chưa tạo được xem trước VietQR offline.';
        });
      }
    } catch (_) {
      if (!mounted || requestId != _offlinePreviewRequestId) return;
      setState(() {
        _offlinePreviewBytes = null;
        _loadingOfflinePreview = false;
        _offlinePreviewError = 'Không thể tạo mã VietQR offline từ thông tin này.';
      });
    }
  }

  Uint8List? _decodePreviewString(String value) {
    try {
      return base64Decode(value);
    } catch (_) {
      return null;
    }
  }

  String _friendlyBankLoadError(Object error) {
    if (error is SocketException) {
      return 'Không có kết nối mạng để tải danh sách ngân hàng VietQR. '
          'Bạn vẫn xem được tài khoản đã lưu trên máy.';
    }
    if (error is TimeoutException) {
      return 'Kết nối tới máy chủ VietQR quá thời gian chờ. Vui lòng thử tải lại.';
    }
    return 'Chưa tải được danh sách ngân hàng từ VietQR. Vui lòng kiểm tra Internet rồi thử lại.';
  }

  Future<void> _loadBanksAndAccount({bool preserveInputs = false}) async {
    String savedBin = _selectedBank?.bin ?? '';

    if (!preserveInputs) {
      try {
        final saved = await _channel.invokeMapMethod<dynamic, dynamic>(
          'getPaymentAccountSettings',
        );
        if (!mounted) return;
        savedBin = saved?['bankBin']?.toString().trim() ?? '';
        final savedBankName = saved?['bankName']?.toString().trim() ?? '';
        final savedAccountNumber = saved?['accountNumber']?.toString() ?? '';
        final savedAccountName = saved?['accountName']?.toString() ?? '';
        final savedVerified = saved?['verified'] == true;
        final savedUseOffline = saved != null &&
                saved.containsKey('useOfflineDynamicVietQr')
            ? saved['useOfflineDynamicVietQr'] == true
            : true;
        final savedPrefillAmount = saved != null &&
                saved.containsKey('prefillQrAmount')
            ? saved['prefillQrAmount'] == true
            : true;
        final fallbackBank = savedBin.isNotEmpty
            ? _BankOption(
                name: savedBankName.isNotEmpty
                    ? savedBankName
                    : 'Ngân hàng BIN $savedBin',
                shortName: savedBankName.isNotEmpty ? savedBankName : savedBin,
                bin: savedBin,
              )
            : null;
        final hasLocalData =
            fallbackBank != null ||
            savedAccountNumber.trim().isNotEmpty ||
            savedAccountName.trim().isNotEmpty;

        setState(() {
          if (fallbackBank != null) {
            _selectedBank = fallbackBank;
          }
          _accountNumberController.text = savedAccountNumber;
          _accountNameController.text = savedAccountName;
          _verified = savedVerified;
          _useOfflineDynamicVietQr = savedUseOffline;
          _prefillQrAmount = savedPrefillAmount;
          if (hasLocalData) {
            _loading = false;
          }
        });
        if (savedUseOffline && _hasValidOfflinePreviewInputs) {
          _scheduleOfflinePreview(immediate: true);
        }
      } catch (_) {}
    }

    if (mounted) {
      setState(() {
        _loadingBanks = true;
        _loadError = null;
      });
    }

    HttpClient? client;
    try {
      client = HttpClient()..connectionTimeout = const Duration(seconds: 10);
      final request = await client
          .getUrl(Uri.https('api.vietqr.io', '/v2/banks'))
          .timeout(const Duration(seconds: 12));
      request.followRedirects = false;
      final response = await request.close().timeout(
        const Duration(seconds: 12),
      );
      if (response.statusCode < 200 || response.statusCode >= 300) {
        await response.drain<void>();
        throw const HttpException('Máy chủ danh sách ngân hàng trả lỗi.');
      }
      final body = await response
          .transform(utf8.decoder)
          .join()
          .timeout(const Duration(seconds: 12));
      client.close(force: true);
      client = null;

      final decoded = jsonDecode(body);
      final rawBanks = decoded is Map<String, dynamic> ? decoded['data'] : null;
      final banks = rawBanks is List
          ? rawBanks
                .whereType<Map>()
                .map((item) => _BankOption.fromMap(item))
                .where((bank) => bank.bin.isNotEmpty && bank.name.isNotEmpty)
                .toList()
          : <_BankOption>[];
      if (banks.isEmpty) {
        throw const FormatException('Danh sách ngân hàng trống.');
      }

      if (!mounted) return;
      final targetBin = _selectedBank?.bin ?? savedBin;
      setState(() {
        _banks = banks;
        _selectedBank = _findBankByBin(banks, targetBin) ?? _selectedBank;
        _loading = false;
        _loadingBanks = false;
        _loadError = null;
      });
      if (_useOfflineDynamicVietQr &&
          _offlinePreviewBytes == null &&
          _hasValidOfflinePreviewInputs) {
        _scheduleOfflinePreview(immediate: true);
      }
    } catch (error) {
      client?.close(force: true);
      if (!mounted) return;
      setState(() {
        _loading = false;
        _loadingBanks = false;
        _loadError = _friendlyBankLoadError(error);
      });
    }
  }

  Future<void> _chooseBank() async {
    if (_banks.isEmpty) {
      await _loadBanksAndAccount(preserveInputs: true);
      if (!mounted || _banks.isEmpty) return;
    }
    final selected = await showModalBottomSheet<_BankOption>(
      context: context,
      isScrollControlled: true,
      builder: (context) => _BankPicker(banks: _banks),
    );
    if (selected == null || !mounted) return;
    setState(() {
      _selectedBank = selected;
      _verified = false;
      _previewLoaded = false;
      _offlinePreviewBytes = null;
      _offlinePreviewError = null;
    });
    if (_useOfflineDynamicVietQr) {
      _scheduleOfflinePreview(immediate: true);
    }
  }

  void _onToggleOfflineDynamicVietQr(bool value) {
    setState(() {
      _useOfflineDynamicVietQr = value;
      if (value) {
        _offlinePreviewBytes = null;
        _offlinePreviewError = null;
      } else {
        _previewLoaded = false;
        _qrReloadToken++;
      }
    });
    if (value) {
      _scheduleOfflinePreview(immediate: true);
    }
  }

  void _onTogglePrefillQrAmount(bool value) {
    setState(() {
      _prefillQrAmount = value;
      _offlinePreviewBytes = null;
      _offlinePreviewError = null;
    });
    if (_useOfflineDynamicVietQr) {
      _scheduleOfflinePreview(immediate: true);
    }
  }

  Future<void> _save() async {
    final bank = _selectedBank;
    final accountNumber = _accountNumberController.text.trim();
    final accountName = _accountNameController.text.trim();
    if (bank == null ||
        accountNumber.length < 4 ||
        accountNumber.length > 19 ||
        accountName.isEmpty) {
      _showMessage('Hãy nhập ngân hàng, số tài khoản (4–19 ký tự) và tên chủ tài khoản.');
      return;
    }
    if (!_verified) {
      _showMessage('Hãy quét thử QR và xác nhận đúng tài khoản trước khi lưu.');
      return;
    }

    setState(() => _saving = true);
    try {
      await _channel.invokeMethod<bool>('savePaymentAccountSettings', {
        'bankName': bank.name,
        'bankBin': bank.bin,
        'bankId': bank.bin,
        'accountNumber': accountNumber,
        'accountName': accountName,
        'verified': true,
        'useOfflineDynamicVietQr': _useOfflineDynamicVietQr,
        'prefillQrAmount': _prefillQrAmount,
      });
      if (!mounted) return;
      _showMessage('Đã lưu tài khoản nhận tiền cho QR Zalo.');
      Navigator.of(context).pop(true);
    } catch (error) {
      _showMessage('Không lưu được tài khoản: $error');
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  _BankOption? _findBankByBin(List<_BankOption> banks, String bin) {
    for (final bank in banks) {
      if (bank.bin == bin) return bank;
    }
    return null;
  }

  void _showMessage(String message) {
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(message)));
  }

  Widget _buildOfflineQrPreviewBox() {
    if (!_hasValidOfflinePreviewInputs) {
      return const Center(
        child: Text(
          'Nhập đủ ngân hàng và số tài khoản để tạo mã VietQR offline.',
          textAlign: TextAlign.center,
        ),
      );
    }
    if (_loadingOfflinePreview) {
      return const Center(child: CircularProgressIndicator());
    }
    final bytes = _offlinePreviewBytes;
    if (bytes != null && bytes.isNotEmpty) {
      return Image.memory(
        bytes,
        key: const ValueKey('offline_vietqr_preview_image'),
        fit: BoxFit.contain,
        filterQuality: FilterQuality.none,
      );
    }
    return Center(
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(
              _offlinePreviewError ?? 'Chưa tạo được xem trước VietQR offline.',
              textAlign: TextAlign.center,
            ),
            const SizedBox(height: 8),
            OutlinedButton.icon(
              onPressed: () => _scheduleOfflinePreview(immediate: true),
              icon: const Icon(Icons.refresh, size: 16),
              label: const Text('Tạo lại QR offline'),
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildOnlineQrPreviewBox(String qrUrl) {
    if (qrUrl.isEmpty) {
      return const Center(
        child: Text('Nhập đủ thông tin để tạo QR xem trước.'),
      );
    }
    return Image.network(
      qrUrl,
      key: ValueKey('$qrUrl#$_qrReloadToken'),
      fit: BoxFit.contain,
      frameBuilder: (context, child, frame, synchronous) {
        if (frame != null && !_previewLoaded) {
          WidgetsBinding.instance.addPostFrameCallback((_) {
            if (mounted && !_previewLoaded) {
              setState(() => _previewLoaded = true);
            }
          });
        }
        return frame == null
            ? const Center(child: CircularProgressIndicator())
            : child;
      },
      errorBuilder: (_, __, ___) => Center(
        child: Padding(
          padding: const EdgeInsets.all(12),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              const Text(
                'Không tải được ảnh QR khi mất mạng.',
                textAlign: TextAlign.center,
              ),
              const SizedBox(height: 8),
              OutlinedButton.icon(
                onPressed: () {
                  setState(() {
                    _previewLoaded = false;
                    _qrReloadToken++;
                  });
                },
                icon: const Icon(Icons.refresh, size: 16),
                label: const Text('Tải lại QR'),
              ),
            ],
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final qrUrl = _qrUrl;
    final hasAnyAccountData =
        _selectedBank != null ||
        _accountNumberController.text.trim().isNotEmpty ||
        _accountNameController.text.trim().isNotEmpty;

    return Scaffold(
      appBar: AppBar(title: const Text('Tài khoản nhận chuyển khoản')),
      body: _loading
          ? const Center(child: CircularProgressIndicator())
          : (_loadError != null && !hasAnyAccountData && _banks.isEmpty)
          ? Center(
              child: Padding(
                padding: const EdgeInsets.all(24),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Icon(
                      Icons.wifi_off_rounded,
                      size: 44,
                      color: Colors.orange.shade700,
                    ),
                    const SizedBox(height: 12),
                    Text(_loadError!, textAlign: TextAlign.center),
                    const SizedBox(height: 14),
                    FilledButton.icon(
                      onPressed: _loadingBanks
                          ? null
                          : () {
                              setState(() {
                                _loading = true;
                                _loadError = null;
                              });
                              _loadBanksAndAccount();
                            },
                      icon: const Icon(Icons.refresh),
                      label: const Text('Thử tải lại'),
                    ),
                  ],
                ),
              ),
            )
          : ListView(
              padding: const EdgeInsets.fromLTRB(16, 12, 16, 28),
              children: [
                if (_loadError != null)
                  Container(
                    margin: const EdgeInsets.only(bottom: 12),
                    padding: const EdgeInsets.all(12),
                    decoration: BoxDecoration(
                      color: Colors.amber.shade50,
                      borderRadius: BorderRadius.circular(10),
                      border: Border.all(color: Colors.amber.shade300),
                    ),
                    child: Row(
                      children: [
                        Icon(
                          Icons.wifi_off_rounded,
                          color: Colors.amber.shade900,
                          size: 20,
                        ),
                        const SizedBox(width: 8),
                        Expanded(
                          child: Text(
                            _loadError!,
                            style: TextStyle(
                              fontSize: 12.5,
                              color: Colors.amber.shade900,
                            ),
                          ),
                        ),
                        const SizedBox(width: 8),
                        OutlinedButton.icon(
                          onPressed: _loadingBanks
                              ? null
                              : () =>
                                    _loadBanksAndAccount(preserveInputs: true),
                          icon: const Icon(Icons.refresh, size: 16),
                          label: const Text('Thử tải lại'),
                          style: OutlinedButton.styleFrom(
                            padding: const EdgeInsets.symmetric(
                              horizontal: 10,
                              vertical: 8,
                            ),
                            minimumSize: const Size(0, 36),
                          ),
                        ),
                      ],
                    ),
                  ),
                Text(
                  _useOfflineDynamicVietQr
                      ? (_prefillQrAmount
                            ? 'Tạo mã VietQR trực tiếp trên máy (chuẩn NAPAS EMVCo) tự điền sẵn số tiền & nội dung CK (4 số cuối SĐT - mã đơn - giờ) — chạy 100% offline.'
                            : 'Tạo mã VietQR offline kèm sẵn nội dung CK (4 số cuối SĐT - mã đơn - giờ) và in số tiền trên ảnh thẻ; khách tự nhập số tiền khi quét.')
                      : 'QR dùng khi chia sẻ qua Zalo. Mã tĩnh chỉ có ngân hàng và số tài khoản; khách tự nhập số tiền trong ứng dụng ngân hàng.',
                ),
                const SizedBox(height: 12),
                Card(
                  margin: EdgeInsets.zero,
                  color: Colors.teal.shade50,
                  elevation: 0,
                  shape: RoundedRectangleBorder(
                    borderRadius: BorderRadius.circular(10),
                    side: BorderSide(color: Colors.teal.shade200),
                  ),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      SwitchListTile(
                        key: const ValueKey('offline_dynamic_vietqr_switch'),
                        contentPadding: const EdgeInsets.symmetric(
                          horizontal: 12,
                          vertical: 4,
                        ),
                        value: _useOfflineDynamicVietQr,
                        onChanged: _onToggleOfflineDynamicVietQr,
                        title: const Text(
                          'Sinh mã VietQR Offline (không cần mạng)',
                          style: TextStyle(
                            fontSize: 13.5,
                            fontWeight: FontWeight.w700,
                          ),
                        ),
                        subtitle: const Text(
                          'Tạo mã ngay trên thiết bị (<50ms), tự ghi sẵn nội dung CK (4 số cuối SĐT - mã đơn - giờ) để dễ đối soát.',
                          style: TextStyle(fontSize: 12),
                        ),
                      ),
                      if (_useOfflineDynamicVietQr) ...[
                        Divider(height: 1, color: Colors.teal.shade200),
                        SwitchListTile(
                          key: const ValueKey('prefill_qr_amount_switch'),
                          contentPadding: const EdgeInsets.symmetric(
                            horizontal: 12,
                            vertical: 4,
                          ),
                          value: _prefillQrAmount,
                          onChanged: _onTogglePrefillQrAmount,
                          title: const Text(
                            'Tự điền sẵn số tiền vào mã QR',
                            style: TextStyle(
                              fontSize: 13.5,
                              fontWeight: FontWeight.w700,
                            ),
                          ),
                          subtitle: Text(
                            _prefillQrAmount
                                ? 'Khách quét là tự điền sẵn số tiền và nội dung chuyển khoản.'
                                : 'Vẫn tạo QR offline kèm nội dung CK & in số tiền lên ảnh thẻ; khách tự nhập số tiền khi quét.',
                            style: const TextStyle(fontSize: 12),
                          ),
                        ),
                      ],
                    ],
                  ),
                ),
                const SizedBox(height: 14),
                OutlinedButton.icon(
                  onPressed: _loadingBanks ? null : _chooseBank,
                  icon: const Icon(Icons.account_balance_outlined),
                  label: Text(
                    _selectedBank == null
                        ? (_loadingBanks
                              ? 'Đang tải danh sách ngân hàng...'
                              : 'Chọn ngân hàng')
                        : (_selectedBank!.shortName == _selectedBank!.name
                              ? _selectedBank!.name
                              : '${_selectedBank!.shortName} · ${_selectedBank!.name}'),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ),
                const SizedBox(height: 12),
                TextField(
                  controller: _accountNumberController,
                  keyboardType: TextInputType.text,
                  textCapitalization: TextCapitalization.characters,
                  inputFormatters: [
                    FilteringTextInputFormatter.allow(RegExp(r'[0-9A-Za-z]')),
                    LengthLimitingTextInputFormatter(19),
                  ],
                  onChanged: (_) => _invalidateVerification(),
                  decoration: const InputDecoration(
                    labelText: 'Số tài khoản',
                    hintText: '4–19 ký tự (hỗ trợ STK số đẹp / alias)',
                    border: OutlineInputBorder(),
                  ),
                ),
                const SizedBox(height: 12),
                TextField(
                  controller: _accountNameController,
                  textCapitalization: TextCapitalization.characters,
                  onChanged: (_) => _invalidateVerification(),
                  decoration: const InputDecoration(
                    labelText: 'Tên chủ tài khoản',
                    hintText: 'Ví dụ: NGUYEN VAN A',
                    border: OutlineInputBorder(),
                  ),
                ),
                const SizedBox(height: 18),
                Card(
                  child: Padding(
                    padding: const EdgeInsets.all(16),
                    child: Column(
                      children: [
                        Text(
                          _useOfflineDynamicVietQr
                              ? (_prefillQrAmount
                                    ? 'Xem trước VietQR Động Offline'
                                    : 'Xem trước VietQR Offline (không điền sẵn tiền)')
                              : 'Xem trước QR tĩnh',
                          style: const TextStyle(fontWeight: FontWeight.w600),
                        ),
                        const SizedBox(height: 8),
                        SizedBox(
                          width: 240,
                          height: 240,
                          child: _useOfflineDynamicVietQr
                              ? _buildOfflineQrPreviewBox()
                              : _buildOnlineQrPreviewBox(qrUrl),
                        ),
                        const SizedBox(height: 8),
                        Text(
                          '${_selectedBank?.name ?? 'Chưa chọn ngân hàng'}\n'
                          '${_accountNameController.text.trim()} · ${_accountNumberController.text.trim()}',
                          textAlign: TextAlign.center,
                        ),
                        const SizedBox(height: 8),
                        Text(
                          _useOfflineDynamicVietQr
                              ? (_prefillQrAmount
                                    ? 'Mẫu động 50.000 đ · $_samplePreviewTransferMemo (tự điền tiền & nội dung)'
                                    : 'Mẫu không điền sẵn tiền · Nội dung: $_samplePreviewTransferMemo (khách tự nhập số tiền)')
                              : 'Số tiền: không có sẵn',
                          textAlign: TextAlign.center,
                          style: TextStyle(
                            color: _useOfflineDynamicVietQr
                                ? Colors.teal.shade800
                                : Colors.green.shade800,
                            fontSize: 12.5,
                            fontWeight: FontWeight.w500,
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
                const SizedBox(height: 8),
                const Text(
                  'Ứng dụng không tra cứu chủ tài khoản tự động. Hãy mở ứng dụng ngân hàng, quét QR và kiểm tra tên người nhận cùng số tài khoản trước khi xác nhận.',
                ),
                CheckboxListTile(
                  value: _verified,
                  contentPadding: EdgeInsets.zero,
                  controlAffinity: ListTileControlAffinity.leading,
                  onChanged: !_hasRequiredAccountInputs || !_previewLoaded
                      ? null
                      : (value) => setState(() => _verified = value ?? false),
                  title: const Text('Tôi đã quét thử và xác nhận đúng tài khoản của mình.'),
                ),
                FilledButton.icon(
                  onPressed: _saving ? null : _save,
                  icon: _saving
                      ? const SizedBox(
                          width: 18,
                          height: 18,
                          child: CircularProgressIndicator(strokeWidth: 2),
                        )
                      : const Icon(Icons.save_outlined),
                  label: Text(_saving ? 'Đang lưu...' : 'Lưu tài khoản'),
                ),
              ],
            ),
    );
  }
}

class _BankOption {
  const _BankOption({
    required this.name,
    required this.shortName,
    required this.bin,
  });

  final String name;
  final String shortName;
  final String bin;

  factory _BankOption.fromMap(Map<dynamic, dynamic> map) => _BankOption(
    name: map['name']?.toString() ?? '',
    shortName: map['shortName']?.toString() ?? map['code']?.toString() ?? '',
    bin: map['bin']?.toString() ?? '',
  );
}

class _BankPicker extends StatefulWidget {
  const _BankPicker({required this.banks});

  final List<_BankOption> banks;

  @override
  State<_BankPicker> createState() => _BankPickerState();
}

class _BankPickerState extends State<_BankPicker> {
  final _searchController = TextEditingController();
  String _query = '';

  @override
  void dispose() {
    _searchController.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final query = _query.toLowerCase();
    final filtered = widget.banks.where((bank) {
      return bank.name.toLowerCase().contains(query) ||
          bank.shortName.toLowerCase().contains(query) ||
          bank.bin.contains(query);
    }).toList();
    return SafeArea(
      child: SizedBox(
        height: MediaQuery.of(context).size.height * 0.8,
        child: Column(
          children: [
            Padding(
              padding: const EdgeInsets.all(16),
              child: TextField(
                controller: _searchController,
                autofocus: true,
                decoration: const InputDecoration(
                  prefixIcon: Icon(Icons.search),
                  hintText: 'Tìm tên, mã hoặc BIN ngân hàng',
                  border: OutlineInputBorder(),
                ),
                onChanged: (value) => setState(() => _query = value.trim()),
              ),
            ),
            Expanded(
              child: ListView.builder(
                itemCount: filtered.length,
                itemBuilder: (context, index) {
                  final bank = filtered[index];
                  return ListTile(
                    title: Text(bank.name),
                    subtitle: Text('${bank.shortName} · BIN ${bank.bin}'),
                    onTap: () => Navigator.of(context).pop(bank),
                  );
                },
              ),
            ),
          ],
        ),
      ),
    );
  }
}
