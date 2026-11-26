import 'package:flutter/material.dart';

import '../tab_guide_banner.dart';
import 'sms_preview_formatter.dart';

class HomeMessagingQrTab extends StatelessWidget {
  const HomeMessagingQrTab({
    super.key,
    required this.isLoading,
    required this.smsTemplateController,
    required this.quickNotes,
    this.routePresets = const [],
    this.activeRoutePresetId = SmsRoutePreset.defaultPresetId,
    required this.previewSelectedNoteIndex,
    required this.hasSmsPermission,
    required this.hasIncomingSmsPermission,
    required this.isAutoFakeSmsIntent,
    required this.licenseDetails,
    required this.onSelectPreviewNoteIndex,
    this.onSelectRoutePreset,
    this.onCreateRoutePreset,
    this.onEditActiveRoutePreset,
    required this.onAddQuickNote,
    required this.onEditQuickNote,
    required this.onDeleteQuickNote,
    required this.onSaveTemplate,
    required this.onRequestSmsPermission,
    required this.onRequestIncomingSmsPermission,
    required this.onToggleAutoFakeSmsIntent,
    required this.onOpenLicenseSheet,
    required this.onOpenPaymentAccountSettings,
  });

  final bool isLoading;
  final TextEditingController smsTemplateController;
  final List<SmsQuickNote> quickNotes;
  final List<SmsRoutePreset> routePresets;
  final String activeRoutePresetId;
  final int? previewSelectedNoteIndex;
  final bool hasSmsPermission;
  final bool hasIncomingSmsPermission;
  final bool isAutoFakeSmsIntent;
  final Map<String, dynamic>? licenseDetails;
  final ValueChanged<int?> onSelectPreviewNoteIndex;
  final ValueChanged<String>? onSelectRoutePreset;
  final VoidCallback? onCreateRoutePreset;
  final VoidCallback? onEditActiveRoutePreset;
  final VoidCallback onAddQuickNote;
  final ValueChanged<int> onEditQuickNote;
  final ValueChanged<int> onDeleteQuickNote;
  final VoidCallback onSaveTemplate;
  final VoidCallback onRequestSmsPermission;
  final VoidCallback onRequestIncomingSmsPermission;
  final ValueChanged<bool> onToggleAutoFakeSmsIntent;
  final VoidCallback onOpenLicenseSheet;
  final VoidCallback onOpenPaymentAccountSettings;

  @override
  Widget build(BuildContext context) {
    return SingleChildScrollView(
      physics: const AlwaysScrollableScrollPhysics(),
      padding: const EdgeInsets.fromLTRB(12, 8, 12, 20),
      child: Column(
        children: [
          const TabGuideBanner(
            title: 'Hướng dẫn cài đặt & sử dụng Nhắn tin QR',
            accentColor: Colors.green,
            sections: [
              TabGuideSection(
                heading: '1. Cài đặt SMS & Quyền nhận phản hồi',
                steps: [
                  'Bấm "Cấp quyền SMS" ở cuối thẻ dưới để gửi SMS nhanh trực tiếp từ popup nổi qua SIM.',
                  'Bấm "Cấp quyền nhận SMS" để app tự nhận biết khi khách trả lời SMS trên các đơn đang chờ chuyển khoản.',
                  'Nếu bật "SMS ảo cho icon SMS từ app": mở SMS từ app giao hàng sẽ ghi vào mục Đã gửi mà không tốn cước. Xong việc nhớ giữ app SMS chính làm mặc định để không lỡ tin nhắn mới.',
                ],
              ),
              TabGuideSection(
                heading: '2. Soạn mẫu tin & Nút ghi chú nhanh',
                steps: [
                  'Nhập mẫu nội dung đứng trước số tiền (VD: Số TK + Ngân hàng + Tên chủ TK). App tự bỏ dấu tiếng Việt để tối ưu vừa 1 SMS (160 ký tự) và hiển thị xem trước ngay bên dưới.',
                  'Tạo tối đa 6 "Nút mẫu ghi chú nhanh" (nhãn ngắn + nội dung đính sau số tiền) để bấm 1 chạm trên popup nổi không cần gõ tay.',
                ],
              ),
              TabGuideSection(
                heading: '3. Cài đặt Tài khoản & QR tĩnh Zalo',
                steps: [
                  'Mở mục "Cấu hình Tài khoản QR Zalo" bên dưới, chọn đúng ngân hàng (VietQR), nhập Số tài khoản và Tên chủ tài khoản.',
                  'Đợi QR tĩnh xem trước tải xong, dùng app ngân hàng quét thử kiểm tra đúng người nhận rồi tick xác nhận và Lưu.',
                ],
              ),
              TabGuideSection(
                heading: '4. Cách gửi SMS / QR Zalo từ popup nổi',
                steps: [
                  'Chạm bong bóng nổi → chọn biểu tượng tin nhắn cạnh SĐT khách → nhập Số tiền (và chạm ghi chú nhanh nếu cần).',
                  'Bấm nút SMS để gửi SIM và quét mã vận đơn; hoặc bấm nút Z (Zalo) để quét mã đơn, tự chuẩn bị QR tĩnh & mở thẳng Zalo theo SĐT khách (chỉ việc dán nội dung và gửi ảnh QR).',
                ],
              ),
            ],
            highlightNote:
                'Mọi đơn gửi qua SMS hay Zalo có kèm số tiền đều tự lưu sang tab Đối soát (mục Chờ chuyển) để bạn theo dõi tiền về.',
          ),
          if (!isLoading) _buildSmsTemplateCard(),
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
            child: Card(
              color: Colors.green.shade50.withValues(alpha: 0.5),
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(10),
                side: BorderSide(color: Colors.green.shade200),
              ),
              child: ListTile(
                leading: Icon(
                  Icons.account_balance_outlined,
                  color: Colors.green.shade800,
                ),
                title: const Text(
                  'Cấu hình Tài khoản QR Zalo',
                  style: TextStyle(fontWeight: FontWeight.bold, fontSize: 14),
                ),
                subtitle: const Text(
                  'Thiết lập ngân hàng và quét xác nhận QR tĩnh',
                  style: TextStyle(fontSize: 12),
                ),
                trailing: const Icon(Icons.chevron_right),
                onTap: onOpenPaymentAccountSettings,
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildSmsTemplateCard() {
    return Container(
      margin: const EdgeInsets.all(16),
      padding: const EdgeInsets.all(16),
      decoration: BoxDecoration(
        color: Colors.white,
        borderRadius: BorderRadius.circular(12),
        boxShadow: [
          BoxShadow(
            color: Colors.black.withValues(alpha: 0.05),
            blurRadius: 8,
            offset: const Offset(0, 2),
          ),
        ],
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(Icons.sms, color: Colors.green[700], size: 22),
              const SizedBox(width: 8),
              Expanded(
                child: Text(
                  'Cấu hình Tin nhắn Nhanh (SMS)',
                  style: TextStyle(
                    fontSize: 16,
                    fontWeight: FontWeight.bold,
                    color: Colors.green[800],
                  ),
                ),
              ),
            ],
          ),
          const SizedBox(height: 12),
          if (routePresets.isNotEmpty) ...[
            _buildRoutePresetSwitcher(),
            const SizedBox(height: 12),
          ],
          _buildLicenseBanner(),
          const SizedBox(height: 8),
          _buildAutoFakeSmsSwitch(),
          const SizedBox(height: 12),
          ValueListenableBuilder<TextEditingValue>(
            valueListenable: smsTemplateController,
            builder: (context, value, _) {
              if (!SmsPreviewFormatter.isTemplateEmpty(value.text)) {
                return const SizedBox.shrink();
              }
              return Container(
                margin: const EdgeInsets.only(bottom: 10),
                padding: const EdgeInsets.symmetric(
                  horizontal: 10,
                  vertical: 9,
                ),
                decoration: BoxDecoration(
                  color: Colors.amber.shade50,
                  borderRadius: BorderRadius.circular(8),
                  border: Border.all(color: Colors.amber.shade400),
                ),
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Icon(
                      Icons.warning_amber_rounded,
                      color: Colors.amber.shade900,
                      size: 19,
                    ),
                    const SizedBox(width: 8),
                    Expanded(
                      child: Text(
                        SmsPreviewFormatter.emptyTemplateWarningText,
                        style: TextStyle(
                          fontSize: 12,
                          fontWeight: FontWeight.w600,
                          color: Colors.amber.shade900,
                          height: 1.35,
                        ),
                      ),
                    ),
                  ],
                ),
              );
            },
          ),
          TextField(
            controller: smsTemplateController,
            maxLines: 2,
            decoration: InputDecoration(
              labelText: 'Mẫu nội dung tin nhắn (trước số tiền)',
              hintText: SmsPreviewFormatter.sampleTemplateHintText,
              border: OutlineInputBorder(
                borderRadius: BorderRadius.circular(8),
              ),
              contentPadding: const EdgeInsets.all(10),
            ),
            style: const TextStyle(fontSize: 13),
          ),
          const SizedBox(height: 12),
          ValueListenableBuilder<TextEditingValue>(
            valueListenable: smsTemplateController,
            builder: (_, value, __) => _buildLiveSmsPreview(value.text),
          ),
          const SizedBox(height: 16),
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              const Expanded(
                child: Text(
                  'Nút mẫu ghi chú nhanh (Tối đa 6)',
                  style: TextStyle(fontSize: 13, fontWeight: FontWeight.bold),
                ),
              ),
              const SizedBox(width: 8),
              Text(
                '${quickNotes.length}/6',
                style: TextStyle(
                  fontSize: 12,
                  color: quickNotes.length >= 6
                      ? Colors.orange
                      : Colors.grey[600],
                  fontWeight: FontWeight.bold,
                ),
              ),
            ],
          ),
          const SizedBox(height: 4),
          Text(
            'Chọn trên cửa sổ nổi để bấm 1 chạm đính kèm vào tin nhắn (tự động bỏ dấu để tối ưu 160 ký tự)',
            style: TextStyle(fontSize: 11, color: Colors.grey[600]),
          ),
          const SizedBox(height: 8),
          if (quickNotes.isEmpty)
            Container(
              padding: const EdgeInsets.all(12),
              decoration: BoxDecoration(
                color: Colors.grey[100],
                borderRadius: BorderRadius.circular(8),
              ),
              child: const Center(
                child: Text(
                  'Chưa có mẫu ghi chú nào. Hãy thêm mẫu bên dưới.',
                  style: TextStyle(fontSize: 12, color: Colors.grey),
                ),
              ),
            )
          else
            Wrap(
              spacing: 6,
              runSpacing: 6,
              children: List.generate(quickNotes.length, (idx) {
                final note = quickNotes[idx];
                final hasDistinctContent =
                    note.label.isNotEmpty &&
                    note.content.isNotEmpty &&
                    note.label.trim().toLowerCase() !=
                        note.content.trim().toLowerCase();
                return Tooltip(
                  message: 'SMS gửi đi: "${note.content}"',
                  child: InputChip(
                    avatar: CircleAvatar(
                      backgroundColor: Colors.blue[700],
                      child: Text(
                        '${idx + 1}',
                        style: const TextStyle(
                          fontSize: 10,
                          color: Colors.white,
                        ),
                      ),
                    ),
                    label: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Text(
                          note.displayLabel,
                          style: const TextStyle(
                            fontSize: 12,
                            fontWeight: FontWeight.bold,
                          ),
                        ),
                        if (hasDistinctContent)
                          Text(
                            note.content,
                            style: TextStyle(
                              fontSize: 10,
                              color: Colors.blueGrey[800],
                            ),
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                          ),
                      ],
                    ),
                    onPressed: () => onEditQuickNote(idx),
                    onDeleted: () => onDeleteQuickNote(idx),
                    deleteIcon: const Icon(Icons.close, size: 16),
                    deleteButtonTooltipMessage: 'Xóa mẫu này',
                    backgroundColor: Colors.blue.withValues(alpha: 0.08),
                    side: BorderSide(color: Colors.blue.withValues(alpha: 0.3)),
                  ),
                );
              }),
            ),
          const SizedBox(height: 8),
          if (quickNotes.length < 6)
            Align(
              alignment: Alignment.centerLeft,
              child: TextButton.icon(
                onPressed: onAddQuickNote,
                icon: const Icon(Icons.add, size: 18),
                label: Text(
                  'Thêm nút ghi chú (${6 - quickNotes.length} vị trí còn lại)',
                ),
                style: TextButton.styleFrom(
                  foregroundColor: Colors.blue[800],
                  padding: const EdgeInsets.symmetric(
                    horizontal: 8,
                    vertical: 4,
                  ),
                ),
              ),
            ),
          const SizedBox(height: 12),
          Row(
            children: [
              Expanded(
                child: ElevatedButton.icon(
                  onPressed: onSaveTemplate,
                  icon: const Icon(Icons.save, size: 18),
                  label: const Text('Lưu mẫu SMS'),
                  style: ElevatedButton.styleFrom(
                    backgroundColor: Colors.green[700],
                    foregroundColor: Colors.white,
                    padding: const EdgeInsets.symmetric(vertical: 10),
                    shape: RoundedRectangleBorder(
                      borderRadius: BorderRadius.circular(8),
                    ),
                  ),
                ),
              ),
              const SizedBox(width: 8),
              OutlinedButton.icon(
                onPressed: onRequestSmsPermission,
                icon: Icon(
                  hasSmsPermission
                      ? Icons.check_circle
                      : Icons.warning_amber_rounded,
                  color: hasSmsPermission ? Colors.green : Colors.orange,
                  size: 18,
                ),
                label: Text(
                  hasSmsPermission ? 'Đã có quyền' : 'Cấp quyền SMS',
                  style: TextStyle(
                    color: hasSmsPermission
                        ? Colors.green[700]
                        : Colors.orange[800],
                    fontWeight: FontWeight.bold,
                  ),
                ),
                style: OutlinedButton.styleFrom(
                  side: BorderSide(
                    color: hasSmsPermission ? Colors.green : Colors.orange,
                  ),
                  padding: const EdgeInsets.symmetric(
                    vertical: 10,
                    horizontal: 12,
                  ),
                  shape: RoundedRectangleBorder(
                    borderRadius: BorderRadius.circular(8),
                  ),
                ),
              ),
            ],
          ),
          const SizedBox(height: 12),
          Text(
            'SMS đến từ số khách đang có đơn chờ sẽ được lưu làm dấu hiệu phản hồi và làm nổi bật các đơn cùng số. Ứng dụng không tự đánh dấu đã nhận tiền.',
            style: TextStyle(fontSize: 12, color: Colors.grey[700]),
          ),
          const SizedBox(height: 8),
          Align(
            alignment: Alignment.centerRight,
            child: OutlinedButton.icon(
              onPressed:
                  hasIncomingSmsPermission ? null : onRequestIncomingSmsPermission,
              icon: Icon(
                hasIncomingSmsPermission
                    ? Icons.mark_chat_read_outlined
                    : Icons.mark_chat_unread_outlined,
                size: 18,
              ),
              label: Text(
                hasIncomingSmsPermission
                    ? 'Đã bật nhận SMS'
                    : 'Cấp quyền nhận SMS',
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildRoutePresetSwitcher() {
    final canAddMore = routePresets.length < SmsRoutePreset.maxPresets;
    return Container(
      key: const ValueKey('route_preset_switcher'),
      padding: const EdgeInsets.all(10),
      decoration: BoxDecoration(
        color: Colors.green.shade50.withValues(alpha: 0.45),
        borderRadius: BorderRadius.circular(10),
        border: Border.all(color: Colors.green.shade200),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(Icons.alt_route_rounded, size: 17, color: Colors.green[800]),
              const SizedBox(width: 6),
              Expanded(
                child: Text(
                  'Bộ mẫu theo tuyến (${routePresets.length}/${SmsRoutePreset.maxPresets})',
                  style: TextStyle(
                    fontSize: 12.5,
                    fontWeight: FontWeight.bold,
                    color: Colors.green[900],
                  ),
                ),
              ),
              if (onEditActiveRoutePreset != null)
                IconButton(
                  key: const ValueKey('route_preset_manage_btn'),
                  onPressed: onEditActiveRoutePreset,
                  icon: Icon(
                    Icons.edit_outlined,
                    size: 17,
                    color: Colors.green[800],
                  ),
                  tooltip: 'Sửa / xóa tuyến đang chọn',
                  padding: const EdgeInsets.all(4),
                  constraints: const BoxConstraints(minWidth: 30, minHeight: 30),
                  visualDensity: VisualDensity.compact,
                ),
            ],
          ),
          const SizedBox(height: 2),
          Text(
            'Chạm 1 lần để đổi nhanh các nút ghi chú theo tuyến (giữ nguyên mẫu STK hiện tại nếu tuyến không đặt STK riêng).',
            style: TextStyle(fontSize: 11, color: Colors.grey[700]),
          ),
          const SizedBox(height: 8),
          Wrap(
            spacing: 6,
            runSpacing: 6,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              ...routePresets.map((preset) {
                final selected = preset.id == activeRoutePresetId;
                return ChoiceChip(
                  key: ValueKey('route_preset_chip_${preset.id}'),
                  label: Text(
                    preset.name,
                    style: TextStyle(
                      fontSize: 12,
                      fontWeight:
                          selected ? FontWeight.bold : FontWeight.normal,
                    ),
                  ),
                  selected: selected,
                  selectedColor: Colors.green.shade200,
                  onSelected: (isSelected) {
                    if (isSelected && !selected) {
                      onSelectRoutePreset?.call(preset.id);
                    }
                  },
                  materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
                  visualDensity: VisualDensity.compact,
                );
              }),
              if (onCreateRoutePreset != null)
                ActionChip(
                  key: const ValueKey('route_preset_add_btn'),
                  label: Text(
                    '+ Thêm tuyến',
                    style: TextStyle(
                      fontSize: 11.5,
                      fontWeight: FontWeight.w600,
                      color: canAddMore ? Colors.green[900] : Colors.grey[500],
                    ),
                  ),
                  onPressed: canAddMore ? onCreateRoutePreset : null,
                  backgroundColor: Colors.white,
                  side: BorderSide(
                    color: canAddMore
                        ? Colors.green.shade400
                        : Colors.grey.shade300,
                  ),
                  materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
                  visualDensity: VisualDensity.compact,
                ),
            ],
          ),
          const SizedBox(height: 6),
          Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Padding(
                padding: const EdgeInsets.only(top: 1),
                child: Icon(
                  Icons.tips_and_updates_outlined,
                  size: 13.5,
                  color: Colors.green[800],
                ),
              ),
              const SizedBox(width: 5),
              Expanded(
                child: Text(
                  'Mẹo: Chuyển nhanh bộ mẫu theo tuyến trực tiếp ngay trong khung SMS của Bong bóng nổi mà không cần vào lại app.',
                  key: const ValueKey('route_preset_floating_tip'),
                  style: TextStyle(
                    fontSize: 11,
                    color: Colors.green[900],
                    height: 1.3,
                  ),
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }

  Widget _buildLicenseBanner() {
    final bool isLicensed = licenseDetails?['isLicensed'] == true;
    final int remaining = licenseDetails?['remainingTrial'] as int? ?? 0;
    final String plan = licenseDetails?['plan']?.toString() ?? '';
    final String expires =
        licenseDetails?['expiresAtFormatted']?.toString() ?? 'Vĩnh viễn';

    if (isLicensed) {
      return InkWell(
        onTap: onOpenLicenseSheet,
        borderRadius: BorderRadius.circular(8),
        child: Container(
          margin: const EdgeInsets.only(bottom: 12),
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
          decoration: BoxDecoration(
            color: Colors.green.withValues(alpha: 0.1),
            borderRadius: BorderRadius.circular(8),
            border: Border.all(color: Colors.green.withValues(alpha: 0.4)),
          ),
          child: Row(
            children: [
              Icon(Icons.verified, color: Colors.green[700], size: 18),
              const SizedBox(width: 8),
              Expanded(
                child: Text(
                  'Bản quyền: ĐÃ KÍCH HOẠT ($plan - $expires)',
                  style: TextStyle(
                    color: Colors.green[800],
                    fontSize: 12,
                    fontWeight: FontWeight.bold,
                  ),
                ),
              ),
              Icon(Icons.chevron_right, color: Colors.green[700], size: 18),
            ],
          ),
        ),
      );
    }

    return InkWell(
      onTap: onOpenLicenseSheet,
      borderRadius: BorderRadius.circular(8),
      child: Container(
        margin: const EdgeInsets.only(bottom: 12),
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
        decoration: BoxDecoration(
          color: remaining > 0
              ? Colors.orange.withValues(alpha: 0.1)
              : Colors.red.withValues(alpha: 0.1),
          borderRadius: BorderRadius.circular(8),
          border: Border.all(
            color: remaining > 0
                ? Colors.orange.withValues(alpha: 0.5)
                : Colors.red.withValues(alpha: 0.5),
          ),
        ),
        child: Row(
          children: [
            Icon(
              remaining > 0 ? Icons.bolt : Icons.lock,
              color: remaining > 0 ? Colors.orange[800] : Colors.red[800],
              size: 18,
            ),
            const SizedBox(width: 8),
            Expanded(
              child: Text(
                remaining > 0
                    ? 'Trải nghiệm SMS ảo: Còn $remaining/10 tin'
                    : 'Đã hết 10 lượt trải nghiệm miễn phí',
                style: TextStyle(
                  color: remaining > 0 ? Colors.orange[900] : Colors.red[900],
                  fontSize: 12,
                  fontWeight: FontWeight.bold,
                ),
              ),
            ),
            Container(
              padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
              decoration: BoxDecoration(
                color: remaining > 0 ? Colors.orange[800] : Colors.red[700],
                borderRadius: BorderRadius.circular(4),
              ),
              child: const Text(
                'NÂNG CẤP',
                style: TextStyle(
                  color: Colors.white,
                  fontSize: 10,
                  fontWeight: FontWeight.bold,
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildAutoFakeSmsSwitch() {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
      decoration: BoxDecoration(
        color: isAutoFakeSmsIntent
            ? Colors.green.withValues(alpha: 0.08)
            : Colors.grey.withValues(alpha: 0.06),
        borderRadius: BorderRadius.circular(8),
        border: Border.all(
          color: isAutoFakeSmsIntent
              ? Colors.green.withValues(alpha: 0.4)
              : Colors.grey.withValues(alpha: 0.2),
        ),
      ),
      child: Row(
        children: [
          Icon(
            Icons.bolt,
            color: isAutoFakeSmsIntent ? Colors.green[700] : Colors.grey[600],
            size: 22,
          ),
          const SizedBox(width: 10),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    Flexible(
                      child: Text(
                        'SMS ảo cho icon SMS từ app',
                        style: TextStyle(
                          fontSize: 13,
                          fontWeight: FontWeight.w600,
                          color: isAutoFakeSmsIntent
                              ? Colors.green[800]
                              : Colors.grey[800],
                        ),
                      ),
                    ),
                    if (isAutoFakeSmsIntent) ...[
                      const SizedBox(width: 6),
                      Container(
                        padding: const EdgeInsets.symmetric(
                          horizontal: 6,
                          vertical: 1,
                        ),
                        decoration: BoxDecoration(
                          color: Colors.green[700],
                          borderRadius: BorderRadius.circular(4),
                        ),
                        child: const Text(
                          'TỰ ĐỘNG',
                          style: TextStyle(
                            color: Colors.white,
                            fontSize: 9,
                            fontWeight: FontWeight.bold,
                          ),
                        ),
                      ),
                    ],
                  ],
                ),
                const SizedBox(height: 2),
                Text(
                  isAutoFakeSmsIntent
                      ? 'Tự ghi vào Đã gửi; SMS nhanh số tiền trong popup vẫn gửi qua SIM'
                      : 'Icon SMS hiện lựa chọn ảo hoặc thật; SMS nhanh số tiền luôn gửi qua SIM',
                  style: TextStyle(fontSize: 11, color: Colors.grey[600]),
                ),
              ],
            ),
          ),
          Switch(
            value: isAutoFakeSmsIntent,
            onChanged: onToggleAutoFakeSmsIntent,
            activeColor: Colors.green[700],
          ),
        ],
      ),
    );
  }

  Widget _buildLiveSmsPreview(String currentTemplate) {
    final SmsQuickNote? selectedNote =
        (previewSelectedNoteIndex != null &&
            previewSelectedNoteIndex! >= 0 &&
            previewSelectedNoteIndex! < quickNotes.length)
        ? quickNotes[previewSelectedNoteIndex!]
        : (previewSelectedNoteIndex == -1
              ? null
              : (quickNotes.isNotEmpty ? quickNotes.first : null));

    final previewSms = SmsPreviewFormatter.buildPreviewMessage(
      template: currentTemplate,
      selectedNote: selectedNote,
    );
    final isMissingTemplate = previewSms.isEmpty;
    final charCount = previewSms.length;
    final smsCount = SmsPreviewFormatter.segmentCount(previewSms);
    final isOver160 = charCount > 160;

    return Container(
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: isMissingTemplate ? Colors.amber.shade50 : Colors.grey.shade50,
        borderRadius: BorderRadius.circular(10),
        border: Border.all(
          color: isMissingTemplate
              ? Colors.amber.shade300
              : (isOver160 ? Colors.orange.shade300 : Colors.blue.shade200),
        ),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Wrap(
            spacing: 6,
            runSpacing: 4,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Icon(
                    Icons.chat_bubble_outline_rounded,
                    size: 16,
                    color: isMissingTemplate
                        ? Colors.amber.shade900
                        : (isOver160
                              ? Colors.orange.shade800
                              : Colors.blue.shade700),
                  ),
                  const SizedBox(width: 6),
                  Flexible(
                    child: Text(
                      'Xem trước SMS thực tế gửi khách:',
                      style: TextStyle(
                        fontSize: 12,
                        fontWeight: FontWeight.bold,
                        color: isMissingTemplate
                            ? Colors.amber.shade900
                            : (isOver160
                                  ? Colors.orange.shade900
                                  : Colors.blue.shade900),
                      ),
                    ),
                  ),
                ],
              ),
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 2),
                decoration: BoxDecoration(
                  color: isMissingTemplate
                      ? Colors.amber.shade100
                      : (isOver160
                            ? Colors.orange.shade100
                            : Colors.green.shade100),
                  borderRadius: BorderRadius.circular(10),
                  border: Border.all(
                    color: isMissingTemplate
                        ? Colors.amber.shade400
                        : (isOver160
                              ? Colors.orange.shade400
                              : Colors.green.shade400),
                  ),
                ),
                child: Text(
                  isMissingTemplate
                      ? 'Chưa có mẫu STK'
                      : (isOver160
                            ? '$charCount ký tự · $smsCount tin (tốn phí)'
                            : '$charCount/160 ký tự · 1 tin'),
                  style: TextStyle(
                    fontSize: 11,
                    fontWeight: FontWeight.bold,
                    color: isMissingTemplate
                        ? Colors.amber.shade900
                        : (isOver160
                              ? Colors.orange.shade900
                              : Colors.green.shade900),
                  ),
                ),
              ),
            ],
          ),
          const SizedBox(height: 8),
          Container(
            width: double.infinity,
            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
            decoration: BoxDecoration(
              color: Colors.white,
              borderRadius: const BorderRadius.only(
                topLeft: Radius.circular(10),
                topRight: Radius.circular(10),
                bottomRight: Radius.circular(10),
                bottomLeft: Radius.circular(2),
              ),
              border: Border.all(color: Colors.grey.shade300),
            ),
            child: Text(
              isMissingTemplate
                  ? SmsPreviewFormatter.emptyTemplatePreviewHint
                  : previewSms,
              style: TextStyle(
                fontSize: isMissingTemplate ? 12 : 12.5,
                color: isMissingTemplate
                    ? Colors.amber.shade900
                    : Colors.grey.shade900,
                fontFamily: isMissingTemplate ? null : 'monospace',
                height: 1.35,
              ),
            ),
          ),
          if (quickNotes.isNotEmpty) ...[
            const SizedBox(height: 8),
            Row(
              children: [
                Text(
                  'Thử gắn nút:',
                  style: TextStyle(
                    fontSize: 11,
                    color: Colors.grey.shade700,
                    fontWeight: FontWeight.w600,
                  ),
                ),
                const SizedBox(width: 6),
                Expanded(
                  child: SingleChildScrollView(
                    scrollDirection: Axis.horizontal,
                    child: Row(
                      children: [
                        Padding(
                          padding: const EdgeInsets.only(right: 4),
                          child: ChoiceChip(
                            label: const Text(
                              'Không ghi chú',
                              style: TextStyle(fontSize: 11),
                            ),
                            selected: previewSelectedNoteIndex == -1,
                            onSelected: (val) =>
                                onSelectPreviewNoteIndex(val ? -1 : null),
                            padding: EdgeInsets.zero,
                            materialTapTargetSize:
                                MaterialTapTargetSize.shrinkWrap,
                          ),
                        ),
                        ...List.generate(quickNotes.length, (idx) {
                          final isSelected =
                              (previewSelectedNoteIndex == null && idx == 0) ||
                              previewSelectedNoteIndex == idx;
                          return Padding(
                            padding: const EdgeInsets.only(right: 4),
                            child: ChoiceChip(
                              label: Text(
                                quickNotes[idx].displayLabel,
                                style: const TextStyle(fontSize: 11),
                              ),
                              selected: isSelected,
                              onSelected: (val) =>
                                  onSelectPreviewNoteIndex(val ? idx : -1),
                              padding: EdgeInsets.zero,
                              materialTapTargetSize:
                                  MaterialTapTargetSize.shrinkWrap,
                            ),
                          );
                        }),
                      ],
                    ),
                  ),
                ),
              ],
            ),
          ],
        ],
      ),
    );
  }
}

Future<SmsQuickNote?> showQuickNoteEditorDialog(
  BuildContext context, {
  SmsQuickNote? existingNote,
}) {
  return showDialog<SmsQuickNote>(
    context: context,
    builder: (ctx) => _QuickNoteEditorDialog(existingNote: existingNote),
  );
}

class _QuickNoteEditorDialog extends StatefulWidget {
  const _QuickNoteEditorDialog({this.existingNote});

  final SmsQuickNote? existingNote;

  @override
  State<_QuickNoteEditorDialog> createState() => _QuickNoteEditorDialogState();
}

class _QuickNoteEditorDialogState extends State<_QuickNoteEditorDialog> {
  late final TextEditingController _labelController;
  late final TextEditingController _contentController;

  @override
  void initState() {
    super.initState();
    _labelController = TextEditingController(
      text: widget.existingNote?.label ?? '',
    );
    _contentController = TextEditingController(
      text: widget.existingNote?.content ?? '',
    );
  }

  @override
  void dispose() {
    _labelController.dispose();
    _contentController.dispose();
    super.dispose();
  }

  void _submit() {
    var label = _labelController.text.trim();
    var content = _contentController.text.trim();
    if (label.isEmpty && content.isEmpty) return;
    if (label.isEmpty) label = content;
    if (content.isEmpty) content = label;
    Navigator.of(context).pop(SmsQuickNote(label: label, content: content));
  }

  @override
  Widget build(BuildContext context) {
    final isEditing = widget.existingNote != null;
    return AlertDialog(
      title: Text(
        isEditing ? 'Sửa nút ghi chú' : 'Thêm nút ghi chú (Tối đa 6)',
      ),
      content: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            TextField(
              controller: _labelController,
              autofocus: true,
              decoration: const InputDecoration(
                hintText: 'VD: Bảo vệ, Cô nước, Shopee 0đ',
                labelText: 'Tên nút / Viết tắt (Hiển thị ngắn gọn)',
                border: OutlineInputBorder(),
                helperText: 'Tên xuất hiện trên nút chip ở bong bóng nổi.',
              ),
              maxLength: 20,
            ),
            const SizedBox(height: 12),
            TextField(
              controller: _contentController,
              decoration: const InputDecoration(
                hintText: 'VD: gui hang tai bao ve',
                labelText: 'Nội dung SMS đầy đủ (Gửi cho khách)',
                border: OutlineInputBorder(),
                helperText: 'Nội dung thực tế được ghép vào tin nhắn SMS.',
              ),
              maxLength: 80,
            ),
            const SizedBox(height: 4),
            Text(
              'Mẹo: Viết tắt giúp nút nhỏ gọn, dễ bấm khi thao tác trên đường.',
              style: TextStyle(fontSize: 11, color: Colors.grey[600]),
            ),
          ],
        ),
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.of(context).pop(),
          child: const Text('Hủy'),
        ),
        ElevatedButton(
          onPressed: _submit,
          child: Text(isEditing ? 'Lưu' : 'Thêm'),
        ),
      ],
    );
  }
}

class CreateRoutePresetResult {
  const CreateRoutePresetResult({
    required this.name,
    required this.smsTemplate,
    required this.copyCurrentQuickNotes,
  });

  final String name;
  final String smsTemplate;
  final bool copyCurrentQuickNotes;
}

class EditRoutePresetResult {
  const EditRoutePresetResult._({required this.deleted, this.name});

  const EditRoutePresetResult.rename(String name)
      : this._(deleted: false, name: name);

  const EditRoutePresetResult.delete() : this._(deleted: true);

  final bool deleted;
  final String? name;
}

Future<CreateRoutePresetResult?> showCreateRoutePresetDialog(
  BuildContext context,
) {
  return showDialog<CreateRoutePresetResult>(
    context: context,
    builder: (_) => const _CreateRoutePresetDialog(),
  );
}

Future<EditRoutePresetResult?> showEditRoutePresetDialog(
  BuildContext context, {
  required SmsRoutePreset preset,
  required bool canDelete,
}) {
  return showDialog<EditRoutePresetResult>(
    context: context,
    builder: (_) =>
        _EditRoutePresetDialog(preset: preset, canDelete: canDelete),
  );
}

class _CreateRoutePresetDialog extends StatefulWidget {
  const _CreateRoutePresetDialog();

  @override
  State<_CreateRoutePresetDialog> createState() =>
      _CreateRoutePresetDialogState();
}

class _CreateRoutePresetDialogState extends State<_CreateRoutePresetDialog> {
  late final TextEditingController _nameController;
  late final TextEditingController _templateController;
  bool _copyCurrentQuickNotes = true;
  String? _nameError;

  @override
  void initState() {
    super.initState();
    _nameController = TextEditingController();
    _templateController = TextEditingController();
  }

  @override
  void dispose() {
    _nameController.dispose();
    _templateController.dispose();
    super.dispose();
  }

  void _submit() {
    final name = _nameController.text.trim();
    if (name.isEmpty) {
      setState(() => _nameError = 'Vui lòng nhập tên tuyến.');
      return;
    }
    Navigator.of(context).pop(
      CreateRoutePresetResult(
        name: name,
        smsTemplate: _templateController.text.trim(),
        copyCurrentQuickNotes: _copyCurrentQuickNotes,
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      key: const ValueKey('create_route_preset_dialog'),
      title: const Text('Thêm bộ mẫu theo tuyến'),
      content: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            TextField(
              key: const ValueKey('create_route_preset_name_field'),
              controller: _nameController,
              autofocus: true,
              maxLength: 32,
              onChanged: (_) {
                if (_nameError != null) setState(() => _nameError = null);
              },
              decoration: InputDecoration(
                labelText: 'Tên tuyến',
                hintText: 'VD: Tuyến Công ty, Tuyến Chợ',
                border: const OutlineInputBorder(),
                errorText: _nameError,
              ),
            ),
            const SizedBox(height: 10),
            TextField(
              key: const ValueKey('create_route_preset_template_field'),
              controller: _templateController,
              maxLines: 2,
              decoration: const InputDecoration(
                labelText: 'Mẫu STK riêng (không bắt buộc)',
                hintText: SmsPreviewFormatter.sampleTemplateHintText,
                helperText: 'Để trống để dùng chung mẫu STK hiện tại.',
                border: OutlineInputBorder(),
              ),
            ),
            const SizedBox(height: 8),
            CheckboxListTile(
              contentPadding: EdgeInsets.zero,
              dense: true,
              value: _copyCurrentQuickNotes,
              onChanged: (v) =>
                  setState(() => _copyCurrentQuickNotes = v ?? true),
              title: const Text(
                'Sao chép các nút ghi chú hiện tại',
                style: TextStyle(fontSize: 13),
              ),
            ),
          ],
        ),
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.of(context).pop(),
          child: const Text('Hủy'),
        ),
        ElevatedButton(
          key: const ValueKey('create_route_preset_submit_btn'),
          onPressed: _submit,
          child: const Text('Tạo tuyến'),
        ),
      ],
    );
  }
}

class _EditRoutePresetDialog extends StatefulWidget {
  const _EditRoutePresetDialog({
    required this.preset,
    required this.canDelete,
  });

  final SmsRoutePreset preset;
  final bool canDelete;

  @override
  State<_EditRoutePresetDialog> createState() => _EditRoutePresetDialogState();
}

class _EditRoutePresetDialogState extends State<_EditRoutePresetDialog> {
  late final TextEditingController _nameController;
  String? _nameError;

  @override
  void initState() {
    super.initState();
    _nameController = TextEditingController(text: widget.preset.name);
  }

  @override
  void dispose() {
    _nameController.dispose();
    super.dispose();
  }

  void _saveName() {
    final name = _nameController.text.trim();
    if (name.isEmpty) {
      setState(() => _nameError = 'Tên tuyến không được để trống.');
      return;
    }
    Navigator.of(context).pop(EditRoutePresetResult.rename(name));
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      key: const ValueKey('edit_route_preset_dialog'),
      title: const Text('Quản lý bộ mẫu tuyến'),
      content: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            TextField(
              key: const ValueKey('edit_route_preset_name_field'),
              controller: _nameController,
              maxLength: 32,
              onChanged: (_) {
                if (_nameError != null) setState(() => _nameError = null);
              },
              decoration: InputDecoration(
                labelText: 'Tên tuyến',
                border: const OutlineInputBorder(),
                errorText: _nameError,
              ),
            ),
            if (!widget.canDelete)
              Text(
                'Tuyến Mặc định luôn được giữ lại làm cấu hình gốc.',
                style: TextStyle(fontSize: 11.5, color: Colors.grey[600]),
              ),
          ],
        ),
      ),
      actions: [
        if (widget.canDelete)
          TextButton(
            key: const ValueKey('edit_route_preset_delete_btn'),
            onPressed: () =>
                Navigator.of(context).pop(const EditRoutePresetResult.delete()),
            style: TextButton.styleFrom(foregroundColor: Colors.red[700]),
            child: const Text('Xóa tuyến'),
          ),
        TextButton(
          onPressed: () => Navigator.of(context).pop(),
          child: const Text('Hủy'),
        ),
        ElevatedButton(
          key: const ValueKey('edit_route_preset_save_btn'),
          onPressed: _saveName,
          child: const Text('Lưu tên'),
        ),
      ],
    );
  }
}
