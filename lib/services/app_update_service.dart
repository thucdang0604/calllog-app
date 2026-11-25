import 'dart:async';
import 'dart:convert';
import 'dart:ffi' show Abi;
import 'dart:io';
import 'dart:typed_data';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';

class AppUpdateService {
  static const _repository = 'thucdang0604/calllog-app';
  static const _lastCheckKey = 'app_update_last_check_ms';
  static const _pendingApkPathKey = 'app_update_pending_apk_path';
  static const _pendingSha256Key = 'app_update_pending_sha256';
  static const _readyApkPathKey = 'app_update_ready_apk_path';
  static const _readyVersionKey = 'app_update_ready_version';
  static const _readySha256Key = 'app_update_ready_sha256';
  static const _checkInterval = Duration(hours: 1);
  static const _platform = MethodChannel('call_log_manager_updates');

  static const int maxApkDownloadBytes = 200 * 1024 * 1024; // 200 MiB
  static const int maxReleaseMetadataBytes = 2 * 1024 * 1024; // 2 MiB
  static const int maxDownloadRedirects = 5;

  static final RegExp _safeVersionRegExp = RegExp(r'[^0-9.]');
  static final RegExp _leadingVRegExp = RegExp(r'^[vV]');
  static final RegExp _sha256HexRegExp = RegExp(r'^[0-9a-f]{64}$');

  bool _isChecking = false;
  bool _isDownloading = false;
  bool _isInstallingPending = false;
  bool _readyBannerShown = false;

  static String? parseSha256Digest(Object? rawDigest) {
    if (rawDigest is! String) return null;
    final trimmed = rawDigest.trim();
    if (trimmed.isEmpty) return null;
    if (!trimmed.toLowerCase().startsWith('sha256:')) {
      return null;
    }
    final hex = trimmed.substring(7).trim().toLowerCase();
    if (!_sha256HexRegExp.hasMatch(hex)) {
      throw const FormatException('Mã băm SHA-256 của APK không hợp lệ.');
    }
    return hex;
  }

  static final RegExp _x86TokenRegExp = RegExp(r'(?<![a-z0-9])x86(?![a-z0-9_])');

  static String? detectCurrentAndroidAbi() {
    if (!Platform.isAndroid) return null;
    return androidAbiNameFor(Abi.current());
  }

  static String? androidAbiNameFor(Abi abi) {
    if (abi == Abi.androidArm64) return 'arm64-v8a';
    if (abi == Abi.androidArm) return 'armeabi-v7a';
    if (abi == Abi.androidX64) return 'x86_64';
    if (abi == Abi.androidIA32) return 'x86';
    return null;
  }

  static String? normalizeAbiName(String? rawAbi) {
    if (rawAbi == null) return null;
    final clean = rawAbi.trim().toLowerCase();
    if (clean.isEmpty) return null;
    switch (clean) {
      case 'arm64-v8a':
      case 'arm64_v8a':
      case 'aarch64':
      case 'arm64':
        return 'arm64-v8a';
      case 'armeabi-v7a':
      case 'armeabi_v7a':
      case 'armv7':
      case 'arm':
        return 'armeabi-v7a';
      case 'x86_64':
      case 'x86-64':
      case 'amd64':
        return 'x86_64';
      case 'x86':
      case 'i386':
      case 'ia32':
        return 'x86';
      default:
        return clean;
    }
  }

  static String? extractAssetAbi(String assetName) {
    final normalized = assetName.trim().toLowerCase();
    if (normalized.contains('arm64-v8a') || normalized.contains('arm64_v8a')) {
      return 'arm64-v8a';
    }
    if (normalized.contains('armeabi-v7a') ||
        normalized.contains('armeabi_v7a')) {
      return 'armeabi-v7a';
    }
    if (normalized.contains('x86_64') || normalized.contains('x86-64')) {
      return 'x86_64';
    }
    if (_x86TokenRegExp.hasMatch(normalized)) {
      return 'x86';
    }
    return null;
  }

  static ({String downloadUrl, String? sha256})? selectReleaseApkAsset(
    List<dynamic> assets, {
    String? preferredAbi,
    List<String>? supportedAbis,
  }) {
    final apkAssets = <({Map<dynamic, dynamic> asset, String name, String? abi})>[];
    Map<dynamic, dynamic>? exactUniversal;
    Map<dynamic, dynamic>? explicitUniversal;

    for (final asset in assets) {
      if (asset is! Map) continue;
      final name = asset['name'];
      final url = asset['browser_download_url'];
      if (name is! String || url is! String || url.trim().isEmpty) continue;
      final normalizedName = name.trim().toLowerCase();
      if (!normalizedName.endsWith('.apk')) continue;
      apkAssets.add((
        asset: asset,
        name: normalizedName,
        abi: extractAssetAbi(normalizedName),
      ));
      if (normalizedName == 'calllog.apk') {
        exactUniversal ??= asset;
      } else if (normalizedName == 'calllog-universal.apk') {
        explicitUniversal ??= asset;
      }
    }

    final requestedAbis = <String>[];
    void addCandidateAbi(String? raw) {
      final normalized = normalizeAbiName(raw);
      if (normalized != null && !requestedAbis.contains(normalized)) {
        requestedAbis.add(normalized);
      }
    }

    addCandidateAbi(preferredAbi);
    if (supportedAbis != null) {
      for (final abi in supportedAbis) {
        addCandidateAbi(abi);
      }
    }

    Map<dynamic, dynamic>? abiMatch;
    for (final abi in requestedAbis) {
      final exactName = 'calllog-$abi.apk';
      for (final candidate in apkAssets) {
        if (candidate.name == exactName) {
          abiMatch = candidate.asset;
          break;
        }
      }
      if (abiMatch != null) break;

      final matchingCalllog = apkAssets
          .where((c) => c.abi == abi && c.name.startsWith('calllog'))
          .toList();
      if (matchingCalllog.length == 1) {
        abiMatch = matchingCalllog.first.asset;
        break;
      }

      final matchingAny = apkAssets.where((c) => c.abi == abi).toList();
      if (matchingAny.length == 1) {
        abiMatch = matchingAny.first.asset;
        break;
      }
    }

    final chosen =
        abiMatch ??
        exactUniversal ??
        explicitUniversal ??
        (apkAssets.length == 1 ? apkAssets.first.asset : null);
    if (chosen == null) return null;

    final downloadUrl = (chosen['browser_download_url'] as String).trim();
    final sha256 = parseSha256Digest(chosen['digest']);
    return (downloadUrl: downloadUrl, sha256: sha256);
  }

  static bool isAllowedUpdateDownloadUri(Uri uri) {
    if (!uri.hasAuthority || uri.host.isEmpty || uri.userInfo.isNotEmpty) {
      return false;
    }
    if (uri.scheme.toLowerCase() != 'https') return false;
    final host = uri.host.toLowerCase();
    return host == 'github.com' || host.endsWith('.githubusercontent.com');
  }

  static Map<String, Object?> buildInstallArguments(
    String apkPath, {
    String? expectedSha256,
  }) {
    final cleanSha = expectedSha256?.trim();
    return <String, Object?>{
      'filePath': apkPath,
      'path': apkPath,
      if (cleanSha != null && cleanSha.isNotEmpty) 'expectedSha256': cleanSha,
    };
  }

  static bool _isRedirectStatus(int statusCode) {
    return statusCode == HttpStatus.movedPermanently ||
        statusCode == HttpStatus.found ||
        statusCode == HttpStatus.seeOther ||
        statusCode == HttpStatus.temporaryRedirect ||
        statusCode == HttpStatus.permanentRedirect;
  }

  Future<void> checkForUpdate(
    BuildContext context, {
    bool forceCheck = false,
  }) async {
    if (_isChecking) {
      if (forceCheck) _showMessage(context, 'Đang kiểm tra bản cập nhật.');
      return;
    }
    _isChecking = true;

    HttpClient? client;
    try {
      final preferences = await SharedPreferences.getInstance();
      final now = DateTime.now().millisecondsSinceEpoch;
      final lastCheck = preferences.getInt(_lastCheckKey);
      final currentVersion = await _platform.invokeMethod<String>(
        'getAppVersion',
      );
      if (currentVersion == null || currentVersion.isEmpty) {
        throw const FormatException('Không đọc được phiên bản ứng dụng.');
      }
      if (!context.mounted) return;

      if (await _showReadyUpdateIfAvailable(
        context,
        preferences,
        currentVersion,
      )) {
        return;
      }
      if (!forceCheck &&
          lastCheck != null &&
          now >= lastCheck &&
          now - lastCheck < _checkInterval.inMilliseconds) {
        return;
      }
      if (_isDownloading) {
        if (forceCheck && context.mounted) {
          _showMessage(context, 'Bản cập nhật đang được tải ở chế độ nền.');
        }
        return;
      }

      client = HttpClient()..connectionTimeout = const Duration(seconds: 5);
      final request = await client
          .getUrl(
            Uri.parse(
              'https://api.github.com/repos/$_repository/releases/latest',
            ),
          )
          .timeout(const Duration(seconds: 6));
      request.followRedirects = false;
      request.maxRedirects = 0;
      request.headers
        ..set(HttpHeaders.acceptHeader, 'application/vnd.github+json')
        ..set(HttpHeaders.userAgentHeader, 'APP-NVPTTT');

      final response = await request.close().timeout(
        const Duration(seconds: 6),
      );
      if (response.statusCode != HttpStatus.ok) {
        throw HttpException('GitHub trả về mã ${response.statusCode}.');
      }
      if (response.contentLength > maxReleaseMetadataBytes) {
        throw const HttpException('Phản hồi GitHub vượt quá giới hạn.');
      }

      final metadataBytes = BytesBuilder(copy: false);
      await for (final chunk in response.timeout(const Duration(seconds: 6))) {
        if (metadataBytes.length + chunk.length > maxReleaseMetadataBytes) {
          throw const HttpException('Phản hồi GitHub vượt quá giới hạn.');
        }
        metadataBytes.add(chunk);
      }
      final responseBody = utf8.decode(metadataBytes.takeBytes());
      final decoded = jsonDecode(responseBody);
      if (decoded is! Map<String, dynamic> ||
          decoded['draft'] == true ||
          decoded['prerelease'] == true) {
        throw const FormatException('Không đọc được bản phát hành ổn định.');
      }

      final latestTag = decoded['tag_name'];
      final assets = decoded['assets'];
      if (latestTag is! String || assets is! List) {
        throw const FormatException('Thiếu thông tin phiên bản hoặc APK.');
      }

      final selectedAsset = selectReleaseApkAsset(
        assets,
        preferredAbi: detectCurrentAndroidAbi(),
      );
      final downloadUri = selectedAsset == null
          ? null
          : Uri.tryParse(selectedAsset.downloadUrl);
      if (downloadUri == null ||
          downloadUri.scheme != 'https' ||
          downloadUri.host != 'github.com' ||
          !downloadUri.path.startsWith('/$_repository/releases/download/')) {
        throw const FormatException('Không tìm thấy APK cập nhật hợp lệ.');
      }
      final expectedSha256 = selectedAsset?.sha256;

      final latestVersion = _versionParts(latestTag);
      final installedVersion = _versionParts(currentVersion);
      if (latestVersion == null || installedVersion == null) {
        throw const FormatException('Không đọc được số phiên bản.');
      }

      // Save only successful checks; temporary network errors must not delay retries.
      await preferences.setInt(_lastCheckKey, now);

      if (!_isNewer(latestVersion, installedVersion)) {
        if (forceCheck && context.mounted) {
          _showMessage(
            context,
            'Bạn đang dùng phiên bản mới nhất (${_displayVersion(currentVersion)}).',
          );
        }
        return;
      }

      if (!context.mounted) return;
      await showDialog<void>(
        context: context,
        builder: (dialogContext) => AlertDialog(
          title: const Text('Có bản cập nhật mới'),
          content: Text(
            'Phiên bản ${_displayVersion(latestTag)} đã sẵn sàng. '
            'Bạn đang dùng phiên bản ${_displayVersion(currentVersion)}.\n\n'
            'APK sẽ được tải ngay trong ứng dụng. Android sẽ yêu cầu bạn '
            'xác nhận cài đặt.',
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.of(dialogContext).pop(),
              child: const Text('Để sau'),
            ),
            FilledButton.icon(
              onPressed: () {
                Navigator.of(dialogContext).pop();
                unawaited(
                  _downloadInBackground(
                    context,
                    downloadUri,
                    latestTag,
                    expectedSha256: expectedSha256,
                  ),
                );
              },
              icon: const Icon(Icons.download),
              label: const Text('Tải cập nhật'),
            ),
          ],
        ),
      );
    } catch (_) {
      if (forceCheck && context.mounted) {
        _showMessage(
          context,
          'Không kiểm tra được cập nhật. Hãy kiểm tra kết nối Internet rồi thử lại.',
        );
      }
    } finally {
      client?.close(force: true);
      _isChecking = false;
    }
  }

  Future<void> resumePendingInstallation(BuildContext context) async {
    if (_isInstallingPending) return;
    _isInstallingPending = true;
    try {
      final preferences = await SharedPreferences.getInstance();
      final apkPath = preferences.getString(_pendingApkPathKey);
      final readyPath = preferences.getString(_readyApkPathKey);
      if ((apkPath == null || apkPath.isEmpty) &&
          (readyPath == null || readyPath.isEmpty)) {
        return;
      }

      if (apkPath == null || apkPath.isEmpty) {
        final currentVersion = await _platform.invokeMethod<String>(
          'getAppVersion',
        );
        if (currentVersion != null && context.mounted) {
          await _showReadyUpdateIfAvailable(
            context,
            preferences,
            currentVersion,
          );
        }
        return;
      }

      final pendingSha256 =
          preferences.getString(_pendingSha256Key) ??
          preferences.getString(_readySha256Key);
      final canInstall = await _platform.invokeMethod<bool>('canInstallApk');
      if (canInstall != true) {
        if (context.mounted) {
          final readyVersion = preferences.getString(_readyVersionKey);
          if (readyPath != null && readyVersion != null) {
            _showReadyBanner(
              context,
              readyPath,
              readyVersion,
              expectedSha256: preferences.getString(_readySha256Key),
            );
            _showMessage(
              context,
              'Cho phép Delivery Support cài ứng dụng rồi quay lại để tiếp tục.',
            );
          } else {
            _showMessage(
              context,
              'Cho phép Delivery Support cài ứng dụng để tiếp tục cập nhật.',
            );
          }
        }
        return;
      }
      final started = await _platform.invokeMethod<bool>(
        'installUpdateApk',
        buildInstallArguments(apkPath, expectedSha256: pendingSha256),
      );
      if (started == true) {
        await preferences.remove(_pendingApkPathKey);
        await preferences.remove(_pendingSha256Key);
      } else if (context.mounted) {
        _showMessage(context, 'Không mở được trình cài đặt Android.');
      }
    } catch (_) {
      if (context.mounted) {
        _showMessage(context, 'Không mở được trình cài đặt Android.');
      }
    } finally {
      _isInstallingPending = false;
    }
  }

  Future<void> _downloadInBackground(
    BuildContext context,
    Uri downloadUri,
    String version, {
    String? expectedSha256,
  }) async {
    if (_isDownloading) return;
    _isDownloading = true;
    if (context.mounted) {
      _showMessage(
        context,
        'Đang tải bản cập nhật ở nền. Bạn vẫn có thể sử dụng ứng dụng.',
      );
    }

    try {
      final apkPath = await _downloadApk(downloadUri, version);
      final preferences = await SharedPreferences.getInstance();
      await preferences.setString(_readyApkPathKey, apkPath);
      await preferences.setString(_readyVersionKey, version);
      if (expectedSha256 != null && expectedSha256.isNotEmpty) {
        await preferences.setString(_readySha256Key, expectedSha256);
      } else {
        await preferences.remove(_readySha256Key);
      }
      if (context.mounted) {
        _showReadyBanner(
          context,
          apkPath,
          version,
          expectedSha256: expectedSha256,
        );
      }
    } catch (_) {
      if (context.mounted) {
        _showMessage(
          context,
          'Tải bản cập nhật chưa thành công. Hãy thử lại sau.',
        );
      }
    } finally {
      _isDownloading = false;
    }
  }

  Future<String> _downloadApk(Uri downloadUri, String version) async {
    final safeVersion = version.replaceAll(_safeVersionRegExp, '_');
    final apkPath = await _platform.invokeMethod<String>('getUpdateApkPath', {
      'version': safeVersion,
    });
    if (apkPath == null || apkPath.isEmpty) {
      throw const FileSystemException('Không tạo được tệp APK cập nhật.');
    }

    if (!isAllowedUpdateDownloadUri(downloadUri)) {
      throw const HttpException('Địa chỉ tải APK cập nhật không hợp lệ.');
    }

    final apkFile = File(apkPath);
    await apkFile.parent.create(recursive: true);
    final partialFile = File('${apkFile.path}.part');
    if (await partialFile.exists()) await partialFile.delete();

    final client = HttpClient()
      ..connectionTimeout = const Duration(seconds: 20)
      ..userAgent = 'APP-NVPTTT';
    try {
      var currentUri = downloadUri;
      late HttpClientResponse response;
      for (var redirectCount = 0; ; redirectCount++) {
        final request = await client
            .getUrl(currentUri)
            .timeout(const Duration(seconds: 30));
        request.followRedirects = false;
        request.maxRedirects = 0;
        request.headers.set(
          HttpHeaders.acceptHeader,
          'application/octet-stream',
        );
        final currentResponse = await request.close().timeout(
          const Duration(seconds: 30),
        );
        if (_isRedirectStatus(currentResponse.statusCode)) {
          final location = currentResponse.headers.value(
            HttpHeaders.locationHeader,
          );
          await currentResponse.drain<void>();
          if (redirectCount >= maxDownloadRedirects) {
            throw const HttpException('Quá số lần chuyển hướng khi tải APK.');
          }
          if (location == null || location.trim().isEmpty) {
            throw const HttpException(
              'Thiếu địa chỉ chuyển hướng khi tải APK.',
            );
          }
          final nextUri = currentUri.resolve(location.trim());
          if (!isAllowedUpdateDownloadUri(nextUri)) {
            throw const HttpException(
              'Địa chỉ tải APK chuyển hướng không an toàn.',
            );
          }
          currentUri = nextUri;
          continue;
        }
        response = currentResponse;
        break;
      }

      if (response.statusCode != HttpStatus.ok) {
        throw HttpException('Máy chủ tải APK trả về ${response.statusCode}.');
      }
      if (response.contentLength > maxApkDownloadBytes) {
        throw const FileSystemException('Tệp APK vượt quá giới hạn 200 MB.');
      }

      final totalBytes = response.contentLength > 0
          ? response.contentLength
          : 0;
      var receivedBytes = 0;
      final sink = partialFile.openWrite();
      try {
        await for (final chunk in response.timeout(
          const Duration(seconds: 90),
          onTimeout: (eventSink) {
            eventSink.addError(
              const SocketException('Tải xuống bị gián đoạn.'),
            );
            eventSink.close();
          },
        )) {
          receivedBytes += chunk.length;
          if (receivedBytes > maxApkDownloadBytes) {
            throw const FileSystemException(
              'Tệp APK vượt quá giới hạn 200 MB.',
            );
          }
          sink.add(chunk);
        }
        await sink.flush();
      } finally {
        await sink.close();
      }

      if (receivedBytes == 0 ||
          (totalBytes > 0 && receivedBytes != totalBytes)) {
        throw const FileSystemException('Tệp APK tải về không đầy đủ.');
      }
      if (await apkFile.exists()) await apkFile.delete();
      final completedFile = await partialFile.rename(apkFile.path);
      return completedFile.path;
    } catch (_) {
      if (await partialFile.exists()) await partialFile.delete();
      rethrow;
    } finally {
      client.close(force: true);
    }
  }

  Future<void> _installReadyApk(
    BuildContext context,
    String apkPath, {
    String? expectedSha256,
  }) async {
    try {
      final preferences = await SharedPreferences.getInstance();
      final effectiveSha256 =
          expectedSha256 ?? preferences.getString(_readySha256Key);
      await preferences.setString(_pendingApkPathKey, apkPath);
      if (effectiveSha256 != null && effectiveSha256.isNotEmpty) {
        await preferences.setString(_pendingSha256Key, effectiveSha256);
      } else {
        await preferences.remove(_pendingSha256Key);
      }
      final started = await _platform.invokeMethod<bool>(
        'installUpdateApk',
        buildInstallArguments(apkPath, expectedSha256: effectiveSha256),
      );
      if (started == true) {
        await preferences.remove(_pendingApkPathKey);
        await preferences.remove(_pendingSha256Key);
      }

      if (context.mounted) {
        _showMessage(
          context,
          started == true
              ? 'Hãy xác nhận cài đặt trong cửa sổ Android.'
              : 'Hãy cho phép Delivery Support cài ứng dụng rồi quay lại để tiếp tục.',
        );
      }
    } catch (_) {
      if (context.mounted) {
        _showMessage(context, 'Không mở được trình cài đặt Android.');
      }
    }
  }

  Future<bool> _showReadyUpdateIfAvailable(
    BuildContext context,
    SharedPreferences preferences,
    String currentVersion,
  ) async {
    final apkPath = preferences.getString(_readyApkPathKey);
    final version = preferences.getString(_readyVersionKey);
    if (apkPath == null || version == null) return false;

    final readyParts = _versionParts(version);
    final currentParts = _versionParts(currentVersion);
    if (readyParts == null ||
        currentParts == null ||
        !_isNewer(readyParts, currentParts) ||
        !await File(apkPath).exists()) {
      await preferences.remove(_readyApkPathKey);
      await preferences.remove(_readyVersionKey);
      await preferences.remove(_readySha256Key);
      return false;
    }

    if (context.mounted) {
      _showReadyBanner(
        context,
        apkPath,
        version,
        expectedSha256: preferences.getString(_readySha256Key),
      );
    }
    return true;
  }

  void _showReadyBanner(
    BuildContext context,
    String apkPath,
    String version, {
    String? expectedSha256,
  }) {
    if (_readyBannerShown) return;
    final messenger = ScaffoldMessenger.maybeOf(context);
    if (messenger == null) return;

    _readyBannerShown = true;
    messenger.showMaterialBanner(
      MaterialBanner(
        leading: const Icon(Icons.system_update_alt),
        content: Text('Bản cập nhật ${_displayVersion(version)} đã tải xong.'),
        actions: [
          TextButton(
            onPressed: () {
              _readyBannerShown = false;
              messenger.hideCurrentMaterialBanner();
            },
            child: const Text('Để sau'),
          ),
          FilledButton(
            onPressed: () {
              _readyBannerShown = false;
              messenger.hideCurrentMaterialBanner();
              unawaited(
                _installReadyApk(
                  context,
                  apkPath,
                  expectedSha256: expectedSha256,
                ),
              );
            },
            child: const Text('Cài đặt'),
          ),
        ],
      ),
    );
  }

  void _showMessage(BuildContext context, String message) {
    ScaffoldMessenger.maybeOf(
      context,
    )?.showSnackBar(SnackBar(content: Text(message)));
  }

  static List<int>? _versionParts(String value) {
    final normalized = value
        .trim()
        .replaceFirst(_leadingVRegExp, '')
        .split('+')
        .first;
    final parts = normalized.split('.');
    if (parts.isEmpty) return null;

    final numbers = <int>[];
    for (final part in parts) {
      final number = int.tryParse(part);
      if (number == null) return null;
      numbers.add(number);
    }
    return numbers;
  }

  static bool _isNewer(List<int> latest, List<int> installed) {
    final length = latest.length > installed.length
        ? latest.length
        : installed.length;
    for (var index = 0; index < length; index++) {
      final latestPart = index < latest.length ? latest[index] : 0;
      final installedPart = index < installed.length ? installed[index] : 0;
      if (latestPart != installedPart) return latestPart > installedPart;
    }
    return false;
  }

  static String _displayVersion(String version) =>
      version.trim().replaceFirst(_leadingVRegExp, '').split('+').first;
}
