import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

/// Preset banking or e-wallet app entry returned by `getBankNotifMatchConfig`.
class BankNotificationAppPreset {
  const BankNotificationAppPreset({
    required this.packageName,
    required this.name,
    required this.installed,
  });

  final String packageName;
  final String name;
  final bool installed;

  factory BankNotificationAppPreset.fromMap(Map<dynamic, dynamic> map) {
    final pkg = (map['packageName'] ?? '').toString().trim();
    final rawName = (map['name'] ?? '').toString().trim();
    return BankNotificationAppPreset(
      packageName: pkg,
      name: rawName.isEmpty ? pkg : rawName,
      installed: map['installed'] == true,
    );
  }
}

/// Fallback catalog matching Android `BankNotificationMatcher.BANK_APP_CATALOG`
/// when native presets are unavailable.
const List<BankNotificationAppPreset> kDefaultBankNotifPresets =
    <BankNotificationAppPreset>[
      BankNotificationAppPreset(
        packageName: 'vn.com.techcombank.bb.app',
        name: 'Techcombank',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'com.techcombank.mobile',
        name: 'Techcombank Mobile',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'com.VCB',
        name: 'Vietcombank',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'com.mbmobile',
        name: 'MBBank',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'com.vnpay.bidv',
        name: 'BIDV',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'mobile.acb.com.vn',
        name: 'ACB',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'com.vietinbank.ipay',
        name: 'VietinBank',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'com.vnpay.vpbankonline',
        name: 'VPBank',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'com.vpbank.neo',
        name: 'VPBank NEO',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'com.tpb.mb.gprsandroid',
        name: 'TPBank',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'src.com.sacombank',
        name: 'Sacombank',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'com.sacombank.ewallet',
        name: 'Sacombank Pay',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'com.vnpay.Agribank3g',
        name: 'Agribank',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'com.vib.myvib2',
        name: 'VIB',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'vn.com.ocb.omni',
        name: 'OCB',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'vn.com.msb.smartBanking',
        name: 'MSB',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'com.shb.mbanking',
        name: 'SHB',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'com.vnpay.hdbank',
        name: 'HDBank',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'com.vnpay.eximbank',
        name: 'Eximbank',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'xyz.be.cake',
        name: 'Cake',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'io.lifestyle.plus',
        name: 'Timo',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'com.mservice.momotransfer',
        name: 'MoMo',
        installed: false,
      ),
      BankNotificationAppPreset(
        packageName: 'vn.com.vng.zalopay',
        name: 'ZaloPay',
        installed: false,
      ),
    ];

final RegExp _nonDigitRegExp = RegExp(r'[^0-9]');

/// Returns a masked tail such as `****2011` when [rawAccount] has at least 4
/// digits; returns `null` when unset or too short to match reliably.
String? maskBankAccountNumber(String rawAccount) {
  final digits = rawAccount.trim().replaceAll(_nonDigitRegExp, '');
  if (digits.length < 4) return null;
  final tail = digits.substring(digits.length - 4);
  return '****$tail';
}

/// Opens [BankNotificationSettingsSheet] in a keyboard- and 360dp-safe modal.
Future<bool?> showBankNotificationSettingsSheet(
  BuildContext context, {
  MethodChannel channel = const MethodChannel('call_log_manager'),
}) {
  return showModalBottomSheet<bool>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    builder: (_) => BankNotificationSettingsSheet(channel: channel),
  );
}

class BankNotificationSettingsSheet extends StatefulWidget {
  const BankNotificationSettingsSheet({
    super.key,
    this.channel = const MethodChannel('call_log_manager'),
  });

  final MethodChannel channel;

  @override
  State<BankNotificationSettingsSheet> createState() =>
      _BankNotificationSettingsSheetState();
}

class _BankNotificationSettingsSheetState
    extends State<BankNotificationSettingsSheet>
    with WidgetsBindingObserver {
  bool _loading = true;
  bool _saving = false;
  bool _refreshingPermission = false;
  bool _enabled = false;
  bool _listenerGranted = false;
  String _configuredAccountNumber = '';
  List<String> _extraAccounts = <String>[];
  bool _extraAccountsModified = false;
  final TextEditingController _extraAccountController = TextEditingController();
  String? _extraAccountError;
  List<BankNotificationAppPreset> _presets = List<BankNotificationAppPreset>.of(
    kDefaultBankNotifPresets,
  );
  Set<String> _selectedPackages = <String>{};

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _loadConfig();
  }

  @override
  void dispose() {
    _extraAccountController.dispose();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _refreshPermissionStatus();
    }
  }

  Future<void> _loadConfig() async {
    try {
      final raw = await widget.channel.invokeMapMethod<dynamic, dynamic>(
        'getBankNotifMatchConfig',
      );
      if (!mounted) return;
      final enabled = raw?['enabled'] == true;
      final listenerGranted = raw?['listenerGranted'] == true;
      final configuredAccount =
          raw?['configuredAccountNumber']?.toString().trim() ?? '';
      final extraAccounts = _parseStringList(raw?['extraAccounts']);
      final parsedPresets = _parsePresets(raw?['presets']);
      final presets = parsedPresets.isEmpty
          ? List<BankNotificationAppPreset>.of(kDefaultBankNotifPresets)
          : parsedPresets;
      final selectedPackages = _parseStringSet(raw?['packages']);

      setState(() {
        _enabled = enabled;
        _listenerGranted = listenerGranted;
        _configuredAccountNumber = configuredAccount;
        _extraAccounts = extraAccounts;
        _extraAccountsModified = false;
        _presets = _sortPresetsInstalledFirst(presets);
        _selectedPackages = selectedPackages;
        _loading = false;
      });
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _enabled = false;
        _listenerGranted = false;
        _configuredAccountNumber = '';
        _extraAccounts = <String>[];
        _extraAccountsModified = false;
        _presets = _sortPresetsInstalledFirst(kDefaultBankNotifPresets);
        _selectedPackages = <String>{};
        _loading = false;
      });
    }
  }

  Future<void> _refreshPermissionStatus() async {
    if (_refreshingPermission || !mounted) return;
    _refreshingPermission = true;
    try {
      final granted = await widget.channel.invokeMethod<bool>(
        'isBankNotificationListenerEnabled',
      );
      if (!mounted) return;
      if (granted != null && granted != _listenerGranted) {
        setState(() {
          _listenerGranted = granted;
        });
      }
    } catch (_) {
      // Preserve last known status on transient platform error.
    } finally {
      _refreshingPermission = false;
    }
  }

  List<BankNotificationAppPreset> _parsePresets(Object? raw) {
    if (raw is! List) return const <BankNotificationAppPreset>[];
    final seen = <String>{};
    final out = <BankNotificationAppPreset>[];
    for (final item in raw) {
      if (item is! Map) continue;
      final preset = BankNotificationAppPreset.fromMap(item);
      if (preset.packageName.isEmpty || !seen.add(preset.packageName)) {
        continue;
      }
      out.add(preset);
    }
    return out;
  }

  Set<String> _parseStringSet(Object? raw) {
    if (raw is! List) return <String>{};
    final out = <String>{};
    for (final item in raw) {
      final value = item?.toString().trim() ?? '';
      if (value.isNotEmpty) out.add(value);
    }
    return out;
  }

  List<String> _parseStringList(Object? raw) {
    if (raw is! List) return <String>[];
    final seen = <String>{};
    final out = <String>[];
    for (final item in raw) {
      final value = item?.toString().trim() ?? '';
      if (value.isNotEmpty && seen.add(value.toUpperCase())) {
        out.add(value);
      }
    }
    return out;
  }

  void _addExtraAccount() {
    final cleaned = _extraAccountController.text
        .trim()
        .replaceAll(RegExp(r'[\s\-.]'), '');
    if (!RegExp(r'^[A-Za-z0-9]{4,19}$').hasMatch(cleaned)) {
      setState(() {
        _extraAccountError = 'Nhập STK hợp lệ (4–19 chữ số/ký tự).';
      });
      return;
    }
    if (_extraAccounts.length >= 10) {
      setState(() {
        _extraAccountError = 'Tối đa 10 STK phụ.';
      });
      return;
    }
    final upper = cleaned.toUpperCase();
    if (_extraAccounts.any((a) => a.toUpperCase() == upper) ||
        _configuredAccountNumber.trim().toUpperCase() == upper) {
      setState(() {
        _extraAccountError = 'STK này đã có trong danh sách.';
      });
      return;
    }
    setState(() {
      _extraAccounts = <String>[..._extraAccounts, cleaned];
      _extraAccountsModified = true;
      _extraAccountError = null;
      _extraAccountController.clear();
    });
  }

  void _removeExtraAccount(String account) {
    setState(() {
      _extraAccounts = _extraAccounts.where((a) => a != account).toList();
      _extraAccountsModified = true;
    });
  }

  List<BankNotificationAppPreset> _sortPresetsInstalledFirst(
    List<BankNotificationAppPreset> presets,
  ) {
    final installed = <BankNotificationAppPreset>[];
    final notInstalled = <BankNotificationAppPreset>[];
    for (final preset in presets) {
      if (preset.installed) {
        installed.add(preset);
      } else {
        notInstalled.add(preset);
      }
    }
    return <BankNotificationAppPreset>[...installed, ...notInstalled];
  }

  List<String> _orderedSelectedPackages() {
    final ordered = <String>[];
    final added = <String>{};
    for (final preset in _presets) {
      if (_selectedPackages.contains(preset.packageName) &&
          added.add(preset.packageName)) {
        ordered.add(preset.packageName);
      }
    }
    for (final pkg in _selectedPackages) {
      if (added.add(pkg)) {
        ordered.add(pkg);
      }
    }
    return ordered;
  }

  Future<void> _openNotificationListenerSettings() async {
    try {
      await widget.channel.invokeMethod<bool>(
        'openNotificationListenerSettings',
      );
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.maybeOf(context)?.showSnackBar(
        SnackBar(
          content: Text('Không mở được Cài đặt quyền thông báo: $error'),
        ),
      );
    }
  }

  void _togglePackage(String packageName, bool selected) {
    setState(() {
      if (selected) {
        _selectedPackages.add(packageName);
      } else {
        _selectedPackages.remove(packageName);
      }
    });
  }

  void _selectAllInstalled() {
    final installedPackages = _presets
        .where((preset) => preset.installed)
        .map((preset) => preset.packageName)
        .toSet();
    if (installedPackages.isEmpty) return;
    setState(() {
      _selectedPackages = installedPackages;
    });
  }

  void _clearAllSelections() {
    setState(() {
      _selectedPackages.clear();
    });
  }

  Future<void> _saveConfig() async {
    if (_saving) return;
    setState(() => _saving = true);
    final packages = _orderedSelectedPackages();
    final messenger = ScaffoldMessenger.maybeOf(context);
    try {
      final payload = <String, dynamic>{
        'enabled': _enabled,
        'packages': packages,
        if (_extraAccountsModified || _extraAccounts.isNotEmpty)
          'extraAccounts': _extraAccounts,
      };
      await widget.channel.invokeMethod<bool>(
        'saveBankNotifMatchConfig',
        payload,
      );
      if (!mounted) return;
      Navigator.of(context).pop(true);
      final String message;
      if (!_enabled) {
        message = 'Đã tắt bắt thông báo App Ngân hàng.';
      } else if (!_listenerGranted) {
        message =
            'Đã lưu cấu hình (${packages.length} app) — nhớ cấp quyền Đọc thông báo để bắt đầu đối soát.';
      } else {
        message = 'Đã bật bắt thông báo App Ngân hàng (${packages.length} app).';
      }
      messenger
        ?..hideCurrentSnackBar()
        ..showSnackBar(SnackBar(content: Text(message)));
    } catch (error) {
      if (!mounted) return;
      setState(() => _saving = false);
      messenger?.showSnackBar(
        SnackBar(content: Text('Không lưu được cấu hình: $error')),
      );
    }
  }

  Widget _buildPermissionStatusCard() {
    if (_listenerGranted) {
      return Container(
        key: const ValueKey('bank_notif_permission_granted_card'),
        width: double.infinity,
        padding: const EdgeInsets.all(10),
        decoration: BoxDecoration(
          color: Colors.green.shade50,
          borderRadius: BorderRadius.circular(10),
          border: Border.all(color: Colors.green.shade300),
        ),
        child: Row(
          crossAxisAlignment: CrossAxisAlignment.center,
          children: [
            Icon(
              Icons.verified_user_outlined,
              size: 18,
              color: Colors.green.shade800,
            ),
            const SizedBox(width: 8),
            Expanded(
              child: Text(
                'Đã cấp quyền Đọc thông báo hệ thống',
                style: TextStyle(
                  fontSize: 12.5,
                  fontWeight: FontWeight.w600,
                  color: Colors.green.shade900,
                ),
              ),
            ),
          ],
        ),
      );
    }

    return Container(
      key: const ValueKey('bank_notif_permission_missing_card'),
      width: double.infinity,
      padding: const EdgeInsets.all(10),
      decoration: BoxDecoration(
        color: Colors.amber.shade50,
        borderRadius: BorderRadius.circular(10),
        border: Border.all(color: Colors.amber.shade400),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        mainAxisSize: MainAxisSize.min,
        children: [
          Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Padding(
                padding: const EdgeInsets.only(top: 1),
                child: Icon(
                  Icons.notifications_off_outlined,
                  size: 18,
                  color: Colors.amber.shade900,
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: Text(
                  'Cần cấp quyền Đọc thông báo cho Delivery Support',
                  style: TextStyle(
                    fontSize: 12.5,
                    fontWeight: FontWeight.w600,
                    color: Colors.amber.shade900,
                  ),
                ),
              ),
            ],
          ),
          const SizedBox(height: 8),
          SizedBox(
            width: double.infinity,
            child: FilledButton.icon(
              key: const ValueKey('bank_notif_open_settings_button'),
              style: FilledButton.styleFrom(
                backgroundColor: Colors.amber.shade800,
                foregroundColor: Colors.white,
                visualDensity: VisualDensity.compact,
                padding: const EdgeInsets.symmetric(
                  horizontal: 12,
                  vertical: 8,
                ),
                textStyle: const TextStyle(
                  fontSize: 12.5,
                  fontWeight: FontWeight.w600,
                ),
              ),
              onPressed: _openNotificationListenerSettings,
              icon: const Icon(Icons.settings_outlined, size: 16),
              label: const Text('Mở Cài đặt quyền thông báo'),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildReceivingStkIndicator() {
    final maskedStk = maskBankAccountNumber(_configuredAccountNumber);
    final isConfigured = maskedStk != null;
    return Container(
      key: const ValueKey('bank_notif_stk_indicator'),
      width: double.infinity,
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
      decoration: BoxDecoration(
        color: isConfigured ? Colors.blue.shade50 : Colors.grey.shade100,
        borderRadius: BorderRadius.circular(8),
        border: Border.all(
          color: isConfigured ? Colors.blue.shade200 : Colors.grey.shade300,
        ),
      ),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Padding(
            padding: const EdgeInsets.only(top: 1),
            child: Icon(
              isConfigured
                  ? Icons.account_balance_outlined
                  : Icons.info_outline,
              size: 16,
              color: isConfigured ? Colors.blue.shade800 : Colors.grey.shade700,
            ),
          ),
          const SizedBox(width: 8),
          Expanded(
            child: Text(
              isConfigured
                  ? 'Đang đối chiếu với STK đuôi $maskedStk'
                  : 'Chưa cài STK nhận — vào Cài đặt tài khoản QR để tăng độ chính xác đối chiếu',
              style: TextStyle(
                fontSize: 12,
                fontWeight: isConfigured ? FontWeight.w600 : FontWeight.w500,
                color: isConfigured
                    ? Colors.blue.shade900
                    : Colors.grey.shade800,
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildExtraAccountsSection() {
    return Container(
      key: const ValueKey('bank_notif_extra_stk_section'),
      width: double.infinity,
      padding: const EdgeInsets.all(10),
      decoration: BoxDecoration(
        color: Colors.grey.shade50,
        borderRadius: BorderRadius.circular(8),
        border: Border.all(color: Colors.grey.shade300),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        mainAxisSize: MainAxisSize.min,
        children: [
          const Text(
            'STK nhận tiền phụ (nếu dùng thêm ngân hàng khác)',
            style: TextStyle(fontSize: 12.5, fontWeight: FontWeight.w600),
          ),
          const SizedBox(height: 2),
          Text(
            'Giúp đối chiếu thêm các STK bạn ghi trong mẫu SMS tuyến khác ngoài STK VietQR chính.',
            style: TextStyle(fontSize: 11.5, color: Colors.grey.shade700),
          ),
          const SizedBox(height: 8),
          Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Expanded(
                child: TextField(
                  key: const ValueKey('bank_notif_extra_stk_input'),
                  controller: _extraAccountController,
                  keyboardType: TextInputType.text,
                  textCapitalization: TextCapitalization.characters,
                  inputFormatters: [
                    FilteringTextInputFormatter.allow(RegExp(r'[0-9A-Za-z]')),
                    LengthLimitingTextInputFormatter(19),
                  ],
                  decoration: InputDecoration(
                    isDense: true,
                    hintText: 'Nhập STK phụ (VD: 88889999)',
                    errorText: _extraAccountError,
                    border: const OutlineInputBorder(),
                    contentPadding: const EdgeInsets.symmetric(
                      horizontal: 10,
                      vertical: 8,
                    ),
                  ),
                  onSubmitted: (_) => _addExtraAccount(),
                ),
              ),
              const SizedBox(width: 8),
              OutlinedButton(
                key: const ValueKey('bank_notif_add_extra_stk_button'),
                style: OutlinedButton.styleFrom(
                  visualDensity: VisualDensity.compact,
                  padding: const EdgeInsets.symmetric(
                    horizontal: 12,
                    vertical: 10,
                  ),
                ),
                onPressed: _addExtraAccount,
                child: const Text('Thêm'),
              ),
            ],
          ),
          if (_extraAccounts.isNotEmpty) ...[
            const SizedBox(height: 8),
            Wrap(
              spacing: 6,
              runSpacing: 6,
              children: _extraAccounts.map((acct) {
                final masked =
                    maskBankAccountNumber(acct) ??
                    (acct.length > 4
                        ? '****${acct.substring(acct.length - 4)}'
                        : acct);
                return InputChip(
                  key: ValueKey('bank_notif_extra_stk_chip_$acct'),
                  visualDensity: VisualDensity.compact,
                  avatar: const Icon(Icons.account_balance, size: 14),
                  label: Text(
                    'STK đuôi $masked',
                    style: const TextStyle(fontSize: 11.5),
                  ),
                  onDeleted: () => _removeExtraAccount(acct),
                );
              }).toList(),
            ),
          ],
        ],
      ),
    );
  }

  Widget _buildBankChip(BankNotificationAppPreset preset) {
    final selected = _selectedPackages.contains(preset.packageName);
    return FilterChip(
      key: ValueKey('bank_notif_pkg_${preset.packageName}'),
      visualDensity: VisualDensity.compact,
      selected: selected,
      onSelected: (value) => _togglePackage(preset.packageName, value),
      label: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 200),
            child: Text(
              preset.name,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: const TextStyle(fontSize: 12),
            ),
          ),
          if (preset.installed) ...[
            const SizedBox(width: 4),
            Container(
              padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 1),
              decoration: BoxDecoration(
                color: Colors.green.shade100,
                borderRadius: BorderRadius.circular(6),
              ),
              child: Text(
                'Đã cài',
                style: TextStyle(
                  fontSize: 10,
                  fontWeight: FontWeight.w600,
                  color: Colors.green.shade900,
                ),
              ),
            ),
          ],
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final bottomInset = MediaQuery.viewInsetsOf(context).bottom;
    final installedCount = _presets.where((preset) => preset.installed).length;

    return SafeArea(
      top: false,
      child: Padding(
        padding: EdgeInsets.only(bottom: bottomInset),
        child: ConstrainedBox(
          constraints: BoxConstraints(
            maxHeight: MediaQuery.sizeOf(context).height * 0.88,
          ),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 12, 8, 4),
                child: Row(
                  children: [
                    Icon(
                      Icons.notifications_active_outlined,
                      color: Colors.teal.shade700,
                    ),
                    const SizedBox(width: 8),
                    const Expanded(
                      child: Text(
                        'Bắt thông báo Ngân hàng',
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
                      onPressed: () => Navigator.of(context).pop(),
                      icon: const Icon(Icons.close),
                    ),
                  ],
                ),
              ),
              const Divider(height: 1),
              if (_loading)
                const Padding(
                  padding: EdgeInsets.all(32),
                  child: Center(child: CircularProgressIndicator()),
                )
              else ...[
                Flexible(
                  child: SingleChildScrollView(
                    padding: const EdgeInsets.fromLTRB(16, 10, 16, 12),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        _buildPermissionStatusCard(),
                        const SizedBox(height: 8),
                        SwitchListTile(
                          key: const ValueKey('bank_notif_match_enabled_switch'),
                          contentPadding: EdgeInsets.zero,
                          value: _enabled,
                          onChanged: (value) =>
                              setState(() => _enabled = value),
                          title: const Text(
                            'Bật bắt thông báo App Ngân hàng',
                            style: TextStyle(
                              fontSize: 13.5,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                          subtitle: Text(
                            'Đối chiếu tự động theo Số tiền (+), Nội dung/Mã đơn/SĐT & STK nhận.',
                            style: TextStyle(
                              fontSize: 12,
                              color: Colors.grey.shade700,
                            ),
                          ),
                        ),
                        const SizedBox(height: 4),
                        _buildReceivingStkIndicator(),
                        const SizedBox(height: 12),
                        Text(
                          'Chọn App ngân hàng được phép (${_selectedPackages.length})',
                          style: const TextStyle(
                            fontSize: 13,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                        const SizedBox(height: 6),
                        Wrap(
                          spacing: 8,
                          runSpacing: 4,
                          children: [
                            OutlinedButton.icon(
                              key: const ValueKey(
                                'bank_notif_select_installed_button',
                              ),
                              style: OutlinedButton.styleFrom(
                                visualDensity: VisualDensity.compact,
                                padding: const EdgeInsets.symmetric(
                                  horizontal: 10,
                                  vertical: 4,
                                ),
                                textStyle: const TextStyle(fontSize: 12),
                              ),
                              onPressed: installedCount > 0
                                  ? _selectAllInstalled
                                  : null,
                              icon: const Icon(Icons.done_all, size: 15),
                              label: const Text('Chọn tất cả app đã cài'),
                            ),
                            TextButton(
                              key: const ValueKey(
                                'bank_notif_clear_all_button',
                              ),
                              style: TextButton.styleFrom(
                                visualDensity: VisualDensity.compact,
                                padding: const EdgeInsets.symmetric(
                                  horizontal: 10,
                                  vertical: 4,
                                ),
                                textStyle: const TextStyle(fontSize: 12),
                              ),
                              onPressed: _selectedPackages.isNotEmpty
                                  ? _clearAllSelections
                                  : null,
                              child: const Text('Bỏ chọn'),
                            ),
                          ],
                        ),
                        const SizedBox(height: 8),
                        Wrap(
                          key: const ValueKey('bank_notif_presets_wrap'),
                          spacing: 6,
                          runSpacing: 6,
                          children: _presets.map(_buildBankChip).toList(),
                        ),
                        const SizedBox(height: 12),
                        _buildExtraAccountsSection(),
                        const SizedBox(height: 12),
                        Container(
                          width: double.infinity,
                          padding: const EdgeInsets.all(10),
                          decoration: BoxDecoration(
                            color: Colors.teal.shade50,
                            borderRadius: BorderRadius.circular(8),
                            border: Border.all(color: Colors.teal.shade200),
                          ),
                          child: Row(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Padding(
                                padding: const EdgeInsets.only(top: 1),
                                child: Icon(
                                  Icons.shield_outlined,
                                  size: 16,
                                  color: Colors.teal.shade800,
                                ),
                              ),
                              const SizedBox(width: 8),
                              Expanded(
                                child: Text(
                                  '100% xử lý cục bộ trên máy, bỏ qua hoàn toàn tin OTP và app khác, không tự đánh dấu Đã nhận nếu bạn chưa xác nhận. Nếu app ngân hàng yêu cầu tắt quyền Đọc thông báo khi đăng nhập, bạn có thể tắt trong Cài đặt bất cứ lúc nào.',
                                  style: TextStyle(
                                    fontSize: 12,
                                    color: Colors.teal.shade900,
                                    height: 1.35,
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
                const Divider(height: 1),
                Padding(
                  padding: const EdgeInsets.fromLTRB(16, 8, 16, 12),
                  child: Row(
                    children: [
                      Expanded(
                        child: OutlinedButton(
                          onPressed: _saving
                              ? null
                              : () => Navigator.of(context).pop(),
                          child: const Text('Hủy'),
                        ),
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: FilledButton(
                          key: const ValueKey('bank_notif_save_button'),
                          onPressed: _saving ? null : _saveConfig,
                          child: Text(
                            _saving ? 'Đang lưu...' : 'Lưu cấu hình',
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              ],
            ],
          ),
        ),
      ),
    );
  }
}
