import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:provider/provider.dart';

import '../../models/app_settings.dart';
import '../../models/call_log_entry.dart';
import '../../models/call_recording_item.dart';
import '../../providers/call_log_provider.dart';
import '../../services/app_settings_service.dart';
import '../../services/call_recording_service.dart';
import '../floating_window_widget.dart';
import '../tab_guide_banner.dart';

class HomeDeliveryTab extends StatelessWidget {
  const HomeDeliveryTab({
    super.key,
    required this.recordings,
    required this.hasCallRecPerms,
    required this.hasOverlayPerm,
    required this.playbackStateListenable,
    required this.audioDragMsListenable,
    required this.onAudioDragChanged,
    required this.onSeekAudio,
    required this.onTogglePlayPauseActive,
    required this.onStopPlayback,
    required this.onShareRecording,
    required this.onRefreshCallLogs,
    required this.onOpenCallRecordings,
    required this.onRequestCallRecPermissions,
    required this.onOpenOverlaySettings,
    required this.onTogglePlayRecording,
    this.onTogglePinRecording,
    this.onOpenShiftSummary,
  });

  final List<CallRecordingItem> recordings;
  final bool hasCallRecPerms;
  final bool hasOverlayPerm;
  final ValueListenable<CallPlaybackState> playbackStateListenable;
  final ValueListenable<double?> audioDragMsListenable;
  final ValueChanged<double?> onAudioDragChanged;
  final Future<void> Function(int positionMs) onSeekAudio;
  final Future<void> Function(bool isPlaying) onTogglePlayPauseActive;
  final Future<void> Function() onStopPlayback;
  final void Function(CallRecordingItem recording) onShareRecording;
  final Future<void> Function() onRefreshCallLogs;
  final VoidCallback onOpenCallRecordings;
  final VoidCallback onRequestCallRecPermissions;
  final VoidCallback onOpenOverlaySettings;
  final void Function(CallRecordingItem recording) onTogglePlayRecording;
  final Future<void> Function(CallRecordingItem recording)? onTogglePinRecording;
  final VoidCallback? onOpenShiftSummary;

  CallRecordingItem? _findRecordingByPath(String filePath) {
    if (filePath.isEmpty) return null;
    for (final rec in recordings) {
      if (rec.filePath == filePath) {
        return rec;
      }
    }
    return null;
  }

  @override
  Widget build(BuildContext context) {
    return Consumer<CallLogProvider>(
      builder: (context, provider, child) {
        final latestCalls = provider.getLatestCalls(count: 4);
        return RefreshIndicator(
          onRefresh: onRefreshCallLogs,
          child: SingleChildScrollView(
            physics: const AlwaysScrollableScrollPhysics(),
            padding: const EdgeInsets.fromLTRB(12, 8, 12, 20),
            child: Column(
              children: [
                const TabGuideBanner(
                  title: 'Hướng dẫn cài đặt & sử dụng Giao hàng',
                  accentColor: Colors.blue,
                  sections: [
                    TabGuideSection(
                      heading: 'Cài đặt ban đầu',
                      steps: [
                        'Bật công tắc "Bong bóng trôi nổi" và cấp quyền Hiển thị trên ứng dụng khác.',
                        'Cấp quyền Nhật ký cuộc gọi để đồng bộ danh sách cuộc gọi giao hàng gần nhất.',
                        'Cấp quyền Micro & Điện thoại (ở thẻ nhắc phía trên hoặc trong Kho ghi âm) để hiện nút Ghi âm chủ động từng cuộc gọi.',
                      ],
                    ),
                    TabGuideSection(
                      heading: 'Cách sử dụng khi đi giao',
                      steps: [
                        'Chạm bong bóng nổi để xem 2–6 cuộc gọi gần nhất ngay trên màn hình app giao hàng.',
                        'Trong cuộc gọi bấm nút Ghi âm chủ động, hoặc bấm Thêm → Ghi âm trên máy Xiaomi và chọn thư mục đồng bộ trong Kho ghi âm nếu VoLTE chặn mic app (không cần Trợ năng).',
                        'Bấm biểu tượng "₫" trên popup để xem nhanh các đơn đang chờ chuyển khoản ngay trên đường; chỉnh độ mờ bong bóng/popup trong tab Cài đặt.',
                      ],
                    ),
                  ],
                ),
                if (onOpenShiftSummary != null) _buildShiftSummaryQuickAction(),
                const FloatingWindowWidget(),
                _buildCallRecordingSetupBanner(),
                _buildLatestCallsPreview(provider, latestCalls),
                if (latestCalls.isEmpty)
                  _buildCallRecordingSummaryBar(
                    padding: const EdgeInsets.fromLTRB(16, 4, 16, 4),
                  ),
                _buildHomeInlinePlayer(),
                const SizedBox(height: 8),
              ],
            ),
          ),
        );
      },
    );
  }

  Widget _buildShiftSummaryQuickAction() {
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 2, 16, 8),
      child: Material(
        color: Colors.teal.shade50,
        borderRadius: BorderRadius.circular(10),
        child: InkWell(
          key: const ValueKey('delivery_shift_summary_btn'),
          borderRadius: BorderRadius.circular(10),
          onTap: onOpenShiftSummary,
          child: Container(
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
            decoration: BoxDecoration(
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
                    Icons.assessment_outlined,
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
                        'Tổng kết ca & Nộp tiền bưu cục',
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          fontSize: 13,
                          fontWeight: FontWeight.w700,
                          color: Colors.teal.shade900,
                        ),
                      ),
                      Text(
                        'Tính tiền mặt nộp trạm • Copy Zalo / CSV',
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(fontSize: 11.5, color: Colors.grey[700]),
                      ),
                    ],
                  ),
                ),
                Icon(Icons.chevron_right, size: 20, color: Colors.teal.shade800),
              ],
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildCallRecordingSetupBanner() {
    if (hasCallRecPerms && hasOverlayPerm) {
      return const SizedBox.shrink();
    }
    return ValueListenableBuilder<AppSettings>(
      valueListenable: AppSettingsService.notifier,
      builder: (context, settings, _) {
        if (!settings.callRecordingSetupWarningEnabled) {
          return const SizedBox.shrink();
        }
        return Container(
          margin: const EdgeInsets.fromLTRB(16, 4, 16, 8),
          padding: const EdgeInsets.all(10),
          decoration: BoxDecoration(
            color: Colors.amber[50],
            borderRadius: BorderRadius.circular(10),
            border: Border.all(color: Colors.amber[300]!),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Icon(Icons.mic, color: Colors.amber[900], size: 18),
                  const SizedBox(width: 6),
                  Expanded(
                    child: Text(
                      'Cấp quyền để hiện nút Ghi âm chủ động trong cuộc gọi',
                      style: TextStyle(
                        fontSize: 12.5,
                        fontWeight: FontWeight.w700,
                        color: Colors.amber[900],
                      ),
                    ),
                  ),
                  TextButton(
                    onPressed: onOpenCallRecordings,
                    style: TextButton.styleFrom(
                      padding: const EdgeInsets.symmetric(horizontal: 6),
                      minimumSize: Size.zero,
                      tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                    ),
                    child: const Text(
                      'Chi tiết',
                      style: TextStyle(fontSize: 12),
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 6),
              Wrap(
                spacing: 8,
                runSpacing: 6,
                children: [
                  if (!hasCallRecPerms)
                    ElevatedButton.icon(
                      onPressed: onRequestCallRecPermissions,
                      icon: const Icon(Icons.mic, size: 15),
                      label: const Text('Cấp Micro, ĐT & Nhật ký'),
                      style: ElevatedButton.styleFrom(
                        backgroundColor: Colors.blue[700],
                        foregroundColor: Colors.white,
                        padding: const EdgeInsets.symmetric(
                          horizontal: 10,
                          vertical: 6,
                        ),
                        textStyle: const TextStyle(fontSize: 12),
                      ),
                    ),
                  if (!hasOverlayPerm)
                    ElevatedButton.icon(
                      onPressed: onOpenOverlaySettings,
                      icon: const Icon(Icons.layers_outlined, size: 15),
                      label: const Text('Hiện nút Ghi âm trên cuộc gọi'),
                      style: ElevatedButton.styleFrom(
                        backgroundColor: Colors.orange[800],
                        foregroundColor: Colors.white,
                        padding: const EdgeInsets.symmetric(
                          horizontal: 10,
                          vertical: 6,
                        ),
                        textStyle: const TextStyle(fontSize: 12),
                      ),
                    ),
                ],
              ),
            ],
          ),
        );
      },
    );
  }

  Widget _buildHomeInlinePlayer() {
    return ValueListenableBuilder<CallPlaybackState>(
      valueListenable: playbackStateListenable,
      builder: (context, playbackState, _) {
        if (!playbackState.isActive) return const SizedBox.shrink();
        final activeRec = _findRecordingByPath(playbackState.filePath);
        final totalMs = playbackState.durationMs > 0
            ? playbackState.durationMs
            : (activeRec?.durationMs ?? 1);
        final safeMax = totalMs > 0 ? totalMs.toDouble() : 1.0;

        return ValueListenableBuilder<double?>(
          valueListenable: audioDragMsListenable,
          builder: (context, dragMs, _) {
            final rawPos = dragMs ?? playbackState.positionMs.toDouble();
            final sliderValue = rawPos.clamp(0.0, safeMax);

            return Container(
              margin: const EdgeInsets.fromLTRB(16, 4, 16, 6),
              padding: const EdgeInsets.fromLTRB(12, 8, 6, 4),
              decoration: BoxDecoration(
                color: Colors.blue[900],
                borderRadius: BorderRadius.circular(12),
              ),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Row(
                    children: [
                      const Icon(
                        Icons.audiotrack,
                        color: Colors.white,
                        size: 16,
                      ),
                      const SizedBox(width: 6),
                      Expanded(
                        child: Text(
                          activeRec != null
                              ? '${activeRec.displayTitle} • ${activeRec.formattedDateTime}'
                              : 'Đang phát ghi âm cuộc gọi',
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(
                            color: Colors.white,
                            fontSize: 12.5,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                      ),
                      IconButton(
                        tooltip:
                            playbackState.isPlaying ? 'Tạm dừng' : 'Tiếp tục',
                        visualDensity: VisualDensity.compact,
                        padding: EdgeInsets.zero,
                        constraints: const BoxConstraints(
                          minWidth: 34,
                          minHeight: 34,
                        ),
                        icon: Icon(
                          playbackState.isPlaying
                              ? Icons.pause_circle
                              : Icons.play_circle,
                          color: Colors.white,
                          size: 24,
                        ),
                        onPressed: () =>
                            onTogglePlayPauseActive(playbackState.isPlaying),
                      ),
                      if (activeRec != null && onTogglePinRecording != null)
                        IconButton(
                          tooltip: activeRec.isPinned
                              ? 'Bỏ ghim'
                              : 'Ghim giữ miễn xóa 30 ngày',
                          visualDensity: VisualDensity.compact,
                          padding: EdgeInsets.zero,
                          constraints: const BoxConstraints(
                            minWidth: 32,
                            minHeight: 34,
                          ),
                          icon: Icon(
                            activeRec.isPinned
                                ? Icons.push_pin
                                : Icons.push_pin_outlined,
                            color: activeRec.isPinned
                                ? Colors.amber[300]
                                : Colors.white70,
                            size: 18,
                          ),
                          onPressed: () => onTogglePinRecording!(activeRec),
                        ),
                      if (activeRec != null)
                        IconButton(
                          tooltip: 'Chia sẻ .m4a',
                          visualDensity: VisualDensity.compact,
                          padding: EdgeInsets.zero,
                          constraints: const BoxConstraints(
                            minWidth: 32,
                            minHeight: 34,
                          ),
                          icon: const Icon(
                            Icons.share,
                            color: Colors.white70,
                            size: 18,
                          ),
                          onPressed: () => onShareRecording(activeRec),
                        ),
                      IconButton(
                        tooltip: 'Dừng phát',
                        visualDensity: VisualDensity.compact,
                        padding: EdgeInsets.zero,
                        constraints: const BoxConstraints(
                          minWidth: 32,
                          minHeight: 34,
                        ),
                        icon: const Icon(
                          Icons.close,
                          color: Colors.white70,
                          size: 20,
                        ),
                        onPressed: onStopPlayback,
                      ),
                    ],
                  ),
                  if (activeRec != null &&
                      (activeRec.isPinned || activeRec.hasNote))
                    Padding(
                      padding: const EdgeInsets.only(right: 6, bottom: 2),
                      child: Row(
                        children: [
                          if (activeRec.isPinned)
                            Container(
                              padding: const EdgeInsets.symmetric(
                                horizontal: 6,
                                vertical: 1.5,
                              ),
                              decoration: BoxDecoration(
                                color: Colors.amber.withValues(alpha: 0.2),
                                borderRadius: BorderRadius.circular(5),
                                border: Border.all(
                                  color: Colors.amber[300]!,
                                  width: 0.8,
                                ),
                              ),
                              child: Row(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  Icon(
                                    Icons.push_pin,
                                    size: 11,
                                    color: Colors.amber[200],
                                  ),
                                  const SizedBox(width: 3),
                                  Text(
                                    'Đã ghim',
                                    style: TextStyle(
                                      color: Colors.amber[100],
                                      fontSize: 10.5,
                                      fontWeight: FontWeight.w700,
                                    ),
                                  ),
                                ],
                              ),
                            ),
                          if (activeRec.isPinned && activeRec.hasNote)
                            const SizedBox(width: 6),
                          if (activeRec.hasNote)
                            Expanded(
                              child: Text(
                                activeRec.note,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: const TextStyle(
                                  color: Colors.white70,
                                  fontSize: 11,
                                ),
                              ),
                            ),
                        ],
                      ),
                    ),
                  Row(
                    children: [
                      Text(
                        CallRecordingItem.formatDurationMs(sliderValue.round()),
                        style: const TextStyle(
                          color: Colors.white70,
                          fontSize: 11,
                        ),
                      ),
                      Expanded(
                        child: SliderTheme(
                          data: SliderTheme.of(context).copyWith(
                            thumbShape: const RoundSliderThumbShape(
                              enabledThumbRadius: 5.5,
                            ),
                            trackHeight: 2.5,
                            activeTrackColor: Colors.lightBlueAccent,
                            inactiveTrackColor: Colors.white24,
                            thumbColor: Colors.white,
                          ),
                          child: Slider(
                            min: 0,
                            max: safeMax,
                            value: sliderValue,
                            onChangeStart: onAudioDragChanged,
                            onChanged: onAudioDragChanged,
                            onChangeEnd: (v) async {
                              onAudioDragChanged(null);
                              await onSeekAudio(v.round());
                            },
                          ),
                        ),
                      ),
                      Padding(
                        padding: const EdgeInsets.only(right: 6),
                        child: Text(
                          CallRecordingItem.formatDurationMs(totalMs),
                          style: const TextStyle(
                            color: Colors.white70,
                            fontSize: 11,
                          ),
                        ),
                      ),
                    ],
                  ),
                ],
              ),
            );
          },
        );
      },
    );
  }

  Widget _buildCallLeadingWithPlay({
    required Color typeColor,
    required IconData typeIcon,
    required CallRecordingItem? matchedRecording,
  }) {
    final typeAvatar = CircleAvatar(
      backgroundColor: typeColor,
      radius: matchedRecording != null ? 18 : 22,
      child: Icon(
        typeIcon,
        color: Colors.white,
        size: matchedRecording != null ? 16 : 18,
      ),
    );

    if (matchedRecording == null) {
      return typeAvatar;
    }

    return ValueListenableBuilder<CallPlaybackState>(
      valueListenable: playbackStateListenable,
      builder: (context, playbackState, _) {
        final isPlaying = playbackState.isPlayingFile(
          matchedRecording.filePath,
        );
        final isActive = playbackState.isActiveFile(matchedRecording.filePath);

        return Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            typeAvatar,
            const SizedBox(width: 6),
            Tooltip(
              message: isPlaying ? 'Tạm dừng ghi âm' : 'Nghe ghi âm cuộc gọi',
              child: Material(
                color: isActive ? Colors.blue[700] : Colors.teal[50],
                shape: const CircleBorder(),
                child: InkWell(
                  customBorder: const CircleBorder(),
                  onTap: () => onTogglePlayRecording(matchedRecording),
                  child: Padding(
                    padding: const EdgeInsets.all(6),
                    child: Icon(
                      isPlaying ? Icons.pause : Icons.play_arrow,
                      size: 20,
                      color: isActive ? Colors.white : Colors.teal[800],
                    ),
                  ),
                ),
              ),
            ),
          ],
        );
      },
    );
  }

  Widget _buildCallRecordingSummaryBar({
    EdgeInsets padding = const EdgeInsets.only(bottom: 8),
  }) {
    return Padding(
      padding: padding,
      child: Row(
        children: [
          Icon(Icons.mic_none, size: 15, color: Colors.teal[700]),
          const SizedBox(width: 4),
          Expanded(
            child: Text(
              'Ghi âm chủ động từng cuộc gọi • Tự xóa sau 30 ngày',
              style: TextStyle(fontSize: 11.5, color: Colors.grey[700]),
            ),
          ),
          TextButton.icon(
            onPressed: onOpenCallRecordings,
            icon: const Icon(Icons.library_music, size: 16),
            label: Text(
              'Kho ghi âm (${recordings.length})',
              style: const TextStyle(
                fontSize: 12,
                fontWeight: FontWeight.w700,
              ),
            ),
            style: TextButton.styleFrom(
              foregroundColor: Colors.blue[700],
              padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
              minimumSize: Size.zero,
              tapTargetSize: MaterialTapTargetSize.shrinkWrap,
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildLatestCallsPreview(
    CallLogProvider provider,
    List<CallLogEntry> latestCalls,
  ) {
    if (provider.isLoading && provider.allCallLogs.isEmpty) {
      return Container(
        margin: const EdgeInsets.fromLTRB(16, 4, 16, 12),
        padding: const EdgeInsets.all(16),
        decoration: BoxDecoration(
          color: Colors.grey[50],
          borderRadius: BorderRadius.circular(12),
          border: Border.all(color: Colors.grey.shade200),
        ),
        child: Row(
          children: [
            const SizedBox(
              width: 18,
              height: 18,
              child: CircularProgressIndicator(strokeWidth: 2),
            ),
            const SizedBox(width: 12),
            Text(
              'Đang tải nhật ký cuộc gọi...',
              style: TextStyle(color: Colors.grey[700], fontSize: 13.5),
            ),
          ],
        ),
      );
    }

    if (provider.hasError) {
      return Container(
        margin: const EdgeInsets.fromLTRB(16, 4, 16, 12),
        padding: const EdgeInsets.all(14),
        decoration: BoxDecoration(
          color: Colors.red[50],
          borderRadius: BorderRadius.circular(12),
          border: Border.all(color: Colors.red.shade200),
        ),
        child: Row(
          children: [
            Icon(Icons.error_outline, color: Colors.red[700], size: 22),
            const SizedBox(width: 10),
            Expanded(
              child: Text(
                provider.errorMessage,
                style: TextStyle(color: Colors.red[900], fontSize: 13),
              ),
            ),
            TextButton(
              onPressed: onRefreshCallLogs,
              child: const Text('Thử lại'),
            ),
          ],
        ),
      );
    }

    if (!provider.hasPermission) {
      return Container(
        margin: const EdgeInsets.fromLTRB(16, 4, 16, 12),
        padding: const EdgeInsets.all(14),
        decoration: BoxDecoration(
          color: Colors.orange[50],
          borderRadius: BorderRadius.circular(12),
          border: Border.all(color: Colors.orange.shade200),
        ),
        child: Row(
          children: [
            Icon(Icons.security, color: Colors.orange[800], size: 22),
            const SizedBox(width: 10),
            const Expanded(
              child: Text(
                'Cấp quyền đọc nhật ký để hiển thị 4 cuộc gọi gần nhất.',
                style: TextStyle(fontSize: 13),
              ),
            ),
            ElevatedButton(
              onPressed: () async {
                final granted = await provider.requestPermission();
                if (granted) {
                  await onRefreshCallLogs();
                }
              },
              style: ElevatedButton.styleFrom(
                backgroundColor: Colors.orange[800],
                foregroundColor: Colors.white,
                padding: const EdgeInsets.symmetric(
                  horizontal: 12,
                  vertical: 8,
                ),
              ),
              child: const Text('Cấp quyền', style: TextStyle(fontSize: 12.5)),
            ),
          ],
        ),
      );
    }

    if (latestCalls.isEmpty) {
      return Container(
        margin: const EdgeInsets.all(16),
        padding: const EdgeInsets.all(24),
        decoration: BoxDecoration(
          color: Colors.grey[100],
          borderRadius: BorderRadius.circular(12),
        ),
        child: Column(
          children: [
            Icon(Icons.phone_missed, size: 48, color: Colors.grey[400]),
            const SizedBox(height: 12),
            Text(
              'Chưa có cuộc gọi nào',
              style: TextStyle(fontSize: 16, color: Colors.grey[600]),
            ),
          ],
        ),
      );
    }

    return Container(
      margin: const EdgeInsets.symmetric(horizontal: 16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 8),
            child: Row(
              children: [
                Icon(Icons.history, color: Colors.blue[700], size: 20),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    'Cuộc gọi gần nhất (${latestCalls.length})',
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      fontSize: 16,
                      fontWeight: FontWeight.bold,
                      color: Colors.blue[700],
                    ),
                  ),
                ),
              ],
            ),
          ),
          _buildCallRecordingSummaryBar(),
          ...latestCalls.map((call) {
            final matchedRecording = CallRecordingService.matchRecordingForCall(
              call,
              recordings,
            );
            return Card(
              margin: const EdgeInsets.only(bottom: 8),
              elevation: 2,
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(10),
                side: matchedRecording?.isPinned == true
                    ? BorderSide(color: Colors.amber[300]!, width: 1)
                    : BorderSide.none,
              ),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  ListTile(
                    contentPadding: const EdgeInsets.symmetric(horizontal: 12),
                    horizontalTitleGap: 10,
                    leading: _buildCallLeadingWithPlay(
                      typeColor: _getCallTypeColor(call.callType),
                      typeIcon: _getCallTypeIcon(call.callType),
                      matchedRecording: matchedRecording,
                    ),
                    title: Text(
                      (call.name != null && call.name!.trim().isNotEmpty)
                          ? call.name!.trim()
                          : ((call.number != null &&
                                  call.number!.trim().isNotEmpty)
                              ? call.number!.trim()
                              : 'Số không xác định'),
                      style: const TextStyle(
                        fontWeight: FontWeight.w600,
                        fontSize: 15,
                      ),
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                    subtitle: Text(
                      '${call.formattedNumber ?? call.number ?? ''} · ${call.dateFormatted}',
                      style: TextStyle(color: Colors.grey[600], fontSize: 13),
                    ),
                    trailing: Container(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 10,
                        vertical: 4,
                      ),
                      decoration: BoxDecoration(
                        color: Colors.blue[50],
                        borderRadius: BorderRadius.circular(12),
                      ),
                      child: Text(
                        '📞 ${call.talkDurationFormatted}',
                        style: TextStyle(
                          color: Colors.blue[700],
                          fontWeight: FontWeight.bold,
                          fontSize: 13,
                        ),
                      ),
                    ),
                  ),
                  if (matchedRecording != null)
                    Container(
                      padding: const EdgeInsets.fromLTRB(12, 4, 8, 6),
                      decoration: BoxDecoration(
                        color: matchedRecording.isPinned
                            ? Colors.amber[50]!.withValues(alpha: 0.5)
                            : Colors.grey[50],
                        borderRadius: const BorderRadius.vertical(
                          bottom: Radius.circular(10),
                        ),
                        border: Border(
                          top: BorderSide(
                            color: matchedRecording.isPinned
                                ? Colors.amber[200]!
                                : Colors.grey.shade200,
                          ),
                        ),
                      ),
                      child: Row(
                        children: [
                          Expanded(
                            child: Row(
                              children: [
                                if (matchedRecording.isPinned)
                                  Container(
                                    padding: const EdgeInsets.symmetric(
                                      horizontal: 6,
                                      vertical: 2,
                                    ),
                                    decoration: BoxDecoration(
                                      color: Colors.amber[100],
                                      borderRadius: BorderRadius.circular(5),
                                      border: Border.all(
                                        color: Colors.amber[300]!,
                                      ),
                                    ),
                                    child: Row(
                                      mainAxisSize: MainAxisSize.min,
                                      children: [
                                        Icon(
                                          Icons.push_pin,
                                          size: 11,
                                          color: Colors.amber[900],
                                        ),
                                        const SizedBox(width: 3),
                                        Text(
                                          'Đã ghim',
                                          style: TextStyle(
                                            fontSize: 10.5,
                                            fontWeight: FontWeight.w700,
                                            color: Colors.amber[900],
                                          ),
                                        ),
                                      ],
                                    ),
                                  ),
                                if (matchedRecording.isPinned &&
                                    matchedRecording.hasNote)
                                  const SizedBox(width: 6),
                                if (matchedRecording.hasNote)
                                  Expanded(
                                    child: Row(
                                      children: [
                                        Icon(
                                          Icons.sticky_note_2_outlined,
                                          size: 13,
                                          color: Colors.blueGrey[700],
                                        ),
                                        const SizedBox(width: 4),
                                        Expanded(
                                          child: Text(
                                            matchedRecording.note,
                                            maxLines: 1,
                                            overflow: TextOverflow.ellipsis,
                                            style: TextStyle(
                                              fontSize: 11.5,
                                              color: Colors.blueGrey[900],
                                              fontWeight: FontWeight.w600,
                                            ),
                                          ),
                                        ),
                                      ],
                                    ),
                                  )
                                else if (!matchedRecording.isPinned)
                                  Expanded(
                                    child: Text(
                                      'Ghi âm ${matchedRecording.formattedDuration}',
                                      maxLines: 1,
                                      overflow: TextOverflow.ellipsis,
                                      style: TextStyle(
                                        fontSize: 11.5,
                                        color: Colors.grey[600],
                                      ),
                                    ),
                                  ),
                              ],
                            ),
                          ),
                          if (onTogglePinRecording != null)
                            Tooltip(
                              message: matchedRecording.isPinned
                                  ? 'Bỏ ghim'
                                  : 'Ghim giữ miễn xóa 30 ngày',
                              child: TextButton.icon(
                                onPressed: () =>
                                    onTogglePinRecording!(matchedRecording),
                                icon: Icon(
                                  matchedRecording.isPinned
                                      ? Icons.push_pin
                                      : Icons.push_pin_outlined,
                                  size: 14,
                                  color: matchedRecording.isPinned
                                      ? Colors.amber[900]
                                      : Colors.grey[700],
                                ),
                                label: Text(
                                  matchedRecording.isPinned
                                      ? 'Bỏ ghim'
                                      : 'Ghim',
                                  style: TextStyle(
                                    fontSize: 11.5,
                                    fontWeight: FontWeight.w600,
                                    color: matchedRecording.isPinned
                                        ? Colors.amber[900]
                                        : Colors.grey[800],
                                  ),
                                ),
                                style: TextButton.styleFrom(
                                  padding: const EdgeInsets.symmetric(
                                    horizontal: 6,
                                    vertical: 2,
                                  ),
                                  minimumSize: const Size(0, 28),
                                  tapTargetSize:
                                      MaterialTapTargetSize.shrinkWrap,
                                ),
                              ),
                            ),
                        ],
                      ),
                    ),
                ],
              ),
            );
          }),
        ],
      ),
    );
  }

  Color _getCallTypeColor(int callType) {
    switch (callType) {
      case 1:
        return Colors.green;
      case 2:
        return Colors.blue;
      case 3:
        return Colors.red;
      default:
        return Colors.grey;
    }
  }

  IconData _getCallTypeIcon(int callType) {
    switch (callType) {
      case 1:
        return Icons.call_received;
      case 2:
        return Icons.call_made;
      case 3:
        return Icons.call_missed;
      default:
        return Icons.call;
    }
  }
}
