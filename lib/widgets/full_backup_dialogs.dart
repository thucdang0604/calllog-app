import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../services/app_settings_service.dart';

@immutable
class FullBackupOptions {
  const FullBackupOptions({
    this.includePayments = true,
    this.includeTemplatesAndAccount = true,
    this.includeBarcodeHistory = true,
    this.includeAppSettings = true,
    this.encrypted = true,
    this.password,
  });

  final bool includePayments;
  final bool includeTemplatesAndAccount;
  final bool includeBarcodeHistory;
  final bool includeAppSettings;
  final bool encrypted;
  final String? password;

  bool get hasAnyCategory =>
      includePayments ||
      includeTemplatesAndAccount ||
      includeBarcodeHistory ||
      includeAppSettings;

  Map<String, dynamic> toMethodChannelArgs() => <String, dynamic>{
        'includePayments': includePayments,
        'includeTemplatesAndAccount': includeTemplatesAndAccount,
        'includeBarcodeHistory': includeBarcodeHistory,
        'includeAppSettings': includeAppSettings,
        'password': encrypted ? (password ?? '') : null,
      };
}

/// Service & UI coordinator for Full Backup v2 (encrypted .nvpttt & unencrypted v1/v2 .zip).
class FullBackupService {
  static const MethodChannel _channel = MethodChannel('call_log_manager');

  static Future<Map<String, dynamic>?> exportFullBackup(
    FullBackupOptions options,
  ) async {
    final raw = await _channel.invokeMapMethod<String, dynamic>(
      'exportFullBackup',
      options.toMethodChannelArgs(),
    );
    return raw == null ? null : Map<String, dynamic>.from(raw);
  }

  static Future<Map<String, dynamic>?> importFullBackup() async {
    final raw = await _channel.invokeMapMethod<String, dynamic>(
      'importFullBackup',
    );
    return raw == null ? null : Map<String, dynamic>.from(raw);
  }

  static Future<Map<String, dynamic>?> restoreEncryptedBackup({
    required String uri,
    required String password,
  }) async {
    final raw = await _channel.invokeMapMethod<String, dynamic>(
      'restoreEncryptedBackup',
      <String, dynamic>{
        'uri': uri,
        'password': password,
      },
    );
    return raw == null ? null : Map<String, dynamic>.from(raw);
  }

  static String buildExportSummaryText(Map<String, dynamic> summary) {
    final encrypted = summary['encrypted'] == true;
    final records = (summary['records'] as num?)?.toInt() ?? 0;
    final images = (summary['images'] as num?)?.toInt() ?? 0;
    final missingImages = (summary['missingImages'] as num?)?.toInt() ?? 0;
    final barcodes = (summary['barcodes'] as num?)?.toInt() ?? 0;
    final templatesExported = summary['templatesExported'] == true;
    final settingsExported = summary['settingsExported'] == true;

    final parts = <String>[];
    if (records > 0 || images > 0) {
      parts.add('$records khoản đối soát ($images ảnh)');
    }
    if (barcodes > 0) {
      parts.add('$barcodes mã vạch');
    }
    if (templatesExported) {
      parts.add('mẫu SMS & QR');
    }
    if (settingsExported) {
      parts.add('cài đặt');
    }
    if (missingImages > 0) {
      parts.add('thiếu $missingImages ảnh cũ');
    }

    final prefix = encrypted
        ? 'Đã tạo bản sao lưu mã hóa AES-256'
        : 'Đã tạo bản sao lưu (.zip)';
    if (parts.isEmpty) {
      return '$prefix.';
    }
    return '$prefix: ${parts.join(' · ')}.';
  }

  static List<String> buildRestoreSummaryLines(Map<String, dynamic> summary) {
    final lines = <String>[];
    final importedPayments =
        (summary['importedCount'] as num?)?.toInt() ??
            (summary['records'] as num?)?.toInt() ??
            0;
    final skippedPayments =
        (summary['skippedCount'] as num?)?.toInt() ??
            (summary['skipped'] as num?)?.toInt() ??
            0;
    final missingImages =
        (summary['missingImageCount'] as num?)?.toInt() ?? 0;
    final barcodesImported =
        (summary['barcodesImported'] as num?)?.toInt() ?? 0;
    final barcodesSkipped =
        (summary['barcodesSkipped'] as num?)?.toInt() ?? 0;
    final templatesRestored = summary['templatesRestored'] == true;
    final accountRestored = summary['accountRestored'] == true;
    final settingsRestored = summary['settingsRestored'] == true;

    if (importedPayments > 0 || skippedPayments > 0) {
      final skippedNote = skippedPayments > 0
          ? ' (bỏ qua $skippedPayments khoản đã có)'
          : '';
      lines.add('Đối soát chuyển khoản: +$importedPayments khoản$skippedNote');
    }
    if (barcodesImported > 0 || barcodesSkipped > 0) {
      final skippedNote = barcodesSkipped > 0
          ? ' (bỏ qua $barcodesSkipped mã đã có)'
          : '';
      lines.add('Lịch sử quét mã vạch: +$barcodesImported mã$skippedNote');
    }
    if (templatesRestored) {
      lines.add('Mẫu SMS, ghi chú nhanh & cấu hình SMS Banking: Đã khôi phục');
    }
    if (accountRestored) {
      lines.add('Tài khoản nhận QR Zalo: Đã khôi phục');
    }
    if (settingsRestored) {
      lines.add('Cài đặt ứng dụng (âm thanh, rung, độ mờ): Đã khôi phục');
    }
    if (missingImages > 0) {
      lines.add('Lưu ý: $missingImages ảnh cũ không còn trong bản sao lưu');
    }
    if (lines.isEmpty) {
      lines.add('Không có dữ liệu mới nào cần thêm (các mục đã tồn tại trên máy).');
    }
    return lines;
  }

  static Future<Map<String, dynamic>?> runExportFlow(BuildContext context) async {
    final options = await showDialog<FullBackupOptions>(
      context: context,
      builder: (_) => const FullBackupExportDialog(),
    );
    if (options == null || !context.mounted) return null;

    try {
      final summary = await exportFullBackup(options);
      if (summary == null || !context.mounted) return null;
      final message = buildExportSummaryText(summary);
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(message),
          backgroundColor: Colors.green.shade700,
          duration: const Duration(seconds: 4),
        ),
      );
      return summary;
    } on PlatformException catch (error) {
      if (!context.mounted) return null;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            'Không sao lưu được: ${error.message ?? error.code}',
          ),
          backgroundColor: Colors.red.shade700,
        ),
      );
      return null;
    } catch (error) {
      if (!context.mounted) return null;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text('Không sao lưu được: $error'),
          backgroundColor: Colors.red.shade700,
        ),
      );
      return null;
    }
  }

  static Future<Map<String, dynamic>?> runImportFlow(
    BuildContext context, {
    Future<void> Function()? onRestored,
  }) async {
    try {
      final initial = await importFullBackup();
      if (initial == null || !context.mounted) return null;

      Map<String, dynamic>? summary;
      if (initial['needsPassword'] == true) {
        final uri = initial['uri']?.toString() ?? '';
        final displayName =
            initial['displayName']?.toString().trim().isNotEmpty == true
                ? initial['displayName'].toString().trim()
                : 'Bản sao lưu mã hóa (.nvpttt)';
        if (uri.isEmpty) {
          ScaffoldMessenger.of(context).showSnackBar(
            SnackBar(
              content: const Text('Không xác định được tệp sao lưu đã chọn.'),
              backgroundColor: Colors.red.shade700,
            ),
          );
          return null;
        }
        summary = await showDialog<Map<String, dynamic>>(
          context: context,
          barrierDismissible: false,
          builder: (_) => BackupPasswordPromptDialog(
            fileName: displayName,
            onSubmitPassword: (password) =>
                restoreEncryptedBackup(uri: uri, password: password),
          ),
        );
      } else {
        summary = initial;
      }

      if (summary == null || !context.mounted) return null;

      await AppSettingsService.load(force: true);
      if (onRestored != null) {
        await onRestored();
      }
      if (!context.mounted) return summary;

      await showRestoreSummaryDialog(context, summary);
      return summary;
    } on PlatformException catch (error) {
      if (!context.mounted) return null;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            'Không khôi phục được: ${error.message ?? error.code}',
          ),
          backgroundColor: Colors.red.shade700,
        ),
      );
      return null;
    } catch (error) {
      if (!context.mounted) return null;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text('Không khôi phục được: $error'),
          backgroundColor: Colors.red.shade700,
        ),
      );
      return null;
    }
  }

  static Future<void> showRestoreSummaryDialog(
    BuildContext context,
    Map<String, dynamic> summary,
  ) async {
    final encrypted = summary['encrypted'] == true;
    final version = (summary['version'] as num?)?.toInt() ?? 2;
    final lines = buildRestoreSummaryLines(summary);

    await showDialog<void>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        key: const ValueKey('backup_restore_summary_dialog'),
        scrollable: true,
        insetPadding: const EdgeInsets.symmetric(horizontal: 16, vertical: 16),
        title: Row(
          children: [
            Icon(
              Icons.check_circle_outline_rounded,
              color: Colors.green.shade700,
              size: 22,
            ),
            const SizedBox(width: 8),
            const Expanded(
              child: Text(
                'Khôi phục thành công',
                style: TextStyle(fontSize: 17, fontWeight: FontWeight.bold),
              ),
            ),
          ],
        ),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Container(
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
              decoration: BoxDecoration(
                color: encrypted
                    ? Colors.indigo.shade50
                    : Colors.blueGrey.shade50,
                borderRadius: BorderRadius.circular(8),
                border: Border.all(
                  color: encrypted
                      ? Colors.indigo.shade200
                      : Colors.blueGrey.shade200,
                ),
              ),
              child: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Icon(
                    encrypted ? Icons.lock_open_rounded : Icons.archive_outlined,
                    size: 15,
                    color: encrypted
                        ? Colors.indigo.shade700
                        : Colors.blueGrey.shade700,
                  ),
                  const SizedBox(width: 6),
                  Flexible(
                    child: Text(
                      encrypted
                          ? 'Đã giải mã AES-256 (v$version)'
                          : 'Bản sao lưu không mã hóa (v$version)',
                      style: TextStyle(
                        fontSize: 12,
                        fontWeight: FontWeight.w600,
                        color: encrypted
                            ? Colors.indigo.shade800
                            : Colors.blueGrey.shade800,
                      ),
                    ),
                  ),
                ],
              ),
            ),
            const SizedBox(height: 12),
            for (final line in lines)
              Padding(
                padding: const EdgeInsets.only(bottom: 6),
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    const Text('• ', style: TextStyle(fontWeight: FontWeight.bold)),
                    Expanded(
                      child: Text(
                        line,
                        style: const TextStyle(fontSize: 13.5, height: 1.3),
                      ),
                    ),
                  ],
                ),
              ),
          ],
        ),
        actions: [
          FilledButton(
            key: const ValueKey('backup_restore_summary_ok_button'),
            onPressed: () => Navigator.of(dialogContext).pop(),
            child: const Text('Đóng'),
          ),
        ],
      ),
    );
  }
}

class FullBackupExportDialog extends StatefulWidget {
  const FullBackupExportDialog({super.key});

  @override
  State<FullBackupExportDialog> createState() => _FullBackupExportDialogState();
}

class _FullBackupExportDialogState extends State<FullBackupExportDialog> {
  final TextEditingController _passwordController = TextEditingController();
  final TextEditingController _confirmPasswordController =
      TextEditingController();

  bool _includePayments = true;
  bool _includeTemplatesAndAccount = true;
  bool _includeBarcodeHistory = true;
  bool _includeAppSettings = true;
  bool _encrypted = true;
  bool _obscurePassword = true;
  bool _obscureConfirm = true;
  String? _passwordError;

  bool get _hasAnyCategory =>
      _includePayments ||
      _includeTemplatesAndAccount ||
      _includeBarcodeHistory ||
      _includeAppSettings;

  @override
  void dispose() {
    _passwordController.dispose();
    _confirmPasswordController.dispose();
    super.dispose();
  }

  String? _validatePassword() {
    if (!_encrypted) return null;
    final password = _passwordController.text;
    final confirm = _confirmPasswordController.text;
    if (password.length < 6) {
      return 'Mật khẩu cần tối thiểu 6 ký tự.';
    }
    if (password != confirm) {
      return 'Mật khẩu nhập lại chưa khớp.';
    }
    return null;
  }

  void _submit() {
    if (!_hasAnyCategory) return;
    final error = _validatePassword();
    if (error != null) {
      setState(() => _passwordError = error);
      return;
    }
    Navigator.of(context).pop(
      FullBackupOptions(
        includePayments: _includePayments,
        includeTemplatesAndAccount: _includeTemplatesAndAccount,
        includeBarcodeHistory: _includeBarcodeHistory,
        includeAppSettings: _includeAppSettings,
        encrypted: _encrypted,
        password: _encrypted ? _passwordController.text : null,
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      key: const ValueKey('full_backup_export_dialog'),
      scrollable: true,
      insetPadding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
      titlePadding: const EdgeInsets.fromLTRB(18, 16, 18, 8),
      contentPadding: const EdgeInsets.fromLTRB(16, 0, 16, 8),
      actionsPadding: const EdgeInsets.fromLTRB(14, 4, 14, 10),
      title: Row(
        children: [
          Icon(Icons.backup_outlined, color: Colors.indigo.shade700, size: 22),
          const SizedBox(width: 8),
          const Expanded(
            child: Text(
              'Sao lưu & Chuyển máy',
              style: TextStyle(fontSize: 17, fontWeight: FontWeight.bold),
            ),
          ),
        ],
      ),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          const Text(
            'Chọn dữ liệu cần xuất sang tệp sao lưu:',
            style: TextStyle(fontSize: 12.5, fontWeight: FontWeight.w600),
          ),
          const SizedBox(height: 4),
          _buildCategoryCheckbox(
            key: const ValueKey('backup_cat_payments'),
            title: 'Lịch sử đối soát & ảnh POD',
            value: _includePayments,
            onChanged: (v) => setState(() => _includePayments = v),
          ),
          _buildCategoryCheckbox(
            key: const ValueKey('backup_cat_templates'),
            title: 'Mẫu SMS, ghi chú nhanh & Tài khoản QR',
            value: _includeTemplatesAndAccount,
            onChanged: (v) => setState(() => _includeTemplatesAndAccount = v),
          ),
          _buildCategoryCheckbox(
            key: const ValueKey('backup_cat_barcodes'),
            title: 'Lịch sử quét mã vạch & ảnh',
            value: _includeBarcodeHistory,
            onChanged: (v) => setState(() => _includeBarcodeHistory = v),
          ),
          _buildCategoryCheckbox(
            key: const ValueKey('backup_cat_settings'),
            title: 'Cài đặt ứng dụng (âm thanh, rung, độ mờ)',
            value: _includeAppSettings,
            onChanged: (v) => setState(() => _includeAppSettings = v),
          ),
          if (!_hasAnyCategory)
            Padding(
              padding: const EdgeInsets.only(top: 4, bottom: 4),
              child: Text(
                'Hãy chọn ít nhất 1 mục dữ liệu để sao lưu.',
                key: const ValueKey('backup_category_error'),
                style: TextStyle(
                  fontSize: 12,
                  fontWeight: FontWeight.w600,
                  color: Colors.red.shade700,
                ),
              ),
            ),
          Padding(
            padding: const EdgeInsets.only(top: 2, bottom: 6),
            child: Text(
              'Không bao gồm mã máy, gói bản quyền hay tệp ghi âm cuộc gọi.',
              style: TextStyle(fontSize: 11.5, color: Colors.grey.shade600),
            ),
          ),
          const Divider(height: 12),
          SwitchListTile.adaptive(
            key: const ValueKey('backup_encrypt_switch'),
            contentPadding: EdgeInsets.zero,
            dense: true,
            value: _encrypted,
            onChanged: (v) => setState(() {
              _encrypted = v;
              if (!v) _passwordError = null;
            }),
            title: const Text(
              'Mã hóa bằng mật khẩu (AES-256)',
              style: TextStyle(fontSize: 13.5, fontWeight: FontWeight.w600),
            ),
            subtitle: Text(
              _encrypted
                  ? 'Xuất tệp .nvpttt được mã hóa an toàn'
                  : 'Xuất tệp .zip không mã hóa',
              style: TextStyle(fontSize: 11.5, color: Colors.grey.shade600),
            ),
          ),
          if (_encrypted) ...[
            const SizedBox(height: 6),
            TextField(
              key: const ValueKey('backup_password_field'),
              controller: _passwordController,
              obscureText: _obscurePassword,
              textInputAction: TextInputAction.next,
              onChanged: (_) {
                if (_passwordError != null) {
                  setState(() => _passwordError = null);
                }
              },
              decoration: InputDecoration(
                labelText: 'Mật khẩu mã hóa (tối thiểu 6 ký tự)',
                isDense: true,
                border: const OutlineInputBorder(),
                contentPadding: const EdgeInsets.symmetric(
                  horizontal: 12,
                  vertical: 10,
                ),
                suffixIcon: IconButton(
                  key: const ValueKey('backup_password_toggle'),
                  tooltip: _obscurePassword ? 'Hiện mật khẩu' : 'Ẩn mật khẩu',
                  icon: Icon(
                    _obscurePassword
                        ? Icons.visibility_outlined
                        : Icons.visibility_off_outlined,
                    size: 20,
                  ),
                  onPressed: () =>
                      setState(() => _obscurePassword = !_obscurePassword),
                ),
              ),
            ),
            const SizedBox(height: 8),
            TextField(
              key: const ValueKey('backup_confirm_password_field'),
              controller: _confirmPasswordController,
              obscureText: _obscureConfirm,
              textInputAction: TextInputAction.done,
              onSubmitted: (_) => _submit(),
              onChanged: (_) {
                if (_passwordError != null) {
                  setState(() => _passwordError = null);
                }
              },
              decoration: InputDecoration(
                labelText: 'Nhập lại mật khẩu',
                isDense: true,
                border: const OutlineInputBorder(),
                contentPadding: const EdgeInsets.symmetric(
                  horizontal: 12,
                  vertical: 10,
                ),
                suffixIcon: IconButton(
                  key: const ValueKey('backup_confirm_password_toggle'),
                  tooltip: _obscureConfirm ? 'Hiện mật khẩu' : 'Ẩn mật khẩu',
                  icon: Icon(
                    _obscureConfirm
                        ? Icons.visibility_outlined
                        : Icons.visibility_off_outlined,
                    size: 20,
                  ),
                  onPressed: () =>
                      setState(() => _obscureConfirm = !_obscureConfirm),
                ),
              ),
            ),
            if (_passwordError != null) ...[
              const SizedBox(height: 6),
              Text(
                _passwordError!,
                key: const ValueKey('backup_password_error'),
                style: TextStyle(
                  fontSize: 12,
                  fontWeight: FontWeight.w600,
                  color: Colors.red.shade700,
                ),
              ),
            ],
            const SizedBox(height: 8),
            Container(
              padding: const EdgeInsets.all(8),
              decoration: BoxDecoration(
                color: Colors.amber.shade50,
                borderRadius: BorderRadius.circular(8),
                border: Border.all(color: Colors.amber.shade300),
              ),
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Icon(
                    Icons.warning_amber_rounded,
                    size: 16,
                    color: Colors.amber.shade900,
                  ),
                  const SizedBox(width: 6),
                  Expanded(
                    child: Text(
                      'Hãy ghi nhớ mật khẩu này. Nếu quên, không thể giải mã hoặc khôi phục tệp sao lưu.',
                      style: TextStyle(
                        fontSize: 11.5,
                        color: Colors.amber.shade900,
                        height: 1.3,
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ] else ...[
            const SizedBox(height: 6),
            Container(
              padding: const EdgeInsets.all(8),
              decoration: BoxDecoration(
                color: Colors.orange.shade50,
                borderRadius: BorderRadius.circular(8),
                border: Border.all(color: Colors.orange.shade200),
              ),
              child: Text(
                'Bản sao .zip chứa SĐT, nội dung SMS và ảnh không mã hóa. Hãy cất giữ ở nơi riêng tư.',
                style: TextStyle(
                  fontSize: 11.5,
                  color: Colors.orange.shade900,
                  height: 1.3,
                ),
              ),
            ),
          ],
        ],
      ),
      actions: [
        TextButton(
          key: const ValueKey('backup_export_cancel_button'),
          onPressed: () => Navigator.of(context).pop(),
          child: const Text('Hủy'),
        ),
        FilledButton.icon(
          key: const ValueKey('backup_export_submit_button'),
          onPressed: _hasAnyCategory ? _submit : null,
          icon: Icon(
            _encrypted ? Icons.lock_outline : Icons.archive_outlined,
            size: 17,
          ),
          label: const Text('Xuất bản sao'),
        ),
      ],
    );
  }

  Widget _buildCategoryCheckbox({
    required Key key,
    required String title,
    required bool value,
    required ValueChanged<bool> onChanged,
  }) {
    return CheckboxListTile(
      key: key,
      dense: true,
      visualDensity: VisualDensity.compact,
      contentPadding: EdgeInsets.zero,
      controlAffinity: ListTileControlAffinity.leading,
      value: value,
      onChanged: (next) => onChanged(next ?? false),
      title: Text(
        title,
        style: const TextStyle(fontSize: 13),
      ),
    );
  }
}

class BackupPasswordPromptDialog extends StatefulWidget {
  const BackupPasswordPromptDialog({
    super.key,
    required this.fileName,
    required this.onSubmitPassword,
  });

  final String fileName;
  final Future<Map<String, dynamic>?> Function(String password)
      onSubmitPassword;

  @override
  State<BackupPasswordPromptDialog> createState() =>
      _BackupPasswordPromptDialogState();
}

class _BackupPasswordPromptDialogState
    extends State<BackupPasswordPromptDialog> {
  final TextEditingController _passwordController = TextEditingController();
  bool _obscurePassword = true;
  bool _submitting = false;
  String? _errorText;

  @override
  void dispose() {
    _passwordController.dispose();
    super.dispose();
  }

  Future<void> _submit() async {
    if (_submitting) return;
    final password = _passwordController.text;
    if (password.isEmpty) {
      setState(() => _errorText = 'Vui lòng nhập mật khẩu giải mã.');
      return;
    }

    setState(() {
      _submitting = true;
      _errorText = null;
    });

    try {
      final result = await widget.onSubmitPassword(password);
      if (!mounted) return;
      if (result == null) {
        setState(() {
          _submitting = false;
          _errorText = 'Không nhận được kết quả khôi phục.';
        });
        return;
      }
      if (result['wrongPassword'] == true) {
        setState(() {
          _submitting = false;
          _errorText = result['error']?.toString().trim().isNotEmpty == true
              ? result['error'].toString()
              : 'Sai mật khẩu hoặc tệp sao lưu đã bị hỏng';
        });
        return;
      }
      Navigator.of(context).pop(result);
    } on PlatformException catch (error) {
      if (!mounted) return;
      setState(() {
        _submitting = false;
        _errorText = error.message ?? 'Không giải mã được tệp sao lưu.';
      });
    } catch (error) {
      if (!mounted) return;
      setState(() {
        _submitting = false;
        _errorText = 'Không giải mã được tệp sao lưu: $error';
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      key: const ValueKey('backup_password_prompt_dialog'),
      scrollable: true,
      insetPadding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
      titlePadding: const EdgeInsets.fromLTRB(18, 16, 18, 8),
      contentPadding: const EdgeInsets.fromLTRB(16, 0, 16, 8),
      actionsPadding: const EdgeInsets.fromLTRB(14, 4, 14, 10),
      title: Row(
        children: [
          Icon(Icons.lock_outline_rounded, color: Colors.indigo.shade700, size: 22),
          const SizedBox(width: 8),
          const Expanded(
            child: Text(
              'Nhập mật khẩu sao lưu',
              style: TextStyle(fontSize: 17, fontWeight: FontWeight.bold),
            ),
          ),
        ],
      ),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Container(
            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
            decoration: BoxDecoration(
              color: Colors.indigo.shade50,
              borderRadius: BorderRadius.circular(8),
              border: Border.all(color: Colors.indigo.shade100),
            ),
            child: Row(
              children: [
                Icon(
                  Icons.insert_drive_file_outlined,
                  size: 16,
                  color: Colors.indigo.shade700,
                ),
                const SizedBox(width: 6),
                Expanded(
                  child: Text(
                    widget.fileName,
                    key: const ValueKey('restore_password_filename'),
                    maxLines: 2,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      fontSize: 12.5,
                      fontWeight: FontWeight.w600,
                      color: Colors.indigo.shade900,
                    ),
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 10),
          TextField(
            key: const ValueKey('restore_password_field'),
            controller: _passwordController,
            enabled: !_submitting,
            obscureText: _obscurePassword,
            textInputAction: TextInputAction.done,
            onSubmitted: (_) => _submit(),
            onChanged: (_) {
              if (_errorText != null) {
                setState(() => _errorText = null);
              }
            },
            decoration: InputDecoration(
              labelText: 'Mật khẩu giải mã',
              isDense: true,
              border: const OutlineInputBorder(),
              contentPadding: const EdgeInsets.symmetric(
                horizontal: 12,
                vertical: 10,
              ),
              suffixIcon: IconButton(
                key: const ValueKey('restore_password_toggle'),
                tooltip: _obscurePassword ? 'Hiện mật khẩu' : 'Ẩn mật khẩu',
                icon: Icon(
                  _obscurePassword
                      ? Icons.visibility_outlined
                      : Icons.visibility_off_outlined,
                  size: 20,
                ),
                onPressed: _submitting
                    ? null
                    : () => setState(() => _obscurePassword = !_obscurePassword),
              ),
            ),
          ),
          if (_errorText != null) ...[
            const SizedBox(height: 8),
            Container(
              padding: const EdgeInsets.all(8),
              decoration: BoxDecoration(
                color: Colors.red.shade50,
                borderRadius: BorderRadius.circular(8),
                border: Border.all(color: Colors.red.shade200),
              ),
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Icon(
                    Icons.error_outline_rounded,
                    size: 16,
                    color: Colors.red.shade700,
                  ),
                  const SizedBox(width: 6),
                  Expanded(
                    child: Text(
                      _errorText!,
                      key: const ValueKey('restore_password_error'),
                      style: TextStyle(
                        fontSize: 12,
                        fontWeight: FontWeight.w600,
                        color: Colors.red.shade800,
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ],
        ],
      ),
      actions: [
        TextButton(
          key: const ValueKey('restore_password_cancel_button'),
          onPressed: _submitting ? null : () => Navigator.of(context).pop(),
          child: const Text('Hủy'),
        ),
        FilledButton(
          key: const ValueKey('restore_password_submit_button'),
          onPressed: _submitting ? null : _submit,
          child: _submitting
              ? const SizedBox(
                  width: 16,
                  height: 16,
                  child: CircularProgressIndicator(
                    strokeWidth: 2,
                    color: Colors.white,
                  ),
                )
              : const Text('Giải mã & Khôi phục'),
        ),
      ],
    );
  }
}
