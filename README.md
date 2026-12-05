# AutoDraw (Android, Kotlin)

Ứng dụng tự động vẽ trên app vẽ khác (đích: **HiPaint**) bằng bảng điều khiển nổi + `AccessibilityService` phát cử chỉ.

**Trạng thái: Mốc 1 (v0.1.1)** — khung vùng vẽ, bảng nổi, căn toạ độ nút theo 3 nhóm, Tạm dừng/Tiếp tục/Dừng khẩn cấp, vẽ thử / thử nút / thử lớp.
Chưa có: xử lý ảnh (Mốc 2), lớp/khối sáng tối/chỉnh HSVA tự động (Mốc 3).

## Cấu trúc

```
app/src/main/java/com/autodraw/app/
├── MainActivity.kt              # màn hình hướng dẫn, mở cài đặt trợ năng, hiện bảng nổi
├── config/Calibration.kt        # danh sách điểm cần căn (Target) + lưu toạ độ theo TỈ LỆ màn hình
├── overlay/OverlayController.kt # bảng điều khiển nổi (kéo được)
├── overlay/EditView.kt          # lớp phủ căn khung canvas / căn từng nút
└── service/
    ├── AutoDrawService.kt       # AccessibilityService (giữ overlay + phát cử chỉ)
    ├── GestureRunner.kt         # hàng đợi Tap/Stroke/Wait, pause/resume/stop, tự thử lại khi cử chỉ bị huỷ
    └── TestPlans.kt             # kịch bản "Vẽ thử" và "Thử nút"
```

## Cấp quyền

1. Cài APK, mở **AutoDraw** → bấm **1. Bật dịch vụ trợ năng** → chọn **AutoDraw** → Bật.
   - Nếu Android báo "Cài đặt bị hạn chế": *Cài đặt → Ứng dụng → AutoDraw → ⋮ → Cho phép cài đặt bị hạn chế*, rồi bật lại.
2. Bảng nổi gắn vào dịch vụ trợ năng (`TYPE_ACCESSIBILITY_OVERLAY`) nên **không cần** quyền "Hiển thị trên ứng dụng khác".
3. Xiaomi HyperOS: nên đặt *Tiết kiệm pin → Không hạn chế* và bật *Tự khởi chạy* cho AutoDraw để dịch vụ không bị tắt khi vẽ lâu.

## Căn toạ độ cho máy mới

Toạ độ mặc định lấy từ ảnh HiPaint trên màn hình 720×1640 và lưu dưới dạng tỉ lệ, nên máy khác thường chỉ lệch nhẹ.

1. Mở HiPaint, bấm **2. Hiện bảng điều khiển nổi** trong AutoDraw.
2. **Khung**: kéo góc/khung xanh khớp đúng canvas → bấm **Lưu khung**.
3. **Căn nút** theo 3 nhóm (bấm nút nhóm để hiện/lưu, bấm nhóm khác để chuyển; mỗi lần chỉ hiện một nhóm nên không chồng dấu). Mở sẵn giao diện tương ứng trong HiPaint rồi mới căn:
   - **Công cụ**: 5 công cụ, nút Màu, nút Lớp; `Cọ1 / Cọ7` (loại cọ đầu và cuối hàng, các cọ giữa chia đều); `Cỡ- / Cỡ+` (hai đầu thanh cỡ cọ).
   - **Màu** (mở bảng màu): `H- / H+`, `S- / S+`, `V- / V+`, `A- / A+` là hai đầu của từng thanh trượt; `Đóng` là điểm chạm vùng trống tối (không phải canvas) để đóng popup.
   - **Lớp** (mở bảng Lớp, và menu ⚙ của lớp 1): `Lớp1 / Lớp2` là chip lớp ở thanh dưới cùng (chip sau cách chip trước đều đặn, nút "+" luôn nằm ngay sau chip cuối); `+` là nút thêm lớp trong bảng; `Hàng1 / Hàng2` là hai hàng lớp đầu trong bảng; `⚙` là bánh răng lớp 1; `Hợp`, `Cắt`, `Khoá` là các mục menu; `Mờ- / Mờ+` là hai đầu thanh Độ mờ lớp; `Đóng` dùng chung với nhóm Màu.
4. Kiểm tra bằng:
   - **Vẽ thử**: vẽ viền + 2 đường chéo trong khung.
   - **Thử nút**: bấm các công cụ, mở bảng màu rồi đóng bằng điểm `Đóng`.
   - **Thử lớp**: mở bảng Lớp, chọn hàng 1, mở menu ⚙, đóng bằng `Đóng`, chọn chip lớp 1 (không làm đổi tranh).
   - Nếu popup không đóng bằng điểm `Đóng`, hãy báo lại để chuyển sang cách đóng khác (bấm lại icon / nút Back).
5. Lưu ý: kéo bảng nổi ra khỏi vùng canvas trước khi chạy, vì cử chỉ chạm cũng có thể trúng bảng nổi.

## Build APK

**Cách 1 – Android Studio:** mở thư mục dự án, đợi Gradle sync, chọn *Build → Build APK(s)*. File ở `app/build/outputs/apk/debug/`.

**Cách 2 – Dòng lệnh:** cần JDK 17 và Gradle 8.9: `gradle wrapper --gradle-version 8.9` (chạy 1 lần để tạo `gradlew`), sau đó `./gradlew assembleDebug`.

**Cách 3 – GitHub Actions:** đẩy code lên GitHub, workflow `.github/workflows/build.yml` tự build. Tải APK ở tab *Actions → lần chạy mới nhất → Artifacts → AutoDraw-debug-apk*.

## Lộ trình

- **Mốc 1 (hiện tại):** bảng nổi, khung, căn nút, điều khiển chạy/dừng, vẽ thử.
- **Mốc 2:** chọn/cắt ảnh, tách lớp, lượng tử hóa màu, tạo nét theo vùng; phát nét vẽ thật.
- **Mốc 3:** chỉnh H/S/V/A tự động, đổi cọ & cỡ, quản lý lớp (thêm lớp, độ mờ, Mặt nạ Cắt, Khóa độ mờ), tạo khối sáng tối cho chân dung.

## Giới hạn đã biết

- Chỉ hỗ trợ màn hình dọc (portrait).
- Vị trí menu ⚙ và hàng lớp từ lớp 2 trở đi chưa kiểm chứng trên máy thật (đang giả định cách đều và menu hiện dưới bánh răng); thanh chip lớp dưới cùng có thể cuộn ngang khi có nhiều lớp.
- Chưa được build/chạy thử trên máy thật; phần toạ độ và độ trễ cần tinh chỉnh theo thực tế.
