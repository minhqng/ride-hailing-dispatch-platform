# TỚI v1.3.6-demo (môn Mobile)

Bản sửa các lỗi QA đợt 16–17/12/2026 (PR #130–#133): luồng chuyến đi, vị trí tài xế khi nhận chuyến, thông báo FCM, nhập PIN và khoá ghi nhận thanh toán trùng.

## Tải & cài

- `TOI-1.3.6-demo.apk`, package `dev.ridehailing.mobile.qa`, `versionName 1.3.6-qa-local`, `versionCode 7`.
- SHA-256: `2B5084AF1FC2D3B2CA64271B5296E7394033CF706E92F4D577624D6B1F63F7BE`
- **Bản này chạy qua cáp USB** (`adb reverse`) vì quick tunnel Cloudflare đang bị giới hạn:
  ```
  adb -s <serial> reverse tcp:8090 tcp:8090
  adb -s <serial> install -r TOI-1.3.6-demo.apk
  ```
  Base URL trong APK là `http://127.0.0.1:8090/` (loopback qua USB, đã bật riêng cho qaRelease bằng `-PqaAllowLoopbackCleartext=true`).

## Nội dung sửa

**Luồng chuyến đi (PR #130–#132)**
1. Tài xế không còn bị kết ở chuyến khách đã huỷ khi đọc lại trạng thái lỗi mạng (kèm test mất phân công); biên lai tiền mặt đã thu nay cập nhật sau khi tài xế thực thu.
2. Toàn bộ 233 ca UI test đạt trên cả hai máy thật (Samsung Android 15 & 16): sửa lỗi dùng sai luồng MapLibre ở 4 lớp test (`PlatformNavigationBehaviorTest`, `PickupVerificationStatusTest`, `CoreScreenAccessibilityTest`, `W14VisualBaselineTest`), nâng vùng chạm 47dp lên 56dp ở login/đăng ký/nút huỷ chuyến, sửa tương phản thẻ thông tin cá nhân trên nền trắng khi máy ở dark theme, bỏ dòng trạng thái trùng ở thẻ matching, tăng padding dưới thanh hành động tài xế và cân lại kỳ vọng của lớp platform theo UX hiện tại.

**Vị trí tài xế (PR #133)**
3. Không phát lại vị trí cũ khi bắt đầu phiên chia sẻ: chỉ bỏ qua riêng phản hồi `STALE_FIX` để phiên tiếp tục với vị trí mới. Khi bật lại nhận chuyến sau thu tiền, vị trí cũ bị từ chối và vị trí mới tới sau khoảng 2 giây.
4. Màn hình tài xế hiện "Đang cập nhật vị trí" kèm hướng dẫn kiểm tra GPS/mạng trong lúc chờ fix mới, thay vì báo đang nhận chuyến với vị trí đã quá hạn 60 giây.

**Thông báo, PIN và thanh toán (PR #133)**
5. Tin FCM dạng dữ liệu (cập nhật chuyến/thanh toán) nay được đọc và chỉ hiển thị nội dung chung "Bạn có cập nhật chuyến đi." / "Bạn có cập nhật thanh toán." — không hiển thị chữ tự do, mã định danh hay kết quả thanh toán trong dữ liệu gửi kèm; bấm thông báo mở app bình thường.
6. Ô nhập PIN nhả trọng tâm ở chữ số cuối trước khi xác minh xong, nên Enter gõ liền sau khi nhập đủ PIN không còn kích hoạt nút gọi tổng đài lấy trọng tâm tiếp theo.
7. Một chuyến không thể bị ghi nhận vừa thu tiền mặt vừa trả online: chỉ mở phiên thanh toán online khi chuyến đang diễn ra hoặc đã hoàn thành và chưa có ghi nhận thanh toán nào; thu tiền mặt sau khi đã trả online bị từ chối HTTP 409.

## Kiểm tra

- UI test: **234/234** trên Samsung SM-X110 Android 15 và Android 16 (gồm ca mới kiểm tra Enter sau nhập đủ PIN).
- Unit test: app 42/42 (gồm `PushUpdateTest` 3/3), presentation 1151/1151, domain 73/73; backend Trip 729/729 ở lượt trước, riêng SandboxPayment/Cash 39/39 ở lượt này.
- Luồng thanh toán E2E qua API 45/45 (IPN lặp không trừ tiền hai lần; thu tiền mặt sau trả online → 409); định tuyến Valhalla dữ liệu Hà Nội trả tuyến 2,778 km / 7 hướng dẫn.
- Đã gửi thử FCM thật tới máy Samsung Android 16 và thông báo hiện trên máy (qua topic `toi-demo` của bản debug).

## Giới hạn đã biết

- Máy tài xế cần bật "Cho phép gỡ lỗi USB" và chấp nhận dialog; nếu chưa, chỉ cài được máy rider.
- Bản USB loopback chỉ dành cho demo; bản phát hành thật vẫn bắt buộc HTTPS (build gate giữ nguyên, chỉ mở khi có `-PqaAllowLoopbackCleartext=true`).
- FCM ở trên mới gửi trực tiếp qua FCM, chưa chạy lại đường đi qua backend Notification worker trong lượt này.
- Chưa kiểm chứng GPS khi đi bộ ngoài thực địa và iOS.
