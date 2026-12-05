# Delivery Support (APP NVPTTT) — Trợ Lý Giao Hàng Thực Chiến Cho Shipper Việt

> **Giao nhanh 1 tay · Đối soát chuyển khoản chuẩn từng đồng · Bằng chứng đầy đủ · 100% Xử lý cục bộ & An toàn với App Ngân hàng.**

- **Phiên bản:** `v1.0.31` (Android 7.0 trở lên)
- **Tải APK chính thức:** https://github.com/thucdang0604/calllog-app/releases/latest
- **Bản trình chiếu slide tương tác (mở trên trình duyệt / xuất PDF):** [gioi-thieu-ung-dung.html](gioi-thieu-ung-dung.html)

---

## 1. 5 vấn đề shipper gặp mỗi ngày mà Delivery Support giải quyết triệt để

1. **Quên thu hoặc nhầm tiền khách chuyển khoản:** Giao vài chục đơn liên tiếp rất dễ sót đơn khách hẹn chuyển khoản sau.
2. **Mất sóng 4G trong hầm chung cư / thang máy:** Không tải được ảnh QR ngân hàng; khách tự nhập tay dễ nhầm số tiền hoặc bỏ trống mã đơn.
3. **Rủi ro bill chuyển khoản cũ / bill giả trên Zalo:** Vội ngoài đường dễ nhìn nhầm ảnh bill khách gửi lại cho nhiều đơn trùng số tiền.
4. **Khó tìm bằng chứng khi khách khiếu nại:** Ảnh giao hàng, mã vận đơn và file ghi âm cuộc gọi nằm rời rạc khắp điện thoại.
5. **Tốn 30–45 phút cuối ca để chốt trạm:** Phải tự cộng trừ tiền mặt vs chuyển khoản và tải thủ công từng ảnh POD một.

---

## 2. Ứng dụng làm được những gì?

### 1) Bong bóng nổi 1 tay siêu tốc & Hỗ trợ Đa hãng
- Thao tác ngay trên màn hình app giao hàng hiện tại mà không phải chuyển qua lại nhiều ứng dụng.
- **Đổi Bộ mẫu SMS theo tuyến 1 chạm ngay trên Bong bóng nổi:** chuyển tức thì giữa *Tuyến Chung cư* (Gửi sảnh, Gửi bảo vệ, Gửi tủ đồ) và *Tuyến Nhà phố* (Treo cổng, Gửi hàng xóm) không cần quay lại app.
- Tự động khử dấu tiếng Việt chuẩn GSM 160 ký tự/tin và cảnh báo trước nếu tin nhắn vượt quá 1 SMS.
- **Đa hãng vận chuyển:** tự nhận diện tiền tố mã vận đơn để copy mã và mở đúng app **GHN, SPX Express, GHTK, J&T, Viettel Post, Best Express** hoặc app tùy chọn.

### 2) Mã VietQR Động Offline — Không cần mạng 4G
- Tự tạo mã **VietQR chuẩn NAPAS / EMVCo** trực tiếp trên điện thoại trong `< 50ms`, gắn sẵn **đúng số tiền đơn + nội dung là mã vận đơn**.
- Chạy mượt ngay cả trong hầm gửi xe, thang máy không có mạng — khách quét là chuyển chuẩn, gửi thẳng sang Zalo kèm ảnh kiện hàng.

### 3) Đối soát Chuyển khoản 3 Lớp Thông Minh
- **Lớp 1 — Bắt thông báo App Ngân hàng & SMS Banking (Tùy chọn bật, 100% Offline):**
  - Hỗ trợ 20+ ngân hàng & ví phổ biến tại Việt Nam (Techcombank, Vietcombank, MBBank, BIDV, ACB, VietinBank, VPBank, TPBank, Sacombank, Agribank, VIB, OCB, MSB, SHB, HDBank, Eximbank, Cake, Timo, MoMo, ZaloPay).
  - Đối chiếu theo 3 tín hiệu: **Số tiền (+)** · **Nội dung / Mã đơn / SĐT** · **STK nhận** (tự loại trừ giao dịch trừ tiền, số dư, khuyến mãi, tin OTP và STK khác).
  - Chỉ tạo **gợi ý xác nhận 1 chạm** — không tự ý đánh dấu *Đã nhận* khi bạn chưa duyệt.
- **Lớp 2 — Soi Ảnh Bill Zalo (`Share-to-Verify`):**
  - Từ Zalo bấm **Chia sẻ ảnh bill → Delivery Support**. App đọc chữ offline bằng OCR trên máy, kiểm tra **Số tiền · STK/Tên người nhận** và **cảnh báo đỏ nếu ảnh bill đã từng được dùng cho đơn trước (chống trùng SHA-256)**.
- **Lớp 3 — Quản lý POD & Chốt đơn hàng loạt:**
  - Hiển thị trực tiếp tổng tiền **Chờ nhận** và **Đã nhận hôm nay**.
  - Cho phép **quét bù mã đơn / chụp lại ảnh POD mờ** ngay trong chi tiết khoản đối soát.
  - Bấm **Lưu tất cả POD & Hoàn tất** để xuất hàng loạt toàn bộ ảnh POD ra `Pictures/POD` trong 1 chạm.

### 4) Liên kết 3 chiều: Quét Mã Vạch · TimeMark · Kho Ghi Âm Máy
- **Quét mã vạch & QR phân ngày (`Hôm nay · Đã chia sẻ · Lưu trữ`):** cảnh báo mã trùng ngay trên camera và tự gắn huy hiệu trạng thái chuyển khoản (`Chờ CK / Đã nhận / Đã xong`) ngay trên thẻ mã quét.
- **Chụp TimeMark tự gắn POD:** chụp ảnh đóng dấu giờ + vị trí; nếu có mã vận đơn khớp đơn đang chờ thiếu ảnh POD, app tự sao chép gắn làm POD cho đơn đó.
- **Kho ghi âm từ file có sẵn trên máy:** đồng bộ trực tiếp ghi âm cuộc gọi của hệ thống (không chiếm micro), hỗ trợ **Ghim giữ miễn tự xóa 30 ngày**, gắn nhãn ghi chú (*Gửi bảo vệ, Hẹn giao lại, Khiếu nại*) và **nghe lại ngay trong màn Chi tiết đối soát của SĐT khách**.

### 5) Tổng kết Ca Giao Hàng, Tính Tiền Nộp Trạm & Sao lưu Chuyển máy Mã hóa
- Thống kê **Hôm nay · 7 ngày · Tháng này** kèm biểu đồ cột 7 ngày trực quan.
- **Máy tính tiền mặt nộp bưu cục:** nhập *Tổng COD app hãng* → tự trừ *Tiền khách đã chuyển khoản* → ra ngay số tiền mặt cần nộp trạm; hỗ trợ copy báo cáo Zalo hoặc xuất bảng kê **CSV**.
- **Sao lưu Chuyển máy mã hóa `AES-256-GCM`:** đóng gói toàn bộ dữ liệu đối soát, ảnh POD, tài khoản QR, mẫu SMS, lịch sử mã vạch & cài đặt trong 1 tệp bảo vệ bằng mật khẩu khi đổi điện thoại.

---

## 3. Cam kết An toàn & Minh bạch

- **100% xử lý cục bộ trên máy:** không gửi số điện thoại khách hàng, ảnh đơn hàng, file ghi âm hay thông báo ngân hàng lên máy chủ.
- **Không dùng `AccessibilityService` và không xin quyền Micro (`RECORD_AUDIO`):** gọn nhẹ và thân thiện với các ứng dụng ngân hàng Việt Nam.
- **Bắt thông báo ngân hàng hoàn toàn tùy chọn (mặc định TẮT):** chặn tuyệt đối tin OTP/đăng nhập, không lưu log nội dung.
- **Tự cập nhật an toàn:** tải từ GitHub Releases qua HTTPS và tự xác thực mã băm **SHA-256** + khớp chứng chỉ ký ứng dụng trước khi cài.

---

## 4. Mẫu bài đăng ngắn (Copy đăng Zalo / Facebook nhóm Shipper)

> **🚚 ANH EM SHIPPER CÒN ĐANG DÒ CHUYỂN KHOẢN TAY & SỢ DÍNH BILL CŨ?**
>
> Thử ngay **Delivery Support** — trợ lý giao hàng 100% xử lý trên máy dành riêng cho anh em chạy **GHN · SPX · GHTK · J&T · Viettel Post**:
> - ✅ **Bong bóng nổi 1 tay:** gửi SMS/Zalo QR, **đổi bộ mẫu Chung cư / Nhà phố ngay trên khung nổi** không cần thoát app hãng.
> - ✅ **Tự tạo VietQR Động Offline:** đứng hầm chung cư mất 4G vẫn tạo được QR gắn sẵn **đúng tiền + đúng mã đơn**.
> - ✅ **Đối soát tự động 3 lớp:** bắt thông báo app ngân hàng / SMS Banking (tùy chọn bật, bỏ qua OTP) + **chia sẻ ảnh bill Zalo để soi tiền, STK & chặn bill cũ gửi lại**.
> - ✅ **Chốt ca 1 chạm:** xuất hàng loạt toàn bộ ảnh POD ra `Pictures/POD`, tính sẵn **tiền mặt cần nộp trạm** (`Tổng COD - Tiền khách đã CK`).
> - ✅ **Đầy đủ bằng chứng:** quét mã phân ngày, ảnh TimeMark tự gắn POD, nghe lại ghi âm có sẵn trên máy ngay trong chi tiết đơn + ghim chống xóa 30 ngày.
> - 🔒 **Không dùng AccessibilityService · Không gửi dữ liệu khách lên server · Sao lưu chuyển máy mã hóa mật khẩu.**
>
> 👉 **Tải bản mới nhất (`calllog.apk`) tại đây:** https://github.com/thucdang0604/calllog-app/releases/latest
