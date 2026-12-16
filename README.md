<p align="center">
  <img src="docs/images/hero-banner.png" alt="Delivery Support (APP NVPTTT) Banner" width="100%" />
</p>

<h1 align="center">Delivery Support (APP NVPTTT)</h1>

<p align="center">
  <strong>Trợ lý giao hàng thao tác nhanh một tay cho Android</strong> — tạo VietQR động offline, chụp nhiều ảnh POD, đối soát chuyển khoản 3 lớp cục bộ, quét mã vạch/QR và tổng kết ca cuối ngày.
</p>

<p align="center">
  <a href="https://github.com/thucdang0604/calllog-app/releases/latest">
    <img src="https://img.shields.io/badge/Phiên%20bản-v1.0.37-10b981?style=for-the-badge" alt="Version v1.0.37" />
  </a>
  <img src="https://img.shields.io/badge/Android-7.0%2B%20(API%2024)-0284c7?style=for-the-badge" alt="Android 7.0+" />
  <img src="https://img.shields.io/badge/Xử%20lý%20dữ%20liệu-100%25%20Cục%20bộ-0f766e?style=for-the-badge" alt="100% On-device" />
  <a href="https://github.com/thucdang0604/calllog-app/releases/latest">
    <img src="https://img.shields.io/badge/Tải%20APK-Releases-2563eb?style=for-the-badge" alt="Download APK" />
  </a>
</p>

---

## Mục lục

- [Tổng quan nhanh](#tổng-quan-nhanh)
- [1. Tính năng nổi bật kèm hình ảnh](#1-tính-năng-nổi-bật-kèm-hình-ảnh)
  - [1.1. Giao diện 5 tab, Bong bóng nổi 1 tay & Bộ mẫu SMS theo tuyến](#11-giao-diện-5-tab-bong-bóng-nổi-1-tay--bộ-mẫu-sms-theo-tuyến)
  - [1.2. VietQR động offline, Đối soát 3 lớp, Multi-POD & Soi ảnh Bill OCR](#12-vietqr-động-offline-đối-soát-3-lớp-multi-pod--soi-ảnh-bill-ocr)
  - [1.3. Quét mã vạch / QR (ROI), TimeMark & Hồ sơ Đa hãng](#13-quét-mã-vạch--qr-roi-timemark--hồ-sơ-đa-hãng)
  - [1.4. Tổng kết ca nộp trạm & Kho ghi âm đồng bộ hệ thống](#14-tổng-kết-ca-nộp-trạm--kho-ghi-âm-đồng-bộ-hệ-thống)
  - [1.5. Cài đặt tập trung, Sao lưu mã hóa AES-256-GCM & Tự động cập nhật](#15-cài-đặt-tập-trung-sao-lưu-mã-hóa-aes-256-gcm--tự-động-cập-nhật)
  - [1.6. Gói Dùng thử Pro 7 ngày, Bảng giá Pro & Các tiện ích bổ trợ](#16-gói-dùng-thử-pro-7-ngày-bảng-giá-pro--các-tiện-ích-bổ-trợ)
- [2. Lịch sử các lần nâng cấp (Changelog)](#2-lịch-sử-các-lần-nâng-cấp-changelog)
- [3. Quyền riêng tư, Bảo mật & Lưu ý tuân thủ](#3-quyền-riêng-tư-bảo-mật--lưu-ý-tuân-thủ)
- [4. Hướng dẫn tải & cài đặt trên Android](#4-hướng-dẫn-tải--cài-đặt-trên-android)

---

## Tổng quan nhanh

| Hạng mục | Chi tiết |
| --- | --- |
| **Phiên bản mới nhất** | `v1.0.37` (`versionCode: 38`) — tương thích Android 7.0 (API 24) trở lên |
| **Tải bản cài đặt mới nhất** | [GitHub Releases (`v1.0.37`)](https://github.com/thucdang0604/calllog-app/releases/latest) |
| **Phân phối APK nhẹ theo máy** | `calllog-arm64-v8a.apk` (~37 MB, hầu hết máy Android mới) · `calllog-armeabi-v7a.apk` (~29 MB, máy 32-bit) · `calllog.apk` (~97 MB, bản dùng chung) |
| **Dùng thử & Gói Pro** | Tặng **7 ngày dùng thử Pro** khi cài mới, sau đó tự động chuyển về gói Cơ bản · 4 gói nâng cấp linh hoạt từ `49.000đ/tháng` · Hỗ trợ đồng bộ lượt tặng thêm 1 chạm |
| **Cập nhật tự động** | Ứng dụng tự kiểm tra phiên bản mới, tải ngầm APK theo đúng kiến trúc máy và xác thực toàn vẹn `SHA-256` trước khi cài đặt |

---

## 1. Tính năng nổi bật kèm hình ảnh

### 1.1. Giao diện 5 tab, Bong bóng nổi 1 tay & Bộ mẫu SMS theo tuyến

![Giao diện 5 tab, Bong bóng nổi 1 tay và Bộ mẫu SMS theo tuyến](docs/images/feature-home-floating.png)

- **Điều hướng 5 tab gọn gàng:** *Giao hàng · Nhắn tin QR · Đối soát · Tiện ích · Cài đặt* kèm banner hướng dẫn thu gọn và lưới tiện ích 3×3 mở gọn giúp thao tác nhanh.
- **Quản lý cuộc gọi & liên hệ tức thì:** hiển thị các cuộc gọi gần nhất (tùy chọn 1–10 cuộc gọi), gọi lại, nhắn SMS, tạo VietQR hoặc mở Zalo chỉ bằng 1 chạm.
- **Bong bóng nổi tự hút cạnh (`edge snapping`) & Popup tùy biến:**
  - Thu gọn gọn gàng sát mép màn hình, chỉnh độ trong suốt riêng cho bong bóng và khung popup.
  - Bật/tắt nút ít dùng để mở rộng diện tích hiển thị và **ghim nhanh** tiện ích (Quét mã vạch, Soi ảnh Bill OCR, Tổng kết ca, Kho ghi âm) ngay lên thanh tiêu đề popup.
  - Xem nhanh hàng đợi **Chờ / Đã nhận** ngay trên popup; bong bóng và nút `₫` tự hiện chấm xanh (`✓`) khi có đơn khớp tiền về và chấm cam (`?`) khi có khoản tiền về chưa khớp.
- **Bộ mẫu SMS linh hoạt theo tuyến:** chuyển nhanh giữa *Chung cư*, *Nhà phố*, *Văn phòng* ngay trên popup; hỗ trợ tối đa 6 nút ghi chú nhanh, tự động khử dấu tiếng Việt chuẩn **GSM-7 (160 ký tự/tin)** và cảnh báo trước khi vượt 1 SMS. Hỗ trợ **gửi lại 1 chạm** khi SMS bị lỗi nhà mạng mà vẫn giữ nguyên ảnh POD.

---

### 1.2. VietQR động offline, Đối soát 3 lớp, Multi-POD & Soi ảnh Bill OCR

![VietQR động offline, Đối soát 3 lớp và Soi ảnh Bill OCR](docs/images/feature-vietqr-reconcile.png)

> **Nguyên tắc an toàn:** mọi cơ chế đối chiếu tự động chỉ tạo **gợi ý xác nhận 1 chạm**, tuyệt đối không tự đánh dấu `Đã nhận` khi người dùng chưa duyệt.

- **Sinh mã VietQR động 100% offline (`< 50ms`):** chuẩn NAPAS / EMVCo, hoạt động ổn định cả khi mất 4G trong hầm chung cư/thang máy; hỗ trợ STK thông thường và STK số đẹp/alias (4–19 ký tự chữ & số), tùy chọn tự điền số tiền, tự sinh nội dung định danh `4 số cuối SĐT - mã đơn - giờ (HH-mm-ss)` và ghép thẻ ảnh chia sẻ nhanh qua Zalo.
- **Quản lý đối soát 3 trạng thái & Multi-POD:**
  - Tách rõ `Chờ chuyển · Đã nhận · Đã xong`, thống kê tổng tiền chờ nhận & đã nhận trong ngày, lọc theo kênh SMS/Zalo, tìm kiếm nhanh và hỗ trợ Hoàn tác (`Undo`).
  - Chụp liên tiếp nhiều ảnh POD cho 1 khách nhiều đơn (tự hiện `(N đơn)` trên SMS, thẻ QR và popup), chụp lại ảnh mờ hoặc quét bù mã đơn, và xuất hàng loạt toàn bộ ảnh ra `Pictures/POD` trong 1 chạm.
- **Lớp 1 — Gợi ý khớp từ Thông báo App Ngân hàng & SMS Banking (tùy chọn bật, 100% cục bộ):**
  - Hỗ trợ hơn 20 ngân hàng & ví điện tử phổ biến tại Việt Nam cùng brandname viết tắt.
  - Đối chiếu đa tín hiệu theo **Số tiền (+)**, **Nội dung QR / Mã đơn / SĐT** và **STK nhận tiền** (hỗ trợ thêm nhiều **STK phụ** hiển thị che 4 số cuối).
  - Tự loại trừ giao dịch trừ tiền (`-`), số dư, khuyến mãi, tin OTP / đăng nhập và STK ngoài danh sách; chống khớp đúp 1-đối-1 giữa Thông báo và SMS ngân hàng; cảnh báo rõ khi khách **chuyển dư** hoặc **chuyển thiếu**.
- **Lớp 2 — Khay "Tiền về chưa khớp" & Ghép đơn thông minh:**
  - Lưu tạm trong 24 giờ (tối đa 50 khoản) các khoản tiền vào hợp lệ chưa khớp tự động (khách bo/làm tròn, chuyển gộp nhiều đơn, chuyển trước khi tạo phiên).
  - **Khớp ngược tự động trong 45 phút** khi đơn chờ mới được tạo hoặc vừa quét mã đơn; tự gợi ý khi nhiều đơn cùng 1 SĐT cộng lại khớp đúng số tiền vừa về; cho phép ghép 1/nhiều đơn hoặc gắn ghi chú **trả một phần**.
- **Lớp 3 — Kiểm tra ảnh Bill chuyển khoản bằng OCR offline (`Share-to-Verify`):**
  - Chia sẻ trực tiếp ảnh bill từ Zalo vào ứng dụng để đối chiếu **Số tiền**, **STK/Tên người nhận** (gồm cả STK phụ), mọi mã đơn nhiều POD và **chặn gửi lại ảnh bill cũ bằng mã băm `SHA-256`**.
- **Theo dõi tin nhắn phản hồi của khách:** tự gắn phản hồi SMS vào đúng đơn chờ, hỗ trợ chuyển phản hồi sang đơn khác cùng SĐT và nhận diện mã đơn khi người nhà nhắn từ số khác.

---

### 1.3. Quét mã vạch / QR (ROI), TimeMark & Hồ sơ Đa hãng

![Quét mã vạch QR ROI, Lịch sử phân ngày và TimeMark](docs/images/feature-scanner-timemark.png)

- **Quét mã vạch & QR thời gian thực (CameraX + ML Kit offline):**
  - Khung ngắm trung tâm (**ROI**) chống đọc nhầm mã vận đơn nằm cạnh, kèm âm thanh & rung phân biệt mã mới / mã trùng ngay trên camera.
  - Tùy chọn tự chụp ảnh tổng quan kiện hàng (nén WebP nhẹ máy) cùng thời điểm quét mã.
  - Lịch sử phân nhóm rõ theo ngày (`Hôm nay · Đã chia sẻ · Lưu trữ`), tự gắn **huy hiệu trạng thái chuyển khoản** (`Chờ CK / Đã nhận / Đã xong`) liên kết trực tiếp với màn Đối soát, sao chép & chia sẻ hàng loạt 1 chạm.
- **Chụp ảnh TimeMark:** đóng dấu thời gian, địa chỉ/tọa độ và mã đơn trực tiếp lên ảnh; hỗ trợ chế độ chụp liên tiếp nhiều tấm và tự động gắn làm ảnh POD nếu mã vận đơn khớp với đơn chờ đang thiếu ảnh.
- **Hồ sơ Đa hãng vận chuyển:** chọn hãng chính và các hãng chạy ghép (GHN, SPX Express, GHTK, J&T, Viettel Post, Best Express hoặc ứng dụng tùy chọn) để sao chép mã đơn và mở đúng ứng dụng hãng khi thao tác từ popup.

---

### 1.4. Tổng kết ca nộp trạm & Kho ghi âm đồng bộ hệ thống

![Tổng kết ca nộp trạm và Kho ghi âm đồng bộ hệ thống](docs/images/feature-shift-recordings.png)

- **Tổng kết ca & Máy tính tiền mặt nộp trạm:**
  - Thống kê theo kỳ *Hôm nay · 7 ngày · Tháng này* kèm biểu đồ cột 7 ngày trực quan (chuyển đổi giữa *Tiền CK* và *Số kiện*).
  - Nhập **Tổng COD trên app hãng** để tự động trừ tổng tiền khách đã chuyển khoản, tính ngay số **tiền mặt cần nộp bưu cục**; hỗ trợ sao chép báo cáo gửi Zalo và xuất bảng kê **CSV**.
- **Kho ghi âm cuộc gọi đồng bộ từ hệ thống:**
  - Chỉ đồng bộ các tệp ghi âm sẵn có trên điện thoại — **không tự ghi âm qua micro** và **không yêu cầu quyền `RECORD_AUDIO`**.
  - Hỗ trợ phát lại ngay trong ứng dụng hoặc ngay trong màn **Chi tiết đối soát** của SĐT khách tương ứng; cho phép **Ghim giữ miễn tự xóa 30 ngày** và gắn nhãn ghi chú nhanh (*Gửi bảo vệ, Hẹn giao lại, Khiếu nại*...).

---

### 1.5. Cài đặt tập trung, Sao lưu mã hóa AES-256-GCM & Tự động cập nhật

![Cài đặt tập trung, Sao lưu mã hóa AES-256-GCM và Cập nhật OTA an toàn](docs/images/feature-settings-security.png)

- **Cài đặt tập trung:** quản lý toàn bộ âm thanh/âm lượng/rung quét mã, tùy biến ẩn/hiện và ghim nút trên popup nổi, chỉnh độ mờ bong bóng/popup, kiểm tra quyền hệ thống và tối ưu pin.
- **Sao lưu & khôi phục mã hóa `AES-256-GCM` (Full Backup v2):** chọn từng nhóm dữ liệu cần sao lưu khi đổi máy (Đối soát + ảnh POD, mẫu tin + tài khoản QR + cấu hình ngân hàng/đa hãng, lịch sử mã vạch + ảnh, cài đặt ứng dụng), tương thích ngược với bản sao cũ và chống nhân đôi dữ liệu khi khôi phục.
- **Tự động cập nhật OTA qua GitHub Releases:** kiểm tra phiên bản mới qua HTTPS, tự chọn đúng APK theo kiến trúc thiết bị (tải nhẹ chỉ ~37 MB), tải ngầm không gián đoạn giao hàng, xác thực toàn vẹn **`SHA-256`** và khớp chứng chỉ ký ứng dụng trước khi cài đè giữ nguyên dữ liệu.

---

### 1.6. Gói Dùng thử Pro 7 ngày, Bảng giá Pro & Các tiện ích bổ trợ

- **Tặng 7 ngày Dùng thử Pro khi cài mới:** trải nghiệm các tính năng nâng cao ngay khi mới tải ứng dụng (Đối soát tự động 3 lớp Ngân hàng/SMS, Soi ảnh Bill OCR, Multi-POD & Xuất hàng loạt, Tổng kết ca 7 ngày/Tháng & CSV, Ghim ghi âm vượt 30 ngày, Đa tuyến SMS, Hồ sơ Đa hãng chạy ghép, Lưu không giới hạn vị trí GPS). Sau 7 ngày, ứng dụng tự động chuyển sang **gói Cơ bản** và vẫn giữ nguyên toàn bộ dữ liệu.
- **Hiển thị nhãn `PRO` trực tiếp tại từng vị trí sử dụng:** các tính năng cần gói Pro được gắn nhãn rõ ngay tại nút thao tác; khi chạm vào sẽ mở bảng nâng cấp nêu bật đúng tính năng bạn cần mở khóa kèm nút **Đồng bộ** 1 chạm.
- **Bảng giá nâng cấp Pro minh bạch (đơn VietQR hiệu lực 15 phút, kích hoạt tự động theo mã thiết bị):**

| Gói Pro | Thời hạn | Mức giá | Ưu đãi |
| --- | --- | --- | --- |
| **1 tháng** | 30 ngày | **49.000đ** | Linh hoạt trải nghiệm |
| **3 tháng** | 90 ngày | **129.000đ** | Tiết kiệm ~12% |
| **6 tháng** | 180 ngày | **219.000đ** | Phổ biến · Tiết kiệm ~26% |
| **1 năm** | 365 ngày | **399.000đ** | Tiết kiệm nhất ~32% |

- **Các tiện ích bổ trợ tùy chọn (tóm lược):** ngoài bộ tính năng giao hàng & đối soát chính, ứng dụng tích hợp một số công cụ bổ trợ (mặc định tắt hoặc chỉ chạy khi người dùng chủ động kích hoạt):
  - *Quản lý nhật ký liên hệ & tin nhắn cục bộ (chỉ mở khi nâng cấp gói Pro trả phí):* áp dụng hạn mức kiểm soát an toàn 3 lượt/ngày (tích lũy tối đa 30 lượt), hỗ trợ nhận thêm lượt thưởng do quản trị viên cấp (vượt trần 30) và tự động đồng bộ qua token đã ký số.
  - *Công cụ kiểm thử vị trí (Developer Options):* tiện ích vị trí giả lập cơ bản dùng cho mục đích thử nghiệm bản đồ/tọa độ khi thiết bị tự bật chế độ nhà phát triển (gói Cơ bản lưu tối đa 2 điểm, gói Pro lưu không giới hạn).

---

## 2. Lịch sử các lần nâng cấp (Changelog)

### `v1.0.37` (2026-12-16) — Đồng bộ lượt SMS tặng thêm từ quản trị viên, Nút Đồng bộ 1 chạm & Neo dùng thử máy chủ
- **Nhận lượt SMS tặng thêm (`+SMS`) từ hệ thống quản trị:** đọc và cộng dồn tự động trường `smsBonusTotal` đã ký RSA-SHA256 từ máy chủ; cho phép số dư vượt trần tích lũy 30 lượt/ngày, chống cộng trùng khi đồng bộ lại và không bị cắt về 30 khi qua ngày mới.
- **Nút Đồng bộ 1 chạm trong mục Bản quyền:** bấm **Đồng bộ** ngay trên thẻ trạng thái Pro / Dùng thử / Cơ bản để nhận tức thì lượt tặng thêm hoặc gói Pro vừa được kích hoạt; hiển thị thông báo ngay khi nhận thêm lượt mới.
- **Đồng bộ dùng thử 7 ngày & số liệu thiết bị:** neo mốc dùng thử Pro 7 ngày theo thời điểm ghi nhận từ máy chủ, cập nhật ghi chú hiệu lực đơn thanh toán 15 phút và đồng bộ số liệu lượt SMS chính xác.

### `v1.0.36` (2026-12-16) — Dùng thử Pro 7 ngày, 4 gói nâng cấp mới & Hiển thị quyền lợi Pro theo ngữ cảnh
- **Dùng thử Pro 7 ngày khi cài mới:** mở sẵn các tính năng Pro (ngoại trừ công cụ tin nhắn cục bộ nâng cao chỉ mở ở gói Pro trả phí) trong 7 ngày đầu với cơ chế chống tua lùi đồng hồ và kiểm tra toàn vẹn dữ liệu; hết hạn tự chuyển mượt về gói Cơ bản.
- **Bảng giá Pro mới (bỏ gói Vĩnh viễn):** cập nhật 4 gói linh hoạt `1 tháng (49k) · 3 tháng (129k) · 6 tháng (219k) · 1 năm (399k)` với giao diện chọn gói 2×2 trực quan và xác nhận tự động qua VietQR.
- **Hiển thị nhãn `PRO` & mở khóa ngay tại vị trí cần dùng:** gắn nhãn `PRO` trực tiếp tại Đối soát Ngân hàng/SMS tự động, Soi ảnh Bill OCR, Chụp thêm & Xuất hàng loạt POD, Tổng kết ca 7 ngày/Tháng & Xuất CSV, Ghim ghi âm vượt 30 ngày, Đa tuyến SMS, Hồ sơ Đa hãng chạy ghép và lưu trên 2 vị trí GPS.

### `v1.0.35` (2026-12-16) — Nâng cấp bản quyền Pro, Lưới Tiện ích gọn 1 chạm & APK chia kiến trúc siêu nhẹ
- **Tối ưu dung lượng tải về:** phát hành gói APK tách kiến trúc `calllog-arm64-v8a.apk` (~37 MB) và `calllog-armeabi-v7a.apk` (~29 MB), giảm hơn 60% dung lượng tải cập nhật so với bản gộp (~100 MB).
- **Giao diện tab Tiện ích gọn gàng:** gom các tiện ích (Quét mã & QR, Tổng kết ca, TimeMark, Hồ sơ đa hãng, Vị trí GPS) thành lưới biểu tượng trực quan, mở rộng khi chạm và thu gọn nhanh 1 chạm.
- **Nâng cấp cơ chế bản quyền & bảo mật:** áp dụng hạn mức sử dụng minh bạch theo gói Pro (tích lũy hằng ngày), tăng cường kiểm tra tính toàn vẹn và chống gian lận thời gian thiết bị.

### `v1.0.34` (2026-12-14) — Tối ưu hiệu năng & pin treo nền dài giờ, Nâng cấp đối soát & Gửi lại SMS
- **Tối ưu pin & chạy nền liên tục (8–24h):**
  - **Fake GPS thích ứng theo màn hình:** tự động giãn chu kỳ đẩy tọa độ từ 3s lên 25s khi tắt màn hình và đẩy lại ngay khi mở màn hình; tự dừng sạch nếu bị thu hồi quyền Mock Location.
  - **Đồng bộ ghi âm & thông báo ngân hàng nhẹ máy:** thu hẹp quét sau cuộc gọi về vùng mới thay đổi, lọc trực tiếp bằng SQL MediaStore và bỏ lượt quét thừa; cache RAM cấu hình app ngân hàng và tự kết nối lại khi SystemUI khởi động lại.
  - **Cửa sổ nổi mượt GPU & ổn định:** chuyển độ mờ sang `windowParams.alpha`, gộp debounce cập nhật hàng đợi đối soát và giữ nguyên cửa sổ khi đổi chế độ gọn/rộng.
  - **Ngừng đánh thức ứng dụng khi ở nền & quản lý RAM:** giải phóng bộ nhớ ảnh khi ẩn app/thiếu RAM, bổ sung chỉ mục SQLite, chuẩn hóa ảnh chụp POD 2048×1536 và tối ưu phát ghi âm.
- **Nâng cấp đối soát, SMS lỗi & Zalo:**
  - Hiển thị nhãn nguồn xác nhận (`Báo CK`, `Bill OCR`, `Tự bấm`), bộ lọc theo nguồn, thẻ bằng chứng trong màn chi tiết, hỏi xác nhận khi tự bấm đơn chưa có tín hiệu khớp và cho phép hoàn tác về `Chờ chuyển`.
  - Bổ sung khay lý do gửi SMS lỗi, thông báo ưu tiên gửi lại 1 chạm và mở thẳng hội thoại khách trong app Zalo.

### `v1.0.33` (2026-12-07) — Vá lỗi R8 trên bản release
- **Sửa lỗi:** khắc phục triệt để lỗi khiến camera quét mã vạch/QR, quét mã đơn khi chụp POD và OCR soi ảnh Bill không đọc được trên bản APK release; bổ sung cảnh báo trực quan khi bộ giải mã lỗi khởi tạo.

### `v1.0.32` (2026-12-06) — Đối soát thông minh toàn diện, Multi-POD & Tùy biến Popup
- **Tính năng mới:** VietQR động offline chuẩn NAPAS/EMVCo; chụp nhiều ảnh POD (`Multi-POD`) & xuất hàng loạt 1 chạm; đối soát 3 lớp cục bộ (Thông báo 20+ app ngân hàng, SMS Banking, khay Tiền về chưa khớp 24h & khớp ngược 45 phút); OCR soi ảnh Bill Zalo chống bill cũ bằng `SHA-256`; tùy biến Popup nổi; Tổng kết ca & nộp trạm; Sao lưu mã hóa `AES-256-GCM` v2; Đa hãng vận chuyển & Bộ mẫu SMS theo tuyến; TimeMark tự gắn POD; Ghim ghi âm 30 ngày.
- **Thay đổi:** gỡ bỏ hoàn toàn ghi âm qua micro, chỉ đồng bộ tệp ghi âm sẵn có của hệ thống để bỏ quyền `RECORD_AUDIO`.

### `v1.0.31` (2026-11-16) — Giao diện 5 tab Delivery Support & Tối ưu APK
- Giao diện chính 5 tab có banner hướng dẫn, tab Cài đặt tập trung, bộ âm thanh & rung phản hồi khi quét mã vạch, đồng bộ kho ghi âm hệ thống; đổi tên hiển thị sang **Delivery Support**.

### `v1.0.27` – `v1.0.30` (2026-11-11 → 2026-11-15) — Quét mã ROI, TimeMark đa tấm & Đối soát 3 tab
- Quét mã vạch/QR thời gian thực có khung ngắm ROI, chụp ảnh tổng quan kiện hàng, xử lý mã trùng, tab "Đã chia sẻ", chụp liên tiếp nhiều tấm trên TimeMark và tái thiết kế màn Đối soát thành 3 tab (`Chờ chuyển · Đã nhận · Đã xong`).

### `v1.0.4` – `v1.0.26` (2026-10-25 → 2026-11-01) — Nền tảng ban đầu, Bản quyền & Cập nhật tự động
- Quản lý nhật ký cuộc gọi, cửa sổ nổi, gửi SMS nhắc chuyển khoản, theo dõi thanh toán, bản quyền gắn thiết bị và tự kiểm tra/tải ngầm APK từ GitHub Releases.

---

## 3. Quyền riêng tư, Bảo mật & Lưu ý tuân thủ

- **100% xử lý dữ liệu nghiệp vụ cục bộ:** lịch sử cuộc gọi, tin nhắn, ảnh POD, file ghi âm và thông báo ngân hàng chỉ lưu và xử lý trên thiết bị, không gửi dữ liệu khách hàng lên máy chủ bên ngoài.
- **Không dùng `AccessibilityService` và không yêu cầu quyền Micro (`RECORD_AUDIO`).**
- **Kết nối mạng tối thiểu:** chỉ dùng HTTPS khi kiểm tra/tải bản cập nhật từ GitHub Releases (xác thực `SHA-256` & chứng chỉ ký APK), tải danh sách ngân hàng VietQR khi thiết lập tài khoản và đồng bộ trạng thái bản quyền.
- **Miễn trừ trách nhiệm & Tuân thủ quy định:** ứng dụng hướng tới hỗ trợ giao nhận và đối soát cá nhân hợp pháp. Người dùng tự chịu trách nhiệm bảo vệ thiết bị, cân nhắc khi cấp các quyền hệ thống nhạy cảm (đọc thông báo, SMS, tùy chọn nhà phát triển) và tuân thủ đầy đủ quy định pháp luật hiện hành cũng như điều khoản của ngân hàng và các nền tảng/ứng dụng bên thứ ba.

---

## 4. Hướng dẫn tải & cài đặt trên Android

1. Truy cập trang [Phát hành mới nhất (Releases)](https://github.com/thucdang0604/calllog-app/releases/latest) và tải đúng tệp APK cho máy của bạn:
   - **`calllog-arm64-v8a.apk`** (~37 MB) — khuyên dùng cho hầu hết điện thoại Android đời mới (64-bit).
   - **`calllog-armeabi-v7a.apk`** (~29 MB) — dành cho điện thoại Android cũ (32-bit).
   - **`calllog.apk`** (~97 MB) — bản dùng chung nếu không rõ kiến trúc máy.
2. Mở tệp `.apk` vừa tải trên điện thoại Android và xác nhận cài đặt.
3. Khi nâng cấp từ bản cũ, **cài đè trực tiếp** (hoặc bấm **Kiểm tra cập nhật** ngay trong ứng dụng) để giữ nguyên toàn bộ dữ liệu đối soát, ảnh POD và bản quyền.
