import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

class CarrierOption {
  const CarrierOption({
    required this.id,
    required this.name,
    required this.installed,
  });

  final String id;
  final String name;
  final bool installed;

  CarrierOption copyWith({String? id, String? name, bool? installed}) {
    return CarrierOption(
      id: id ?? this.id,
      name: name ?? this.name,
      installed: installed ?? this.installed,
    );
  }

  static CarrierOption? fromDynamic(dynamic raw) {
    if (raw is! Map) return null;
    final id = (raw['id'] ?? '').toString().trim().toLowerCase();
    final name = (raw['name'] ?? '').toString().trim();
    if (id.isEmpty || name.isEmpty) return null;
    return CarrierOption(
      id: id,
      name: name,
      installed: raw['installed'] == true,
    );
  }
}

class CarrierProfileConfig {
  const CarrierProfileConfig({
    required this.primaryId,
    required this.secondaryIds,
    required this.customPackage,
    required this.carriers,
  });

  static const String defaultPrimaryId = 'ghn';
  static const String customCarrierId = 'custom';
  static final RegExp _packagePattern = RegExp(r'^[a-zA-Z0-9._]+$');

  final String primaryId;
  final List<String> secondaryIds;
  final String customPackage;
  final List<CarrierOption> carriers;

  static List<CarrierOption> builtInDefaults() => const [
        CarrierOption(id: 'ghn', name: 'GHN — Giao Hàng Nhanh', installed: false),
        CarrierOption(id: 'spx', name: 'SPX Express', installed: false),
        CarrierOption(
          id: 'ghtk',
          name: 'GHTK — Giao Hàng Tiết Kiệm',
          installed: false,
        ),
        CarrierOption(id: 'jt', name: 'J&T Express', installed: false),
        CarrierOption(id: 'vtp', name: 'Viettel Post', installed: false),
        CarrierOption(id: 'best', name: 'Best Express', installed: false),
        CarrierOption(
          id: customCarrierId,
          name: 'Hãng khác (Tùy chỉnh)',
          installed: false,
        ),
      ];

  static CarrierProfileConfig defaultConfig() => CarrierProfileConfig(
        primaryId: defaultPrimaryId,
        secondaryIds: const [],
        customPackage: '',
        carriers: builtInDefaults(),
      );

  static bool isValidCustomPackage(String value) {
    final trimmed = value.trim();
    if (trimmed.isEmpty || trimmed.length > 150) return false;
    if (!_packagePattern.hasMatch(trimmed)) return false;
    if (trimmed.startsWith('.') ||
        trimmed.endsWith('.') ||
        trimmed.contains('..')) {
      return false;
    }
    return trimmed.contains('.');
  }

  static CarrierProfileConfig fromMap(Map<dynamic, dynamic> raw) {
    final carriers = <CarrierOption>[];
    final rawCarriers = raw['carriers'];
    if (rawCarriers is List) {
      for (final item in rawCarriers) {
        final option = CarrierOption.fromDynamic(item);
        if (option != null) carriers.add(option);
      }
    }
    final resolvedCarriers =
        carriers.isNotEmpty ? carriers : builtInDefaults();
    final validIds = resolvedCarriers.map((c) => c.id).toSet();

    final rawPrimary =
        (raw['primaryId'] ?? defaultPrimaryId).toString().trim().toLowerCase();
    final primaryId =
        validIds.contains(rawPrimary) ? rawPrimary : defaultPrimaryId;

    final secondaryIds = <String>[];
    final rawSecondary = raw['secondaryIds'];
    if (rawSecondary is List) {
      for (final item in rawSecondary) {
        final id = item.toString().trim().toLowerCase();
        if (id != primaryId &&
            validIds.contains(id) &&
            !secondaryIds.contains(id)) {
          secondaryIds.add(id);
        }
      }
    }
    final customPackage = (raw['customPackage'] ?? '').toString().trim();
    return CarrierProfileConfig(
      primaryId: primaryId,
      secondaryIds: List<String>.unmodifiable(secondaryIds),
      customPackage: customPackage,
      carriers: List<CarrierOption>.unmodifiable(resolvedCarriers),
    );
  }
}

class CarrierProfileCard extends StatefulWidget {
  const CarrierProfileCard({super.key, this.reloadToken = 0});

  final int reloadToken;

  @override
  State<CarrierProfileCard> createState() => _CarrierProfileCardState();
}

class _CarrierProfileCardState extends State<CarrierProfileCard> {
  static const MethodChannel _channel = MethodChannel('call_log_manager');

  late final TextEditingController _customPackageController;
  List<CarrierOption> _carriers = CarrierProfileConfig.builtInDefaults();
  String _primaryId = CarrierProfileConfig.defaultPrimaryId;
  Set<String> _secondaryIds = <String>{};
  String? _customPackageError;
  bool _isLoading = true;
  bool _isSaving = false;

  @override
  void initState() {
    super.initState();
    _customPackageController = TextEditingController();
    _loadConfig();
  }

  @override
  void didUpdateWidget(covariant CarrierProfileCard oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.reloadToken != oldWidget.reloadToken) {
      _loadConfig();
    }
  }

  @override
  void dispose() {
    _customPackageController.dispose();
    super.dispose();
  }

  bool get _isCustomEnabled =>
      _primaryId == CarrierProfileConfig.customCarrierId ||
      _secondaryIds.contains(CarrierProfileConfig.customCarrierId);

  Future<void> _loadConfig() async {
    try {
      final raw = await _channel.invokeMethod<dynamic>(
        'getCarrierProfileConfig',
      );
      if (!mounted) return;
      final config = raw is Map
          ? CarrierProfileConfig.fromMap(raw)
          : CarrierProfileConfig.defaultConfig();
      setState(() {
        _carriers = config.carriers;
        _primaryId = config.primaryId;
        _secondaryIds = Set<String>.from(config.secondaryIds);
        _customPackageController.text = config.customPackage;
        _customPackageError = null;
        _isLoading = false;
      });
    } catch (_) {
      if (!mounted) return;
      final fallback = CarrierProfileConfig.defaultConfig();
      setState(() {
        _carriers = fallback.carriers;
        _primaryId = fallback.primaryId;
        _secondaryIds = Set<String>.from(fallback.secondaryIds);
        _isLoading = false;
      });
    }
  }

  void _selectPrimary(String id) {
    setState(() {
      _primaryId = id;
      _secondaryIds.remove(id);
      if (!_isCustomEnabled) {
        _customPackageError = null;
      }
    });
  }

  void _toggleSecondary(String id, bool selected) {
    if (id == _primaryId) return;
    setState(() {
      if (selected) {
        _secondaryIds.add(id);
      } else {
        _secondaryIds.remove(id);
      }
      if (!_isCustomEnabled) {
        _customPackageError = null;
      }
    });
  }

  Future<void> _saveConfig() async {
    if (_isSaving) return;
    final customPkg = _customPackageController.text.trim();
    if (_isCustomEnabled || customPkg.isNotEmpty) {
      if (!CarrierProfileConfig.isValidCustomPackage(customPkg)) {
        setState(() {
          _customPackageError =
              'Tên gói Android không hợp lệ (chỉ gồm a-z, 0-9, ".", "_", VD: com.hang.driver)';
        });
        return;
      }
    }

    setState(() {
      _customPackageError = null;
      _isSaving = true;
    });

    try {
      final saved = await _channel.invokeMethod<bool>(
        'saveCarrierProfileConfig',
        <String, dynamic>{
          'primaryId': _primaryId,
          'secondaryIds': _secondaryIds.toList(),
          'customPackage': _isCustomEnabled ? customPkg : '',
        },
      );
      if (!mounted) return;
      if (saved == false) {
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(
            content: Text(
              'Không thể lưu hồ sơ hãng. Vui lòng kiểm tra lại tên gói ứng dụng.',
            ),
            backgroundColor: Colors.orange,
          ),
        );
        return;
      }
      await _loadConfig();
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(
          content: Text('✅ Đã lưu hồ sơ đa hãng vận chuyển!'),
          backgroundColor: Colors.green,
          duration: Duration(seconds: 2),
        ),
      );
    } catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text('❌ Lỗi lưu hồ sơ hãng: $e'),
          backgroundColor: Colors.red,
        ),
      );
    } finally {
      if (mounted) {
        setState(() => _isSaving = false);
      }
    }
  }

  String _shortChipLabel(CarrierOption carrier) {
    switch (carrier.id) {
      case 'ghn':
        return 'GHN';
      case 'ghtk':
        return 'GHTK';
      case 'custom':
        return 'Khác';
      default:
        return carrier.name;
    }
  }

  Widget _buildInstalledBadge(bool installed) {
    return Icon(
      installed ? Icons.check_circle : Icons.radio_button_unchecked,
      size: 14,
      color: installed ? Colors.green[700] : Colors.grey[400],
    );
  }

  @override
  Widget build(BuildContext context) {
    final secondaryCandidates =
        _carriers.where((c) => c.id != _primaryId).toList(growable: false);

    return Card(
      key: const ValueKey('carrier_profile_card'),
      margin: const EdgeInsets.fromLTRB(16, 8, 16, 8),
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(12),
        side: BorderSide(color: Colors.indigo.shade100),
      ),
      child: Padding(
        padding: const EdgeInsets.all(14),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(Icons.local_shipping_outlined, color: Colors.indigo[700]),
                const SizedBox(width: 8),
                const Expanded(
                  child: Text(
                    'Hồ sơ Đa hãng Vận chuyển',
                    style: TextStyle(fontSize: 16, fontWeight: FontWeight.bold),
                  ),
                ),
                if (_isLoading || _isSaving)
                  const SizedBox(
                    width: 18,
                    height: 18,
                    child: CircularProgressIndicator(strokeWidth: 2),
                  ),
              ],
            ),
            const SizedBox(height: 6),
            Text(
              'Tự nhận diện mã vận đơn (SPX, GHTK, J&T, Viettel Post, Best, GHN) khi mở đơn từ popup nổi; mã không rõ tiền tố sẽ mở hãng chính.',
              style: TextStyle(fontSize: 12, color: Colors.grey[700]),
            ),
            const SizedBox(height: 12),
            Row(
              children: [
                const Expanded(
                  child: Text(
                    'Hãng vận chuyển chính',
                    style: TextStyle(fontSize: 13, fontWeight: FontWeight.bold),
                  ),
                ),
                Icon(Icons.check_circle, size: 13, color: Colors.green[700]),
                const SizedBox(width: 4),
                Text(
                  'Đã cài',
                  style: TextStyle(fontSize: 11, color: Colors.green[800]),
                ),
              ],
            ),
            const SizedBox(height: 6),
            Wrap(
              spacing: 6,
              runSpacing: 6,
              children: _carriers.map((carrier) {
                final selected = carrier.id == _primaryId;
                return Tooltip(
                  message:
                      '${carrier.name}${carrier.installed ? ' (Đã cài trên máy)' : ' (Chưa cài)'}',
                  child: ChoiceChip(
                    key: ValueKey('carrier_primary_${carrier.id}'),
                    avatar: _buildInstalledBadge(carrier.installed),
                    label: Text(
                      _shortChipLabel(carrier),
                      style: const TextStyle(fontSize: 12),
                    ),
                    selected: selected,
                    onSelected: (_) => _selectPrimary(carrier.id),
                    selectedColor: Colors.indigo.shade100,
                    materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
                    visualDensity: VisualDensity.compact,
                  ),
                );
              }).toList(growable: false),
            ),
            const SizedBox(height: 12),
            const Text(
              'Hãng chạy ghép (phụ)',
              style: TextStyle(fontSize: 13, fontWeight: FontWeight.bold),
            ),
            const SizedBox(height: 4),
            Text(
              'Bật thêm các hãng bạn đang giao kèm để tự mở đúng app theo tiền tố mã vận đơn.',
              style: TextStyle(fontSize: 11, color: Colors.grey[600]),
            ),
            const SizedBox(height: 6),
            Wrap(
              spacing: 6,
              runSpacing: 6,
              children: secondaryCandidates.map((carrier) {
                final selected = _secondaryIds.contains(carrier.id);
                return Tooltip(
                  message:
                      '${carrier.name}${carrier.installed ? ' (Đã cài trên máy)' : ' (Chưa cài)'}',
                  child: FilterChip(
                    key: ValueKey('carrier_secondary_${carrier.id}'),
                    avatar: selected
                        ? null
                        : _buildInstalledBadge(carrier.installed),
                    label: Text(
                      _shortChipLabel(carrier),
                      style: const TextStyle(fontSize: 12),
                    ),
                    selected: selected,
                    onSelected: (val) => _toggleSecondary(carrier.id, val),
                    selectedColor: Colors.teal.shade100,
                    checkmarkColor: Colors.teal.shade900,
                    materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
                    visualDensity: VisualDensity.compact,
                  ),
                );
              }).toList(growable: false),
            ),
            if (_isCustomEnabled) ...[
              const SizedBox(height: 12),
              TextField(
                key: const ValueKey('carrier_custom_package_field'),
                controller: _customPackageController,
                onChanged: (_) {
                  if (_customPackageError != null) {
                    setState(() => _customPackageError = null);
                  }
                },
                decoration: InputDecoration(
                  labelText: 'Tên gói ứng dụng hãng khác (Package name)',
                  hintText: 'VD: com.hangvanchuyen.driver',
                  border: OutlineInputBorder(
                    borderRadius: BorderRadius.circular(8),
                  ),
                  isDense: true,
                  contentPadding: const EdgeInsets.symmetric(
                    horizontal: 10,
                    vertical: 10,
                  ),
                ),
                style: const TextStyle(fontSize: 13),
              ),
              if (_customPackageError != null) ...[
                const SizedBox(height: 4),
                Text(
                  _customPackageError!,
                  key: const ValueKey('carrier_custom_package_error'),
                  style: TextStyle(fontSize: 11.5, color: Colors.red[700]),
                ),
              ],
            ],
            const SizedBox(height: 12),
            SizedBox(
              width: double.infinity,
              child: ElevatedButton.icon(
                key: const ValueKey('carrier_profile_save_btn'),
                onPressed: _isSaving ? null : _saveConfig,
                icon: const Icon(Icons.save_outlined, size: 18),
                label: const Text('Lưu hồ sơ hãng'),
                style: ElevatedButton.styleFrom(
                  backgroundColor: Colors.indigo[700],
                  foregroundColor: Colors.white,
                  padding: const EdgeInsets.symmetric(vertical: 10),
                  shape: RoundedRectangleBorder(
                    borderRadius: BorderRadius.circular(8),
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
