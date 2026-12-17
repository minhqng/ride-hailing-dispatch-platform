# TỚI 1.3.6

Bản hoàn thiện dùng cho demo môn Mobile: một APK Rider + Driver trên backend .NET
nhiều service. Danh sách tính năng đầy đủ ở [features.md](features.md), cách chạy
ở [demo-runbook.md](demo-runbook.md).

## Tải và cài

- File `TOI-1.3.6-demo.apk`, package `dev.ridehailing.mobile.qa`,
  `versionName 1.3.6-qa-local`, `versionCode 7` (biến thể `qaRelease`, bật R8).
- SHA-256: `2B5084AF1FC2D3B2CA64271B5296E7394033CF706E92F4D577624D6B1F63F7BE`
- Base URL trong APK là `http://127.0.0.1:8090/`, kết nối qua cáp USB:
  ```
  adb -s <serial> reverse tcp:8090 tcp:8090
  adb -s <serial> install -r TOI-1.3.6-demo.apk
  ```
  Cleartext loopback chỉ được bật cho `qaRelease` bằng `-PqaAllowLoopbackCleartext=true`.

## Tính năng chính

- Đặt chuyến đầy đủ: quote khoá giá, 3 hạng xe, mã ưu đãi `TOI20`/`XEMAY15`, thêm
  điểm dừng, đặt ngay hoặc hẹn 15/30/60 phút, điểm đến gần đây.
- Matching theo stage, offer tự hiện và thông báo "Chuyến mới" khi app tài xế ở nền.
- Trong chuyến: vị trí tài xế và ETA trực tiếp, PIN đón khách, chat, gọi tổng đài,
  chỉ đường có giọng nói tiếng Việt cho tài xế, Ride Rescue một lần.
- Thanh toán: xác nhận "Đã thu tiền mặt" của tài xế và cổng thanh toán online
  sandbox nội bộ.
- Sau chuyến: đánh giá + tip, hoá đơn chi tiết, membership, thu nhập tài xế theo
  ngày và theo chuyến.
- Backend tự dựng lại Redis GEO projection từ PostgreSQL sau khi Redis mất dữ liệu.

## Thay đổi trong 1.3.6

**Luồng chuyến đi**
1. Tài xế không còn bị kẹt ở chuyến khách đã huỷ khi đọc lại trạng thái sau lỗi
   mạng; hoá đơn tiền mặt cập nhật ngay sau khi tài xế xác nhận đã thu.
2. Sửa giao diện: vùng chạm 56dp cho đăng nhập/đăng ký/nút huỷ chuyến, tương phản
   thẻ thông tin cá nhân khi máy ở dark theme, bỏ dòng trạng thái trùng ở thẻ
   matching, tăng khoảng cách dưới thanh hành động tài xế.

**Vị trí tài xế**
3. Không phát lại vị trí cũ khi bắt đầu phiên chia sẻ; chỉ bỏ qua phản hồi
   `STALE_FIX` và tiếp tục với fix mới (khoảng 2 giây sau khi bật lại nhận chuyến).
4. Trong lúc chờ fix mới, màn hình tài xế hiện "Đang cập nhật vị trí" kèm hướng dẫn
   kiểm tra GPS/mạng thay vì báo đang nhận chuyến với vị trí đã quá 60 giây.

**Thông báo, PIN và thanh toán**
5. Tin FCM dạng dữ liệu (cập nhật chuyến/thanh toán) được hiển thị với nội dung
   chung "Bạn có cập nhật chuyến đi." / "Bạn có cập nhật thanh toán.", không hiển
   thị mã định danh hay kết quả thanh toán; bấm thông báo mở app bình thường.
6. Ô nhập PIN nhả trọng tâm ở chữ số cuối, nên phím Enter ngay sau khi nhập đủ PIN
   không còn kích hoạt nút gọi tổng đài.
7. Một chuyến không thể vừa ghi thu tiền mặt vừa trả online: phiên online chỉ mở khi
   chuyến đang diễn ra hoặc đã hoàn thành và chưa có ghi nhận thanh toán; thu tiền
   mặt sau khi đã trả online trả HTTP 409.

## Giới hạn đã biết

- Máy tài xế cần bật "USB debugging" để cài và dùng `adb reverse`.
- Bản USB loopback chỉ dành cho demo; bản `release` vẫn bắt buộc HTTPS production.
- Thanh toán là mô phỏng; cổng online là sandbox nội bộ, không có tiền thật.
