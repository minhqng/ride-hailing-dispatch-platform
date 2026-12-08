# TỚI v1.3.5-demo (môn Mobile)

Bản sửa 20 lỗi tester (Khánh Hoàng) + tự phục hồi phiên chia sẻ vị trí.

## Tải & cài

- `TOI-1.3.5-demo.apk`, package `dev.ridehailing.mobile.qa`, `versionName 1.3.5-qa-local`.
- SHA-256: `40dac156c9a2dd42cc315633c51dc1b713e74a9a2ba443d425b31ada35d4df18`
- **Bản này chạy qua cáp USB** (`adb reverse`) vì quick tunnel Cloudflare đang bị giới hạn:
  ```
  adb -s <serial> reverse tcp:8090 tcp:8090
  adb -s <serial> install -r TOI-1.3.5-demo.apk
  ```
  Base URL trong APK là `http://127.0.0.1:8090/` (loopback qua USB, đã bật riêng cho qaRelease bằng `-PqaAllowLoopbackCleartext=true`).

## Sửa theo danh sách tester

**Lớn**
1. Driver `DRIVER_RESERVED` không còn bị chặn ở màn "Xung đột trạng thái chuyến": trạng thái này map sang "Đang chờ nhận", màn tự thoát về Home để offer hiện ngay; mọi chữ tiếng Anh đã Việt hoá; nút đối soát đọc lại chuyến thật.
2. Home hết kẹt "Đang giữ chuyến": tự phân giải chuyến từ reservation, nhãn "Đang mở chuyến…", không khoá nút, thẻ chuyến hiện mã ngắn thay vì nhãn cũ.
3. Nút "Thanh toán online (Sandbox)" ẩn khi chuyến đã thu tiền mặt/đã trả online; spinner "Đang chờ thanh toán…" được reset khi rời màn hoặc khi phiên đã kết thúc.
4. Màn "Đang kết nối tài xế": thẻ ETA hết nhấp nháy (chỉ phút đổi), sheet không tự cuộn về đầu, nút "Huỷ chuyến" được ghim luôn thấy.
5. Chưa nhận chuyến thì không lộ tên/biển số tài xế; copy dialog huỷ đúng theo trạng thái.
6. Sau khi huỷ: Back không quay lại màn "Chuyến đi đã tạo"; giá định dạng `20.000 ₫`; chuyến huỷ không còn "Xem hoá đơn".
7. Tên tài xế nhất quán (Tổng quan/thẻ Rider/Tài khoản), "Họ tên" không còn "Đang cập nhật".
8. Màn sau khi nhận chuyến chỉ còn một hành động mở chuyến, không còn "Từ chối"/"Hết hạn ngay".
9. Có màn hoàn tất chuyến với phần **đánh giá + tip** ngay sau khi kết thúc (không phải vào Lịch sử).
10. Driver có sao thật: `GET /driver/rating-summary` (Trip) + route gateway + hiển thị ở tab Thu nhập; chưa có đánh giá thì ghi "Chưa có đánh giá".
11. Chữ thanh toán rider đúng: "Thanh toán tiền mặt khi kết thúc chuyến" → "Đã thu tiền mặt"; tài xế thấy "Tiền mặt · chưa thu"/"Đã thu tiền mặt".

**Vừa** — 12. "Trip complete" Việt hoá. 13. Banner lỗi phiên không còn câu tiếng Anh. 14. "Chuyến đã được điều phối lại…" thay cho "Ride entered recovery"; nhãn trạng thái rõ ràng. 15. Không hiện email ở "Mã tài xế/Mã thành viên". 16. "Chuyến hiện tại" dùng mã ngắn, không UUID. 17. "Đặt lại" giữ điểm đến/điểm dừng và re-quote. 18. "Chưa có đánh giá" tách khỏi "Đang tải". 19. "Hôm nay (UTC)", "thu / mô phỏng", "uỷ quyền" → chữ thường ngày. 20. Điểm đón/trả màn tài xế không để trống: nhãn từ snapshot → reverse geocode → "Đang cập nhật địa chỉ".

**Khác:** lỗi 409 khi mất phiên chia sẻ vị trí giờ **tự phục hồi** (một lần mỗi phiên, có khoá recovery, không lặp); không cần bấm Tạm dừng/Bật nhận nữa.

## Giới hạn đã biết

- Máy tài xế cần bật "Cho phép gỡ lỗi USB" và chấp nhận dialog; nếu chưa, chỉ cài được máy rider.
- Rating summary trả `count = 0` cho tới khi có chuyến được rider chấm điểm.
- Đánh giá chỉ khôi phục 1 điểm dừng đầu tiên khi "Đặt lại" (form hiện hỗ trợ 1 điểm dừng).
- Bản USB loopback chỉ dành cho demo; bản phát hành thật vẫn bắt buộc HTTPS (build gate giữ nguyên, chỉ mở khi có `-PqaAllowLoopbackCleartext=true`).
