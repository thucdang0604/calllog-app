import 'dart:convert';
import 'dart:io';

import 'package:call_log_manager/screens/simple_home_screen.dart';
import 'package:call_log_manager/services/app_update_service.dart';
import 'package:call_log_manager/services/license_api_service.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  group('SmsPreviewFormatter & Vietnamese accent normalization', () {
    test('strips NFC/NFD Vietnamese accents and normalizes ₫/đ/Đ in single pass', () {
      const ascii = '19034108972011 Techcombank 250.000 VND';
      expect(
        identical(SmsPreviewFormatter.removeVietnameseAccents(ascii), ascii),
        isTrue,
      );

      expect(
        SmsPreviewFormatter.removeVietnameseAccents(
          'Đặng Trí Thức gửi đơn 250.000₫ ở cổng bảo vệ',
        ),
        'Dang Tri Thuc gui don 250.000d o cong bao ve',
      );

      const nfd = 'Nh\u0061\u0302\u0301n ha\u0300ng 0\u20AB';
      expect(
        SmsPreviewFormatter.removeVietnameseAccents(nfd),
        'Nhan hang 0d',
      );
    });

    test('matches FloatingWindowService.java SMS format and GSM segment counts', () {
      final normalMsg = SmsPreviewFormatter.buildPreviewMessage(
        template: '19034108972011 techcombank Đặng Trí Thức.',
        selectedNote: SmsQuickNote(
          label: 'Bảo vệ',
          content: 'gửi hàng tại bảo vệ',
        ),
      );
      expect(
        normalMsg,
        '19034108972011 techcombank Dang Tri Thuc. 250.000 VND - gui hang tai bao ve',
      );

      final zeroOrderMsg = SmsPreviewFormatter.buildPreviewMessage(
        template: '19034108972011 techcombank Dang Tri Thuc.',
        selectedNote: SmsQuickNote(
          label: 'Shopee 0đ',
          content: 'đơn shopee 0₫ gửi trong thùng EMG',
        ),
      );
      expect(
        zeroOrderMsg,
        'Don hang 0 VND - don shopee 0d gui trong thung EMG',
      );

      expect(SmsPreviewFormatter.segmentCount('a' * 160), 1);
      expect(SmsPreviewFormatter.segmentCount('a' * 161), 2);
      expect(SmsPreviewFormatter.segmentCount('a' * 306), 2);
      expect(SmsPreviewFormatter.segmentCount('a' * 307), 3);
    });
  });

  group('AppUpdateService asset & URL security helpers', () {
    test('selectReleaseApkAsset prefers calllog.apk and parses sha256 digest', () {
      const validSha =
          '0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef';
      final selected = AppUpdateService.selectReleaseApkAsset([
        {
          'name': 'other-tool.apk',
          'browser_download_url':
              'https://github.com/thucdang0604/calllog-app/releases/download/v1.1.0/other-tool.apk',
        },
        {
          'name': 'calllog.apk',
          'browser_download_url':
              'https://github.com/thucdang0604/calllog-app/releases/download/v1.1.0/calllog.apk',
          'digest': 'SHA256:$validSha',
        },
      ]);

      expect(selected, isNotNull);
      expect(selected!.downloadUrl, endsWith('/calllog.apk'));
      expect(selected.sha256, validSha);

      final fallback = AppUpdateService.selectReleaseApkAsset([
        {
          'name': 'release-v1.1.0.apk',
          'browser_download_url':
              'https://github.com/thucdang0604/calllog-app/releases/download/v1.1.0/release-v1.1.0.apk',
        },
      ]);
      expect(fallback?.downloadUrl, endsWith('/release-v1.1.0.apk'));
      expect(fallback?.sha256, isNull);

      final ambiguous = AppUpdateService.selectReleaseApkAsset([
        {'name': 'a.apk', 'browser_download_url': 'https://github.com/a.apk'},
        {'name': 'b.apk', 'browser_download_url': 'https://github.com/b.apk'},
      ]);
      expect(ambiguous, isNull);

      expect(
        () => AppUpdateService.parseSha256Digest('sha256:not_hex'),
        throwsFormatException,
      );
    });

    test('isAllowedUpdateDownloadUri enforces https and GitHub host allowlist', () {
      expect(
        AppUpdateService.isAllowedUpdateDownloadUri(
          Uri.parse(
            'https://github.com/thucdang0604/calllog-app/releases/download/v1/calllog.apk',
          ),
        ),
        isTrue,
      );
      expect(
        AppUpdateService.isAllowedUpdateDownloadUri(
          Uri.parse(
            'https://objects.githubusercontent.com/github-production-release-asset/123',
          ),
        ),
        isTrue,
      );
      expect(
        AppUpdateService.isAllowedUpdateDownloadUri(
          Uri.parse(
            'http://objects.githubusercontent.com/github-production-release-asset/123',
          ),
        ),
        isFalse,
      );
      expect(
        AppUpdateService.isAllowedUpdateDownloadUri(
          Uri.parse('https://evilgithubusercontent.com/calllog.apk'),
        ),
        isFalse,
      );
      expect(
        AppUpdateService.isAllowedUpdateDownloadUri(
          Uri.parse('https://user@github.com/calllog.apk'),
        ),
        isFalse,
      );

      final args = AppUpdateService.buildInstallArguments(
        '/cache/updates/calllog-1.1.0.apk',
        expectedSha256: 'abc123',
      );
      expect(args['filePath'], '/cache/updates/calllog-1.1.0.apk');
      expect(args['path'], '/cache/updates/calllog-1.1.0.apk');
      expect(args['expectedSha256'], 'abc123');
    });
  });

  group('LicenseApiService HTTPS, redirect, and size bounds', () {
    test('enforces HTTPS except loopback/emulator hosts', () {
      expect(
        LicenseApiService.isAllowedEndpointUri(
          Uri.parse('https://mylove-2026-sms-admin.web.app/api/orders'),
        ),
        isTrue,
      );
      expect(
        LicenseApiService.isAllowedEndpointUri(
          Uri.parse('http://10.0.2.2:5001/api/orders'),
        ),
        isTrue,
      );
      expect(
        LicenseApiService.isAllowedEndpointUri(
          Uri.parse('http://127.0.0.1:8080/api/orders'),
        ),
        isTrue,
      );
      expect(
        LicenseApiService.isAllowedEndpointUri(
          Uri.parse('http://mylove-2026-sms-admin.web.app/api/orders'),
        ),
        isFalse,
      );
    });

    test('blocks cleartext remote URLs, redirects, and oversized responses', () async {
      const insecure = LicenseApiService(baseUrl: 'http://example.com/api');
      await expectLater(
        insecure.syncLicense('SMS-12345678-12345678'),
        throwsA(isA<LicenseApiException>()),
      );

      final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
      addTearDown(() => server.close(force: true));

      var mode = 'ok';
      server.listen((request) async {
        await request.drain<void>();
        if (mode == 'redirect') {
          request.response.statusCode = HttpStatus.found;
          request.response.headers.set(
            HttpHeaders.locationHeader,
            'http://evil.example.com/api',
          );
          await request.response.close();
          return;
        }
        if (mode == 'oversized') {
          request.response.statusCode = HttpStatus.ok;
          request.response.add(
            List<int>.filled(LicenseApiService.maxResponseBytes + 1024, 0x61),
          );
          await request.response.close();
          return;
        }
        request.response.statusCode = HttpStatus.ok;
        request.response.headers.contentType = ContentType.json;
        request.response.write(
          jsonEncode({'success': true, 'licenseToken': 'tok_test'}),
        );
        await request.response.close();
      });

      final localClient = LicenseApiService(
        baseUrl: 'http://127.0.0.1:${server.port}/api',
      );

      final ok = await localClient.syncLicense('SMS-12345678-12345678');
      expect(ok['licenseToken'], 'tok_test');

      mode = 'redirect';
      await expectLater(
        localClient.syncLicense('SMS-12345678-12345678'),
        throwsA(isA<LicenseApiException>()),
      );

      mode = 'oversized';
      await expectLater(
        localClient.syncLicense('SMS-12345678-12345678'),
        throwsA(isA<LicenseApiException>()),
      );
    });
  });
}
