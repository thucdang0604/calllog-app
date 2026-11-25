class SmsPreviewFormatter {
  SmsPreviewFormatter._();

  static const String sampleTemplateHintText =
      'VD: STK 0123456789 - Ngan hang ABC - NGUYEN VAN A';

  static const String emptyTemplateWarningText =
      'Chưa có mẫu SMS tài khoản ngân hàng — Hãy nhập STK và tên ngân hàng trước khi gửi SMS nhanh';

  static const String emptyTemplatePreviewHint =
      'Chưa có mẫu STK — Nhập STK và tên ngân hàng ở trên để xem trước tin nhắn gửi khách (đơn 0đ vẫn gửi bình thường).';

  static final Map<int, int> _vietnameseRuneMap = _buildRuneMap();

  static Map<int, int> _buildRuneMap() {
    const groups = <String, String>{
      'a': 'àáảãạăằắẳẵặâầấẩẫậ',
      'A': 'ÀÁẢÃẠĂẰẮẲẴẶÂẦẤẨẪẬ',
      'd': 'đ₫',
      'D': 'Đ',
      'e': 'èéẻẽẹêềếểễệ',
      'E': 'ÈÉẺẼẸÊỀẾỂỄỆ',
      'i': 'ìíỉĩị',
      'I': 'ÌÍỈĨỊ',
      'o': 'òóỏõọôồốổỗộơờớởỡợ',
      'O': 'ÒÓỎÕỌÔỒỐỔỖỘƠỜỚỞỠỢ',
      'u': 'ùúủũụưừứửữự',
      'U': 'ÙÚỦŨỤƯỪỨỬỮỰ',
      'y': 'ỳýỷỹỵ',
      'Y': 'ỲÝỶỸỴ',
    };
    final map = <int, int>{};
    groups.forEach((ascii, accented) {
      final target = ascii.codeUnitAt(0);
      for (final rune in accented.runes) {
        map[rune] = target;
      }
    });
    return map;
  }

  static bool isTemplateEmpty(String template) => template.trim().isEmpty;

  /// Single-pass Vietnamese accent & `'₫' -> 'd'` stripper matching
  /// `FloatingWindowService.removeAccents` (both NFC precomposed & NFD marks).
  static String removeVietnameseAccents(String str) {
    if (str.isEmpty) return '';
    var hasNonAscii = false;
    for (var i = 0; i < str.length; i++) {
      if (str.codeUnitAt(i) >= 0x80) {
        hasNonAscii = true;
        break;
      }
    }
    if (!hasNonAscii) return str;

    final buffer = StringBuffer();
    for (final rune in str.runes) {
      // Strip Unicode Combining Diacritical Marks (NFD) just like Java \p{InCombiningDiacriticalMarks}+
      if (rune >= 0x0300 && rune <= 0x036F) {
        continue;
      }
      buffer.writeCharCode(_vietnameseRuneMap[rune] ?? rune);
    }
    return buffer.toString();
  }

  /// Formats the exact outgoing SMS body produced by `FloatingWindowService.sendSms`.
  ///
  /// For non-zero orders when [template] is empty/whitespace, returns `''` so the
  /// UI can display a clear setup hint rather than a misleading bankless preview
  /// (matching Android's guard that blocks non-zero quick SMS without a template).
  /// Zero-amount (`0đ`) orders do not require bank info and still render cleanly.
  static String buildPreviewMessage({
    required String template,
    SmsQuickNote? selectedNote,
    String sampleAmount = '250.000',
    bool forceZeroOrder = false,
  }) {
    final noteText = selectedNote == null
        ? ''
        : (selectedNote.content.trim().isNotEmpty
              ? selectedNote.content.trim()
              : selectedNote.label.trim());
    final noteLowerCheck = selectedNote == null
        ? ''
        : removeVietnameseAccents(
            '${selectedNote.label} ${selectedNote.content}',
          ).toLowerCase();

    final isZeroOrder =
        forceZeroOrder ||
        sampleAmount == '0' ||
        (noteLowerCheck.isNotEmpty &&
            (noteLowerCheck.contains('0d') ||
                noteLowerCheck.contains('0 vnd') ||
                noteLowerCheck.contains('0 d')));

    final baseTemplate = template.trim();
    if (!isZeroOrder && baseTemplate.isEmpty) {
      return '';
    }

    final String rawMessage;
    if (isZeroOrder) {
      const base0 = 'Don hang 0 VND';
      rawMessage = noteText.isNotEmpty ? '$base0 - $noteText' : base0;
    } else {
      final baseAmount = '$sampleAmount VND';
      rawMessage = noteText.isNotEmpty
          ? '$baseTemplate $baseAmount - $noteText'
          : '$baseTemplate $baseAmount';
    }
    return removeVietnameseAccents(rawMessage.trim());
  }

  static int segmentCount(String message) {
    final len = message.length;
    if (len == 0) return 0;
    if (len <= 160) return 1;
    return ((len - 1) ~/ 153) + 1;
  }
}

class SmsQuickNote {
  String label;
  String content;

  SmsQuickNote({required this.label, required this.content});

  String get displayLabel {
    final trimmedLabel = label.trim();
    if (trimmedLabel.isNotEmpty) return trimmedLabel;
    return content.trim();
  }

  Map<String, String> toJson() => {
        'label': label.trim(),
        'content': content.trim(),
      };

  factory SmsQuickNote.fromDynamic(dynamic item) {
    if (item is Map) {
      final l = (item['label'] ?? '').toString().trim();
      final c = (item['content'] ?? '').toString().trim();
      return SmsQuickNote(
        label: l.isNotEmpty ? l : c,
        content: c.isNotEmpty ? c : l,
      );
    } else if (item is String) {
      final s = item.trim();
      return SmsQuickNote(label: s, content: s);
    }
    return SmsQuickNote(label: '', content: '');
  }
}
