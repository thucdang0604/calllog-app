import 'package:flutter/material.dart';

import '../fake_gps_widget.dart';
import '../tab_guide_banner.dart';
import '../timemark_camera_widget.dart';

class HomeUtilitiesTab extends StatelessWidget {
  const HomeUtilitiesTab({
    super.key,
    required this.onOpenBarcodeScanner,
    required this.onOpenShiftSummary,
  });

  final VoidCallback onOpenBarcodeScanner;
  final VoidCallback onOpenShiftSummary;

  @override
  Widget build(BuildContext context) {
    return SingleChildScrollView(
      physics: const AlwaysScrollableScrollPhysics(),
      padding: const EdgeInsets.fromLTRB(12, 8, 12, 20),
      child: Column(
        children: [
          const TabGuideBanner(
            title: 'Hướng dẫn cài đặt & sử dụng Tiện ích',
            accentColor: Colors.purple,
            sections: [
              TabGuideSection(
                heading: 'Fake GPS (Vị trí giả lập)',
                steps: [
                  'Bật Tùy chọn nhà phát triển trên Android → Chọn ứng dụng vị trí giả (Mock location) → chọn Delivery Support.',
                  'Chọn điểm trên bản đồ hoặc từ danh sách đã lưu rồi bật Fake GPS; tắt ngay khi không cần để GPS thật hoạt động bình thường.',
                ],
              ),
              TabGuideSection(
                heading: 'TimeMark & Quét Mã Vạch / QR',
                steps: [
                  'TimeMark: Chụp ảnh giao hàng gắn sẵn thời gian, tọa độ GPS và mã đơn (hỗ trợ chụp 1 chạm hoặc chụp liên tiếp).',
                  'Quét Mã Vạch & QR Code: Hỗ trợ quét liên tục nhiều mã, âm báo và cảnh báo phân biệt mã mới / mã đã quét hôm nay / mã đã chia sẻ.',
                ],
              ),
            ],
          ),
          const FakeGpsWidget(),
          const TimeMarkCameraWidget(),
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
            child: Card(
              color: Colors.purple.shade50.withValues(alpha: 0.5),
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(10),
                side: BorderSide(color: Colors.purple.shade200),
              ),
              child: ListTile(
                leading: Container(
                  padding: const EdgeInsets.all(8),
                  decoration: BoxDecoration(
                    color: Colors.purple.shade100,
                    borderRadius: BorderRadius.circular(8),
                  ),
                  child: Icon(
                    Icons.qr_code_scanner,
                    color: Colors.purple.shade800,
                  ),
                ),
                title: const Text(
                  'Quét Mã Vạch & QR Code',
                  style: TextStyle(fontWeight: FontWeight.bold, fontSize: 14),
                ),
                subtitle: const Text(
                  'Quét liên tục, xem danh sách, copy & chia sẻ',
                  style: TextStyle(fontSize: 12),
                ),
                trailing: const Icon(Icons.chevron_right),
                onTap: onOpenBarcodeScanner,
              ),
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
            child: Card(
              key: const ValueKey('utilities_shift_summary_card'),
              color: Colors.teal.shade50.withValues(alpha: 0.65),
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(10),
                side: BorderSide(color: Colors.teal.shade200),
              ),
              child: ListTile(
                leading: Container(
                  padding: const EdgeInsets.all(8),
                  decoration: BoxDecoration(
                    color: Colors.teal.shade100,
                    borderRadius: BorderRadius.circular(8),
                  ),
                  child: Icon(
                    Icons.assessment_outlined,
                    color: Colors.teal.shade800,
                  ),
                ),
                title: const Text(
                  'Tổng kết ca & Nộp tiền bưu cục',
                  style: TextStyle(fontWeight: FontWeight.bold, fontSize: 14),
                ),
                subtitle: const Text(
                  'Thống kê kiện, cuộc gọi, tính tiền mặt nộp trạm & xuất CSV',
                  style: TextStyle(fontSize: 12),
                ),
                trailing: const Icon(Icons.chevron_right),
                onTap: onOpenShiftSummary,
              ),
            ),
          ),
          const SizedBox(height: 8),
        ],
      ),
    );
  }
}
