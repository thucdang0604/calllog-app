import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

class LicenseApiException implements Exception {
  const LicenseApiException(this.message);

  final String message;

  @override
  String toString() => message;
}

class LicenseApiService {
  const LicenseApiService({String? baseUrl}) : _customBaseUrl = baseUrl;

  static const String _defaultBaseUrl = String.fromEnvironment(
    'LICENSE_API_BASE_URL',
    defaultValue: 'https://mylove-2026-sms-admin.web.app/api',
  );
  static const int maxResponseBytes = 256 * 1024; // 256 KiB
  static final RegExp _trailingSlashesRegExp = RegExp(r'/+$');

  final String? _customBaseUrl;

  String get _effectiveBaseUrl => _customBaseUrl ?? _defaultBaseUrl;

  bool get isConfigured => _effectiveBaseUrl.trim().isNotEmpty;

  static bool isAllowedEndpointUri(Uri uri) {
    if (!uri.hasAuthority || uri.host.isEmpty || uri.userInfo.isNotEmpty) {
      return false;
    }
    final scheme = uri.scheme.toLowerCase();
    final host = uri.host.toLowerCase();
    if (scheme == 'https') return true;
    if (scheme == 'http' &&
        (host == '10.0.2.2' || host == '127.0.0.1' || host == 'localhost')) {
      return true;
    }
    return false;
  }

  Future<Map<String, dynamic>> createOrder({
    required String deviceId,
    required String plan,
  }) => _post('orders', {'deviceId': deviceId, 'plan': plan});

  Future<Map<String, dynamic>> checkOrderStatus({
    required String deviceId,
    required String paymentCode,
  }) => _post('orders/status', {
    'deviceId': deviceId,
    'paymentCode': paymentCode,
  });

  Future<Map<String, dynamic>> syncLicense(
    String deviceId, {
    int trialUsed = 0,
  }) => _post('license/sync', {
    'deviceId': deviceId,
    'trialUsed': trialUsed,
  });

  Future<Map<String, dynamic>> _post(
    String path,
    Map<String, Object?> body,
  ) async {
    if (!isConfigured) {
      throw const LicenseApiException(
        'Chưa cấu hình địa chỉ máy chủ bản quyền cho ứng dụng.',
      );
    }

    final base = _effectiveBaseUrl.trim().replaceFirst(
      _trailingSlashesRegExp,
      '',
    );
    final endpointUri = Uri.parse('$base/$path');
    if (!isAllowedEndpointUri(endpointUri)) {
      throw const LicenseApiException(
        'Địa chỉ máy chủ bản quyền phải sử dụng kết nối HTTPS an toàn.',
      );
    }

    final client = HttpClient()
      ..connectionTimeout = const Duration(seconds: 12);
    try {
      final request = await client
          .postUrl(endpointUri)
          .timeout(const Duration(seconds: 15));
      request.followRedirects = false;
      request.maxRedirects = 0;
      request.headers.contentType = ContentType.json;
      request.write(jsonEncode(body));
      final response = await request.close().timeout(
        const Duration(seconds: 15),
      );
      if (response.isRedirect ||
          (response.statusCode >= 300 && response.statusCode < 400)) {
        throw const LicenseApiException(
          'Máy chủ bản quyền trả về chuyển hướng không hợp lệ.',
        );
      }
      if (response.contentLength > maxResponseBytes) {
        throw const LicenseApiException(
          'Phản hồi từ máy chủ bản quyền vượt quá giới hạn cho phép.',
        );
      }

      final bytesBuilder = BytesBuilder(copy: false);
      await for (final chunk in response.timeout(const Duration(seconds: 15))) {
        if (bytesBuilder.length + chunk.length > maxResponseBytes) {
          throw const LicenseApiException(
            'Phản hồi từ máy chủ bản quyền vượt quá giới hạn cho phép.',
          );
        }
        bytesBuilder.add(chunk);
      }
      final responseText = utf8.decode(bytesBuilder.takeBytes());

      Map<String, dynamic> data;
      try {
        data = jsonDecode(responseText) as Map<String, dynamic>;
      } catch (_) {
        throw const LicenseApiException(
          'Máy chủ bản quyền trả về dữ liệu không hợp lệ.',
        );
      }
      if (response.statusCode < 200 || response.statusCode >= 300) {
        throw LicenseApiException(
          data['error']?.toString() ?? 'Không kết nối được máy chủ bản quyền.',
        );
      }
      if (data['success'] != true) {
        throw LicenseApiException(
          data['error']?.toString() ?? 'Yêu cầu bản quyền không thành công.',
        );
      }
      return data;
    } on LicenseApiException {
      rethrow;
    } on TimeoutException {
      throw const LicenseApiException(
        'Máy chủ phản hồi chậm. Vui lòng thử lại.',
      );
    } on SocketException {
      throw const LicenseApiException(
        'Không có kết nối mạng tới máy chủ bản quyền.',
      );
    } on FormatException {
      throw const LicenseApiException(
        'Địa chỉ máy chủ bản quyền không hợp lệ.',
      );
    } finally {
      client.close(force: true);
    }
  }
}
