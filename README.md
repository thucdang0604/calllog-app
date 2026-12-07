# Delivery Support (APP NVPTTT)

Ứng dụng Android hỗ trợ nhân viên giao hàng thao tác nhanh một tay, quản lý lịch sử liên hệ, tạo mã VietQR động offline, chụp & quản lý ảnh bằng chứng giao hàng (POD) nhiều kiện, đối soát chuyển khoản tự động cục bộ và tổng kết ca cuối ngày.

- **Phiên bản hiện tại:** `v1.0.33` (Android 7.0 / API 24 trở lên)
- **Tải bản cài đặt mới nhất:** [GitHub Releases (`calllog.apk`)](https://github.com/thucdang0604/calllog-app/releases/latest)
- **Thành phần kho mã nguồn:**
  - `lib/` & `android/`: Ứng dụng Android (Flutter UI + lõi xử lý native Java/Kotlin).
  - `license-system/`: Hệ thống quản lý bản quyền đi kèm (Firebase Functions, Firestore, Web Admin & Telegram Bot).

---

## 1. Tổng hợp toàn bộ tính năng của dự án

### 1.1. Giao diện 5 tab & Quản lý cuộc gọi, liên hệ
- **Điều hướng 5 tab gọn gàng:** *Giao hàng · Nhắn tin & QR · Đối soát · Tiện ích · Cài đặt* (kèm banner hướng dẫn thu gọn và cơ chế tải lười giúp mở app nhanh).
- **Quản lý lịch sử cuộc gọi:** tải, tìm kiếm và theo dõi nhanh các cuộc gọi gần nhất trên thiết bị; gọi lại, mở hội thoại SMS hoặc mở Zalo chỉ bằng 1 chạm.
- **Tùy chỉnh hiển thị:** chọn số lượng cuộc gọi hiển thị trong cửa sổ nổi (1–10 cuộc gọi gần nhất).

### 1.2. Bong bóng nổi & Popup làm việc một tay
- **Bong bóng nổi tự hút cạnh (`edge snapping`):** thu gọn gọn gàng sát mép màn hình để không che ứng dụng khác; tùy chỉnh độ trong suốt riêng cho bong bóng và khung popup.
- **Tùy biến giao diện popup:** cho phép bật/tắt các công cụ ít dùng để mở rộng diện tích hiển thị, đồng thời **ghim nhanh** các tiện ích thường dùng (Quét mã vạch, Soi ảnh Bill OCR, Tổng kết ca, Kho ghi âm) ngay lên khung nổi.
- **Hàng đợi chuyển khoản ngay trên popup:** xem nhanh tab **Chờ / Đã nhận**, xác nhận đã nhận tiền hoặc mở xem ảnh POD trực tiếp; bong bóng và nút `₫` tự đổi trạng thái xanh (`✓`) khi có đơn khớp tiền về và cam (`?`) khi có khoản tiền về chưa khớp.
- **Đổi bộ mẫu SMS theo tuyến ngay trên popup:** chuyển nhanh giữa các nhóm ghi chú (ví dụ *Chung cư* vs *Nhà phố*) không cần quay lại màn hình chính.

### 1.3. Nhắn tin nhắc chuyển khoản & Mã VietQR động offline
- **Mẫu SMS linh hoạt theo tuyến:** quản lý nhiều bộ mẫu SMS theo từng tuyến giao, hỗ trợ tối đa 6 nút ghi chú nhanh; tự động khử dấu tiếng Việt chuẩn GSM-7 (160 ký tự/tin) và cảnh báo trước khi vượt quá 1 SMS.
- **Gửi lại 1 chạm khi SMS lỗi:** nếu tin nhắn SMS bị lỗi nhà mạng/mất sóng, cho phép gửi lại ngay trên màn Đối soát mà vẫn giữ nguyên toàn bộ ảnh POD đã chụp.
- **Sinh mã VietQR động 100% offline (`< 50ms`):** chuẩn NAPAS / EMVCo, chạy mượt cả khi mất 4G trong hầm chung cư/thang máy; hỗ trợ cả STK thông thường lẫn STK số đẹp / alias (4–19 ký tự chữ và số).
- **Tùy chọn số tiền & nội dung chuyển khoản chuẩn:** cho phép bật/tắt tự điền sẵn số tiền trong mã QR; tự tạo nội dung định danh `4 số cuối SĐT - mã đơn (nếu có quét) - giờ (HH-mm-ss)` và ghép thẻ ảnh QR + số tiền để chia sẻ nhanh qua Zalo.

### 1.4. Đối soát chuyển khoản 3 lớp, Multi-POD & Khay tiền chưa khớp
> **Nguyên tắc an toàn:** mọi tính năng đối chiếu tự động chỉ tạo **gợi ý xác nhận 1 chạm**, tuyệt đối không tự đánh dấu `Đã nhận` khi người dùng chưa xác nhận.

- **Quản lý đối soát 3 trạng thái:** tách rõ `Chờ chuyển · Đã nhận · Đã xong`, hiển thị tổng tiền chờ nhận & đã nhận trong ngày, lọc theo kênh SMS/Zalo, tìm kiếm theo SĐT/mã đơn/nội dung và hỗ trợ Hoàn tác (`Undo`) khi xóa nhầm.
- **Chụp nhiều ảnh POD (Multi-POD) & chốt hàng loạt:** chụp liên tiếp nhiều mã vận đơn/ảnh kiện hàng cho 1 khách nhiều đơn (tự hiện `(N đơn)` trên SMS, thẻ QR và popup), chụp lại ảnh mờ hoặc quét bù mã đơn, và bấm **Lưu tất cả POD & Hoàn tất** để xuất toàn bộ ảnh ra `Pictures/POD` trong 1 chạm.
- **Lớp 1 — Gợi ý khớp từ Thông báo App Ngân hàng & SMS Banking (tùy chọn bật, 100% cục bộ):**
  - Hỗ trợ hơn 20 ngân hàng & ví điện tử tại Việt Nam cùng các brandname viết tắt của nhà mạng.
  - Đối chiếu đa tín hiệu theo **Số tiền (+)**, **Nội dung QR / Mã đơn / SĐT** và **STK nhận tiền**; hỗ trợ thêm **nhiều STK nhận tiền phụ** (hiển thị che 4 số cuối).
  - Loại trừ giao dịch trừ tiền (`-`), số dư, khuyến mãi, tin OTP / đăng nhập và STK ngoài danh sách; chống khớp đúp 1-đối-1 khi bật đồng thời Thông báo và SMS ngân hàng; cảnh báo nổi bật khi khách **chuyển dư** hoặc **chuyển thiếu**.
- **Lớp 2 — Khay "Tiền về chưa khớp" & Ghép đơn thông minh:**
  - Tự giữ lại trong 24 giờ (tối đa 50 khoản) các khoản tiền vào hợp lệ nhưng chưa khớp tự động (khách bo/làm tròn, chuyển gộp nhiều đơn, chuyển trước khi tạo phiên).
  - **Khớp ngược tự động (trong 45 phút)** khi đơn chờ mới được tạo hoặc mới quét mã đơn.
  - Gợi ý thông minh khi **nhiều đơn chờ của cùng 1 SĐT cộng lại khớp đúng số tiền vừa về**; cho phép ghép 1 hoặc nhiều đơn cùng lúc, hoặc gắn ghi chú **trả một phần** mà vẫn giữ đơn ở trạng thái chờ.
- **Lớp 3 — Kiểm tra ảnh Bill chuyển khoản bằng OCR offline (`Share-to-Verify`):**
  - Chia sẻ trực tiếp ảnh bill từ Zalo vào ứng dụng để kiểm tra **Số tiền**, **STK/Tên người nhận** (kể cả STK phụ), đối chiếu toàn bộ mã đơn nhiều POD và **phát hiện gửi lại ảnh bill cũ bằng mã băm `SHA-256`**.
- **Theo dõi tin nhắn phản hồi của khách:** tự gắn phản hồi SMS của khách vào đúng đơn chờ (ưu tiên mã đơn/số tiền khi có nhiều đơn cùng SĐT, hỗ trợ chuyển phản hồi sang đơn khác cùng SĐT và nhận diện mã đơn khi người nhà nhắn từ số khác).

### 1.5. Quét mã vạch / QR & Chụp ảnh TimeMark
- **Quét mã vạch & QR thời gian thực (CameraX + ML Kit):** có khung ngắm trung tâm (ROI) chống đọc nhầm mã lân cận, phát hiện mã trùng tức thì, tùy chọn lưu ảnh tổng quan kiện hàng, phân nhóm lịch sử theo ngày (`Hôm nay · Đã chia sẻ · Lưu trữ`), hiển thị huy hiệu trạng thái chuyển khoản liên kết với màn Đối soát, sao chép & chia sẻ nhanh.
- **Chụp ảnh TimeMark:** đóng dấu ngày giờ & tọa độ trực tiếp lên ảnh, hỗ trợ chế độ chụp liên tiếp nhiều tấm; tự động sao chép gắn làm ảnh POD nếu mã vận đơn khớp với đơn chờ đang thiếu ảnh.

### 1.6. Kho ghi âm cuộc gọi đồng bộ từ hệ thống
- Đồng bộ và quản lý các tệp ghi âm cuộc gọi sẵn có trên điện thoại (không tự ghi âm qua micro, không yêu cầu quyền `RECORD_AUDIO`).
- Hỗ trợ phát lại ngay trong ứng dụng hoặc ngay trong màn **Chi tiết đối soát** của SĐT khách tương ứng, cho phép **Ghim giữ miễn tự xóa 30 ngày** và gắn nhãn ghi chú nhanh (*Gửi bảo vệ, Hẹn giao lại, Khiếu nại*...).

### 1.7. Tổng kết ca, Sao lưu mã hóa & Tự động cập nhật
- **Tổng kết ca & Tính tiền nộp trạm:** thống kê *Hôm nay · 7 ngày · Tháng này* kèm biểu đồ cột 7 ngày; máy tính tiền mặt cần nộp từ tổng COD trừ phần đã chuyển khoản; sao chép nhanh báo cáo Zalo và xuất bảng kê **CSV**.
- **Sao lưu & khôi phục mã hóa `AES-256-GCM` (Full Backup v2):** cho phép chọn từng mục sao lưu (lịch sử đối soát + ảnh POD, mẫu tin + tài khoản QR + cấu hình ngân hàng/đa hãng, lịch sử mã vạch + ảnh, cài đặt ứng dụng), tương thích ngược với bản sao cũ và không nhân đôi dữ liệu khi khôi phục lại.
- **Tự động cập nhật qua GitHub Releases:** kiểm tra phiên bản mới định kỳ hoặc thủ công, tải ngầm APK không làm gián đoạn công việc, xác thực toàn vẹn **`SHA-256`** và khớp chứng chỉ ký ứng dụng trước khi cài đè giữ nguyên dữ liệu.

### 1.8. Cài đặt tập trung, Bản quyền & Hệ thống hỗ trợ
- **Cài đặt tập trung:** quản lý âm thanh/âm lượng/rung khi quét mã vạch, tùy biến popup nổi, độ trong suốt, kiểm tra quyền hệ thống & tối ưu pin.
- **Hệ thống bản quyền & quản trị (`license-system/`):** quản lý lượt dùng thử, đồng bộ trạng thái gói gắn theo thiết bị, bảng quản trị Web Admin, Telegram Bot duyệt đơn/chuyển thiết bị và webhook đối soát thanh toán tùy chọn; kèm mục ủng hộ tác giả (chỉ mở khi người dùng chủ động bấm).

### 1.9. Các tiện ích bổ trợ tùy chọn (tóm lược)
Ngoài bộ tính năng giao hàng và đối soát chính, ứng dụng có tích hợp sơ lược một số công cụ tiện ích bổ trợ phục vụ quản lý cá nhân và kiểm thử kỹ thuật (mặc định tắt hoặc chỉ chạy khi người dùng tự kích hoạt):
- **Lối tắt đa hãng vận chuyển:** chọn sẵn ứng dụng giao hàng đang dùng để sao chép mã đơn và mở nhanh ứng dụng.
- **Tiện ích quản lý nhật ký liên hệ & tin nhắn cục bộ:** hỗ trợ lưu, sắp xếp hoặc cập nhật bản ghi cuộc gọi/tin nhắn trên thiết bị phục vụ đối chiếu cá nhân.
- **Công cụ kiểm thử vị trí (Developer Options):** tiện ích vị trí giả lập cơ bản dùng cho mục đích thử nghiệm bản đồ/tọa độ khi thiết bị tự bật chế độ nhà phát triển.

---

## 2. Lịch sử các lần nâng cấp (Changelog)

### `v1.0.33` (2026-12-07) — Vá lỗi R8 khiến Quét mã vạch/QR & OCR Bill không hoạt động trên bản release
- **Sửa lỗi:**
  - Khắc phục triệt để lỗi R8 Full Mode (AGP 9.3.1) xóa hàm khởi tạo `<init>()` của các lớp `ComponentRegistrar` thuộc ML Kit (`BarcodeRegistrar`, `TextRegistrar`, `VisionCommonRegistrar`, `CommonComponentRegistrar`) khiến camera quét mã vạch/QR, quét mã đơn khi chụp POD và OCR soi ảnh Bill không đọc được trên bản APK release.
  - Bổ sung cơ chế cảnh báo trực quan khi bộ giải mã ML Kit lỗi khởi tạo và bảo vệ đóng tài nguyên an toàn trong `BarcodeScanActivity` và `OrderScanCaptureActivity`.

### `v1.0.32` (2026-12-06) — Đối soát thông minh toàn diện, Multi-POD & Tùy biến Popup
*(Tổng hợp các đợt nâng cấp `H1.2` → `H3.4`, bắt thông báo ngân hàng và Phần 3 kể từ sau `v1.0.31`)*
- **Tính năng mới:**
  - **VietQR động offline** chuẩn NAPAS/EMVCo, tùy chọn tự điền hoặc không điền sẵn số tiền, nội dung chuyển khoản định danh `4 số cuối SĐT - mã đơn - giờ`, hỗ trợ STK 4–19 ký tự chữ/số.
  - **Chụp nhiều ảnh POD (Multi-POD)** cho 1 khách nhiều đơn, chụp lại ảnh mờ/quét bù mã đơn (`H1.2`), tổng tiền chờ/đã nhận hôm nay và tải hàng loạt POD 1 chạm (`H1.3`).
  - **Đối soát 3 lớp cục bộ:** bắt thông báo App Ngân hàng (20+ app, 3 tín hiệu, nhiều STK phụ), gợi ý SMS Banking (`H2.2`, brandname viết tắt, khớp cả SĐT), chống khớp đúp 2 kênh Push+SMS, nhận diện chuyển dư/thiếu theo mã đơn/SĐT và giữ lịch sử nội dung QR cũ khi chụp lại POD.
  - **Khay "Tiền về chưa khớp" (Phần 3):** lưu tiền về chưa khớp 24h, khớp ngược tự động 45 phút khi tạo đơn mới, gợi ý gộp nhiều đơn cùng SĐT hoặc đơn gần khớp, ghép 1/nhiều đơn hoặc gắn ghi chú trả 1 phần; hiển thị chấm `✓` / `?` ngay trên bong bóng & popup.
  - **OCR soi ảnh Bill Zalo (`H3.2`):** kiểm tra số tiền, STK/tên người nhận (gồm cả STK phụ), mọi mã đơn nhiều POD và chống bill cũ bằng `SHA-256`.
  - **Tùy biến Popup nổi** (bật/tắt nút công cụ, ghim nhanh tiện ích) và **Gửi lại 1 chạm SMS lỗi** giữ nguyên ảnh POD.
  - **Tổng kết ca & tính tiền nộp trạm (`H3.1`)**, **Sao lưu toàn diện mã hóa `AES-256-GCM` v2 (`H2.3`)**, **Đa hãng vận chuyển & Bộ mẫu SMS theo tuyến (`H3.3`)**, **TimeMark tự gắn POD & liên kết 3 chiều Quét mã ↔ Đối soát ↔ Ghi âm (`H2.1`)**, **Ghim ghi âm chống xóa 30 ngày & ghi chú nhanh (`H1.4`)**.
  - **Nâng cấp hệ thống bản quyền (`H3.4`):** hỗ trợ chuyển thiết bị qua Telegram Bot, tùy chọn webhook đối soát và siết bảo mật rate-limiter/headers phía backend.
- **Thay đổi & Cải thiện:**
  - **Gỡ bỏ hoàn toàn cơ chế ghi âm cuộc gọi trực tiếp qua micro**, chuyển sang chỉ đồng bộ tệp ghi âm sẵn có của hệ thống để bỏ quyền `RECORD_AUDIO` và tăng độ ổn định.
  - Tối ưu hiệu năng & bảo mật: đưa toàn bộ I/O nặng khỏi UI thread, sửa truy vấn N+1, tách module `SimpleHomeScreen`, thêm kiểm tra khóa ký `verifyReleaseKeystore` và nâng cấp Gradle 9.5 / AGP 9.3.1 / Kotlin 2.4.

### `v1.0.31` (2026-11-16) — Giao diện 5 tab Delivery Support & Tối ưu APK
- **Tính năng mới:** Giao diện chính 5 tab có banner hướng dẫn, tab Cài đặt tập trung, bộ âm thanh & rung phản hồi khi quét mã vạch, đồng bộ kho ghi âm sẵn có của hệ thống.
- **Thay đổi:** Đổi tên hiển thị sang **Delivery Support**; bật R8 minify, `shrinkResources` và lọc 2 kiến trúc ARM (`arm64-v8a`, `armeabi-v7a`) để giảm dung lượng APK.

### `v1.0.30` (2026-11-15) — Luồng xử lý mã trùng & Tối ưu khởi động
- **Tính năng mới:** Bổ sung tab "Đã chia sẻ" và hộp thoại xử lý khi quét trùng mã vạch; thêm quản lý ghi âm cuộc gọi *(sau được thay bằng đồng bộ file hệ thống từ `v1.0.31`–`v1.0.32`)*.
- **Thay đổi:** Tối ưu tốc độ khởi động ứng dụng và luồng tải dữ liệu ban đầu.

### `v1.0.29` (2026-11-14) — Khung ngắm ROI & Ảnh tổng quan kiện hàng
- **Tính năng mới:** Khung ngắm trung tâm (ROI) trên màn quét mã, tùy chọn chụp ảnh tổng quan kiện hàng kèm mã quét, nút xóa nhanh mục "Đã nhận".
- **Thay đổi:** Tăng độ chính xác nhận diện mã vạch và hạn chế đọc nhầm các mã lân cận.

### `v1.0.27` – `v1.0.28` (2026-11-11 → 2026-11-12) — Quét mã thời gian thực, TimeMark đa tấm & Đối soát 3 tab
- **Tính năng mới:** Màn quét mã vạch/QR thời gian thực kèm lịch sử/copy/chia sẻ; chế độ chụp liên tiếp nhiều tấm trên TimeMark; tái thiết kế màn Đối soát thành 3 tab (`Chờ chuyển · Đã nhận · Đã xong`); nâng cấp bong bóng nổi dạng thẻ/nút pill, tự hút cạnh mượt và chỉnh độ trong suốt riêng cho bong bóng & khung popup.
- **Thay đổi:** Tự chuyển đơn đã tải ảnh POD sang tab `Đã xong`, hỗ trợ hoàn tất đơn không có ảnh POD và sửa nút xóa nhanh dọn đúng tab `Đã xong`.

### `v1.0.19` – `v1.0.26` (2026-10-29 → 2026-11-01) — Ổn định đối soát SMS & Hoàn thiện luồng bản quyền
- **Tính năng mới:** Cảnh báo nhắc khôi phục ứng dụng SMS mặc định sau khi sử dụng tiện ích SMS hệ thống; cải tiến luồng theo dõi thanh toán và đồng bộ bản quyền.
- **Thay đổi:** Loại bỏ bước nhập mã kích hoạt SMS thủ công; sửa lỗi crash khi xử lý tin nhắn phản hồi và áp dụng loạt bản vá ổn định/sao lưu sau kiểm tra thiết bị ([audit-fixes-2026-11-01.md](docs/audit-fixes-2026-11-01.md)).

### `v1.0.13` – `v1.0.17` (2026-10-27) — Bản quyền gắn thiết bị & Tiện ích liên kết đơn hàng
- **Tính năng mới:** Hệ thống dùng thử & bản quyền gắn phần cứng chống cài lại; lối tắt mở ứng dụng vận chuyển trực tiếp từ danh sách đơn; bổ sung tiện ích quản lý tin nhắn cục bộ.

### `v1.0.4` – `v1.0.12` (2026-10-25 → 2026-10-26) — Nền tảng ban đầu & Cập nhật tự động
- **Tính năng mới:** Phiên bản nền tảng quản lý nhật ký cuộc gọi, cửa sổ nổi, gửi SMS nhắc chuyển khoản, danh sách theo dõi thanh toán cơ bản, mục thông tin ủng hộ tác giả và hệ thống tự kiểm tra/tải ngầm bản cập nhật APK từ GitHub Releases không chặn thao tác người dùng.
- **Thay đổi:** Khắc phục tràn chữ mã đơn trong danh sách đối soát và ổn định luồng cài đặt APK cập nhật trong ứng dụng.

---

## 3. Quyền riêng tư, Bảo mật & Lưu ý tuân thủ

- **100% xử lý dữ liệu nghiệp vụ cục bộ:** lịch sử cuộc gọi, tin nhắn, ảnh POD, file ghi âm và thông báo ngân hàng chỉ lưu và xử lý trên thiết bị, không gửi dữ liệu khách hàng lên máy chủ bên ngoài.
- **Không dùng `AccessibilityService` và không yêu cầu quyền Micro (`RECORD_AUDIO`).**
- **Kết nối mạng tối thiểu:** chỉ dùng HTTPS khi kiểm tra/tải bản cập nhật từ GitHub Releases (xác thực `SHA-256` & chứng chỉ ký APK), tải danh sách ngân hàng VietQR khi thiết lập tài khoản và đồng bộ trạng thái bản quyền.
- **Miễn trừ trách nhiệm & Tuân thủ quy định:** ứng dụng hướng tới hỗ trợ giao nhận và đối soát cá nhân hợp pháp. Người dùng tự chịu trách nhiệm bảo vệ thiết bị, cân nhắc khi cấp các quyền hệ thống nhạy cảm (đọc thông báo, SMS, tùy chọn nhà phát triển) và tuân thủ đầy đủ quy định pháp luật hiện hành cũng như điều khoản của ngân hàng và các nền tảng/ứng dụng bên thứ ba.

---

## 4. Cài đặt, Build & Phát hành

### Cài đặt trên Android
1. Tải `calllog.apk` mới nhất từ [GitHub Releases](https://github.com/thucdang0604/calllog-app/releases/latest).
2. Mở tệp trên điện thoại Android và xác nhận cài đặt. Khi nâng cấp, cài đè bản mới lên bản cũ để giữ nguyên dữ liệu.

### Build & Kiểm thử từ mã nguồn
Yêu cầu: **Flutter SDK (stable)**, **JDK 11+**, **Android SDK (`compileSdk 36`, `minSdk 24`, `targetSdk 34`)**.

```bash
# Cài phụ thuộc và chạy toàn bộ bộ kiểm thử
flutter pub get
flutter test

# Kiểm tra khóa ký phát hành tương thích nâng cấp
cd android && ./gradlew :app:verifyReleaseKeystore && cd ..

# Build bản phát hành release (R8 minify + shrinkResources + arm64-v8a/armeabi-v7a)
flutter build apk --release
```

Tệp APK được xuất tại `build/app/outputs/flutter-apk/app-release.apk`.

### Phát hành điểm cập nhật mới
1. Tăng `version` trong [`pubspec.yaml`](pubspec.yaml) (ví dụ `1.0.32+33` → `1.0.33+34`).
2. Xác nhận `:app:verifyReleaseKeystore` đạt, chạy `flutter test` và `flutter build apk --release`.
3. Đổi tên/sao chép `app-release.apk` thành `calllog.apk`, tạo tag Git `v<version>` và tạo GitHub Release đính kèm tệp `calllog.apk`.

> **Lưu ý khóa ký:** APK phát hành giữ nguyên khóa ký tương thích hiện có (có thể cấu hình qua Gradle properties `CALLLOG_RELEASE_KEYSTORE`, `CALLLOG_RELEASE_STORE_PASSWORD`, `CALLLOG_RELEASE_KEY_ALIAS`, `CALLLOG_RELEASE_KEY_PASSWORD`) để Android cho phép cài đè không mất dữ liệu. Không đưa tệp keystore vào Git.

Tài liệu kỹ thuật bổ sung: [audit-fixes-2026-11-01.md](docs/audit-fixes-2026-11-01.md), [backup-and-device-checks.md](docs/backup-and-device-checks.md).
